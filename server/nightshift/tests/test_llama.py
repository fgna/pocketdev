import json
from pathlib import Path

import pytest
from conftest import APPROVE

from nightshift import cli, config
from nightshift.agents import Agent
from nightshift.quota import Quota, choose

LOCAL = '[local]\nllama_url = "http://127.0.0.1:8080/v1"\nmodel = "qwen-test"\n'
REPO = '[repos."o/r"]\ntest = "true"\n'


def test_explicit_local_writer_uses_isolated_worktree_and_independent_review(world):
    world.settings += LOCAL
    world.data.mkdir()
    cfg = config.parse(LOCAL + REPO)
    assert "local" not in cfg.implementer
    choose(cfg, world.data, "local", "codex")
    assert not Quota(cfg, world.data).times({"codex"})
    world.gh.add(7)
    row = world.run(opencode=[{"shell": "echo changed > new"}], codex=[APPROVE])
    assert (row["outcome"], row["implementer"], row["reviewer"]) == ("merged", "local", "codex")
    writer, reviewer = world.calls
    assert reviewer["name"] == "codex"
    args, env = writer["argv"], writer["env"]
    assert args[args.index("--model") + 1] == "llamacpp/qwen-test"
    assert Path(args[args.index("--dir") + 1]) != world.work
    assert "GH_TOKEN" not in env and "OPENROUTER_API_KEY" not in env
    settings = json.loads(env["OPENCODE_CONFIG_CONTENT"])
    assert settings["enabled_providers"] == ["llamacpp"]
    assert settings["provider"]["llamacpp"]["options"]["baseURL"] == cfg.local.llama_url
    assert settings["permission"]["edit"] == "allow" and settings["permission"]["*"] == "deny"


def test_failed_local_call_does_not_retry_with_another_provider(world):
    world.settings += LOCAL
    world.data.mkdir()
    choose(config.parse(LOCAL + REPO), world.data, "local", "claude")
    world.gh.add(7)
    row = world.run(opencode=[{"fail": "ProviderModelNotFoundError private detail", "exit": 101}])
    assert row["outcome"] == "stopped"
    assert [c["name"] for c in world.calls] == ["opencode"]
    assert "check-local" in row["reason"] and "private detail" not in row["reason"]
    assert "ended unexpectedly (exit code 101)" in row["reason"]


@pytest.mark.parametrize("url", ["http://example.org:8080/v1", "http://user:pass@127.0.0.1:8080/v1",
                                 "http://127.0.0.1:65536/v1", "http://127.0.0.1:8080/v1?key=x"])
def test_endpoint_is_local_and_credential_free(url):
    with pytest.raises(config.ConfigError, match="llama_url"):
        config.parse(LOCAL.replace("http://127.0.0.1:8080/v1", url) + REPO)


def test_probe_requires_reading_a_fresh_file(monkeypatch):
    cfg = config.parse(LOCAL + REPO)

    def read(self, prompt, tree, *, write, log):
        assert not write and self.name == "local"
        assert "edit" not in json.loads(self.environment(write)["OPENCODE_PERMISSION"])
        return (tree / "probe.txt").read_text()

    monkeypatch.setattr(Agent, "run", read)
    assert cli.check_local(cfg) == 0
    monkeypatch.setattr(Agent, "run", lambda *a, **kw: "OK")
    with pytest.raises(config.ConfigError, match="tool support"):
        cli.check_local(cfg)


def test_removed_local_writer_requires_explicit_reselection(world):
    world.data.mkdir()
    choose(config.parse(LOCAL + REPO), world.data, "local", "codex")
    world.gh.add(7)
    world.run()
    assert world.code == 1 and not world.calls
    assert "no longer configured" in world.out[-1]
