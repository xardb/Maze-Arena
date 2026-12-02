
% Точка входа
:- initialization(main, main).

% Основной предикат 
main :-
    current_prolog_flag(argv, Args),

    (   Args = [Host, PortText, Name]
    ->  (   catch(atom_number(PortText, Port), _, fail),
            integer(Port),
            between(1, 65535, Port)
        ->  format('Maze Arena Bot~n'),
            format('Server: ~w~n', [Host]),
            format('Port: ~w~n', [Port]),
            format('Name: ~w~n', [Name])
        ;   writeln('Error: port must be a number from 1 to 65535.'),
            halt(1)
        )
    ;   writeln('Usage: swipl -s bot/main.pl -- <host> <port> <name>'),
        halt(1)
    ).
