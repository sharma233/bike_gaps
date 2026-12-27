(ns bike-gaps.import-test
  (:require [bike-gaps.db :as db]
            [bike-gaps.import :as import]
            [clojure.data.json :as json]
            [clojure.test :refer [deftest is]]
            [next.jdbc :as jdbc]))

(defn- temp-file [ending]
  (doto (java.io.File/createTempFile "bike-gaps" ending) .deleteOnExit))

(defn- export
  "A file like the script's, written on this day of January 2026."
  [day & gaps]
  (let [file (temp-file ".geojson")]
    (spit file (json/write-str
                {:features (for [[id type street south north] gaps]
                             {:properties {:script_id id :type type :street street :miles (* 69 (- north south))}
                              :geometry {:type "LineString" :coordinates [[-93.27 south] [-93.27 north]]}})}))
    (.setLastModified file (.toEpochMilli (java.time.Instant/parse (format "2026-01-%02dT00:00:00Z" day))))
    file))

(defn- new-db []
  (doto (db/connect (str (temp-file ".db"))) db/create-tables!))

(defn- rows [db] (jdbc/execute! db ["select id, script_id, street, active from gaps order by id"] import/plain))
(defn- reviews [db] (map :gap_id (jdbc/execute! db ["select gap_id from reviews"] import/plain)))

(deftest ids-survive-changes
  (let [db (new-db)]
    (import/save! db (export 1 ["a" "protection_gap" "Oak" 44.90 44.92]))
    (import/save! db (export 2 ["b" "protection_gap" "Oak" 44.901 44.921]))
    (is (= [{:id 1 :script_id "b" :street "Oak" :active 1}] (rows db)) "moved")
    (import/save! db (export 3))
    (is (= [{:id 1 :script_id "b" :street "Oak" :active 0}] (rows db)) "gone, but kept")
    (import/save! db (export 4 ["a" "protection_gap" "Oak" 44.90 44.92]))
    (is (= [{:id 1 :script_id "a" :street "Oak" :active 1}] (rows db)) "back with the same ID")
    (is (empty? (reviews db)))))

(deftest questions-are-saved
  (let [db (new-db)]
    (import/save! db (export 1 ["a" "protection_gap" "Oak" 44.90 44.92] ["b" "protection_gap" "Ash" 44.95 44.97]))
    (import/save! db (export 2 ["c" "protection_gap" "Elm" 44.90 44.92] ["d" "missing_link" "Ash" 44.95 44.97]))
    (is (= [[1 "Elm" 1] [2 "Ash" 0] [3 "Ash" 1]] (map (juxt :id :street :active) (rows db))))
    (is (= [1 3] (reviews db)) "one renamed, one changed type")))

