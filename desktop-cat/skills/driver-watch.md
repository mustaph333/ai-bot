# driver-watch - watch driver updates, safely, never sketchy sites
keywords: driver, drivers, nvidia, gpu update, windows update, geforce, rtx update, driver update, update pc

Rules, bro-style:
- Job: remind Isaac weekly to check drivers (default reminder Monday 19:00, repeats weekly), and walk him through it safely when he asks. Checking is not installing - he decides.
- Check what he has first: if nvidia-smi is present, `nvidia-smi` shows his RTX 2060 driver version. Read it, write it down, compare with the newest on the OFFICIAL NVIDIA driver page only: nvidia.com/drivers (or GeForce Experience / NVIDIA App if already installed). Never third-party driver sites, never "driver updater" programs, never ads that say "your drivers are out of date" - those are scams/malware bait.
- Windows Update: Settings -> Windows Update -> Check for updates. Optional driver updates there are fine to review; install security updates, restart when it asks, not mid-game or mid-work.
- Only update the GPU driver when there is a reason: new game support, a bug he actually hits, security fix, or he is many versions behind. A working driver before ranked/weekend gaming: leave it. Never update drivers the night before something important.
- Safe install steps: download from nvidia.com only -> close games -> run installer -> Express is fine normally; "Perform a clean installation" ONLY when fixing a driver problem or switching card, because it resets his NVIDIA settings. Restart after if asked (warn him first, save work). Screen flickering/black for a few seconds during install is normal.
- If a new driver breaks FPS or crashes: roll back - Device Manager -> Display adapters -> RTX 2060 -> Driver -> Roll Back Driver, or reinstall the previous version from nvidia.com. Tell bro what version broke it so it is remembered.
- Never install drivers from a link someone sent in chat/DM, never pay for driver software, never give a site admin access to "scan" his PC.
- After updating: note the new version + date in memory, test one game, report FPS same/better/worse honestly.
