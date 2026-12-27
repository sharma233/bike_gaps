(ns bike-gaps.limits-test
  (:require [bike-gaps.limits :as limits]
            [bike-gaps.login :as login]
            [bike-gaps.server :as server]
            [bike-gaps.settings :as settings]
            [bike-gaps.test-db :refer [with-new-db]]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each with-new-db)

(def small {:answer {:most 2 :minutes 1000000} :comment {:most 1 :minutes 1000000} :login {:most 2 :minutes 1000000}})

(defn- post [path address body]
  (:status (server/app {:request-method :post :uri path :remote-addr address
                        :headers {"content-type" "application/x-www-form-urlencoded" "hx-request" "true"}
                        :body (java.io.ByteArrayInputStream. (.getBytes body))})))

(deftest one-address-cannot-do-too-much
  (with-redefs [limits/limits small login/password "right"]
    (is (= [200 200 429] (repeatedly 3 #(post "/gap/1/answer/yes" "203.0.113.1" ""))))
    (is (= 200 (post "/gap/1/answer/yes" "203.0.113.2" "")) "other addresses are fine")
    (is (= [403 403 429] (repeatedly 3 #(post "/login" "203.0.113.1" "password=wrong"))))
    (is (= 429 (post "/login" "203.0.113.1" "password=right")) "even with the right password")
    (is (= 303 (post "/login" "203.0.113.2" "password=right")))))

(deftest counts-start-again
  (with-redefs [limits/limits small]
    (dotimes [_ 3] (limits/allow? :comment "a"))
    (is (not (limits/allow? :comment "a")))
    (swap! limits/counts update-in [:comment :window] dec)
    (is (limits/allow? :comment "a"))
    (is (= {"a" 1} (get-in @limits/counts [:comment :by])) "old counts are gone")))

(deftest finds-the-address
  (let [address #(limits/address {:remote-addr %1 :headers {"x-real-ip" %2}})]
    (is (= "127.0.0.1" (address "127.0.0.1" "203.0.113.1")) "ignores the header unless we ask for it")
    (with-redefs [settings/address-header "x-real-ip"]
      (is (= "203.0.113.1" (address "127.0.0.1" "203.0.113.1")))
      (is (= "127.0.0.1" (address "127.0.0.1" nil)))
      (is (= (address "" "2001:db8:1:2::1") (address "" "2001:db8:1:2:ffff::9")) "same home")
      (is (not= (address "" "2001:db8:1:2::1") (address "" "2001:db8:1:3::1")))
      (is (= "not:an:address" (address "" "not:an:address"))))))

(deftest big-requests-are-refused
  (is (= 413 (post "/gap/1/comment" "a" (apply str (repeat 10001 "a")))))
  (is (= 404 (post "/gap/1/comment" "a" (apply str (repeat 10000 "a")))) "just fits, but hasn't answered"))
