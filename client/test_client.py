"""Тесты TUI-клиента Maze Arena (C9).

Запуск из директории client:
    python3 -m unittest test_client.py -v
или:
    python3 test_client.py
"""

import curses
import socket
import threading
import time
import unittest

from controls import CommandGate
from main import UiState, handle_key
from network import TcpClient
from protocol import parse_record, parse_reply
from state import GameState, StateHandler
from ui import (cell_at, effect_lines, format_timers, inventory_text,
                leaderboard_rows, visible_events)


def feed_lines(handler, lines):
    outbox = []
    for line in lines:
        outbox += handler.feed(line)
    return outbox


FULL_SNAPSHOT = [
    "Состояние 0 10000",
    "Раунд 1 игра 310000",
    "Следующий предмет 30000",
    "Строка 0 ###############",
    "Строка 1 #.............#",
    "Игрок Artemiy игрок 5 7 12 бомба 13500 1 14000 10500",
    "Игрок Bot1 бот 1 1 15 нет 0 0 0 0",
    "Игрок Vova игрок 3 3 12 нет 0 0 0 0",
    "Сокровище 3 4 1",
    "Предмет 2 2 щит",
    "Бомба 6 6 Artemiy 11000 40000",
    "Баррикада 8 8 Vova 20000",
    "Победители -",
    "Событие Раунд 1 начался",
    "Конец состояния",
]


class ProtocolTests(unittest.TestCase):
    def test_parse_all_records(self):
        self.assertEqual(parse_record("Раунд 2 игра 5000"), ("round", 2, "игра", 5000))
        self.assertEqual(parse_record("Следующий предмет 12000"), ("next_item", 12000))
        self.assertEqual(parse_record("Строка 0 ###"), ("row", 0, "###"))
        kind, name, data = parse_record("Игрок Vova игрок 5 7 12 бомба 0 1 0 500")
        self.assertEqual((kind, name, data["score"], data["shield"]), ("player", "Vova", 12, 1))
        self.assertEqual(parse_record("Сокровище 3 4 5"), ("treasure", (3, 4), 5))
        self.assertEqual(parse_record("Предмет 2 2 заморозка"), ("item", (2, 2), "заморозка"))
        self.assertEqual(parse_record("Бомба 6 6 Vova 2000 32000")[2]["owner"], "Vova")
        self.assertEqual(parse_record("Баррикада 8 8 Vova 18000")[1], (8, 8))
        self.assertEqual(parse_record("Победители -"), ("winners", []))
        self.assertEqual(parse_record("Победители Vova Bot1"), ("winners", ["Vova", "Bot1"]))
        self.assertEqual(parse_record("Удали игрока Vova"), ("delete", "player", "Vova"))
        self.assertEqual(parse_record("Удали сокровище 3 4"), ("delete", "сокровище", (3, 4)))
        self.assertEqual(parse_record("Событие Игрок Vova активировал щит"),
                         ("event", "Игрок Vova активировал щит"))

    def test_parse_invalid(self):
        for line in ["", "Подключён Vova", "Сокровище a b c", "Игрок короткая"]:
            self.assertIsNone(parse_record(line), line)

    def test_parse_reply(self):
        self.assertEqual(parse_reply("Команда выполнена 42"), ("command_done", "42"))
        self.assertEqual(parse_reply("Ошибка COOLDOWN Подожди"),
                         ("error", "COOLDOWN", "Подожди"))
        self.assertEqual(parse_reply("Ошибка FORMAT"), ("error", "FORMAT", ""))
        self.assertIsNone(parse_reply("Получено: иди на север"))


