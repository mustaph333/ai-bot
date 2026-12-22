# ============================================================
#  startup.py - Bro install / autostart (core, generic)
#
#  Desktop + Start Menu shortcuts and start-with-Windows,
#  all with a generic Bro orb icon, launching pythonw
#  main.py (no console). Shortcut creation uses PowerShell
#  + WScript.Shell (built into Windows); autostart falls
#  back to a .bat. Nothing here touches config/memory.
# ============================================================

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))

# Set once the overlay has greeted/introduced this session,
# so an update restart does not repeat it.
GREETED_ENV = "BRO_GREETED"


def already_greeted(env=None):
    env = os.environ if env is None else env
    return (env.get(GREETED_ENV) == "1"
            or env.get("NOVA_GREETED") == "1")  # legacy


def mark_greeted(env=None):
    env = os.environ if env is None else env
    env[GREETED_ENV] = "1"


# ---------- icon + shortcuts + start with Windows ----------

ICON_NAME = "bro.ico"
ICON_PNG_NAME = "bro.png"
SHORTCUT_NAME = "Bro.lnk"
# Written after first-run install so a deleted icon
# is not re-created against the user's wishes.
INSTALLED_MARKER = ".bro_installed"
LEGACY_SHORTCUT_NAME = "Nova.lnk"     # pre-rename migration
LEGACY_MARKER = ".nova_installed"
STARTUP_BAT_NAME = "Bro.bat"          # autostart fallback
LEGACY_BAT_NAME = "DesktopCat.bat"    # pre-rename fallback


def _is_windows(platform=None):
    platform = sys.platform if platform is None else platform
    return platform.startswith("win")


def icon_path(base_dir=None):
    return os.path.join(base_dir or HERE, "assets", ICON_NAME)


def ensure_icon(base_dir=None):
    """assets/bro.ico (+ bro.png): a generic blue orb,
    generated with Pillow if missing. Returns ico path or
    None (shortcuts then use the pythonw icon)."""
    base_dir = base_dir or HERE
    ico = icon_path(base_dir)
    if os.path.exists(ico):
        return ico
    try:
        from PIL import Image, ImageDraw
        img = Image.new("RGBA", (256, 256), (0, 0, 0, 0))
        draw = ImageDraw.Draw(img)
        draw.ellipse((18, 18, 238, 238), outline=(59, 130, 246, 255),
                     width=14)
        draw.ellipse((58, 58, 198, 198), outline=(34, 197, 94, 255),
                     width=10)
        draw.ellipse((98, 98, 158, 158), fill=(59, 130, 246, 255))
        os.makedirs(os.path.dirname(ico), exist_ok=True)
        img.save(os.path.join(base_dir, "assets", ICON_PNG_NAME))
        img.save(ico, format="ICO",
                 sizes=[(16, 16), (24, 24), (32, 32),
                        (48, 48), (64, 64), (128, 128),
                        (256, 256)])
        return ico if os.path.exists(ico) else None
    except Exception:
        return None


def _appdata(env):
    return (env.get("APPDATA", "") or "").strip()


def startup_folder(env=None, platform=None):
    """%APPDATA%\\Microsoft\\Windows\\Start Menu\\Programs\\Startup

    Returns None off Windows or when APPDATA is missing.
    """
    if not _is_windows(platform):
        return None
    env = os.environ if env is None else env
    appdata = _appdata(env)
    if not appdata:
        return None
    return os.path.join(appdata, "Microsoft", "Windows",
                        "Start Menu", "Programs", "Startup")


def start_menu_folder(env=None, platform=None):
    """%APPDATA%\\Microsoft\\Windows\\Start Menu\\Programs"""
    if not _is_windows(platform):
        return None
    env = os.environ if env is None else env
    appdata = _appdata(env)
    if not appdata:
        return None
    return os.path.join(appdata, "Microsoft", "Windows",
                        "Start Menu", "Programs")


