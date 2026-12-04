(ns maze-arena.state
  (:require [maze-arena.maze :as maze])
  (:import [java.util Locale]))

(defn new-state []
  (ref {:maze maze/layout
        :players {}}))

(defn- name-key [name]
  (.toLowerCase ^String name Locale/ROOT))

(defn register! [world name role]
  (let [key (name-key name)
        candidates (shuffle (maze/passable-cells (:maze @world)))]
    (dosync
      (let [players (:players @world)
            role-count (count (filter #(= role (:role %)) (vals players)))]
        (cond
          (contains? players key) :name-taken
          (and (= role :bot) (>= role-count 1)) :bot-exists
          (and (= role :player) (>= role-count 3)) :full
          :else
          (let [occupied (into #{} (map :position) (vals players))
                position (first (remove occupied candidates))]
            (alter world assoc-in [:players key]
                   {:name name :role role :position position})
            :ok))))))

(defn move! [world name direction]
  (let [key (name-key name)]
    (dosync
      (if-let [player (get-in @world [:players key])]
        (if-let [target (maze/step (:maze @world) (:position player) direction)]
          (do
            (alter world assoc-in [:players key :position] target)
            :ok)
          :blocked)
        :not-joined))))

(defn unregister! [world name]
  (dosync
    (alter world update :players dissoc (name-key name))))
