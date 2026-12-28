# Files between phone and server

Open **More → Files**. This page is independent of projects: its server and transfer folders are separate from a project's working directory. It uses the same saved SSH profile and pinned host key.

## Choose both folders

1. Under **Server**, choose the intended server. Enter its **Transfer directory** and tap **Save path**. Check the resolved path shown below the field and the account above it.
2. Under **Phone**, tap **Choose folder** and select a dedicated transfer folder through Android's folder picker. Grant read and write access. PocketDev persists this permission; it does not need broad storage permission.
3. Tap **Refresh** to reload both lists. A server folder is remembered per server. Changing the project does not change these folders.

## Download or upload

Select files in the server list and use **Server → Phone** to copy them to the phone folder. Select files in the phone list and use **Phone → Server** for the opposite direction. Watch the progress bar and result message. Wait for success before opening or sharing the destination file. Directories are displayed but are not recursive transfer selections.

Make sure a destination file with the same name can be replaced before transferring. For APK installation, prefer [Get APK](get-apk.md): its verified download and Android installer flow are separate from ordinary file transfer.

## Delete and recover from errors

Review the names before using a delete control. **Delete selected** asks for confirmation; deleting does not move a file to a recycle bin. A transfer or deletion error appears on the page. Fix the connection, directory access or storage problem before trying again.

If Android no longer grants access to the saved phone folder, choose it again and grant read/write permission. See [troubleshooting](troubleshooting.md#files-cannot-open-the-phone-folder). Long transfers use foreground protection, but force-stop or process death is not a guaranteed resumable transfer.
