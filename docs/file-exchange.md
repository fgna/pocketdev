# File Exchange

Open **More → Files**. File Exchange uses its own SSH server and folders, independently of the open project. Each side shows its current folder above its files, and the fixed footer offers both transfer directions. To go to another server folder, edit **Change folder** and tap **Open path**. Tap folders to open them, or **Up** to return; phone navigation stays inside the folder granted through Android.

Select individual files or **Select all**, then **Phone → Server** to upload or **Server → Phone** to download. **Choose files to upload** accepts several files from Android's picker without changing the saved phone folder. Android **Share → PocketDev** and dropping files onto **Drop files here to upload** also prepare a batch. Review the files and the server folder below them, then **Upload prepared files**, or discard the batch. Shared files are copied while their temporary read permission is held. Folders and text/link drops are not transferred.

For outgoing transfers to another app, download server files into the phone folder first. Long-press a phone file to start an Android drag; when that file is selected, all selected phone files travel together. **Share selected** offers the Android share sheet as an alternative. Cross-app drag requires a source and receiver that support Android URI drag-and-drop, usually with both apps visible in split-screen. Some apps accept only one file or particular file types; picker and share remain available when drag is unavailable. No broad storage permission is needed.

Existing files are kept; another copy gets a name such as `notes (1).txt`. A download cannot replace a phone folder. Files use temporary `.part` names until complete where the destination supports renaming; other Android providers save directly and remove failed writes. If an operation fails or is cancelled, completed files stay and **Retry remaining files** retries the rest. Cancellation waits for the current I/O to return. Errors identify inaccessible folders or incomplete files that could not be removed. After a lost connection, refresh the server folder and remove any abandoned `.pocketdev-….part` file before retrying. Transfers do not promise survival across force-stop or process death.

## Downloads from the Workspace

After a successful `ls` in the Workspace, its files can be chosen and downloaded. This also works with options and one folder, such as `ls -la build/outputs` or `ls ~/exports`, and if the `ls` is the last of several commands. Hidden files are offered if the options show them. PocketDev reads the folder itself over SFTP and never takes names from the output. Pipes, patterns, variables, several folders and recursive listings offer no download.

<!-- not on the website -->

## Android acceptance walkthrough

This short author walkthrough complements the automated provider, SSH, Compose and native drag-boundary tests; it covers Android/app compatibility those tests cannot reproduce.

1. Open Files with a trusted test SSH server and grant a dedicated phone folder. Open a child folder on each side and go Up. Confirm the folder shown on each side tracks navigation and both direction buttons stay visible at a narrow width and with large text/TalkBack.
2. Select two phone files, upload, then select two different server files and download. Confirm contents, progress, completion and selection clearing in both directions. Repeat a name and confirm both copies survive; cancel a large batch and retry the remaining files.
3. Use **Choose files to upload** for a batch outside the phone folder, then repeat with another app's **Share → PocketDev**. Confirm review precedes upload, the displayed server receives the complete batch, and discard sends nothing.
4. In split-screen with a URI-capable file app, drag one file and a batch onto the upload target. Confirm hover feedback, review, upload and source access after the drag ends. Drop text or a link and confirm no transfer starts; a busy target must reject a new drop.
5. Download files, then drag a phone file to a compatible receiving app. Select several phone files and long-press a selected one to drag the batch; verify received contents. Repeat with **Share selected**. Also try a receiver without file-drop support: no transfer should be claimed, and Share/picker must still work.
6. Deny/revoke folder access or simulate insufficient space, then transfer. Confirm an actionable error, preservation of existing files, cleanup or explicit identification of incomplete files, and recovery after choosing an accessible folder/freeing space. Check API 26 and a current Android version; record the source/receiver apps used for drag compatibility.
