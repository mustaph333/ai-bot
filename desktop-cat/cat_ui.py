# ============================================================
#  cat_ui.py - the character you see on screen
#
#  Sprite-based since v2.8: the blue cat is EXACTLY the
#  character-sheet art Isaac picked (assets/pose-*.png,
#  transparent cut-outs) - idle/wave/sleep/think/happy/
#  angry poses switch with what he is doing. If the asset
#  files are missing he falls back to the drawn blue cat.
#  CHARACTER = "blackhole" = black hole in the universe;
#  CHARACTER = "cat" = the orange cat. Behaviour identical.
#  Window is transparent, always on top, and draggable.
#  v2.9 Siri-style: NO visible buttons. Click him to talk,
#  say "Nova, ..." hands-free, right-click for the menu
#  (talk/type/start-with-Windows/settings/close).
#  Smooth glowing blue rings pulse around him: breathing
#  idle, waveform while listening, pulse while speaking,
#  shimmer while thinking, dim in sleep. v3.0.1 living-cat
#  overlays on the exact sprite: blink, ear twitch, tail
#  wag, mouth synced to speaking, head tilt following the
#  mouse, happy bounce on task done, rising Zzz in sleep.
#  ~30fps eased canvas, low CPU. The dry-run
#  Yes/No safety popup stays - that is not a main button.
#  v3.1 Skydive-like: Esc stops the agent task, voice/type
#  switch, draw-a-circle teach overlay, click marker ring,
#  partial-transcript bubble while he talks.
# ============================================================

import math
import os
import time
import tkinter as tk

# A colour we paint as "invisible" on Windows.
TRANSPARENT = "#ff00ff"
CAT_SIZE = 180  # window width/height (room for Siri rings)
SLEEP_AFTER = 300  # seconds idle -> sleep pose (eyes closed)
ASSETS_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                          "assets")
POSES = ("idle", "wave", "sleep", "think", "happy", "angry")

# Tiny stars around the black hole: (x, y, size, phase)
_STARS = [(18, 26, 2, 0), (122, 20, 2, 3), (30, 108, 2, 5),
          (116, 112, 3, 1), (12, 66, 2, 4), (128, 70, 2, 2),
          (48, 14, 2, 6), (96, 126, 2, 0), (124, 44, 1, 5),
          (16, 92, 1, 3)]


# Cat palettes: bluecat is Isaac's final pick; cat = orange.
_BLUE_CAT = {
    "fur": "#1e90ff", "dark": "#0a2a6e", "stripe": "#1463e6",
    "belly": "#dff3ff", "pink": "#ff9eb5", "cheek": "#ff8fab",
    "eye": "#0a1e3c",
}
_ORANGE_CAT = {
    "fur": "#f5a13d", "dark": "#8a4b12", "stripe": "#e07f1f",
    "belly": "#fff1dd", "pink": "#ff9eb5", "cheek": "#ff8fab",
    "eye": "#2b1a08",
}


def _normalise_character(character):
    """Map config value to bluecat/blackhole/cat; default bluecat."""
    name = str(character or "bluecat").strip().lower()
    name = name.replace("-", "").replace("_", "").replace(" ", "")
    return name if name in ("bluecat", "blackhole", "cat") else "bluecat"


def normalize_bbox(x0, y0, x1, y1, min_size=24):
    """Drag corners -> (left, top, right, bottom) or None
    when the circle is too small to mean anything."""
    left, right = sorted((int(x0), int(x1)))
    top, bottom = sorted((int(y0), int(y1)))
    if right - left < min_size or bottom - top < min_size:
        return None
    return left, top, right, bottom


