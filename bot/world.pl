:- module(world, [
    inside/2,
    passable/2,
    neighbor/3
]).

:- use_module(knowledge).

% Клетка внутри поля 15x15
inside(X, Y) :-
    between(0, 14, X),
    between(0, 14, Y).

% В клетку можно войти, если она внутри поля, не стена, нет баррикады
passable(X, Y) :-
    inside(X, Y),
    map_row(Y, Row),
    sub_string(Row, X, 1, _, "."),
    \+ barricade(X, Y, _, _).

% Смещение для каждого направления (y растёт вниз)
direction(north,  0, -1).
direction(south,  0,  1).
direction(west,  -1,  0).
direction(east,   1,  0).

% Соседняя проходимая клетка и направление к ней
neighbor(X-Y, Direction, NX-NY) :-
    direction(Direction, DX, DY),
    NX is X + DX,
    NY is Y + DY,
    passable(NX, NY).
