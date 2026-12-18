
:- module(network, [connect_bot/3]).

:- use_module(library(socket)).
:- use_module(library(readutil)).
:- use_module(knowledge).
:- use_module(parser).
:- use_module(state_sync).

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

run_session(In, Out, Name) :-
    reset_sync,
    set_my_name(Name),
    format(string(Join), 'подключись как бот ~w', [Name]),
    send_line(Out, Join),
    session_loop(In, Out).

send_line(Out, Text) :-
    format(Out, '~s~n', [Text]),
    flush_output(Out).

% Читать и обрабатывать строки сервера
session_loop(In, Out) :-
    read_line_to_string(In, Line),
    (   Line == end_of_file
    ->  throw(error(server_disconnected, session_loop/2))
    ;   format('~s~n', [Line]),
        (   parse_message(Line, Message)
        ->  handle(Message, In, Out)
        ;   format('Неизвестная строка: ~s~n', [Line]),
            session_loop(In, Out)
        )
    ).

handle(goodbye, _, _) :- !.
handle(error(Code, Text), _, _) :-
    !,
    format('Ошибка сервера: ~s ~s~n', [Code, Text]).
handle(help_start, In, Out) :-
    !,
    skip_help(In),
    session_loop(In, Out).
handle(Message, In, Out) :-
    process_message(Message, Result),
    react(Result, Out),
    session_loop(In, Out).

% Пока бот не играет: получил состояние и вышел
react(block(full, _, _, applied), Out) :-
    !,
    send_line(Out, "выйди из игры").
react(block(delta, _, _, resync_needed), Out) :-
    !,
    send_line(Out, "покажи карту").
react(_, _).

skip_help(In) :-
    read_line_to_string(In, Line),
    (   ( Line == end_of_file ; Line == "Конец справки" )
    ->  true
    ;   skip_help(In)
    ).
