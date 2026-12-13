(ns maze-arena.maze)

(def layout
  ["###############"
   "#.....#.......#"
   "#####.#####.#.#"
   "#.............#"
   "#.#.###.#####.#"
   "#.............#"
   "#.#.###.#######"
   "#.............#"
   "###.#.#####.###"
   "#.#.#.........#"
   "#.#.#.###.###.#"
   "#...#.#.#.....#"
   "#.#.#.#.#.###.#"
   "#.............#"
   "###############"])

(def ^:private offsets
  {:north [0 -1]
   :south [0 1]
   :west  [-1 0]
   :east  [1 0]})

(defn passable? [board [x y]]
  (= \. (get (get board y) x)))

(defn passable-cells [board]
  (for [[y row] (map-indexed vector board)
        [x tile] (map-indexed vector row)
        :when (= \. tile)]
    [x y]))

(defn step [board [x y] direction]
  (when-let [[dx dy] (get offsets direction)]
    (let [target [(+ x dx) (+ y dy)]]
      (when (passable? board target)
        target))))

(defn reachable-cells [board starts blocked]
  ;; A player on a barricade can leave it, but no step can enter it.
  (loop [pending (into clojure.lang.PersistentQueue/EMPTY starts), seen (set starts)]
    (if-let [cell (peek pending)]
      (let [neighbors (into [] (comp (keep #(step board cell %))
                                     (remove blocked)
                                     (remove seen))
                            (keys offsets))]
        (recur (into (pop pending) neighbors) (into seen neighbors)))
      seen)))
