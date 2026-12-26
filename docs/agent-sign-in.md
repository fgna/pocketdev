# Signing in Codex and Claude on the server

Coding agents on the server sign in there, not in PocketDev. Both can do it with a link and a code, so the browser of the phone is enough.

Open **More → Terminal** and run one of these:

- **Codex:** `codex login --device-auth`. Open the printed link in the browser of the phone, sign in and enter the printed code. You may first have to allow device codes in the security settings of ChatGPT. `codex login status` shows whether it worked. See the [Codex documentation](https://developers.openai.com/codex/auth).
- **Claude Code:** start `claude` and enter `/login`. Open the link in the browser of the phone, sign in and paste the code you get into the terminal.

Only enter codes that you requested yourself just now, and do not share links, codes or screenshots of them.

Earlier versions had an SSH tunnel for signing in through a page on the server. It was removed because the ways above do not need it. For a program that offers nothing else, use port forwarding of another SSH client, for example `ssh -L 1455:127.0.0.1:1455 user@server` on a computer.
