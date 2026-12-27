(ns bike-gaps.matching
  "Works out which gaps in a new export are ones we already have.
  Only compares: it doesn't read or change the database.")

;; Boxes: the lowest and highest longitude and latitude of a gap

(defn box
  "The box around a GeoJSON shape. Points and lines get a margin, since they have no width."
  [{:keys [type coordinates]}]
  (let [points (partition 2 (flatten coordinates))
        lons (map first points)
        lats (map second points)
        meters (case type
                 "Point" 40
                 ("LineString" "MultiLineString") 20
                 0)
        lat-margin (/ meters 111320.0)  ; meters in one degree of latitude
        lon-margin (/ lat-margin (Math/cos (Math/toRadians (first lats))))]
    {:west (- (apply min lons) lon-margin)
     :east (+ (apply max lons) lon-margin)
     :south (- (apply min lats) lat-margin)
     :north (+ (apply max lats) lat-margin)}))

(defn- area [{:keys [west east south north]}]
  (* (- east west) (- north south)))

(defn- shared-area
  "The area two boxes have in common, or 0 if they don't touch."
  [a b]
  (* (max 0 (- (min (:east a) (:east b)) (max (:west a) (:west b))))
     (max 0 (- (min (:north a) (:north b)) (max (:south a) (:south b))))))

(defn- overlap
  "How much of the smaller box is inside the other, from 0 to 1. A piece of a split gap scores 1."
  [a b]
  (/ (shared-area a b) (min (area a) (area b))))

(defn likeness
  "How close two boxes are to being the same box, from 0 to 1. A small piece scores low."
  [a b]
  (let [shared (shared-area a b)]
    (/ shared (- (+ (area a) (area b)) shared))))

;; Comparing two gaps

(defn touching? [a b]
  (pos? (shared-area (:box a) (:box b))))

(defn- same-place? [old new]
  (and (= (:type old) (:type new))
       (= (:street old) (:street new))
       (>= (overlap (:box old) (:box new)) 0.5)))

(defn- renamed? [old new]
  (and (= (:type old) (:type new))
       (not= (:street old) (:street new))
       (>= (likeness (:box old) (:box new)) 0.5)))

(defn- replaced? [old new]
  (and (not= (:type old) (:type new))
       (touching? old new)))

;; Comparing two lists of gaps

(defn- best-first
  "Sort key for pairs: gaps still active, then the longest, then the closest fit."
  [[old new]]
  [(- (:active old)) (- (or (:miles new) 0)) (- (or (:miles old) 0)) (- (likeness (:box old) (:box new)))])

(defn- pair-up
  "Every old and new gap that pass the test, best first, using each gap only once."
  [test olds news]
  (let [pairs (sort-by best-first (for [old olds, new news :when (test old new)] [old new]))]
    (reduce (fn [kept [old new :as pair]]
              (if (some (fn [[o n]] (or (= o old) (= n new))) kept)
                kept
                (conj kept pair)))
            []
            pairs)))

(defn- without
  "The old and new gaps that aren't in any of these pairs."
  [pairs olds news]
  [(remove (set (map first pairs)) olds)
   (remove (set (map second pairs)) news)])

(defn compare-gaps
  "Compares the gaps we have with the ones in a new export. Returns
    :same     [old new] pairs with the same script_id
    :moved    [old new] pairs with a new script_id but the same type, street and place
    :renamed  [old new] pairs that match except for the street name, for review
    :gone     active old gaps with no match, with :merged-into if another gap now covers them
    :new      new gaps with no match, with :split-from if they're a piece of an old gap,
              and :replaces for gaps of another type that have just gone from the same place"
  [olds news]
  (let [add-box #(assoc % :box (box (:shape %)))
        olds (map add-box olds)
        news (map add-box news)
        same (pair-up #(= (:script_id %1) (:script_id %2)) olds news)
        [olds news] (without same olds news)
        moved (pair-up same-place? olds news)
        [olds news] (without moved olds news)
        renamed (pair-up renamed? olds news)
        [olds news] (without renamed olds news)
        matched (concat same moved)
        gone (filter #(= 1 (:active %)) olds)]
    {:same same
     :moved moved
     :renamed renamed
     :gone (for [old gone]
             (assoc old :merged-into (some (fn [[_ new]] (when (same-place? old new) new)) matched)))
     :new (for [new news]
            (assoc new
                   :split-from (some (fn [[old _]] (when (same-place? old new) old)) matched)
                   :replaces (filter #(replaced? % new) gone)))}))
