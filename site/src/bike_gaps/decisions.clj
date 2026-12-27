(ns bike-gaps.decisions
  "Hiding gaps, and showing them again. Every decision is kept, and the latest one counts.
  The hidden_gaps view in db.clj works out what's hidden now."
  (:require [bike-gaps.db :as db]
            [bike-gaps.gaps :as gaps]))

(defn- decide! [{:keys [id street] :as gap} action reason review-on]
  (db/query "insert into decisions (gap_id, action, reason, review_on, street, location, created_at)
             values (?, ?, ?, ?, ?, ?, ?)"
            id action reason review-on street (gaps/location gap) (str (java.time.Instant/now))))

(defn hide!
  "Takes a gap off the site, until review-on if there is one (such as \"2027-05-01\")."
  [gap reason review-on]
  (decide! gap "hide" reason review-on))

(defn show!
  "Puts a hidden gap back on the site."
  [gap]
  (decide! gap "show" nil nil))