class StateTests(unittest.TestCase):
    def test_full_snapshot(self):
        h = StateHandler()
        feed_lines(h, FULL_SNAPSHOT)
        s = h.state
        self.assertEqual(s.rev, 0)
        self.assertEqual(s.phase, "игра")
        self.assertEqual(s.maze[0], "###############")
        self.assertEqual(len(s.players), 3)
        self.assertEqual(s.treasures[(3, 4)], 1)
        self.assertEqual(list(s.events), ["Раунд 1 начался"])

    def test_atomic_delta_application(self):
        h = StateHandler()
        feed_lines(h, FULL_SNAPSHOT)
        h.feed("Обновление 1 10100")
        h.feed("Игрок Vova игрок 3 3 20 нет 0 0 0 0")
        self.assertEqual(h.state.players["Vova"]["score"], 12, "до «Конец обновления» не применяем")
        h.feed("Конец обновления")
        self.assertEqual(h.state.players["Vova"]["score"], 20)
        self.assertEqual(h.state.rev, 1)

    def test_deletions_ignore_missing(self):
        h = StateHandler()
        feed_lines(h, FULL_SNAPSHOT)
        feed_lines(h, [
            "Обновление 1 10100",
            "Удали сокровище 3 4",
            "Удали сокровище 9 9",
            "Удали игрока Ghost",
            "Удали предмет 2 2",
            "Удали бомбу 6 6",
            "Удали баррикаду 8 8",
            "Конец обновления",
        ])
        self.assertEqual(h.state.treasures, {})
        self.assertEqual(h.state.items, {})
        self.assertEqual(h.state.bombs, {})
        self.assertEqual(h.state.barricades, {})

    def test_stale_delta_ignored(self):
        h = StateHandler()
        feed_lines(h, FULL_SNAPSHOT)
        feed_lines(h, ["Обновление 0 10100", "Сокровище 9 9 5", "Конец обновления"])
        self.assertEqual(h.state.rev, 0)
        self.assertNotIn((9, 9), h.state.treasures)

    def test_revision_gap_triggers_single_resync(self):
        h = StateHandler()
        feed_lines(h, FULL_SNAPSHOT)
        out1 = feed_lines(h, ["Обновление 3 10200", "Конец обновления"])
        self.assertEqual(out1, ["покажи карту"])
        self.assertTrue(h.awaiting_full)
        out2 = feed_lines(h, ["Обновление 4 10300", "Конец обновления"])
        self.assertEqual(out2, [], "повторный запрос не шлём")
        feed_lines(h, ["Состояние 4 10400", "Раунд 1 игра 310000",
                       "Сокровище 9 9 5", "Конец состояния"])
        self.assertFalse(h.awaiting_full)
        self.assertEqual(h.state.rev, 4)
        self.assertEqual(h.state.treasures, {(9, 9): 5}, "старый мир заменён целиком")

    def test_repeated_full_snapshot_keeps_journal(self):
        h = StateHandler()
        feed_lines(h, FULL_SNAPSHOT)
        feed_lines(h, ["Состояние 0 10000", "Раунд 1 игра 310000",
                       "Событие Раунд 1 начался", "Конец состояния"])
        self.assertEqual(len(h.state.events), 1)

    def test_clock_without_revision(self):
        h = StateHandler()
        feed_lines(h, FULL_SNAPSHOT)
        h.feed("Время 12000")
        self.assertEqual(h.state.now_ms, 12000)
        self.assertEqual(h.state.rev, 0)
        self.assertGreaterEqual(h.state.estimated_now_ms(), 12000)


class ControlsTests(unittest.TestCase):
    def test_single_pending_command(self):
        gate = CommandGate()
        sent = []
        self.assertTrue(gate.try_send("иди на север", sent.append))
        self.assertFalse(gate.try_send("иди на юг", sent.append))
        self.assertEqual(sent, ["иди на север"])
        gate.handle_line("Команда выполнена 1")
        self.assertFalse(gate.is_pending)
        self.assertEqual(gate.status_kind, "ok")

    def test_error_unblocks(self):
        gate = CommandGate()
        gate.try_send("иди на север", lambda _: None)
        gate.handle_line("Ошибка BLOCKED Стена")
        self.assertFalse(gate.is_pending)
        self.assertEqual(gate.status_kind, "error")
        self.assertIn("BLOCKED", gate.status_text)