def desktop_folder(env=None, platform=None):
    """User Desktop (OneDrive Desktop wins if present)."""
    if not _is_windows(platform):
        return None
    env = os.environ if env is None else env
    onedrive = (env.get("OneDrive", "") or "").strip()
    if onedrive:
        candidate = os.path.join(onedrive, "Desktop")
        if os.path.isdir(candidate):
            return candidate
    profile = (env.get("USERPROFILE", "") or "").strip()
    if not profile:
        return None
    return os.path.join(profile, "Desktop")


def shortcut_paths(env=None, platform=None):
    """{'desktop': .., 'start_menu': .., 'startup': ..}
    .lnk paths; values None where the folder is unknown."""
    folders = {"desktop": desktop_folder(env, platform),
               "start_menu": start_menu_folder(env, platform),
               "startup": startup_folder(env, platform)}
    return {k: (os.path.join(v, SHORTCUT_NAME) if v else None)
            for k, v in folders.items()}


def legacy_shortcut_paths(env=None, platform=None):
    folders = {"desktop": desktop_folder(env, platform),
               "start_menu": start_menu_folder(env, platform),
               "startup": startup_folder(env, platform)}
    return {k: (os.path.join(v, LEGACY_SHORTCUT_NAME)
                if v else None)
            for k, v in folders.items()}


def _remove_legacy_shortcuts(env=None, platform=None):
    removed = 0
    for path in legacy_shortcut_paths(env, platform).values():
        if path and os.path.exists(path):
            try:
                os.remove(path)
                removed += 1
            except OSError:
                pass
    return removed


def startup_bat_path(env=None, platform=None):
    folder = startup_folder(env=env, platform=platform)
    if not folder:
        return None
    return os.path.join(folder, STARTUP_BAT_NAME)


def legacy_bat_path(env=None, platform=None):
    folder = startup_folder(env=env, platform=platform)
    if not folder:
        return None
    return os.path.join(folder, LEGACY_BAT_NAME)


def startup_shortcut_path(env=None, platform=None):
    return shortcut_paths(env, platform)["startup"]


def autostart_enabled(env=None, platform=None):
    for path in (startup_shortcut_path(env, platform),
                 legacy_shortcut_paths(env, platform)["startup"],
                 startup_bat_path(env, platform),
                 legacy_bat_path(env, platform)):
        if path and os.path.exists(path):
            return True
    return False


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


def _ps_quote(text):
    return "'" + str(text).replace("'", "''") + "'"


def shortcut_script(lnk_path, base_dir=None, pythonw=None,
                    icon=None):
    """PowerShell that writes one Bro.lnk via WScript.Shell.
    Target pythonw.exe, argument main.py, Bro orb icon."""
    base_dir = base_dir or HERE
    main_py = os.path.join(base_dir, "main.py")
    pythonw = pythonw or _pythonw()
    lines = [
        "$ws = New-Object -ComObject WScript.Shell",
        f"$sc = $ws.CreateShortcut({_ps_quote(lnk_path)})",
        f"$sc.TargetPath = {_ps_quote(pythonw)}",
        '$sc.Arguments = ' + _ps_quote('"' + main_py + '"'),
        f"$sc.WorkingDirectory = {_ps_quote(base_dir)}",
        "$sc.Description = 'Bro - say Bro, then your command'",
        "$sc.WindowStyle = 1",
    ]
    if icon:
        lines.append(
            f"$sc.IconLocation = {_ps_quote(icon + ',0')}")
    lines.append("$sc.Save()")
    return "; ".join(lines)


def _run_powershell(script):
    import subprocess
    return subprocess.run(
        ["powershell", "-NoProfile", "-NonInteractive",
         "-Command", script],
        capture_output=True, text=True, timeout=30)


