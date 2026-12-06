
:- module(parser, [parse_message/2]).

% Разбор строки в Prolog-терм
parse_message(Line, Message) :-
    string_codes(Line, Codes),
    phrase(message(Message), Codes).

% Заголовок полного состояния
message(state(Revision, Time)) -->
    "Состояние", space,
    number(Revision), space,
    number(Time).

% Заголовок обновления
message(update(Revision, Time)) -->
    "Обновление", space,
    number(Revision), space,
    number(Time).

% Информация о раунде
message(round(Number, Phase, Deadline)) -->
    "Раунд", space,
    number(Number), space,
    token(PhaseText), space,
    number(Deadline),
    { atom_string(Phase, PhaseText) }.

% Строка карты
message(map_row(Y, Row)) -->
    "Строка", space,
    number(Y), space,
    token(Row).

% Игрок
message(player(Name, Role, X, Y, Score, Item,
              Frozen, Shield, Speed, Move)) -->
    "Игрок", space,
    token(Name), space,
    token(RoleText), space,
    number(X), space,
    number(Y), space,
    number(Score), space,
    token(ItemText), space,
    number(Frozen), space,
    number(Shield), space,
    number(Speed), space,
    number(Move),
    {
        atom_string(Role, RoleText),
        atom_string(Item, ItemText)
    }.

% Сокровище
message(treasure(X, Y, Value)) -->
    "Сокровище", space,
    number(X), space,
    number(Y), space,
    number(Value).

% Предмет
message(item(X, Y, Type)) -->
    "Предмет", space,
    number(X), space,
    number(Y), space,
    token(Type).

% Бомба
message(bomb(X, Y, Owner, Arm, Expires)) -->
    "Бомба", space,
    number(X), space,
    number(Y), space,
    token(Owner), space,
    number(Arm), space,
    number(Expires).

% Баррикада
message(barricade(X, Y, Owner, Expires)) -->
    "Баррикада", space,
    number(X), space,
    number(Y), space,
    token(Owner), space,
    number(Expires).

% Завершение блоков
message(state_end) -->
    "Конец состояния".

message(update_end) -->
    "Конец обновления".

% Победители
message(winners(Names)) -->
    "Победители", space,
    token(Text),
    {
        ( Text = "-"
        -> Names = []
        ;  split_string(Text, ",", "", Names)
        )
    }.

% Периодическое время сервера
message(server_time(Time)) -->
    "Время", space,
    number(Time).

% Вспомогательные правила

space --> " ".

number(Number) -->
    digits(Codes),
    { number_codes(Number, Codes) }.

digits([Digit|Rest]) -->
    digit(Digit),
    digits_rest(Rest).

digits_rest([Digit|Rest]) -->
    digit(Digit),
    !,
    digits_rest(Rest).
digits_rest([]) --> [].

digit(Code) -->
    [Code],
    { code_type(Code, digit) }.

token(Text) -->
    token_codes(Codes),
    { string_codes(Text, Codes) }.

token_codes([Code|Rest]) -->
    non_space(Code),
    token_rest(Rest).

token_rest([Code|Rest]) -->
    non_space(Code),
    !,
    token_rest(Rest).
token_rest([]) --> [].

non_space(Code) -->
    [Code],
    { \+ code_type(Code, space) }.