class KeyHandlingTests(unittest.TestCase):
    def setUp(self):
        self.sent = []
        self.client = type("Client", (), {"send_line": lambda _, c: self.sent.append(c)})()
        self.ui = UiState()

    def type_text(self, text):
        for ch in text:
            handle_key(ch, self.ui, self.client, False)

    def test_arrows_and_gate(self):
        handle_key(curses.KEY_UP, self.ui, self.client, False)
        handle_key(curses.KEY_LEFT, self.ui, self.client, False)
        self.assertEqual(self.sent, ["иди на север"])
        self.ui.gate.handle_line("Команда выполнена 1")
        handle_key(curses.KEY_LEFT, self.ui, self.client, False)
        self.assertEqual(self.sent[-1], "иди на запад")

    def test_manual_input_utf8_and_escape(self):
        handle_key("\n", self.ui, self.client, False)
        self.assertTrue(self.ui.input_mode)
        self.type_text("установи бомбу")
        handle_key("\x1b", self.ui, self.client, False)
        self.assertFalse(self.ui.input_mode)
        self.assertEqual(self.sent, [])

        handle_key(10, self.ui, self.client, False)
        self.type_text("ускорьсz")
        handle_key(curses.KEY_BACKSPACE, self.ui, self.client, False)
        self.type_text("я")
        handle_key("\r", self.ui, self.client, False)
        self.assertEqual(self.sent, ["ускорься"])

    def test_manual_help_query_does_not_lock_gate(self):
        handle_key("\n", self.ui, self.client, False)
        self.type_text("покажи управление")
        handle_key("\r", self.ui, self.client, False)
        self.assertEqual(self.sent, ["покажи управление"])
        self.assertFalse(self.ui.gate.is_pending)
        for line in ["Справка", "Текст", "Конец справки"]:
            self.ui.feed_line(line)
        self.assertTrue(self.ui.help_open)
        # стрелка закрывает справку и сразу двигает игрока
        handle_key(curses.KEY_UP, self.ui, self.client, False)
        self.assertFalse(self.ui.help_open)
        self.assertEqual(self.sent[-1], "иди на север")

    def test_cooldown_buffers_single_move_without_spam(self):
        self.ui.gate.move_ready_at = 2000
        handle_key(curses.KEY_UP, self.ui, self.client, False, now_ms=1000)
        handle_key(curses.KEY_UP, self.ui, self.client, False, now_ms=1100)
        handle_key(curses.KEY_LEFT, self.ui, self.client, False, now_ms=1200)
        self.assertEqual(self.sent, [], "во время кулдауна сервер не спамим")
        self.assertEqual(self.ui.queued_move, "иди на запад", "храним только последний шаг")

        # кулдаун прошёл — отправляем один отложенный шаг
        self.ui.send_queued(2000, self.client.send_line)
        self.assertEqual(self.sent, ["иди на запад"])
        self.assertIsNone(self.ui.queued_move)

    def test_key_wait_tracks_pending_move_and_its_deadline(self):
        self.assertEqual(self.ui.key_wait_ms(1000), 100)
        handle_key(curses.KEY_UP, self.ui, self.client, False, now_ms=1000)
        self.assertEqual(self.ui.key_wait_ms(1000), 10)
        handle_key(curses.KEY_RIGHT, self.ui, self.client, False, now_ms=1050)
        self.ui.gate.handle_line("Команда выполнена 1")
        self.ui.gate.move_ready_at = 1200
        self.assertEqual(self.ui.key_wait_ms(1080), 100)
        self.assertEqual(self.ui.key_wait_ms(1180), 20)
        self.assertEqual(self.ui.key_wait_ms(1200), 0)

    def test_arrow_at_cooldown_deadline_replaces_the_queued_arrow(self):
        self.ui.gate.move_ready_at = 1200
        handle_key(curses.KEY_UP, self.ui, self.client, False, now_ms=1199)
        handle_key(curses.KEY_RIGHT, self.ui, self.client, False, now_ms=1200)
        self.assertEqual(self.sent, ["иди на восток"])
        self.assertIsNone(self.ui.queued_move)

    def test_item_key_uses_the_item_in_inventory(self):
        commands = {"бомба": "установи бомбу", "баррикада": "перекрой проход",
                    "щит": "активируй щит", "ускорение": "ускорься"}
        for item in commands:
            handle_key(" ", self.ui, self.client, False, held_item=item)
            self.ui.gate.handle_line("Команда выполнена 1")
        self.assertEqual(self.sent, list(commands.values()))

    def test_item_key_ignores_empty_inventory_and_old_number_keys(self):
        handle_key(" ", self.ui, self.client, False, held_item="нет")
        for key in "12345eE":
            handle_key(key, self.ui, self.client, False, held_item="щит")
        self.assertEqual(self.sent, [])
        self.assertFalse(self.ui.input_mode)

    def test_item_hotkey_waits_for_ack_and_precedes_the_next_step(self):
        handle_key(curses.KEY_UP, self.ui, self.client, False)
        handle_key(curses.KEY_LEFT, self.ui, self.client, False)
        handle_key(" ", self.ui, self.client, False, held_item="щит")
        self.assertEqual(self.sent, ["иди на север"])

        self.ui.gate.handle_line("Команда выполнена 1")
        self.ui.send_queued(500, self.client.send_line)
        self.assertEqual(self.sent, ["иди на север", "активируй щит"])

        self.ui.gate.handle_line("Команда выполнена 2")
        self.ui.send_queued(500, self.client.send_line)
        self.assertEqual(self.sent, ["иди на север", "активируй щит", "иди на запад"])

    def test_freeze_hotkey_prompts_for_a_target_name(self):
        handle_key(" ", self.ui, self.client, False, held_item="заморозка")
        self.assertTrue(self.ui.input_mode)
        self.assertEqual(self.ui.buffer, "заморозь ")
        self.assertEqual(self.sent, [])
        self.type_text("Bot2")
        handle_key("\n", self.ui, self.client, False)
        self.assertEqual(self.sent, ["заморозь Bot2"])
        self.assertFalse(self.ui.input_mode)

    def test_freeze_hotkey_keeps_the_target_until_the_previous_ack(self):
        handle_key(curses.KEY_UP, self.ui, self.client, False)
        handle_key(" ", self.ui, self.client, False, held_item="заморозка")
        self.type_text("Bot2")
        handle_key("\n", self.ui, self.client, False)
        self.assertEqual(self.sent, ["иди на север"])

        self.ui.gate.handle_line("Команда выполнена 1")
        self.ui.send_queued(500, self.client.send_line)
        self.assertEqual(self.sent, ["иди на север", "заморозь Bot2"])

    def test_f1_and_esc(self):
        handle_key(curses.KEY_F1, self.ui, self.client, False)
        self.assertTrue(self.ui.help_open)
        self.assertEqual(self.sent, ["покажи управление"])
        handle_key("\x1b", self.ui, self.client, False)
        self.assertFalse(self.ui.help_open)
        self.assertTrue(handle_key(curses.KEY_F10, self.ui, self.client, False))


