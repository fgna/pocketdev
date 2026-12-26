package de.fgna.pocketdev.ssh

object GitSshAgent {
    private const val ENSURE_AGENT = "__POCKETDEV_ENSURE_AGENT__"
    private const val FIND_KEY = "__POCKETDEV_FIND_KEY__"

    private fun shell(template: String): String = template.replace('@', '$')

    private val ensureAgent = shell(
        """
        mkdir -p "@HOME/.cache/pocketdev"
        POCKETDEV_AGENT_SOCK="@HOME/.cache/pocketdev/ssh-agent.sock"
        SSH_AUTH_SOCK="@POCKETDEV_AGENT_SOCK" ssh-add -l >/dev/null 2>&1
        POCKETDEV_AGENT_STATUS=@?
        if [ "@POCKETDEV_AGENT_STATUS" -eq 2 ]; then
          # Tabs start in parallel. Only the lock holder may replace the socket, and only after checking again.
          # Everyone else is done as soon as an agent answers. The lock is a link that names the process of its holder.
          POCKETDEV_AGENT_LOCK="@POCKETDEV_AGENT_SOCK.holder"
          POCKETDEV_AGENT_WAIT=0
          while [ "@POCKETDEV_AGENT_WAIT" -lt 40 ]; do
            if ln -s "@@" "@POCKETDEV_AGENT_LOCK" 2>/dev/null; then
              SSH_AUTH_SOCK="@POCKETDEV_AGENT_SOCK" ssh-add -l >/dev/null 2>&1
              if [ "@?" -eq 2 ]; then
                rm -f "@POCKETDEV_AGENT_SOCK"
                ssh-agent -a "@POCKETDEV_AGENT_SOCK" >/dev/null
              fi
              rm -f "@POCKETDEV_AGENT_LOCK"
              break
            fi
            sleep 1
            SSH_AUTH_SOCK="@POCKETDEV_AGENT_SOCK" ssh-add -l >/dev/null 2>&1
            if [ "@?" -ne 2 ]; then break; fi
            POCKETDEV_AGENT_WAIT=@((POCKETDEV_AGENT_WAIT + 1))
            # Left behind by an interrupted start; its number may belong to another process by now, hence the limit.
            # The pause keeps tabs from removing each other's new lock.
            POCKETDEV_AGENT_HOLDER="@(readlink "@POCKETDEV_AGENT_LOCK" 2>/dev/null)"
            if [ -n "@POCKETDEV_AGENT_HOLDER" ] &&
              { ! kill -0 "@POCKETDEV_AGENT_HOLDER" 2>/dev/null || [ "@POCKETDEV_AGENT_WAIT" -eq 30 ]; }; then
              rm -f "@POCKETDEV_AGENT_LOCK"; sleep 1
            fi
          done
        fi
        export SSH_AUTH_SOCK="@POCKETDEV_AGENT_SOCK"
        """.trimIndent(),
    )

    internal val findKey = shell(
        """
        POCKETDEV_KEY=""
        for candidate in "@HOME/.ssh/id_ed25519" "@HOME/.ssh/id_rsa" "@HOME/.ssh/id_ecdsa"; do
          if [ -f "@candidate" ]; then
            POCKETDEV_KEY="@candidate"
            break
          fi
        done
        """.trimIndent(),
    )

    fun wrap(command: String): String = "$ensureAgent\n$command"

    fun statusCommand(): String = shell(
        """
        __POCKETDEV_ENSURE_AGENT__
        if ssh-add -l >/dev/null 2>&1; then
          printf 'POCKETDEV_GIT_KEY_READY\n'
        else
          POCKETDEV_KEY_STATUS=@?
          __POCKETDEV_FIND_KEY__
          # A key without a passphrase needs no question. Without a terminal, ssh-add gives up on a protected one.
          if [ "@POCKETDEV_KEY_STATUS" -eq 1 ] && [ -n "@POCKETDEV_KEY" ] &&
            env -u DISPLAY -u SSH_ASKPASS SSH_ASKPASS_REQUIRE=never ssh-add "@POCKETDEV_KEY" </dev/null >/dev/null 2>&1; then
            printf 'POCKETDEV_GIT_KEY_READY\n'
          elif [ "@POCKETDEV_KEY_STATUS" -eq 1 ]; then
            printf 'POCKETDEV_GIT_KEY_LOCKED\n'
          else
            printf 'POCKETDEV_GIT_KEY_ERROR\n'
          fi
        fi
        """.trimIndent(),
    ).replace(FIND_KEY, findKey).replace(ENSURE_AGENT, ensureAgent)

    fun unlockCommand(): String = shell(
        """
        __POCKETDEV_ENSURE_AGENT__
        __POCKETDEV_FIND_KEY__
        if [ -z "@POCKETDEV_KEY" ]; then
          printf 'PocketDev: no SSH private key found in ~/.ssh\n' >&2
          exit 20
        fi

        IFS= read -r POCKETDEV_KEY_PASSPHRASE
        POCKETDEV_ASKPASS_DIR="@(mktemp -d)" || exit 21
        POCKETDEV_ASKPASS="@POCKETDEV_ASKPASS_DIR/ask"
        trap 'rm -rf "@POCKETDEV_ASKPASS_DIR"; unset POCKETDEV_KEY_PASSPHRASE' EXIT HUP INT TERM
        cat >"@POCKETDEV_ASKPASS" <<'POCKETDEV_ASKPASS_EOF'
#!/bin/sh
# ssh-add repeats the question for as long as it receives a wrong answer.
[ ! -e "@0.used" ] || exit 1
: >"@0.used"
printf '%s\n' "@POCKETDEV_GIT_KEY_PASSPHRASE"
POCKETDEV_ASKPASS_EOF
        chmod 700 "@POCKETDEV_ASKPASS"
        DISPLAY=:0 SSH_ASKPASS_REQUIRE=force SSH_ASKPASS="@POCKETDEV_ASKPASS" \
          POCKETDEV_GIT_KEY_PASSPHRASE="@POCKETDEV_KEY_PASSPHRASE" \
          ssh-add "@POCKETDEV_KEY" </dev/null
        POCKETDEV_ADD_STATUS=@?
        unset POCKETDEV_KEY_PASSPHRASE
        if [ "@POCKETDEV_ADD_STATUS" -eq 0 ]; then
          printf 'POCKETDEV_GIT_KEY_READY\n'
        fi
        exit "@POCKETDEV_ADD_STATUS"
        """.trimIndent(),
    ).replace(FIND_KEY, findKey).replace(ENSURE_AGENT, ensureAgent)
}
