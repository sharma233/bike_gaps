(ns bike-gaps.feedback-test
  (:require [bike-gaps.db :as db]
            [bike-gaps.feedback :as feedback]
            [bike-gaps.test-db :refer [oak elm with-new-db]]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each with-new-db)

(deftest counts-each-answer
  (feedback/answer! oak "ann" "yes")
  (feedback/answer! oak "bo" "yes")
  (feedback/answer! oak "cy" "no")
  (feedback/answer! elm "ann" "unsure")
  (is (= {:counts {"yes" 2 "no" 1} :mine {:answer "no" :reason nil}} (feedback/summary 1 "cy")))
  (is (= {:counts {"unsure" 1} :mine nil} (feedback/summary 2 nil))))

(deftest answering-again-replaces
  (feedback/answer! oak "ann" "yes")
  (feedback/answer! oak "ann" "no")
  (is (= {:counts {"no" 1} :mine {:answer "no" :reason nil}} (feedback/summary 1 "ann"))))

(deftest reasons-go-with-the-answer
  (let [mine #(:mine (feedback/summary 1 "ann"))]
    (feedback/answer! oak "ann" "yes")
    (feedback/reason! 1 "ann" "avoid")
    (is (= {:answer "yes" :reason "avoid"} (mine)))
    (feedback/answer! oak "ann" "yes")
    (is (= {:answer "yes" :reason "avoid"} (mine)) "same answer keeps it")
    (feedback/answer! oak "ann" "no")
    (is (= {:answer "no" :reason nil} (mine)) "a new answer clears it")))

(deftest answers-cannot-be-linked
  (feedback/answer! oak "ann" "yes")
  (feedback/answer! elm "ann" "yes")
  (let [visitors (map :visitor (db/query "select visitor from responses"))]
    (is (= 2 (count (set visitors))))
    (is (not-any? #{"ann"} visitors))))

(deftest keeps-what-the-gap-looked-like
  (feedback/answer! oak "ann" "yes")
  (is (= [{:street "Oak" :location "44.91000,-93.27000" :data_version "2026-01-01"}]
         (db/query "select street, location, data_version from responses"))))
