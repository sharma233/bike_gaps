(ns bike-gaps.db
  "The SQLite database: where it is and what its tables look like."
  (:require [bike-gaps.settings :as settings]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs]))

(def file (settings/data-file "bike_gaps.db"))

(defn- gaps-table [table-name]
  (str "create table if not exists " table-name " (
      id             integer primary key,  -- permanent: links and feedback use this
      city_id        integer not null references cities (id),
      script_id      text not null,        -- the script's ID, which can change if a gap shifts
      type           text not null
                     check (type in ('protection_gap', 'missing_link', 'short_break', 'dead_end')),
      status         text,                 -- missing links only
      street         text,
      cross_streets  text,
      miles          real,                 -- empty for dead ends
      stress         integer,              -- 1 (calm) to 4 (very stressful), or empty if there's no road
      shape          text not null,        -- GeoJSON
      active         integer not null default 1 check (active in (0, 1)),
      last_seen      text not null,
      unique (city_id, script_id)
    ) strict"))

(def tables
  ["create table if not exists cities (
      id        integer primary key,
      name      text not null,
      slug      text not null unique,
      last_run  text not null
    ) strict"

   (gaps-table "gaps")

   "create table if not exists reviews (
      id          integer primary key,
      gap_id      integer not null references gaps (id),
      reason      text not null,           -- what to check, in plain words
      created_at  text not null,
      done        integer not null default 0 check (done in (0, 1))
    ) strict"

   "create table if not exists responses (
      id            integer primary key,
      gap_id        integer not null references gaps (id),
      visitor       text not null,         -- scrambled, and different for every gap
      answer        text not null check (answer in ('yes', 'no', 'construction', 'unsure')),
      reason        text,                  -- the follow-up, for yes and no
      comment       text,
      comment_status text check (comment_status in ('waiting', 'approved', 'rejected')),
      commented_at  text,                  -- changes with every edit, so I only approve what I read
      street        text,                  -- street and location when they answered
      location      text not null,
      data_version  text not null,         -- which export they were looking at
      created_at    text not null,
      unique (gap_id, visitor)             -- one answer each
    ) strict"

   "create table if not exists decisions (
      id          integer primary key,
      gap_id      integer not null references gaps (id),
      action      text not null check (action in ('hide', 'show')),
      reason      text,                    -- a private note
      review_on   text,                    -- the day a hidden gap comes back, if there is one
      street      text,                    -- street and location at the time
      location    text not null,
      created_at  text not null
    ) strict"])

(def views
  "Saved queries that you can read like tables."
  ["create view if not exists hidden_gaps as
      select * from decisions
      where id in (select max(id) from decisions group by gap_id)  -- the latest for each gap
        and action = 'hide'
        and (review_on is null or review_on > date('now', 'localtime'))"

   "create view if not exists shown_gaps as
      select * from gaps
      where active = 1 and id not in (select gap_id from hidden_gaps)"])

(defn connect
  "A source of connections to the database in this file."
  [file]
  (jdbc/get-datasource {:dbtype "sqlite" :dbname file
                        :foreign_keys "on"      ; SQLite ignores references without this
                        :busy_timeout 5000}))   ; wait for another write to finish, up to 5 s

(def newer-columns
  "Columns added after the site went live, which older databases don't have yet."
  [{:table "gaps" :column "stress" :type "integer"}])

(defn- has-column? [db table column]
  (seq (jdbc/execute! db ["select 1 from pragma_table_info(?) where name = ?" table column])))

(defn- knows-short-breaks? [db]
  (seq (jdbc/execute! db ["select 1 from sqlite_master where name = 'gaps' and sql like '%short_break%'"])))

(defn- rebuild-gaps!
  "SQLite can't change which types a table allows, so this copies every gap into a new table
  and swaps it in. Either all of it happens or none of it does."
  [db]
  (with-open [connection (jdbc/get-connection db)]
    ;; Other tables point at gaps, so SQLite wouldn't let us remove the old one with this on
    (jdbc/execute! connection ["pragma foreign_keys = off"])
    (jdbc/with-transaction [tx connection]
      (let [columns "id, city_id, script_id, type, status, street, cross_streets, miles, stress, shape, active, last_seen"]
        (doseq [step ["drop view shown_gaps"
                      "drop view hidden_gaps"
                      (gaps-table "new_gaps")
                      (str "insert into new_gaps (" columns ") select " columns " from gaps")
                      "drop table gaps"
                      "alter table new_gaps rename to gaps"]]
          (jdbc/execute! tx [step])))
      (doseq [view views]
        (jdbc/execute! tx [view]))
      (when (seq (jdbc/execute! tx ["pragma foreign_key_check"]))
        (throw (ex-info "Some answers or decisions lost their gap, so nothing was changed." {}))))))

(defn create-tables!
  "Makes any tables and columns that are missing, and updates old ones. Keeps what's in them."
  [db]
  (doseq [sql (concat tables views)]
    (jdbc/execute! db [sql]))
  (doseq [{:keys [table column type]} newer-columns]
    (when-not (has-column? db table column)
      (jdbc/execute! db [(str "alter table " table " add column " column " " type)])))
  (when-not (knows-short-breaks? db)
    (rebuild-gaps! db)))

(def database (delay (connect file)))

(defn query
  "Runs some SQL and returns a list of maps, such as {:street \"Oak Street\"}."
  [sql & values]
  (jdbc/execute! @database (into [sql] values) {:builder-fn rs/as-unqualified-maps}))
