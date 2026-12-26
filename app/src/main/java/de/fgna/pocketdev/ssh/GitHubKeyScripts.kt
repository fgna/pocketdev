package de.fgna.pocketdev.ssh

/** The SSH key with which a server signs in to GitHub. The private key never leaves the server. */
internal object GitHubKeyScripts {
    /** From https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/githubs-ssh-key-fingerprints */
    const val HOST_KEY = "github.com ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl"

    private const val SIGN_IN = "POCKETDEV_GITHUB:"
    private const val KEY = "POCKETDEV_PUBLIC_KEY:"
    private const val AGENT = "POCKETDEV_AGENT:"

    private fun shell(template: String) = template.trimIndent().replace('@', '$')

    /** Signs in like Git does, so that a key of its own in ~/.ssh/config counts too. It changes nothing except loading a key without a passphrase. */
    val check: String = GitSshAgent.statusCommand() + "\n" + GitSshAgent.findKey + "\n" + shell(
        """
        if [ -n "@POCKETDEV_KEY" ]; then
          if ssh-add -l >/dev/null 2>&1; then echo ${AGENT}loaded; else echo ${AGENT}empty; fi
          printf '$KEY%s\n' "@(cat "@POCKETDEV_KEY.pub" 2>/dev/null || ssh-add -L 2>/dev/null | head -n 1)"
        fi
        LC_ALL=C ssh -T -o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=15 git__AT__github.com </dev/null 2>&1 | sed 's/^/$SIGN_IN/'
        """,
    ).replace("__AT__", "@")

    /** Accepts exactly the key that GitHub publishes. A different one, already known, stays and keeps failing. */
    val trustGitHub: String = shell(
        """
        umask 077
        mkdir -p "@HOME/.ssh" || exit 24
        POCKETDEV_HOSTS="@HOME/.ssh/known_hosts"
        if ! ssh-keygen -F github.com -f "@POCKETDEV_HOSTS" >/dev/null 2>&1; then
          if [ -s "@POCKETDEV_HOSTS" ] && [ -n "@(tail -c 1 "@POCKETDEV_HOSTS")" ]; then echo >>"@POCKETDEV_HOSTS"; fi
          printf '%s\n' '$HOST_KEY' >>"@POCKETDEV_HOSTS" || exit 24
        fi
        """,
    )

    /** Reads the passphrase from stdin; an empty line means none. An existing key is never touched. */
    val create: String = GitSshAgent.findKey + "\n" + shell(
        """
        IFS= read -r POCKETDEV_NEW_PASSPHRASE
        if [ -z "@POCKETDEV_KEY" ]; then
          umask 077
          mkdir -p "@HOME/.ssh" || exit 24
          POCKETDEV_KEY="@HOME/.ssh/id_ed25519"
          if [ -z "@POCKETDEV_NEW_PASSPHRASE" ]; then
            ssh-keygen -q -t ed25519 -N '' -f "@POCKETDEV_KEY" </dev/null || exit 25
          else
            POCKETDEV_ASK="@(mktemp -d)" || exit 21
            trap 'rm -rf "@POCKETDEV_ASK"' EXIT HUP INT TERM
            # The passphrase goes through the environment of ssh-keygen, because everybody on the server can read its arguments.
            printf '%s\n' '#!/bin/sh' 'printf "%s\n" "@POCKETDEV_KEY_ANSWER"' >"@POCKETDEV_ASK/ask"
            chmod 700 "@POCKETDEV_ASK/ask"
            DISPLAY=:0 SSH_ASKPASS_REQUIRE=force SSH_ASKPASS="@POCKETDEV_ASK/ask" POCKETDEV_KEY_ANSWER="@POCKETDEV_NEW_PASSPHRASE" \
              ssh-keygen -q -t ed25519 -f "@POCKETDEV_KEY" </dev/null >/dev/null || exit 25
            printf '%s\n' "@POCKETDEV_NEW_PASSPHRASE" | (
        __UNLOCK__
            )
          fi
        fi
        unset POCKETDEV_NEW_PASSPHRASE
        """,
    ).replace("__UNLOCK__", GitSshAgent.unlockCommand())

    data class Report(val step: GitHubStep, val account: String? = null, val publicKey: String? = null, val problem: String? = null)

    fun parse(output: String): Report {
        fun values(marker: String) = output.lines().filter { it.startsWith(marker) }.map { it.removePrefix(marker).trim() }
        val answer = values(SIGN_IN)
        val key = values(KEY).firstOrNull()?.ifEmpty { null }
        val account = answer.firstNotNullOfOrNull { Regex("""^Hi (\S+?)(/\S+)?! You've successfully authenticated""").find(it)?.groupValues?.get(1) }
        fun said(text: String) = answer.any { text in it }
        return when {
            account != null -> Report(GitHubStep.READY, account, key)
            said("REMOTE HOST IDENTIFICATION HAS CHANGED") ->
                Report(GitHubStep.FAILED, publicKey = key, problem = "This server knows a different host key for github.com. Check ~/.ssh/known_hosts there before you go on.")
            said("Host key verification failed") -> Report(GitHubStep.UNTRUSTED, publicKey = key)
            said("Permission denied") -> when (values(AGENT).firstOrNull()) {
                null -> Report(GitHubStep.NO_KEY)
                "empty" -> Report(GitHubStep.LOCKED, publicKey = key)
                else -> Report(GitHubStep.NOT_ACCEPTED, publicKey = key)
            }
            else -> Report(GitHubStep.FAILED, publicKey = key, problem = answer.lastOrNull { it.isNotEmpty() } ?: "The server did not answer completely.")
        }
    }
}

/** What a server can do with GitHub, or what is missing next. */
enum class GitHubStep { UNKNOWN, CHECKING, NO_KEY, /** The server does not know the host key of GitHub. */ UNTRUSTED, LOCKED, NOT_ACCEPTED, READY, FAILED }
