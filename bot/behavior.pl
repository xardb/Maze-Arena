:- module(behavior, [
    next_command/2,
    note_server_time/1,
    server_now/1,
    direction_command/2
]).

:- use_module(knowledge).
:- use_module(strategy).
:- use_module(tactics).

% Последняя отметка серверного времени и момент её получения clock(СерверныеМс, ЛокальныеСекунды)
:- dynamic clock/2.

note_server_time(Ms) :-
    get_time(Local),
    retractall(clock(_, _)),
    assertz(clock(Ms, Local)).

% Оценка текущего серверного времени в миллисекундах
server_now(Now) :-
    clock(ServerMs, Local),
    get_time(T),
    Now is ServerMs + round((T - Local) * 1000).

direction_command(north, "иди на север").
direction_command(south, "иди на юг").
direction_command(west,  "иди на запад").
direction_command(east,  "иди на восток").

% Следующая команда бота или неудача
% Сначала предметы затем шаг
next_command(Now, Command) :-
    round(_, 'игра', _),
    my_name(Name),
    player(Name, _, X, Y, _, Item, Frozen, _, _, Move),
    (   item_command(Now, Name, ItemCommand)
    ->  Command = ItemCommand
    ;   Now >= Frozen,
        % Пауза реакции бота после серверного кулдауна.
        Now >= Move + 50,
        step_direction(X-Y, Item, Direction),
        direction_command(Direction, Command)
    ).

% Направление шага: за близким предметом (если инвентарь пуст), иначе к лучшему сокровищу
step_direction(Pos, Item, Direction) :-
    (   Item == 'нет',
        item_path(Pos, [First | _])
    ->  Direction = First
    ;   best_treasure(Pos, _, [Direction | _])
    ).
