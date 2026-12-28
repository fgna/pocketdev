# Nightshift instructions

Nightshift is the optional part of PocketDev that runs on the user's server. The rules of the [repository](../../AGENTS.md) apply, and these in addition:

- **Stay small.** The Python code in `src/` stays below 3,265 lines (last raised by 15 lines for owner-requested required-check detection when adding repositories, #444, reusing the existing checks parser). A new stage, setting or recovery path must replace something, or be backed by several recorded stops with the same cause in `nightshift report`. Raise the limit only if the owner asks for a feature, and say so.
- **No new features before the success test in the [README](README.md) is decided**, unless the owner asks for one.
- When an item cannot continue, stop with one clear reason. Do not add automatic recovery for it.
- GitHub holds the state. Do not add a database or a queue file.
- The board shows that state and offers what the owner needs on the phone. It does not edit commands or repositories, because its key would then allow any command on the server.
- Never weaken "What always holds" in the README. Each of those points has a test.
- Only the standard library of Python 3.11. PocketDev copies the files to the server without a package manager.
- The app and Nightshift are one version. A change of the board's answers also changes `NightshiftBoard.kt`. No code for older versions is kept, but the installation takes over their settings, queue and results.
- The installation never leaves the server without a working version. `tests/test_install.py` covers this.
- Run `python -m pytest` in this folder before every pull request that changes it.
