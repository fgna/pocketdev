package de.fgna.pocketdev.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LsCommandTest {
    private fun path(command: String) = LsCommand.parse(command)?.path("/work", "/home/dev")

    @Test fun theListedFolderIsRecognized() {
        for ((command, folder) in listOf(
            "ls" to "/work", " ls -lah \n" to "/work", "ls --color=auto -1 --" to "/work",
            "ls build/outputs" to "/work/build/outputs", "ls -l /srv/files" to "/srv/files", "ls .. -t" to "/work/..",
            "ls ~" to "/home/dev", "ls ~/" to "/home/dev", "ls -l ~/.local/share/" to "/home/dev/.local/share/", "ls '~'" to "/work/~", "ls ~/\"my files\"" to "/home/dev/my files", "ls --sort=time out" to "/work/out",
            "ls 'my files'" to "/work/my files", "ls \"my files\"/a" to "/work/my files/a", "ls my\\ files" to "/work/my files", "ls -- -x" to "/work/-x",
            "gh secret list --repo example/app\nls -l ~/keys/" to "/home/dev/keys/",
            "cd build && ls -l" to "/work", "echo a#b; if true; then exit_code=0; fi; ls out" to "/work/out", "echo \"\$HOME\" | wc -c; ls out" to "/work/out",
        )) assertEquals(command, folder, path(command))
    }

    @Test fun hiddenFilesAreOnlyOfferedIfTheyWereListed() {
        fun hidden(command: String) = LsCommand.parse(command)!!.hidden
        assertEquals(listOf(true, true, true, true), listOf("ls -la", "ls -A x", "ls --all", "ls -f").map(::hidden))
        assertEquals(listOf(false, false, false), listOf("ls", "ls -l .config", "ls --author").map(::hidden))
    }

    @Test fun whatIsNotCertainOffersNothing() {
        for (command in listOf(
            "", "pwd", "ls; pwd", "lsblk", "'ls'x", "sudo ls", "ls | head", "ls *.apk", "ls a?", "ls {a,b}", "ls [ab]", "ls \$HOME", "ls \"\$HOME\"", "ls `pwd`",
            "ls a b", "ls ''", "ls -R", "ls -d x", "ls -I x", "ls --recursive", "ls --ignore=x", "ls -B", "ls ~other", "ls ~\"/x\"", "ls --sort time", "ls --time-style iso", "ls > list", "ls 2>/dev/null", "ls &",
            "(cd x; ls)", "echo a |\nls", "echo \\\nls", "cat <<E\nls", "echo 'a\nls", "true || ls", "ls 'a\\b'", "ls a\\n", "ls # all",
            "echo ok # ; ls private", "# note && x\nls", "echo \"\$(echo \"; ls x\")\"", "[ -e x ] || exit 0; ls x", "exec true\nls", "echo a |&\nls",
        )) assertNull(command, LsCommand.parse(command))
    }
}
