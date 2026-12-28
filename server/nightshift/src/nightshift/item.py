"""One labelled issue or pull request, from the queue to a merge or one reason."""
from __future__ import annotations

import re
import shutil
import textwrap
import time
from dataclasses import dataclass, field, replace
from fnmatch import fnmatch
from pathlib import Path

from nightshift import git as git_mod
from nightshift import proc, prompts
from nightshift.agents import Agent, AgentError, Unavailable, Verdict, parse_verdict
from nightshift.checks import ERROR, FILE, Check, Rules, condensed, failures, parse
from nightshift.config import EFFORTS, PROTECTED, PROVIDERS, SAME, Config, RepoConfig, merges
from nightshift.github import GitHubError, has_label

TRUSTED = ("OWNER", "MEMBER", "COLLABORATOR")
CLOSES = re.compile(r"\b(?:close[sd]?|fix(?:e[sd])?|resolve[sd]?)\s*:?\s+#(\d+)\b", re.I)
MARKER = "<!-- nightshift -->"
QUESTION = "**Nightshift stopped:** Question:"
STEPS = "Acceptance: steps left for you"  # an issue that PocketDev shows under Owner checks
OWNER = re.compile(r"^[\s>*-]*OWNER:[\s*]*(\S.*)$", re.M)
UNFINISHED = "Unfinished: "  # subject of a commit that saves work an interrupted agent left behind
WARNING = "\u26a0 "  # a note that belongs on the board, because something was not really tested
REPAIRS = 5  # corrections for failing tests, as long as they change something
REFRESHES = 2  # how often a base branch that moved may be merged in without counting as a correction


def brief(said: str, output: str = "") -> str:
    """For the board: the first failed test of the output, and what an agent said."""
    failed = [line for line in output.splitlines() if failures(line)][:1]
    return "\n".join(textwrap.shorten(proc.redact(text), 400, placeholder=" …") for text in (*failed, said) if text)


class Stop(Exception):
    """The item ends here, with a short code for the report and one reason for the owner."""

    def __init__(self, code: str, reason: str, details: str = "", why: str = ""):
        super().__init__(reason)
        self.code, self.reason, self.details, self.why = code, reason, details, why  # why: for the board, in short


def clean(text: str) -> str:
    """Agent or test text for GitHub: no secrets, mentions, issue links or premature end of a block."""
    text = proc.redact(text).replace("@", "@\u200b").replace("#", "#\u200b")
    return text.replace("<", "&lt;")


def effort_of(*entries: dict) -> str:
    return next((e for e in reversed(EFFORTS) if any(has_label(s, f"effort: {e}") for s in entries)), "")


def protected(paths: list[str], extra: list[str]) -> list[str]:
    def hit(path: str, pattern: str) -> bool:
        pattern = pattern.rstrip("/")
        name = path.rsplit("/", 1)[-1]
        return fnmatch(path, pattern) or path.startswith(pattern + "/") or ("/" not in pattern and (
            fnmatch(name, pattern) or f"/{pattern}/" in f"/{path}"))
    return [p for p in paths if any(hit(p, pattern) for pattern in (*PROTECTED, *extra))]


def trusted(record: dict, repo: RepoConfig) -> bool:
    if repo.authors:
        return (record.get("user") or {}).get("login") in repo.authors
    return record.get("author_association") in TRUSTED


