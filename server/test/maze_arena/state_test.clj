(ns maze-arena.state-test
  (:require [clojure.test :refer [deftest is]]
            [maze-arena.state :as state]))

(deftest mixed-lobbies-allow-four-participants
  (doseq [[humans bots] [[1 3] [2 2] [3 1]]]
    (let [world (state/new-state)]
      (dotimes [index humans]
        (is (= :ok (state/register! world (str "Alice" index) :player))))
      (dotimes [index bots]
        (is (= :ok (state/register! world (str "Bot" index) :bot))))
      (is (= :name-taken (state/register! world "bot0" :player)))
      (is (= :full (state/register! world "ExtraBot" :bot)))
      (is (= :full (state/register! world "ExtraPlayer" :player)))
      (is (= {:player humans :bot bots} (frequencies (map :role (vals (:players @world))))))
      (state/advance-phase! world 0)
      (state/advance-phase! world 15000)
      (is (= :playing (:phase @world)))
      (is (= 4 (count (set (map :position (vals (:players @world))))))))))

(deftest last-slot-is-reserved-for-the-missing-role
  (doseq [[role missing-role] [[:bot :player] [:player :bot]]]
    (let [world (state/new-state)]
      (dotimes [index 3]
        (is (= :ok (state/register! world (str "Joined" index) role))))
      (is (= :full (state/register! world "Extra" role)))
      (state/advance-phase! world 0)
      (is (= :waiting (:phase @world)))
      (is (= :ok (state/register! world "Missing" missing-role)))
      (state/advance-phase! world 0)
      (is (= :preparing (:phase @world))))))

(deftest round-continues-until-the-last-bot-leaves
  (let [world (state/new-state)]
    (state/register! world "Alice" :player)
    (state/register! world "Bot1" :bot)
    (is (= :ok (state/register! world "Bot2" :bot)))
    (state/advance-phase! world 0)
    (state/advance-phase! world 15000)
    (state/unregister! world "Bot1")
    (state/advance-phase! world 15001)
    (is (= :playing (:phase @world)))
    (state/unregister! world "Bot2")
    (state/advance-phase! world 15002)
    (is (= :waiting (:phase @world)))
    (is (empty? (:winners @world)))))

(deftest movement-cooldown-is-per-player-and-starts-only-after-a-step
  (let [world (state/new-state)]
    (dosync
      (alter world assoc :phase :playing
             :players {"alice" {:position [3 3] :role :player}
                       "bob" {:position [5 3] :role :bot}}))
    (is (= :blocked (state/move! world "Alice" :north 100)))
    (is (= :ok (state/move! world "Alice" :east 100)))
    (is (= :ok (state/move! world "BOB" :west 100)))
    (is (= :cooldown (state/move! world "Alice" :east 499)))
    (is (= :cooldown (state/move! world "Bob" :west 499)))
    (is (= [4 3] (get-in @world [:players "alice" :position])))
    (is (= :ok (state/move! world "Alice" :east 500)))
    (is (= :ok (state/move! world "Bob" :west 500)))
    (is (= [5 3] (get-in @world [:players "alice" :position])))))

