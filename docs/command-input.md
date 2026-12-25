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

Tap the terminal to open the selected keyboard. Android's system keyboard is the default. Enable **PocketDev terminal
keyboard** under **More → Settings** to use the compact keyboard. Both send live input to the shell, so fish can show
suggestions as you type. Open or close either keyboard to change the available terminal height while keeping the prompt
in view. A connected hardware keyboard works with the on-screen keyboard closed.

A recognizable password, passphrase or token prompt opens a masked reply field. Use **Secret reply** for a prompt the
app did not recognize. The reply is cleared after sending or leaving the terminal. The remote program decides whether
it echoes the reply.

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
