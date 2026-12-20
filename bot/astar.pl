:- module(astar, [find_path/3, manhattan/3]).

:- use_module(library(heaps)).
:- use_module(library(ordsets)).
:- use_module(world).

% Манхэттенское расстояние между клетками.
manhattan(X1-Y1, X2-Y2, D) :-
    D is abs(X1 - X2) + abs(Y1 - Y2).

% Кратчайший путь: список направлений от Start до Goal.
% Сначала ищем путь в обход чужих бомб, если его нет, любой путь.
% Если пути нет вообще, предикат завершается неудачей.
find_path(Start, Goal, Path) :-
    (   search_path(safe, Start, Goal, Path)
    ->  true
    ;   search_path(any, Start, Goal, Path)
    ).

search_path(Mode, Start, Goal, Path) :-
    manhattan(Start, Goal, H),
    list_to_heap([H-node(Start, 0, [])], Open),
    search(Mode, Open, Goal, [], Reversed),
    !,
    reverse(Reversed, Path).

% search(Режим, Очередь, Цель, Посещённые, ПутьЗадомНаперёд)
search(Mode, Open, Goal, Visited, Path) :-
    get_from_heap(Open, _, node(Cell, G, Steps), Rest),
    (   Cell == Goal
    ->  Path = Steps
    ;   ord_memberchk(Cell, Visited)
    ->  search(Mode, Rest, Goal, Visited, Path)
    ;   ord_add_element(Visited, Cell, NewVisited),
        expand(Mode, Cell, G, Steps, Goal, NewVisited, Rest, NewOpen),
        search(Mode, NewOpen, Goal, NewVisited, Path)
    ).

% Добавить в очередь всех непосещённых соседей клетки
expand(Mode, Cell, G, Steps, Goal, Visited, Open, NewOpen) :-
    NewG is G + 1,
    findall(F-node(Next, NewG, [Direction | Steps]),
            (   neighbor(Mode, Cell, Direction, Next),
                \+ ord_memberchk(Next, Visited),
                manhattan(Next, Goal, H),
                F is NewG + H
            ),
            Children),
    add_all(Children, Open, NewOpen).

add_all([], Heap, Heap).
add_all([F-Node | Rest], Heap, Result) :-
    add_to_heap(Heap, F, Node, Next),
    add_all(Rest, Next, Result).