class UiLogicTests(unittest.TestCase):
    def setUp(self):
        self.state = GameState()
        self.state.maze = ["#.............#"]
        for name, x in [("Artemiy", 9), ("Bot1", 10), ("Vova", 11), ("Kostya", 11)]:
            self.state.players[name] = {
                "role": "бот" if name == "Bot1" else "игрок",
                "x": x, "y": 0, "score": 5 if name == "Vova" else 1,
                "item": "нет", "frozen": 0, "shield": 0, "speed": 0, "move": 0,
            }

    def test_cell_symbols(self):
        s = self.state
        s.treasures[(2, 0)] = 5
        s.items[(3, 0)] = "щит"
        s.items[(4, 0)] = "бомба"
        s.bombs[(5, 0)] = {"owner": "Artemiy", "arm": 5000, "expires": 35000}
        s.barricades[(6, 0)] = {"owner": "Artemiy", "expires": 20000}

        self.assertEqual(cell_at(s, 0, 0)[0], "██")
        self.assertEqual(cell_at(s, 2, 0), ("▗▖", "treasure5", True))
        self.assertEqual(cell_at(s, 3, 0)[0], "[]")
        self.assertEqual(cell_at(s, 4, 0)[0], "o ", "предмет-бомба статичен")
        self.assertEqual(cell_at(s, 5, 0, now_ms=4000, blink_on=True)[0], "()")
        self.assertFalse(cell_at(s, 5, 0, now_ms=4000, blink_on=False)[2])
        self.assertEqual(cell_at(s, 6, 0), ("XX", "wall", True), "баррикада цвета стены")

    def test_player_stacking(self):
        s = self.state
        self.assertEqual(cell_at(s, 9, 0, "Artemiy")[0], " A")
        self.assertEqual(cell_at(s, 11, 0, "Artemiy")[0], "KV")
        s.players["Artemiy"]["x"] = 11
        self.assertEqual(cell_at(s, 11, 0, "Artemiy")[0], "2A")
        s.players["Kostya"]["x"] = 12
        self.assertEqual(cell_at(s, 11, 0, "Artemiy")[0], "VA")

    def test_leaderboard_inventory_effects(self):
        h = StateHandler()
        feed_lines(h, FULL_SNAPSHOT)
        s = h.state
        rows = leaderboard_rows(s, "Artemiy")
        self.assertEqual([r[1] for r in rows], ["Bot1 (бот)", "Artemiy *", "Vova"])
        self.assertEqual(inventory_text(s, "Artemiy"), "Инвентарь: бомба")
        self.assertIn("заморозка: 3.5 с", effect_lines(s, "Artemiy", 10000))
        self.assertIn("щит: активен (1 заряд)", effect_lines(s, "Artemiy", 10000))

    def test_timers_and_event_filter(self):
        s = GameState()
        s.phase = "игра"
        s.round_deadline = 65000
        s.next_item_at = 30000
        self.assertEqual(format_timers(s, 10000),
                         "Время раунда: 00:55   Следующий предмет: 20 с")
        events = ["Раунд 1 начался", "Игрок Vova переместился в 4 5", "Щит игрока Vova сработал"]
        self.assertEqual(visible_events(events), ["Раунд 1 начался", "Щит игрока Vova сработал"])


