:- module(world, [
    inside/2,
    passable/2,
    dangerous/2,
    neighbor/4
]).

:- use_module(knowledge).

% Клетка находится внутри поля 15x15
inside(X, Y) :-
    between(0, 14, X),
    between(0, 14, Y).

% В клетку можно войти: внутри поля, не стена, нет баррикады
passable(X, Y) :-
    inside(X, Y),
    map_row(Y, Row),
    sub_string(Row, X, 1, _, "."),
    \+ barricade(X, Y, _, _).

% В клетке чужая бомба (свою бомбу владелец не активирует)
dangerous(X, Y) :-
    bomb(X, Y, Owner, _, _),
    (   my_name(Me) -> true ; Me = none ),
    Owner \== Me.

% Смещение для каждого направления (y растёт вниз)
direction(north,  0, -1).
direction(south,  0,  1).
direction(west,  -1,  0).
direction(east,   1,  0).

% Соседняя клетка, в которую можно пойти
% Режим safe обходит чужие бомбы, режим any их не учитывает
neighbor(Mode, X-Y, Direction, NX-NY) :-
    direction(Direction, DX, DY),
    NX is X + DX,
    NY is Y + DY,
    passable(NX, NY),
    allowed(Mode, NX, NY).

allowed(any, _, _).
allowed(safe, X, Y) :-
    \+ dangerous(X, Y).
