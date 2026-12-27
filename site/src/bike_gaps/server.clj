(ns bike-gaps.server
  (:require [bike-gaps.gaps :as gaps]
            [bike-gaps.views :as views]
            [reitit.ring :as ring]
            [ring.adapter.jetty :as jetty]
            [ring.middleware.params :refer [wrap-params]]))

(defn- html [body]
  {:status 200 :headers {"Content-Type" "text/html; charset=utf-8"} :body body})

(defn- home [_] (html (views/home)))

(defn- gap-list [{:keys [query-params]}]
  (let [type (get query-params "type")]
    (html (views/fragment (views/gap-list (when (views/info type) type))))))

(defn- gap [{{:keys [id]} :path-params}]
  (if-let [found (some-> (parse-long id) gaps/by-id)]
    (html (views/fragment (views/panel found)))
    {:status 404 :headers {"Content-Type" "text/plain"} :body "No such gap"}))

(defn- more [{{:keys [type]} :path-params}]
  (if (views/info type)
    (html (views/fragment (views/more-gaps type)))
    {:status 404 :headers {"Content-Type" "text/plain"} :body "No such type"}))

(defn- geojson [body]
  {:status 200 :headers {"Content-Type" "application/geo+json"} :body body})

(defn- gap-shapes [_] (geojson (gaps/geojson)))

(defn- lanes [_] (geojson (java.io.File. gaps/lanes-file)))

(def app
  (ring/ring-handler
   (ring/router
    [["/" {:get home}]
     ["/gaps" {:get gap-list}]
     ["/gaps/:id" {:get gap}]
     ["/more/:type" {:get more}]
     ["/gaps.geojson" {:get gap-shapes}]
     ["/lanes.geojson" {:get lanes}]
     ["/assets/*" (ring/create-resource-handler)]])
   (ring/create-default-handler)
   {:middleware [wrap-params]}))

(defn -main []
  (println "http://localhost:3000 with" (gaps/total) "gaps")
  (jetty/run-jetty app {:host "127.0.0.1" :port 3000}))
