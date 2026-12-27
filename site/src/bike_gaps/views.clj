(ns bike-gaps.views
  (:require [bike-gaps.feedback :as feedback]
            [bike-gaps.gaps :as gaps]
            [bike-gaps.reviews :as reviews]
            [clojure.data.json :as json]
            [clojure.string :as str]
            [hiccup2.core :as h]))

(def types
  "Gap types in the order the filter buttons show them."
  [["protection_gap" {:one "Protection gap" :many "Protection gaps"
                      :about "Separated paths meet this street, but along it there's only a painted lane."
                      :question "Does the protected lane really disappear here?"
                      :intro "Streets where separated paths meet but there's only a painted lane."}]
   ["missing_link" {:one "Missing link" :many "Missing links"
                    :about "Joining these streets would connect two separate parts of the bike network."
                    :question "Is a bike lane missing here?"
                    :intro "Two parts of the bike network that are not connected."}]
   ["short_break" {:one "Short break" :many "Short breaks"
                   :about "The bike lane stops here, then starts again further along the same street."
                   :question "Is there really a break in the bike lane here?"
                   :intro "A bike lane stops, then carries on further along the same street."}]
   ["dead_end" {:one "Dead end" :many "Dead ends"
                :about "A bike route stops here without connecting to another one."
                :question "Does the bike route really stop here?"
                :intro "An abrupt end to a bike route with no connections."}]])

(def info (into {} types))

(def stress-words
  {4 "Very stressful" 3 "Stressful" 2 "Fairly calm" 1 "Calm" nil "Not rated"})

(defn- stress-class
  "The class that sets a gap's color, such as stress-4. The colors are in site.css and map.js."
  [stress]
  (str "stress-" (or stress "none")))

(defn- mark
  "A small mark like the gap on the map: the shape shows its type, and the color how stressful it is."
  [{:keys [type stress]}]
  [:span.mark {:class [type (stress-class stress)]}])

(defn- length [{:keys [miles]}]
  (when miles (format "%.2f mi" (double miles))))

(def short-words
  {"Street" "St" "Avenue" "Ave" "Boulevard" "Blvd" "Parkway" "Pkwy" "Road" "Rd"
   "North" "N" "South" "S" "East" "E" "West" "W"
   "Northeast" "NE" "Northwest" "NW" "Southeast" "SE" "Southwest" "SW"})

