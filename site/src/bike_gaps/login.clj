(ns bike-gaps.login
  "The password for hiding gaps. It comes from outside the code, so it never ends up in git.")

(def password (System/getenv "BIKE_GAPS_PASSWORD"))

(defn on?
  "Without a password set, nobody can log in."
  []
  (not (empty? password)))

(defn correct?
  "Compares every character even after a wrong one, so timing doesn't give the password away."
  [attempt]
  (and (on?)
       (java.security.MessageDigest/isEqual (.getBytes password "UTF-8")
                                            (.getBytes (str attempt) "UTF-8"))))
