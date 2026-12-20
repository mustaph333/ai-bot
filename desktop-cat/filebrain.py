# ============================================================
#  filebrain.py - find / open / summarise Isaac's files (v3.0)
#
#  Voice: "find my cv", "open file report", "summarise notes".
#  Safety wall, in code (not the AI):
#   - searches ONLY the folders in config FILE_ROOTS
#     (default Documents/Downloads/Desktop/Pictures)
#   - secret-looking files are invisible: config.py, .env,
#     anything with password/secret/key/token/credential in
#     the name, hidden files/folders, system folders
#   - opening refuses programs/scripts (.exe/.bat/.ps1/...)
#     and secret-looking files; documents/images/text only
#   - summarise reads text-like files up to a size cap and
#     makes a local extractive summary (no upload); main.py
#     may ask Gemini to polish it, file text only, capped.
#  No delete, no move, no rename. Read + open only.
# ============================================================

import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))

DEFAULT_ROOTS = (
    r"C:\Users\%USERNAME%\Documents",
    r"C:\Users\%USERNAME%\Downloads",
    r"C:\Users\%USERNAME%\Desktop",
    r"C:\Users\%USERNAME%\Pictures",
)

SECRET_NAME_RE = re.compile(
    r"(password|passwd|secret|credential|api[-_ ]?key|private[-_ ]?key"
    r"|access[-_ ]?token|\.env$|^config\.py$|id_rsa|\.pem$|\.key$)",
    re.I)
# Never open these by voice: programs and scripts.
BLOCKED_OPEN_EXTS = {
    ".exe", ".msi", ".bat", ".cmd", ".ps1", ".vbs", ".js", ".jse",
    ".wsf", ".scr", ".com", ".dll", ".reg", ".lnk", ".url", ".hta",
    ".jar", ".apk", ".sh",
}
TEXT_EXTS = {".txt", ".md", ".py", ".json", ".csv", ".log", ".ini",
             ".cfg", ".html", ".htm", ".xml", ".yaml", ".yml",
             ".toml", ".js", ".ts", ".css", ".java", ".kt", ".c",
             ".cpp", ".h", ".rs", ".go", ".php", ".rb", ".sql"}
MAX_SEARCH_FILES = 4000
MAX_READ_BYTES = 200_000
SKIP_DIRS = {"windows", "system32", "appdata", "$recycle.bin",
             "node_modules", "__pycache__", ".git", "program files",
             "program files (x86)", "programdata"}


def _expand(path):
    return os.path.expandvars(os.path.expanduser(str(path or "")))


def safe_roots(roots=None):
    """Existing, de-duplicated search roots."""
    out = []
    for root in (roots or DEFAULT_ROOTS):
        path = os.path.abspath(_expand(root))
        if os.path.isdir(path) and path not in out:
            out.append(path)
    return out


def is_secret_path(path):
    name = os.path.basename(str(path or ""))
    if name.startswith("."):
        return True
    return bool(SECRET_NAME_RE.search(name))


def _under_roots(path, roots):
    path = os.path.abspath(path)
    return any(path == r or path.startswith(r + os.sep)
               for r in roots)


def _score(query, name):
    q = re.sub(r"[^a-z0-9 ]", " ", query.lower()).split()
    n = re.sub(r"[^a-z0-9 ]", " ", name.lower())
    if not q:
        return 0
    score = 0
    stem = os.path.splitext(n)[0].strip()
    if " ".join(q) == stem:
        score += 100
    if " ".join(q) in n:
        score += 50
    for word in q:
        if word in n.split():
            score += 20
        elif word in n:
            score += 8
    return score


def find_files(query, roots=None, limit=5):
    """Best matches for query under safe roots. Returns paths."""
    query = str(query or "").strip()
    if not query:
        return []
    roots = safe_roots(roots)
    found = []
    seen = 0
    for root in roots:
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames[:] = [d for d in dirnames
                           if not d.startswith(".")
                           and d.lower() not in SKIP_DIRS]
            for name in filenames:
                seen += 1
                if seen > MAX_SEARCH_FILES:
                    break
                if is_secret_path(name):
                    continue
                score = _score(query, name)
                if score:
                    found.append((score, os.path.join(dirpath, name)))
            if seen > MAX_SEARCH_FILES:
                break
    found.sort(key=lambda item: (-item[0], item[1].lower()))
    return [path for _score_value, path in found[:limit]]


def describe_matches(query, roots=None):
    matches = find_files(query, roots=roots)
    if not matches:
        return (False, f"No file matching '{query}' in your "
                       "Documents/Downloads/Desktop/Pictures.")
    lines = [f"Found {len(matches)}:"]
    lines += [f"- {os.path.basename(p)}  ({os.path.dirname(p)})"
              for p in matches]
    lines.append("Say 'open file <name>' to open one.")
    return True, "\n".join(lines)


def resolve_openable(query, roots=None):
    """(path|None, message) - best match, safety-checked."""
    roots = safe_roots(roots)
    matches = find_files(query, roots=roots, limit=1)
    if not matches:
        return None, f"No file matching '{query}' found."
    path = matches[0]
    if not _under_roots(path, roots) or is_secret_path(path):
        return None, "That file is outside my safe folders. No."
    ext = os.path.splitext(path)[1].lower()
    if ext in BLOCKED_OPEN_EXTS:
        return None, (f"'{os.path.basename(path)}' is a program/"
                      "script - I never open those by voice.")
    return path, os.path.basename(path)


def open_file(query, roots=None, opener=None):
    path, msg = resolve_openable(query, roots=roots)
    if not path:
        return False, msg
    try:
        if opener:
            opener(path)
        elif sys.platform.startswith("win"):
            os.startfile(path)  # noqa: S606 - checked above
        else:
            subprocess.Popen(["xdg-open", path])
    except Exception as exc:
        return False, f"Couldn't open it: {exc}"
    return True, f"Opening {msg}."


def read_text(query, roots=None):
    """(name, text) for summarising, or (None, message)."""
    path, msg = resolve_openable(query, roots=roots)
    if not path:
        return None, msg
    ext = os.path.splitext(path)[1].lower()
    if ext not in TEXT_EXTS:
        return None, (f"'{msg}' is not a text file I can read. "
                      "I summarise .txt/.md/.py/.json/.csv and "
                      "friends; PDFs/images I can only open.")
    try:
        with open(path, "rb") as f:
            raw = f.read(MAX_READ_BYTES)
    except OSError as exc:
        return None, f"Couldn't read it: {exc}"
    return msg, raw.decode("utf-8", errors="replace")


def local_summary(name, text, max_lines=6):
    """Extractive summary: title lines + most-repeated themes.
    Honest local summary, no upload, works offline."""
    lines = [ln.strip() for ln in (text or "").splitlines()
             if ln.strip()]
    if not lines:
        return f"{name} is empty."
    words = re.findall(r"[a-z]{4,}", (text or "").lower())
    stop = {"that", "this", "with", "from", "have", "will",
            "your", "what", "when", "then", "than", "into"}
    freq = {}
    for word in words:
        if word not in stop:
            freq[word] = freq.get(word, 0) + 1
    themes = sorted(freq, key=lambda w: -freq[w])[:5]
    head = lines[:max_lines]
    out = [f"{name}: {len(lines)} lines."]
    if themes:
        out.append("Main themes: " + ", ".join(themes) + ".")
    out.append("Starts: " + " | ".join(head)[:400])
    return "\n".join(out)
