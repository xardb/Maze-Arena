(ns maze-arena.state
  (:import [java.util Locale]))

(defn new-state []
  (ref {:players {}}))

(defn- name-key [name]
  (.toLowerCase ^String name Locale/ROOT))

(defn register! [world name role]
  (let [key (name-key name)]
    (dosync
      (let [players (:players @world)
            role-count (count (filter #(= role (:role %)) (vals players)))]
        (cond
          (contains? players key) :name-taken
          (and (= role :bot) (>= role-count 1)) :bot-exists
          (and (= role :player) (>= role-count 3)) :full
          :else (do
                  (alter world assoc-in [:players key] {:name name :role role})
                  :ok))))))

(defn unregister! [world name]
  (dosync
    (alter world update :players dissoc (name-key name))))
