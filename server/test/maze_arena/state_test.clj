(ns maze-arena.state-test
  (:require [clojure.test :refer [deftest is]]
            [maze-arena.state :as state]))

(deftest movement-cooldown-is-per-player-and-starts-only-after-a-step
  (let [world (state/new-state)]
    (dosync
      (alter world assoc :players {"alice" {:position [3 3]}
                                   "bob" {:position [5 3]}}))
    (is (= :blocked (state/move! world "Alice" :north 100)))
    (is (= :ok (state/move! world "Alice" :east 100)))
    (is (= :ok (state/move! world "BOB" :west 100)))
    (is (= :cooldown (state/move! world "Alice" :east 599)))
    (is (= [4 3] (get-in @world [:players "alice" :position])))
    (is (= :ok (state/move! world "Alice" :east 600)))
    (is (= [5 3] (get-in @world [:players "alice" :position])))))
