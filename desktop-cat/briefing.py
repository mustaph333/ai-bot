# ============================================================
#  briefing.py - morning briefing (v2.5)
#
#  First start of the day, after the greeting, the cat gives
#  one short spoken briefing:
#    - today's anime drops (Fri Tokyo Revengers,
#      Sat Black Clover - same days as watch.py)
#    - driver check due (Monday)
#    - today's reminders
#    - one German B1 phrase (built-in list, rotates daily)
#  Once per day: the date is stored in memory.json
#  (last_briefing), so restarts don't repeat it.
#  Config: BRIEFING = True/False. Say "briefing" any time
#  to hear it again on demand.
# ============================================================

from datetime import datetime

# weekday: Monday=0 ... Sunday=6
ANIME_DROPS = {
    4: "Tokyo Revengers day - new episode may be out. "
       "No spoilers from me.",
    5: "Black Clover day - new episode may be out. "
       "No spoilers from me.",
}
DRIVER_WEEKDAY = 0  # Monday, matches watch.py

# German B1 phrases: (German, English). One per day, rotating
# by day-of-year so it never repeats two days in a row.
GERMAN_PHRASES = [
    ("Ich möchte mich für die Stelle bewerben.",
     "I would like to apply for the position."),
    ("Könnten Sie mir bitte helfen?",
     "Could you please help me?"),
    ("Ich habe Erfahrung mit Python und Django.",
     "I have experience with Python and Django."),
    ("Der Termin ist am Montag um neun Uhr.",
     "The appointment is on Monday at nine o'clock."),
    ("Ich lerne jeden Tag ein bisschen Deutsch.",
     "I learn a little German every day."),
    ("Wie lange dauert die Ausbildung?",
     "How long does the training take?"),
    ("Ich brauche eine Wohnung in der Nähe der Arbeit.",
     "I need a flat near work."),
    ("Das ist eine gute Idee, machen wir das.",
     "That is a good idea, let's do that."),
    ("Ich bin pünktlich und arbeite gern im Team.",
     "I am punctual and I like working in a team."),
    ("Können wir den Termin verschieben?",
     "Can we move the appointment?"),
    ("Ich verstehe das nicht, können Sie es wiederholen?",
     "I don't understand, can you repeat it?"),
    ("Mein Ziel ist eine Ausbildung in Deutschland.",
     "My goal is an apprenticeship in Germany."),
    ("Ich habe den Bericht gestern geschickt.",
     "I sent the report yesterday."),
    ("Vielen Dank für Ihre Zeit und Ihre Hilfe.",
     "Thank you very much for your time and your help."),
]


def german_phrase(now=None):
    now = now or datetime.now()
    index = now.timetuple().tm_yday % len(GERMAN_PHRASES)
    return GERMAN_PHRASES[index]


def todays_reminders(reminders, now=None):
    """Reminder texts due today (local date), watch tags
    excluded - anime/driver lines already cover those."""
    now = now or datetime.now()
    out = []
    for r in reminders or []:
        if r.get("tag"):
            continue
        try:
            due = datetime.fromtimestamp(r.get("due", 0))
        except (OSError, OverflowError, ValueError):
            continue
        if due.date() == now.date():
            out.append(r.get("text", "Reminder"))
    return out


def build_briefing(now=None, reminders=None, user_name="Isaac"):
    """The briefing text. Short enough to speak in ~20s."""
    now = now or datetime.now()
    lines = [f"Morning briefing, {user_name}."]
    anime = ANIME_DROPS.get(now.weekday())
    if anime:
        lines.append(anime)
    if now.weekday() == DRIVER_WEEKDAY:
        lines.append("Driver check due today: compare your "
                     "RTX 2060 version on nvidia.com/drivers "
                     "only.")
    due = todays_reminders(reminders, now=now)
    if due:
        lines.append("Today's reminders: " + "; ".join(due) + ".")
    german, english = german_phrase(now)
    lines.append(f"German phrase: {german} - {english}")
    return "\n".join(lines)


def briefing_due(last_briefing_date, now=None):
    """True if today's briefing has not happened yet.
    last_briefing_date is 'YYYY-MM-DD' or ''/None."""
    now = now or datetime.now()
    return (last_briefing_date or "") != now.date().isoformat()