@dataclass
class Item:
    slug: str
    entry: dict  # the queue's issue record; pull requests are issues too
    config: Config
    repo: RepoConfig
    gh: object
    git: git_mod.Git
    logs: Path
    echo: object = print
    pick: object = None  # authors of the branch, effort -> (implementer, reviewer)
    learn: object = None
    progress: object = lambda step, item: None  # step, PR and branch writer for the board and history
    authors: object = None  # branch -> providers that wrote on it before
    testing: object = None  # called when the tests start, because no agent is needed for this item then
    alone: object = None  # called when the tests need all of the memory
    pull: dict | None = None
    head: str = ""
    session: tuple = ("", "", "", 0)  # agent, model and session that wrote last, and the tokens Codex counted in it
    reviewed: tuple = ("", "", ())  # base, commit and findings of the last review that found problems
    corrections: int = 0
    objections: int = 0  # corrections for reviews and conflicts, which have the limit of the configuration
    failure: tuple = (set(), 0)  # what failed last, and how many corrections in a row did not change it
    stronger: int = 0  # how often a correction did not help, which calls for a stronger model
    tokens: dict = field(default_factory=dict)  # for each kind of work, None if an agent did not say
    checks: str = ""
    steps: int = 0
    summary: str = ""
    effort: str = ""  # from the label of the task
    writer: str = ""
    model: str = ""  # the last one that wrote
    reviewer: str = ""
    review_model: str = ""  # only when an agent reviews its own work
    env: dict = field(default_factory=dict)
    notes: list[str] = field(default_factory=list)  # what the owner should know although it does not block
    red: dict = field(default_factory=dict)  # (base commit, check) -> whether it fails there
    failed: dict = field(default_factory=dict)  # (commit, check) -> what failed in every run of it
    blocked: str = ""
    preserve: bool = False  # a full disk may prevent committing; keep the worktree in that case

    @property
    def number(self) -> int:
        return self.entry["number"]

    # --- the whole flow ---

    def deliver(self, begun=None) -> None:
        """`begun` waits for a begin() that another thread has started."""
        try:
            (begun or self.begin)()
            self.finish(begun is not None)
        finally:
            self.cleanup()

    def cleanup(self) -> None:
        shutil.rmtree(self.logs / "tmp", ignore_errors=True)
        if not self.preserve:
            self.git.remove()

    def begin(self) -> None:
        """Everything up to the first candidate on GitHub."""
        self.prepare_env()
        self.task, base_name, branch = self.load()
        self.base_name, self.branch = base_name, branch
        base, head = self.git.fetch(base_name, branch)
        authors = {name for name in PROVIDERS if branch.startswith(name + "/")}
        authors |= self.authors(branch) if head else set()
        pair = self.pick(authors, None if head else self.effort)  # what is on a branch needs less
        if not pair:
            raise Stop("scope", "Every configured agent has already worked on this, so none can review it.")
        self.writer, self.reviewer = pair
        if self.reviewer in {self.writer, *authors}:
            self.review_model = getattr(self.config, self.reviewer).review_model
        self.echo(f"  {self.writer} implements, {self.review_name()} reviews")
        if self.pull and not head:
            raise Stop("github", f"The branch {branch} no longer exists.")
        started = bool(head)
        self.plan(base)
        self.git.checkout(self.logs / "tree", head or base)
        conflicts = self.git.merge(base) if head and not self.git.contains(head, base) else []
        self.head = head or base
        if not conflicts:
            self.head = self.git.rev("HEAD")
            self.setup(self.head)
        unfinished = started and self.git.subject(head).startswith(UNFINISHED)
        if conflicts or unfinished or not self.git.changed(base, self.head):
            self.write(prompts.implement(self.task, self.rules.text(), conflicts, started), base, conflicts)
        self.publish(base)

    def finish(self, waited: bool) -> None:
        """Test, review and merge. An item that `waited` takes in first what was merged meanwhile, so that it is tested
        and reviewed only once."""
        task, base, refreshes = self.task, self.base, 0
        if waited and (now := self.git.fetch(self.base_name)[0]) != base:
            base = self.take_in(now)
        while True:
            if self.testing and self.wanted(self.head):
                self.testing()
            if problem := self.test(self.head):
                self.correct(task, base, "tests", "The tests fail", problem)
                continue
            self.failure = set(), 0
            verdict = self.review(task, base)
            if not verdict.approved:
                self.correct(task, base, "review", "The review found problems", "\n".join(
                    f"- {f}" for f in verdict.findings))
                continue
            now, _ = self.git.fetch(self.base_name)
            if now == base:
                break
            refreshes += 1
            if refreshes > REFRESHES:
                raise Stop("conflict", f"{self.base_name} kept changing during the run.")
            base = self.take_in(now)
        self.checks = (f"Passed: {self.tests(self.passed)}. {self.review_name()} approved "
                       f"{self.head[:12]} after {self.corrections} correction(s).")
        self.merge(base)

    def take_in(self, base: str) -> str:
        """Merge the new base branch into the candidate."""
        self.echo(f"  {self.base_name} moved: merging it in and checking again")
        self.git.pristine(self.head)
        self.plan(base)
        if conflicts := self.git.merge(base):
            self.count("conflict", "The branch conflicts with " + self.base_name, ", ".join(conflicts))
            self.write(prompts.implement(self.task, self.rules.text(), conflicts, True), base, conflicts)
        self.head = self.git.rev("HEAD")
        self.publish(base)
        if not self.git.changed(base, self.head):
            raise Stop("no-change", f"Everything it changes is on {self.base_name} already.")
        return base

    def still_open(self) -> None:
        """Someone may have solved it another way meanwhile."""
        try:
            is_open = self.gh.issue(self.slug, self.number)["state"] == "open"
        except GitHubError:
            return  # not worth losing the work
        if not is_open:
            raise Stop("withdrawn", f"#{self.number} was closed during the work.")

    # --- reading the task ---

    def load(self) -> tuple[str, str, str]:
        main = self.gh.repo(self.slug)["default_branch"]
        kind, sources = "Issue", [self.entry]
        if self.entry.get("pull_request"):
            kind, self.pull = "Pull request", self.gh.pull(self.slug, self.number)
            for number in list(dict.fromkeys(CLOSES.findall(self.pull.get("body") or "")))[:3]:
                sources.append(self.gh.issue(self.slug, int(number)))
        else:
            for pull in self.gh.pulls(self.slug):
                if pull["head"]["ref"] == f"nightshift/issue-{self.number}":
                    self.pull = self.gh.pull(self.slug, pull["number"])
                elif self.trusted(pull) and str(self.number) in CLOSES.findall(pull.get("body") or ""):
                    raise Stop("scope", f"PR #{pull['number']} already covers this issue. Label that PR instead.")
        for source in sources:
            self.require_trust(source)
        self.effort = effort_of(*sources)
        branch = f"nightshift/issue-{self.number}"
        if self.pull:
            if ((self.pull["head"].get("repo") or {}).get("full_name") or "").lower() != self.slug.lower():
                raise Stop("scope", "The pull request comes from a fork.")
            if self.pull["base"]["ref"] != main:
                raise Stop("scope", f"The pull request targets {self.pull['base']['ref']}, not {main}.")
            branch = self.pull["head"]["ref"]
        extra = "".join(f"\nIssue #{s['number']}: {s['title']}\n{s.get('body') or ''}\n" for s in sources[1:])
        notes = self.gh.comments(self.slug, self.number)
        if self.pull:
            notes += [r for r in self.gh.reviews(self.slug, self.pull["number"]) if r.get("body")]
            notes += self.gh.review_comments(self.slug, self.pull["number"])
            if self.pull["number"] != self.number:
                notes += self.gh.comments(self.slug, self.pull["number"])
        notes = [n for n in notes if self.trusted(n) and (
            MARKER not in (n.get("body") or "") or QUESTION in n["body"])]
        for note in notes[-15:]:
            where = f" on {note['path']}" if note.get("path") else ""
            extra += f"\nComment by {note['user']['login']}{where}:\n{(note.get('body') or '')[:4000]}\n"
        text = prompts.task_text(kind, self.number, self.entry["title"], self.entry.get("body") or "", extra)
        return text, main, branch

    def trusted(self, record: dict) -> bool:
        return trusted(record, self.repo)

    def require_trust(self, record: dict) -> None:
        if not self.trusted(record):
            raise Stop("scope", f"#{record['number']} was written by {(record.get('user') or {}).get('login')}, "
                                "who is not an allowed author for this repository.")

    # --- agent, tests, review ---

    def prepare_env(self) -> None:
        empty, tmp = self.logs / "no-login", self.logs / "tmp"
        empty.mkdir(exist_ok=True)
        tmp.mkdir(exist_ok=True)
        self.env = proc.child_env(empty, tuple(self.repo.pass_env))
        self.env.update(TMPDIR=str(tmp), JAVA_TOOL_OPTIONS=f'-Djava.io.tmpdir="{tmp}"')

    def log(self, name: str) -> Path:
        self.steps += 1
        return self.logs / f"{self.steps:02d}-{name}.log"

    def review_name(self) -> str:
        name = {SAME: "same model"}.get(self.review_model, self.review_model)
        return f"{self.reviewer} ({name})" if name else self.reviewer

    def agent(self, name: str, model: str = "") -> Agent:
        settings = getattr(self.config, name)
        return Agent(name, replace(settings, model=model or settings.model), self.repo, self.env,
                     self.config.agent_minutes * 60,
                     self.learn)

    def write(self, prompt: str, base: str, conflicts: list[str], again: str = "") -> None:
        """Let the implementer work, then commit. No change is a reason to stop. `again` is the shorter prompt for
        the session that wrote before, which does not have to read the project again."""
        before, name = self.head, self.writer
        self.model = getattr(self.config, name).writes_with(self.effort, self.stronger)
        self.echo(f"  {name} is working" + f" with {self.model}" * bool(self.model))
        self.progress("writing", self)
        try:
            agent, counted = self.agent(name, self.model), self.session[3]
            summary = self.resume(agent, again) if again else None
            if summary is None:
                summary, counted = agent.run(prompt, self.git.tree, write=True, log=self.log(name)), 0
            self.summary = summary
            self.count_tokens("corrections" if self.corrections else "implementation", agent, counted)
            self.session = (name, self.model, agent.session, agent.tokens if name == "codex" else 0)
            self.blocked = f"{WARNING}{name} could not run any command, so it tested nothing itself." * agent.blocked
        except AgentError as exc:
            raise Stop("agent", str(exc)) from None
        except (Unavailable, KeyboardInterrupt, proc.LowSpace) as exc:
            if isinstance(exc, proc.LowSpace):
                self.preserve = True
                self.cleanup()  # release item temporary files before trying to save its code
                self.echo(f"  unfinished work kept in {self.git.tree}")
            if not conflicts:
                self.keep(base)
            raise
        left = [p for p in conflicts if (self.git.tree / p).is_file() and re.search(
            r"^(<{7}|>{7}) ", (self.git.tree / p).read_text(errors="replace"), re.M)]
        if left:
            raise Stop("conflict", "Conflicts remain in " + ", ".join(left))
        self.head = self.git.commit(self.title())
        if self.head == before or not self.git.changed(base, self.head):
            if (question := self.summary.rpartition("QUESTION:")[2].strip()) != self.summary.strip():
                raise Stop("question", f"Question: {clean(' '.join(question.split())[:600])}")
            raise Stop("no-change", f"{name} changed nothing.", self.summary, brief(f"{name}: {self.summary}"))
        if not self.git.contains(self.head, before) or not self.git.contains(self.head, base):
            raise Stop("agent", f"{name} rewrote the branch history.")

    def resume(self, agent: Agent, prompt: str) -> str | None:
        """Continue the session of the same agent and model. None if there is none or it cannot be continued."""
        name, model, session, _ = self.session
        if not session or (name, model) != (self.writer, self.model):
            return None
        try:
            return agent.run(prompt, self.git.tree, write=True, log=self.log(name), resume=session)
        except AgentError as exc:
            self.echo(f"  starting again, the earlier session cannot be continued: {exc}")
            return None

    def count_tokens(self, kind: str, agent: Agent, counted: int | None = 0) -> None:
        before = self.tokens.get(kind, 0)
        self.tokens[kind] = None if None in (before, agent.tokens, counted) else before + max(0, agent.tokens - counted)

    def keep(self, base: str) -> None:
        """Save what an interrupted agent has done so far, for the next attempt."""
        if not self.branch.startswith("nightshift/"):
            return
        try:
            head = self.git.commit(UNFINISHED + self.title())
            if head != self.head and self.git.contains(head, self.head) and not proc.has_secret(self.git.diff(base, head)):
                self.git.push(head, self.branch)
                self.echo("  saved the unfinished work")
        except (git_mod.GitError, OSError) as exc:
            self.preserve = True
            self.echo(f"  could not save the unfinished work: {exc}")

    def count(self, code: str, reason: str, details: str) -> None:
        """Allow one more correction, or stop. The agent works on failing tests until they are green, unless two
        corrections in a row leave the same failure."""
        if code == "tests":
            failed = failures(details) | failures(details, ERROR) or {details}
            same = self.failure[1] + 1 if failed == self.failure[0] else 0
            self.failure = failed, same
            over = same == 2 or self.corrections - self.objections == REPAIRS or not self.config.corrections
            if over and all((self.head, c) in self.failed and self.known(self.head, c) for c in self.wanted(self.head)):
                reason += f", and they fail on {self.base_name} without this change too,"
        else:
            same, over = self.objections, self.objections >= self.config.corrections
            self.objections += not over
        if over:
            raise Stop(code, f"{reason} after {self.corrections} correction(s).", details, brief("", details if code == "tests" else ""))
        self.corrections += 1
        self.stronger = max(self.stronger, same)

    def correct(self, task: str, base: str, code: str, reason: str, problem: str) -> None:
        self.still_open()
        self.count(code, reason, problem)
        self.echo(f"  {reason.lower()}: correction {self.corrections}")
        self.git.pristine(self.head)
        self.setup(self.head)
        try:
            self.write(prompts.correct(task, self.rules.text(), problem), base, [], prompts.correct_again(problem))
        except Stop as stop:
            if stop.code == "no-change":
                raise Stop(code, f"{reason}, and {self.writer} changed nothing in response.",
                           f"{problem}\n\nAnswer:\n{self.summary}",
                           brief(f"{self.writer}: {self.summary}", problem if code == "tests" else "")) from None
            raise
        self.publish(base)

    def shell(self, command: str, name: str) -> proc.Result:
        result = proc.run(["bash", "-c", command], cwd=self.git.tree, env=self.env,
                          timeout=self.config.test_minutes * 60)
        self.log(name).write_text(proc.redact(f"$ {command}\nexit {result.code} timeout {result.timed_out}\n"
                                              f"{result.out}\n{result.err}"))
        return result

    def attempt(self, command: str, name: str, key: tuple = ()) -> str:
        for again in (False, True):
            before = proc.killed_for_memory()
            if not command or (result := self.shell(command, name)).ok:
                return ""
            if proc.killed_for_memory() == before:
                break
            if again:
                raise Stop("memory", f"The server ran out of memory twice during `{command}`. End other builds there first.")
            self.echo("  the server ran out of memory; testing again in a minute")
            if self.alone:
                self.alone()
            time.sleep(60)
        found = failures(result.out + "\n" + result.err) | ({"timed out"} if result.timed_out else set())
        self.failed[key] = found & self.failed.get(key, found)  # once is flaky
        state = "timed out" if result.timed_out else f"ended with exit code {result.code}"
        return f"`{command}` {state}.\n" + proc.redact(condensed(result.out + "\n" + result.err))

    def setup(self, commit: str) -> None:
        if problem := self.attempt(self.rules.setup, "setup"):
            raise Stop("setup", f"`{self.rules.setup}` fails on {commit[:12]}.", problem)

    def plan(self, base: str) -> None:
        """Read the rules of this base commit. Without usable rules the configured command is the only test."""
        self.base, self.rules_problem = base, ""
        self.rules, self.shared = Rules([Check("test", self.repo.test)], self.repo.setup), False
        if text := self.git.read(base, FILE):
            try:
                self.rules, self.shared = parse(text), True
                self.rules.setup = self.rules.setup or self.repo.setup
            except ValueError as exc:
                self.rules_problem = f"{FILE} on {self.base_name} cannot be read ({exc}). Only the usual test ran."

    def wanted(self, commit: str) -> list[Check]:
        return self.rules.fitting(self.git.changed(self.base, commit))

    def own_scripts(self, commit: str) -> list[str]:
        return self.rules.scripts(self.git.changed(self.base, commit)) if self.shared else []

    def tests(self, checks: list[Check]) -> str:
        return ", ".join(f"`{c.command}`" for c in checks) or "no test, because only low-risk files changed"

    def failing(self, commit: str, checks: list[Check], every: bool = False) -> dict[str, str]:
        """Run checks on exactly this commit from a pristine tree until one fails, unless `every` is set.
        Return their problems; the setup has no name."""
        self.git.pristine(commit)
        self.git.restore(self.base, self.own_scripts(commit))  # a change does not decide how it is tested
        problems = {"": self.attempt(self.rules.setup, "setup")}
        for check in checks if not problems[""] else []:
            self.echo(f"  testing {commit[:12]}: {check.name}")
            problems[check.name] = self.attempt(check.command, "test", (commit, check))
            if problems[check.name] and not every:
                break
        self.git.pristine(commit)
        return {name: problem for name, problem in problems.items() if problem}

    def fails_on_base(self, check: Check) -> bool:
        """Whether it fails on the base branch too. A setup that fails there proves nothing."""
        if (self.base, check) not in self.red:
            self.red[self.base, check] = check.name in self.failing(self.base, [check])
        return self.red[self.base, check]

    def new(self, commit: str, check: Check) -> set[str]:
        return self.failed.get((commit, check), set()) - self.failed.get((self.base, check), set())

    def known(self, commit: str, check: Check) -> bool:
        """It fails on the base branch too, and nothing fails only with the change."""
        return self.fails_on_base(check) and not self.new(commit, check)

    def test(self, commit: str) -> str:
        """Return the first problem this change must solve. Ignore baseline failures only if another check passed."""
        self.progress("testing", self)
        self.notes = [note for note in (self.rules_problem, self.blocked) if note]
        todo = checks = self.passed = self.wanted(commit)
        if own := self.own_scripts(commit):
            self.notes.append(f"This changes how the repository is tested ({', '.join(own)}). "
                              f"It was tested with the version from {self.base_name}.")
        known: dict[Check, str] = {}
        while todo and (problems := self.failing(commit, todo)):
            if self.shared and "" in problems:
                if not (problems := self.failing(commit, todo)) or "" not in problems:
                    self.notes.append("Setup: failed once and passed when repeated.")
            if not problems:
                break
            name, problem = problems.popitem()
            if not self.shared or not name:
                return problem
            check = next(c for c in todo if c.name == name)
            todo = todo[todo.index(check) + 1:]
            if not (problems := self.failing(commit, [check])):
                self.notes.append(f"{name}: failed once and passed when repeated.")
                continue
            retry, problem = problems.popitem()
            if not retry:  # Setup failed before the check could run again.
                return problem
            if self.known(commit, check):
                known[check] = problem
                continue
            if self.fails_on_base(check):
                new = "\n".join(sorted(self.new(commit, check))[:50])
                problem = (f"{name} fails on {self.base_name} too, but only with this change:\n{new}\n"
                           f"Leave the older failures alone.\n\n{problem}")
            return problem
        if len(known) == len(checks):
            return "\n\n".join(known.values())
        self.passed = [c for c in checks if c not in known]
        self.notes += [f"{WARNING}{c.name}: fails on {self.base_name} without this change too" + (
            ". This change adds no failure." if self.failed.get((self.base, c)) else ", or cannot run on this machine.")
            for c in known]
        return ""

    def review(self, task: str, base: str) -> Verdict:
        self.progress("reviewing", self)
        self.still_open()
        self.git.pristine(self.head)  # the last test may have run on the base branch
        self.echo(f"  {self.review_name()} is reviewing")
        name, diff, earlier = self.reviewer, self.git.diff(base, self.head), ""
        if self.reviewed[0] == base:
            since = self.git.diff(self.reviewed[1], self.head)
            earlier = prompts.earlier_review(self.reviewed[2], since if len(since) < len(diff) else "")
        prompt = prompts.review(task, self.tests(self.passed), self.notes, self.git.changed(base, self.head), diff, earlier)
        for _ in range(2):  # one retry for an answer that cannot be read
            try:
                agent = self.agent(name, "" if self.review_model == SAME else self.review_model)
                answer = agent.run(prompt, self.git.tree, write=False, log=self.log(name))
                self.count_tokens("reviews", agent)
            except AgentError as exc:
                raise Stop("review", f"The review did not finish: {exc}") from None
            if verdict := parse_verdict(answer):
                self.notes += [f"{self.review_name()} notes: {note}" for note in verdict.notes]
                if verdict.findings:
                    self.reviewed = (base, self.head, verdict.findings)
                return verdict
        raise Stop("review", f"{name} gave no clear verdict.", answer)

    # --- GitHub ---

    def owner_steps(self) -> list[str]:
        """What only the owner can do after the merge. An earlier run may have written the change."""
        earlier = (self.pull or {}).get("body") or ""
        found = OWNER.findall(self.summary) or OWNER.findall(earlier if MARKER in earlier else "")
        return [clean(" ".join(step.split())[:300]) for step in found[:3]]

    def title(self) -> str:
        return " ".join(self.entry["title"].split())[:200]

    def publish(self, base: str) -> None:
        """Push the candidate, so finished work is never only on this machine."""
        if proc.has_secret(self.git.diff(base, self.head)):
            raise Stop("secret", "The change contains something that looks like a credential. It was not pushed.")
        self.git.push(self.head, self.branch)
        if not self.pull:
            body = (f"Closes #{self.number}\n\nWritten by {self.writer} in an unattended Nightshift run. "
                    f"Nightshift merges it after {self.tests(self.wanted(self.head))} and approval by "
                    f"{self.review_name()}.\n\n"
                    f"<details>\n<summary>AI-generated implementation summary</summary>\n\n"
                    f"{clean(proc.tail(self.summary, 4000))}\n\n</details>\n\n{MARKER}")
            self.pull = self.gh.create_pull(self.slug, self.title(), body, self.branch, self.base_name)
            self.echo(f"  opened PR #{self.pull['number']}")
        self.progress("waiting", self)

    def may_merge(self) -> None:
        if not merges(self.slug, self.repo.merge):
            raise Stop("manual", "Ready. Automatic merging is off for this repository.")

    def merge(self, base: str) -> None:
        number = self.pull["number"]
        if paths := protected(self.git.changed(base, self.head), self.repo.protected):
            raise Stop("protected", "Ready, but it changes protected files. Please merge it yourself.",
                       "\n".join(paths))
        self.may_merge()
        latest = {}
        for review in self.gh.reviews(self.slug, number):
            if review["state"] in ("APPROVED", "CHANGES_REQUESTED", "DISMISSED") and self.trusted(review):
                latest[review["user"]["login"]] = review["state"]
        if blockers := [login for login, state in latest.items() if state == "CHANGES_REQUESTED"]:
            raise Stop("github", f"{', '.join(blockers)} requested changes on GitHub.")
        self.progress("merging", self)
        if self.pull.get("draft"):
            self.gh.ready(self.slug, number)
        deadline = time.monotonic() + self.config.merge_wait_minutes * 60
        while True:
            self.still_open()
            pull = self.gh.pull(self.slug, number)
            if pull["state"] != "open":
                raise Stop("github", "The pull request was closed during the run.")
            if pull["head"]["sha"] == self.head and pull.get("mergeable_state") in ("clean", "has_hooks"):
                break
            if time.monotonic() >= deadline:
                if pull["head"]["sha"] != self.head:
                    raise Stop("github", "Someone else pushed to the branch during the run.")
                raise Stop("github", f"GitHub does not allow the merge (state: {pull.get('mergeable_state')}). "
                                     "Check required reviews, failed checks and branch rules.")
            time.sleep(10)
        self.may_merge()  # waiting for GitHub can take minutes
        self.gh.merge(self.slug, number, self.head, f"{self.title()} (#{number})")


def close_merged(gh, label: str, slug: str, number: int, branch: str) -> None:
    gh.add_label(slug, number, f"{label}-merged")
    for old in (label, f"{label}-stopped", f"{label}-next"):
        gh.remove_label(slug, number, old)
    if branch.startswith("nightshift/"):
        gh.delete_branch(slug, branch)


def own_steps(items: list[dict]) -> dict | None:
    """The issue that collects the steps for the owner. Anyone can choose the title, so the author counts."""
    return next((i for i in items if i["title"] == STEPS and i.get("author_association") in TRUSTED), None)


def leave_steps(gh, slug: str, pull: int, steps: list[str]) -> None:
    """Show the owner what is left to do. Nothing waits for it."""
    if not steps:
        return
    issue = own_steps(gh.open_items(slug))
    body = (issue["body"] or "") if issue else ("Nightshift merged these changes. A part of each works only after "
                                                "you have done this. Nothing waits for it.")
    body += f"\n\n### From #{pull}\n" + "".join(f"- [ ] {step}\n" for step in steps)
    gh.write_issue(slug, issue and issue["number"], STEPS, body)
