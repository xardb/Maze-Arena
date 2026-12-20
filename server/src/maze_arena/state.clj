(ns maze-arena.state
  (:require [clojure.set :as set]
            [maze-arena.items :as items]
            [maze-arena.maze :as maze])
  (:import [java.util Locale]))

(defn new-state []
  (ref {:maze maze/layout
        :players {}
        :treasures {}
        :items {}
        :bombs {}
        :barricades {}
        :next-item-at 0
        :winners []
        :revision 0
        :round 0
        :phase :waiting
        :deadline 0}))

(defn- enough-players? [players]
  (= #{:player :bot} (into #{} (map :role) (vals players))))

(defn- active-barricades [{:keys [barricades]} now-ms]
  (into #{} (keep (fn [[cell barricade]]
                    (when (items/active? (:expires barricade) now-ms) cell)))
        barricades))

(defn- free-cells [{:keys [maze players treasures items bombs] :as state} now-ms]
  (let [positions (into #{} (map :position) (vals players))
        blocked (active-barricades state now-ms)
        occupied (into (set/union positions blocked)
                       (concat (keys treasures) (keys items) (keys bombs)))]
    (set/difference (maze/reachable-cells maze positions blocked) occupied)))

(defn- expired? [deadline now-ms]
  (and deadline (pos? deadline) (>= now-ms deadline)))

(defn- refill-treasures [{:keys [treasures] :as state} now-ms]
  (let [missing (- 5 (count treasures))]
    (if (pos? missing)
      (let [new-cells (take missing (shuffle (free-cells state now-ms)))]
        (update state :treasures
                into (map (fn [cell] [cell (rand-nth [1 3 5])]) new-cells)))
      state)))

(def ^:private item-interval 10000)

(defn- spawn-item [{:keys [items next-item-at] :as state} now-ms]
  (if (expired? next-item-at now-ms)
    (let [intervals (inc (quot (- now-ms next-item-at) item-interval))
          scheduled (assoc state :next-item-at (+ next-item-at (* intervals item-interval)))
          cells (when (< (count items) 3) (seq (free-cells state now-ms)))]
      (if cells
        (assoc-in scheduled [:items (rand-nth (vec cells))] (rand-nth items/types))
        scheduled))
    state))

(defn- clear-board [state]
  (assoc state :treasures {} :items {} :bombs {} :barricades {} :next-item-at 0))

(defn- wait-for-players [state]
  (-> state
      clear-board
      (assoc :phase :waiting :deadline 0 :winners [])
      (update :players #(update-vals % items/clear-loadout))))

(defn- start-round [{:keys [maze players] :as state} now-ms]
  (let [positions (shuffle (maze/passable-cells maze))
        players (into {} (map (fn [[key player] position]
                               [key (assoc (items/clear-loadout player)
                                           :position position :score 0 :move-at 0)])
                             players positions))]
    (-> state
        clear-board
        (update :round inc)
        (assoc :phase :playing :deadline (+ now-ms 300000)
               :players players :winners [] :next-item-at (+ now-ms item-interval))
        (refill-treasures now-ms))))

(defn- finish-round [state winners now-ms]
  (-> state
      (items/expire now-ms)
      (update :players update-vals #(dissoc % :shield?))
      (assoc :phase :results :deadline (+ now-ms 15000) :winners winners :next-item-at 0)))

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
        (alter world wait-for-players)

        (and (= phase :waiting) (enough-players? players))
        (alter world assoc :phase :preparing :deadline (+ now-ms 15000))

        (and (= phase :preparing) (>= now-ms deadline))
        (alter world start-round now-ms)

        (and (= phase :playing) (expired? deadline now-ms))
        (alter world finish-round (leaders players) now-ms)

        (and (= phase :results) (expired? deadline now-ms))
        (if (enough-players? players)
          (alter world start-round now-ms)
          (alter world wait-for-players))

        (= phase :playing)
        (alter world #(-> % (items/expire now-ms) (refill-treasures now-ms) (spawn-item now-ms)))

        (= phase :results)
        (alter world items/expire now-ms)))))

(defn- name-key [name]
  (.toLowerCase ^String name Locale/ROOT))

(def ^:private max-participants 4)

(defn register! [world name role]
  (let [key (name-key name)
        candidates (shuffle (maze/passable-cells (:maze @world)))]
    (dosync
      (let [players (:players @world)
            role-count (count (filter #(= role (:role %)) (vals players)))]
        (cond
          (= :playing (:phase @world)) :round-active
          (contains? players key) :name-taken
          ;; Leave a slot for the missing role when the lobby has only one role.
          (or (>= (count players) max-participants)
              (>= role-count (dec max-participants))) :full
          :else
          (let [occupied (into #{} (map :position) (vals players))
                position (first (remove occupied candidates))]
            (alter world assoc-in [:players key]
                   {:name name :role role :position position :score 0})
            :ok))))))

(defn- playing? [{:keys [phase deadline]} now-ms]
  (and (= phase :playing) (not (expired? deadline now-ms))))

(defn move-with-events! [world name direction now-ms]
  (let [key (name-key name)]
    (dosync
      (let [state @world
            player (get-in state [:players key])
            target (when player (maze/step (:maze state) (:position player) direction))]
        (cond
          (nil? player) :not-joined
          (not (playing? state now-ms)) :not-playing
          (items/active? (:frozen-until player) now-ms) :frozen
          (< now-ms (get player :move-at 0)) :cooldown
          (or (nil? target) (items/active? (get-in state [:barricades target :expires]) now-ms)) :blocked
          :else
          (let [interval (if (items/active? (:speed-until player) now-ms) 200 400)
                moved (update-in state [:players key] assoc
                                 :position target :move-at (+ now-ms interval))
                {entered :state :keys [events]} (items/enter-cell moved key target now-ms)
                value (get-in entered [:treasures target])
                score (+ (get-in entered [:players key :score] 0) (or value 0))
                collected (if value
                            (-> entered
                                (assoc-in [:players key :score] score)
                                (update :treasures dissoc target)
                                (refill-treasures now-ms))
                            entered)]
            (ref-set world
                     (if (and value (>= score 60))
                       (finish-round collected [(:name player)] now-ms)
                       collected))
            {:events events}))))))

(defn move! [world name direction now-ms]
  (let [result (move-with-events! world name direction now-ms)]
    (if (map? result) :ok result)))

(defn use-item! [world name item target now-ms]
  (let [key (name-key name)]
    (dosync
      (let [state @world
            player (get-in state [:players key])]
        (cond
          (nil? player) :not-joined
          (not (playing? state now-ms)) :not-playing
          (not= item (:item player)) :no-item
          :else (let [result (items/use-item state key item (some-> target name-key) now-ms)]
                  (if (map? result)
                    (do (ref-set world (:state result))
                        (select-keys result [:events]))
                    result)))))))

(defn unregister! [world name]
  (let [key (name-key name)]
    (dosync
      (if-let [player (get-in @world [:players key])]
        (alter world #(-> %
                          (update :players dissoc key)
                          (items/remove-owned (:name player))))
        @world))))
