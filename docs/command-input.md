# Replies to running commands

When a running command prints a recognizable input prompt, PocketDev automatically opens the **Input** dialog with keyboard focus. Enter the reply and tap **Send**. PocketDev sends the text followed by a newline to the associated command's stdin; an empty reply sends Enter. A subsequent detected prompt opens a new dialog. Cancel dismisses the dialog without sending anything or stopping the command; Stop/Ctrl-C still stops the command.

Recognized password, passphrase, token and API key prompts start masked. Replies are ephemeral and are not
saved in PocketDev's command history, saved state, or diagnostics. The remote
program can still echo input into its output. The existing automatic sudo password
dialog remains available.

The dialog is bound to the execution that opened it. Switching projects dismisses
it, and an expired dialog cannot write to a subsequent command in the same project.
Input is available after the SSH command has started. This is line input over SSH,
not a terminal emulator: programs requiring a TTY, raw keys, or terminal menus may
need a different workflow. PocketDev detects a limited set of short, visible, unfinished prompts such as `Name: `, `Reply 2: `, `Enter value: ` and `Password: `, and automatically opens Input with keyboard focus. Silent waits such as Bash `read -rsp` without a PTY cannot be detected: use the SSH terminal for them and for programs requiring a TTY. Cancel leaves the command running; stop it with **Stop · Ctrl-C** if it still waits. If a program warns that input may be visible, stop and use a trusted terminal before entering a real secret.

## Input in the SSH terminal

If the connection is lost, the terminal says so and offers **Reconnect**. That opens a new shell in the same folder: a program that ran in the old one is not continued. The earlier output and the unsent line stay, and nothing is sent by itself. For work that has to survive, use tmux.

Up to five terminals can be open. Each workspace tab opens its own, **+** adds another one in the same folder, and the
row at the top switches between them. With several servers, **+** asks for the server; on another one the terminal starts in the home directory. They go on while another page is shown; a dot marks one with something new.

What you type goes straight into the terminal, letter by letter, so that fish can show its suggestions. Tap the terminal
to open the Android keyboard, or PocketDev's own if **More → PocketDev terminal keyboard** is on. A connected hardware
keyboard works without either. The key row has what a phone keyboard lacks, such as **Ctrl-C**, **Tab** and the arrows;
**Alt →** accepts one word of a fish suggestion, **Paste** types the text from the clipboard.

The quiet **Copy** button above the output copies the last command's output, without the prompt or the typed command.
While it runs, Copy takes its output so far, including lines above the visible screen. Spaces and line breaks are kept.
With status **Unknown**, it copies all terminal text instead. If old output has left the terminal history, it copies
what remains. The button is disabled when there is nothing to copy. Copy sends nothing to the server and leaves an
unsent line untouched. Press long on the output to select and copy text as before.

The menu next to **Copy** offers **Last command and output** and the last 5, 10 or 20 lines.
While a command runs, the menu keeps the previous completed command available.

**Use text field** switches to a field in which a whole line is written, corrected or dictated before it is sent; **Type
live** switches back. PocketDev remembers the choice. **Enter ↵** sends only Enter while the field is empty, **Send ↵**
sends the text followed by Enter. An unsent line stays with its terminal. While a command runs, the field is inactive
unless the program seems to wait for a line: after a question, or if it edits lines itself, such as Claude Code. **Type
live** always reaches the running program.

When a program asks for a password, passphrase, token or similar, an empty hidden reply field opens by itself. **Not a secret**
goes back to typing if it was a wrong alarm. For a question that PocketDev does not recognize, type live, or hide the
text field with its eye button. Hidden replies are never saved, are cleared when sent or when their terminal leaves the screen, and never
carry over to the next prompt or session. The remote program decides whether it echoes the reply.

Text with several lines or tabs is sent as pasted text if the program asks for that, as Bash, zsh and fish do at their
prompt. It then arrives unchanged, except for escape characters, and the shell reads it as one input. A program that does
not ask gets the lines as if they were typed, each with Enter if you type live. The **Tab** key still completes.

### Running or ready

Above the output the terminal says **Running** while a command is in the foreground, also a silent one or one that waits
for input, and **Ready** when the shell shows its prompt again. While it is running, **Ctrl-C** has the accent color,
unless there is a reply to send; it can be used at any time.

The shell itself reports this. When a terminal opens, PocketDev sets up two hooks in this one shell session, in Bash 4.4 or newer, zsh and
fish. Nothing is installed or changed in files on the server. **Unknown** means that there is no such report: the
terminal is still connecting, the shell is another one, `ps` is missing on the server, or something was typed before the
terminal was set up. Everything else works as usual then. A program such as tmux, SSH or a nested shell counts as one
running command until it ends. **Disconnected** means that the connection has ended.
