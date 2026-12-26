# Servers

**Servers** are the machines PocketDev reaches over SSH.

Open **More → Servers** to add, check, edit or remove servers. Each one has its own sign-in data and its own confirmed host key. The server of an existing installation is kept and stays responsible for all existing projects.

- Every project belongs to one server, which can be changed in the project settings. With only one server, **Add server** is there instead. Commands, Get APK, terminal, Git key and branch always use that server, whichever tab is open.
- **Use for new projects and without a project** only sets the default. Switching it does not affect existing projects or running work.
- **Create new key** sets up the sign-in with an SSH key without copying one: PocketDev creates an Ed25519 key on the phone, adds its public part to `~/.ssh/authorized_keys` through the current sign-in and switches to it once signing in with it works. The private part is stored encrypted and never leaves the phone. Your password and earlier keys keep working until you remove them on the server; the entries of PocketDev are named `PocketDev` with the date.
- **Files** has its own server choice and remembers a folder for each server.
- An SSH tunnel stays on the server it was started for.
- Once PocketDev has connected to a server, the software of its SSH server and the agreed algorithms are shown there. The versions of the SSH client and the cryptography library are in **More → About PocketDev**. **Copy versions** contains no host names or accounts.
- A server that is still used by projects cannot be removed. Move or delete these first.
- Moving a project to another server, or changing the address or user of a server, resets the remembered folder, branch and downloaded APK.