def create_shortcut(lnk_path, base_dir=None, pythonw=None,
                    icon=None, runner=None):
    """Write one .lnk. runner(script)->result is injectable
    for tests. Returns (ok, message); never raises."""
    if not lnk_path:
        return False, "folder not found"
    base_dir = base_dir or HERE
    if icon is None:
        icon = ensure_icon(base_dir)
    script = shortcut_script(lnk_path, base_dir, pythonw, icon)
    try:
        os.makedirs(os.path.dirname(lnk_path), exist_ok=True)
        result = (runner or _run_powershell)(script)
        rc = getattr(result, "returncode", 0)
        if rc not in (0, None):
            err = (getattr(result, "stderr", "") or "").strip()
            return False, err[:200] or f"powershell exit {rc}"
    except Exception as exc:
        return False, str(exc)[:200]
    if runner is None and not os.path.exists(lnk_path):
        return False, "shortcut file was not created"
    return True, lnk_path


def _write_startup_bat(base_dir, env, platform, pythonw):
    bat = startup_bat_path(env=env, platform=platform)
    if not bat:
        return False, "no Startup folder"
    main_py = os.path.join(base_dir, "main.py")
    content = ('@echo off\r\n'
               f'start "" "{pythonw}" "{main_py}"\r\n')
    try:
        os.makedirs(os.path.dirname(bat), exist_ok=True)
        with open(bat, "w", encoding="utf-8", newline="") as f:
            f.write(content)
    except OSError as exc:
        return False, str(exc)
    return True, bat


def install_startup(base_dir=None, env=None, platform=None,
                    pythonw=None, runner=None):
    """Autostart at login: Startup\\Bro.lnk (Bro orb
    icon, pythonw, no console). Falls back to the old
    Bro.bat if shortcut creation fails.
    Returns (ok, message). Graceful off Windows."""
    if not _is_windows(platform):
        return False, ("Start-with-Windows only works on "
                       "Windows. This isn't Windows.")
    lnk = startup_shortcut_path(env=env, platform=platform)
    bat = startup_bat_path(env=env, platform=platform)
    if not lnk and not bat:
        return False, ("I can't find your Startup folder "
                       "(no APPDATA). Nothing changed.")
    base_dir = base_dir or HERE
    pythonw = pythonw or _pythonw()
    ok, _detail = create_shortcut(
        lnk, base_dir, pythonw, runner=runner)
    if ok:
        # No double launch: drop fallback/legacy .bats.
        legacy_bat = legacy_bat_path(env=env, platform=platform)
        if legacy_bat and os.path.exists(legacy_bat):
            try:
                os.remove(legacy_bat)
            except OSError:
                pass
        if bat and os.path.exists(bat):
            try:
                os.remove(bat)
            except OSError:
                pass
        return True, ("Done. Bro opens himself when Windows "
                      "starts. Say 'stop starting with "
                      "windows' to undo.")
    ok, detail = _write_startup_bat(
        base_dir, env, platform, pythonw)
    if not ok:
        return False, f"Couldn't write the startup file: {detail}"
    return True, ("Done. I'll open myself when Windows "
                  "starts. Say 'stop starting with windows' "
                  "to undo.")


def install_all(base_dir=None, env=None, platform=None,
                pythonw=None, runner=None):
    """One-click install: Desktop icon + Start Menu entry
    + autostart at login, all Bro.lnk with the Bro orb
    icon. Returns (ok, message). Graceful off Windows."""
    if not _is_windows(platform):
        return False, ("The Bro icon install only works on "
                       "Windows. This isn't Windows.")
    base_dir = base_dir or HERE
    pythonw = pythonw or _pythonw()
    icon = ensure_icon(base_dir)
    paths = shortcut_paths(env, platform)
    done, failed = [], []
    labels = {"desktop": "Desktop icon",
              "start_menu": "Start Menu",
              "startup": "autostart at login"}
    for key in ("desktop", "start_menu"):
        ok, detail = create_shortcut(
            paths[key], base_dir, pythonw, icon=icon,
            runner=runner)
        (done if ok else failed).append(
            labels[key] if ok else f"{labels[key]} ({detail})")
    ok, msg = install_startup(base_dir, env, platform,
                              pythonw, runner=runner)
    (done if ok else failed).append(
        labels["startup"] if ok else msg)
    if done:
        _remove_legacy_shortcuts(env, platform)
        text = "Bro installed: " + ", ".join(done) + "."
        if failed:
            text += " Couldn't do: " + "; ".join(failed)
        return True, text
    return False, ("Couldn't install Bro: "
                   + "; ".join(failed))


