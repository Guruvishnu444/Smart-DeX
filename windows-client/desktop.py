"""Smart-DeX live Windows client. Run start.bat from the project root."""

import ctypes
from functools import partial
import math
import queue
import re
import socket
import subprocess
import sys
import threading
import tkinter as tk

from session import Pictures, check_focus, connect, decode
from PIL import ImageWin


LABELS = {
    "com.android.settings": "Settings", "com.android.calculator2": "Calculator",
    "com.coloros.calculator": "Calculator", "com.google.android.calculator": "Calculator",
    "com.coloros.alarmclock": "Clock", "com.google.android.deskclock": "Clock",
    "com.coloros.filemanager": "Files", "com.google.android.apps.nbu.files": "Files",
    "com.google.android.apps.photos": "Google Photos", "com.google.android.gm": "Gmail",
    "com.android.chrome": "Chrome", "com.google.android.googlequicksearchbox": "Google",
    "com.google.android.apps.maps": "Maps", "com.google.android.apps.docs": "Drive",
    "com.android.vending": "Play Store", "com.android.documentsui": "Files",
    "com.coloros.gallery3d": "Photos", "com.android.deskclock": "Clock",
}
FAVORITES = ("Settings", "Calculator", "Clock", "Files", "Chrome")
KEYS = {
    "Escape": 4, "BackSpace": 67, "Delete": 112, "Return": 66, "KP_Enter": 66,
    "Tab": 61, "Left": 21, "Right": 22, "Up": 19, "Down": 20,
    "Home": 122, "End": 123, "Prior": 92, "Next": 93,
}
MOUSE = {1: 1, 2: 3, 3: 2}  # Tk numbers the middle button before the right one.
BG, PANEL, INK, MUTED, ACCENT = "#0c1018", "#18212e", "#eef5fc", "#9baabd", "#60e0c1"
COLORS = ("#70c4fc", "#bfabff", "#ffb685", "#65e0c1", "#ff9ebc", "#cddf83")
BAR = 54


def label(package):
    if package in LABELS:
        return LABELS[package]
    parts = package.split(".")
    name = parts[-2] if len(parts) > 2 and parts[-1] in ("android", "app", "mobile") else parts[-1]
    return re.sub(r"[_-]+", " ", name).title()


def app_list(packages):
    def rank(item):
        name = item[0]
        return (FAVORITES.index(name) if name in FAVORITES else len(FAVORITES), name.casefold(), item[1])
    return sorted(((label(p), p) for p in packages), key=rank)


def viewport(width, height, source):
    """Fit inside the window below the toolbar, without stretching the picture."""
    sw, sh = source
    scale = min(width / sw, max(1, height - BAR) / sh)
    w, h = max(1, round(sw * scale)), max(1, round(sh * scale))
    return (width - w) // 2, BAR + (height - BAR - h) // 2, w, h


