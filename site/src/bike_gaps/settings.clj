(ns bike-gaps.settings
  "Settings that differ between my laptop and a real server. They come from environment variables.
  The password is in login.clj."
  (:require [clojure.java.io :as io]))

(defn- setting
  "An environment variable, or a default if it isn't set."
  [variable default]
  (or (not-empty (System/getenv variable)) default))

(def host
  "Which connections to accept. 127.0.0.1 means only this computer, such as from a proxy on it."
  (setting "BIKE_GAPS_HOST" "127.0.0.1"))

(def port (parse-long (setting "BIKE_GAPS_PORT" "3000")))

(def data-folder
  "Where the database, its backups and the script's GeoJSON files are."
  (setting "BIKE_GAPS_DATA" ".."))

(defn data-file [name]
  (str (io/file data-folder name)))

(def https?
  "Set BIKE_GAPS_HTTPS=true on a real server, so browsers never send our cookies unencrypted."
  (= "true" (setting "BIKE_GAPS_HTTPS" "false")))

(def address-header
  "Behind a proxy such as nginx, every request seems to come from the proxy.
  This names the header where it puts the visitor's real address, such as x-real-ip.
  Only set it if the proxy always writes that header itself, or visitors could make one up."
  (some-> (setting "BIKE_GAPS_ADDRESS_HEADER" nil) .toLowerCase))
