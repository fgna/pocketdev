# Owner checks

Tests verify, the owner validates: is a big new feature what you wanted? PocketDev asks this after the feature is finished. Open **⋮ → Owner checks** in a project.

## Where the questions come from

From finished work only: completed issues and merged pull requests of people who can write to the repository. Their description has a section with this name and one question:

```markdown
## Owner question

- [ ] **Search:** do you find a project faster than before?
```

- Only the first question of the section counts. A ticked one is answered and not asked again.
- Open issues are work and never ask anything here. No issue is created or reopened to keep a question.
- A question is about the intended use. Installing, testing, a release or setting up an account does not belong here. What blocks the work belongs into its open issue.
- What only you can do after a merge of [Nightshift](nightshift.md), such as registering an app, is on the Nightshift page.

Older issues with a title such as `Acceptance: …` are not read any more. The only exception are the five questions in #171 of PocketDev itself, which stay until they are answered.

`gh` has to be signed in on the server. Forgejo is not supported.

## Which version

The top line names what you are testing: the app on this phone if it was built with **Get APK**, otherwise the commit in the project folder on the server.

Not offered are

- questions of a pull request that is merged, but not in this version yet,
- checks that say `Covered by check` with the id of a [check before merge](checks-before-merge.md), if that check passed on exactly the files of this version.

## Going through

Answer **Passed**, **Failed** or **Skip**, with a note if you like. Answers stay on the phone until you save them, so you can stop and continue later. When you install another version, save or discard the earlier answers first.

**Review results** shows the comment for the finished issue or pull request, with the version, all answers and the time you needed. You can edit it. Only **Post comment** writes to GitHub: it adds the comment and ticks what passed. Failed and skipped questions stay open for a later version, but the issue itself stays closed. If a check you passed was changed on GitHub meanwhile, nothing is saved.

For a failed check, **Draft issue** prepares a normal new issue that links to the question. It holds the question, your note and an acceptance criterion, but no output or logs. You send it yourself in the browser.