class NetworkIntegrationTests(unittest.TestCase):
    def test_fragmented_lines_and_resync(self):
        """Сервер режет TCP-поток на куски — клиент собирает полные строки и просит ресинк."""
        server = socket.socket()
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        server.bind(("127.0.0.1", 0))
        server.listen(1)
        port = server.getsockname()[1]
        received = []

        def serve():
            conn, _ = server.accept()
            f = conn.makefile("r", encoding="utf-8")
            join = f.readline()
            received.append(join.rstrip())
            payload = ("Подключён Artemiy\nСостояние 0 100\nРаунд 1 игра 5000\n"
                       "Строка 0 #####\nКонец состояния\n")
            # специально разбиваем посередине UTF-8 и строк
            data = payload.encode("utf-8")
            conn.sendall(data[:17])
            time.sleep(0.03)
            conn.sendall(data[17:53])
            time.sleep(0.03)
            conn.sendall(data[53:])
            # шлём дельту с пропуском ревизии -> клиент должен запросить карту
            conn.sendall("Обновление 5 200\nКонец обновления\n".encode("utf-8"))
            received.append(f.readline().rstrip())
            conn.close()
            server.close()

        thread = threading.Thread(target=serve, daemon=True)
        thread.start()

        client = TcpClient("127.0.0.1", port)
        client.start()
        client.send_line("подключись как игрок Artemiy")
        handler = StateHandler()
        deadline = time.time() + 3
        while time.time() < deadline and len(received) < 2:
            line = client.poll()
            if line is not None:
                for cmd in handler.feed(line):
                    client.send_line(cmd)
            else:
                time.sleep(0.01)
        thread.join(timeout=2)
        client.close()

        self.assertEqual(handler.state.rev, 0)
        self.assertEqual(handler.state.maze, ["#####"])
        self.assertEqual(received, ["подключись как игрок Artemiy", "покажи карту"])


if __name__ == "__main__":
    unittest.main()
