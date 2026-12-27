(ns bike-gaps.limits
  "Limits on how often one address can do things, and on how big a request can be.
  Counts are only in memory, so restarting the site clears them."
  (:require [bike-gaps.settings :as settings]
            [clojure.string :as str]))

(def limits
  "Roomy enough for a keen rider, or a few people sharing one address."
  {:answer {:most 120 :minutes 10}
   :comment {:most 20 :minutes 60}
   :login {:most 10 :minutes 15}})

(def counts
  "Such as {:login {:window 1978 :by {\"203.0.113.7\" 3}}}."
  (atom {}))

(defn- add-one
  "Counts one more for this address, starting from nothing in each new window of time."
  [old window address]
  (update-in (if (= window (:window old)) old {:window window})
             [:by address] (fnil inc 0)))

(defn allow?
  "Counts this try, and says whether it's within the limit."
  [kind address]
  (let [{:keys [most minutes]} (limits kind)
        window (quot (System/currentTimeMillis) (* minutes 60 1000))
        updated (swap! counts update kind add-one window address)]
    (<= (get-in updated [kind :by address]) most)))

(defn- network
  "One home gets a huge block of IPv6 addresses, so this keeps only the half that identifies the home."
  [address]
  (if (str/includes? (str address) ":")
    (try (vec (take 8 (.getAddress (java.net.InetAddress/getByName address))))
         (catch java.net.UnknownHostException _ address))
    address))

(defn address
  "Where a request came from."
  [{:keys [headers remote-addr]}]
  (network (or (get headers settings/address-header) remote-addr)))

(def biggest-request 10000)  ; bytes. The longest comment fits, even if it's all emoji

(defn wrap-size
  "Refuses requests that are too big, without reading more than the limit."
  [handler]
  (fn [{:keys [body] :as request}]
    (if-not body
      (handler request)
      (let [content (.readNBytes body (inc biggest-request))]
        (if (> (count content) biggest-request)
          {:status 413 :body "That's too big"}
          (handler (assoc request :body (java.io.ByteArrayInputStream. content))))))))
