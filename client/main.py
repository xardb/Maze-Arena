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
from collections import deque

locale.setlocale(locale.LC_ALL, "")  # чтобы curses корректно читал UTF-8

from network import TcpClient
from state import StateHandler
from controls import ARROW_COMMANDS, CommandGate, MAX_INPUT_LEN
import ui

NAME_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,16}$")  # ник на входе
MAX_LOG_LINES = 50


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
    """Состояние строки ввода и последнего статуса команды."""

    def __init__(self):
        self.input_mode = False
        self.buffer = ""
        self.gate = CommandGate()


def handle_key(key, ui_state, client, closed):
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

    if ui_state.input_mode:
        if is_esc:
            ui_state.input_mode = False
            ui_state.buffer = ""
        elif is_enter:
            command = ui_state.buffer.strip()
            ui_state.input_mode = False
            ui_state.buffer = ""
            if command:
                gate.try_send(command, client.send_line)
        elif is_backspace:
            ui_state.buffer = ui_state.buffer[:-1]
        elif isinstance(key, str) and key.isprintable():
            if len(ui_state.buffer) < MAX_INPUT_LEN:
                ui_state.buffer += key
        return False

    if key in ARROW_COMMANDS:
        gate.try_send(ARROW_COMMANDS[key], client.send_line)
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

    screen.timeout(100)  # ожидание клавиши не блокирует отрисовку
    received = deque(maxlen=MAX_LOG_LINES)
    handler = StateHandler()
    ui_state = UiState()
    closed = False

    while True:
        # забрать все строки, накопившиеся с прошлой итерации
        while True:
            line = client.poll()
            if line is None:
                break
            received.append(line)
            ui_state.gate.handle_line(line)
            # обработчик состояния может попросить ресинхронизацию
            for command in handler.feed(line):
                try:
                    client.send_line(command)
                except OSError:
                    pass

        if client.is_closed and not closed:
            closed = True
            ui_state.gate.on_disconnect()

        set_cursor(screen, ui_state.input_mode and not closed)
        ui.draw_screen(screen, name, address, received, closed, handler.state, ui_state)

        try:
            key = screen.get_wch()
        except curses.error:
            key = None  # таймаут ожидания — просто следующий кадр
        if key is not None and handle_key(key, ui_state, client, closed):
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
