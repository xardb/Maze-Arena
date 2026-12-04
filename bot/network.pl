
:- module(network, [connect_bot/3]).

:- use_module(library(socket)).
:- use_module(library(readutil)).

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
    format(Out, 'подключись как бот ~w~n', [Name]),
    flush_output(Out),

    read_line_to_string(In, Response),
    format('Ответ сервера: ~s~n', [Response]),

    read_initial_state(In),

    format(Out, 'выйди из игры~n', []),
    flush_output(Out),

    read_line_to_string(In, ExitResponse),
    format('Ответ на выход: ~s~n', [ExitResponse]).

% Чтение полного блока начального состояния
read_initial_state(In) :-
    read_line_to_string(In, Line),
    (   Line == end_of_file
    ->  throw(error(server_disconnected, read_initial_state/1))
    ;   format('~s~n', [Line]),
        (   Line == "Конец состояния"
        ->  true
        ;   read_initial_state(In)
        )
    ).
