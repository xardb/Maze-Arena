"""Клавиши управления и контроль очереди игровых команд.

По протоколу клиент не должен накапливать очередь шагов:
не более одной игровой команды в ожидании подтверждения или ошибки.
"""

import curses

from protocol import parse_reply

ARROW_COMMANDS = {
    curses.KEY_UP: "иди на север",
    curses.KEY_DOWN: "иди на юг",
    curses.KEY_LEFT: "иди на запад",
    curses.KEY_RIGHT: "иди на восток",
}

# предмет в инвентаре -> команда использования (по пробелу)
ITEM_COMMANDS = {
    "бомба": "установи бомбу",
    "баррикада": "перекрой проход",
    "щит": "активируй щит",
    "ускорение": "ускорься",
}

MAX_INPUT_LEN = 200  # протокол допускает строку до 512 байт UTF-8

# запросы без подтверждения «Команда выполнена» (протокол §2)
QUERY_COMMANDS = {"покажи управление", "покажи карту", "покажи результаты", "выйди из игры"}

# небольшой запас к серверному кулдауну на сетевую задержку
COOLDOWN_MARGIN_MS = 15

DEFAULT_HINT = "Стрелки — движение | Пробел — предмет | Enter — ввод | F1 — справка | F10 — выход"


class CommandGate:
    """Пропускает одну команду за раз и хранит статус для нижней строки."""

    def __init__(self):
        self.pending_command = None
        self.move_ready_at = 0    # серверная отметка, когда разрешён следующий шаг
        self.status_text = ""
        self.status_kind = "info"   # info | ok | error | pending

    @property
    def is_pending(self):
        return self.pending_command is not None

    def try_send(self, command, send_fn):
        """Отправить игровую команду, если предыдущая уже завершена."""
        if self.is_pending or not command.strip():
            return False
        try:
            send_fn(command)
        except OSError:
            return False
        self.pending_command = command
        self.status_text = f"Ожидаем ответ сервера: {command}"
        self.status_kind = "pending"
        return True

    def handle_line(self, line):
        """Учесть ответ сервера на команду (подтверждение или ошибку)."""
        reply = parse_reply(line)
        if reply is None:
            return
        if reply[0] == "command_done":
            sent = self.pending_command
            self.pending_command = None
            self.status_text = f"Выполнено: {sent}" if sent else "Команда выполнена"
            self.status_kind = "ok"
        elif reply[0] == "error":
            _, code, description = reply
            self.pending_command = None
            self.status_text = f"{code}: {description}" if description else f"Ошибка {code}"
            self.status_kind = "error"

    def on_disconnect(self):
        self.pending_command = None
        if self.status_kind != "error":
            self.status_kind = "error"
