(ns bike-gaps.backup-test
  (:require [bike-gaps.backup :as backup]
            [bike-gaps.db :as db]
            [bike-gaps.feedback :as feedback]
            [bike-gaps.test-db :refer [oak with-new-db]]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each with-new-db)

(defn- new-folder []
  (str (java.nio.file.Files/createTempDirectory "backups" (make-array java.nio.file.attribute.FileAttribute 0))))

(defn- everything
  "Every row of every table. doall reads them now: for is lazy, and would wait until they're needed."
  []
  (doall
   (for [table ["cities" "gaps" "reviews" "responses" "decisions" "shown_gaps"]]
     (db/query (str "select * from " table)))))

(deftest a-backup-can-be-restored
  (feedback/answer! oak "ann" "yes")
  (feedback/comment! 1 "ann" "Scary at rush hour")
  (let [before (everything)
        file (backup/backup! @db/database (new-folder))]
    (feedback/answer! oak "bo" "no")
    (is (not= before (everything)))
    (with-redefs [db/database (delay (db/connect (str file)))]
      (is (= before (everything)))
      (is (= [{:integrity_check "ok"}] (db/query "pragma integrity_check"))))))

(deftest keeps-the-newest
  (let [folder (new-folder)
        names #(set (map (fn [file] (.getName file)) (.listFiles (io/file folder))))]
    (doseq [name ["2020-01-01T000000.000Z.db" "2020-01-02T000000.000Z.db" "notes.db"]]
      (spit (io/file folder name) ""))
    (with-redefs [backup/how-many 2]
      (let [file (backup/backup! @db/database folder)]
        (is (= #{(.getName file) "2020-01-02T000000.000Z.db" "notes.db"} (names)))))))

(deftest a-failed-backup-says-so
  (let [file (java.io.File/createTempFile "not-a-folder" "")]
    (.deleteOnExit file)
    (is (thrown? Exception (backup/backup! @db/database (str file))))))
