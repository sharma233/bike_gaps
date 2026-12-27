(ns bike-gaps.gaps
  "Loads the gaps that bike_gaps.py exports. SQLite will replace this later."
  (:require [clojure.data.json :as json]))

(def file "../minneapolis_gaps.geojson")
(def lanes-file "../minneapolis_lanes.geojson")

(defn- longest-first [gaps]
  (sort-by (juxt #(- (or (:miles %) 0)) :street) gaps))

(def all
  (delay (->> (json/read-str (slurp file) :key-fn keyword)
              :features
              (map :properties)
              longest-first)))

(defn of-type
  "Gaps of one type, or every gap if type is nil."
  [type]
  (if type (filter #(= type (:type %)) @all) @all))

(defn by-id [id]
  (first (filter #(= id (:script_id %)) @all)))

(defn top
  "Returns n gaps of type"
  [n type]
  (take n (of-type type)))
