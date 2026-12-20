# ============================================================
#  gamecoach.py - FPS settings + driver watch, local (v3.0)
#
#  Voice: "fps settings for arc raiders", "game coach",
#  "check my driver", "driver check".
#  Local advice for Isaac's RTX 2060 at 1080p. Driver check
#  never installs anything and never runs shell commands:
#  it explains the safe check and can open the OFFICIAL
#  NVIDIA driver page (plan + Yes first, like every action).
# ============================================================

NVIDIA_DRIVER_URL = "https://www.nvidia.com/en-us/drivers/"

# game keyword -> (label, settings line)
_GAMES = (
    (("arc raiders", "arc"), "ARC Raiders",
     "1080p medium, shadows low, effects medium, DLSS Quality "
     "if offered, motion blur off, cap FPS a little under your "
     "refresh rate for stable frame time."),
    (("valorant",), "Valorant",
     "1080p low, shadows off, anti-aliasing low/MSAA x2, "
     "multithreaded rendering on, cap FPS near refresh rate."),
    (("fortnite",), "Fortnite",
     "Performance mode or 1080p low/medium, shadows off, "
     "effects low, view distance medium-high, DLSS Quality."),
    (("minecraft",), "Minecraft",
     "Render distance is the FPS killer: 10-12 chunks, fast "
     "graphics, smooth lighting low, light shaders only."),
    (("fifa", "fc 25", "fc25", "efootball"), "Football game",
     "1080p medium-high, crowd/detail medium, motion blur off, "
     "stable 60 FPS beats ultra."),
    (("league", "lol", "dota"), "MOBA",
     "1080p high is fine on a 2060; shadows medium, cap FPS "
     "to refresh rate, effects low if team fights stutter."),
    (("gta",), "GTA",
     "1080p medium-high, shadows medium, grass normal, "
     "population density medium, ray tracing off."),
    (("cyberpunk",), "Cyberpunk 2077",
     "1080p medium, DLSS Quality/Performance, ray tracing OFF "
     "on a 2060, crowd density medium."),
    (("elden", "souls", "witcher", "rdr", "red dead"),
     "Story game",
     "1080p medium-high, textures high, shadows medium, "
     "DLSS Quality, ray tracing off."),
)


def fps_advice(game=""):
    low = str(game or "").strip().lower()
    for keys, label, line in _GAMES:
        if any(k in low for k in keys):
            return (f"{label} on your RTX 2060: {line} "
                    "One change at a time, test the same spot.")
    if low:
        return (f"{game.strip()} on your RTX 2060 at 1080p: start "
                "medium, shadows low/medium, effects medium, "
                "DLSS Quality if it has it, ray tracing off, "
                "motion blur off. Stable 60+ FPS beats pretty. "
                "Tell me the game type and I tune it.")
    return ("FPS coach, RTX 2060 1080p: competitive games low "
            "+ shadows off; story games medium-high + DLSS "
            "Quality; ray tracing always off on a 2060. "
            "Say 'fps settings for <game>'.")


def driver_advice():
    return ("Driver check, safe way: only nvidia.com/drivers "
            "or the NVIDIA app - never driver-updater sites. "
            "Update only for a reason (new game, bug you hit, "
            "many versions behind); a working driver before "
            "gaming stays. Say 'open driver page' and I show "
            "the plan first. I never install drivers for you.")
