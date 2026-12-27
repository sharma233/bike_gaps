(ns bike-gaps.decisions-test
  (:require [bike-gaps.db :as db]
            [bike-gaps.decisions :as decisions]
            [bike-gaps.feedback :as feedback]
            [bike-gaps.gaps :as gaps]
            [bike-gaps.login :as login]
            [bike-gaps.reviews :as reviews]
            [bike-gaps.server :as server]
            [bike-gaps.test-db :refer [oak with-new-db]]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each with-new-db)

(defn- shown [] (map :street (gaps/of-type "dead_end")))

(deftest hiding-and-showing
  (decisions/hide! oak "Not real" nil)
  (is (= ["Elm"] (shown)))
  (is (= 1 (gaps/total)))
  (is (not (str/includes? (gaps/geojson) "\"id\":1")))
  (is (= "Not real" (:reason (:hidden (gaps/by-id 1)))))
  (decisions/show! oak)
  (is (= ["Elm" "Oak"] (shown)))
  (is (nil? (:hidden (gaps/by-id 1))))
  (is (= ["hide" "show"] (map :action (db/query "select action from decisions order by id"))) "history is kept"))

(deftest hidden-until-a-date
  (decisions/hide! oak "Construction" "2999-01-01")
  (is (= ["Elm"] (shown)))
  (decisions/hide! oak "Construction" "2020-01-01")
  (is (= ["Elm" "Oak"] (shown)) "that day has come"))

;; Through the web server

(defn- post [path cookie body & [headers]]
  (server/app {:request-method :post :uri path
               :headers (merge {"content-type" "application/x-www-form-urlencoded" "hx-request" "true"}
                               (when cookie {"cookie" cookie}) headers)
               :body (java.io.ByteArrayInputStream. (.getBytes body))}))

(defn- cookie [response] (first (str/split (first (get-in response [:headers "Set-Cookie"])) #";")))

(deftest only-hides-when-logged-in
  (with-redefs [login/password "right"]
    (is (= 403 (:status (post "/gap/1/hide" nil "reason=x"))))
    (is (= 403 (:status (post "/gap/1/hide" "session=made-up" "reason=x"))))
    (let [wrong (post "/login" nil "password=wrong")]
      (is (= 403 (:status wrong)))
      (is (nil? (get-in wrong [:headers "Set-Cookie"]))))
    (let [me (cookie (post "/login" nil "password=right"))]
      (is (= 403 (:status (post "/gap/1/hide" me "reason=x" {"hx-request" nil}))))
      (is (= 400 (:status (post "/gap/1/hide" me "reason=+"))))
      (is (= 400 (:status (post "/gap/1/hide" me "reason=x&until=2020-01-01"))))
      (is (= 400 (:status (post "/gap/1/hide" me "reason=x&until=soon"))))
      (is (= 404 (:status (post "/gap/9/hide" me "reason=x"))))
      (is (= ["Elm" "Oak"] (shown)) "none of those hid it")
      (is (= 200 (:status (post "/gap/1/hide" me "reason=x&until="))))
      (is (= ["Elm"] (shown)))
      (is (= 404 (:status (post "/gap/1/answer/yes" nil ""))) "no answers while it's hidden")
      (is (= 403 (:status (post "/gap/1/show" nil ""))))
      (is (= 200 (:status (post "/gap/1/show" me ""))))
      (is (= ["Elm" "Oak"] (shown)))
      (post "/logout" me "")
      (is (= 403 (:status (post "/gap/1/hide" me "reason=x"))) "the old cookie stops working"))))

(deftest comments-through-the-server
  (with-redefs [login/password "right"]
    (is (= 404 (:status (post "/gap/1/comment" nil "comment=hi"))) "has to answer first")
    (let [rider (cookie (post "/gap/1/answer/yes" nil ""))
          me (cookie (post "/login" nil "password=right"))
          waiting #(feedback/comments "waiting")]
      (is (= 403 (:status (post "/gap/1/comment" rider "comment=hi" {"hx-request" nil}))))
      (is (= 400 (:status (post "/gap/1/comment" rider (str "comment=" (apply str (repeat 501 "a")))))))
      (is (empty? (waiting)))
      (is (not (str/includes? (:body (post "/gap/1/comment" rider "comment=a%0D%0A%3Cscript%3Ebad")) "<script>")))
      (let [[{:keys [id comment commented_at]}] (waiting)
            approve (str "/comments/" id "/approved")
            version (str "version=" commented_at)]
        (is (= "a\n<script>bad" comment))
        (is (= 403 (:status (post approve rider version))) "riders can't approve")
        (is (= 404 (:status (post (str "/comments/" id "/nonsense") me version))))
        (is (= 1 (count (waiting))))
        (let [{:keys [status body]} (post approve me version)]
          (is (= 200 status))
          (is (not (str/includes? body "<script>"))))
        (is (empty? (waiting)))))
    (is (= 303 (:status (server/app {:request-method :get :uri "/comments" :headers {}}))))))

(deftest answering-the-imports-questions
  (with-redefs [login/password "right"]
    (doseq [[gap-id reason] [[1 "Is <b>Oak</b> right?"] [2 "Is Elm right?"]]]
      (db/query "insert into reviews (gap_id, reason, created_at) values (?, ?, '2026-01-01')" gap-id reason))
    (decisions/hide! oak "x" nil)
    (is (= [["Oak" 0] ["Elm" 1]] (map (juxt :street :shown) (reviews/waiting))))
    (is (= 303 (:status (server/app {:request-method :get :uri "/reviews" :headers {}}))))
    (is (= 403 (:status (post "/reviews/1/done" nil ""))) "only me")
    (let [me (cookie (post "/login" nil "password=right"))
          page (:body (server/app {:request-method :get :uri "/reviews" :headers {"cookie" me}}))]
      (is (str/includes? page "Is &lt;b&gt;Oak&lt;/b&gt; right?"))
      (is (= 404 (:status (post "/reviews/nope/done" me ""))))
      (is (= 200 (:status (post "/reviews/1/done" me ""))))
      (is (= ["Elm"] (map :street (reviews/waiting)))))))

(deftest no-password-means-no-login
  (doseq [unset [nil ""]]
    (with-redefs [login/password unset]
      (is (not (login/correct? "")))
      (is (not (login/correct? nil))))))
