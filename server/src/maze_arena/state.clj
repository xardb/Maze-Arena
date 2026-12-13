(ns maze-arena.state
  (:require [clojure.set :as set]
            [maze-arena.maze :as maze])
  (:import [java.util Locale]))

(defn new-state []
  (ref {:maze maze/layout
        :players {}
        :treasures {}
        :winners []
        :revision 0
        :round 0
        :phase :waiting
        :deadline 0}))

(defn- enough-players? [players]
  (= #{:player :bot} (into #{} (map :role) (vals players))))

(defn- active-barricades [{:keys [barricades]} now-ms]
  (into #{} (keep (fn [[cell barricade]]
                    (when (< now-ms (:expires barricade)) cell)))
        barricades))

(defn- refill-treasures [{:keys [maze players treasures items bombs] :as state} now-ms]
  (let [missing (- 5 (count treasures))]
    (if (pos? missing)
      (let [positions (into #{} (map :position) (vals players))
            blocked (active-barricades state now-ms)
            occupied (into (set/union positions blocked)
                           (concat (keys treasures) (keys items) (keys bombs)))
            free (set/difference (maze/reachable-cells maze positions blocked) occupied)
            new-cells (take missing (shuffle free))]
        (update state :treasures
                into (map (fn [cell] [cell (rand-nth [1 3 5])]) new-cells)))
      state)))

(defn- start-round [{:keys [maze players] :as state} now-ms]
  (let [positions (shuffle (maze/passable-cells maze))
        players (into {} (map (fn [[key player] position]
                               [key (assoc player :position position :score 0 :move-at 0)])
                             players positions))]
    (-> state
        (update :round inc)
        (assoc :phase :playing :deadline (+ now-ms 300000)
               :players players :winners [] :treasures {})
        (refill-treasures now-ms))))

(defn- expired? [deadline now-ms]
  (and (pos? deadline) (>= now-ms deadline)))

(defn- finish-round [state winners now-ms]
  (assoc state :phase :results :deadline (+ now-ms 15000) :winners winners))

(defn- leaders [players]
  (let [players (vals players)
        high-score (apply max (map :score players))]
    (->> players
         (filter #(= high-score (:score %)))
         (map :name)
         sort
         vec)))

(defn advance-phase! [world now-ms]
  (dosync
    (let [{:keys [players phase deadline]} @world]
      (cond
        (and (#{:preparing :playing} phase) (not (enough-players? players)))
        (alter world assoc :phase :waiting :deadline 0 :treasures {})

        (and (= phase :waiting) (enough-players? players))
        (alter world assoc :phase :preparing :deadline (+ now-ms 15000))

        (and (= phase :preparing) (>= now-ms deadline))
        (alter world start-round now-ms)

        (and (= phase :playing) (expired? deadline now-ms))
        (alter world finish-round (leaders players) now-ms)

        (and (= phase :results) (expired? deadline now-ms))
        (if (enough-players? players)
          (alter world start-round now-ms)
          (alter world assoc :phase :waiting :deadline 0 :treasures {} :winners []))

        (and (= phase :playing) (< (count (:treasures @world)) 5))
        (alter world refill-treasures now-ms)))))

(defn- name-key [name]
  (.toLowerCase ^String name Locale/ROOT))

(defn register! [world name role]
  (let [key (name-key name)
        candidates (shuffle (maze/passable-cells (:maze @world)))]
    (dosync
      (let [players (:players @world)
            role-count (count (filter #(= role (:role %)) (vals players)))]
        (cond
          (= :playing (:phase @world)) :round-active
          (contains? players key) :name-taken
          (and (= role :bot) (>= role-count 1)) :bot-exists
          (and (= role :player) (>= role-count 3)) :full
          :else
          (let [occupied (into #{} (map :position) (vals players))
                position (first (remove occupied candidates))]
            (alter world assoc-in [:players key]
                   {:name name :role role :position position :score 0})
            :ok))))))

(defn move! [world name direction now-ms]
  (let [key (name-key name)]
    (dosync
      (let [state @world
            player (get-in state [:players key])
            target (when player (maze/step (:maze state) (:position player) direction))]
        (cond
          (nil? player) :not-joined
          (or (not= :playing (:phase state)) (expired? (:deadline state) now-ms)) :not-playing
          (< now-ms (get player :move-at 0)) :cooldown
          (or (nil? target) (contains? (active-barricades state now-ms) target)) :blocked
          :else
          (let [value (get-in state [:treasures target])
                score (+ (get player :score 0) (or value 0))
                moved (update-in state [:players key] assoc
                                 :position target :move-at (+ now-ms 500) :score score)
                collected (if value
                            (-> moved (update :treasures dissoc target)
                                (refill-treasures now-ms))
                            moved)]
            (ref-set world
                     (if (and value (>= score 30))
                       (finish-round collected [(:name player)] now-ms)
                       collected))
            :ok))))))

(defn unregister! [world name]
  (dosync
    (alter world update :players dissoc (name-key name))))
