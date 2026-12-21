#!/usr/bin/env python3
"""Offline checks for redaction, state changes and launcher behavior."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

cmd = [sys.executable, "-I", str(Path(__file__).with_name("device-report.py"))]
sample = b"""[apksim] first-frame 190 ms
I/PlayCore: StandardIntegrity : Failed to bind to the service.
I/PlayCore: StandardIntegrity : Failed to bind to the service.
I/PlayCore: StandardIntegrity : ServiceConnectionImpl.onServiceConnected()
I/Example: arbitrary text private-test-marker
[apksim] native code called unsupported function: timer_create
"""
result = subprocess.check_output(cmd, input=sample)
assert b"private-test-marker" not in result
checks = json.loads(result)["checks"]
assert checks["Play Integrity"] == {"bind failed": 2, "service connected": 1}
assert checks["Billing"] == {}
assert checks["native timers"] == {"timer_create missing": 1}
assert not any(json.loads(subprocess.check_output(cmd, input=b""))["checks"].values())
with tempfile.TemporaryDirectory() as temp:
    path = Path(temp) / "report.json"
    env = dict(os.environ, APKSIM_DEVICE_REPORT=str(path))
    child = cmd + ["--launch", sys.executable, "-c",
                   "import sys; sys.stderr.buffer.write(sys.stdin.buffer.read()); sys.exit(7)"]
    run = subprocess.run(child, input=sample, env=env, capture_output=True)
    assert run.returncode == 7 and run.stderr.endswith(sample)
    assert path.read_bytes() == result and path.stat().st_mode & 0o077 == 0
    run = subprocess.run(child, input=b"", env=env, capture_output=True)
    assert run.returncode != 0 and path.read_bytes() == result
print("Device report checks passed")

# Service discovery, SDK warm-up, an app callback and server verification are distinct.
for evidence, expected in [
    (b"", "not observed"),
    (b"[apksim-integrity] unrelated-event", "not observed"),
    (b"[apksim-integrity] token-received", "app reported a token"),
    (b"[apksim-integrity] token-failed", "app reported failure"),
    (b"[apksim-integrity] token-received\n[apksim-integrity] token-failed", "mixed results"),
]:
    data = (b"StandardIntegrity : warmUpIntegrityToken(private-test-marker)\n"
            b"StandardIntegrity : requestExpressIntegrityToken(private-test-marker)\n" + evidence)
    raw = subprocess.check_output(cmd + ["--play-log"], input=data)
    assert b"private-test-marker" not in raw
    result = json.loads(raw)
    assert result["play"]["token"] == expected
    assert result["play"]["serverVerdict"] == "not observed"
    assert result["checks"]["Play Integrity"]["warm-up requested"] == 1
    assert result["checks"]["Play Integrity"]["SDK token request"] == 1
print("Play Integrity report checks passed")
