(ns bike-gaps.gaps
  "Reads gaps from the database."
  (:require [bike-gaps.db :as db]
            [bike-gaps.matching :as matching]
            [clojure.data.json :as json]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs]))

(def lanes-file "../minneapolis_lanes.geojson")

(def ^:private database (delay (db/connect db/file)))

(defn- query
  "Runs some SQL and returns a list of maps, such as {:street \"Oak Street\"}."
  [sql & values]
  (jdbc/execute! @database (into [sql] values) {:builder-fn rs/as-unqualified-maps}))

(defn total
  "How many gaps there are, in all or of one type."
  ([] (:n (first (query "select count(*) as n from gaps where active = 1"))))
  ([type] (:n (first (query "select count(*) as n from gaps where active = 1 and type = ?" type)))))

(defn top
  "The first n gaps of one type, longest first. Dead ends have no length, so they go by street name."
  [n type]
  (query "select id, type, status, street, cross_streets, miles
          from gaps
          where active = 1 and type = ?
          order by miles desc, street, id
          limit ?"
         type n))

(defn of-type
  "Every gap of one type, in the same order as top."
  [type]
  (top -1 type))  ; to SQLite, a limit of -1 means no limit

(defn- add-box [gap]
  (assoc gap :box (matching/box (json/read-str (:shape gap) :key-fn keyword))))

(defn- now-there
  "Up to 5 current gaps in the same spot as one that's gone, starting with the same street."
  [gone]
  (->> (query "select * from gaps where active = 1")
       (map add-box)
       (filter #(matching/touching? gone %))
       (sort-by (fn [gap] [(not= (:street gone) (:street gap))
                           (- (matching/likeness (:box gone) (:box gap)))]))
       (take 5)))

(defn by-id
  "One gap, or nil. If it's no longer in our data, :now-there has the current gaps in its place."
  [id]
  (when-let [gap (some-> (first (query "select * from gaps where id = ?" id)) add-box)]
    (if (= 1 (:active gap))
      gap
      (assoc gap :now-there (now-there gap)))))

(defn geojson
  "Every gap as GeoJSON text, for the map."
  []
  (json/write-str
   {:type "FeatureCollection"
    :features (for [{:keys [id type status shape]} (query "select id, type, status, shape from gaps where active = 1")]
                {:type "Feature"
                 :properties {:id id :type type :status status}
                 :geometry (json/read-str shape)})}))
