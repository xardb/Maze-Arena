
:- module(network, [connect_bot/3]).

:- use_module(library(socket)).
:- use_module(library(readutil)).
:- use_module(knowledge).
:- use_module(parser).
:- use_module(state_sync).
:- use_module(behavior).
:- use_module(tactics).

% Подключение, регистрация и проверка начального состояния
connect_bot(Host, Port, Name) :-
    tcp_socket(Socket),
    setup_call_cleanup(
        tcp_connect(Socket, Host:Port),
        network_session(Socket, Name),
        true
    ).

network_session(Socket, Name) :-
    tcp_open_socket(Socket, StreamPair),
    stream_pair(StreamPair, In, Out),

    setup_call_cleanup(
        setup_streams(In, Out),
        run_session(In, Out, Name),
        close_streams(In, Out)
    ).

% Настройка UTF-8 
setup_streams(In, Out) :-
    set_stream(In, encoding(utf8)),
    set_stream(Out, encoding(utf8)).

close_streams(In, Out) :-
    catch(close(In), _, true),
    catch(close(Out), _, true).

% Подключились ли мы успешно (ответ "Подключён" получен).
:- dynamic joined/0.

% Не отправлять команды до этого момента (get_time, секунды).
:- dynamic idle_until/1.

% Последняя отправленная игровая команда.
:- dynamic last_command/1.

run_session(In, Out, Name) :-
    reset_sync,
    retractall(joined),
    retractall(idle_until(_)),
    set_my_name(Name),
    format(string(Join), 'подключись как бот ~w', [Name]),
    send_line(Out, Join),
    session_loop(In, Out).

send_line(Out, Text) :-
    format(Out, '~s~n', [Text]),
    flush_output(Out).

% Главный цикл: если есть строка от сервера, разобрать её,
% если нет в течение 0.1 с, подумать о следующем шаге.
session_loop(In, Out) :-
    (   wait_for_input([In], [_|_], 0.1)
    ->  read_line_to_string(In, Line),
        (   Line == end_of_file
        ->  throw(error(server_disconnected, session_loop/2))
        ;   format('~s~n', [Line]),
            (   parse_message(Line, Message)
            ->  handle(Message, In, Out)
            ;   format('Неизвестная строка: ~s~n', [Line]),
                session_loop(In, Out)
            )
        )
    ;   act(Out),
        session_loop(In, Out)
    ).

% Обработать сообщение и продолжить цикл (кроме выхода).
handle(goodbye, _, _) :- !.
handle(joined(_), In, Out) :-
    !,
    assertz(joined),
    continue(In, Out).
handle(command_ok(_), In, Out) :-
    !,
    retractall(idle_until(_)),
    continue(In, Out).
handle(error(Code, Text), In, Out) :-
    !,
    format('Ошибка сервера: ~s ~s~n', [Code, Text]),
    (   joined
    ->  note_error(Code),
        hold(0.3),
        continue(In, Out)
    ;   true
    ).
handle(server_time(Ms), In, Out) :-
    !,
    note_server_time(Ms),
    continue(In, Out).
handle(help_start, In, Out) :-
    !,
    skip_help(In),
    continue(In, Out).
handle(Message, In, Out) :-
    process_message(Message, Result),
    note_result(Result),
    react(Result, Out),
    continue(In, Out).

continue(In, Out) :-
    act(Out),
    session_loop(In, Out).

% Запомнить серверное время из завершённого блока.
note_result(block(_, _, Time, _)) :-
    !,
    note_server_time(Time).
note_result(_).

% Пропущена ревизия: один раз запросить полное состояние.
react(block(delta, _, _, resync_needed), Out) :-
    !,
    send_line(Out, "покажи карту").
react(_, _).

% Если можно, отправить одну игровую команду.
act(Out) :-
    (   can_send,
        synced,
        \+ block_open,
        server_now(Now),
        next_command(Now, Command)
    ->  send_line(Out, Command),
        retractall(last_command(_)),
        assertz(last_command(Command)),
        hold(2.0)
    ;   true
    ).

% Если сервер отверг использование предмета, не повторять это сразу.
note_error(Code) :-
    (   memberchk(Code, ["NO_ITEM", "INVALID_TARGET",
                         "INVALID_CELL", "EFFECT_ACTIVE"]),
        last_command(Command),
        server_now(Now)
    ->  note_failed(Now, Command)
    ;   true
    ).

can_send :-
    get_time(Now),
    (   idle_until(Until)
    ->  Now >= Until
    ;   true
    ).

hold(Seconds) :-
    get_time(Now),
    Until is Now + Seconds,
    retractall(idle_until(_)),
    assertz(idle_until(Until)).

skip_help(In) :-
    read_line_to_string(In, Line),
    (   ( Line == end_of_file ; Line == "Конец справки" )
    ->  true
    ;   skip_help(In)
    ).
