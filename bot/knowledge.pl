
:- module(knowledge, [
    update_fact/1,
    remove_fact/1,
    clear_knowledge/0
]).

% Динамические факты игрового состояния
:- dynamic player/10.
:- dynamic treasure/3.
:- dynamic item/3.
:- dynamic bomb/5.
:- dynamic barricade/4.
:- dynamic map_row/2.

% Обновление игрока по имени
update_fact(Player) :-
    Player = player(Name, _, _, _, _, _, _, _, _, _),
    !,
    retractall(player(Name, _, _, _, _, _, _, _, _, _)),
    assertz(Player).

% Обновление сокровища по координатам
update_fact(Treasure) :-
    Treasure = treasure(X, Y, _),
    !,
    retractall(treasure(X, Y, _)),
    assertz(Treasure).

% Обновление предмета по координатам
update_fact(Item) :-
    Item = item(X, Y, _),
    !,
    retractall(item(X, Y, _)),
    assertz(Item).

% Обновление бомбы по координатам
update_fact(Bomb) :-
    Bomb = bomb(X, Y, _, _, _),
    !,
    retractall(bomb(X, Y, _, _, _)),
    assertz(Bomb).

% Обновление баррикады по координатам
update_fact(Barricade) :-
    Barricade = barricade(X, Y, _, _),
    !,
    retractall(barricade(X, Y, _, _)),
    assertz(Barricade).

% Обновление строки карты
update_fact(map_row(Y, Row)) :-
    !,
    retractall(map_row(Y, _)),
    assertz(map_row(Y, Row)).

% Удаление игрока по имени
remove_fact(remove_player(Name)) :-
    retractall(player(Name, _, _, _, _, _, _, _, _, _)).

% Удаление сокровища по координатам
remove_fact(remove_treasure(X, Y)) :-
    retractall(treasure(X, Y, _)).

% Удаление предмета по координатам
remove_fact(remove_item(X, Y)) :-
    retractall(item(X, Y, _)).

% Удаление бомбы по координатам
remove_fact(remove_bomb(X, Y)) :-
    retractall(bomb(X, Y, _, _, _)).

% Удаление баррикады по координатам
remove_fact(remove_barricade(X, Y)) :-
    retractall(barricade(X, Y, _, _)).

% Очистка всей базы знаний
clear_knowledge :-
    retractall(player(_, _, _, _, _, _, _, _, _, _)),
    retractall(treasure(_, _, _)),
    retractall(item(_, _, _)),
    retractall(bomb(_, _, _, _, _)),
    retractall(barricade(_, _, _, _)),
    retractall(map_row(_, _)).