(deftest competing-steps-award-a-treasure-once
  (let [world (ref (assoc @(state/new-state)
                          :phase :playing
                          :maze ["....."]
                          :treasures {[1 0] 5}
                          :players {"alice" {:name "Alice" :role :player :position [0 0] :score 0}
                                    "bob" {:name "Bob" :role :bot :position [2 0] :score 0}}))
        start (promise)
        alice (future @start (state/move! world "Alice" :east 100))
        bob (future @start (state/move! world "Bob" :west 100))]
    (deliver start true)
    (is (= [:ok :ok] [@alice @bob]))
    (is (= [0 5] (sort (map :score (vals (:players @world))))))
    (is (not (contains? (:treasures @world) [1 0])))
    (is (= 3 (count (:treasures @world))))
    (state/advance-phase! world 101)
    (is (= #{[0 0] [2 0] [3 0] [4 0]} (set (keys (:treasures @world)))))))

(deftest winning-step-keeps-the-score-and-ends-the-round
  (doseq [winning-value [1 5]]
    (let [world (ref (assoc @(state/new-state)
                            :phase :playing :round 1
                            :maze ["..."]
                            :treasures {[1 0] 5 [2 0] winning-value}
                            :players {"alice" {:name "Alice" :position [0 0] :score 54}}))]
      (is (= :ok (state/move! world "Alice" :east 100)))
      (is (= 59 (get-in @world [:players "alice" :score])))
      (is (= :playing (:phase @world)))
      (is (= :ok (state/move! world "Alice" :east 600)))
      (is (= (+ 59 winning-value) (get-in @world [:players "alice" :score])))
      (is (= {:phase :results :deadline 15600 :winners ["Alice"]}
             (select-keys @world [:phase :deadline :winners])))
      (is (= :not-playing (state/move! world "Alice" :west 1100))))))

(deftest round-timeout-declares-all-leaders
  (let [world (ref (assoc @(state/new-state)
                          :phase :playing :round 1 :deadline 315000
                          :maze ["........."]
                          :treasures (into {} (for [x (range 4 9)] [[x 0] 1]))
                          :players {"alice" {:name "Alice" :role :player :position [0 0] :score 8}
                                    "bob" {:name "Bob" :role :player :position [2 0] :score 3}
                                    "bot" {:name "Bot" :role :bot :position [3 0] :score 8}}))]
    (state/advance-phase! world 314999)
    (is (= :playing (:phase @world)))
    (is (= :not-playing (state/move! world "Alice" :east 315000)))
    (is (= [0 0] (get-in @world [:players "alice" :position])))
    (state/advance-phase! world 315000)
    (is (= {:phase :results :deadline 330000 :winners ["Alice" "Bot"]}
           (select-keys @world [:phase :deadline :winners])))))

(deftest results-expiration-starts-a-new-round
  (let [world (state/new-state)]
    (state/register! world "Alice" :player)
    (state/register! world "Bot" :bot)
    (dosync
      (alter world assoc :phase :results :round 1 :deadline 330000
             :winners ["Alice"])
      (alter world update-in [:players "alice"] assoc :score 30 :move-at 315500))
    (state/advance-phase! world 329999)
    (is (= :results (:phase @world)))
    (state/advance-phase! world 330000)
    (is (= {:phase :playing :round 2 :deadline 630000 :winners []}
           (select-keys @world [:phase :round :deadline :winners])))
    (let [players (vals (:players @world))]
      (is (every? #(= [0 0] ((juxt :score :move-at) %)) players))
      (is (= 2 (count (set (map :position players))))))
    (is (= 5 (count (:treasures @world))))))

(deftest results-expiration-waits-for-missing-players
  (let [world (state/new-state)]
    (state/register! world "Alice" :player)
    (state/register! world "Bot" :bot)
    (dosync
      (alter world assoc :phase :results :round 1 :deadline 330000
             :winners ["Alice"] :treasures {[7 7] 3}))
    (state/unregister! world "Bot")
    (state/advance-phase! world 329999)
    (is (= :results (:phase @world)))
    (state/advance-phase! world 330000)
    (is (= {:phase :waiting :round 1 :deadline 0 :winners [] :treasures {}}
           (select-keys @world [:phase :round :deadline :winners :treasures])))
    (is (= :ok (state/register! world "Bot" :bot)))
    (state/advance-phase! world 330001)
    (is (= {:phase :preparing :round 1 :deadline 345001}
           (select-keys @world [:phase :round :deadline])))))

(deftest timer-refills-only-reachable-and-free-cells
  (let [world (ref (assoc @(state/new-state)
                          :phase :playing
                          :maze [".........."]
                          :treasures {}
                          :barricades {[5 0] {:expires 101}}
                          :items {[1 0] :shield}
                          :bombs {[2 0] {:owner "Bot" :arm 100 :expires 200}}
                          :players {"alice" {:role :player :position [0 0]}
                                    "bot" {:role :bot :position [3 0]}}))]
    (state/advance-phase! world 100)
    (is (= #{[4 0]} (set (keys (:treasures @world)))))
    (state/advance-phase! world 101)
    (is (= 5 (count (:treasures @world))))
    (is (every? #{1 3 5} (vals (:treasures @world))))))

(deftest items-spawn-on-the-round-clock-and-stop-at-three
  (let [world (state/new-state)]
    (state/register! world "Alice" :player)
    (state/register! world "Bot" :bot)
    (state/advance-phase! world 0)
    (state/advance-phase! world 15000)
    (is (= 25000 (:next-item-at @world)))
    (state/advance-phase! world 24999)
    (is (empty? (:items @world)))
    (state/advance-phase! world 25000)
    (is (= 1 (count (:items @world))))
    (let [[[x y :as cell] item] (first (:items @world))]
      (is (#{:bomb :barricade :freeze :shield :speed} item))
      (is (= \. (get-in (:maze @world) [y x])))
      (is (not (contains? (:treasures @world) cell)))
      (is (not-any? #(= cell (:position %)) (vals (:players @world)))))
    (doseq [[time item-count] [[35000 2] [45000 3] [55000 3]]]
      (state/advance-phase! world time)
      (is (= item-count (count (:items @world)))))
    (is (= 65000 (:next-item-at @world)))))

(deftest movement-triggers-a-trap-and-picks-up-only-with-an-empty-inventory
  (let [world (ref (assoc @(state/new-state)
                          :phase :playing :maze ["....."]
                          :players {"alice" {:name "Alice" :role :player :position [0 0] :score 3}
                                    "bot" {:name "Bot" :role :bot :position [4 0] :score 0}}
                          :bombs {[1 0] {:owner "Bot" :arm 100 :expires 5000}}
                          :items {[2 0] :speed [3 0] :shield}))]
    (is (= :ok (state/move! world "Alice" :east 100)))
    (is (= 0 (get-in @world [:players "alice" :score])))
    (is (empty? (:bombs @world)))
    (is (= :ok (state/move! world "Alice" :east 600)))
    (is (= :speed (get-in @world [:players "alice" :item])))
    (is (= :ok (state/move! world "Alice" :east 1100)))
    (is (= :speed (get-in @world [:players "alice" :item])))
    (is (= {[3 0] :shield} (:items @world)))))

(deftest skipped-spawn-is-retried-at-the-next-interval
  (let [world (ref (assoc @(state/new-state)
                          :phase :playing :maze [".........."] :next-item-at 100
                          :players {"alice" {:name "Alice" :role :player :position [0 0]}
                                    "bot" {:name "Bot" :role :bot :position [9 0]}}
                          :treasures (into {} (for [x (range 1 6)] [[x 0] 1]))
                          :bombs {[6 0] {:owner "Bot" :arm 50 :expires 101}
                                  [7 0] {:owner "Alice" :arm 50 :expires 40000}}
                          :barricades {[8 0] {:owner "Alice" :expires 40000}}))]
    (state/advance-phase! world 100)
    (is (empty? (:items @world)))
    (is (= 10100 (:next-item-at @world)))
    (state/advance-phase! world 101)
    (is (not (contains? (:bombs @world) [6 0])))
    (is (empty? (:items @world)))
    (state/advance-phase! world 10100)
    (is (= #{[6 0]} (set (keys (:items @world)))))
    (is (= 20100 (:next-item-at @world)))))

(deftest shield-absorbs-freeze-and-speed-does-not-reset-cooldown
  (let [world (ref (assoc @(state/new-state)
                          :phase :playing :maze ["....."]
                          :players {"alice" {:name "Alice" :role :player :position [0 0] :item :freeze}
                                    "bot" {:name "Bot" :role :bot :position [4 0] :item :shield
                                           :move-at 3500}}))]
    (is (= :invalid-target (state/use-item! world "Alice" :freeze "ALICE" 100)))
    (is (= :no-item (state/use-item! world "Alice" :bomb nil 100)))
    (is (= :freeze (get-in @world [:players "alice" :item])))
    (is (= {:events [[:activated-shield "Bot"]]} (state/use-item! world "Bot" :shield nil 100)))
    (is (= {:events [[:shield-blocked "Bot"]]} (state/use-item! world "Alice" :freeze "BOT" 100)))
    (is (nil? (get-in @world [:players "alice" :item])))
    (is (nil? (get-in @world [:players "bot" :frozen-until])))
    (is (nil? (get-in @world [:players "bot" :shield?])))
    (dosync
      (alter world assoc-in [:players "alice" :item] :freeze)
      (alter world assoc-in [:players "bot" :item] :speed))
    (is (= {:events [[:froze-player "Alice" "Bot"]]} (state/use-item! world "Alice" :freeze "Bot" 200)))
    (is (= {:events [[:sped-up "Bot"]]} (state/use-item! world "Bot" :speed nil 200)))
    (dosync
      (alter world assoc-in [:players "alice" :item] :freeze)
      (alter world assoc-in [:players "bot" :item] :speed))
    (is (= :effect-active (state/use-item! world "Alice" :freeze "Bot" 300)))
    (is (= :effect-active (state/use-item! world "Bot" :speed nil 300)))
    (is (= :speed (get-in @world [:players "bot" :item])))
    (is (= :frozen (state/move! world "Bot" :west 3199)))
    (is (= :cooldown (state/move! world "Bot" :west 3200)))
    (is (= :ok (state/move! world "Bot" :west 3500)))
    (is (= 3700 (get-in @world [:players "bot" :move-at])))
    (is (= :cooldown (state/move! world "Bot" :west 3699)))
    (is (= :ok (state/move! world "Bot" :west 3700)))
    (is (= :ok (state/move! world "Bot" :west 5200)))
    (is (= 5600 (get-in @world [:players "bot" :move-at])))))

(deftest bombs-arm-on-time-ignore-the-owner-and-consume-the-shield
  (let [world (ref (assoc @(state/new-state)
                          :phase :playing :maze ["....."] :treasures {[1 0] 3}
                          :players {"alice" {:name "Alice" :role :player :position [1 0] :item :bomb :score 8}
                                    "bot" {:name "Bot" :role :bot :position [2 0] :shield? true :score 9}}))]
    (is (= :invalid-cell (state/use-item! world "Alice" :bomb nil 100)))
    (is (= :bomb (get-in @world [:players "alice" :item])))
    (dosync (alter world assoc :treasures {}))
    (is (= {:events [[:placed-bomb "Alice" [1 0]]]} (state/use-item! world "Alice" :bomb nil 100)))
    (is (= {:owner "Alice" :arm 2100 :expires 30100} (get-in @world [:bombs [1 0]])))
    (is (= :ok (state/move! world "Alice" :west 100)))
    (is (= :ok (state/move! world "Bot" :west 2099)))
    (is (true? (get-in @world [:players "bot" :shield?])))
    (is (= :ok (state/move! world "Alice" :east 2100)))
    (is (contains? (:bombs @world) [1 0]))
    (is (= :ok (state/move! world "Bot" :east 2599)))
    (is (= {:events [[:shield-blocked "Bot"]]} (state/move-with-events! world "Bot" :west 3099)))
    (is (empty? (:bombs @world)))
    (is (= 9 (get-in @world [:players "bot" :score])))
    (is (nil? (get-in @world [:players "bot" :shield?])))))

(deftest barricades-block-entry-until-expiration-and-departures-remove-objects
  (let [world (ref (assoc @(state/new-state)
                          :phase :playing :maze ["....."]
                          :players {"alice" {:name "Alice" :role :player :position [1 0] :item :barricade}
                                    "bot" {:name "Bot" :role :bot :position [2 0] :score 0}}
                          :bombs {[3 0] {:owner "Bot" :arm 1 :expires 50000}
                                  [4 0] {:owner "Alice" :arm 1 :expires 50000}}))]
    (is (= {:events [[:placed-barricade "Alice" [1 0]]]}
           (state/use-item! world "Alice" :barricade nil 100)))
    (is (= :ok (state/move! world "Alice" :west 100)))
    (is (= :blocked (state/move! world "Bot" :west 10099)))
    (state/advance-phase! world 10100)
    (is (= :ok (state/move! world "Bot" :west 10100)))
    (is (empty? (:barricades @world)))
    (dosync (alter world assoc-in [:players "alice" :item] :barricade)
            (alter world assoc :treasures {}))
    (is (= {:events [[:placed-barricade "Alice" [0 0]]]}
           (state/use-item! world "Alice" :barricade nil 10100)))
    (state/unregister! world "ALICE")
    (is (empty? (:barricades @world)))
    (is (= #{[3 0]} (set (keys (:bombs @world)))))))

(deftest round-end-expires-shields-and-restart-clears-the-loadout
  (let [world (ref (assoc @(state/new-state)
                          :phase :playing :round 1 :deadline 100 :next-item-at 100
                          :players {"alice" {:name "Alice" :role :player :position [1 1] :score 8
                                             :shield? true :speed-until 100 :item :freeze}
                                    "bot" {:name "Bot" :role :bot :position [2 1] :score 3}}
                          :items {[3 1] :speed}
                          :bombs {[4 1] {:owner "Bot" :arm 1 :expires 100}}
                          :barricades {[5 1] {:owner "Alice" :expires 100}}))]
    (state/advance-phase! world 100)
    (is (= :results (:phase @world)))
    (is (= 0 (:next-item-at @world)))
    (is (not-any? (get-in @world [:players "alice"]) [:shield? :speed-until]))
    (is (empty? (:bombs @world)))
    (is (empty? (:barricades @world)))
    (state/advance-phase! world 15100)
    (is (= :playing (:phase @world)))
    (is (= 25100 (:next-item-at @world)))
    (is (empty? (:items @world)))
    (is (nil? (get-in @world [:players "alice" :item])))))