(defn- where
  "Cross streets, shortened to fit: \"Upton Ave S to Lake Harriet Bike Trail\"."
  [{:keys [cross_streets]}]
  (when cross_streets
    (str/replace cross_streets #"\w+" #(get short-words % %))))

(defn- gap-row [{:keys [id street stress] :as gap}]
  [:li
   [:button.gap {:data-gap id
                 :hx-get (str "/panel/" id)
                 :hx-target "#panel"}
    (mark gap)
    [:span.street street [:small (where gap)]]
    [:span.length (length gap) [:small (stress-words stress)]]]])

(defn- filter-button [type label selected]
  [:button {:data-filter (or type "")
            :aria-pressed (str (= type selected))
            :hx-get (if type (str "/gaps?type=" type) "/gaps")
            :hx-target "#gaps"}
   label " " [:span.count (if type (gaps/total type) (gaps/total))]])

(def group-size 10)

(defn more-gaps
  "The gaps of one type that its group leaves out at first."
  [type]
  (map gap-row (drop group-size (gaps/of-type type))))

(defn- group
  "Heading and first few gaps of one type. Clicking \"Show all\" swaps that row for the rest."
  [[type {:keys [many intro]}]]
  (let [total (gaps/total type)]
    [:section
     [:h2 many]
     [:p intro]
     [:ol
      (map gap-row (gaps/top group-size type))
      (when (> total group-size)
        [:li [:button.more {:hx-get (str "/more/" type)
                            :hx-target "closest li"
                            :hx-swap "outerHTML"}
              "Show all " total]])]]))

(defn gap-list
  "Filter buttons, then every gap of the selected type, or a group for each type if none is.
  htmx swaps this in when a filter is clicked."
  [selected]
  (list
   [:div.filters
    (filter-button nil "All" selected)
    (for [[type {:keys [many]}] types]
      (filter-button type many selected))]
   [:p.order "The most stressful streets come first."]
   (if selected
     [:ol (map gap-row (gaps/of-type selected))]
     (map group types))))

(defn- choice
  "A button that sends an answer or a reason. htmx swaps the whole feedback block for an updated one."
  [url value chosen & label]
  [:button {:id (str "choose-" value)
            :aria-pressed (str (= value chosen))
            :hx-post (str url value)
            :hx-target "#feedback"
            :hx-swap "outerHTML"}
   label])

(def comment-notes
  "What we tell people about their own comment."
  {nil "We check comments before showing them."
   "waiting" "Got it! Your comment will show here once we’ve checked it."
   "approved" "Your comment is showing. If you edit it, we’ll check it again."
   "rejected" "We’re not showing this comment. You can edit it and send it again."})

(defn- comment-form
  "hx-preserve keeps what someone is typing if they tap an answer before sending it."
  [id {:keys [comment comment_status]}]
  [:form.comment {:hx-post (str "/gap/" id "/comment") :hx-target "#feedback" :hx-swap "outerHTML"}
   [:label.question {:for (str "comment-" id)} "Anything to add? (optional)"]
   [:textarea {:id (str "comment-" id) :name "comment" :rows 3
               :maxlength feedback/longest-comment :hx-preserve "true"}
    comment]
   [:p (comment-notes comment_status)]
   [:button "Send comment"]])

(defn question
  "Asks if a gap is real, then why. Counts and comments only show once you've answered,
  so they don't sway you."
  [{:keys [id type feedback]}]
  (let [{:keys [mine counts comments]} feedback
        {:keys [ask reasons]} (feedback/info (:answer mine))]
    [:div#feedback
     [:p.question (get-in info [type :question])]
     [:div.answers
      (for [[answer {:keys [label]}] feedback/answers]
        (choice (str "/gap/" id "/answer/") answer (:answer mine)
                label (when mine [:span.count " " (get counts answer 0)])))]
     (when reasons
       (list [:p.question ask]
             [:div.reasons
              (for [[reason label] reasons]
                (choice (str "/gap/" id "/reason/") reason (:reason mine) label))]))
     (when mine
       (list [:p.thanks "Thanks! You can tap again to change your answer."]
             (comment-form id mine)
             (when (seq comments)
               (list [:p.question "What others said"]
                     (for [text comments] [:blockquote text])))))]))

(defn- hide-form
  "Only for me, once I'm logged in."
  [{:keys [id]}]
  [:details.admin
   [:summary "Hide this gap"]
   [:form {:hx-post (str "/gap/" id "/hide")}
    [:label "Why? (only you see this)"
     [:input {:name "reason" :required true :maxlength 500 :autocomplete "off"}]]
    [:label "Hide until (optional)"
     [:input {:name "until" :type "date" :min (str (.plusDays (java.time.LocalDate/now) 1))}]]
    [:button "Hide it"]]])

(defn- current-details [{:keys [type status stress admin] :as gap}]
  (list
   [:p.rating [:span.swatch {:class (stress-class stress)}] (stress-words stress)
    [:span.where (if stress " · from its speed limit and lanes" " · no road beside it")]]
   [:p (get-in info [type :about])]
   (when status
     [:p.status (if (= status "needs checking")
                  "We still need to check what's there today."
                  (str "Today: " status))])
   (question gap)
   (when admin (hide-form gap))))

(defn- readable-date
  "Turns 2026-12-26T16:02:26Z into December 26, 2026."
  [time]
  (.format (java.time.LocalDate/parse (subs time 0 10))
           (java.time.format.DateTimeFormatter/ofPattern "MMMM d, yyyy" java.util.Locale/US)))

(defn- bounds
  "Tells the map where to zoom for a gap that isn't drawn on it."
  [{{:keys [west south east north]} :box}]
  {:data-bounds (str [west south east north])})

(def gone-message "This gap is no longer in our data.")
(def hidden-message "We’ve taken this gap off the map.")

(defn- hidden-details [{:keys [id hidden admin] :as gap}]
  (list
   [:p (bounds gap) hidden-message]
   (when admin
     [:div.admin
      [:p "Hidden on " (readable-date (:created_at hidden)) ": " (:reason hidden)]
      (when-let [until (:review_on hidden)]
        [:p "It comes back on " (readable-date until) "."])
      [:form {:hx-post (str "/gap/" id "/show")}
       [:button "Show it again"]]])))

(defn- gone-details
  "For a gap that's no longer in our data."
  [{:keys [last_seen now-there] :as gap}]
  (list
   [:p (bounds gap) gone-message " We last saw it on " (readable-date last_seen) "."]
   (when (seq now-there)
     (list [:p "In the same spot now:"]
           [:ol (map gap-row now-there)]))))

(defn panel [{:keys [street type active hidden] :as gap}]
  (list
   [:button.close {:aria-label "Close"} "×"]
   [:p.kind (mark gap) (get-in info [type :one])]
   [:h2 street]
   [:p.where (str/join " · " (remove nil? [(where gap) (length gap)]))]
   (cond
     (not= 1 active) (gone-details gap)
     hidden (hidden-details gap)
     :else (current-details gap))))

(defn fragment [content]
  (str (h/html content)))

(defn- page
  "A whole HTML page. The title and description also show in link previews."
  [title description & body]
  (str
   (h/html
    {:mode :html}
    (h/raw "<!DOCTYPE html>")
    [:html {:lang "en"}
     [:head
      [:meta {:charset "utf-8"}]
      [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
      [:title title]
      [:meta {:name "description" :content description}]
      [:meta {:property "og:title" :content title}]
      [:meta {:property "og:description" :content description}]
      [:meta {:name "htmx-config"
              :content (json/write-str {:historyCacheSize 0  ; a copy of an old page wouldn't have a working map
                                        :allowEval false     ; our security rules block these two anyway
                                        :includeIndicatorStyles false})}]
      [:link {:rel "stylesheet" :href "/assets/vendor/maplibre-gl-5.24.2.css"}]
      [:link {:rel "icon" :href "/assets/icon.svg"}]
      [:link {:rel "stylesheet" :href "/assets/site.css"}]
      [:script {:src "/assets/vendor/htmx-2.0.11.min.js" :defer true}]]
     [:body body]])))

(def tagline "Where protection drops away, routes don’t connect, or lanes just stop.")

(def github-link
  [:a.github {:href "https://github.com/sharma233/bike_gaps" :aria-label "Code on GitHub" :title "Code on GitHub"}
   [:svg {:viewBox "0 0 16 16" :width 24 :height 24 :fill "currentColor" :aria-hidden "true"}
    [:path {:d "M8 0c4.42 0 8 3.58 8 8a8.013 8.013 0 0 1-5.45 7.59c-.4.08-.55-.17-.55-.38 0-.27.01-1.13.01-2.2 0-.75-.25-1.23-.54-1.48 1.78-.2 3.65-.88 3.65-3.95 0-.88-.31-1.59-.82-2.15.08-.2.36-1.02-.08-2.12 0 0-.67-.22-2.2.82-.64-.18-1.32-.27-2-.27-.68 0-1.36.09-2 .27-1.53-1.03-2.2-.82-2.2-.82-.44 1.1-.16 1.92-.08 2.12-.51.56-.82 1.28-.82 2.15 0 3.06 1.86 3.75 3.64 3.95-.23.2-.44.55-.51 1.07-.46.21-1.61.55-2.33-.66-.15-.24-.6-.83-1.23-.82-.67.01-.27.38.01.53.34.19.73.9.82 1.13.16.45.68 1.31 2.69.94 0 .67.01 1.3.01 1.49 0 .21-.15.45-.55.38A7.995 7.995 0 0 1 0 8c0-4.42 3.58-8 8-8Z"}]]])

(defn- site
  "The header, map and list, with one gap already open if there is one."
  [open]
  (list
   [:header
    github-link
    [:h1 (gaps/total) " gaps in Minneapolis’s bike network"]
    [:p tagline]
    [:p.key "Gaps:"
     (for [[stress words] (sort-by #(- (or (key %) 0)) stress-words)]
       [:span [:span.swatch {:class (stress-class stress)}] (str/lower-case words)])]
    [:p.key "Lanes today:"
     [:span [:span.line.separated] "separated"]
     [:span [:span.line.shared-path] "shared path"]
     [:span [:span.line.painted] "painted"]]]
   [:div.map-area
    [:div#map]
    [:section#panel {:aria-live "polite" :data-open (:id open)}
     (when open (panel open))]]
   [:main#gaps (gap-list nil)]
   [:div#problem {:role "alert"}]
   [:script {:src "/assets/vendor/maplibre-gl-5.24.2.js" :defer true}]
   [:script {:src "/assets/map.js" :defer true}]))

(defn home []
  (page "Minneapolis bike gaps" tagline (site nil)))

(defn gap-page
  "The site with this gap open. This is the link people share."
  [{:keys [street type active hidden] :as gap}]
  (let [{:keys [one about]} (info type)
        place (str/join ", " (remove nil? [street (where gap)]))]
    (page (str one ": " place " | Minneapolis bike gaps")
          (cond (not= 1 active) gone-message
                hidden hidden-message
                :else about)
          (site gap))))

(defn not-found []
  (page "Gap not found | Minneapolis bike gaps" tagline
        [:header
         [:h1 "We couldn’t find that gap"]
         [:p "The link may be wrong. " [:a {:href "/"} "See all the gaps"]]]))

(defn login
  "The login page, or a log out button if I'm already logged in."
  [admin problem]
  (page "Log in | Minneapolis bike gaps" tagline
        [:header.login
         (if admin
           [:form {:method "post" :action "/logout"}
            [:h1 "You’re logged in"]
            [:p "Open any gap to hide it. " [:a {:href "/"} "See all the gaps"]]
            [:p [:a {:href "/comments"} "Check comments"] " (" (count (feedback/comments "waiting")) " waiting)"]
            [:p [:a {:href "/reviews"} "Answer questions about gaps"] " (" (count (reviews/waiting)) " waiting)"]
            [:button "Log out"]]
           [:form {:method "post" :action "/login"}
            [:h1 "Log in"]
            (when problem [:p {:role "alert"} problem])
            [:label "Password"
             [:input {:name "password" :type "password" :required true :autofocus true
                      :autocomplete "current-password"}]]
            [:button "Log in"]])]))

(defn- moderate-button [{:keys [id commented_at]} status label]
  [:button {:hx-post (str "/comments/" id "/" status)
            :hx-vals (json/write-str {:version commented_at})
            :hx-target "#comments"
            :hx-swap "outerHTML"}
   label])

(defn- comment-row [{:keys [gap_id street type answer reason comment] :as row} buttons]
  (let [{:keys [label reasons]} (feedback/info answer)]
    [:li
     [:a {:href (str "/gap/" gap_id)} street] " · " (get-in info [type :one])
     [:blockquote comment]
     [:p "They answered: " (str/join ", " (remove nil? [label (get (into {} reasons) reason)]))]
     (for [[status label] buttons]
       (moderate-button row status label))]))

(defn comment-lists
  "Comments waiting for me, then the ones showing on the site."
  []
  (let [waiting (feedback/comments "waiting")
        approved (feedback/comments "approved")]
    [:div#comments
     [:h2 "Waiting (" (count waiting) ")"]
     [:ol (for [row waiting] (comment-row row [["approved" "Approve"] ["rejected" "Reject"]]))]
     [:h2 "Showing (" (count approved) ")"]
     [:ol (for [row approved] (comment-row row [["rejected" "Take down"]]))]]))

(defn comments-page []
  (page "Comments | Minneapolis bike gaps" tagline
        [:div.moderate
         [:h1 "Comments"]
         [:p [:a {:href "/"} "See all the gaps"]]
         (comment-lists)]))

(defn- review-row [{:keys [id gap_id street type reason created_at shown]}]
  [:li
   [:a {:href (str "/gap/" gap_id)} street] " · " (get-in info [type :one])
   [:blockquote reason]
   [:p "Asked on " (readable-date created_at) ". " (if (= 1 shown) "On the site now." "Not on the site now.")]
   [:button {:hx-post (str "/reviews/" id "/done")
             :hx-target "#reviews"
             :hx-swap "outerHTML"}
    "Done"]])

(defn review-list []
  (let [waiting (reviews/waiting)]
    [:div#reviews
     (if (seq waiting)
       [:ol (map review-row waiting)]
       [:p "Nothing to check."])]))

(defn reviews-page []
  (page "Questions | Minneapolis bike gaps" tagline
        [:div.moderate
         [:h1 "Questions about gaps"]
         [:p "To hide a gap or show it again, open it. Then tap Done here. " [:a {:href "/"} "See all the gaps"]]
         (review-list)]))