class CatUI:
    """Floating cat window + speech bubble + input box."""

    def __init__(self, on_message, on_voice=None,
                 character="bluecat", sleeping_fn=None,
                 menu_actions=None, on_stop=None,
                 on_teach_circle=None):
        """
        on_message(text) is called when Isaac sends a message.
        on_voice() is called when he clicks the cat to talk.
        menu_actions: optional dict for the right-click menu,
        e.g. {"start_with_windows": fn, "settings": fn}.
        character: "bluecat" (default), "blackhole" or "cat".
        sleeping_fn() -> True forces the sleep pose (game mode).
        Slow work belongs in a thread inside those callbacks.
        """
        self.on_message = on_message
        self.on_voice = on_voice
        self.on_stop = on_stop            # Esc: stop agent task
        self.on_teach_circle = on_teach_circle
        self.input_mode = "voice"         # voice | type switch
        self._circle_win = None
        self.character = _normalise_character(character)
        self.sleeping_fn = sleeping_fn
        self.menu_actions = menu_actions or {}
        self._listening = False     # Siri waveform state
        self._mic_level = 0.0       # 0..1 RMS if available
        self._mic_level_at = 0.0
        self._choices = []          # voice-answerable choices
        self.bob = 0          # animation counter
        self.blink = 0        # blink counter
        self._drag = None     # drag start position
        self._moved = False   # was this a drag or a click?
        self._bubble_job = None
        self._last_activity = time.monotonic()
        self._speaking_until = 0.0  # happy eyes while speaking
        self._sleeping = False      # explicit sleep pose
        self._thinking = False      # think pose (waiting on brain)
        self._pose_override = None  # e.g. "wave" / "angry"
        self._anim_t = 0.0          # seconds, blink/twitch/Zzz
        self._next_blink = 2.2
        self._blink_amt = 0.0
        self._next_twitch = 4.5
        self._twitch_ear = 1
        self._twitch_amt = 0.0
        self._look = [0.0, 0.0]     # eased head look -1..1
        self._look_target = [0.0, 0.0]
        self._bounce_at = -10.0     # anim_t of last celebrate
        self._speech_level = 0.0    # mouth-sync estimate
        self._pose_until = 0.0
        self._sprites = {}          # pose -> PhotoImage (bluecat)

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
        if self.character == "bluecat":
            self._sprites = self._load_sprites()

        # Drag with left mouse; a click without moving opens chat.
        self.canvas.bind("<ButtonPress-1>", self._press)
        self.canvas.bind("<B1-Motion>", self._dragging)
        self.canvas.bind("<ButtonRelease-1>", self._release)
        self.root.bind("<Control-space>", lambda e: self.open_input())
        # Esc stops the agent task (never closes the cat).
        self.root.bind("<Escape>", self._escape)
        self.root.bind("<Control-Alt-s>", self._escape)
        self.root.bind("<Control-Alt-t>",
                       lambda e: self.set_input_mode("type"))
        self.root.bind("<Control-Alt-v>",
                       lambda e: self.set_input_mode("voice"))
        # Right-click: menu (no visible buttons on the cat).
        self.canvas.bind("<Button-3>", self._show_menu)
        # Head tilt follows the mouse over/near the cat.
        self.canvas.bind("<Motion>", self._mouse_look)

        self._animate()

    # ---------- mood / activity ----------

    def note_activity(self):
        """Isaac interacted: wake up, restart the idle clock."""
        self._last_activity = time.monotonic()
        self._sleeping = False

    def set_sleeping(self, sleeping=True):
        self._sleeping = bool(sleeping)
        if not sleeping:
            self.note_activity()

    def set_speaking(self, seconds=4):
        """Happy eyes while a reply bubble is up."""
        self._speaking_until = time.monotonic() + max(1, seconds)
        self._anim()._speech_level = 0.75
        self.note_activity()

    def celebrate(self):
        """Happy bounce: a task just finished."""
        self._bounce_at = getattr(self, "_anim_t", 0.0)
        self.set_pose("happy", seconds=3)

    def _mouse_look(self, event):
        self._look_target = [
            max(-1.0, min(1.0, (event.x / CAT_SIZE - 0.5) * 2)),
            max(-1.0, min(1.0, (event.y / CAT_SIZE - 0.5) * 2))]

    def _anim(self):
        """Lazy-init animation state (tests build UI bare)."""
        if not hasattr(self, "_anim_t"):
            self._anim_t = 0.0; self._next_blink = 2.2
            self._blink_amt = 0.0; self._next_twitch = 4.5
            self._twitch_ear = 1; self._twitch_amt = 0.0
            self._look = [0.0, 0.0]; self._look_target = [0.0, 0.0]
            self._bounce_at = -10.0; self._speech_level = 0.0
        return self

    def _bounce(self):
        """(hop_px, squash) decaying double-hop after celebrate."""
        t = self._anim_t - self._bounce_at
        if t < 0 or t > 1.1:
            return 0.0, 1.0
        decay = 1 - t / 1.1
        hop = abs(math.sin(t * math.pi * 2.2)) * decay * 16
        return hop, 1 - 0.08 * decay * math.cos(t * math.pi * 4.4)

    def _load_sprites(self):
        """Load pose-*.png cut-outs, resized to fit the window.

        Pillow does the resize; tkinter PhotoImage displays.
        Any failure (no Pillow, missing files) -> {} and the
        drawn blue cat takes over, so he never disappears.
        """
        sprites = {}
        try:
            from PIL import Image, ImageTk
        except Exception:
            return sprites
        for pose in POSES:
            path = os.path.join(ASSETS_DIR, f"pose-{pose}.png")
            try:
                img = Image.open(path).convert("RGBA")
                img.thumbnail((132, 132),
                              Image.LANCZOS)
                sprites[pose] = ImageTk.PhotoImage(img)
            except Exception:
                continue
        return sprites if "idle" in sprites else {}

    def set_pose(self, pose, seconds=6):
        """Hold a sprite pose (wave/angry/...) for a while."""
        if pose in POSES:
            self._pose_override = pose
            self._pose_until = time.monotonic() + max(1, seconds)
            self.note_activity()

    def set_thinking(self, thinking=True):
        """Think pose while waiting on Gemini/the brain."""
        self._thinking = bool(thinking)
        if thinking:
            self.note_activity()

    def set_listening(self, listening=True):
        """Siri waveform while the mic is open."""
        self._listening = bool(listening)
        if listening:
            self.note_activity()

    def set_mic_level(self, level):
        """Mic RMS 0..1 for waveform bars (animated if absent)."""
        try:
            self._mic_level = max(0.0, min(1.0, float(level)))
        except (TypeError, ValueError):
            self._mic_level = 0.0
        self._mic_level_at = time.monotonic()

    def siri_state(self, eyes_closed=False):
        """idle|listening|thinking|speaking|sleep for glow."""
        if self._mood(eyes_closed) == "sleep":
            return "sleep"
        if getattr(self, "_listening", False):
            return "listening"
        if getattr(self, "_thinking", False):
            return "thinking"
        if time.monotonic() < self._speaking_until:
            return "speaking"
        return "idle"

    def _draw_siri_glow(self, bob_y, eyes_closed=False):
        """Glowing blue rings + waveform, drawn under the cat.

        Tk has no alpha, so 'fading' = ring colours step from
        bright cyan to deep blue as each ring expands.
        """
        c = self.canvas
        cx, cy = CAT_SIZE // 2, CAT_SIZE // 2 + bob_y
        state = self.siri_state(eyes_closed)
        frame = self.bob
        breathe = 3.0 * math.sin(frame / 9.0)
        if state == "sleep":
            r = 54 + breathe * 0.4
            c.create_oval(cx - r, cy - r, cx + r, cy + r,
                          outline="#123a6e", width=2)
            return
        if state == "idle":
            r = 58 + breathe
            c.create_oval(cx - r, cy - r, cx + r, cy + r,
                          outline="#1463e6", width=2)
            r2 = r + 9 + breathe
            c.create_oval(cx - r2, cy - r2, cx + r2, cy + r2,
                          outline="#0d3aa3", width=1)
            return
        # Active states: 3 expanding rings, staggered phases.
        speed = {"listening": 2.2, "speaking": 1.7,
                 "thinking": 1.2}[state]
        palette = ["#bfefff", "#4fc3ff", "#1e90ff", "#1463e6",
                   "#0d3aa3"]
        for i in range(3):
            phase = ((frame * speed + i * 18) % 54) / 54.0
            r = 50 + phase * 36 + breathe
            colour = palette[min(len(palette) - 1,
                                 int(phase * len(palette)))]
            width = 3 if phase < 0.5 else 2
            if state == "thinking":
                # Shimmer: rotating arc segments, not full rings.
                start = (frame * 7 + i * 120) % 360
                c.create_arc(cx - r, cy - r, cx + r, cy + r,
                             start=start, extent=110, style="arc",
                             outline=colour, width=width)
                c.create_arc(cx - r, cy - r, cx + r, cy + r,
                             start=start + 180, extent=70,
                             style="arc", outline=colour,
                             width=width)
            else:
                c.create_oval(cx - r, cy - r, cx + r, cy + r,
                              outline=colour, width=width)
        # Bright rim hugging the cat.
        rim = 50 + breathe + (4 * math.sin(frame / 3.0)
                              if state == "speaking" else 0)
        c.create_oval(cx - rim, cy - rim, cx + rim, cy + rim,
                      outline="#7fd4ff", width=2)
        if state == "listening":
            self._draw_waveform(cx, CAT_SIZE - 18)

    def _draw_waveform(self, cx, base_y):
        """7 bars: real mic RMS if fresh, else animated."""
        fresh = (time.monotonic()
                 - getattr(self, "_mic_level_at", 0) < 0.6)
        level = self._mic_level if fresh else None
        for i in range(7):
            if level is not None:
                h = 4 + 26 * level * (0.55 + 0.45 * math.sin(
                    self.bob / 2.5 + i * 1.1) ** 2)
            else:
                h = 7 + 13 * abs(math.sin(self.bob / 3.2 + i * 0.9))
            x = cx + (i - 3) * 11
            colour = "#bfefff" if h > 18 else "#4fc3ff"
            self.canvas.create_line(
                x, base_y - h / 2, x, base_y + h / 2,
                fill=colour, width=5, capstyle="round")

    def _current_pose(self, eyes_closed=False):
        """Sprite pose for this frame."""
        mood = self._mood(eyes_closed)
        if mood == "sleep":
            return "sleep"
        if (getattr(self, "_pose_override", None)
                and time.monotonic() < getattr(self, "_pose_until", 0)):
            return self._pose_override
        if getattr(self, "_thinking", False):
            return "think"
        if mood == "happy":
            return "happy"
        return "idle"

    def _mood(self, eyes_closed):
        """'sleep' | 'happy' | 'blink' | 'normal' for this frame."""
        forced = False
        if self.sleeping_fn:
            try:
                forced = bool(self.sleeping_fn())
            except Exception:
                forced = False
        idle = time.monotonic() - self._last_activity
        if forced or self._sleeping or idle > SLEEP_AFTER:
            return "sleep"
        if time.monotonic() < self._speaking_until:
            return "happy"
        return "blink" if eyes_closed else "normal"

    # ---------- drawing ----------

    def _draw(self, bob_y, eyes_closed):
        mood = self._mood(eyes_closed)
        sprites = getattr(self, "_sprites", None) or {}
        if self.character == "bluecat" and sprites:
            self._anim()
            pose = self._current_pose(eyes_closed)
            image = sprites.get(pose) or sprites["idle"]
            self.canvas.delete("all")
            self._draw_siri_glow(bob_y, eyes_closed)
            hop, _squash = self._bounce()
            cx = CAT_SIZE // 2 + round(self._look[0] * 5)
            cy = (CAT_SIZE // 2 + bob_y - round(hop)
                  + round(self._look[1] * 3))
            self._draw_tail_wag(cx, cy, pose)
            self.canvas.create_image(cx, cy, image=image)
            if pose in ("idle", "happy", "wave"):
                self._draw_face_overlays(cx, cy)
            if pose == "sleep":
                self._draw_zzz(cx, cy)
            return
        if self.character == "blackhole":
            self._draw_blackhole(bob_y, mood)
        elif self.character == "cat":
            self._draw_cat(bob_y, mood, _ORANGE_CAT)
        else:  # bluecat, the default
            self._draw_cat(bob_y, mood, _BLUE_CAT)
        self._draw_siri_glow(bob_y, eyes_closed)

    def _draw_tail_wag(self, cx, cy, pose):
        """Wagging tail behind the sprite, tip swinging."""
        speed = 1.2 if pose == "sleep" else 3.4
        wag = math.sin(self._anim_t * speed * math.pi) * 7
        c = self.canvas
        c.create_line(cx + 34, cy + 46, cx + 60 + wag * 0.6,
                      cy + 44, cx + 58 + wag, cy + 18,
                      smooth=True, fill="#1869e6", width=11,
                      capstyle="round")
        c.create_oval(cx + 52 + wag, cy + 11, cx + 64 + wag,
                      cy + 23, fill="#82c3ff", outline="")

    def _draw_face_overlays(self, cx, cy):
        """Blink lids, ear twitch, speaking mouth on sprite.

        Coordinates measured on the idle art (132px box):
        ears ~(55,18)/(105,18) rel. centre, eyes y-16,
        mouth y+8. Subtle overlays; sprite art untouched.
        """
        c = self.canvas
        if self._twitch_amt:
            ex = cx + (-24 if self._twitch_ear < 0 else 24)
            flick = round(self._twitch_amt * 3 * self._twitch_ear)
            c.create_polygon(ex - 8, cy - 38, ex + flick, cy - 58,
                             ex + 8, cy - 38, fill="#1e7df5",
                             outline="")
            c.create_polygon(ex - 4, cy - 40, ex + flick, cy - 52,
                             ex + 4, cy - 40, fill="#ff9eb5",
                             outline="")
        if self._blink_amt > 0.03:
            for dx in (-19, 13):
                eh = 13 * self._blink_amt
                c.create_oval(cx + dx - 10, cy - 29, cx + dx + 10,
                              cy - 29 + 2 * eh, fill="#1264eb",
                              outline="")
                c.create_arc(cx + dx - 10, cy - 29, cx + dx + 10,
                             cy - 3, start=195, extent=150,
                             style="arc", outline="#08235f",
                             width=2)
        speaking = time.monotonic() < self._speaking_until
        if speaking and self._speech_level > 0.03:
            open_amt = (0.3 + 0.7 * self._speech_level) * (
                0.7 + 0.3 * math.sin(self._anim_t * 22))
            mh = max(2, round(7 * open_amt))
            c.create_oval(cx - 8, cy + 3, cx + 4, cy + 3 + 2 * mh,
                          fill="#782346", outline="")
            c.create_oval(cx - 5, cy + 3 + mh, cx + 1,
                          cy + 3 + 2 * mh, fill="#ff8caa",
                          outline="")

    def _draw_zzz(self, cx, cy):
        """Three Z's rising in a loop (tk has no alpha, so
        colour steps pale->deep as each Z climbs)."""
        colours = ("#bfe3ff", "#7fb8e8", "#3d7ac2")
        for i in range(3):
            t = (self._anim_t * 0.35 + i / 3.0) % 1.0
            size = round(9 + t * 8)
            self.canvas.create_text(
                cx + 42 + round(t * 18), cy - 34 - round(t * 34),
                text="z" if i == 0 else "Z",
                fill=colours[min(2, int(t * 3))],
                font=("Segoe UI", size, "bold"))

    def _draw_blackhole(self, bob_y, mood):
        c = self.canvas
        c.delete("all")
        cx, cy = CAT_SIZE // 2, CAT_SIZE // 2 + bob_y
        frame = self.bob

        # Tiny stars, twinkling (colour cycles, no alpha in tk)
        for sx, sy, size, phase in _STARS:
            bright = (frame // 8 + phase) % 3
            colour = ("#5a5a72", "#9a9ab5", "#ffffff")[bright]
            c.create_oval(sx - size, sy - size, sx + size, sy + size,
                          fill=colour, outline="")
            if bright == 2 and size >= 2:  # sparkle cross
                c.create_line(sx - 5, sy, sx + 5, sy,
                              fill=colour, width=1)
                c.create_line(sx, sy - 5, sx, sy + 5,
                              fill=colour, width=1)

        # Accretion disk geometry: wide flat ellipse, tilted feel
        # from offset layers. Back half first (behind sphere).
        disk_w, disk_h = 62, 17          # half-width / half-height
        disk_y = cy + 10
        layers = [(6, "#0a1e5e"), (4, "#0d3aa3"), (3, "#1463e6"),
                  (2, "#1e90ff"), (1, "#4fc3ff")]
        for grow, colour in layers:
            c.create_arc(cx - disk_w - grow, disk_y - disk_h - grow,
                         cx + disk_w + grow, disk_y + disk_h + grow,
                         start=8, extent=164, style="arc",
                         outline=colour, width=5)
        # Shimmer: bright spots travelling along the back disk
        for i in range(5):
            ang = math.radians((frame * 4 + i * 72) % 180)
            x = cx + disk_w * math.cos(ang)
            y = disk_y - disk_h * math.sin(ang)
            c.create_oval(x - 2, y - 2, x + 2, y + 2,
                          fill="#aee6ff", outline="")

        # The black sphere + soft purple rim light
        r = 34
        c.create_oval(cx - r - 3, cy - r - 3, cx + r + 3, cy + r + 3,
                      fill="", outline="#2b3d8f", width=3)
        c.create_oval(cx - r, cy - r, cx + r, cy + r,
                      fill="#050508", outline="#1c1c26", width=2)
        # Photon ring glow over the top of the sphere
        c.create_arc(cx - r, cy - r, cx + r, cy + r,
                     start=25, extent=130, style="arc",
                     outline="#cfefff", width=2)

        # Front half of the disk (in front of the sphere)
        for grow, colour in layers:
            c.create_arc(cx - disk_w - grow, disk_y - disk_h - grow,
                         cx + disk_w + grow, disk_y + disk_h + grow,
                         start=188, extent=164, style="arc",
                         outline=colour, width=6)
        c.create_arc(cx - disk_w + 8, disk_y - disk_h + 5,
                     cx + disk_w - 8, disk_y + disk_h - 5,
                     start=195, extent=150, style="arc",
                     outline="#e6f7ff", width=2)
        # Shimmer spots on the front disk, brighter
        for i in range(6):
            ang = math.radians(180 + (frame * 5 + i * 60) % 180)
            x = cx + disk_w * math.cos(ang)
            y = disk_y - disk_h * math.sin(ang)
            c.create_oval(x - 3, y - 2, x + 3, y + 2,
                          fill="#ffffff", outline="")

        # Pink cheeks
        for dx in (-24, 24):
            c.create_oval(cx + dx - 7, cy + 4, cx + dx + 7, cy + 13,
                          fill="#c25a7a", outline="")

        # Eyes by mood
        for dx in (-14, 14):
            if mood == "sleep":
                c.create_arc(cx + dx - 7, cy - 16, cx + dx + 7, cy - 2,
                             start=200, extent=140, style="arc",
                             outline="white", width=3)
            elif mood == "happy":  # ^ ^ eyes
                c.create_arc(cx + dx - 7, cy - 14, cx + dx + 7, cy,
                             start=20, extent=140, style="arc",
                             outline="white", width=3)
            elif mood == "blink":
                c.create_line(cx + dx - 7, cy - 9, cx + dx + 7, cy - 9,
                              fill="white", width=3)
            else:
                c.create_oval(cx + dx - 7, cy - 17, cx + dx + 7, cy - 1,
                              fill="white", outline="")
                c.create_oval(cx + dx - 3, cy - 13, cx + dx + 3, cy - 5,
                              fill="#050508", outline="")
                c.create_oval(cx + dx + 1, cy - 15, cx + dx + 4, cy - 12,
                              fill="white", outline="")

        # Small smile (tiny open mouth when happy, flat asleep)
        if mood == "happy":
            c.create_arc(cx - 6, cy - 2, cx + 6, cy + 10,
                         start=200, extent=140, style="pieslice",
                         fill="#ff9eb5", outline="white", width=1)
        elif mood == "sleep":
            c.create_line(cx - 4, cy + 5, cx + 4, cy + 5,
                          fill="white", width=2)
            # Floating z's
            lift = (frame // 6) % 6
            c.create_text(cx + 40, cy - 34 - lift, text="z",
                          fill="#9a9ab5", font=("Segoe UI", 11, "bold"))
            c.create_text(cx + 50, cy - 46 - lift, text="Z",
                          fill="#c9c9dd", font=("Segoe UI", 14, "bold"))
        else:
            c.create_arc(cx - 7, cy - 3, cx + 7, cy + 9,
                         start=200, extent=140, style="arc",
                         outline="white", width=2)

    def _draw_cat(self, bob_y, mood, pal):
        """Cute cat (blue default / orange option), mood-aware."""
        c = self.canvas
        c.delete("all")
        cx, cy = CAT_SIZE // 2, CAT_SIZE // 2 + bob_y
        fur, dark = pal["fur"], pal["dark"]
        stripe, belly, pink = pal["stripe"], pal["belly"], pal["pink"]

        # Tail, wagging (tip swings with the animation frame;
        # slow lazy sway in sleep pose)
        speed = 18.0 if mood == "sleep" else 6.0
        wag = round(10 * math.sin(self.bob / speed))
        c.create_line(cx + 32, cy + 38, cx + 58, cy + 30 + wag,
                      cx + 54, cy - 6 + wag, smooth=True,
                      fill=fur, width=10, capstyle="round")
        c.create_line(cx + 56, cy + 12 + wag, cx + 54, cy - 6 + wag,
                      smooth=True, fill=stripe, width=10,
                      capstyle="round")  # striped tail tip
        # Body + pale belly
        c.create_oval(cx - 36, cy + 6, cx + 36, cy + 54,
                      fill=fur, outline=dark, width=2)
        c.create_oval(cx - 20, cy + 20, cx + 20, cy + 52,
                      fill=belly, outline="")
        # Front paws
        for dx in (-18, 18):
            c.create_oval(cx + dx - 10, cy + 42, cx + dx + 10, cy + 56,
                          fill=fur, outline=dark, width=2)
        self._anim()
        hx = round(self._look[0] * 4)  # head follows mouse
        hy = round(self._look[1] * 2)
        # Ears + pink inner ears (twitching ear flicks)
        tw = round(self._twitch_amt * 3) if self._twitch_ear < 0 else 0
        c.create_polygon(cx - 34 + hx, cy - 26 + hy, cx - 40 + hx - tw, cy - 54 + hy, cx - 11 + hx, cy - 39 + hy,
                         fill=fur, outline=dark, width=2)
        tw = round(self._twitch_amt * 3) if self._twitch_ear > 0 else 0
        c.create_polygon(cx + 34 + hx, cy - 26 + hy, cx + 40 + hx + tw, cy - 54 + hy, cx + 11 + hx, cy - 39 + hy,
                         fill=fur, outline=dark, width=2)
        c.create_polygon(cx - 30, cy - 32, cx - 34, cy - 47, cx - 18, cy - 38,
                         fill=pink, outline="")
        c.create_polygon(cx + 30, cy - 32, cx + 34, cy - 47, cx + 18, cy - 38,
                         fill=pink, outline="")
        # Head (big, round)
        c.create_oval(cx - 42, cy - 44, cx + 42, cy + 28,
                      fill=fur, outline=dark, width=2)
        # Forehead stripes
        for dx in (-14, 0, 14):
            c.create_line(cx + dx, cy - 43, cx + dx, cy - 33,
                          fill=stripe, width=4, capstyle="round")
        # Pale muzzle
        c.create_oval(cx - 20, cy - 6, cx + 20, cy + 22,
                      fill=belly, outline="")
        # Pink cheeks
        for dx in (-29, 29):
            c.create_oval(cx + dx - 8, cy + 2, cx + dx + 8, cy + 13,
                          fill=pal["cheek"], outline="")
        # Big eyes by mood
        for dx in (-17, 17):
            if mood == "sleep":
                c.create_arc(cx + dx - 8, cy - 20, cx + dx + 8, cy - 6,
                             start=200, extent=140, style="arc",
                             outline=dark, width=3)
            elif mood == "happy":  # ^ ^ eyes
                c.create_arc(cx + dx - 8, cy - 18, cx + dx + 8, cy - 4,
                             start=20, extent=140, style="arc",
                             outline=dark, width=3)
            elif mood == "blink":
                c.create_line(cx + dx - 8, cy - 13, cx + dx + 8, cy - 13,
                              fill=dark, width=3)
            else:
                c.create_oval(cx + dx - 8, cy - 22, cx + dx + 8, cy - 4,
                              fill="white", outline="")
                c.create_oval(cx + dx - 4, cy - 19, cx + dx + 4, cy - 7,
                              fill=pal["eye"], outline="")
                c.create_oval(cx + dx + 1, cy - 20, cx + dx + 5, cy - 16,
                              fill="white", outline="")
        # Pink nose + mouth (open smile speaking, flat asleep)
        c.create_polygon(cx - 5, cy + 1, cx + 5, cy + 1, cx, cy + 7,
                         fill=pink, outline="")
        if mood == "happy":
            mh = round(6 + 12 * self._speech_level)
            c.create_arc(cx - 7, cy + 4, cx + 7, cy + 4 + mh,
                         start=200, extent=140, style="pieslice",
                         fill="#c25a7a", outline=dark, width=1)
        elif mood == "sleep":
            c.create_line(cx - 4, cy + 12, cx + 4, cy + 12,
                          fill=dark, width=2)
            lift = (self.bob // 6) % 6
            c.create_text(cx + 48, cy - 40 - lift, text="z",
                          fill="#7fb8e8", font=("Segoe UI", 11, "bold"))
            c.create_text(cx + 58, cy - 52 - lift, text="Z",
                          fill="#bfe3ff", font=("Segoe UI", 14, "bold"))
        else:
            c.create_arc(cx - 11, cy + 3, cx, cy + 15, start=200,
                         extent=140, style="arc", outline=dark, width=2)
            c.create_arc(cx, cy + 3, cx + 11, cy + 15, start=200,
                         extent=140, style="arc", outline=dark, width=2)
        # Whiskers
        for side in (-1, 1):
            for dy in (0, 6):
                c.create_line(cx + side * 24, cy + dy,
                              cx + side * 50, cy + dy - 3,
                              fill="white", width=1)

    def _animate(self):
        """~30fps eased animation, low CPU: bob, blink,
        ear twitch, look easing, mouth decay, bounce."""
        self._anim()
        dt = 0.033
        self._anim_t += dt
        self.bob += 1
        bob_y = round(3 * math.sin(self.bob / 9.0))
        t = self._anim_t
        if t >= self._next_blink:
            bt = (t - self._next_blink) / 0.18
            self._blink_amt = (math.sin(bt * math.pi)
                               if bt < 1 else 0.0)
            if bt >= 1:
                self._next_blink = t + 2.4 + (t * 7919 % 2.1)
        if t >= self._next_twitch:
            tt = (t - self._next_twitch) / 0.30
            self._twitch_amt = (math.sin(tt * math.pi * 2)
                                if tt < 1 else 0.0)
            if tt >= 1:
                self._twitch_ear = -self._twitch_ear
                self._next_twitch = t + 4 + (t * 104729 % 5)
        for i in (0, 1):  # ease look, drift back to centre
            self._look[i] += (self._look_target[i]
                              - self._look[i]) * 0.18
            self._look_target[i] *= 0.985
        if time.monotonic() < self._speaking_until:
            self._speech_level = 0.45 + 0.35 * abs(
                math.sin(t * 7.3))
        else:
            self._speech_level *= 0.85
        self.blink += 1
        eyes_closed = self._blink_amt > 0.55
        self._draw(bob_y, eyes_closed)
        self.root.after(33, self._animate)

    # ---------- dragging / clicking ----------

    def _press(self, event):
        self.note_activity()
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
            self.talk()  # click = talk (voice only, no buttons)
        self._drag = None

    def talk(self):
        """Click: talk or type, whichever mode he picked."""
        self.note_activity()
        if getattr(self, "input_mode", "voice") == "type":
            self.open_input()
        elif self.on_voice:
            self.set_listening(True)
            self.show_reply("Listening... talk.", seconds=15)
            self.on_voice()
        else:
            self.open_input()

    def set_input_mode(self, mode):
        """Voice/type switch (menu, Ctrl+Alt+V/T, or voice)."""
        self.input_mode = "type" if mode == "type" else "voice"
        if self.input_mode == "type":
            self.open_input()
        else:
            self.show_reply("Voice mode. Click me and talk.",
                            seconds=6)
        return self.input_mode

    def _escape(self, _event=None):
        """Esc: cancel circle overlay first, else stop task."""
        if getattr(self, "_circle_win", None):
            try:
                self._circle_win.destroy()
            except Exception:
                pass
            self._circle_win = None
            self.show_reply("Circle cancelled.", seconds=5)
            return
        if self.on_stop:
            self.on_stop()

    def show_partial(self, text):
        """Live partial transcript bubble while he talks."""
        if text:
            self.root.after(0, lambda: self._show_reply(
                f"🎙 {text}…", 8))

    def show_marker(self, x, y, label=""):
        """Ring where the agent is about to click (1.4s)."""
        def draw():
            win = tk.Toplevel(self.root)
            win.overrideredirect(True)
            win.attributes("-topmost", True)
            try:
                win.attributes("-transparentcolor", TRANSPARENT)
                bg = TRANSPARENT
            except tk.TclError:
                bg = "#111111"
            canvas = tk.Canvas(win, width=90, height=90, bg=bg,
                               highlightthickness=0)
            canvas.pack()
            canvas.create_oval(8, 8, 82, 82, outline="#00e5ff",
                               width=4)
            canvas.create_oval(38, 38, 52, 52, outline="#00e5ff",
                               width=3)
            win.geometry(f"+{max(0, int(x) - 45)}+"
                         f"{max(0, int(y) - 45)}")
            self.root.after(1400, win.destroy)
        self.root.after(0, draw)

    def draw_circle_teach(self, callback):
        """Fullscreen overlay: drag a circle round the thing
        to teach. Release -> callback(bbox) in real screen
        pixels. Esc cancels. callback(None) on cancel."""
        self.root.after(0, lambda: self._circle_overlay(callback))

    def _circle_overlay(self, callback):
        if getattr(self, "_circle_win", None):
            return
        win = tk.Toplevel(self.root)
        self._circle_win = win
        win.overrideredirect(True)
        win.attributes("-topmost", True)
        width = win.winfo_screenwidth()
        height = win.winfo_screenheight()
        win.geometry(f"{width}x{height}+0+0")
        try:
            win.attributes("-transparentcolor", TRANSPARENT)
            bg = TRANSPARENT
        except tk.TclError:
            bg = "#111111"
        canvas = tk.Canvas(win, width=width, height=height,
                           bg=bg, highlightthickness=0,
                           cursor="crosshair")
        canvas.pack()
        canvas.create_text(
            width // 2, 36,
            text="Draw a circle round it - Esc cancels",
            fill="#00e5ff", font=("Segoe UI", 16, "bold"))
        state = {"start": None, "item": None}

        def press(event):
            state["start"] = (event.x_root, event.y_root)

        def drag(event):
            if not state["start"]:
                return
            if state["item"]:
                canvas.delete(state["item"])
            x0 = state["start"][0]
            y0 = state["start"][1]
            state["item"] = canvas.create_oval(
                x0, y0, event.x_root, event.y_root,
                outline="#00e5ff", width=4)

        def release(event):
            bbox = None
            if state["start"]:
                bbox = normalize_bbox(
                    state["start"][0], state["start"][1],
                    event.x_root, event.y_root)
            self._circle_win = None
            win.destroy()
            callback(bbox)

        def cancel(_event=None):
            self._circle_win = None
            win.destroy()
            callback(None)

        canvas.bind("<ButtonPress-1>", press)
        canvas.bind("<B1-Motion>", drag)
        canvas.bind("<ButtonRelease-1>", release)
        win.bind("<Escape>", cancel)
        win.focus_force()

    def _show_menu(self, event):
        """Right-click menu: the only controls, hidden till asked."""
        menu = tk.Menu(self.root, tearoff=0)
        menu.add_command(label="Talk to Nova (xs)", command=self.talk)
        menu.add_command(label="Type instead...",
                         command=self.open_input)
        mode = getattr(self, "input_mode", "voice")
        menu.add_command(
            label=("Switch to voice mode" if mode == "type"
                   else "Switch to type mode"),
            command=lambda: self.set_input_mode(
                "voice" if mode == "type" else "type"))
        if self.on_teach_circle:
            menu.add_command(label="Draw circle to teach...",
                             command=self.on_teach_circle)
        actions0 = self.menu_actions or {}
        if actions0.get("watch_toggle"):
            menu.add_command(label="Watch my screen on/off",
                             command=actions0["watch_toggle"])
        if actions0.get("stream_toggle"):
            menu.add_command(
                label="Streaming vision on/privacy-pause",
                command=actions0["stream_toggle"])
        if self.on_stop:
            menu.add_command(label="Stop task (Esc)",
                             command=self.on_stop)
        menu.add_separator()
        actions = self.menu_actions or {}
        if actions.get("install_icon"):
            menu.add_command(
                label="Install desktop icon + autostart",
                command=actions["install_icon"])
        if actions.get("start_with_windows"):
            menu.add_command(
                label="Start with Windows",
                command=actions["start_with_windows"])
        if actions.get("stop_starting_with_windows"):
            menu.add_command(
                label="Stop starting with Windows",
                command=actions["stop_starting_with_windows"])
        if actions.get("settings"):
            menu.add_command(label="Settings (config.py)",
                             command=actions["settings"])
        menu.add_separator()
        menu.add_command(label="Close Nova (xs)",
                         command=self.root.destroy)
        try:
            menu.tk_popup(event.x_root, event.y_root)
        finally:
            menu.grab_release()

    # ---------- speech bubble ----------

    def show_reply(self, text, seconds=9):
        """Show text in a bubble above him. Thread-safe.
        Happy eyes while he is 'speaking' the reply."""
        if text.strip() == "...":
            self.set_thinking(True)      # waiting on the brain
        else:
            self.set_thinking(False)
            lowered = text.lower()
            if lowered.startswith(("cancelled", "can't", "cannot",
                                   "refused", "no.")):
                self.set_pose("angry", seconds=4)
            elif lowered.startswith(("done", "opening", "✅", "🎉")):
                self.celebrate()  # happy bounce, task done
        self.set_speaking(min(seconds, 9))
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

    # ---------- voice choices (greeting, no buttons) ----------

    def show_choices(self, text, choices, seconds=90):
        """Bubble only; Isaac answers by voice (or wake word).

        choices = [(label, callback), ...]. handle_choice_text
        matches a spoken/typed answer to a label. Wave pose:
        this is the startup greeting.
        """
        self._choices = list(choices)
        self.set_pose("wave", seconds=12)
        self.set_speaking(9)
        hint = "Say: " + " / ".join(
            label for label, _ in self._choices)
        self.root.after(0, lambda: self._show_reply(
            text + "\n" + hint, seconds))

    def handle_choice_text(self, text):
        """Match 'anime'/'arc raiders'/'neither' to a choice.

        Returns True if a pending choice ran. Clears choices
        either way once matched; unmatched text falls through
        to normal conversation.
        """
        if not getattr(self, "_choices", None):
            return False
        low = " " + (text or "").lower().strip(" .,!?") + " "
        aliases = {"arc raiders": ("arc", "raiders", "game",
                                   "play"),
                   "anime": ("anime", "watch"),
                   "neither": ("neither", "no", "nothing",
                               "later")}
        for label, callback in self._choices:
            keys = aliases.get(label.lower(), (label.lower(),))
            if any(f" {k} " in low or low.strip() == k
                   for k in keys):
                self._choices = []
                if callback:
                    callback()
                return True
        return False

    # ---------- typing to the cat ----------

    def open_input(self):
        """Small input box under him. Enter sends, Esc closes."""
        self.note_activity()
        if getattr(self, "_input", None) and self._input.winfo_exists():
            self._input.lift()
            return
        win = tk.Toplevel(self.root)
        win.overrideredirect(True)
        win.attributes("-topmost", True)
        entry = tk.Entry(win, width=42, font=("Segoe UI", 11))
        entry.pack(side="left", ipady=6, padx=4, pady=4)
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
        entry.bind("<Escape>", lambda e: (win.destroy(),
                                          self._escape()))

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
        win.bind("<Escape>", lambda e: no())
        x = self.root.winfo_x() - 80
        y = self.root.winfo_y() + CAT_SIZE + 6
        win.geometry(f"+{max(x, 0)}+{max(y, 0)}")

    def run(self):
        self.root.mainloop()
