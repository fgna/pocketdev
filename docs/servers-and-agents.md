# Servers and agents

**Servers** are the machines PocketDev reaches over SSH. **Agents** are AI tools such as Claude Code or Codex that are installed on one of these servers.

## Servers

Open **Servers** in the menu to add, check, edit or remove servers. Each one has its own sign-in data and its own confirmed host key. The server of an existing installation is kept and stays responsible for all existing projects.

- Every project belongs to one server, which can be changed in the project settings. Commands, Get APK, terminal, Git key and branch always use that server, whichever tab is open.
- **Use for new projects and without a project** only sets the default. Switching it does not affect existing projects or running work.
- **Files** has its own server choice and remembers a folder for each server.
- An SSH tunnel stays on the server it was started for.
- A server that is still used by projects or agents cannot be removed. Move or delete these first.
- Moving a project to another server, or changing the address or user of a server, resets the remembered folder, branch and downloaded APK.

## Agents

Open **Agents** in the menu to add one. An agent consists of a name, a type, its server and the command that starts it, for example `claude` or `codex --model example`. Several agents on one server are possible.

- **Start** shows server, folder and command first, then opens the SSH terminal and types the command there. An agent on the project's server starts in the project's current folder, any other one in the home directory of its server.
- The workspace offers one agent of the project's server directly. With several, choose it with **Show in the workspace**.
- **Test** looks for the program on the server and shows its version. It does not start a session or check the sign-in.
- Agents sign in on the server. PocketDev stores no agent credentials, so do not put any into the command.

If the server of an agent cannot be used, the agent cannot be started. PocketDev never falls back to another server.

Leaving the terminal ends the agent, as with any other program in it. Use `tmux` on the server for sessions that must survive, see [Codex in tmux](codex-remote-tmux.md).
