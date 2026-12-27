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
  (if-let [found (gaps/by-id id)]
    (html (views/fragment (views/panel found)))
    {:status 404 :headers {"Content-Type" "text/plain"} :body "No such gap"}))

(defn- more [{{:keys [type]} :path-params}]
  (if (views/info type)
    (html (views/fragment (views/more-gaps type)))
    {:status 404 :headers {"Content-Type" "text/plain"} :body "No such type"}))

(defn- geojson [file]
  (fn [_]
    {:status 200
     :headers {"Content-Type" "application/geo+json"}
     :body (java.io.File. file)}))

(def app
  (ring/ring-handler
   (ring/router
    [["/" {:get home}]
     ["/gaps" {:get gap-list}]
     ["/gaps/:id" {:get gap}]
     ["/more/:type" {:get more}]
     ["/gaps.geojson" {:get (geojson gaps/file)}]
     ["/lanes.geojson" {:get (geojson gaps/lanes-file)}]
     ["/assets/*" (ring/create-resource-handler)]])
   (ring/create-default-handler)
   {:middleware [wrap-params]}))

(defn -main []
  (println "http://localhost:3000 with" (count @gaps/all) "gaps")
  (jetty/run-jetty app {:host "127.0.0.1" :port 3000}))
