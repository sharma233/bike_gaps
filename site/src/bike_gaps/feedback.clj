(ns bike-gaps.feedback
  "Riders' answers about a gap: is it really there?"
  (:require [bike-gaps.db :as db]
            [bike-gaps.gaps :as gaps]
            [clojure.string :as str]))

(def answers
  "The answers a rider can give, in the order the buttons show them. Some lead to a second question."
  [["yes" {:label "Yes"
           :ask "How does it affect you?"
           :reasons [["avoid" "I avoid it"]
                     ["sidewalk" "I take the sidewalk"]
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
  [{:keys [id street last_seen] :as gap} visitor answer]
  (db/query "insert into responses (gap_id, visitor, answer, street, location, data_version, created_at)
             values (?, ?, ?, ?, ?, ?, ?)
             on conflict (gap_id, visitor) do update set
               reason = case when answer = excluded.answer then reason end,
               answer = excluded.answer, street = excluded.street, location = excluded.location,
               data_version = excluded.data_version, created_at = excluded.created_at"
            id (anonymous visitor id) answer street (gaps/location gap)
            last_seen (str (java.time.Instant/now))))

(defn reason!
  "Saves why a visitor gave their answer."
  [gap-id visitor reason]
  (db/query "update responses set reason = ? where gap_id = ? and visitor = ?"
            reason gap-id (anonymous visitor gap-id)))

;; Comments

(def longest-comment 500)

(defn tidy
  "Trims a comment. Browsers send line breaks as two characters, so this makes them one."
  [text]
  (str/trim (str/replace (str text) "\r\n" "\n")))

(defn comment!
  "Saves a visitor's comment, to wait until I've checked it. An edited one waits again, and an empty one is removed."
  [gap-id visitor text]
  (let [text (not-empty text)]
    (db/query "update responses set comment = ?, comment_status = ?, commented_at = ?
               where gap_id = ? and visitor = ? and comment is not ?"
              text (when text "waiting") (when text (str (java.time.Instant/now)))
              gap-id (anonymous visitor gap-id) text)))

(defn comments
  "Every comment with this status, oldest first, with the gap it's about."
  [status]
  (db/query "select responses.id, gap_id, answer, reason, comment, commented_at, gaps.street, gaps.type
             from responses join gaps on gaps.id = gap_id
             where comment_status = ?
             order by commented_at" status))

(defn moderate!
  "Approves or rejects a comment, unless it's been edited since the version from commented-at."
  [id commented-at status]
  (db/query "update responses set comment_status = ? where id = ? and commented_at = ?"
            status id commented-at))

(defn summary
  "How many people gave each answer, what this visitor said if they've answered,
  and other people's approved comments."
  [gap-id visitor]
  {:counts (into {} (map (juxt :answer :n))
                 (db/query "select answer, count(*) as n from responses where gap_id = ? group by answer" gap-id))
   :mine (when visitor
           (first (db/query "select answer, reason, comment, comment_status from responses
                             where gap_id = ? and visitor = ?"
                            gap-id (anonymous visitor gap-id))))
   :comments (map :comment
                  (db/query "select comment from responses
                             where gap_id = ? and comment_status = 'approved' and visitor is not ?
                             order by commented_at desc"
                            gap-id (when visitor (anonymous visitor gap-id))))})
