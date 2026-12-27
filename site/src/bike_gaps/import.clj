(ns bike-gaps.import
  "Loads the gaps that bike_gaps.py exports into the database.
  First load only: matching gaps from a later run isn't built yet."
  (:require [bike-gaps.db :as db]
            [bike-gaps.gaps :as gaps]
            [clojure.data.json :as json]
            [clojure.java.io :as io]
            [next.jdbc :as jdbc]
            [next.jdbc.sql :as sql]))

(def city {:name "Minneapolis" :slug "minneapolis"})

(defn- exported-at
  "When the script wrote this file, such as 2026-12-26T16:01:02Z."
  [file]
  (-> (io/file file) .lastModified java.time.Instant/ofEpochMilli
      (.truncatedTo java.time.temporal.ChronoUnit/SECONDS) str))

(defn- gap-row
  "Turns one GeoJSON feature into a row for the gaps table."
  [city-id run {:keys [properties geometry]}]
  (-> (select-keys properties [:script_id :type :status :street :cross_streets :miles])
      (assoc :city_id city-id
             :shape (json/write-str geometry)
             :last_seen run)))

(defn first-load!
  "Adds the city and its gaps. Either everything is saved or nothing is. Returns how many gaps."
  [db file]
  (let [features (:features (json/read-str (slurp file) :key-fn keyword))
        run (exported-at file)]
    (jdbc/with-transaction [tx db]
      (when (seq (sql/find-by-keys tx :cities {:slug (:slug city)}))
        (throw (ex-info (str (:name city) " is already loaded, and updating it isn't built yet.") {})))
      (sql/insert! tx :cities (assoc city :last_run run))
      (let [city-id (:cities/id (first (sql/find-by-keys tx :cities {:slug (:slug city)})))]
        (doseq [feature features]
          (sql/insert! tx :gaps (gap-row city-id run feature)))))
    (count features)))

(defn -main []
  (let [db (db/connect db/file)]
    (db/create-tables! db)
    (try
      (println "Loaded" (first-load! db gaps/file) "gaps into" db/file)
      (catch clojure.lang.ExceptionInfo e
        (println (ex-message e))
        (System/exit 1)))))