def map_point(position, box, source, clamp=False):
    x, y = position
    left, top, width, height = box
    if not clamp and not (left <= x < left + width and top <= y < top + height):
        return None
    sw, sh = source
    return (min(sw - 1, max(0, (x - left) * sw // width)),
            min(sh - 1, max(0, (y - top) * sh // height)))


class Desktop:
    def __init__(self, root, model, packages, video, control, info, notices):
        self.root = root
        self.model = model
        self.apps = app_list(packages)
        self.control = control
        self.video = video
        self.source = info[:2]
        self.display_id = info[2]
        self.notices = notices
        self.errors = queue.SimpleQueue()
        self.focus_results = queue.SimpleQueue()
        self.navigation = 0
        self.pictures = Pictures(self.errors)
        self.worker = threading.Thread(target=decode, args=(video, self.pictures, self.errors),
                                       name="dex-decode", daemon=True)
        self.bitmap = None
        self.pending_move = None
        self.repaint_pending = False
        self.show_apps = True
        self.active = ""
        self.search = ""
        self.page = 0
        self.pages = 1
        self.actions = []
        self.hover = None
        self.full = False
        self.error = None
        self.pending = None
        self.closed = False
        self.width, self.height = 1100, 680
        self.box = viewport(self.width, self.height, self.source)

        root.title("Smart-DeX")
        root.configure(bg=BG)
        root.minsize(760, 490)
        w = min(1360, round(root.winfo_screenwidth() * 0.83))
        h = min(round(root.winfo_screenheight() * 0.82), round(w * 9 / 16) + BAR)
        root.geometry(f"{w}x{h}")
        self.canvas = tk.Canvas(root, bg=BG, highlightthickness=0)
        self.canvas.pack(fill="both", expand=True)
        self.canvas.bind("<Configure>", self.resize)
        self.screen = tk.Frame(self.canvas, bg="#050709", borderwidth=0, highlightthickness=0)
        self.hwnd = ImageWin.HWND(self.screen.winfo_id())
        self.screen.bind("<Expose>", self.expose)
        for target in (self.canvas, self.screen):
            target.bind("<Motion>", self.move)
            target.bind("<ButtonPress>", self.press)
            target.bind("<ButtonRelease>", self.release)
            target.bind("<MouseWheel>", self.wheel)
        self.canvas.bind("<Leave>", lambda _: self.set_hover(None))
        root.bind("<KeyPress>", self.keyboard)
        root.bind("<FocusOut>", self.release_input)
        root.protocol("WM_DELETE_WINDOW", self.close)
        root.report_callback_exception = self.callback_error
        self.canvas.focus_set()

    def run(self):
        self.pictures.worker.start()
        self.worker.start()
        self.root.after(5, self.refresh)
        try:
            self.root.mainloop()
        finally:
            self.closed = True
            try:
                self.video.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            self.worker.join(timeout=2)
            self.pictures.close()
            self.root.destroy()
        if self.error:
            raise RuntimeError(self.error)

    def close(self):
        self.closed = True
        self.root.quit()

    def callback_error(self, kind, error, traceback):
        self.error = str(error) or kind.__name__
        self.close()

    def refresh(self):
        if self.closed:
            return
        # Schedule first so the timer overlaps painting instead of adding to its cost.
        self.root.after(12 if self.show_apps else 4, self.refresh)
        if not self.errors.empty():
            self.error = self.errors.get()
            self.close()
            return
        while not self.focus_results.empty():
            generation, package = self.focus_results.get()
            if generation == self.navigation and not self.show_apps:
                if not package:
                    self.active = ""
                    self.open_apps()
                elif label(package) != self.active:
                    self.active = label(package)
                    self.root.title(f"{self.active}  ·  Smart-DeX")
                    self.draw()
        if not self.notices.empty():
            notice = self.notices.get()
            while not self.notices.empty():
                self.notices.get()
            self.canvas.delete("notice")
            self.canvas.create_rectangle(0, 0, self.width, BAR, fill="#633327", outline="", tags="notice")
            self.canvas.create_text(22, BAR // 2, text=notice, fill="white",
                                    font=("Segoe UI", 11), anchor="w", tags="notice")
            self.root.after(4000, lambda: self.canvas.delete("notice"))
        if self.pictures.ready and not self.show_apps:
            picture = self.pictures.ready.pop()
            if picture.size == self.box[2:]:
                self.paint_video(picture)

    def paint_video(self, picture):
        # Only the final bitmap transfer runs on Tk's input thread. Reuse one
        # native Windows bitmap instead of creating a Tk image for every frame.
        if self.bitmap is None or self.bitmap.size != picture.size:
            self.bitmap = ImageWin.Dib("RGB", picture.size)
        self.bitmap.paste(picture)
        self.bitmap.expose(self.hwnd)

    def expose(self, _event):
        if not self.repaint_pending:
            self.repaint_pending = True
            self.root.after_idle(self.repaint)

    def repaint(self):
        self.repaint_pending = False
        if self.bitmap is not None and not self.show_apps:
            self.bitmap.expose(self.hwnd)

    def resize(self, event):
        self.width, self.height = event.width, event.height
        if self.pending is not None:
            self.root.after_cancel(self.pending)
        self.pending = self.root.after(25, self.draw)

    def text(self, x, y, value, size=11, color=INK, bold=False, anchor="w"):
        self.canvas.create_text(x, y, text=value, fill=color, anchor=anchor,
                                font=("Segoe UI", size, "bold" if bold else "normal"))

    def panel(self, rect, color, radius=10):
        l, t, r, b = rect
        d = radius
        return self.canvas.create_polygon(l+d,t, r-d,t, r,t, r,t+d, r,b-d, r,b,
                                          r-d,b, l+d,b, l,b, l,b-d, l,t+d, l,t,
                                          smooth=True, fill=color, outline="")

    def button(self, rect, title, action, selected=False):
        l, t, r, b = rect
        color = "#204740" if selected else PANEL
        bg = self.panel(rect, color)
        self.actions.append((rect, bg, color, action, ""))
        self.text((l+r)//2, (t+b)//2, title, 10, ACCENT if selected else INK, True, "center")

    def draw(self):
        if self.pending is not None:
            self.root.after_cancel(self.pending)
            self.pending = None
        self.box = viewport(self.width, self.height, self.source)
        self.actions.clear()
        self.hover = None
        self.canvas.delete("all")
        w = self.width
        self.canvas.configure(cursor="", bg=BG if self.show_apps else "#050709")
        self.canvas.create_rectangle(0, 0, w, BAR, outline="", fill="#101822")
        for i in range(4):
            x, y = 20 + (i % 2) * 12, 16 + (i // 2) * 12
            self.panel((x, y, x+9, y+9), ACCENT if i != 2 else "#4b8d9b", 3)
        self.text(54, 26, "Smart-DeX", 13, INK, True)
        self.button((174, 9, 262, 45), "Apps", self.open_apps, self.show_apps)
        self.button((270, 9, 352, 45), "←  Back", self.back)
        if self.active and w >= 940:
            self.text(374, 26, self.active[:21], 10, MUTED)
        self.canvas.create_oval(w-347, 23, w-339, 31, fill=ACCENT, outline="")
        self.text(w-330, 26, f"Live  ·  {self.model[:17]}", 10, ACCENT)
        self.button((w-158, 9, w-16, 45), "Windowed   F11" if self.full else "Full screen   F11", self.fullscreen)
        if self.show_apps:
            self.pictures.resize(None)
            self.screen.place_forget()
            self.draw_apps()
        else:
            left, top, width, height = self.box
            self.screen.place(x=left, y=top, width=width, height=height)
            self.pictures.resize((width, height))

    def draw_apps(self):
        w, h = self.width, self.height
        area = min(w - 88, 1230)
        left = (w - area) // 2
        right = left + area
        y = BAR + 54
        self.text(left, y, "Your apps", 22, INK, True)
        self.panel((right-315, y-22, right, y+22), PANEL)
        self.canvas.create_oval(right-296, y-7, right-284, y+5, outline=MUTED, width=2)
        self.canvas.create_line(right-285, y+4, right-280, y+9, fill=MUTED, width=2)
        self.text(right-266, y, self.search[-25:] or "Type to find an app", 11, INK if self.search else MUTED)
        top = y + 50
        cols = max(3, area // 202)
        rows = max(2, (h - top - 80) // 90)
        step = min(114, (h - top - 80) // rows)
        capacity = cols * rows
        matched = [(n, p) for n, p in self.apps if self.search.casefold() in (n + " " + p).casefold()]
        self.pages = max(1, math.ceil(len(matched) / capacity))
        self.page = min(self.page, self.pages - 1)
        current = matched[self.page*capacity:(self.page+1)*capacity]
        self.first = current[0] if current else None
        if not current:
            self.text(left, top+40, "No matching apps. Press Esc to clear the search.", 12, MUTED)
        for i, (name, package) in enumerate(current):
            row, col = divmod(i, cols)
            x = left + col * area // cols
            y = top + row * step
            end = left + (col+1) * area // cols - 10
            rect = (x, y, end, y+step-10)
            bg = self.panel(rect, PANEL, 13)
            self.actions.append((rect, bg, PANEL, partial(self.launch, name, package), package))
            mid = y + (step-10)//2
            color = COLORS[sum(map(ord, package)) % len(COLORS)]
            self.panel((x+14, mid-20, x+54, mid+20), color, 12)
            initials = "".join(part[0] for part in name.split()[:2]) or "?"
            self.text(x+34, mid, initials.upper(), 12, BG, True, "center")
            length = max(9, (end-x-73)//9)
            self.text(x+66, mid, name if len(name)<=length else name[:length-1]+"…", 10, INK, True)
        self.hint = self.canvas.create_text(left, h-43, anchor="w", text=self.default_hint(),
                                            fill=MUTED, font=("Segoe UI", 10))
        self.button((right-156, h-61, right-113, h-25), "←", lambda: self.turn(-1))
        self.text(right-78, h-43, f"{self.page+1} / {self.pages}", 10, MUTED, anchor="center")
        self.button((right-43, h-61, right, h-25), "→", lambda: self.turn(1))

    def default_hint(self):
        return f"{len(self.apps)} apps   ·   Scroll for more   ·   Ctrl+Space opens Apps"

    def hit(self, x, y):
        for item in self.actions:
            (l, t, r, b), *_ = item
            if l <= x < r and t <= y < b:
                return item
        return None

    def set_hover(self, item):
        if self.hover == item:
            return
        if self.hover:
            self.canvas.itemconfigure(self.hover[1], fill=self.hover[2])
        self.hover = item
        self.canvas.configure(cursor="hand2" if item else "")
        if item:
            self.canvas.itemconfigure(item[1], fill="#293b50")
        if self.show_apps and hasattr(self, "hint"):
            self.canvas.itemconfigure(self.hint, text=item[4][:55] if item and item[4] else self.default_hint())

    def turn(self, step):
        self.page = (self.page + step) % self.pages
        self.draw()

    def launch(self, name, package):
        self.navigation += 1
        self.control.launch(package)
        self.control.send(7)
        self.active = name
        self.show_apps = False
        self.root.title(f"{name}  ·  Smart-DeX")
        self.draw()

    def open_apps(self):
        self.navigation += 1
        self.release_input()
        self.show_apps = True
        self.search = ""
        self.page = 0
        self.root.title("Smart-DeX")
        self.draw()

    def back(self):
        if self.show_apps:
            if self.search:
                self.search = ""
                self.draw()
            elif self.active:
                self.show_apps = False
                self.root.title(f"{self.active}  ·  Smart-DeX")
                self.draw()
        else:
            self.release_input()
            self.control.key(4)
            self.navigation += 1
            self.root.after(500, self.check_back, self.navigation)

    def check_back(self, generation):
        if generation == self.navigation and not self.show_apps:
            threading.Thread(target=check_focus, args=(self.display_id, generation, self.focus_results),
                             name="dex-focus", daemon=True).start()

    def fullscreen(self):
        self.full = not self.full
        self.root.attributes("-fullscreen", self.full)

    def position(self, event):
        if event.widget is self.screen:
            w, h = self.box[2:]
            return map_point((event.x, event.y), (0, 0, w, h), self.source, bool(self.control.buttons))
        return map_point((event.x, event.y), self.box, self.source, bool(self.control.buttons))

    def flush_move(self):
        point, self.pending_move = self.pending_move, None
        if point is not None and point != self.control.last_position and not self.show_apps:
            self.control.mouse(0, 0, point)

    def release_input(self, _event=None):
        self.pending_move = None
        self.control.release()

    def move(self, event):
        self.set_hover(None if event.widget is self.screen else self.hit(event.x, event.y))
        if not self.show_apps:
            point = self.position(event)
            if point is not None:
                # Keep only the latest move in each burst. Presses and releases
                # are sent immediately and always carry their own coordinates.
                if self.pending_move is None:
                    self.root.after(5, self.flush_move)
                self.pending_move = point

    def press(self, event):
        self.canvas.focus_set()
        item = self.hit(event.x, event.y) if event.widget is self.canvas else None
        if item and event.num == 1 and not self.control.buttons:
            item[3]()
        elif not self.show_apps and event.num in MOUSE:
            point = self.position(event)
            if point is not None:
                self.pending_move = None
                self.control.mouse(1, MOUSE[event.num], point)

    def release(self, event):
        if event.num in MOUSE and self.control.buttons:
            self.flush_move()
            self.control.mouse(2, MOUSE[event.num], self.position(event))

    def wheel(self, event):
        if self.show_apps:
            self.turn(-1 if event.delta > 0 else 1)
        else:
            point = self.position(event)
            if point is not None:
                self.control.scroll(point, event.delta / 120, bool(event.state & 1))

    def keyboard(self, event):
        key = event.keysym
        ctrl = bool(event.state & 4)
        if key == "F11":
            self.fullscreen()
        elif ctrl and key == "space":
            self.open_apps()
        elif key == "Escape":
            self.back()
        elif self.show_apps:
            if key in ("Left", "Prior", "Right", "Next"):
                self.turn(-1 if key in ("Left", "Prior") else 1)
            elif key == "Return" and self.first:
                self.launch(*self.first)
            elif key == "BackSpace":
                self.search = self.search[:-1]
                self.page = 0
                self.draw()
            elif event.char and event.char.isprintable() and not ctrl:
                self.search = (self.search + event.char)[:80]
                self.page = 0
                self.draw()
        else:
            meta = (4096 if ctrl else 0) | (1 if event.state & 1 else 0)
            if key in KEYS:
                self.control.key(KEYS[key], meta)
            elif ctrl and len(key) == 1 and "a" <= key.lower() <= "z":
                self.control.key(29 + ord(key.lower()) - ord("a"), meta)
            elif event.char and event.char.isprintable():
                self.control.text(event.char)


def main():
    if sys.platform == "win32":
        ctypes.windll.user32.SetProcessDPIAware()
    with connect() as session:
        root = tk.Tk()
        Desktop(root, *session).run()


if __name__ == "__main__":
    try:
        main()
    except (OSError, EOFError, RuntimeError, ValueError, subprocess.SubprocessError, tk.TclError) as error:
        print(f"Smart-DeX stopped: {error}", file=sys.stderr)
        sys.exit(1)
