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

Up to five terminals can be open. Each workspace tab opens its own, **+** adds another one in the same folder, and the
row at the top switches between them. They go on while another page is shown; a dot marks one with something new.

What you type goes straight into the terminal, letter by letter, so that fish can show its suggestions. Tap the terminal
to open the Android keyboard, or PocketDev's own if **More → PocketDev terminal keyboard** is on. A connected hardware
keyboard works without either. The key row has what a phone keyboard lacks, such as **Ctrl-C**, **Tab** and the arrows;
**Alt →** accepts one word of a fish suggestion, **Paste** types the text from the clipboard.

**Use text field** switches to a field in which a whole line is written, corrected or dictated before it is sent; **Type
live** switches back. PocketDev remembers the choice. **Enter ↵** sends only Enter while the field is empty, **Send ↵**
sends the text followed by Enter. An unsent line stays with its terminal.

When a program asks for a password, passphrase, token or similar, a hidden reply field opens by itself. **Not a secret**
goes back to typing if it was a wrong alarm. For a question that PocketDev does not recognize, use the text field and
its eye button. Hidden replies are never saved, are cleared when sent or when their terminal leaves the screen, and never
carry over to the next prompt or session. The remote program decides whether it echoes the reply.

Text with several lines or tabs is sent as pasted text if the program asks for that, as Bash, zsh and fish do at their
prompt. It then arrives unchanged, except for escape characters, and the shell reads it as one input. A program that does
not ask gets the lines as if they were typed, each with Enter if you type live. The **Tab** key still completes.

### Running or ready

Above the output the terminal says **Running** while a command is in the foreground, also a silent one or one that waits
for input, and **Ready** when the shell shows its prompt again. While it is running, **Ctrl-C** has the accent color; it
can be used at any time.

The shell itself reports this. When a terminal opens, PocketDev sets up two hooks in this one shell session, in Bash 4.4 or newer, zsh and
fish. Nothing is installed or changed in files on the server. **Unknown** means that there is no such report: the
terminal is still connecting, the shell is another one, `ps` is missing on the server, or something was typed before the
terminal was set up. Everything else works as usual then. A program such as tmux, SSH or a nested shell counts as one
running command until it ends. **Disconnected** means that the connection has ended.

## Device acceptance for #203

1. Run `sleep 20`. Verify **Running** and a highlighted Ctrl-C, then **Ready** and the normal key when it ends. Repeat and
   end it with Ctrl-C.
2. Paste a multi-line loop with a silent command in it. Verify that the state stays **Running** until the loop ends.
3. Run `sudo -k; sudo true`. Verify **Running** and hidden input while it asks. Open and quit `less` or `vim`.
4. Switch between two terminals, one of them running. Turn off the network and verify **Disconnected** once the loss is
   noticed, never **Ready**.
5. With TalkBack on, verify that the status is read out when it changes.

## Device acceptance for #97

Build with `./gradlew testDebugUnitTest assembleDebug`, retrieve the debug APK
through PocketDev, and install it with the normal Android installer workflow.

1. Run `printf 'Name: ' >&2; IFS= read -r name; printf 'Hello %s\n' "$name"`.
   Confirm the prompt opens Input automatically. `Grüße` → Send must print
   `Hello Grüße` and complete successfully.
2. Run `for n in 1 2; do printf 'Reply %s: ' "$n" >&2; IFS= read -r reply; printf '<%s>\n' "$reply"; done`.
   Send a normal reply, then an empty reply. Verify two distinct replies and exit 0.
3. Run a read command, type a disposable value with Hide input selected, then Cancel.
   Confirm nothing is sent, the command stays running, and a new detected prompt can reopen the dialog.
4. Wait for Input to open during one project's read command, switch projects and verify the
   dialog closes. Run another read command in the second project and verify each
   reply reaches only its own project. Stop a waiting command and start a new one;
   an earlier input dialog must not send to the new command.
5. Repeat a reply after app switching/screen off. Verify Stop/Ctrl-C still terminates
   a waiting read command and another command can run immediately.
6. Run `sudo -k; sudo sh -c 'echo ok'`, answer its automatic password dialog, and
   confirm the password is absent from visible output. Cancel a second sudo prompt
   and verify cancellation still works.

Do not use real secrets for tests that intentionally echo their input.

## Device acceptance for #144

1. Run `printf 'Name: ' >&2; IFS= read -r name; printf 'Hello %s\n' "$name"`. Verify the Input dialog opens automatically, displays `Name:`, focuses the input field, and the reply completes the same command.
2. Run `for n in 1 2; do printf 'Reply %s: ' "$n" >&2; IFS= read -r reply; printf '<%s>\n' "$reply"; done`. Verify the second prompt opens again after the first reply, and normal output does not close the dialog while typing.
3. Run `printf 'Password: ' >&2; IFS= read -r secret; printf 'received\n'`. Verify hidden input is the default and no entered secret appears in diagnostics or history.
4. Verify cancellation sends nothing, a stopped command cannot accept stale input, switching project dismisses the dialog, and sudo prompts continue to work. For an unrecognized prompt, use the SSH terminal.

## Device acceptance for #153

Run `printf "API key: " >&2; IFS= read -r value` with a disposable value. Check masking, cancel and send. Test keytool only with a temporary test keystore and synthetic password. Check both prompts, including confirmation without a newline. Verify that history and diagnostics contain no reply.
