"""Continuous native media and early intent, without live model credentials."""

import asyncio
import json
import os
import shutil
import subprocess
from io import BytesIO
from pathlib import Path

import pytest
import jsonschema
from PIL import Image
from websockets.asyncio.server import serve

from freefall.config import Config
from freefall.decide.fake import FakeDecider
from freefall.live.agent import LiveAgent, live_prompt
from freefall.live.base import LiveEvent
from freefall.live.fake import FakeLiveBackend
from freefall.server import Hub
from freefall.server.session import Session
from freefall.types import Frame


def frame():
    out = BytesIO()
    Image.new("RGB", (400, 800), "white").save(out, "JPEG")
    return Frame(out.getvalue(), 400, 800, 0)


def test_android_live_prompt_and_tools_are_mobile_specific():
    assert "Android phone" in live_prompt("android")
    assert "do not wait for a final transcript" in live_prompt("android")
    assert "GUIDE MODE" in live_prompt("android", "guide")
    assert "Android phone" not in live_prompt()


def test_partial_native_transcript_can_start_before_final_or_audio_end():
    async def run():
        s = Session(Config(provider="fake:android-demo", decider="fake"))
        s.client_platform = "android"
        s.ring.push(frame())
        backend = FakeLiveBackend()
        agent = LiveAgent(s, backend, None, FakeDecider({"addressed_to_agent": 0.99, "intent_complete": 0.99}))
        started = []

        async def start(text, **kwargs):
            started.append(text)

        s.start = start
        await agent._on_event(LiveEvent("activity", active=True))
        await agent._on_event(LiveEvent("transcript_in", text="Open the settings screen", final=False))
        await asyncio.wait_for(agent.early_task, 1)
        assert started == ["Open the settings screen"]
        assert agent.metrics.early_intents == 1
        assert agent.user_text == "Open the settings screen"
        await s.close()

    asyncio.run(run())


def test_uncertain_partial_does_not_start_a_speculative_action():
    async def run():
        s = Session(Config(provider="fake:android-demo", decider="fake"))
        s.client_platform = "android"
        s.ring.push(frame())
        started = []

        async def start(text, **kwargs):
            started.append(text)

        s.start = start
        agent = LiveAgent(s, FakeLiveBackend(), None, FakeDecider({"addressed_to_agent": 0.99, "intent_complete": 0.5}))
        await agent._on_event(LiveEvent("transcript_in", text="Maybe we should open something", final=False))
        await agent.early_task
        assert not started
        await s.close()

    asyncio.run(run())


def test_audio_queue_retains_recent_chunks_under_backpressure():
    s = Session(Config())
    agent = LiveAgent(s, FakeLiveBackend(), None, None)
    for n in range(20):
        agent.feed_audio(bytes([n, 0]))
    assert agent.audio_q.qsize() == 8
    assert agent.audio_q.get_nowait() == bytes([12, 0])
    assert agent.metrics.audio_dropped == 12


def test_annotation_stays_in_original_wire_schema():
    async def run():
        s = Session(Config())
        s.client_platform = "android"
        s.ring.push(frame())
        events = []

        async def emit(kind, **data):
            events.append({"type": kind, "id": "1", "session": "s", "ts": 0, "data": data})

        s.emit = emit
        agent = LiveAgent(s, FakeLiveBackend(), None, None)
        for shape in ["point", "circle", "arrow", "highlight", "note", "clear"]:
            assert (await agent.tool_annotate(shape, x=20, y=30, x2=50, y2=60, label="Here", color="#00ff00"))["ok"]
        schema = json.loads((Path(__file__).parents[1] / "protocol/freefall-protocol.v1.json").read_text())
        validator = jsonschema.Draft202012Validator(schema)
        for event in events:
            validator.validate(event)
        assert events[-2]["data"]["shape"] == "text"
        await s.close()

    asyncio.run(run())


