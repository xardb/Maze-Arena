:- module(strategy, [best_treasure/3, my_position/1]).

:- use_module(knowledge).
:- use_module(world).
:- use_module(astar).

% Позиция бота из базы знаний
my_position(X-Y) :-
    my_name(Name),
    player(Name, _, X, Y, _, _, _, _, _, _).

% Лучшее сокровище выбирается как наибольшая ценность на один шаг пути
% Недостижимые сокровища и те, до которых соперник ближе, пропускаются
best_treasure(Me, Target, Path) :-
    (   best_candidate(filtered, Me, Target, Path)
    ->  true
    ;   best_candidate(any, Me, Target, Path)
    ).

best_candidate(Mode, Me, Target, Path) :-
    findall(Score-(Goal-GoalPath),
            candidate(Mode, Me, Goal, GoalPath, Score),
            Candidates),
    max_member(_-(Target-Path), Candidates).

% Подходящее сокровище с его оценкой
candidate(Mode, Me, X-Y, Path, Score) :-
    treasure(X, Y, Value),
    find_path(Me, X-Y, Path),
    length(Path, Length),
    allowed(Mode, X-Y, Length),
    Score is Value / max(Length, 1).

allowed(any, _, _).
allowed(filtered, Goal, Length) :-
    \+ rival_closer(Goal, Length).

% Другой игрок находится ближе
rival_closer(Goal, OurLength) :-
    (   my_name(Me) -> true ; Me = none ),
    player(Other, _, PX, PY, _, _, _, _, _, _),
    Other \== Me,
    manhattan(PX-PY, Goal, Distance),
    Distance < OurLength.
