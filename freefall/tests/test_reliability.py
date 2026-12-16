"""Regression coverage for uncertain risk, live interruption and session pairing."""

import asyncio
import json
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest
from websockets.asyncio.client import connect
from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosed

from freefall.commands import parse_line
from freefall.config import Config
from freefall.decide.base import Answer
from freefall.live.agent import LiveAgent
from freefall.live.base import LiveEvent
from freefall.safety.gate import SafetyGate
from freefall.server import Hub, serve as serve_brain
from freefall.server.session import Session


class Decider:
    name = "test-remote"

    def __init__(self, answers):
        self.answers = answers

    async def decide(self, *a, **kw):
        return self.answers


@pytest.mark.parametrize("score", [None, float("nan"), float("inf"), -1, 5, True, "0"])
def test_invalid_risk_cannot_clear_an_action(score):
    async def run():
        gate = SafetyGate(Decider([Answer("risk", "score", score=score)]), confirmations=False)
        command = parse_line("click 100 200")
        verdict = await gate.assess(command)
        assert verdict.action == "confirm" and verdict.required_confirmation
        assert gate.ordered_verdict(command, verdict).action == "confirm"
        gate.live = True
        assert (await gate.finalize(command, verdict)).action == "deny"

    asyncio.run(run())


@pytest.mark.parametrize("answers", [[], [Answer("wrong", "score", score=0)], [Answer("risk", "predicate", score=0)]])
def test_malformed_decider_answers_require_approval(answers):
    v = asyncio.run(SafetyGate(Decider(answers)).assess(parse_line("click 2 3")))
    assert v.action == "confirm" and v.required_confirmation


@pytest.mark.parametrize("text", ["删除账户", "转账付款", "查看天气"])
def test_local_keywords_are_not_visual_clearance(text):
    v = asyncio.run(SafetyGate(None).assess(parse_line("click 2 3"), context=text))
    assert v.action == "confirm"


def test_live_interruption_cancels_tools_and_delegated_planner():
    async def run():
        s = Session(Config(provider="fake:android-demo", decider="fake"))
        agent = LiveAgent(s, SimpleNamespace(), None, None)
        s.live = agent
        tool = asyncio.create_task(asyncio.Event().wait())
        planner = asyncio.create_task(asyncio.Event().wait())
        agent.tasks.add(tool)
        s.job = planner
        agent.refs["t1"] = object()
        await asyncio.sleep(0)
        await agent._on_event(LiveEvent("interrupted"))
        assert tool.cancelled() and planner.cancelled()
        assert not agent.refs and agent.action_epoch == 1
        s.live = None
        await s.close()

    asyncio.run(run())


def test_live_correction_during_grounding_cannot_dispatch_old_action():
    async def run():
        s = Session(Config(provider="fake:android-demo", decider="fake"))
        s.live_act = AsyncMock(return_value=["ok"])
        agent = LiveAgent(s, SimpleNamespace(), None, None)
        s.live = agent
        entered = asyncio.Event()
        resume = asyncio.Event()

        async def resolve(line):
            entered.set()
            try:
                await resume.wait()
            except asyncio.CancelledError:
                pass  # simulate an adapter finishing late
            return "click 2 3", None

        agent._resolve_line = resolve
        job = asyncio.create_task(agent.tool_act(['click @"button"']))
        agent.tasks.add(job)
        await entered.wait()
        await agent._on_event(LiveEvent("interrupted"))
        result = await job
        assert not result["ok"]
        s.live_act.assert_not_awaited()
        s.live = None
        await s.close()

    asyncio.run(run())


def test_pairing_rejects_before_reading_any_session_data(monkeypatch):
    monkeypatch.setenv("FREEFALL_SESSION_TOKEN", "test-pairing-secret-at-least-32-characters")

    async def run():
        hub = Hub(Config())
        for header in ["", "Bearer wrong"]:
            ws = SimpleNamespace(
                request=SimpleNamespace(headers={"Authorization": header}), close=AsyncMock(), recv=AsyncMock()
            )
            await hub.websocket(ws)
            ws.close.assert_awaited_once_with(1008, "authentication required")
            ws.recv.assert_not_awaited()
        assert not hub.sessions

    asyncio.run(run())


def test_remote_binding_requires_pairing(monkeypatch):
    monkeypatch.delenv("FREEFALL_SESSION_TOKEN", raising=False)
    with pytest.raises(ValueError, match="Non-loopback"):
        asyncio.run(serve_brain("0.0.0.0", 8765, Config()))


