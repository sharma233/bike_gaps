(ns bike-gaps.server
  (:require [bike-gaps.db :as db]
            [bike-gaps.decisions :as decisions]
            [bike-gaps.feedback :as feedback]
            [bike-gaps.gaps :as gaps]
            [bike-gaps.limits :as limits]
            [bike-gaps.login :as login]
            [bike-gaps.reviews :as reviews]
            [bike-gaps.settings :as settings]
            [bike-gaps.views :as views]
            [clojure.string :as str]
            [reitit.ring :as ring]
            [ring.adapter.jetty :as jetty]
            [ring.middleware.cookies :refer [wrap-cookies]]
            [ring.middleware.not-modified :refer [wrap-not-modified]]
            [ring.middleware.params :refer [wrap-params]]
            [ring.middleware.session :refer [wrap-session]]
            [ring.util.response :as response]))

(defn- html [body]
  {:status 200
   :headers {"Content-Type" "text/html; charset=utf-8"
             "Cache-Control" "private, no-cache"}  ; pages can include a visitor's own answer
   :body body})

(defn- visitor
  "The ID in this visitor's cookie. They only have one once they've answered something."
  [request]
  (get-in request [:cookies "visitor" :value]))

(defn- admin?
  "Whether I'm logged in. The session is kept on the server, so visitors can't edit it."
  [request]
  (boolean (get-in request [:session :admin])))

(defn- home [_] (html (views/home)))

(defn- gap-list [{:keys [query-params]}]
  (let [type (get query-params "type")]
    (html (views/fragment (views/gap-list (when (views/info type) type))))))

(defn- find-gap [{{:keys [id]} :path-params :as request}]
  (when-let [gap (some-> (parse-long id) gaps/by-id)]
    (assoc gap
           :feedback (feedback/summary (:id gap) (visitor request))
           :admin (admin? request))))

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
    (or (not= 1 (:active gap)) (:hidden gap)) {:status 404 :body "No such gap"}))

(defn- limited
  "Takes a handler, and gives back one that refuses anyone who's doing this too often."
  [kind handler]
  (fn [request]
    (if (limits/allow? kind (limits/address request))
      (handler request)
      {:status 429 :body "That’s a lot at once! Please wait a while and try again."})))

(def ^:private cookie-rules
  (cond-> {:http-only true :same-site :lax}
    settings/https? (assoc :secure true)))

(defn- answer
  "Saves an answer, and gives the visitor a cookie so they can change it later."
  [{{:keys [answer]} :path-params :as request}]
  (let [gap (find-gap request)]
    (or (refuse request gap)
        (when-not (feedback/info answer) {:status 404 :body "No such answer"})
        (let [visitor (or (visitor request) (feedback/new-visitor))]
          (feedback/answer! gap visitor answer)
          (assoc (question gap visitor)
                 :cookies {"visitor" (assoc cookie-rules :value visitor :path "/" :max-age (* 60 60 24 365))})))))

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

(defn- add-comment
  "Saves a comment from someone who has answered."
  [{:keys [form-params] :as request}]
  (let [gap (find-gap request)
        text (feedback/tidy (get form-params "comment"))]
    (or (refuse request gap)
        (when-not (get-in gap [:feedback :mine]) {:status 404 :body "Please answer first"})
        (when (> (count text) feedback/longest-comment) {:status 400 :body "That comment is too long"})
        (do (feedback/comment! (:id gap) (visitor request) text)
            (question gap (visitor request))))))

;; Only for me: hiding gaps and checking comments

(def ^:private refresh
  "Has htmx reload the page, since the list, the map and the counts all change."
  {:status 200 :headers {"HX-Refresh" "true"} :body ""})

(defn- refuse-admin
  "Like refuse, but also checks that it's me."
  [request found]
  (cond
    (not (admin? request)) {:status 403 :body "Please log in"}
    (not (get-in request [:headers "hx-request"])) {:status 403 :body "Please use the site"}
    (nil? found) {:status 404 :body "Not found"}))

(defn- future-date?
  "Whether this text is a real date after today."
  [text]
  (try (.isAfter (java.time.LocalDate/parse text) (java.time.LocalDate/now))
       (catch java.time.format.DateTimeParseException _ false)))

(defn- hide [{:keys [form-params] :as request}]
  (let [gap (find-gap request)
        reason (str/trim (get form-params "reason" ""))
        until (not-empty (get form-params "until"))]  ; a date left empty arrives as ""
    (or (refuse-admin request gap)
        (when (or (= "" reason) (and until (not (future-date? until))))
          {:status 400 :body "Needs a reason, and any date has to be after today"})
        (do (decisions/hide! gap reason until)
            refresh))))

(defn- show [request]
  (let [gap (find-gap request)]
    (or (refuse-admin request gap)
        (do (decisions/show! gap)
            refresh))))

(defn- login-page [request] (html (views/login (admin? request) nil)))

(defn- go [path] {:status 303 :headers {"Location" path} :body ""})

(defn- comments-page [request]
  (if (admin? request) (html (views/comments-page)) (go "/login")))

