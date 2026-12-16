# ============================================================
#  startup.py - welcome greeting + start-with-Windows (v2.4)
#
#  When the PC opens, the cat greets Isaac out loud and in
#  a bubble, with three buttons: Anime / ARC Raiders /
#  Neither. Both actions still ask for a confirm first.
#
#  "start with windows" drops a small .bat in the Windows
#  Startup folder so the cat opens itself at login.
#  "stop starting with windows" removes only that .bat.
# ============================================================

import os
import sys
import webbrowser
from urllib.parse import quote_plus, urlparse

HERE = os.path.dirname(os.path.abspath(__file__))

GREETING_TEXT = ("Welcome back, Isaac. How is your day? "
                 "Want to watch anime, or play ARC Raiders?")
NEITHER_REPLY = "All good, Isaac. I'll be here when you need me."

# ARC Raiders on Steam (verified app ID).
ARC_RAIDERS_STEAM_ID = 1808500
ARC_RAIDERS_URL = f"steam://rungameid/{ARC_RAIDERS_STEAM_ID}"

STARTUP_BAT_NAME = "DesktopCat.bat"
# Set in the environment once greeted, so an auto-update
# restart in the same session does not greet twice.
GREETED_ENV = "DESKTOP_CAT_GREETED"


def already_greeted(env=None):
    env = os.environ if env is None else env
    return env.get(GREETED_ENV) == "1"


def mark_greeted(env=None):
    env = os.environ if env is None else env
    env[GREETED_ENV] = "1"


# ---------- Anime button ----------

def anime_url(site="animenana", site_url=""):
    """Where the Anime button goes.

    If Isaac set a real URL in config (ANIME_SITE_URL), use
    it. Otherwise search the web for the site name - the cat
    never invents a URL for a site it has not verified.
    """
    site_url = (site_url or "").strip()
    if site_url:
        if "://" not in site_url:
            site_url = "https://" + site_url
        parsed = urlparse(site_url)
        if parsed.scheme in ("http", "https") and parsed.netloc:
            return site_url
    query = (site or "animenana").strip() or "animenana"
    return "https://www.google.com/search?q=" + quote_plus(query)


def open_anime(site="animenana", site_url="", opener=None):
    opener = opener or webbrowser.open
    url = anime_url(site, site_url)
    opener(url)
    if (site_url or "").strip():
        return f"Opening {site or 'anime'} for you, Isaac."
    return (f"Searching for {site or 'animenana'} - "
            "pick the site, I don't guess URLs.")


# ---------- ARC Raiders button ----------

def launch_arc_raiders(opener=None, platform=None, startfile=None):
    """Launch ARC Raiders through Steam. Returns a message."""
    platform = sys.platform if platform is None else platform
    if platform.startswith("win") and opener is None:
        (startfile or os.startfile)(ARC_RAIDERS_URL)
    else:
        (opener or webbrowser.open)(ARC_RAIDERS_URL)
    return "Launching ARC Raiders. Good luck out there, Isaac."


# ---------- start with Windows ----------

def _is_windows(platform=None):
    platform = sys.platform if platform is None else platform
    return platform.startswith("win")


def startup_folder(env=None, platform=None):
    """%APPDATA%\\Microsoft\\Windows\\Start Menu\\Programs\\Startup

    Returns None off Windows or when APPDATA is missing.
    """
    if not _is_windows(platform):
        return None
    env = os.environ if env is None else env
    appdata = env.get("APPDATA", "").strip()
    if not appdata:
        return None
    return os.path.join(appdata, "Microsoft", "Windows",
                        "Start Menu", "Programs", "Startup")


def startup_bat_path(env=None, platform=None):
    folder = startup_folder(env=env, platform=platform)
    if not folder:
        return None
    return os.path.join(folder, STARTUP_BAT_NAME)


def _pythonw():
    """pythonw.exe (no console window) if it sits next to
    the running python.exe, else the running interpreter."""
    exe = sys.executable or "python"
    folder, name = os.path.split(exe)
    if name.lower() == "python.exe":
        candidate = os.path.join(folder, "pythonw.exe")
        if os.path.exists(candidate):
            return candidate
    return exe


def install_startup(base_dir=None, env=None, platform=None,
                    pythonw=None):
    """Create DesktopCat.bat in the Startup folder.

    Returns (ok, message). Graceful off Windows.
    """
    if not _is_windows(platform):
        return False, ("Start-with-Windows only works on "
                       "Windows, Isaac. This isn't Windows.")
    bat = startup_bat_path(env=env, platform=platform)
    if not bat:
        return False, ("I can't find your Startup folder "
                       "(no APPDATA). Nothing changed.")
    base_dir = base_dir or HERE
    main_py = os.path.join(base_dir, "main.py")
    pythonw = pythonw or _pythonw()
    content = ('@echo off\r\n'
               f'start "" "{pythonw}" "{main_py}"\r\n')
    try:
        os.makedirs(os.path.dirname(bat), exist_ok=True)
        with open(bat, "w", encoding="utf-8", newline="") as f:
            f.write(content)
    except OSError as exc:
        return False, f"Couldn't write the startup file: {exc}"
    return True, ("Done. I'll open myself when Windows starts. "
                  "Say 'stop starting with windows' to undo.")


def remove_startup(env=None, platform=None):
    """Remove only our own DesktopCat.bat. Returns (ok, msg)."""
    if not _is_windows(platform):
        return False, ("Start-with-Windows only works on "
                       "Windows, Isaac. This isn't Windows.")
    bat = startup_bat_path(env=env, platform=platform)
    if not bat:
        return False, ("I can't find your Startup folder "
                       "(no APPDATA). Nothing changed.")
    if not os.path.exists(bat):
        return True, "I wasn't set to start with Windows anyway."
    try:
        os.remove(bat)
    except OSError as exc:
        return False, f"Couldn't remove the startup file: {exc}"
    return True, ("Done. I won't start with Windows anymore. "
                  "Open me yourself when you want me.")
