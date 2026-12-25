# Shell and output

## Shell

Command fields, favorites and project actions start a fresh SSH session for each command. The SSH profile's **Login shell** option is enabled by default and runs each command through `bash -lc`, loading login environment configuration (typically `~/.profile`) and allowing tools in `~/.local/bin` to be found on later commands. Updating `PATH` with `source ~/.bashrc` in a single command does not persist to the next command. Put permanent PATH exports in `~/.profile` or another login-shell startup file. On Ubuntu, `.bashrc` may return immediately in non-interactive shells.

With **fish** as the shell for typed commands and the terminal, these run in fish on that server, which must have it installed. The actions of a project (Test, Build, Pull main, Update server) and PocketDev's own scripts stay in Bash. The account may have fish as its login shell in both cases.

Disable **Login shell** in the SSH profile to use the previous non-login execution behavior. The PTY terminal is an interactive shell and may load a different set of startup files. An exit code of 127 displays a PATH diagnostic hint. Login shells use Bash and require `bash` on the remote host.

## Output

The output panel and **Copy** retain the latest 16,384 characters and at most 200
newline separators, in the order stdout/stderr chunks arrive. Earlier output is
explicitly marked as omitted. Display updates are batched while stream processing
and protocol/prompt detection run independently. Command completion and Stop/Ctrl-C
keep their existing command ownership.

This bounded display tail survives normal activity recreation; each tab's saved
output stays bounded. Complete generic command output is not archived by PocketDev.
Redirect it to a server-side file when you need a full log. Codex JSON jobs keep
their existing server-side logs.