def test_real_android_wire_streams_audio_and_acts_before_speech_end(tmp_path, monkeypatch):
    java_home = os.environ.get("ANDROID_TEST_JAVA_HOME", "")
    java = str(Path(java_home) / "bin/java") if java_home else shutil.which("java")
    javac = str(Path(java_home) / "bin/javac") if java_home else shutil.which("javac")
    json_jar = os.environ.get("ANDROID_TEST_JSON_JAR")
    if not java or not javac or not json_jar:
        pytest.skip("Set JDK and org.json test JAR paths")
    root = Path(__file__).resolve().parents[1]
    android = root / "clients/android"
    cp = os.pathsep.join(map(str, list((android / "libs").glob("*.jar")) + [Path(json_jar)]))
    base = android / "app/src/main/java/dev/freefall/android"
    names = [
        "Wire.java",
        "Command.java",
        "ActionLease.java",
        "ScreenCheck.java",
        "TextEdit.java",
        "FrameGate.java",
        "Pcm24.java",
        "SpeechEdges.java",
        "SafetyClearance.java",
    ]
    files = list((android / "tests").rglob("*.java")) + [base / name for name in names]
    subprocess.run([javac, "--release", "11", "-cp", cp, "-d", str(tmp_path), *map(str, files)], check=True)
    image = tmp_path / "screen.jpg"
    image.write_bytes(frame().jpeg)
    changed = tmp_path / "changed.jpg"
    Image.new("RGB", (400, 800), "blue").save(changed)
    token = "test-pairing-secret-for-android-live-transport"
    monkeypatch.setenv("FREEFALL_SESSION_TOKEN", token)

    # Synthetic model events test the full integration. They do not measure
    # an external model's ability to understand speech or respond mid-sentence.
    class MidSpeechBackend(FakeLiveBackend):
        def __init__(self):
            super().__init__()
            self.audio_chunks = 0
            self.texts = []
            self.connections = 0

        async def connect(self, system, tools):
            self.connections += 1
            await super().connect(system, tools)

        async def send_audio(self, pcm, rate):
            self.audio_chunks += 1
            if self.audio_chunks == 1:
                await self.q.put(LiveEvent("activity", active=True))
                await self.q.put(LiveEvent("transcript_in", text="Open the Example button", final=False))
                await self.q.put(LiveEvent("audio_out", audio=bytes(960)))

        async def send_text(self, text):
            self.texts.append(text)
            await self.q.put(LiveEvent("tool_call", call_id="find1", name="find", args={"target": "Example button"}))

        async def send_tool_result(self, call_id, name, result):
            self.results.append((name, result))
            if name == "find":
                await self.q.put(
                    LiveEvent(
                        "tool_call",
                        call_id="note1",
                        name="annotate",
                        args={"shape": "note", "x": 30, "y": 40, "label": "Example button"},
                    )
                )
            elif name == "annotate":
                await self.q.put(LiveEvent("transcript_out", text="Correction applied in the same Live session"))
                await self.q.put(LiveEvent("turn_complete"))

    backend = MidSpeechBackend()
    monkeypatch.setattr("freefall.live.make_backend", lambda *a, **kw: backend)

    monkeypatch.setattr(
        "freefall.server.session.get_decider",
        lambda *a: FakeDecider({"risk": 0, "addressed_to_agent": 0.99, "intent_complete": 0.99}),
    )
    schema = json.loads((root / "protocol/freefall-protocol.v1.json").read_text())
    validator = jsonschema.Draft202012Validator(schema)
    received = []

    class CheckedSocket:
        def __init__(self, ws):
            self.ws = ws

        def __getattr__(self, key):
            return getattr(self.ws, key)

        async def recv(self):
            raw = await self.ws.recv()
            if isinstance(raw, str):
                validator.validate(json.loads(raw))
                received.append(json.loads(raw)["type"])
            else:
                received.append("pcm" if raw[0] == 2 else "screen")
            return raw

        async def send(self, raw):
            if isinstance(raw, str):
                validator.validate(json.loads(raw))
            return await self.ws.send(raw)

        def __aiter__(self):
            return self

        async def __anext__(self):
            from websockets.exceptions import ConnectionClosedOK

            try:
                return await self.recv()
            except ConnectionClosedOK:
                raise StopAsyncIteration from None

    async def run():
        hub = Hub(Config(provider="fake:android-demo", decider="fake", grounder="", live_provider="fake:fixture"))

        async def handle(ws):
            await hub.websocket(CheckedSocket(ws))

        async with serve(handle, "127.0.0.1", 0) as server:
            port = server.sockets[0].getsockname()[1]
            process = await asyncio.create_subprocess_exec(
                java,
                "-cp",
                str(tmp_path) + os.pathsep + cp,
                "dev.freefall.android.LiveWireProbe",
                f"ws://127.0.0.1:{port}/v1/session",
                str(image),
                token,
                str(changed),
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.PIPE,
            )
            try:
                stdout, stderr = await asyncio.wait_for(process.communicate(), 20)
            except asyncio.TimeoutError:
                process.kill()
                await process.wait()
                raise
            assert process.returncode == 0, (stdout + stderr).decode()
            assert b"PASS:" in stdout
        assert backend.connections == 1
        assert backend.audio_chunks >= 30 and backend.frames_sent >= 2
        assert "Android phone" in backend.system and "annotate" in backend.tools
        assert backend.texts == ["Keep the current screen and highlight the Example button"]
        assert "input.audio.end" not in received
        assert received.index("pcm") < received.index("computer.command.results") < received.index("input.text.append")
        assert "ax.result" in received

    asyncio.run(run())


