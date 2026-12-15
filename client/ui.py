"""Отрисовка интерфейса Maze Arena (curses).

Вся работа с curses собрана здесь. Остальные модули:
network.py — сеть, protocol.py — разбор строк, state.py — модель,
main.py — главный цикл.

Клетка карты занимает 2×1 символа (ширина × высота).
Стиль — минималистичный ретро-терминал: тёмный фон, цветные символы.
"""

import curses
import re
import textwrap
import time
from controls import DEFAULT_HINT

MIN_WIDTH = 100   # минимальный размер терминала
MIN_HEIGHT = 30

CELL_WIDTH = 2    # ширина клетки карты в символах
MAZE_TOP = 7      # где начинается карта
MAZE_LEFT = 2
LOG_LEFT = 36     # правая панель: лидеры и журнал событий

STEP_EVENT_RE = re.compile(r"^Игрок \S+ переместился в \d+ \d+$")


def visible_events(events):
    """Значимые события для журнала (обычные шаги игроков скрываем)."""
    return [event for event in events if not STEP_EVENT_RE.match(event)]


def format_timers(game_state, now_ms):
    """Строка с таймерами раунда и следующего спецпредмета."""
    if game_state.phase == "подготовка":
        left = max(0, (game_state.round_deadline - now_ms + 999) // 1000)
        return f"Подготовка: {left} с"
    if game_state.phase == "игра":
        left = max(0, (game_state.round_deadline - now_ms + 999) // 1000)
        minutes, seconds = divmod(left, 60)
        text = f"Время раунда: {minutes:02d}:{seconds:02d}"
        if game_state.next_item_at > now_ms:
            item_in = (game_state.next_item_at - now_ms + 999) // 1000
            text += f"   Следующий предмет: {item_in} с"
        return text
    if game_state.phase == "итоги":
        return "Матч окончен"
    return "Ожидание игроков..."

# цветовые пары curses: ключ -> номер пары
COLOR_PAIR_IDS = {
    "wall": 1,
    "treasure1": 2,
    "item": 3,
    "bomb": 4,
    "barricade": 5,
    "player1": 6,
    "player2": 7,
    "player3": 8,
    "player4": 9,
    "bot": 10,
    "ok": 11,
    "pending": 12,
    "treasure3": 13,
    "treasure5": 14,
    "freeze": 15,
    "shield": 16,
    "speed": 17,
}

COLOR_DEFINITIONS = {
    "wall": curses.COLOR_BLUE,
    "treasure1": curses.COLOR_YELLOW,
    "treasure3": curses.COLOR_YELLOW,
    "treasure5": curses.COLOR_YELLOW,
    "item": curses.COLOR_MAGENTA,
    "bomb": curses.COLOR_RED,
    "barricade": curses.COLOR_RED,
    "player1": curses.COLOR_CYAN,
    "player2": curses.COLOR_GREEN,
    "player3": curses.COLOR_YELLOW,
    "player4": curses.COLOR_MAGENTA,
    "bot": curses.COLOR_RED,
    "ok": curses.COLOR_GREEN,
    "pending": curses.COLOR_YELLOW,
    "freeze": curses.COLOR_CYAN,
    "shield": curses.COLOR_BLUE,
    "speed": curses.COLOR_GREEN,
}

# расширенная палитра для сокровищ (оранжевый и золотой)
COLOR_256_OVERRIDES = {
    "treasure3": 208,
    "treasure5": 220,
}

PLAYER_COLORS = ["player1", "player2", "player3", "player4"]

# тип предмета -> (символ, цветовой ключ, жирность)
ITEM_STYLES = {
    "бомба": ("o ", "bomb", True),
    "баррикада": ("XX", "barricade", True),
    "заморозка": ("* ", "freeze", True),
    "щит": ("[]", "shield", True),
    "ускорение": (">>", "speed", True),
}


def setup_colors():
    """Инициализировать цветовые пары. Вызывать внутри curses.wrapper."""
    curses.start_color()
    curses.use_default_colors()  # -1 = цвет фона терминала (тёмный)
    has_256 = curses.COLORS >= 256
    for key, color in COLOR_DEFINITIONS.items():
        if has_256 and key in COLOR_256_OVERRIDES:
            color = COLOR_256_OVERRIDES[key]
        curses.init_pair(COLOR_PAIR_IDS[key], color, -1)


def attr(key, bold=False):
    """Атрибуты отрисовки для цветового ключа."""
    value = curses.color_pair(COLOR_PAIR_IDS.get(key, 0))
    return value | curses.A_BOLD if bold else value


def player_color_key(game_state, name):
    """Стабильный цвет игрока по алфавитному порядку имён; бот — отдельный."""
    if game_state.players.get(name, {}).get("role") == "бот":
        return "bot"
    humans = sorted(n for n, p in game_state.players.items() if p.get("role") != "бот")
    index = humans.index(name) if name in humans else 0
    return PLAYER_COLORS[index % len(PLAYER_COLORS)]


def player_cell_text(here, own_name):
    """Текст клетки с игроками: свой всегда справа, nA при двух и более чужих."""
    if own_name in here:
        own_initial = own_name[0].upper()
        others = [n for n in here if n != own_name]
        if len(others) >= 2:
            return f"{len(others)}{own_initial}"
        if len(others) == 1:
            return f"{others[0][0].upper()}{own_initial}"
        return f" {own_initial}"
    initials = "".join(n[0].upper() for n in here[:2])
    return initials.ljust(CELL_WIDTH)


def cell_at(game_state, x, y, own_name=None, now_ms=0, blink_on=True):
    """Содержимое клетки: (текст, цветовой ключ, яркость).

    Чистая функция без curses — легко тестировать. Приоритет:
    игроки > лежащий предмет > сокровище > стена/пол.
    Установленная бомба — «()» и мигает; предмет-бомба — статичный «o ».
    """
    here = sorted(n for n, p in game_state.players.items()
                  if p["x"] == x and p["y"] == y)
    if here:
        color_owner = own_name if own_name in here else here[0]
        return (player_cell_text(here, own_name),
                player_color_key(game_state, color_owner), True)
    if (x, y) in game_state.bombs:
        return "()", "bomb", blink_on
    if (x, y) in game_state.barricades:
        # установленная баррикада выглядит как временная стена
        return "XX", "wall", True
    if (x, y) in game_state.items:
        item_type = game_state.items[(x, y)]
        return ITEM_STYLES.get(item_type, ("! ", "item", True))
    if (x, y) in game_state.treasures:
        value = game_state.treasures[(x, y)]
        color = {1: "treasure1", 3: "treasure3", 5: "treasure5"}.get(value, "treasure1")
        return "▗▖", color, value >= 3
    row = game_state.maze[y] if y < len(game_state.maze) else ""
    if x < len(row) and row[x] == "#":
        return "██", "wall", False
    return "  ", "wall", False


def draw_maze(screen, game_state, own_name):
    """Отрисовать карту 15×15 и подсветить своего игрока."""
    if not game_state.maze:
        screen.addstr(MAZE_TOP, MAZE_LEFT, "Ожидание состояния от сервера...")
        return
    now_ms = game_state.estimated_now_ms()
    monotonic = time.monotonic()
    for y, row in enumerate(game_state.maze):
        for x in range(len(row)):
            blink_on = True
            if (x, y) in game_state.bombs:
                # программное мигание ловушки; после активации — чаще
                armed = now_ms >= game_state.bombs[(x, y)]["arm"]
                rate = 6 if armed else 3  # переключений в секунду
                blink_on = int(monotonic * rate) % 2 == 0
            text, color, bright = cell_at(game_state, x, y, own_name, now_ms, blink_on)
            cell_attr = attr(color, bright)
            if color == "bomb" and not bright:
                cell_attr = attr("bomb") | curses.A_DIM
            screen.addstr(MAZE_TOP + y, MAZE_LEFT + x * CELL_WIDTH,
                          text, cell_attr)
    # своего игрока выделяем инверсией
    own = game_state.players.get(own_name)
    if own:
        text, color, _ = cell_at(game_state, own["x"], own["y"], own_name)
        screen.addstr(MAZE_TOP + own["y"], MAZE_LEFT + own["x"] * CELL_WIDTH,
                      text, attr(color, bold=True) | curses.A_REVERSE)


def leaderboard_rows(game_state, own_name):
    """Строки таблицы лидеров: по убыванию очков, при равенстве — по имени."""
    ordered = sorted(game_state.players.items(),
                     key=lambda item: (-item[1]["score"], item[0].lower()))
    rows = []
    for place, (name, player) in enumerate(ordered, start=1):
        label = name
        if player.get("role") == "бот":
            label += " (бот)"
        if name == own_name:
            label += " *"
        rows.append((place, label, player["score"]))
    return rows


def inventory_text(game_state, own_name):
    """Предмет в инвентаре текущего игрока."""
    own = game_state.players.get(own_name)
    if own is None or own.get("item", "нет") == "нет":
        return "Инвентарь: пусто"
    return f"Инвентарь: {own['item']}"


def effect_lines(game_state, own_name, now_ms):
    """Активные эффекты игрока с оставшимся временем в секундах."""
    own = game_state.players.get(own_name)
    if own is None:
        return []
    effects = []
    if own["frozen"] > now_ms:
        effects.append(f"заморозка: {(own['frozen'] - now_ms) / 1000:.1f} с")
    if own["shield"]:
        effects.append("щит: активен (1 заряд)")
    if own["speed"] > now_ms:
        effects.append(f"ускорение: {(own['speed'] - now_ms) / 1000:.1f} с")
    if own["move"] > now_ms:
        effects.append(f"кулдаун шага: {(own['move'] - now_ms) / 1000:.1f} с")
    return effects


def draw_player_panels(screen, game_state, own_name):
    """Инвентарь и эффекты под картой, таблица лидеров справа."""
    panel_row = MAZE_TOP + 17  # под картой (15 строк + отступ)
    screen.addstr(panel_row, MAZE_LEFT,
                  inventory_text(game_state, own_name), attr("pending", bold=True))

    effects = effect_lines(game_state, own_name, game_state.estimated_now_ms())
    if effects:
        screen.addstr(panel_row + 1, MAZE_LEFT, "Эффекты: " + ", ".join(effects))
    else:
        screen.addstr(panel_row + 1, MAZE_LEFT, "Эффекты: нет")

    # таблица лидеров справа от карты
    screen.addstr(MAZE_TOP, LOG_LEFT, "Таблица лидеров:", attr("pending", bold=True))
    for index, (place, label, score) in enumerate(leaderboard_rows(game_state, own_name)[:4]):
        row_text = f"{place}. {label:<18} {score:>3}"
        is_own = label.endswith(" *")
        screen.addstr(MAZE_TOP + 1 + index, LOG_LEFT,
                      row_text[:max(1, screen.getmaxyx()[1] - LOG_LEFT - 2)],
                      attr("ok", bold=True) if is_own else 0)


def draw_center(screen, y, text, width, attributes=0):
    """Вывести строку по центру, обрезав под ширину терминала."""
    screen.addstr(y, max(0, (width - len(text)) // 2), text[:width - 1], attributes)


def draw_bottom_bar(screen, height, width, closed, ui_state):
    """Строка статуса команды и строка ввода/подсказки внизу экрана."""
    status_row = height - 3
    input_row = height - 2

    if closed:
        screen.addstr(status_row, MAZE_LEFT, "Нажмите F10 для выхода",
                      attr("bomb", bold=True))
        return

    gate = ui_state.gate
    if gate.status_text:
        screen.addstr(status_row, MAZE_LEFT,
                      gate.status_text[:width - MAZE_LEFT - 2],
                      attr(gate.status_kind))

    if ui_state.input_mode:
        prompt = f"Команда: {ui_state.buffer}"
        screen.addstr(input_row, MAZE_LEFT, prompt[:width - 4], attr("ok"))
        cursor_x = min(width - 2, MAZE_LEFT + len(prompt))
        screen.move(input_row, cursor_x)


def draw_box(screen, top, left, box_width, box_height, title):
    """Нарисовать затеняющую рамку поверх экрана и вернуть внутренние координаты."""
    screen.addstr(top, left, "┌" + "─" * (box_width - 2) + "┐")
    for row in range(1, box_height - 1):
        screen.addstr(top + row, left, "│" + " " * (box_width - 2) + "│")
    screen.addstr(top + box_height - 1, left, "└" + "─" * (box_width - 2) + "┘")
    screen.addstr(top, left + 2, f" {title} ", attr("pending", bold=True))
    return top + 1, left + 2, box_width - 4


def draw_help_overlay(screen, help_lines):
    """Окно справки поверх игрового поля."""
    height, width = screen.getmaxyx()
    box_width = min(78, width - 6)
    wrapped = []
    for line in help_lines:
        if line.strip():
            wrapped.extend(textwrap.wrap(line, box_width - 4) or [""])
        else:
            wrapped.append("")
    if not wrapped:
        wrapped = ["Загрузка справки..."]
    box_height = min(height - 4, len(wrapped) + 3)
    top = max(1, (height - box_height) // 2)
    left = (width - box_width) // 2
    inner_y, inner_x, inner_w = draw_box(screen, top, left, box_width, box_height,
                                         "СПРАВКА (Esc — закрыть)")
    for index, line in enumerate(wrapped[:box_height - 2]):
        screen.addstr(inner_y + index, inner_x, line[:inner_w])


def draw_results_overlay(screen, game_state, own_name):
    """Окно итогов матча: победители или ничья, счёт и отсчёт до нового раунда."""
    height, width = screen.getmaxyx()
    box_width = min(56, width - 6)
    now_ms = game_state.estimated_now_ms()
    left = (width - box_width) // 2

    if game_state.winners:
        verdict = "Победитель: " + ", ".join(game_state.winners)
    else:
        verdict = "Ничья!"
    lines = [verdict, ""]
    for place, label, score in leaderboard_rows(game_state, own_name):
        lines.append(f"{place}. {label:<24} {score:>3} очков")
    if game_state.round_deadline > now_ms:
        left_sec = (game_state.round_deadline - now_ms + 999) // 1000
        lines.extend(["", f"Новый раунд через {left_sec} с"])

    box_height = len(lines) + 3
    top = max(1, (height - box_height) // 2)
    inner_y, inner_x, inner_w = draw_box(screen, top, left, box_width, box_height,
                                         f"ИТОГИ РАУНДА {game_state.round_number}")
    for index, line in enumerate(lines):
        bold = index == 0
        screen.addstr(inner_y + index, inner_x, line[:inner_w],
                      attr("ok", bold=True) if bold else 0)


def draw_screen(screen, name, address, closed, game_state, ui_state):
    """Отрисовать весь экран."""
    screen.erase()
    height, width = screen.getmaxyx()

    # проверка минимального размера терминала
    not_enough_width = f"Сделайте терминал шире (минимум {MIN_WIDTH})"
    not_enough_height = f"Сделайте терминал выше (минимум {MIN_HEIGHT})"
    if width < MIN_WIDTH:
        draw_center(screen, height // 2 - 1, not_enough_width, width)
    if height < MIN_HEIGHT:
        draw_center(screen, height // 2, not_enough_height, width)
    if width < MIN_WIDTH or height < MIN_HEIGHT:
        params = f"Параметры консоли: {width}, {height}"
        if height // 2 + 2 < height:
            draw_center(screen, height // 2 + 2, params, width)
        screen.refresh()
        return

    draw_center(screen, 1, "MAZE ARENA", width)
    draw_center(screen, 2, f"Игрок: {name}   Сервер: {address}", width)
    draw_center(screen, 3, DEFAULT_HINT, width)

    now_ms = game_state.estimated_now_ms()
    if closed:
        # вместо сводки — только центрированное сообщение на всю строку
        draw_center(screen, 5, "Соединение с сервером закрыто", width,
                    attr("bomb", bold=True))
    else:
        screen.addstr(5, MAZE_LEFT, format_timers(game_state, now_ms),
                      attr("pending", bold=True))

    draw_maze(screen, game_state, name)
    draw_player_panels(screen, game_state, name)

    # журнал значимых событий справа под таблицей лидеров
    log_top = MAZE_TOP + 6
    screen.addstr(log_top, LOG_LEFT, "Журнал событий:", attr("pending", bold=True))
    events = visible_events(game_state.events)
    max_lines = max(1, height - log_top - 4)
    for index, event in enumerate(events[-max_lines:]):
        screen.addstr(log_top + 1 + index, LOG_LEFT,
                      ("- " + event)[:width - LOG_LEFT - 2])

    draw_bottom_bar(screen, height, width, closed, ui_state)

    # модальные окна поверх игрового поля (сеть и состояние продолжают обновляться)
    if not closed and game_state.phase == "итоги":
        draw_results_overlay(screen, game_state, name)
    if not closed and ui_state.help_open:
        draw_help_overlay(screen, ui_state.help_lines)

    screen.refresh()
