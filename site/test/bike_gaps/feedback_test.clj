(ns bike-gaps.feedback-test
  (:require [bike-gaps.db :as db]
            [bike-gaps.feedback :as feedback]
            [bike-gaps.test-db :refer [oak elm with-new-db]]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each with-new-db)

(defn- counts [gap-id] (:counts (feedback/summary gap-id nil)))
(defn- mine [gap-id visitor] (:mine (feedback/summary gap-id visitor)))

(deftest counts-each-answer
  (feedback/answer! oak "ann" "yes")
  (feedback/answer! oak "bo" "yes")
  (feedback/answer! oak "cy" "no")
  (feedback/answer! elm "ann" "unsure")
  (is (= {"yes" 2 "no" 1} (counts 1)))
  (is (= {"unsure" 1} (counts 2)))
  (is (= "no" (:answer (mine 1 "cy"))))
  (is (nil? (mine 2 nil))))

(deftest answering-again-replaces
  (feedback/answer! oak "ann" "yes")
  (feedback/answer! oak "ann" "no")
  (is (= {"no" 1} (counts 1)))
  (is (= "no" (:answer (mine 1 "ann")))))

(deftest reasons-go-with-the-answer
  (let [mine #(select-keys (mine 1 "ann") [:answer :reason])]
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

(defn- others-see [] (:comments (feedback/summary 1 "someone-else")))

(deftest comments-wait-for-approval
  (feedback/answer! oak "ann" "yes")
  (feedback/comment! 1 "ann" "Scary at rush hour")
  (let [[{:keys [id commented_at street]}] (feedback/comments "waiting")]
    (is (= "Oak" street))
    (is (empty? (others-see)))
    (feedback/moderate! id commented_at "approved")
    (is (= ["Scary at rush hour"] (others-see)))
    (is (empty? (:comments (feedback/summary 1 "ann"))) "your own is in the box instead")
    (feedback/comment! 1 "ann" "Scary at rush hour")
    (is (= 1 (count (others-see))) "sending it again unchanged keeps it approved")
    (Thread/sleep 5)
    (feedback/comment! 1 "ann" "Buy my bikes")
    (is (empty? (others-see)) "an edit waits again")
    (feedback/moderate! id commented_at "approved")
    (is (empty? (others-see)) "approving the old version doesn't approve the new one")
    (feedback/comment! 1 "ann" "")
    (is (empty? (feedback/comments "waiting")) "an empty one is removed")))
