"""Temporary proof for #210: breaks PocketDev in one place."""
import sys
M = "app/src/main/java/de/fgna/pocketdev/"
P, C = M + "data/SshProfileRepository.kt", M + "transfer/SshFileTransferClient.kt"
BREAKS = {
    "update-server": (P, 'prefs.getString("hostKeySha256", null) ?: return null', '""'),
    "update-secret": (P, 'const val SECRET_KEY = "ssh-auth-secret"', 'const val SECRET_KEY = "ssh-auth-new"'),
    "setup": (P, "secretStore.put(secretKey(profile.id), secret)", "secretStore.put(secretKey(profile.id), secret.reversed())"),
    "apk": (M + "artifact/ApkInstaller.kt", "session.commit(pendingIntent.intentSender)", "pendingIntent.toString()"),
    "background-note": (M + "CommandKeepAliveService.kt", "context.startForegroundService(intent)", "intent.toString()"),
    "background-end": (M + "CommandKeepAliveService.kt", "if (SshjCommandExecutor.activeUserCommandCount() == 0 && TransferActivityRegistry.activeCount() == 0 && PtyActivityRegistry.activeCount() == 0) {", "if (SshjCommandExecutor.activeUserCommandCount() < 0) {"),
    "stop": (M + "ssh/SshCommandExecutor.kt", "            for ((signal, graceMs) in STOP_SIGNALS) {\n", "            for ((signal, graceMs) in STOP_SIGNALS.take(0)) {\n"),
    "stop-again": (M + "ssh/DetachedCommand.kt", "private fun stopScript() = sh(STOP, job)", "private fun stopScript() = sh(\"true\", STOP, job)"),
    "files-up": (C, 'sftp.put(file.absolutePath, "$path/$name")', 'sftp.toString()'),
    "files-down": (C, 'sftp.get("$path/$name", target.absolutePath)', 'sftp.get("$path/$name", target.absolutePath); java.io.RandomAccessFile(target, "rw").use { it.setLength(it.length() / 2) }'),
}
for name in sys.argv[1:]:
    path, old, new = BREAKS[name]
    text = open(path).read()
    assert text.count(old) == 1, (name, text.count(old))
    open(path, "w").write(text.replace(old, new))
