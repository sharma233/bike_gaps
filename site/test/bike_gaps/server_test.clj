(ns bike-gaps.server-test
  (:require [bike-gaps.db :as db]
            [bike-gaps.gaps :as gaps]
            [bike-gaps.server :as server]
            [bike-gaps.test-db :refer [with-new-db]]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each with-new-db)

(defn- fetch [path & [headers]]
  (server/app {:request-method :get :uri path :headers (or headers {})}))

(deftest pages-only-use-our-own-files
  (let [{:keys [status headers body]} (fetch "/gap/1")
        files (map second (re-seq #"(?:src|href)=\"(/assets/[^\"]+)" body))]
    (is (= 200 status))
    (is (str/includes? (get headers "Content-Security-Policy") "default-src 'self'"))
    (is (not (str/includes? (get headers "Content-Security-Policy") "script-src 'self' 'unsafe")))
    (is (= 6 (count files)))
    (is (not (re-find #"src=\"http|<link[^>]*href=\"http" body)))
    (is (= #{200} (set (map (comp :status fetch) files))) "they all exist")))

(deftest browsers-can-keep-files
  (let [ours (fetch "/assets/map.js")
        cache #(get-in % [:headers "Cache-Control"])]
    (is (= "no-cache" (cache ours)))
    (is (= 304 (:status (fetch "/assets/map.js" {"if-modified-since" (get-in ours [:headers "Last-Modified"])}))) "not sent again")
    (is (str/includes? (cache (fetch "/assets/vendor/htmx-2.0.11.min.js")) "immutable"))
    (is (= 404 (:status (fetch "/assets/nope.js"))))
    (is (not= 200 (:status (fetch "/assets/../bike_gaps/login.clj"))))))

(deftest health-check
  (let [{:keys [status body]} (fetch "/health")]
    (is (= 200 status))
    (is (= "2 gaps" body)))
  (with-redefs [gaps/total (fn [] 0)]
    (let [{:keys [status body]} (fetch "/health")]
      (is (= 503 status))
      (is (= "Error" body)))))

(deftest most-stressful-first
  (is (= ["Elm" "Oak"] (map :street (gaps/of-type "dead_end"))) "by name when nothing is rated")
  (db/query "update gaps set stress = 4 where street = 'Oak'")
  (is (= ["Oak" "Elm"] (map :street (gaps/of-type "dead_end"))))
  (is (str/includes? (:body (fetch "/panel/1")) "Very stressful"))
  (is (str/includes? (:body (fetch "/panel/2")) "Not rated"))
  (is (str/includes? (gaps/geojson) "\"stress\":4"))
  (let [answered (server/app {:request-method :post :uri "/gap/1/answer/yes" :headers {"hx-request" "true"}})]
    (is (str/includes? (:body answered) "I take the sidewalk"))))
