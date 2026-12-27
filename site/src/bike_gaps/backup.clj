(ns bike-gaps.backup
  "Dated copies of the database. clojure -M:backup makes one, and so does saving an import.
  To restore: stop everything that uses the database, move all the bike_gaps.db files aside,
  including -wal and -shm, then copy a backup to bike_gaps.db."
  (:require [bike-gaps.db :as db]
            [bike-gaps.settings :as settings]
            [clojure.java.io :as io]
            [next.jdbc :as jdbc]))

(def folder (settings/data-file "backups"))
(def how-many 30)

(defn- backups
  "The backups in a folder, newest first. Only files named like ours, so nothing else gets deleted."
  [folder]
  (->> (.listFiles (io/file folder))
       (filter #(re-matches #"\d{4}-\d\d-\d\dT\d{6}\.\d{3}Z\.db" (.getName %)))
       (sort-by #(.getName %))
       reverse))

(defn- new-name []
  (.format (java.time.format.DateTimeFormatter/ofPattern "yyyy-MM-dd'T'HHmmss.SSS'Z.db'")
           (java.time.ZonedDateTime/now java.time.ZoneOffset/UTC)))

(defn backup!
  "Copies the database, even while the site is using it, then deletes all but the newest few copies.
  Returns the new file."
  [db folder]
  (let [file (io/file folder (new-name))
        unfinished (io/file folder (str (.getName file) ".unfinished"))]
    (io/make-parents file)
    (jdbc/execute! db ["vacuum into ?" (str unfinished)])
    (when-not (.renameTo unfinished file)  ; only a finished copy gets a backup's name
      (throw (ex-info (str "Couldn't save " file) {})))
    (doseq [old (drop how-many (backups folder))]
      (io/delete-file old))
    file))

(defn -main []
  (if (.exists (io/file db/file))
    (println "Saved" (str (backup! (db/connect db/file) folder)))
    (do (println "There's no database to back up yet.")
        (System/exit 1))))
