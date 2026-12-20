"""Maze Arena — терминальный клиент.

Точка входа: параметры подключения, ввод имени, TCP-подключение,
регистрация на сервере и главный curses-цикл.

Модули: network.py — сеть, protocol.py — разбор строк,
state.py — модель состояния, ui.py — отрисовка.
"""

import argparse
import curses
import locale
import re

locale.setlocale(locale.LC_ALL, "")  # чтобы curses корректно читал UTF-8

from network import TcpClient
from state import StateHandler
from controls import ARROW_COMMANDS, CommandGate, ITEM_COMMANDS, MAX_INPUT_LEN, QUERY_COMMANDS
import ui

NAME_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,16}$")  # ник на входе


def parse_args():
    parser = argparse.ArgumentParser(description="TUI-клиент Maze Arena")
    parser.add_argument("--host", default="127.0.0.1", help="адрес сервера")
    parser.add_argument("--port", type=int, default=5000, help="порт сервера")
    return parser.parse_args()


def ask_name():
    """Спросить имя игрока до входа в curses."""
    while True:
        name = input("Введите имя игрока: ").strip()
        if NAME_PATTERN.match(name):
            return name
        print("Имя: 1-16 символов, латинские буквы, цифры, _ и -")


def connect_and_join(host, port, name):
    """Подключиться и зарегистрироваться на сервере.

    Возвращает TcpClient при успехе, иначе None.
    """
    print(f"Подключение к {host}:{port} ...")
    try:
        client = TcpClient(host, port)
    except OSError as exc:
        print(f"Не удалось подключиться: {exc}")
        return None
    client.start()

    client.send_line(f"подключись как игрок {name}")
    reply = client.poll(timeout=5)

    if reply is None:
        print("Сервер не ответил на регистрацию")
    elif reply.startswith("Подключён"):
        print(reply)
        return client
    else:
        print(f"Сервер отклонил подключение: {reply}")

    client.close()
    return None


class UiState:
    """Состояние строки ввода, окна справки и статуса команды."""

    def __init__(self):
        self.input_mode = False
        self.buffer = ""
        self.gate = CommandGate()
        self.help_lines = []
        self.help_open = False
        self.in_help_block = False
        self.queued_move = None   # один отложенный шаг на время кулдауна
        self.queued_item = None  # последнее нажатие хоткея до ответа сервера

    def send_queued(self, now_ms, send_line):
        """После ответа сервера сначала отправить предмет, затем отложенный шаг."""
        if self.gate.is_pending:
            return
        if self.queued_item:
            command = self.queued_item
            self.queued_item = None
            self.gate.try_send(command, send_line)
        elif self.queued_move and now_ms >= self.gate.move_ready_at:
            command = self.queued_move
            self.queued_move = None
            self.gate.try_send(command, send_line)

    def key_wait_ms(self, now_ms):
        """Ограничить ожидание клавиши, пока есть шаг или ответ от сервера."""
        if self.gate.is_pending:
            return 10
        if self.queued_move:
            return min(100, max(0, self.gate.move_ready_at - now_ms))
        return 100

    def feed_line(self, line):
        """Перехватить строки блока Справка ... Конец справки."""
        if line == "Справка":
            self.in_help_block = True
            self.help_lines = []
            self.help_open = True
            return True
        if self.in_help_block:
            if line == "Конец справки":
                self.in_help_block = False
            else:
                self.help_lines.append(line)
            return True
        return False


def request_move(command, ui_state, client, now_ms):
    """Отправить шаг сразу или отложить ровно один шаг до конца кулдауна."""
    gate = ui_state.gate
    if not gate.is_pending and now_ms >= gate.move_ready_at:
        ui_state.queued_move = None
        gate.try_send(command, client.send_line)
    else:
        ui_state.queued_move = command


