(ns bike-gaps.gaps
  "Reads gaps from the database."
  (:require [bike-gaps.db :as db]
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

(defn by-id [id]
  (first (query "select * from gaps where id = ?" id)))

(defn geojson
  "Every gap as GeoJSON text, for the map."
  []
  (json/write-str
   {:type "FeatureCollection"
    :features (for [{:keys [id type status shape]} (query "select id, type, status, shape from gaps where active = 1")]
                {:type "Feature"
                 :properties {:id id :type type :status status}
                 :geometry (json/read-str shape)})}))
