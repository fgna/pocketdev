"""Disk exhaustion belongs to the run, never to an issue."""
import shutil
import tempfile
from pathlib import Path
from types import SimpleNamespace

import pytest
from conftest import APPROVE

from nightshift import cli, proc
from nightshift.git import GitError


def space(monkeypatch, low):
    monkeypatch.setattr(shutil, "disk_usage", lambda path: SimpleNamespace(free=150 * 1024**2 if low(Path(path)) else 8 * 1024**3))


@pytest.mark.parametrize("folder", ["temporary", "data", "logs", "repos"])
def test_low_space_before_claim_leaves_every_item_queued(world, monkeypatch, folder):
    target = world.tmp / "system tmp" if folder == "temporary" else world.data / folder if folder != "data" else world.data
    if folder == "temporary":
        monkeypatch.setattr(tempfile, "tempdir", str(target))
    target.mkdir(parents=True, exist_ok=True)
    sentinel = target / "unrelated-file"
    sentinel.write_text("keep")
    space(monkeypatch, lambda path: path == target)
    world.gh.add(7)
    world.gh.add(8)
    world.run()
    assert world.code == 1 and not world.calls and not world.gh.said
    assert world.gh.labels(7) == world.gh.labels(8) == ["nightshift"]
    assert not any(row["outcome"] == "started" for row in cli.records(world.data))
    assert str(target) in world.out[-1] and "150 MiB" in world.out[-1]
    assert (world.data / "status").read_text() == world.out[-1]
    assert sentinel.read_text() == "keep"


@pytest.mark.parametrize("review", [False, True])
@pytest.mark.parametrize("save_error", [None, GitError, OSError])
def test_space_exhausted_during_agent_keeps_work_and_ends_run(world, monkeypatch, review, save_error):
    world.settings += 'implementer = "codex"\nreviewer = "claude"\n'
    world.gh.add(7)
    world.gh.add(8, body="Depends on #7")
    full = world.state / "full"
    space(monkeypatch, lambda path: full.exists())
    if save_error:
        commit = cli.Git.commit

        def no_room(git, message):
            if full.exists():
                raise save_error("No space left on device")
            return commit(git, message)

        monkeypatch.setattr(cli.Git, "commit", no_room)
    fail = {"shell": f"touch {full}", "fail": "", "exit": 101}
    write = {"shell": 'echo half > new; echo junk > "$TMPDIR/junk"'}
    world.run(codex=[write if review else {**fail, "shell": write["shell"] + "; " + fail["shell"]}], claude=[fail])
    assert world.code == 1 and len(world.calls) == (2 if review else 1)
    assert world.gh.labels(7) == world.gh.labels(8) == ["nightshift"] and not world.gh.said
    assert "150 MiB" in world.out[-1] and "Run ended:" in world.out[-1]
    assert not list((world.data / "logs").glob("*/tmp"))
    if not save_error or review:
        assert world.show("nightshift/issue-7:new") == "half"
    else:
        assert next((world.data / "logs").glob("*/tree/new")).read_text() == "half\n"


@pytest.mark.parametrize("save_stage,save_error", [
    ("commit", GitError), ("commit", OSError), ("push", GitError), ("push", OSError), ("", None),
])
def test_low_space_shutdown_keeps_overlapping_work_if_saving_fails(world, monkeypatch, save_stage, save_error):
    world.settings += 'implementer = "claude"\nreviewer = "codex"\n'
    world.gh.add(7)
    world.gh.add(8)
    ready, full = world.state / "ready", world.state / "full"
    space(monkeypatch, lambda path: full.exists())
    world.repo = (f"test = 'for i in $(seq 100); do [ -e {ready} ] && exit 0; sleep 0.1; done; exit 1'\n")
    if save_error:
        save = getattr(cli.Git, save_stage)

        def no_room(git, *args):
            if full.exists() and (git.tree / "unfinished").exists():
                raise save_error("No space left on device")
            return save(git, *args)

        monkeypatch.setattr(cli.Git, save_stage, no_room)
    world.run(claude=[{"shell": "echo all > first"},
                      {"shell": f'echo half > unfinished; touch "$TMPDIR/junk"; touch {ready}; sleep 60'}],
              codex=[{"shell": f"touch {full}", "fail": "", "exit": 101}])
    assert world.code == 1 and len(world.calls) == 3
    assert world.gh.labels(7) == world.gh.labels(8) == ["nightshift"] and not world.gh.said
    assert any("Run ended:" in line and "150 MiB" in line for line in world.out)
    assert not list((world.data / "logs").glob("*/tmp"))
    if save_error:
        kept = list((world.data / "logs").glob("*/tree/unfinished"))
        assert len(kept) == 1 and kept[0].read_text() == "half\n"
    else:
        assert world.show("nightshift/issue-8:unfinished") == "half"
        assert not list((world.data / "logs").glob("*/tree"))


