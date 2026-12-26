# Checks before merge

PocketDev can check a branch or pull request on your server before it is merged. Open **⋮ → Checks before merge** in a project, or **Checks** or **Check branch** in the overview.

What is checked is the state that a merge would create: the branch combined with the current target branch, in a fresh copy below `~/.cache/pocketdev/checks`. Your project folder, its branches and local edits stay as they are. Untracked files such as `.env` or `local.properties` are not copied, so checks need made-up test data. Only the path of the Android SDK is passed on.

## Rules in the repository

Add `.pocketdev/checks.json` to the target branch:

```json
{
  "version": 1,
  "setup": "npm ci",
  "lowRisk": ["docs/**", "*.md"],
  "risky": ["package-lock.json", "db/**"],
  "checks": [
    {"id": "unit", "name": "Unit tests", "command": "npm test", "required": true},
    {"id": "types", "name": "Types", "command": "npm run typecheck", "quick": true},
    {"id": "browser", "name": "Browser tests", "command": "npx playwright test", "paths": ["web/**"]}
  ]
}
```

- `setup` runs once in the fresh copy.
- `required` checks cannot be left out.
- `paths` limits a check to changes of these files. `quick` adds it to the short selection.
- A change of only `lowRisk` files needs no check. A change of a `risky` file needs every check, and so does a change of the rules themselves.
- `*` stays within a folder, `**` crosses folders, and a pattern without `/` fits in any folder.

The rules always come from the target branch, so a branch cannot loosen its own. Only if the target branch has none yet, those of the branch are used. Misspelled entries are reported, not ignored. Without rules, the project's **Test** and **Build** have to pass.

Commands start at the top of the repository, with `CI=true` and without input. `sudo` works only without a password.

## Choosing

PocketDev recommends **Skip**, **Quick**, **Targeted** or **Full** and says why. You can choose optional checks yourself; required ones stay selected. A check that failed on a revision has to pass on it before anything else counts.

The result records the exact commits, what ran and how it ended, what was skipped and why. A skipped check never counts as passed. A result counts only for the same commits and rules. When you run checks again, one that passed is reused only if commits, command and tools are the same.

If a check fails, its copy stays on the server for a day, for example to look at a Playwright report.

## Merging

A branch without a pull request gets one with **Create pull request**, once its checks have passed. Its title is that of the first commit.

For a pull request on GitHub, **Merge into …** becomes available when nothing stands against it:

- the checks belong to exactly these commits and rules, all required ones passed and none failed,
- the pull request is no draft, a required review is there, and GitHub's own checks and branch protection allow it.

Otherwise the reason is shown. Before merging, PocketDev looks at both branches again and tells GitHub which commit it may merge. Protections are never bypassed. The merge uses `gh` with your account and the usual merge method of the repository.

Afterwards the entry moves to **Merged** and says whether the merged files are the checked ones. For an Android project, continue with **Get APK**; installing still needs your confirmation. PocketDev starts no deployment by itself.

## Limits

- Pull request numbers and titles need the GitHub command line tool (`gh`), signed in on the server. Without it, and on Forgejo, branches are listed.
- Pull requests from forks are not offered, because their code would run with your account.
- Submodules are not fetched. Do that in `setup` if a check needs them.
- A server that a check starts needs a free port, also while your own copy is running.
