:- module(tactics, [
    item_command/3,
    item_path/2,
    note_failed/2
]).

:- use_module(knowledge).
:- use_module(world).
:- use_module(astar).
:- use_module(strategy).

% Команды использования предметов, которые сервер отверг
% failed_use(Команда, ДоКакогоВремениНеПовторять)
:- dynamic failed_use/2.

note_failed(Now, Command) :-
    Until is Now + 5000,
    retractall(failed_use(Command, _)),
    assertz(failed_use(Command, Until)).

recently_failed(Now, Command) :-
    failed_use(Command, Until),
    Now < Until.

% Команда использования предмета из инвентаря или неудача
item_command(Now, Name, Command) :-
    player(Name, _, X, Y, _, Item, _, Shield, Speed, _),
    Item \== 'нет',
    use_item(Item, Now, Name, X-Y, Shield, Speed, Command),
    \+ recently_failed(Now, Command),
    !.

% use_item(Предмет, Now, Имя, Позиция, Щит, СрокУскорения, Команда)

% Щит действует до конца раунда, поэтому включаем сразу
use_item(щит, _, _, _, 0, _, "активируй щит").

% Ускорение: если эффект не действует и до цели не меньше 4 шагов
use_item(ускорение, Now, _, Pos, _, Speed, "ускорься") :-
    Now >= Speed,
    best_treasure(Pos, _, Path),
    length(Path, Length),
    Length >= 4.

% Бомба: соперник рядом, а клетка свободна
use_item(бомба, _, Name, Pos, _, _, "установи бомбу") :-
    free_cell(Pos),
    rival_near(Name, Pos, 3).

% Баррикада: соперник рядом, клетка свободна и это узкий проход
use_item(баррикада, _, Name, Pos, _, _, "перекрой проход") :-
    free_cell(Pos),
    rival_near(Name, Pos, 3),
    corridor(Pos).

% Другой игрок не дальше D клеток (по манхэттенскому расстоянию)
rival_near(Name, Pos, D) :-
    player(Other, _, RX, RY, _, _, _, _, _, _),
    Other \== Name,
    manhattan(RX-RY, Pos, Distance),
    Distance =< D,
    !.

% В клетке нет сокровища, предмета, бомбы и баррикады
free_cell(X-Y) :-
    \+ treasure(X, Y, _),
    \+ item(X, Y, _),
    \+ bomb(X, Y, _, _, _),
    \+ barricade(X, Y, _, _).

% Узкий проход: из клетки выходит не больше двух путей
corridor(Pos) :-
    findall(D, neighbor(any, Pos, D, _), Exits),
    length(Exits, Count),
    Count =< 2.

% Путь к ближайшему лежащему предмету, не длиннее 6 шагов
item_path(Pos, Path) :-
    findall(Length-Path0,
            (   item(X, Y, _),
                find_path(Pos, X-Y, Path0),
                length(Path0, Length),
                Length >= 1,
                Length =< 6
            ),
            Found),
    keysort(Found, [_-Path | _]).
