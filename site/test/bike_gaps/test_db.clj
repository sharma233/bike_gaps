(ns bike-gaps.test-db
  "A throwaway database with two gaps in it, and no limits used up."
  (:require [bike-gaps.db :as db]
            [bike-gaps.limits :as limits]))

(def oak {:id 1 :street "Oak" :last_seen "2026-01-01" :box {:west -93.28 :east -93.26 :south 44.90 :north 44.92}})
(def elm (assoc oak :id 2 :street "Elm"))

(def shape "{\"type\": \"LineString\", \"coordinates\": [[-93.28, 44.90], [-93.26, 44.92]]}")

(defn with-new-db [run-test]
  (let [file (doto (java.io.File/createTempFile "bike-gaps" ".db") .deleteOnExit)]
    (with-redefs [db/database (delay (db/connect (str file)))
                  limits/counts (atom {})]
      (db/create-tables! @db/database)
      (db/query "insert into cities values (1, 'Test', 'test', '2026-01-01')")
      (doseq [{:keys [id street]} [oak elm]]
        (db/query "insert into gaps (id, city_id, script_id, type, street, shape, last_seen)
                   values (?, 1, ?, 'dead_end', ?, ?, '2026-01-01')" id street street shape))
      (run-test))))
