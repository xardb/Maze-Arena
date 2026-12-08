"""Maze Arena — терминальный клиент.

Точка входа: параметры подключения, ввод имени, TCP-подключение,
регистрация на сервере и главный curses-цикл.

Модули: network.py — сеть, protocol.py — разбор строк,
state.py — модель состояния, ui.py — отрисовка.
"""

import argparse
import curses
import re
from collections import deque

from network import TcpClient
from state import StateHandler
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


def main(screen, client, name, address):
    """Главный цикл: читать сеть без блокировки и перерисовывать экран."""
    try:
        curses.curs_set(0)  # скрыть курсор
    except curses.error:
        pass
    ui.setup_colors()

    screen.timeout(50)  # getch ждёт максимум 50 мс, цикл не блокируется
    received = deque(maxlen=MAX_LOG_LINES)
    handler = StateHandler()
    closed = False

    while True:
        # забрать все строки, накопившиеся с прошлой итерации
        while True:
            line = client.poll()
            if line is None:
                break
            received.append(line)
            # обработчик состояния может попросить ресинхронизацию
            for command in handler.feed(line):
                try:
                    client.send_line(command)
                except OSError:
                    pass

        if client.is_closed and not closed:
            closed = True

        ui.draw_screen(screen, name, address, received, closed, handler.state)

        if screen.getch() == curses.KEY_F10:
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
