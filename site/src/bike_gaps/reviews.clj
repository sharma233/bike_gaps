(ns bike-gaps.reviews
  "Questions the import has for me, such as whether a renamed street is still the same gap."
  (:require [bike-gaps.db :as db]))

(defn waiting
  "Every question I haven't dealt with, oldest first, with the gap it's about.
  :shown is 1 if that gap is on the site now, or 0 if it's hidden or gone."
  []
  (db/query "select reviews.id, gap_id, reason, created_at, gaps.street, gaps.type,
                    gap_id in (select id from shown_gaps) as shown
             from reviews join gaps on gaps.id = gap_id
             where done = 0
             order by created_at, reviews.id"))

(defn done! [id]
  (db/query "update reviews set done = 1 where id = ?" id))
