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

(defn- find-gap [{{:keys [id]} :path-params}]
  (some-> (parse-long id) gaps/by-id))

(defn- gap-page [request]
  (if-let [gap (find-gap request)]
    (html (views/gap-page gap))
    (assoc (html (views/not-found)) :status 404)))

(defn- panel
  "One gap's details, for htmx. The extra header has htmx put the gap's own link in the address bar."
  [request]
  (if-let [gap (find-gap request)]
    (assoc-in (html (views/fragment (views/panel gap)))
              [:headers "HX-Replace-Url"] (str "/gap/" (:id gap)))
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
     ["/gap/:id" {:get gap-page}]
     ["/panel/:id" {:get panel}]
     ["/more/:type" {:get more}]
     ["/gaps.geojson" {:get gap-shapes}]
     ["/lanes.geojson" {:get lanes}]
     ["/assets/*" (ring/create-resource-handler)]])
   (ring/create-default-handler)
   {:middleware [wrap-params]}))

(defn -main []
  (println "http://localhost:3000 with" (gaps/total) "gaps")
  (jetty/run-jetty app {:host "127.0.0.1" :port 3000}))
