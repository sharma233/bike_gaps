(ns bike-gaps.settings
  "Settings that differ between my laptop and a real server. They come from environment variables.")

(def https?
  "Set BIKE_GAPS_HTTPS=true on a real server, so browsers never send our cookies unencrypted."
  (= "true" (System/getenv "BIKE_GAPS_HTTPS")))

(def address-header
  "Behind a proxy such as nginx, every request seems to come from the proxy.
  This names the header where it puts the visitor's real address, such as x-real-ip.
  Only set it if the proxy always writes that header itself, or visitors could make one up."
  (some-> (System/getenv "BIKE_GAPS_ADDRESS_HEADER") .toLowerCase not-empty))
