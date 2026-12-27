(ns bike-gaps.gaps
  "Reads gaps from the database."
  (:require [bike-gaps.db :refer [query]]
            [bike-gaps.matching :as matching]
            [bike-gaps.settings :as settings]
            [clojure.data.json :as json]))

(def lanes-file (settings/data-file "minneapolis_lanes.geojson"))

(defn total
  "How many gaps there are, in all or of one type."
  ([] (:n (first (query "select count(*) as n from shown_gaps"))))
  ([type] (:n (first (query "select count(*) as n from shown_gaps where type = ?" type)))))

(defn top
  "The first n gaps of one type: the most stressful streets first, then the longest.
  Dead ends have no length, so they go by street name."
  [n type]
  (query "select id, type, status, street, cross_streets, miles, stress
          from shown_gaps
          where type = ?
          order by stress desc, miles desc, street, id
          limit ?"
         type n))

(defn of-type
  "Every gap of one type, in the same order as top."
  [type]
  (top -1 type))  ; to SQLite, a limit of -1 means no limit

(defn- add-box [gap]
  (assoc gap :box (matching/box (json/read-str (:shape gap) :key-fn keyword))))

(defn location
  "The middle of a gap's box, as \"latitude,longitude\"."
  [{:keys [box]}]
  (let [middle (fn [a b] (/ (+ (a box) (b box)) 2))]
    (format "%.5f,%.5f" (middle :south :north) (middle :west :east))))

(defn- now-there
  "Up to 5 current gaps in the same spot as one that's gone, starting with the same street."
  [gone]
  (->> (query "select * from shown_gaps")
       (map add-box)
       (filter #(matching/touching? gone %))
       (sort-by (fn [gap] [(not= (:street gone) (:street gap))
                           (- (matching/likeness (:box gone) (:box gap)))]))
       (take 5)))

(defn by-id
  "One gap, or nil. If it's hidden, :hidden has the decision.
  If it's no longer in our data, :now-there has the current gaps in its place."
  [id]
  (when-let [gap (some-> (first (query "select * from gaps where id = ?" id)) add-box)]
    (if (= 1 (:active gap))
      (assoc gap :hidden (first (query "select * from hidden_gaps where gap_id = ?" id)))
      (assoc gap :now-there (now-there gap)))))

(defn geojson
  "Every gap as GeoJSON text, for the map."
  []
  (json/write-str
   {:type "FeatureCollection"
    :features (for [{:keys [id type stress shape]} (query "select id, type, stress, shape from shown_gaps")]
                {:type "Feature"
                 :properties {:id id :type type :stress stress}
                 :geometry (json/read-str shape)})}))