def test_pairing_over_real_websocket(monkeypatch):
    token = "test-pairing-secret-at-least-32-characters"
    monkeypatch.setenv("FREEFALL_SESSION_TOKEN", token)

    async def run():
        hub = Hub(Config(provider="fake:android-demo", decider="fake"))
        async with serve(hub.websocket, "127.0.0.1", 0) as server:
            port = server.sockets[0].getsockname()[1]
            url = f"ws://127.0.0.1:{port}/v1/session"
            async with connect(url, proxy=None) as ws:
                with pytest.raises(ConnectionClosed):
                    await ws.recv()
                assert ws.close_code == 1008
            async with connect(url, additional_headers={"Authorization": "Bearer " + token}, proxy=None) as ws:
                await ws.send(
                    json.dumps(
                        {
                            "type": "session.create",
                            "data": {"client": "Freefall.Android/0.2", "mode": "dry-run", "modes": ["dry-run"]},
                        }
                    )
                )
                response = json.loads(await ws.recv())
                assert response["type"] == "session.created"

    asyncio.run(run())


def test_new_instruction_waits_for_old_task_pause_then_runs(monkeypatch):
    from io import BytesIO
    from PIL import Image
    from freefall.server.session import HEADER

    monkeypatch.delenv("FREEFALL_SESSION_TOKEN", raising=False)

    async def run():
        hub = Hub(Config(provider="fake:android-demo", decider="fake"))
        async with serve(hub.websocket, "127.0.0.1", 0) as server:
            port = server.sockets[0].getsockname()[1]
            async with connect(f"ws://127.0.0.1:{port}/v1/session", proxy=None) as ws:

                async def send(kind, **data):
                    await ws.send(json.dumps(dict(type=kind, data=data)))

                async def until(kind, **fields):
                    async with asyncio.timeout(5):
                        while True:
                            event = json.loads(await ws.recv())
                            assert event["type"] != "error", event
                            if event["type"] == kind and fields.items() <= event["data"].items():
                                return event["data"]

                out = BytesIO()
                Image.new("RGB", (400, 800), "white").save(out, "JPEG")
                await send("session.create", client="Freefall.Android/0.2", mode="dry-run", modes=["dry-run"])
                await until("session.created")
                for _ in range(2):
                    await send("computer.input.nack", scope="user-input", cmd_ids=[], released=[])
                    await until("computer.label.updated", label="Paused")
                await ws.send(HEADER.pack(1, 0, 1) + out.getvalue())
                await send("input.text.append", text="First task")
                await until("computer.commands")  # Leave its acknowledgement pending.
                await send("computer.input.nack", scope="user-input", cmd_ids=[], released=[])
                await until("computer.label.updated", label="Paused")
                await ws.send(HEADER.pack(1, 1, 2) + out.getvalue())
                await send("input.text.append", text="Corrected task")
                task = await until("task.updated", state="active", title="Corrected task")
                assert task["title"] == "Corrected task"

    asyncio.run(run())


def test_late_grounding_result_cannot_restore_a_revoked_target():
    async def run():
        s = Session(Config(provider="fake:android-demo", decider="fake"))
        entered = asyncio.Event()

        async def find(*args, **kwargs):
            entered.set()
            try:
                await asyncio.Event().wait()
            except asyncio.CancelledError:
                pass
            return SimpleNamespace(x=10, y=20, label="old button", via="test")

        agent = LiveAgent(s, SimpleNamespace(), SimpleNamespace(find=find), None)
        s.live = agent
        job = asyncio.create_task(agent.tool_find("old button"))
        agent.tasks.add(job)
        await entered.wait()
        await agent._on_event(LiveEvent("interrupted"))
        assert (await job)["ok"] is False
        assert not agent.refs
        s.live = None
        await s.close()

    asyncio.run(run())


def test_live_stop_tool_does_not_cancel_its_own_cleanup():
    async def run():
        s = Session(Config(provider="fake:android-demo", decider="fake"))
        agent = LiveAgent(s, SimpleNamespace(), None, None)
        s.live = agent
        job = asyncio.create_task(agent.tool_task("stop"))
        agent.tasks.add(job)
        assert await job == {"ok": True}
        assert not s.stopping
        s.live = None
        await s.close()

    asyncio.run(run())
