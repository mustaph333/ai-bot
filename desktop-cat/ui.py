# ============================================================
#  ui.py - Bro professional overlay (core)
#
#  Clean Skydive-like bar: orb + status
#  (idle/listening/thinking/speaking/acting), transcript,
#  reply/action text, inline Yes/No confirmation, Talk /
#  Type / Settings / Stop controls. No character art.
#  Frameless, always on top, draggable. Esc stops a task.
# ============================================================

import math
import os
import time
import tkinter as tk

WIDTH = 440
HEIGHT = 168
BG = "#10141c"
PANEL = "#171d29"
TEXT = "#f2f5fa"
MUTED = "#9aa7ba"
ACCENT = "#3b82f6"

STATUS = {
    "idle": ("Idle", "#64748b"),
    "listening": ("Listening", "#22c55e"),
    "thinking": ("Thinking", "#f59e0b"),
    "speaking": ("Speaking", "#3b82f6"),
    "acting": ("Acting", "#a855f7"),
    "confirm": ("Confirm", "#ef4444"),
}


def status_style(state):
    """(label, colour) for a status; unknown -> idle."""
    return STATUS.get(str(state or "idle").lower(),
                      STATUS["idle"])


class BroUI:
    """Overlay bar. Callbacks: on_message(text), on_voice(),
    on_stop(); menu_actions dict may hold settings /
    install_icon / start_with_windows /
    stop_starting_with_windows / check_updates."""

    def __init__(self, on_message, on_voice=None,
                 menu_actions=None, on_stop=None):
        self.on_message = on_message
        self.on_voice = on_voice
        self.on_stop = on_stop
        self.menu_actions = menu_actions or {}
        self.input_mode = "voice"
        self.status = "idle"
        self._drag = None
        self._moved = False
        self._reply_job = None
        self._confirm = None      # (on_yes, on_no)
        self._anim_t = 0.0
        self._last_activity = time.monotonic()

        self.root = tk.Tk()
        self.root.title("Bro")
        self.root.overrideredirect(True)
        self.root.attributes("-topmost", True)
        self.root.configure(bg=BG)
        screen_w = self.root.winfo_screenwidth()
        screen_h = self.root.winfo_screenheight()
        x = max(0, screen_w - WIDTH - 24)
        y = max(0, screen_h - HEIGHT - 72)
        self.root.geometry(f"{WIDTH}x{HEIGHT}+{x}+{y}")
        try:
            icon = os.path.join(
                os.path.dirname(os.path.abspath(__file__)),
                "assets", "bro.ico")
            if os.path.exists(icon):
                self.root.iconbitmap(icon)
        except Exception:
            pass

        # Header: orb canvas + Bro + status pill.
        header = tk.Frame(self.root, bg=BG)
        header.pack(fill="x", padx=12, pady=(10, 2))
        self.orb = tk.Canvas(header, width=52, height=52,
                             bg=BG, highlightthickness=0)
        self.orb.pack(side="left")
        title_box = tk.Frame(header, bg=BG)
        title_box.pack(side="left", padx=8)
        tk.Label(title_box, text="Bro", bg=BG, fg=TEXT,
                 font=("Segoe UI", 16, "bold")).pack(anchor="w")
        self.status_label = tk.Label(
            title_box, text="Idle", bg=BG, fg=MUTED,
            font=("Segoe UI", 10))
        self.status_label.pack(anchor="w")
        for label, command in (
                ("Stop", self._stop), ("Settings", self._settings),
                ("✕", self.root.destroy)):
            tk.Button(header, text=label, command=command,
                      bg=PANEL, fg=TEXT, relief="flat",
                      font=("Segoe UI", 9), padx=8, pady=3,
                      activebackground=ACCENT,
                      activeforeground="white").pack(
                          side="right", padx=2)

        # Transcript / reply / action area.
        self.body = tk.Label(
            self.root, text="Say “Bro, …” or click Talk. "
                            "Ask “what can you do?” anytime.",
            bg=PANEL, fg=TEXT, font=("Segoe UI", 11),
            wraplength=WIDTH - 40, justify="left",
            anchor="nw", padx=12, pady=10)
        self.body.pack(fill="both", expand=True,
                       padx=12, pady=6)

        # Inline confirmation (hidden until needed).
        self.confirm_row = tk.Frame(self.root, bg=BG)
        tk.Button(self.confirm_row, text="Yes, do it",
                  command=lambda: self._answer_confirm(True),
                  bg=ACCENT, fg="white", relief="flat",
                  font=("Segoe UI", 10, "bold"),
                  padx=14, pady=5).pack(side="left", padx=4)
        tk.Button(self.confirm_row, text="No",
                  command=lambda: self._answer_confirm(False),
                  bg=PANEL, fg=TEXT, relief="flat",
                  font=("Segoe UI", 10),
                  padx=14, pady=5).pack(side="left", padx=4)

        # Controls + text input.
        controls = tk.Frame(self.root, bg=BG)
        controls.pack(fill="x", padx=12, pady=(0, 10))
        tk.Button(controls, text="🎙 Talk", command=self.talk,
                  bg=ACCENT, fg="white", relief="flat",
                  font=("Segoe UI", 10, "bold"),
                  padx=12, pady=5).pack(side="left", padx=2)
        tk.Button(controls, text="Type", command=self.open_input,
                  bg=PANEL, fg=TEXT, relief="flat",
                  font=("Segoe UI", 10),
                  padx=12, pady=5).pack(side="left", padx=2)
        self.entry = tk.Entry(controls, font=("Segoe UI", 11),
                              bg=PANEL, fg=TEXT,
                              insertbackground=TEXT, relief="flat")
        self.entry.pack(side="left", fill="x", expand=True,
                        padx=6, ipady=5)
        self.entry.bind("<Return>", self._send_entry)
        self.entry.bind("<Escape>", lambda e: self._escape())

        for widget in (header, self.orb):
            widget.bind("<ButtonPress-1>", self._press)
            widget.bind("<B1-Motion>", self._dragging)
            widget.bind("<ButtonRelease-1>", self._release)
            widget.bind("<Button-3>", self._show_menu)
        self.root.bind("<Escape>", self._escape)
        self.root.bind("<Control-space>",
                       lambda e: self.open_input())
        self.root.bind("<Control-Alt-s>", self._escape)
        self._animate()

    # ---------- status ----------

    def note_activity(self):
        self._last_activity = time.monotonic()

    def set_status(self, state, text=None):
        self.status = str(state or "idle").lower()
        label, colour = status_style(self.status)

        def apply():
            self.status_label.configure(
                text=text or label, fg=colour)
            self._draw_orb()
        self.root.after(0, apply)
        self.note_activity()

    def set_listening(self, listening=True):
        self.set_status("listening" if listening else "idle")

    def set_thinking(self, thinking=True):
        self.set_status("thinking" if thinking else "idle")

    def set_speaking(self, seconds=4):
        self.set_status("speaking")

    def set_acting(self, acting=True):
        self.set_status("acting" if acting else "idle")

    def celebrate(self):
        self.set_status("idle", "Done")

    def _draw_orb(self):
        canvas = getattr(self, "orb", None)
        if canvas is None:
            return
        _, colour = status_style(self.status)
        pulse = 1.0 + 0.08 * math.sin(self._anim_t * 4)
        if self.status == "idle":
            pulse = 1.0 + 0.03 * math.sin(self._anim_t * 1.5)
        canvas.delete("all")
        for radius, width in ((24, 2), (18, 2)):
            r = radius * pulse
            canvas.create_oval(26 - r, 26 - r, 26 + r, 26 + r,
                               outline=colour, width=width)
        r = 11 * pulse
        canvas.create_oval(26 - r, 26 - r, 26 + r, 26 + r,
                           fill=colour, outline="")

    def _animate(self):
        self._anim_t += 0.05
        self._draw_orb()
        self.root.after(50, self._animate)

    # ---------- text ----------

    def show_reply(self, text, seconds=14, status=None):
        if not text:
            return
        if status:
            self.set_status(status)
        elif text.strip() == "...":
            self.set_status("thinking")

        def apply():
            self.body.configure(text=text)
            if self._reply_job:
                self.root.after_cancel(self._reply_job)
            self._reply_job = self.root.after(
                max(2, int(seconds)) * 1000,
                lambda: self.set_status("idle"))
        self.root.after(0, apply)
        self.note_activity()

    def show_transcript(self, text):
        self.show_reply(f"You: {text}", seconds=8,
                        status="thinking")

    def show_partial(self, text):
        if text:
            self.show_reply(f"🎙 {text}…", seconds=8,
                            status="listening")

    def show_marker(self, x, y, label=""):
        """Ring where the agent is about to click (1.4s)."""
        def draw():
            win = tk.Toplevel(self.root)
            win.overrideredirect(True)
            win.attributes("-topmost", True)
            win.configure(bg="#111111")
            canvas = tk.Canvas(win, width=90, height=90,
                               bg="#111111",
                               highlightthickness=0)
            canvas.pack()
            canvas.create_oval(8, 8, 82, 82, outline=ACCENT,
                               width=4)
            canvas.create_oval(38, 38, 52, 52, outline=ACCENT,
                               width=3)
            if label:
                canvas.create_text(45, 78, text=label[:24],
                                   fill="white",
                                   font=("Segoe UI", 8))
            win.geometry(f"+{max(0, int(x) - 45)}+"
                         f"{max(0, int(y) - 45)}")
            self.root.after(1400, win.destroy)
        self.root.after(0, draw)

    # ---------- confirmation ----------

    def ask_confirmation(self, question, on_yes, on_no=None):
        """Inline Yes/No. Thread-safe; Esc = No."""
        def apply():
            self._confirm = (on_yes, on_no)
            self.set_status("confirm")
            self.body.configure(text=question)
            self.confirm_row.pack(fill="x", padx=12,
                                  pady=(0, 6))
            self.root.lift()
            self.root.focus_force()
        self.root.after(0, apply)

    def _answer_confirm(self, yes):
        confirm, self._confirm = self._confirm, None
        self.confirm_row.pack_forget()
        self.set_status("acting" if yes else "idle")
        if not confirm:
            return
        callback = confirm[0] if yes else confirm[1]
        if callback:
            callback()

    # ---------- input / controls ----------

    def talk(self):
        self.note_activity()
        self.set_status("listening")
        if self.on_voice:
            self.on_voice()

    def set_input_mode(self, mode):
        self.input_mode = "type" if mode == "type" else "voice"
        if self.input_mode == "type":
            self.open_input()
        else:
            self.show_reply("Voice mode. Click Talk or say "
                            "“Bro, …”.", seconds=6)
        return self.input_mode

    def open_input(self):
        self.note_activity()
        self.root.lift()
        self.entry.focus_force()

    def _send_entry(self, _event=None):
        text = self.entry.get().strip()
        self.entry.delete(0, "end")
        if text:
            self.show_transcript(text)
            self.on_message(text)

    def _stop(self):
        if self._confirm:
            self._answer_confirm(False)
        elif self.on_stop:
            self.on_stop()

    def _escape(self, _event=None):
        self._stop()

    def _settings(self):
        fn = (self.menu_actions or {}).get("settings")
        if fn:
            fn()

    def _show_menu(self, event):
        menu = tk.Menu(self.root, tearoff=0)
        menu.add_command(label="Talk to Bro", command=self.talk)
        menu.add_command(label="Type instead…",
                         command=self.open_input)
        if self.on_stop:
            menu.add_command(label="Stop task (Esc)",
                             command=self.on_stop)
        menu.add_separator()
        actions = self.menu_actions or {}
        for key, label in (
                ("check_updates", "Check for updates"),
                ("install_icon", "Install desktop icon + autostart"),
                ("start_with_windows", "Start with Windows"),
                ("stop_starting_with_windows",
                 "Stop starting with Windows"),
                ("settings", "Settings (config.py)")):
            if actions.get(key):
                menu.add_command(label=label,
                                 command=actions[key])
        menu.add_separator()
        menu.add_command(label="Close Bro",
                         command=self.root.destroy)
        try:
            menu.tk_popup(event.x_root, event.y_root)
        finally:
            menu.grab_release()

    # ---------- dragging ----------

    def _press(self, event):
        self._drag = (event.x_root - self.root.winfo_x(),
                      event.y_root - self.root.winfo_y())
        self._moved = False

    def _dragging(self, event):
        if not self._drag:
            return
        self._moved = True
        self.root.geometry(
            f"+{event.x_root - self._drag[0]}"
            f"+{event.y_root - self._drag[1]}")

    def _release(self, _event):
        self._drag = None

    def run(self):
        self.root.mainloop()
