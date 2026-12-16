"""Android shares v1 transport but needs a phone-specific planner per session."""

import asyncio
from freefall.brain.prompt import system_prompt
from freefall.commands import Command, parse_line
from freefall.config import Config
from freefall.server.session import Session


def test_phone_prompt_commands_use_existing_grammar():
    prompt = system_prompt(platform="android")
    assert "Android phone" in prompt
    assert "No desktop shortcuts" in prompt
    assert "only ONE action" in prompt
    for line in [
        "click 10 20",
        "double 10 20",
        "drag 10 20 30 40",
        "scroll 100 200 0 120",
        'type "hello"',
        "press home",
        "press escape",
    ]:
        assert isinstance(parse_line(line, width=400, height=800), Command), line
    assert "cmd+l" not in prompt
    assert "Android phone" in system_prompt(platform="android", guide=True)
    assert "Android phone" not in system_prompt()


def test_android_platform_is_isolated_to_each_session():
    async def run():
        cfg = Config(provider="fake:demo", decider="fake")
        phone, desktop = Session(cfg), Session(cfg)
        await phone.create(dict(client="Freefall.Android/0.1", modes=["dry-run"], mode="dry-run"))
        await desktop.create(dict(client="Freefall.app/0.2", modes=["dry-run"], mode="dry-run"))
        assert phone.client_platform == "android"
        assert desktop.client_platform == ""
        assert phone.brain().cfg.platform == "android"
        assert desktop.brain().cfg.platform == ""
        await phone.close()
        await desktop.close()

    asyncio.run(run())


def test_java_android_transport_against_real_brain(tmp_path, monkeypatch):
    import json
    import os
    import shutil
    from pathlib import Path
    import pytest
    import jsonschema
    from PIL import Image
    from websockets.asyncio.server import serve
    from freefall.server import Hub

    java_home = os.environ.get("ANDROID_TEST_JAVA_HOME", "")
    javac = str(Path(java_home) / "bin/javac") if java_home else shutil.which("javac")
    java = str(Path(java_home) / "bin/java") if java_home else shutil.which("java")
    json_jar = os.environ.get("ANDROID_TEST_JSON_JAR")
    if not javac or not json_jar:
        pytest.skip("Set ANDROID_TEST_JAVA_HOME and ANDROID_TEST_JSON_JAR for the JVM transport integration test")
    root = Path(__file__).resolve().parents[1]
    android = root / "clients/android"
    jars = list((android / "libs").glob("*.jar")) + [Path(json_jar)]
    cp = os.pathsep.join(map(str, jars))
    files = list((android / "tests").rglob("*.java"))
    files += [
        android / "app/src/main/java/dev/freefall/android" / n
        for n in [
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
    ]
    import subprocess

    subprocess.run([javac, "--release", "11", "-cp", cp, "-d", str(tmp_path), *map(str, files)], check=True)
    jpeg = tmp_path / "screen.jpg"
    Image.new("RGB", (400, 800), "white").save(jpeg)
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
                event = json.loads(raw)
                validator.validate(event)
                received.append(event["type"])
            return raw

        def __aiter__(self):
            return self

        async def __anext__(self):
            from websockets.exceptions import ConnectionClosedOK

            try:
                return await self.recv()
            except ConnectionClosedOK:
                raise StopAsyncIteration from None

    async def run():
        monkeypatch.setenv("FREEFALL_SESSION_TOKEN", "test-pairing-token-with-at-least-32-characters")
        hub = Hub(Config(provider="fake:android-demo", decider="fake"))

        async def handle(ws):
            await hub.websocket(CheckedSocket(ws))

        async with serve(handle, "127.0.0.1", 0) as server:
            port = server.sockets[0].getsockname()[1]
            p = await asyncio.create_subprocess_exec(
                java,
                "-cp",
                str(tmp_path) + os.pathsep + cp,
                "dev.freefall.android.WireProbe",
                f"ws://127.0.0.1:{port}/v1/session",
                str(jpeg),
                "test-pairing-token-with-at-least-32-characters",
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.PIPE,
            )
            stdout, stderr = await asyncio.wait_for(p.communicate(), 25)
            assert p.returncode == 0, (stdout + stderr).decode()
            assert "PASS:" in stdout.decode()
        assert {
            "session.create",
            "media.frame.meta",
            "input.text.append",
            "computer.command.results",
            "computer.input.nack",
        } <= set(received)

    asyncio.run(run())
