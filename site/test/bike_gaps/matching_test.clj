(ns bike-gaps.matching-test
  (:require [bike-gaps.matching :refer [compare-gaps]]
            [clojure.test :refer [deftest is]]))

(defn- line
  "A gap running north along one street, from one latitude to another."
  [script-id street south north & {:as extra}]
  (merge {:script_id script-id :type "protection_gap" :street street :active 1
          :miles (* 69 (- north south))
          :shape {:type "LineString" :coordinates [[-93.27 south] [-93.27 north]]}}
         extra))

(defn- ids [pairs] (map #(map :script_id %) pairs))

(deftest same-script-id
  (is (= [["a" "a"]] (ids (:same (compare-gaps [(line "a" "Oak" 44.90 44.92)] [(line "a" "Oak" 44.90 44.92)]))))))

(deftest moved-a-little
  (is (= [["a" "b"]] (ids (:moved (compare-gaps [(line "a" "Oak" 44.90 44.92)] [(line "b" "Oak" 44.901 44.921)]))))))

(deftest far-apart-on-the-same-street
  (let [result (compare-gaps [(line "a" "Oak" 44.90 44.92)] [(line "b" "Oak" 44.95 44.97)])]
    (is (empty? (:moved result)))
    (is (= ["a"] (map :script_id (:gone result))))
    (is (= ["b"] (map :script_id (:new result))))))

(deftest split-keeps-the-longest-piece
  (let [result (compare-gaps [(line "a" "Oak" 44.90 44.95)]
                             [(line "short" "Oak" 44.90 44.91) (line "long" "Oak" 44.92 44.95)])]
    (is (= [["a" "long"]] (ids (:moved result))))
    (is (= [["short" "a"]] (map (juxt :script_id (comp :script_id :split-from)) (:new result))))))

(deftest merge-keeps-the-longest-gap
  (let [result (compare-gaps [(line "short" "Oak" 44.90 44.91) (line "long" "Oak" 44.92 44.95)]
                             [(line "both" "Oak" 44.90 44.95)])]
    (is (= [["long" "both"]] (ids (:moved result))))
    (is (= [["short" "both"]] (map (juxt :script_id (comp :script_id :merged-into)) (:gone result))))))

(deftest renamed-street
  (let [result (compare-gaps [(line "a" "Oak" 44.90 44.92)] [(line "b" "Elm" 44.90 44.92)])]
    (is (= [["a" "b"]] (ids (:renamed result))))
    (is (empty? (:gone result)))
    (is (empty? (:new result)))))

(deftest changed-type
  (let [result (compare-gaps [(line "a" "Oak" 44.90 44.92)] [(line "b" "Oak" 44.90 44.92 :type "missing_link")])]
    (is (= ["a"] (map :script_id (:gone result))))
    (is (= ["a"] (map :script_id (:replaces (first (:new result))))))))

(deftest inactive-gaps
  (let [old (line "a" "Oak" 44.90 44.92 :active 0)]
    (is (= [["a" "b"]] (ids (:moved (compare-gaps [old] [(line "b" "Oak" 44.90 44.921)])))) "can come back")
    (is (empty? (:gone (compare-gaps [old] []))) "don't go twice")))