(defn- decide! [db action until]
  (jdbc/execute! db ["insert into decisions (gap_id, action, reason, review_on, location, created_at)
                      values (1, ?, 'Being rebuilt', ?, '', '')" action until]))

(defn- hidden [db]
  (jdbc/execute! db ["select gap_id, reason, review_on from hidden_gaps order by gap_id"] import/plain))

(defn- split!
  "Saves one gap, makes these decisions about it, then saves an export where it's in two pieces."
  [& decisions]
  (let [db (new-db)]
    (import/save! db (export 1 ["a" "protection_gap" "Oak" 44.90 44.95]))
    (doseq [[action until] decisions] (decide! db action until))
    (import/save! db (export 2 ["long" "protection_gap" "Oak" 44.92 44.95] ["short" "protection_gap" "Oak" 44.90 44.91]))
    (is (= [[1 "long"] [2 "short"]] (map (juxt :id :script_id) (rows db))) "the longest piece keeps the ID")
    db))

(deftest pieces-of-a-hidden-gap-start-hidden
  (let [db (split! ["hide" "2999-01-01"])]
    (is (= [{:gap_id 1 :reason "Being rebuilt" :review_on "2999-01-01"}
            {:gap_id 2 :reason "Being rebuilt" :review_on "2999-01-01"}] (hidden db)))
    (is (= [2] (reviews db)) "and I'm asked about it"))
  (is (= [1 2] (map :gap_id (hidden (split! ["hide" nil])))) "with no end date"))

(deftest pieces-of-other-gaps-show
  (doseq [decisions [[] [["hide" nil] ["show" nil]] [["hide" "2020-01-01"]]]]
    (let [db (apply split! decisions)]
      (is (empty? (hidden db)) (str "after " decisions))
      (is (empty? (reviews db)) (str "after " decisions)))))

(deftest only-newer-exports
  (let [db (new-db)
        file (export 2 ["a" "protection_gap" "Oak" 44.90 44.92])]
    (import/save! db file)
    (is (thrown-with-msg? Exception #"isn't newer" (import/save! db file)))
    (is (thrown-with-msg? Exception #"isn't newer" (import/save! db (export 1))))))

(deftest all-or-nothing
  (let [db (new-db)]
    (import/save! db (export 1 ["a" "protection_gap" "Oak" 44.90 44.92]))
    (is (thrown? Exception (import/save! db (export 2 ["b" "nonsense" "Elm" 44.95 44.97]))))
    (is (= [{:id 1 :script_id "a" :street "Oak" :active 1}] (rows db)) "nothing changed")
    (is (= [{:last_run "2026-01-01T00:00:00Z"}] (jdbc/execute! db ["select last_run from cities"] import/plain)))))

(deftest adds-new-columns-to-an-older-database
  (let [db (new-db)]
    (import/save! db (export 1 ["a" "protection_gap" "Oak" 44.90 44.92]))
    (doseq [sql ["drop view shown_gaps" "alter table gaps drop column stress"]]
      (jdbc/execute! db [sql]))
    (dotimes [_ 2] (db/create-tables! db))  ; the second time, there's nothing to do
    (is (= [{:id 1 :script_id "a" :street "Oak" :active 1}] (rows db)) "nothing lost")
    (is (= [{:stress nil}] (jdbc/execute! db ["select stress from shown_gaps"] import/plain)))))

(deftest saves-the-stress-rating
  (let [db (new-db)
        file (export 1 ["a" "protection_gap" "Oak" 44.90 44.92])]
    (spit file (json/write-str (assoc-in (json/read-str (slurp file)) ["features" 0 "properties" "stress"] 3)))
    (.setLastModified file (.toEpochMilli (java.time.Instant/parse "2026-01-02T00:00:00Z")))
    (import/save! db file)
    (is (= [{:stress 3}] (jdbc/execute! db ["select stress from gaps"] import/plain)))))

(deftest old-databases-learn-about-short-breaks
  (let [db (db/connect (str (temp-file ".db")))
        everything (fn [] (for [table ["cities" "gaps" "responses" "decisions" "reviews" "hidden_gaps"]]
                            (jdbc/execute! db [(str "select * from " table)] import/plain)))]
    (doseq [sql (concat ["create table gaps (id integer primary key, city_id integer not null references cities (id),
                            script_id text not null, type text not null check (type in ('protection_gap', 'dead_end')),
                            status text, street text, cross_streets text, miles real, shape text not null,
                            active integer not null default 1, last_seen text not null, stress integer,
                            unique (city_id, script_id)) strict"]
                        db/tables db/views
                        ["insert into cities values (1, 'Minneapolis', 'minneapolis', '2026-01-01T00:00:00Z')"
                         "insert into gaps (id, city_id, script_id, type, street, shape, last_seen, stress)
                          values (7, 1, 'a', 'dead_end', 'Oak', '{\"type\": \"Point\", \"coordinates\": [-93.27, 44.90]}', '', 3)"
                         "insert into responses (gap_id, visitor, answer, comment, location, data_version, created_at)
                          values (7, 'v', 'yes', 'Scary', '', '', '')"
                         "insert into decisions (gap_id, action, location, created_at) values (7, 'hide', '', '')"
                         "insert into reviews (gap_id, reason, created_at) values (7, 'Check', '')"])]
      (jdbc/execute! db [sql]))
    (let [before (everything)]
      (dotimes [_ 2] (db/create-tables! db))
      (is (= before (everything)) "nothing lost or changed"))
    (is (thrown? java.sql.SQLException (jdbc/execute! db ["delete from gaps"])) "answers still protect their gap")
    (import/save! db (export 2 ["b" "short_break" "Oak" 44.90 44.901]))
    (is (= [[7 "Oak" 0] [8 "Oak" 1]] (map (juxt :id :street :active) (rows db))))
    (is (= [7 8] (reviews db)) "asks whether the old feedback still matters")))