(defn- moderate
  "Approves or rejects a comment, then sends the lists as they are now.
  If the comment was edited in the meantime, that shows the new version, still waiting."
  [{{:keys [id status]} :path-params :keys [form-params] :as request}]
  (let [id (when (#{"approved" "rejected"} status) (parse-long id))]
    (or (refuse-admin request id)
        (do (feedback/moderate! id (get form-params "version") status)
            (html (views/fragment (views/comment-lists)))))))

(defn- reviews-page [request]
  (if (admin? request) (html (views/reviews-page)) (go "/login")))

(defn- finish-review [{{:keys [id]} :path-params :as request}]
  (let [id (parse-long id)]
    (or (refuse-admin request id)
        (do (reviews/done! id)
            (html (views/fragment (views/review-list)))))))

(defn- log-in [{:keys [form-params] :as request}]
  (cond
    (not (limits/allow? :login (limits/address request)))
    (assoc (html (views/login false "Too many tries. Please wait 15 minutes.")) :status 429)

    (login/correct? (get form-params "password"))
    (assoc (go "/login") :session {:admin true})

    :else
    (assoc (html (views/login false "That password isn’t right.")) :status 403)))

(defn- log-out [_] (assoc (go "/login") :session nil))

(defn- more [{{:keys [type]} :path-params}]
  (if (views/info type)
    (html (views/fragment (views/more-gaps type)))
    {:status 404 :headers {"Content-Type" "text/plain"} :body "No such type"}))

(defn- geojson [response]
  (update response :headers assoc
          "Content-Type" "application/geo+json"
          "Cache-Control" "no-cache"))

(defn- gap-shapes [_] (geojson (response/response (gaps/geojson))))

(defn- lanes [_]
  (if-let [file (response/file-response gaps/lanes-file)]
    (geojson file)
    {:status 404 :headers {"Content-Type" "text/plain"} :body "No lanes yet"}))

(defn- health [_]
  (let [n (gaps/total)]
    {:status (if (<= n 0) 503 200)
     :headers {"Content-Type" "text/plain"}
     :body (if (<= n 0) "Error" (str n " gaps"))}))

;; Files
(defn- wrap-caching
  "Files in vendor have their version in their name, so browsers can keep them for a year.
  Ours can change any time, so no-cache has browsers check for a newer one each time."
  [handler]
  (fn [request]
    (some-> (handler request)
            (assoc-in [:headers "Cache-Control"]
                      (if (str/starts-with? (:uri request) "/assets/vendor/")
                        "public, max-age=31536000, immutable"
                        "no-cache")))))

(def ^:private assets
  (-> (ring/create-resource-handler) wrap-caching wrap-not-modified))

(def ^:private security-headers
  "Tells browsers to only run our own scripts and Cloudflare's visitor counts, and only load map data
  from us and OpenFreeMap. Even if someone got a script into a page, it wouldn't run."
  {"Content-Security-Policy" (str "default-src 'self'; "
                                  "script-src 'self' https://static.cloudflareinsights.com/beacon.min.js/; "
                                  "connect-src 'self' https://tiles.openfreemap.org; "
                                  "img-src 'self' data: blob:; "
                                  "worker-src blob:; "       ; MapLibre draws in the background
                                  "object-src 'none'; base-uri 'none'; form-action 'self'; "
                                  "frame-ancestors 'none'")  ; other sites can't put ours inside theirs
   "X-Content-Type-Options" "nosniff"})

(defn- wrap-security [handler]
  (fn [request]
    (some-> (handler request)
            (update :headers #(merge security-headers %)))))

(def app
  (ring/ring-handler
   (ring/router
    [["/" {:get home}]
     ["/gaps" {:get gap-list}]
     ["/gap/:id" {:get gap-page}]
     ["/gap/:id/answer/:answer" {:post (limited :answer answer)}]
     ["/gap/:id/reason/:reason" {:post (limited :answer reason)}]
     ["/gap/:id/comment" {:post (limited :comment add-comment)}]
     ["/comments" {:get comments-page}]
     ["/comments/:id/:status" {:post moderate}]
     ["/reviews" {:get reviews-page}]
     ["/reviews/:id/done" {:post finish-review}]
     ["/gap/:id/hide" {:post hide}]
     ["/gap/:id/show" {:post show}]
     ["/login" {:get login-page :post log-in}]
     ["/logout" {:post log-out}]
     ["/panel/:id" {:get panel}]
     ["/health" {:get health}]
     ["/more/:type" {:get more}]
     ["/gaps.geojson" {:get gap-shapes}]
     ["/lanes.geojson" {:get (wrap-not-modified lanes)}]
     ["/assets/*" assets]])
   (ring/create-default-handler)
   {:middleware [wrap-security limits/wrap-size wrap-params wrap-cookies
                 [wrap-session {:cookie-name "session"
                                :cookie-attrs (assoc cookie-rules :max-age (* 60 60 24 30))}]]}))

(defn -main []
  (db/create-tables! @db/database)
  (println (str "http://localhost:" settings/port) "with" (gaps/total) "gaps."
           (if (login/on?) "Log in at /login" "Login is off: set BIKE_GAPS_PASSWORD to turn it on"))
  (jetty/run-jetty app {:host settings/host :port settings/port}))
