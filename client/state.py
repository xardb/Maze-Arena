"""Локальная модель игрового мира и контроль ревизий.

- GameState хранит локальную копию игрового мира;
- apply_record применяет одну запись (разбор строк — в protocol.py);
- StateHandler собирает блоки Состояние/Обновление, применяет их
  атомарно после строки «Конец ...» и следит за ревизиями.
"""

import time
from collections import deque

from protocol import parse_record

MAX_EVENTS = 50  # сколько строк журнала храним локально


class GameState:
    """Локальная копия игрового мира, собранная из записей сервера."""

    def __init__(self):
        self.rev = -1              # последняя применённая ревизия
        self.now_ms = 0            # последняя серверная отметка времени
        self._sync_monotonic = time.monotonic()
        self.round_number = 0
        self.phase = "ожидание"    # ожидание | подготовка | игра | итоги
        self.round_deadline = 0
        self.next_item_at = 0
        self.maze = []             # 15 строк по 15 символов (# и .)
        self.players = {}          # name -> dict полей игрока
        self.treasures = {}        # (x, y) -> ценность
        self.items = {}            # (x, y) -> тип предмета
        self.bombs = {}            # (x, y) -> {owner, arm, expires}
        self.barricades = {}       # (x, y) -> {owner, expires}
        self.winners = []
        self.events = deque(maxlen=MAX_EVENTS)  # журнал событий

    def update_clock(self, now_ms):
        """Запомнить серверную отметку и момент её получения."""
        self.now_ms = now_ms
        self._sync_monotonic = time.monotonic()

    def estimated_now_ms(self):
        """Текущее серверное время с учётом локального монотонного отсчёта."""
        elapsed = (time.monotonic() - self._sync_monotonic) * 1000
        return int(self.now_ms + elapsed)

    def copy_without_world(self):
        """Новое состояние, унаследовавшее часы и журнал (для полного блока)."""
        fresh = GameState()
        fresh.now_ms = self.now_ms
        fresh._sync_monotonic = self._sync_monotonic
        fresh.events = self.events
        return fresh


def apply_record(state, record):
    """Применить одну разобранную запись к состоянию (кроме событий)."""
    kind = record[0]
    if kind == "round":
        state.round_number, state.phase, state.round_deadline = record[1], record[2], record[3]
    elif kind == "next_item":
        state.next_item_at = record[1]
    elif kind == "row":
        y, row = record[1], record[2]
        # карта приходит строками y=0..14, складываем по индексу
        while len(state.maze) <= y:
            state.maze.append("")
        state.maze[y] = row
    elif kind == "player":
        state.players[record[1]] = record[2]
    elif kind == "treasure":
        state.treasures[record[1]] = record[2]
    elif kind == "item":
        state.items[record[1]] = record[2]
    elif kind == "bomb":
        state.bombs[record[1]] = record[2]
    elif kind == "barricade":
        state.barricades[record[1]] = record[2]
    elif kind == "winners":
        state.winners = record[1]
    elif kind == "delete":
        _, what, key = record
        if what == "player":
            state.players.pop(key, None)
        elif what == "сокровище":
            state.treasures.pop(key, None)
        elif what == "предмет":
            state.items.pop(key, None)
        elif what == "бомбу":
            state.bombs.pop(key, None)
        elif what == "баррикаду":
            state.barricades.pop(key, None)
        # удаление отсутствующего объекта безопасно игнорируется


class StateHandler:
    """Сборка и применение блоков, контроль ревизий.

    feed(line) вызывается для каждой строки от сервера и возвращает
    список команд, которые нужно отправить обратно (например,
    «покажи карту» при разрыве ревизий).
    """

    def __init__(self):
        self.state = GameState()
        self.awaiting_full = False   # ждём полное состояние после разрыва ревизий
        self._header = None          # ("full"|"delta", rev, now_ms) текущего блока
        self._lines = []             # накопленные строки текущего блока

    def feed(self, line):
        parts = line.split()
        if not parts:
            return []

        # отдельная строка часов — ревизию не меняет
        if parts[0] == "Время" and len(parts) == 2:
            try:
                self.state.update_clock(int(parts[1]))
            except ValueError:
                pass
            return []

        # вне блока: ждём заголовок Состояние/Обновление
        if self._header is None:
            if parts[0] in ("Состояние", "Обновление") and len(parts) == 3:
                try:
                    rev, now_ms = int(parts[1]), int(parts[2])
                except ValueError:
                    return []
                block_type = "full" if parts[0] == "Состояние" else "delta"
                self._header = (block_type, rev, now_ms)
                self._lines = []
            return []

        # внутри блока: копим строки до завершения
        end_marker = "Конец состояния" if self._header[0] == "full" else "Конец обновления"
        if line == end_marker:
            return self._finish_block()
        self._lines.append(line)
        return []

    def _finish_block(self):
        block_type, rev, now_ms = self._header
        lines, self._header, self._lines = self._lines, None, []

        records = []
        events = []
        for raw in lines:
            record = parse_record(raw)
            if record is None:
                continue
            if record[0] == "event":
                events.append(record[1])
            else:
                records.append(record)

        if block_type == "full":
            # полный блок с той же или большей ревизией можно принять повторно
            if rev < self.state.rev:
                return []
            old_rev = self.state.rev
            fresh = self.state.copy_without_world()
            fresh.rev = rev
            fresh.update_clock(now_ms)
            for record in records:
                apply_record(fresh, record)
            # журнал не дублируем: события показываем только при новой ревизии
            if rev > old_rev:
                fresh.events.extend(events)
            self.state = fresh
            self.awaiting_full = False
            return []

        # дельта
        if rev <= self.state.rev or self.awaiting_full:
            return []  # устаревшая или пришла до полной синхронизации
        if rev > self.state.rev + 1:
            # разрыв ревизий: пропускаем и один раз просим полное состояние
            self.awaiting_full = True
            return ["покажи карту"]

        for record in records:
            apply_record(self.state, record)
        self.state.rev = rev
        self.state.update_clock(now_ms)
        self.state.events.extend(events)
        return []
