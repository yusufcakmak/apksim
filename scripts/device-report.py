#!/usr/bin/env python3
"""Bounded, allowlisted runtime observations. No app strings are copied to the report."""
import json
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import time

# Keep positive milestones separate from failures: a retry can produce both.
RULES = (
    ("activity", "resumed", "[apksim] activity-resumed"),
    ("rendering", "first frame", "[apksim] first-frame"),
    ("Flutter", "engine loaded", "[apksim] loaded libflutter.so"),
    ("Flutter plugins", "missing implementation", "MissingPluginException"),
    ("SharedPreferences", "error", "SharedPreferencesException"),
    ("Flutter Secure Storage", "observed", "/FlutterSecureStorage:"),
    ("Flutter Secure Storage", "observed", " FlutterSecureStorage:"),
    ("KeyStore", "provider missing", "NoSuchProviderException: no such provider: AndroidKeyStore"),
    ("KeyStore", "StrongBox unavailable", "StrongBoxUnavailableException:"),
    ("KeyStore", "attestation unavailable", "APKSim cannot attest software keys"),
    ("Play Store", "missing", "Play Store package is not found"),
    ("Play Integrity", "warm-up requested", "warmUpIntegrityToken("),
    ("Play Integrity", "SDK token request", "StandardIntegrity : requestExpressIntegrityToken("),
    ("Play Integrity", "bind failed", "Integrity : Failed to bind to the service"),
    ("Play Integrity", "store unavailable", "IntegrityService : Phonesky is not installed"),
    ("Play Integrity", "service connected", "Integrity : ServiceConnectionImpl.onServiceConnected"),
    ("Play Integrity", "token unavailable", "[apksim-integrity] token-failed"),
    ("Play Integrity", "token present", "[apksim-integrity] token-received"),
    ("Billing", "unavailable", "BILLING_UNAVAILABLE"),
    ("service binding", "unresolved", "[apksim] bindService: no installed service matches"),
    ("native libraries", "unresolved imports", "imports have no implementation"),
    ("native libraries", "unsupported call", "[apksim] native code called unsupported function:"),
    ("native timers", "signal unsupported", "timer_create: signal delivery unsupported"),
    ("native timers", "timer_create missing", "unsupported function: timer_create"),
    ("native timers", "timer_settime missing", "unsupported function: timer_settime"),
    ("TLS", "handshake failed", "SSLHandshakeException"),
    ("Firebase Messaging", "package missing", "FirebaseMessaging: Failed to find package"),
    ("runtime", "sandbox blocked library", "blocked by sandbox"),
    ("runtime", "uncaught exception", 'Exception in thread "'),
    ("runtime", "framework gaps", "[apksim] gaps:"),
    ("runtime", "fatal exception", "FATAL EXCEPTION:"),
    ("runtime", "link error", "UnsatisfiedLinkError:"),
)


class Report:
    def __init__(self):
        self.checks = {name: {} for name, _, _ in RULES}

    def observe(self, line):
        new_event = False
        matched = False
        for name, event, marker in RULES:
            if marker in line:
                counts = self.checks[name]
                counts[event] = counts.get(event, 0) + 1
                matched = True
                new_event |= counts[event] == 1
        return matched, new_event

    def render(self, play=False):
        result = dict(title="Device Compatibility Report", version=1,
                      note="Counts are matching log lines. Empty means unobserved. "
                           "Service connection does not establish a Play Integrity verdict.",
                      checks=self.checks)
        if play:
            observed = self.checks["Play Integrity"]
            token = "not observed"
            if "token present" in observed:
                token = "app reported a token"
            if "token unavailable" in observed:
                token = "mixed results" if "token present" in observed else "app reported failure"
            result["play"] = dict(environment="Google Play AVD", standardService="discovered",
                                  token=token, serverVerdict="not observed")
        return json.dumps(result, indent=2) + "\n"

    def save(self, path):
        with tempfile.NamedTemporaryFile(mode="w", dir=path.parent, delete=False) as f:
            try:
                f.write(self.render())
                f.close()
                os.replace(f.name, path)
            finally:
                if os.path.exists(f.name):
                    os.unlink(f.name)


def launch(command):
    report = Report()
    dest = os.environ.get("APKSIM_DEVICE_REPORT")
    if dest:
        path = Path(dest).absolute()
        # Never overwrite an APK, a previous run, or a symlink supplied as the output.
        try:
            path.touch(mode=0o600, exist_ok=False)
        except OSError as error:
            sys.exit(f"Cannot create device report: {error}")
    else:
        fd, name = tempfile.mkstemp(prefix="apksim-device-", suffix=".json")
        os.close(fd)
        path = Path(name)
    report.save(path)
    print("[apksim] Device Compatibility Report:", path, file=sys.stderr)
    proc = subprocess.Popen(command, stderr=subprocess.PIPE)
    for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(sig, lambda num, frame: proc.send_signal(num))
    last_write = time.monotonic()
    dirty = False
    for raw in iter(lambda: proc.stderr.readline(65536), b""):
        sys.stderr.buffer.write(raw)
        sys.stderr.buffer.flush()
        matched, new_event = report.observe(raw.decode("utf8", "replace"))
        dirty |= matched
        if new_event or (dirty and time.monotonic() - last_write >= 2):
            try:
                report.save(path)
                dirty = False
                last_write = time.monotonic()
            except OSError as error:
                print("[apksim] report update failed:", error, file=sys.stderr)
                dirty = False
                for rest in iter(lambda: proc.stderr.read1(65536), b""):
                    sys.stderr.buffer.write(rest)
                break
    if dirty:
        try:
            report.save(path)
        except OSError as error:
            print("[apksim] final report failed:", error, file=sys.stderr)
    code = proc.wait()
    return code if code >= 0 else 128 - code


if __name__ == "__main__":
    if sys.argv[1:2] == ["--launch"] and len(sys.argv) > 2:
        sys.exit(launch(sys.argv[2:]))
    play = sys.argv[1:] == ["--play-log"]
    if not play and len(sys.argv) != 1:
        sys.exit("Usage: python3 scripts/device-report.py < launch.log")
    report = Report()
    for line in iter(lambda: sys.stdin.buffer.readline(65536), b""):
        report.observe(line.decode("utf8", "replace"))
    print(report.render(play=play), end="")
