(ns bike-gaps.import
  "Brings the gaps that bike_gaps.py exports into the database.
  clojure -M:import shows what would change, and clojure -M:import save saves it."
  (:require [bike-gaps.backup :as backup]
            [bike-gaps.db :as db]
            [bike-gaps.matching :as matching]
            [bike-gaps.settings :as settings]
            [clojure.data.json :as json]
            [clojure.java.io :as io]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs]
            [next.jdbc.sql :as sql]))

(def file (settings/data-file "minneapolis_gaps.geojson"))

(def city {:name "Minneapolis" :slug "minneapolis"})

(def plain {:builder-fn rs/as-unqualified-maps})

;; Reading

(defn- exported-at
  "When the script wrote this file, such as 2026-12-26T16:01:02Z."
  [file]
  (-> (io/file file) .lastModified java.time.Instant/ofEpochMilli
      (.truncatedTo java.time.temporal.ChronoUnit/SECONDS) str))

(defn- exported-gaps [file]
  (for [{:keys [properties geometry]} (:features (json/read-str (slurp file) :key-fn keyword))]
    (assoc (select-keys properties [:script_id :type :status :street :cross_streets :miles])
           :shape geometry)))

(defn- find-city [db]
  (first (sql/find-by-keys db :cities {:slug (:slug city)} plain)))

(defn- saved-gaps
  "Every gap we have for a city, including inactive ones, since those can come back."
  [db city-id]
  (for [gap (sql/find-by-keys db :gaps {:city_id city-id} plain)]
    (update gap :shape json/read-str :key-fn keyword)))

(defn changes
  "What this export would change. Refuses one that isn't newer than the last."
  [db file]
  (let [{:keys [id last_run]} (find-city db)]
    (when (and last_run (<= (compare (exported-at file) last_run) 0))
      (throw (ex-info (str "This export isn't newer than the last one loaded (" last_run ").") {})))
    (matching/compare-gaps (if id (saved-gaps db id) []) (exported-gaps file))))

;; Things for a person to check

(defn- rename-question [[old new]]
  (str "Street name changed from " (:street old) " to " (:street new) ". Is it the same gap?"))

(defn- replace-question [{:keys [replaces]}]
  (str "This took the place of a different type of gap: "
       (apply str (interpose ", " (map #(str (:type %) " " (:id %)) replaces)))
       ". Does its old feedback still matter?"))

;; Saving

(defn- row [gap city-id run]
  (-> (select-keys gap [:script_id :type :status :street :cross_streets :miles :shape])
      (update :shape json/write-str)
      (assoc :city_id city-id :active 1 :last_seen run)))

(defn save!
  "Saves an export. Either all of it is saved or none of it is. Returns what changed."
  [db file]
  (let [run (exported-at file)]
    (jdbc/with-transaction [tx db]
      (let [{:keys [same moved renamed gone new] :as result} (changes tx file)
            _ (if (find-city tx)
                (sql/update! tx :cities {:last_run run} {:slug (:slug city)})
                (sql/insert! tx :cities (assoc city :last_run run)))
            city-id (:id (find-city tx))
            review! (fn [gap-id reason]
                      (sql/insert! tx :reviews {:gap_id gap-id :reason reason :created_at run}))]
        (doseq [[old new] (concat same moved renamed)]
          (sql/update! tx :gaps (row new city-id run) {:id (:id old)}))
        (doseq [[old _ :as pair] renamed]
          (review! (:id old) (rename-question pair)))
        (doseq [old gone]
          (sql/update! tx :gaps {:active 0} {:id (:id old)}))
        (doseq [gap new]
          (sql/insert! tx :gaps (row gap city-id run))
          (when (seq (:replaces gap))
            (let [saved (first (sql/find-by-keys tx :gaps {:city_id city-id :script_id (:script_id gap)} plain))]
              (review! (:id saved) (replace-question gap)))))
        result))))

;; Running it

(defn- describe [{:keys [type street cross_streets]}]
  (str type ", " street (when cross_streets (str " (" cross_streets ")"))))

(defn- report [{:keys [same moved renamed gone new]}]
  (println (count same) "same," (count moved) "moved," (count renamed) "renamed,"
           (count gone) "gone," (count new) "new")
  (doseq [{:keys [id merged-into] :as old} gone]
    (println "  Gone:" id (describe old) (if merged-into "- now part of a longer gap" "")))
  (doseq [{:keys [split-from] :as gap} new :when split-from]
    (println "  Split from" (:id split-from) "-" (describe gap)))
  (doseq [[old _ :as pair] renamed]
    (println "  Check" (:id old) "-" (rename-question pair)))
  (doseq [gap new :when (seq (:replaces gap))]
    (println "  Check" (describe gap) "-" (replace-question gap))))

(defn -main [& [command]]
  (let [db (db/connect db/file)]
    (db/create-tables! db)
    (try
      (if (= command "save")
        (do (changes db file)  ; stops here if the export isn't newer
            (println "Backed up to" (str (backup/backup! db backup/folder)))
            (report (save! db file))
            (println "Saved."))
        (do (report (changes db file)) (println "Nothing saved yet. To save: clojure -M:import save")))
      (catch clojure.lang.ExceptionInfo e
        (println (ex-message e))
        (System/exit 1)))))
