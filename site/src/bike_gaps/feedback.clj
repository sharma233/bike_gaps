(ns bike-gaps.feedback
  "Riders' answers about a gap: is it really there?"
  (:require [bike-gaps.db :as db]))

(def answers
  "The answers a rider can give, in the order the buttons show them. Some lead to a second question."
  [["yes" {:label "Yes"
           :ask "How does it affect you?"
           :reasons [["avoid" "I avoid it"]
                     ["unsafe" "I ride it, but it feels unsafe"]
                     ["fine" "It doesn’t bother me"]]}]
   ["no" {:label "No"
          :ask "What’s wrong?"
          :reasons [["has_lane" "There’s already a lane"]
                    ["wrong_place" "Wrong location"]
                    ["other" "Something else"]]}]
   ["construction" {:label "Under construction"}]
   ["unsure" {:label "Not sure"}]])

(def info (into {} answers))

(defn new-visitor
  "A random ID for a visitor's cookie."
  []
  (str (random-uuid)))

(defn- anonymous
  "Scrambles a visitor's ID with the gap's. The same person always gets the same result for one gap,
  but a different one for each gap, so nobody can list everywhere a person has answered."
  [visitor gap-id]
  (->> (.getBytes (str visitor ":" gap-id) "UTF-8")
       (.digest (java.security.MessageDigest/getInstance "SHA-256"))
       (map #(format "%02x" %))
       (apply str)))

(defn answer!
  "Saves a visitor's answer. Answering the same gap again replaces their old one,
  and clears their reason if the answer is different."
  [{:keys [id street box last_seen]} visitor answer]
  (let [middle (fn [a b] (/ (+ (a box) (b box)) 2))]
    (db/query "insert into responses (gap_id, visitor, answer, street, location, data_version, created_at)
               values (?, ?, ?, ?, ?, ?, ?)
               on conflict (gap_id, visitor) do update set
                 reason = case when answer = excluded.answer then reason end,
                 answer = excluded.answer, street = excluded.street, location = excluded.location,
                 data_version = excluded.data_version, created_at = excluded.created_at"
              id (anonymous visitor id) answer street
              (format "%.5f,%.5f" (middle :south :north) (middle :west :east))
              last_seen (str (java.time.Instant/now)))))

(defn reason!
  "Saves why a visitor gave their answer."
  [gap-id visitor reason]
  (db/query "update responses set reason = ? where gap_id = ? and visitor = ?"
            reason gap-id (anonymous visitor gap-id)))

(defn summary
  "How many people gave each answer, and this visitor's own answer and reason if they've given them."
  [gap-id visitor]
  {:counts (into {} (map (juxt :answer :n))
                 (db/query "select answer, count(*) as n from responses where gap_id = ? group by answer" gap-id))
   :mine (when visitor
           (first (db/query "select answer, reason from responses where gap_id = ? and visitor = ?"
                            gap-id (anonymous visitor gap-id))))})
