# Web Preview

Open a project in Workspace and tap **Web Preview**. Enter the absolute path of the website's document root on that project's server, for example `/srv/weather-app/dist`, then tap **Start preview**. Choose a directory containing only publishable website files; PocketDev never chooses the repository root for you. Python 3 must be available on the server.

For an Android app, the button only appears if a web page or a server update is set under **More → Projects**: an app alone has no website to show.

When the server and SSH forward are ready, Workspace shows a clickable `http://127.0.0.1:…` address. Tap it to open the external Android browser. File changes appear on reload. Return to Workspace and tap **Stop preview**, or use the preview notification's Stop action.

For an already running development server, select its **Web Preview · http://localhost:…** entry below Workspace command output and confirm **Start preview**. Only HTTP URLs for `localhost`, `127.0.0.1`, or `[::1]`, with ports 1–65535 (default 80), are accepted. Paths, encoded queries and fragments are preserved. Output never starts a forward automatically. Stop closes only the forward and leaves that independent server running. Redirects or absolute links to other origins are not rewritten.

One preview can run at a time. Its project name and Stop action remain visible when switching projects. It uses that project's saved SSH profile, credentials and pinned host fingerprint, independently of command, terminal and transfer connections. Both listeners bind to loopback and let the operating system allocate an available port. No public deployment, firewall changes, browser embedded in PocketDev, or Nightshift installation is involved.

The temporary static server serves regular files and `index.html` without directory listings. It rejects dotfiles, traversal, symlinks, common private-key extensions and SSH private-key filenames. This is not a content scanner: select a publishable document root, rather than a folder containing other confidential files. The directory is opened once and files are opened relative to its descriptor without following symlinks, including during concurrent filesystem changes.

A foreground notification protects the preview during ordinary browser/app switching. Stop, removal of PocketDev's task, service termination and detected connection failure close owned resources. The Python process is controlled through its own SSH channel, without killing by port or PID. If immediate remote cleanup cannot complete after a lost connection or process death, it exits after at most one hour. Force-stop, reboot and Android process termination do not preserve a preview. Restart it from Workspace after an interruption.

<!-- not on the website -->

## Engineering verification

The issue-scoped JVM tests exercise real HTTP through a disposable OpenSSH server, IPv4/IPv6 localhost URLs, occupied ports, confinement, pinned-host/profile isolation, cancellation, failure cleanup and actual Python expiry. Robolectric covers explicit directory/URL selection, external-browser dispatch, foreground ownership, Activity switching, task removal, service destruction and Android's service timeout.

The focused terminal regression `SshdIntegrationTest.ptyRunsInteractiveProgramAndCloses` fails with `Broken transport; encountered EOF` in this environment, including on an untouched snapshot of commit `909b9a4`. Resolving that existing regression or its test-environment cause remains engineering work; no test was weakened or skipped. Physical Android browser switching and foreground-service enforcement have not been verified on a device; device instrumentation remains engineering work. The complete repository gates remain with Nightshift.
