# ============================================================
#  cat_ui.py - the cat you see on screen
#
#  Pure tkinter (built into Python, nothing to install).
#  The cat is drawn with simple shapes - no image files.
#  Window is transparent, always on top, and draggable.
#  Click the cat (or press Ctrl+Space while it is focused)
#  to type to it. Replies appear in a speech bubble.
# ============================================================

import tkinter as tk

# A colour we paint as "invisible" on Windows.
TRANSPARENT = "#ff00ff"
CAT_SIZE = 140  # window width/height in pixels


class CatUI:
    """Floating cat window + speech bubble + input box."""

    def __init__(self, on_message, on_voice=None):
        """
        on_message(text) is called when Isaac sends a message.
        on_voice() is called when he clicks the mic button.
        Slow work belongs in a thread inside those callbacks.
        """
        self.on_message = on_message
        self.on_voice = on_voice
        self.bob = 0          # animation counter
        self.blink = 0        # blink counter
        self._drag = None     # drag start position
        self._moved = False   # was this a drag or a click?
        self._bubble_job = None

        self.root = tk.Tk()
        self.root.overrideredirect(True)          # no title bar
        self.root.attributes("-topmost", True)    # always on top
        self.root.geometry(f"{CAT_SIZE}x{CAT_SIZE}+80+80")
        try:
            # Windows: make magenta fully transparent.
            self.root.attributes("-transparentcolor", TRANSPARENT)
            self.root.configure(bg=TRANSPARENT)
            bg = TRANSPARENT
        except tk.TclError:
            # Other systems: plain dark background fallback.
            self.root.configure(bg="#222222")
            bg = "#222222"

        self.canvas = tk.Canvas(self.root, width=CAT_SIZE, height=CAT_SIZE,
                                bg=bg, highlightthickness=0)
        self.canvas.pack()

        # Drag with left mouse; a click without moving opens chat.
        self.canvas.bind("<ButtonPress-1>", self._press)
        self.canvas.bind("<B1-Motion>", self._dragging)
        self.canvas.bind("<ButtonRelease-1>", self._release)
        self.root.bind("<Control-space>", lambda e: self.open_input())
        # Right-click closes the cat.
        self.canvas.bind("<Button-3>", lambda e: self.root.destroy())

        self._animate()

    # ---------- drawing the cat ----------

    def _draw(self, bob_y, eyes_closed):
        c = self.canvas
        c.delete("all")
        cx, cy = CAT_SIZE // 2, CAT_SIZE // 2 + bob_y
        body, dark, pink = "#3a3a44", "#23232b", "#ff9eb5"

        # Tail (curved line on the right)
        c.create_line(cx + 34, cy + 34, cx + 58, cy + 22,
                      cx + 54, cy - 8, smooth=True,
                      fill=body, width=9, capstyle="round")
        # Body
        c.create_oval(cx - 36, cy + 6, cx + 36, cy + 52,
                      fill=body, outline=dark, width=2)
        # Ears
        c.create_polygon(cx - 34, cy - 26, cx - 38, cy - 52, cx - 12, cy - 38,
                         fill=body, outline=dark, width=2)
        c.create_polygon(cx + 34, cy - 26, cx + 38, cy - 52, cx + 12, cy - 38,
                         fill=body, outline=dark, width=2)
        c.create_polygon(cx - 30, cy - 32, cx - 32, cy - 45, cx - 18, cy - 37,
                         fill=pink, outline="")
        c.create_polygon(cx + 30, cy - 32, cx + 32, cy - 45, cx + 18, cy - 37,
                         fill=pink, outline="")
        # Head
        c.create_oval(cx - 40, cy - 42, cx + 40, cy + 26,
                      fill=body, outline=dark, width=2)
        # Eyes (blink = draw lines instead of ovals)
        for dx in (-16, 16):
            if eyes_closed:
                c.create_line(cx + dx - 7, cy - 12, cx + dx + 7, cy - 12,
                              fill="white", width=3)
            else:
                c.create_oval(cx + dx - 7, cy - 20, cx + dx + 7, cy - 4,
                              fill="white", outline="")
                c.create_oval(cx + dx - 3, cy - 16, cx + dx + 3, cy - 8,
                              fill=dark, outline="")
        # Nose + mouth
        c.create_polygon(cx - 4, cy + 0, cx + 4, cy + 0, cx, cy + 5,
                         fill=pink, outline="")
        c.create_arc(cx - 10, cy + 2, cx, cy + 12, start=200, extent=140,
                     style="arc", outline="white", width=2)
        c.create_arc(cx, cy + 2, cx + 10, cy + 12, start=200, extent=140,
                     style="arc", outline="white", width=2)
        # Whiskers
        for side in (-1, 1):
            for dy in (-2, 4):
                c.create_line(cx + side * 22, cy + dy,
                              cx + side * 46, cy + dy - 3,
                              fill="white", width=1)

    def _animate(self):
        """Bob up/down slowly; blink every few seconds."""
        self.bob += 1
        bob_y = 3 if (self.bob // 6) % 2 else -3
        self.blink += 1
        eyes_closed = (self.blink % 60) >= 57  # brief blink
        self._draw(bob_y, eyes_closed)
        self.root.after(90, self._animate)

    # ---------- dragging / clicking ----------

    def _press(self, event):
        self._drag = (event.x_root, event.y_root)
        self._moved = False

    def _dragging(self, event):
        if not self._drag:
            return
        dx = event.x_root - self._drag[0]
        dy = event.y_root - self._drag[1]
        if abs(dx) + abs(dy) > 4:
            self._moved = True
        x = self.root.winfo_x() + dx
        y = self.root.winfo_y() + dy
        self.root.geometry(f"+{x}+{y}")
        self._drag = (event.x_root, event.y_root)

    def _release(self, event):
        if not self._moved:
            self.open_input()  # it was a click, not a drag
        self._drag = None

    # ---------- speech bubble ----------

    def show_reply(self, text, seconds=9):
        """Show text in a bubble above the cat. Thread-safe."""
        self.root.after(0, lambda: self._show_reply(text, seconds))

    def _show_reply(self, text, seconds):
        if getattr(self, "_bubble", None):
            self._bubble.destroy()
        if self._bubble_job:
            self.root.after_cancel(self._bubble_job)

        bubble = tk.Toplevel(self.root)
        bubble.overrideredirect(True)
        bubble.attributes("-topmost", True)
        label = tk.Label(bubble, text=text, wraplength=260,
                         justify="left", bg="white", fg="#222222",
                         font=("Segoe UI", 11), padx=12, pady=8,
                         relief="solid", borderwidth=1)
        label.pack()
        bubble.update_idletasks()
        x = self.root.winfo_x() + CAT_SIZE // 2 - bubble.winfo_width() // 2
        y = self.root.winfo_y() - bubble.winfo_height() - 8
        bubble.geometry(f"+{max(x, 0)}+{max(y, 0)}")
        self._bubble = bubble
        self._bubble_job = self.root.after(
            seconds * 1000, bubble.destroy)

    # ---------- bubble with quick buttons (greeting) ----------

    def show_choices(self, text, choices, seconds=90):
        """Bubble + buttons. choices = [(label, callback), ...].

        Thread-safe. Picking a button closes the bubble and
        runs its callback; ignoring it lets it fade away.
        """
        self.root.after(0, lambda: self._show_choices(
            text, choices, seconds))

    def _show_choices(self, text, choices, seconds):
        if getattr(self, "_bubble", None):
            try:
                self._bubble.destroy()
            except tk.TclError:
                pass
        if self._bubble_job:
            self.root.after_cancel(self._bubble_job)

        bubble = tk.Toplevel(self.root)
        bubble.overrideredirect(True)
        bubble.attributes("-topmost", True)
        frame = tk.Frame(bubble, bg="white", relief="solid",
                         borderwidth=1)
        frame.pack()
        tk.Label(frame, text=text, wraplength=280, justify="left",
                 bg="white", fg="#222222", font=("Segoe UI", 11),
                 padx=12, pady=8).pack()
        row = tk.Frame(frame, bg="white")
        row.pack(pady=(0, 8))

        def pick(callback):
            bubble.destroy()
            if getattr(self, "_bubble", None) is bubble:
                self._bubble = None
            if callback:
                callback()

        for label, callback in choices:
            tk.Button(row, text=label, font=("Segoe UI", 10),
                      command=lambda cb=callback: pick(cb)).pack(
                          side="left", padx=4)
        bubble.update_idletasks()
        x = self.root.winfo_x() + CAT_SIZE // 2 - bubble.winfo_width() // 2
        y = self.root.winfo_y() - bubble.winfo_height() - 8
        bubble.geometry(f"+{max(x, 0)}+{max(y, 0)}")
        self._bubble = bubble
        self._bubble_job = self.root.after(
            seconds * 1000, bubble.destroy)

    # ---------- typing to the cat ----------

    def open_input(self):
        """Small input box under the cat. Enter sends, Esc closes."""
        if getattr(self, "_input", None) and self._input.winfo_exists():
            self._input.lift()
            return
        win = tk.Toplevel(self.root)
        win.overrideredirect(True)
        win.attributes("-topmost", True)
        entry = tk.Entry(win, width=42, font=("Segoe UI", 11))
        entry.pack(side="left", ipady=6, padx=4, pady=4)
        if self.on_voice:
            def talk():
                win.destroy()
                self._input = None
                self.show_reply("Listening... talk.", seconds=15)
                self.on_voice()
            tk.Button(win, text="🎤", font=("Segoe UI", 11),
                      command=talk).pack(side="left", padx=2)
        x = self.root.winfo_x() - 60
        y = self.root.winfo_y() + CAT_SIZE + 6
        win.geometry(f"+{max(x, 0)}+{y}")
        entry.focus_force()
        self._input = win

        def send(_event=None):
            text = entry.get().strip()
            win.destroy()
            self._input = None
            if text:
                self.show_reply("...", seconds=30)  # thinking
                self.on_message(text)

        entry.bind("<Return>", send)
        entry.bind("<Escape>", lambda e: win.destroy())

    # ---------- confirmation popup ----------

    def ask_confirmation(self, question, on_yes, on_no=None):
        """Dry-run plan popup. on_yes() only if Isaac clicks Yes."""
        win = tk.Toplevel(self.root)
        win.title("Cat plan - your call")
        win.attributes("-topmost", True)
        tk.Label(win, text=question, wraplength=340, justify="left",
                 font=("Segoe UI", 11), padx=14, pady=10).pack()
        row = tk.Frame(win)
        row.pack(pady=8)

        def yes():
            win.destroy()
            on_yes()

        def no():
            win.destroy()
            if on_no:
                on_no()

        tk.Button(row, text="Yes, do it", width=12, command=yes).pack(
            side="left", padx=6)
        tk.Button(row, text="No", width=12, command=no).pack(
            side="left", padx=6)
        win.protocol("WM_DELETE_WINDOW", no)
        x = self.root.winfo_x() - 80
        y = self.root.winfo_y() + CAT_SIZE + 6
        win.geometry(f"+{max(x, 0)}+{max(y, 0)}")

    def run(self):
        self.root.mainloop()
