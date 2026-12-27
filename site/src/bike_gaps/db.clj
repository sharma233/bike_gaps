(ns bike-gaps.db
  "The SQLite database: where it is and what its tables look like."
  (:require [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs]))

(def file "../bike_gaps.db")

(def tables
  ["create table if not exists cities (
      id        integer primary key,
      name      text not null,
      slug      text not null unique,
      last_run  text not null
    ) strict"

   "create table if not exists gaps (
      id             integer primary key,  -- permanent: links and feedback use this
      city_id        integer not null references cities (id),
      script_id      text not null,        -- the script's ID, which can change if a gap shifts
      type           text not null check (type in ('protection_gap', 'missing_link', 'dead_end')),
      status         text,                 -- missing links only
      street         text,
      cross_streets  text,
      miles          real,                 -- empty for dead ends
      shape          text not null,        -- GeoJSON
      active         integer not null default 1 check (active in (0, 1)),
      last_seen      text not null,
      unique (city_id, script_id)
    ) strict"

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
      street        text,                  -- street and location when they answered
      location      text not null,
      data_version  text not null,         -- which export they were looking at
      created_at    text not null,
      unique (gap_id, visitor)             -- one answer each
    ) strict"])

(defn connect
  "A source of connections to the database in this file."
  [file]
  (jdbc/get-datasource {:dbtype "sqlite" :dbname file
                        :foreign_keys "on"      ; SQLite ignores references without this
                        :busy_timeout 5000}))   ; wait for another write to finish, up to 5 s

(defn create-tables! [db]
  (doseq [table tables]
    (jdbc/execute! db [table])))

(def database (delay (connect file)))

(defn query
  "Runs some SQL and returns a list of maps, such as {:street \"Oak Street\"}."
  [sql & values]
  (jdbc/execute! @database (into [sql] values) {:builder-fn rs/as-unqualified-maps}))
