(ns maze-arena.items)

(def types [:bomb :barricade :freeze :shield :speed])

(defn active? [deadline now-ms]
  (< now-ms (or deadline 0)))

(defn clear-loadout [player]
  (dissoc player :item :frozen-until :shield? :speed-until))

(defn- keep-objects [objects keep?]
  (into {} (filter (comp keep? val)) objects))

(defn expire [state now-ms]
  (let [active-object? #(active? (:expires %) now-ms)]
    (-> state
        (update :bombs keep-objects active-object?)
        (update :barricades keep-objects active-object?)
        (update :players update-vals
                (fn [player]
                  (cond-> player
                    (not (active? (:frozen-until player) now-ms)) (dissoc :frozen-until)
                    (not (active? (:speed-until player) now-ms)) (dissoc :speed-until)))))))

(defn remove-owned [state name]
  (let [another-owner? #(not= name (:owner %))]
    (-> state
        (update :bombs keep-objects another-owner?)
        (update :barricades keep-objects another-owner?))))

(defn- place [state {:keys [name position]} item now-ms]
  (if (or (get-in state [:treasures position])
          (get-in state [:items position])
          (active? (get-in state [:bombs position :expires]) now-ms)
          (active? (get-in state [:barricades position :expires]) now-ms))
    :invalid-cell
    (case item
      :bomb {:state (assoc-in state [:bombs position]
                             {:owner name :arm (+ now-ms 2000) :expires (+ now-ms 30000)})
             :events [[:placed-bomb name position]]}
      :barricade {:state (assoc-in state [:barricades position]
                                  {:owner name :expires (+ now-ms 10000)})
                  :events [[:placed-barricade name position]]})))

(defn- freeze-player [state key target-key now-ms]
  (let [player (get-in state [:players key])
        target (get-in state [:players target-key])]
    (cond
      (or (nil? target) (= key target-key)) :invalid-target
      (active? (:frozen-until target) now-ms) :effect-active
      (:shield? target) {:state (update-in state [:players target-key] dissoc :shield?)
                         :events [[:shield-blocked (:name target)]]}
      :else {:state (assoc-in state [:players target-key :frozen-until] (+ now-ms 3000))
             :events [[:froze-player (:name player) (:name target)]]})))

(defn use-item [state key item target-key now-ms]
  (let [{:keys [name shield? speed-until] :as player} (get-in state [:players key])
        result (case item
                 (:bomb :barricade) (place state player item now-ms)
                 :freeze (freeze-player state key target-key now-ms)
                 :shield (if shield?
                           :effect-active
                           {:state (assoc-in state [:players key :shield?] true)
                            :events [[:activated-shield name]]})
                 :speed (if (active? speed-until now-ms)
                          :effect-active
                          {:state (assoc-in state [:players key :speed-until] (+ now-ms 5000))
                           :events [[:sped-up name]]})
                 :no-item)]
    (if (map? result)
      (update result :state update-in [:players key] dissoc :item)
      result)))

(defn- trigger-bomb [state key cell now-ms]
  (let [{:keys [name score shield?]} (get-in state [:players key])
        {:keys [owner arm expires] :as bomb} (get-in state [:bombs cell])]
    (if (and bomb (not= owner name) (<= arm now-ms) (active? expires now-ms))
      (let [state (update state :bombs dissoc cell)
            damage (min 5 (or score 0))]
        (if shield?
          {:state (update-in state [:players key] dissoc :shield?)
           :events [[:shield-blocked name]]}
          {:state (assoc-in state [:players key :score] (- (or score 0) damage))
           :events (if (pos? damage) [[:lost-points name damage]] [])}))
      {:state state :events []})))

(defn enter-cell [state key cell now-ms]
  (let [{:keys [state events] :as result} (trigger-bomb state key cell now-ms)
        player (get-in state [:players key])
        item (get-in state [:items cell])]
    (if (and item (nil? (:item player)))
      {:state (-> state
                  (assoc-in [:players key :item] item)
                  (update :items dissoc cell))
       :events (conj events [:picked-item (:name player) item])}
      result)))
