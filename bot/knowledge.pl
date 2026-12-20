
:- module(knowledge, [
    update_fact/1,
    remove_fact/1,
    clear_knowledge/0,
    set_my_name/1,
    my_name/1,
    map_row/2,
    barricade/4,
    treasure/3,
    player/10,
    round/3,
    item/3,
    bomb/5
]).

% Динамические факты игрового состояния
:- dynamic player/10.
:- dynamic treasure/3.
:- dynamic item/3.
:- dynamic bomb/5.
:- dynamic barricade/4.
:- dynamic map_row/2.
:- dynamic round/3.
:- dynamic next_item/1.
:- dynamic winners/1.

% Имя бота (не входит в состояние сервера, не очищается)
:- dynamic my_name/1.

set_my_name(Name) :-
    atom_string(Name, Text),
    retractall(my_name(_)),
    assertz(my_name(Text)).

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

% Обновление информации о раунде
update_fact(round(Number, Phase, Deadline)) :-
    !,
    retractall(round(_, _, _)),
    assertz(round(Number, Phase, Deadline)).

% Обновление срока появления следующего предмета
update_fact(next_item(Deadline)) :-
    !,
    retractall(next_item(_)),
    assertz(next_item(Deadline)).

% Обновление списка победителей
update_fact(winners(Names)) :-
    !,
    retractall(winners(_)),
    assertz(winners(Names)).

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
    retractall(map_row(_, _)),
    retractall(round(_, _, _)),
    retractall(next_item(_)),
    retractall(winners(_)).
