(ns maze-arena.state
  (:require [maze-arena.maze :as maze])
  (:import [java.util Locale]))

(defn new-state []
  (ref {:maze maze/layout
        :players {}
        :revision 0
        :round 0
        :phase :waiting
        :deadline 0}))

(defn- enough-players? [players]
  (= #{:player :bot} (into #{} (map :role) (vals players))))

(defn advance-phase! [world now-ms]
  (dosync
    (let [{:keys [players phase deadline]} @world]
      (cond
        (and (not= phase :waiting) (not (enough-players? players)))
        (alter world assoc :phase :waiting :deadline 0)

        (and (= phase :waiting) (enough-players? players))
        (alter world assoc :phase :preparing :deadline (+ now-ms 15000))

        (and (= phase :preparing) (>= now-ms deadline))
        (alter world #(-> % (update :round inc)
                          (assoc :phase :playing :deadline (+ now-ms 300000))))))))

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
                   {:name name :role role :position position})
            :ok))))))

(defn move! [world name direction now-ms]
  (let [key (name-key name)]
    (dosync
      (if-let [player (get-in @world [:players key])]
        (if (< now-ms (get player :move-at 0))
          :cooldown
          (if-let [target (maze/step (:maze @world) (:position player) direction)]
            (do
              (alter world update-in [:players key] assoc
                     :position target :move-at (+ now-ms 500))
              :ok)
            :blocked))
        :not-joined))))

(defn unregister! [world name]
  (dosync
    (alter world update :players dissoc (name-key name))))
