# ============================================================
#  updater.py - bro upgrades the cat from his side (v2.1)
#
#  On startup (background thread, never blocks the cat):
#    1. Fetch version.json manifest from Isaac's GitHub repo.
#    2. If online version > local VERSION, download the listed
#       CODE files only. Sprites travel as base64 TEXT
#       (assets/pose-<name>.png.b64) because the GitHub
#       push path only accepts UTF-8 files.
#    3. Verify every download: non-empty, .py files must
#       compile, sprite .b64 must base64-decode to bytes
#       carrying a PNG signature, then land locally as
#       assets/pose-<name>.png. Any failure = abort,
#       nothing touched.
#    4. Back up each replaced file to <name>.bak, then swap.
#  NEVER touched: config.py (his key), memory.json,
#  memory.md, notes.md - his data is not code.
#  Offline / any error: silent, cat runs as before.
# ============================================================

import base64
import binascii
import json
import os
import re
import threading
import urllib.request

from version import VERSION

BASE_URL = ("https://raw.githubusercontent.com/mustaph333/"
            "ai-bot/main/desktop-cat/")
MANIFEST_URL = BASE_URL + "version.json"

# The only files an update may ever replace.
CODE_FILES = {
    "main.py", "actions.py", "brain.py", "cat_ui.py",
    "memory.py", "router.py", "vision.py", "voice.py",
    "skills.py", "updater.py", "watch.py", "startup.py",
    "wake.py", "gamemode.py", "briefing.py",
    "filebrain.py", "gamecoach.py", "phonelink.py", "tray.py",
    "dive.py", "streamvision.py", "install_nova.py",
    "Install Nova.bat",
    "version.py", "tests.py",
    "config.example.py", "requirements.txt", "README.md",
}
# Bro's playbooks: skills/<name>.md only, strict name shape.
SKILL_FILE_RE = re.compile(r"^skills/[a-z0-9][a-z0-9-]*\.md$")
# Character sprites + Nova icon: assets/pose-<name>.png.b64,
# assets/nova.png.b64, assets/nova.ico.b64 only (base64
# text on the wire, decoded to the real file on disk).
ASSET_FILE_RE = re.compile(
    r"^assets/(pose-[a-z0-9][a-z0-9-]*\.png"
    r"|nova\.(?:png|ico))\.b64$")
ICO_SIGNATURE = b"\x00\x00\x01\x00"
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
# Belt and braces: these are refused even if a manifest lists them.
PROTECTED = {"config.py", "memory.json", "memory.md", "notes.md",
             "phone_queue.jsonl", "cat.log", "routines.json",
             ".nova_installed"}

HERE = os.path.dirname(os.path.abspath(__file__))


def parse_version(text):
    """'2.1.0' -> (2, 1, 0). Junk parts count as 0."""
    parts = []
    for chunk in str(text).strip().split("."):
        digits = "".join(c for c in chunk if c.isdigit())
        parts.append(int(digits) if digits else 0)
    return tuple(parts) or (0,)


def _fetch_bytes(url, timeout=8):
    req = urllib.request.Request(
        url, headers={"User-Agent": "desktop-cat-updater"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read()


def _is_safe_name(name):
    if not isinstance(name, str) or name in PROTECTED:
        return False
    if name in CODE_FILES:
        return os.path.basename(name) == name
    # skills/<name>.md and assets/pose-<name>.png.b64 - no
    # slashes or traversal beyond the one fixed folder,
    # enforced by the regex shape.
    return bool(SKILL_FILE_RE.match(name)
                or ASSET_FILE_RE.match(name))


def _local_name(name):
    """Manifest name -> path written on disk. Sprite .b64
    text lands as the real .png; everything else is itself."""
    if ASSET_FILE_RE.match(name):
        return name[:-len(".b64")]
    return name


def check_and_update(base_dir=None, fetch=None, local_version=None):
    """One update check. Returns a status dict, never raises.

    status: 'offline' | 'up_to_date' | 'updated' | 'error'
    fetch(url) -> bytes is injectable for tests.
    """
    base_dir = base_dir or HERE
    fetch = fetch or _fetch_bytes
    local_version = local_version or VERSION
    try:
        manifest = json.loads(fetch(MANIFEST_URL).decode("utf-8"))
        remote_version = str(manifest.get("version", ""))
        files = manifest.get("files") or []
        names = [n for n in files if _is_safe_name(n)]
        if parse_version(remote_version) <= parse_version(local_version):
            # Repair pass: same version but a sprite .png is
            # missing locally (e.g. an older updater skipped
            # the .b64 entries) - fetch just those assets.
            names = [n for n in names
                     if ASSET_FILE_RE.match(n) and not os.path.exists(
                         os.path.join(base_dir, _local_name(n)))]
            if not names:
                return {"status": "up_to_date",
                        "version": local_version,
                        "files_changed": []}
        if not names:
            return {"status": "error", "version": local_version,
                    "files_changed": [], "error": "no safe files"}

        # Download + verify EVERYTHING before touching disk.
        downloads = {}
        for name in names:
            data = fetch(BASE_URL + name)
            if not data:
                raise ValueError(f"empty download: {name}")
            if name.endswith(".py"):
                compile(data.decode("utf-8"), name, "exec")
            elif name.endswith(".md"):
                data.decode("utf-8")  # playbooks must be text
            elif ASSET_FILE_RE.match(name):
                # Sprite arrives as base64 text: strict-decode,
                # then verify the PNG signature before it can
                # land as assets/pose-<name>.png.
                try:
                    data = base64.b64decode(
                        b"".join(data.split()), validate=True)
                except (binascii.Error, ValueError):
                    raise ValueError(f"not base64: {name}")
                signature = (ICO_SIGNATURE
                             if name.endswith(".ico.b64")
                             else PNG_SIGNATURE)
                if not data.startswith(signature):
                    raise ValueError(f"bad asset bytes: {name}")
            downloads[_local_name(name)] = data

        changed = []
        for name, data in downloads.items():
            path = os.path.join(base_dir, name)
            try:
                with open(path, "rb") as f:
                    if f.read() == data:
                        continue
            except OSError:
                pass
            changed.append(name)

        # Backup, then swap. Roll back on any write failure.
        written = []
        try:
            for name in changed:
                path = os.path.join(base_dir, name)
                os.makedirs(os.path.dirname(path), exist_ok=True)
                if os.path.exists(path):
                    with open(path, "rb") as f:
                        old = f.read()
                    with open(path + ".bak", "wb") as f:
                        f.write(old)
                tmp = path + ".tmp"
                with open(tmp, "wb") as f:
                    f.write(downloads[name])
                os.replace(tmp, path)
                written.append(name)
        except OSError:
            for name in written:
                path = os.path.join(base_dir, name)
                if os.path.exists(path + ".bak"):
                    os.replace(path + ".bak", path)
            raise

        return {"status": "updated", "version": remote_version,
                "files_changed": changed}
    except Exception as exc:  # offline, bad manifest, bad code...
        return {"status": "offline" if isinstance(
                    exc, (OSError, urllib.error.URLError)) else "error",
                "version": local_version, "files_changed": [],
                "error": str(exc)}


def check_in_background(on_updated=None, enabled=True):
    """Fire-and-forget startup check. on_updated(result) is
    called only when an update actually landed."""
    if not enabled:
        return None

    def run():
        result = check_and_update()
        if result["status"] == "updated" and on_updated:
            try:
                on_updated(result)
            except Exception:
                pass

    thread = threading.Thread(target=run, daemon=True)
    thread.start()
    return thread
