# Owner checks

Some things only a person can check, for example on the phone. PocketDev goes through them one by one: open **⋮ → Owner checks** in a project.

## Where they come from

From open GitHub issues whose title starts with `Acceptance:` or with a tag such as `[MVP Acceptance]`. Every unticked line is a check:

```markdown
### From #178
- [ ] **Pull main:** tap it in a subfolder. The project folder opens and `main` is up to date.
- [ ] **Totals:** the sums are right. Covered by check `unit`.
```

[Nightshift](nightshift.md) uses this too: what only you can do after one of its merges is in `Acceptance: steps left for you`.

`gh` has to be signed in on the server. Forgejo is not supported.

## Which version

The top line names what you are testing: the app on this phone if it was built with **Get APK**, otherwise the commit in the project folder on the server.

Not offered are

- checks of a pull request that is merged, but not in this version yet,
- checks that say `Covered by check` with the id of a [check before merge](checks-before-merge.md), if that check passed on exactly the files of this version.

## Going through

Answer **Passed**, **Failed** or **Skip**, with a note if you like. Answers stay on the phone until you save them, so you can stop and continue later. When you install another version, save or discard the earlier answers first.

**Review results** shows the comment for the issue, with the version, all answers and the time you needed. You can edit it. Only **Post comment** writes to GitHub: it adds the comment and ticks what passed. Failed and skipped checks stay open. If a check you passed was changed on GitHub meanwhile, nothing is saved.

For a failed check, **Draft issue** prepares a new issue that links to the acceptance issue. It holds the check and your note, but no output or logs. You send it yourself in the browser.
