
:- module(state_sync, [
    process_message/2,
    reset_sync/0,
    synced/0,
    block_open/0 % 
]).

:- use_module(knowledge).


:- dynamic pending_block/4.

:- dynamic current_revision/1.

:- dynamic waiting_full/0.


% Сброс синхронизации при переподключении
reset_sync :-
    retractall(pending_block(_, _, _, _)),
    retractall(current_revision(_)),
    retractall(waiting_full).

% Есть применённое состояние, не ждём полный снимок
synced :-
    current_revision(_),
    \+ waiting_full.


% Процесс сборки блока ещё не закончился
block_open :-
    pending_block(_, _, _, _),
    !.


% Начало полного состояния
process_message(state(Revision, Time), Result) :-
    !,
    start_block(full, Revision, Time, Result).


% Начало обновления
process_message(update(Revision, Time), Result) :-
    !,
    start_block(delta, Revision, Time, Result).


% Завершение полного состояния
process_message(state_end, Result) :-
    !,
    finish_block(full, Result).


% Завершение обновления
process_message(update_end, Result) :-
    !,
    finish_block(delta, Result).


% Накопление записей внутри блока
process_message(Message, collecting) :-
    pending_block(Kind, Revision, Time, Records),
    !,
    retract(pending_block(Kind, Revision, Time, Records)),
    assertz(pending_block(
        Kind,
        Revision,
        Time,
        [Message | Records]
    )).


% Сообщение вне блока
process_message(Message, outside(Message)).


% Начало нового блока
start_block(Kind, Revision, Time, Result) :-
    (   pending_block(_, _, _, _)
    ->  throw(error(nested_state_block, start_block/4))
    ;   assertz(pending_block(Kind, Revision, Time, [])),
        Result = collecting
    ).


% Завершение блока
finish_block(Kind, Result) :-
    (   retract(pending_block(Kind, Revision, Time, ReversedRecords))
    ->  reverse(ReversedRecords, Records),
        apply_block(Kind, Revision, Records, Status),
        Result = block(Kind, Revision, Time, Status)
    ;   throw(error(unexpected_block_end(Kind), finish_block/2))
    ).


% Применение полного состояния
apply_block(full, Revision, Records, applied) :-
    (   current_revision(LastRevision),
        Revision < LastRevision
    ->  throw(error(stale_full_state(Revision), apply_block/4))
    ;   clear_knowledge,
        apply_records(Records),
        set_revision(Revision),
        retractall(waiting_full)
    ).


% Применение обновления
apply_block(delta, Revision, Records, Status) :-
    (   waiting_full
    ->  Status = skipped
    ;   current_revision(LastRevision)
    ->  (   Revision =< LastRevision
        ->  Status = skipped
        ;   Revision =:= LastRevision + 1
        ->  apply_records(Records),
            set_revision(Revision),
            Status = applied
        ;   assertz(waiting_full),
            Status = resync_needed
        )
    ;   throw(error(delta_without_initial_state, apply_block/4))
    ).


% Последовательно применить записи блока
apply_records([]).

apply_records([Record | Rest]) :-
    apply_record(Record),
    apply_records(Rest).


% Обычные игровые факты
apply_record(Fact) :-
    Fact = player(_, _, _, _, _, _, _, _, _, _),
    !,
    update_fact(Fact).

apply_record(Fact) :-
    Fact = treasure(_, _, _),
    !,
    update_fact(Fact).

apply_record(Fact) :-
    Fact = item(_, _, _),
    !,
    update_fact(Fact).

apply_record(Fact) :-
    Fact = bomb(_, _, _, _, _),
    !,
    update_fact(Fact).

apply_record(Fact) :-
    Fact = barricade(_, _, _, _),
    !,
    update_fact(Fact).

apply_record(Fact) :-
    Fact = map_row(_, _),
    !,
    update_fact(Fact).

apply_record(Fact) :-
    Fact = round(_, _, _),
    !,
    update_fact(Fact).

apply_record(Fact) :-
    Fact = next_item(_),
    !,
    update_fact(Fact).

apply_record(Fact) :-
    Fact = winners(_),
    !,
    update_fact(Fact).


% Удаления объектов
apply_record(Removal) :-
    Removal = remove_player(_),
    !,
    remove_fact(Removal).

apply_record(Removal) :-
    Removal = remove_treasure(_, _),
    !,
    remove_fact(Removal).

apply_record(Removal) :-
    Removal = remove_item(_, _),
    !,
    remove_fact(Removal).

apply_record(Removal) :-
    Removal = remove_bomb(_, _),
    !,
    remove_fact(Removal).

apply_record(Removal) :-
    Removal = remove_barricade(_, _),
    !,
    remove_fact(Removal).


% События не изменяют игровую модель
apply_record(event(_)) :-
    !.


apply_record(_).


% Установка текущей ревизии
set_revision(Revision) :-
    retractall(current_revision(_)),
    assertz(current_revision(Revision)).
