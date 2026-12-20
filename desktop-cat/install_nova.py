# ============================================================
#  install_nova.py - one-click Nova install (v3.3)
#
#  Double-click "Install Nova.bat" (or run this file) and
#  Nova gets: a Desktop icon, a Start Menu entry and
#  autostart at Windows login - all the blue-cat icon,
#  all launching pythonw main.py (no console window).
#  Then Nova starts right away.
#
#  Options:
#    python install_nova.py              install + start now
#    python install_nova.py --no-start   install only
#    python install_nova.py --no-autostart
#                                        icons, no autostart
#    python install_nova.py --uninstall  remove shortcuts
#  Nothing here touches config.py or Nova's memory.
# ============================================================

import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import startup  # noqa: E402


def _launch_now():
    """Start Nova detached (pythonw, no console). The
    single-instance mutex makes this a no-op if he is
    already running."""
    pythonw = startup._pythonw()
    main_py = os.path.join(HERE, "main.py")
    kwargs = {"cwd": HERE, "close_fds": True}
    if sys.platform.startswith("win"):
        kwargs["creationflags"] = (
            getattr(subprocess, "DETACHED_PROCESS", 0)
            | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0))
    subprocess.Popen([pythonw, main_py], **kwargs)


def main(argv=None):
    argv = list(sys.argv[1:] if argv is None else argv)
    print("Nova install - blue cat icon, Desktop + "
          "Start Menu + autostart")
    if "--uninstall" in argv:
        ok, msg = startup.uninstall_shortcuts()
        print(msg)
        return 0 if ok else 1
    if "--no-autostart" in argv:
        paths = startup.shortcut_paths()
        icon = startup.ensure_icon(HERE)
        done, oks = [], []
        for key in ("desktop", "start_menu"):
            one_ok, detail = startup.create_shortcut(
                paths[key], HERE, icon=icon)
            oks.append(one_ok)
            done.append(key if one_ok
                        else f"{key} failed: {detail}")
        print("Nova icons: " + ", ".join(done)
              + ". Autostart skipped.")
        ok = any(oks)
    else:
        ok, msg = startup.install_all(HERE)
        print(msg)
        if ok:
            # Same marker the first-run install uses.
            try:
                with open(startup.installed_marker_path(HERE),
                          "w", encoding="utf-8") as f:
                    f.write("Nova icons + autostart installed "
                            "by install_nova.py.\n")
            except OSError:
                pass
    if ok and "--no-start" not in argv:
        try:
            _launch_now()
            print("Nova is starting - say 'Nova, ...' "
                  "or click the blue cat.")
        except Exception as exc:
            print(f"Installed, but couldn't start Nova: {exc}")
            print("Double-click the Nova desktop icon.")
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
