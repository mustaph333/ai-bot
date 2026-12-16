# ============================================================
#  skills.py - playbooks bro gives the cat (v2.2)
#
#  skills/ holds markdown playbooks, one per skill:
#    # money-guard - one-line description
#    keywords: money, pay, price, scam
#    ...short practical rules...
#
#  Bro adds/edits skills on his side; auto-update delivers
#  them (updater allowlists skills/*.md). Isaac does nothing.
#  brain.py loads the relevant ones into the Gemini prompt:
#  all of them while they're few/small, keyword-matched
#  once there are many. Say "skills" to list, "skill: name"
#  to read one.
# ============================================================

import os
import re

HERE = os.path.dirname(os.path.abspath(__file__))
SKILLS_DIR = os.path.join(HERE, "skills")

# All skills go in the prompt while total size stays under
# this; beyond it, only keyword matches (plus names list).
ALL_SKILLS_MAX_CHARS = 12000
MAX_MATCHED = 3

_NAME_RE = re.compile(r"^[a-z0-9][a-z0-9-]*$")


def _parse(text, name):
    """Markdown -> {name, title, keywords, body}."""
    title, keywords = name, []
    for line in text.splitlines()[:6]:
        line = line.strip()
        if line.startswith("# "):
            title = line[2:].strip()
        elif line.lower().startswith("keywords:"):
            keywords = [k.strip().lower() for k in
                        line.split(":", 1)[1].split(",") if k.strip()]
    return {"name": name, "title": title,
            "keywords": keywords, "body": text.strip()}


def list_skills(skills_dir=None):
    """All skills as dicts, sorted by name. Missing dir = []."""
    skills_dir = skills_dir or SKILLS_DIR
    try:
        names = sorted(os.listdir(skills_dir))
    except OSError:
        return []
    skills = []
    for fname in names:
        if not fname.endswith(".md"):
            continue
        name = fname[:-3]
        if not _NAME_RE.match(name):
            continue
        try:
            with open(os.path.join(skills_dir, fname),
                      encoding="utf-8") as f:
                skills.append(_parse(f.read(), name))
        except OSError:
            continue
    return skills


def get_skill(name, skills_dir=None):
    """One skill by name (fuzzy: spaces/underscores -> dashes)."""
    wanted = re.sub(r"[\s_]+", "-", (name or "").strip().lower())
    for skill in list_skills(skills_dir):
        if skill["name"] == wanted:
            return skill
    return None


def _matches(skill, query_low):
    words = set(re.findall(r"[a-z0-9]+", query_low))
    for kw in skill["keywords"]:
        if " " in kw:
            if kw in query_low:
                return True
        elif kw in words:
            return True
    return skill["name"].replace("-", " ") in query_low


def relevant_skills_text(query, skills_dir=None):
    """Prompt block with the skills that fit this message.

    Few/small skills -> all of them. Many -> keyword matches
    only, plus a one-line index so the brain knows the rest
    exist. No skills -> empty string."""
    skills = list_skills(skills_dir)
    if not skills:
        return ""
    total = sum(len(s["body"]) for s in skills)
    if total <= ALL_SKILLS_MAX_CHARS:
        chosen, index = skills, ""
    else:
        query_low = (query or "").lower()
        chosen = [s for s in skills if _matches(s, query_low)]
        chosen = chosen[:MAX_MATCHED]
        index = ("Other skills available (ask Isaac to say "
                 "'skill: <name>'): " +
                 ", ".join(s["name"] for s in skills
                           if s not in chosen) + "\n")
    if not chosen and not index:
        return ""
    parts = ["SKILLS bro taught you - follow the relevant one "
             "when it fits the conversation:\n"]
    for skill in chosen:
        parts.append(skill["body"] + "\n")
    if index:
        parts.append(index)
    return "\n".join(parts)


def skills_listing(skills_dir=None):
    """Reply text for the 'skills' command."""
    skills = list_skills(skills_dir)
    if not skills:
        return "No skills yet. Bro sends them by auto-update."
    lines = [f"My skills ({len(skills)}):"]
    for skill in skills:
        lines.append(f"- {skill['name']}: {skill['title']}")
    lines.append("Say 'skill: <name>' to read one.")
    return "\n".join(lines)
