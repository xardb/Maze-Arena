(ns maze-arena.state-test
  (:require [clojure.test :refer [deftest is]]
            [maze-arena.state :as state]))

(deftest movement-cooldown-is-per-player-and-starts-only-after-a-step
  (let [world (state/new-state)]
    (dosync
      (alter world assoc :phase :playing
             :players {"alice" {:position [3 3]}
                       "bob" {:position [5 3]}}))
    (is (= :blocked (state/move! world "Alice" :north 100)))
    (is (= :ok (state/move! world "Alice" :east 100)))
    (is (= :ok (state/move! world "BOB" :west 100)))
    (is (= :cooldown (state/move! world "Alice" :east 599)))
    (is (= [4 3] (get-in @world [:players "alice" :position])))
    (is (= :ok (state/move! world "Alice" :east 600)))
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
  (let [world (ref (assoc @(state/new-state)
                          :phase :playing :round 1
                          :maze ["..."]
                          :treasures {[1 0] 5}
                          :players {"alice" {:name "Alice" :position [0 0] :score 27}}))]
    (is (= :ok (state/move! world "Alice" :east 100)))
    (is (= 32 (get-in @world [:players "alice" :score])))
    (is (= {:phase :results :deadline 15100 :winners ["Alice"]}
           (select-keys @world [:phase :deadline :winners])))
    (is (= :not-playing (state/move! world "Alice" :east 600)))))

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
                          :bombs {[2 0] {}}
                          :players {"alice" {:role :player :position [0 0]}
                                    "bot" {:role :bot :position [3 0]}}))]
    (state/advance-phase! world 100)
    (is (= #{[4 0]} (set (keys (:treasures @world)))))
    (state/advance-phase! world 101)
    (is (= 5 (count (:treasures @world))))
    (is (every? #{1 3 5} (vals (:treasures @world))))))
