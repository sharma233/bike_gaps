(ns bike-gaps.server
  (:require [bike-gaps.db :as db]
            [bike-gaps.feedback :as feedback]
            [bike-gaps.gaps :as gaps]
            [bike-gaps.views :as views]
            [reitit.ring :as ring]
            [ring.adapter.jetty :as jetty]
            [ring.middleware.cookies :refer [wrap-cookies]]
            [ring.middleware.params :refer [wrap-params]]))

(defn- html [body]
  {:status 200
   :headers {"Content-Type" "text/html; charset=utf-8"
             "Cache-Control" "private, no-cache"}  ; pages can include a visitor's own answer
   :body body})

(defn- visitor
  "The ID in this visitor's cookie. They only have one once they've answered something."
  [request]
  (get-in request [:cookies "visitor" :value]))

(defn- home [_] (html (views/home)))

(defn- gap-list [{:keys [query-params]}]
  (let [type (get query-params "type")]
    (html (views/fragment (views/gap-list (when (views/info type) type))))))

(defn- find-gap [{{:keys [id]} :path-params :as request}]
  (when-let [gap (some-> (parse-long id) gaps/by-id)]
    (assoc gap :feedback (feedback/summary (:id gap) (visitor request)))))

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

(defn- question [gap visitor]
  (html (views/fragment (views/question (assoc gap :feedback (feedback/summary (:id gap) visitor))))))

(defn- refuse
  "A response if this isn't a tap on a current gap from our own site, or nil if it's fine.
  Only htmx sends the hx-request header, and other websites can't fake it."
  [request gap]
  (cond
    (not (get-in request [:headers "hx-request"])) {:status 403 :body "Please answer from the site"}
    (not= 1 (:active gap)) {:status 404 :body "No such gap"}))

(defn- answer
  "Saves an answer, and gives the visitor a cookie so they can change it later."
  [{{:keys [answer]} :path-params :as request}]
  (let [gap (find-gap request)]
    (or (refuse request gap)
        (when-not (feedback/info answer) {:status 404 :body "No such answer"})
        (let [visitor (or (visitor request) (feedback/new-visitor))]
          (feedback/answer! gap visitor answer)
          (assoc (question gap visitor)
                 :cookies {"visitor" {:value visitor :path "/" :max-age (* 60 60 24 365)
                                      :http-only true :same-site :lax}})))))

(defn- reason
  "Saves the reason for an answer. It has to be one that goes with the answer they gave."
  [{{:keys [reason]} :path-params :as request}]
  (let [gap (find-gap request)
        answered (get-in gap [:feedback :mine :answer])
        reasons (map first (:reasons (feedback/info answered)))]
    (or (refuse request gap)
        (when-not (some #{reason} reasons) {:status 404 :body "No such reason"})
        (do (feedback/reason! (:id gap) (visitor request) reason)
            (question gap (visitor request))))))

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
     ["/gap/:id/answer/:answer" {:post answer}]
     ["/gap/:id/reason/:reason" {:post reason}]
     ["/panel/:id" {:get panel}]
     ["/more/:type" {:get more}]
     ["/gaps.geojson" {:get gap-shapes}]
     ["/lanes.geojson" {:get lanes}]
     ["/assets/*" (ring/create-resource-handler)]])
   (ring/create-default-handler)
   {:middleware [wrap-params wrap-cookies]}))

(defn -main []
  (db/create-tables! @db/database)
  (println "http://localhost:3000 with" (gaps/total) "gaps")
  (jetty/run-jetty app {:host "127.0.0.1" :port 3000}))