@pytest.mark.parametrize("output", ["", "diff --git a/foo b/foo\n+def example():\n+    return 101\n",
                                   '+    sandbox = "usage limit"\n'])
@pytest.mark.parametrize("agent,reviewer", [("codex", "claude"), ("claude", "codex")])
def test_agent_without_a_reason_names_exit_code(world, output, agent, reviewer):
    world.settings += f'implementer = "{agent}"\nreviewer = "{reviewer}"\n'
    world.gh.add(7)
    row = world.run(**{agent: [{"fail": output, "exit": 101}]})
    assert row["outcome"] == "stopped" and row["reason"] == f"{agent} ended unexpectedly (exit code 101)"


def test_codex_error_keeps_the_end_and_omits_code(world):
    world.settings += 'implementer = "codex"\nreviewer = "claude"\n'
    world.gh.add(7)
    reason = "ERROR: " + "some explanation " * 35 + "\nCaused by: the final reason"
    row = world.run(codex=[{"fail": "+return 101\n" + reason + "\nWarning: no last agent message", "exit": 101}])
    assert row["reason"].endswith("the final reason") and "+return" not in row["reason"]


@pytest.mark.parametrize("ending", ["merged", "stopped", "interrupted"])
def test_item_tmpdir_is_shared_by_agents_and_tests_and_removed(world, monkeypatch, ending):
    world.settings += 'implementer = "codex"\nreviewer = "claude"\n'
    world.gh.add(7)
    capture = world.state / "test-tmp"
    world.repo = f'''test = 'printf "%s" "$TMPDIR" > {capture}; test -f "$TMPDIR/from-agent"'\n'''
    write = {"shell": 'echo x > new; touch "$TMPDIR/from-agent"'}
    if ending == "stopped":
        write.update(fail="ERROR: failed", exit=1)
    if ending == "interrupted":
        run = proc.run

        def interrupt(argv, **kwargs):
            result = run(argv, **kwargs)
            if argv[:2] == ["codex", "exec"]:
                raise KeyboardInterrupt
            return result

        monkeypatch.setattr(proc, "run", interrupt)
        with pytest.raises(KeyboardInterrupt):
            world.run(codex=[write])
    else:
        row = world.run(codex=[write], claude=[APPROVE])
        assert row["outcome"] == ending
    tmp = Path(world.calls[0]["env"]["TMPDIR"])
    assert tmp.parent.parent == world.data / "logs" and not tmp.exists()
    assert world.calls[0]["env"]["JAVA_TOOL_OPTIONS"] == f'-Djava.io.tmpdir="{tmp}"'
    if ending == "merged":
        assert capture.read_text() == str(tmp)
        assert world.calls[1]["env"]["TMPDIR"] == str(tmp)


def test_src_stays_below_line_limit():
    source = Path(__file__).parents[1] / "src"
    assert sum(len(path.read_text().splitlines()) for path in source.rglob("*.py")) < 3250


def test_low_space_prevents_claiming_an_overlapping_item(world, monkeypatch):
    world.gh.add(7)
    world.gh.add(8)
    full = world.state / "full"
    space(monkeypatch, lambda path: full.exists())
    publish = cli.Item.publish

    def fill_after_publication(item, *args):
        publish(item, *args)
        full.touch()

    monkeypatch.setattr(cli.Item, "publish", fill_after_publication)
    world.run(claude=[{"shell": "echo half > new"}])
    assert world.code == 1 and len(world.calls) == 1
    assert world.gh.labels(7) == world.gh.labels(8) == ["nightshift"] and not world.gh.said
    assert world.show("nightshift/issue-7:new") == "half"
    assert not any(row["number"] == 8 and row["outcome"] == "started" for row in cli.records(world.data))
    assert "150 MiB" in world.out[-1]


def test_subprocess_output_files_use_the_item_tmpdir(tmp_path):
    tmp = tmp_path / "owned tmp"
    tmp.mkdir()
    env = {**proc.child_env(tmp_path), "TMPDIR": str(tmp)}
    result = proc.run(["bash", "-c", "readlink /proc/self/fd/1"], env=env)
    assert result.ok and result.out.startswith(str(tmp) + "/")
