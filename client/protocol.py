"""Разбор строк протокола v2.0 в структуры данных.

Чистые функции без сети и curses: на вход строка от сервера,
на выход кортеж (вид, ...данные) или None для неизвестных строк.
"""


def parse_reply(line):
    """Разобрать ответ сервера на игровую команду.

    Команда выполнена <rev>  -> ("command_done", "<rev>")
    Ошибка <код> <описание>  -> ("error", "<код>", "<описание>")
    Иначе                    -> None
    """
    done_prefix = "Команда выполнена "
    if line.startswith(done_prefix):
        return ("command_done", line[len(done_prefix):])
    error_prefix = "Ошибка "
    if line.startswith(error_prefix):
        sub = line[len(error_prefix):].split(" ", 1)
        return ("error", sub[0], sub[1] if len(sub) == 2 else "")
    return None


def parse_record(line):
    """Разобрать строку-запись в кортеж (вид, ...данные).

    Возвращает None, если строка не является известной записью.
    """
    parts = line.split()
    if not parts:
        return None
    kind = parts[0]
    try:
        if kind == "Раунд":
            # Раунд <n> <phase> <deadline>
            return ("round", int(parts[1]), parts[2], int(parts[3]))
        if kind == "Следующий" and parts[1] == "предмет":
            # Следующий предмет <deadline>
            return ("next_item", int(parts[2]))
        if kind == "Строка":
            # Строка <y> <row>
            return ("row", int(parts[1]), parts[2])
        if kind == "Игрок":
            # Игрок <name> <role> <x> <y> <score> <item> <frozen> <shield> <speed> <move>
            # parts[7] (frozen) пропускаем, сохраняя позиции остальных полей протокола
            int(parts[7])
            return ("player", parts[1], {
                "role": parts[2],
                "x": int(parts[3]),
                "y": int(parts[4]),
                "score": int(parts[5]),
                "item": parts[6],
                "shield": int(parts[8]),
                "speed": int(parts[9]),
                "move": int(parts[10]),
            })
        if kind == "Сокровище":
            # Сокровище <x> <y> <value>
            return ("treasure", (int(parts[1]), int(parts[2])), int(parts[3]))
        if kind == "Предмет":
            # Предмет <x> <y> <type>
            return ("item", (int(parts[1]), int(parts[2])), parts[3])
        if kind == "Бомба":
            # Бомба <x> <y> <owner> <arm> <expires>
            return ("bomb", (int(parts[1]), int(parts[2])), {
                "owner": parts[3],
                "arm": int(parts[4]),
                "expires": int(parts[5]),
            })
        if kind == "Баррикада":
            # Баррикада <x> <y> <owner> <expires>
            return ("barricade", (int(parts[1]), int(parts[2])), {
                "owner": parts[3],
                "expires": int(parts[4]),
            })
        if kind == "Победители":
            # Победители <names> | Победители -
            return ("winners", [] if parts[1:] == ["-"] else parts[1:])
        if kind == "Удали":
            # Удали игрока <name> | Удали <объект> <x> <y>
            if parts[1] == "игрока":
                return ("delete", "player", parts[2])
            return ("delete", parts[1], (int(parts[2]), int(parts[3])))
        if kind == "Событие":
            # Событие <текст> — журнал, не модель
            return ("event", " ".join(parts[1:]))
    except (IndexError, ValueError):
        return None
    return None