def test_late_partial_decision_cannot_run_after_final_transcript():
    from freefall.decide.base import Answer

    async def run():
        entered = asyncio.Event()
        resume = asyncio.Event()
        started = []

        class SlowDecider:
            async def decide(self, *args, **kwargs):
                entered.set()
                await resume.wait()
                return [
                    Answer("addressed_to_agent", "predicate", probability=0.99),
                    Answer("intent_complete", "predicate", probability=0.99),
                ]

        s = Session(Config())
        s.client_platform = "android"
        s.ring.push(frame())

        async def start(text, **kwargs):
            started.append(text)

        s.start = start
        agent = LiveAgent(s, FakeLiveBackend(), None, SlowDecider())
        await agent._on_event(LiveEvent("transcript_in", text="Open the settings screen", final=False))
        await entered.wait()
        await agent._on_event(
            LiveEvent("transcript_in", text="Open the settings screen but do not change anything", final=True)
        )
        resume.set()
        await agent.early_task
        assert not started
        await s.close()

    asyncio.run(run())


def test_guide_never_starts_a_partial_planner_or_input_action():
    async def run():
        s = Session(Config())
        s.client_platform = "android"
        s.mode = "guide"
        s.ring.push(frame())
        agent = LiveAgent(s, FakeLiveBackend(), None, FakeDecider({"addressed_to_agent": 1, "intent_complete": 1}))
        await agent._on_event(LiveEvent("transcript_in", text="Show me where the settings are", final=False))
        assert agent.early_task is None
        assert not (await agent.tool_act(["press home"]))["ok"]
        await s.close()

    asyncio.run(run())


def test_named_drag_resolves_both_phone_targets():
    from freefall.live.resolve import Found

    async def run():
        class Resolver:
            async def find(self, target, **kwargs):
                return Found(10 if target == "source" else 80, 20 if target == "source" else 90, target, "test", 0)

        s = Session(Config())
        s.ring.push(frame())
        agent = LiveAgent(s, FakeLiveBackend(), Resolver(), None)
        line, error = await agent._resolve_line('drag @"source" @"destination"')
        assert line == "drag 10 20 80 90" and error is None
        line, error = await agent._resolve_line('type "Hello @t1"')
        assert line == 'type "Hello @t1"' and error is None
        await s.close()

    asyncio.run(run())


def test_manual_takeover_revokes_late_live_resolution_before_resuming():
    from unittest.mock import AsyncMock
    from freefall.live.resolve import Found

    async def run():
        started = asyncio.Event()

        class Resolver:
            async def find(self, *args, **kwargs):
                started.set()
                try:
                    await asyncio.Event().wait()
                except asyncio.CancelledError:
                    pass
                return Found(10, 20, "old target", "test", 0)

        s = Session(Config())
        s.ring.push(frame())
        s.live_act = AsyncMock(return_value=["ok"])
        agent = LiveAgent(s, FakeLiveBackend(), Resolver(), None)
        s.live = agent
        task = asyncio.create_task(agent.tool_act(['click @"old target"']))
        agent.tasks.add(task)
        await started.wait()
        await s.stop()
        assert not (await task)["ok"]
        s.live_act.assert_not_awaited()
        assert not agent.refs
        s.live = None
        await s.close()

    asyncio.run(run())