def handle_key(key, ui_state, client, closed, now_ms=0, *, held_item=None):
    """Обработать нажатие клавиши (int от get_wch или str). True — выход."""
    gate = ui_state.gate

    if key == curses.KEY_F10:
        return True
    if closed:
        return False

    # get_wch возвращает спецклавиши как int, а Enter/Esc/Backspace как str
    is_enter = key in (curses.KEY_ENTER, 10, 13, "\n", "\r")
    is_esc = key in (27, "\x1b")
    is_backspace = key in (curses.KEY_BACKSPACE, 127, 8, "\x7f", "\x08")

    if key == curses.KEY_F1:
        # запрос справки — не игровая команда, шлём без CommandGate
        ui_state.help_open = True
        try:
            client.send_line("покажи управление")
        except OSError:
            pass
        return False

    if ui_state.help_open:
        if is_esc or key == curses.KEY_F1:
            ui_state.help_open = False
        elif key in ARROW_COMMANDS:
            # первое движение закрывает справку и сразу делает шаг
            ui_state.help_open = False
            request_move(ARROW_COMMANDS[key], ui_state, client, now_ms)
        elif is_enter:
            ui_state.help_open = False
            ui_state.input_mode = True
        return False

    if ui_state.input_mode:
        if is_esc:
            ui_state.input_mode = False
            ui_state.buffer = ""
        elif is_enter:
            command = ui_state.buffer.strip()
            ui_state.input_mode = False
            ui_state.buffer = ""
            if command in QUERY_COMMANDS:
                try:
                    client.send_line(command)
                except OSError:
                    pass
            elif command.casefold().startswith("заморозь "):
                ui_state.queued_item = command
                ui_state.send_queued(now_ms, client.send_line)
            elif command:
                gate.try_send(command, client.send_line)
        elif is_backspace:
            ui_state.buffer = ui_state.buffer[:-1]
        elif isinstance(key, str) and key.isprintable():
            if len(ui_state.buffer) < MAX_INPUT_LEN:
                ui_state.buffer += key
        return False

    if key in ARROW_COMMANDS:
        request_move(ARROW_COMMANDS[key], ui_state, client, now_ms)
    elif key == " ":
        if held_item == "заморозка":
            ui_state.input_mode = True
            ui_state.buffer = "заморозь "
        elif held_item in ITEM_COMMANDS:
            ui_state.queued_item = ITEM_COMMANDS[held_item]
            ui_state.send_queued(now_ms, client.send_line)
    elif is_enter:
        ui_state.input_mode = True
    return False


def set_cursor(screen, visible):
    try:
        curses.curs_set(1 if visible else 0)
    except curses.error:
        pass


def main(screen, client, name, address):
    """Главный цикл: читать сеть без блокировки и перерисовывать экран."""
    set_cursor(screen, False)
    ui.setup_colors()
    screen.keypad(True)
    try:
        curses.set_escdelay(25)  # чтобы стрелки не разбивались таймаутом get_wch
    except AttributeError:
        pass

    handler = StateHandler()
    ui_state = UiState()
    closed = False

    # при первом подключении сразу запрашиваем справку (не останавливает игру)
    try:
        client.send_line("покажи управление")
    except OSError:
        pass

    while True:
        # забрать все строки, накопившиеся с прошлой итерации
        while True:
            line = client.poll()
            if line is None:
                break
            if ui_state.feed_line(line):
                continue
            ui_state.gate.handle_line(line)
            # обработчик состояния может попросить ресинхронизацию
            for command in handler.feed(line):
                try:
                    client.send_line(command)
                except OSError:
                    pass

        if client.is_closed and not closed:
            closed = True
            ui_state.queued_move = None
            ui_state.queued_item = None
            ui_state.gate.on_disconnect()

        # синхронизируем кулдаун шага из подтверждённого состояния сервера
        gate = ui_state.gate
        own = handler.state.players.get(name)
        if own:
            gate.move_ready_at = own["move"]

        now_ms = handler.state.estimated_now_ms()
        if not closed:
            ui_state.send_queued(now_ms, client.send_line)

        set_cursor(screen, ui_state.input_mode and not closed)
        ui.draw_screen(screen, name, address, closed, handler.state, ui_state)

        screen.timeout(ui_state.key_wait_ms(handler.state.estimated_now_ms()))
        try:
            key = screen.get_wch()
        except curses.error:
            key = None  # таймаут ожидания — просто следующий кадр
        if key is not None and handle_key(
                key, ui_state, client, closed, handler.state.estimated_now_ms(),
                held_item=own["item"] if own else None):
            break

    # вежливый выход, если соединение ещё живо
    if not closed:
        try:
            client.send_line("выйди из игры")
        except OSError:
            pass
    client.close()


if __name__ == "__main__":
    args = parse_args()
    name = ask_name()
    client = connect_and_join(args.host, args.port, name)
    if client is not None:
        address = f"{args.host}:{args.port}"
        try:
            curses.wrapper(main, client, name, address)
        except KeyboardInterrupt:
            client.close()