def remove_startup(env=None, platform=None):
    """Remove only Bro's autostart (Bro.lnk + legacy
    legacy .bat). Desktop/Start Menu icons stay.
    Returns (ok, msg)."""
    if not _is_windows(platform):
        return False, ("Start-with-Windows only works on "
                       "Windows. This isn't Windows.")
    targets = [startup_shortcut_path(env, platform),
               legacy_shortcut_paths(env, platform)["startup"],
               startup_bat_path(env, platform),
               legacy_bat_path(env, platform)]
    if not any(targets):
        return False, ("I can't find your Startup folder "
                       "(no APPDATA). Nothing changed.")
    removed = False
    for path in targets:
        if path and os.path.exists(path):
            try:
                os.remove(path)
                removed = True
            except OSError as exc:
                return False, f"Couldn't remove {path}: {exc}"
    if not removed:
        return True, "I wasn't set to start with Windows anyway."
    return True, ("Done. I won't start with Windows anymore. "
                  "The Bro desktop icon still opens me.")


def uninstall_shortcuts(env=None, platform=None):
    """Remove Desktop + Start Menu + Startup Bro.lnk and
    the legacy .bat. Returns (ok, message)."""
    if not _is_windows(platform):
        return False, ("The Bro icon install only works on "
                       "Windows. This isn't Windows.")
    targets = list(shortcut_paths(env, platform).values())
    targets += list(legacy_shortcut_paths(env, platform).values())
    targets.append(startup_bat_path(env, platform))
    targets.append(legacy_bat_path(env, platform))
    removed = 0
    for path in targets:
        if path and os.path.exists(path):
            try:
                os.remove(path)
                removed += 1
            except OSError as exc:
                return False, f"Couldn't remove {path}: {exc}"
    return True, (f"Removed {removed} Bro shortcut(s). "
                  "Bro's files and memory are untouched.")


def installed_marker_path(base_dir=None):
    return os.path.join(base_dir or HERE, INSTALLED_MARKER)


def first_run_install(base_dir=None, env=None, platform=None,
                      pythonw=None, runner=None):
    """First v3.3+ run on Windows: install icons+autostart
    once, then never again (marker file), so a deleted
    icon stays deleted. Returns (did_install, message)."""
    if not _is_windows(platform):
        return False, "not Windows"
    marker = installed_marker_path(base_dir)
    if os.path.exists(marker):
        return False, "already installed once"
    # A legacy .nova_installed marker does not block: this
    # run migrates the user to the Bro shortcut/icon once.
    ok, msg = install_all(base_dir, env, platform,
                          pythonw, runner=runner)
    if ok:
        try:
            with open(marker, "w", encoding="utf-8") as f:
                f.write("Bro icons + autostart installed.\n"
                        "Delete this file to reinstall on "
                        "next start.\n")
        except OSError:
            pass
    return ok, msg


# ---------- single instance (icon + autostart safe) ----------

_mutex_handle = None


def acquire_single_instance(platform=None, wait_seconds=0):
    """Windows named mutex: double-clicking the Bro icon
    while he already runs does nothing instead of opening
    a second Bro. wait_seconds>0 retries (auto-update
    restart: old process may still be exiting).
    Off Windows: always True."""
    global _mutex_handle
    if not _is_windows(platform):
        return True
    import time
    deadline = time.time() + max(0, wait_seconds)
    while True:
        try:
            import ctypes
            kernel32 = ctypes.windll.kernel32
            handle = kernel32.CreateMutexW(
                None, False, "BroSingleInstance")
            already = kernel32.GetLastError() == 183
        except Exception:
            return True  # never block Bro on a mutex bug
        if handle and not already:
            _mutex_handle = handle  # keep alive for process
            return True
        if handle:
            try:
                kernel32.CloseHandle(handle)
            except Exception:
                pass
        if time.time() >= deadline:
            return False
        time.sleep(0.25)
