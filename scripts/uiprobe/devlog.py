#!/usr/bin/env python3
"""Continuous per-device logcat capture, one file per phone.

Why this exists. Every device session so far has read the log the same way: `logcat -c`,
do the thing, `logcat -d | grep`. That loses everything the grep did not match, and the
clear throws away whatever came before -- which is exactly how A13's mechanism stayed
unestablished: by the time a run looked interesting, the evidence for the run BEFORE it
was already gone. A file per device keeps the whole session.

Two things it does that `adb logcat > file` cannot.

  The app is force-stopped constantly -- `do: launch` force-stops, and so does every
  scenario. This re-attaches to the new process by POLLING the device's pid, which the
  first version of this script got wrong and is worth recording: `adb logcat --pid` does
  NOT exit when that process dies. It stays open and silently emits nothing, so a loop
  that waits for the stream to end waits forever, and the file sits there looking healthy
  while recording nothing -- the exact failure this was written to prevent. Measured
  2027-01-02 by force-stopping the app and watching the file stop growing.

  The 7a is the owner's personal phone. An unfiltered capture records every app's log,
  which is the same exposure the notification reader was scoped to avoid, so the main
  stream follows Jami's pid and nothing else. Native crash output (DEBUG, libc) cannot
  be pid-filtered -- a process that has died cannot be followed -- so it goes to a
  separate `.crash.log` with a tag allowlist, never the whole buffer.

Usage:
    devlog.py start [serial ...]     default: every attached device
    devlog.py status
    devlog.py stop [serial ...]      stops only what this script started, by pid
    devlog.py tail <serial> [n]

Files live in tmp/logs/, which is gitignored. Each is capped (see MAX_MB) and rotated
to .1 so an overnight run cannot fill the disk.
"""
import os
import signal
import subprocess
import sys
import time
from pathlib import Path

PKG = "net.jami.android"
HERE = Path(__file__).resolve().parent
LOGS = HERE.parent.parent / "tmp" / "logs"
MAX_MB = 200
# Native crash output: the process is gone, so --pid cannot reach it. Tag allowlist only,
# never `*:V` -- that would pull in every app on a personal phone.
CRASH_SPEC = ["DEBUG:V", "libc:F", "AndroidRuntime:E", "*:S"]


def devices():
    out = subprocess.run(["adb", "devices"], capture_output=True, text=True).stdout
    return [l.split()[0] for l in out.splitlines()[1:] if l.strip().endswith("device")]


def pidfile(serial, kind):
    return LOGS / f"{serial}.{kind}.pid"


def running(pid):
    try:
        os.kill(pid, 0)
        return True
    except (OSError, ProcessLookupError):
        return False


def read_pid(serial, kind):
    f = pidfile(serial, kind)
    if not f.exists():
        return None
    try:
        pid = int(f.read_text().strip())
    except ValueError:
        return None
    return pid if running(pid) else None


def follower_src(serial, path):
    """The loop that survives a force-stop, as a shell one-liner.

    Polls `pidof` rather than waiting for the logcat stream to end, because the stream
    does not end: `adb logcat --pid` outlives its process and goes quiet. So follow the
    pid, and when the device reports a different one (or none), kill the reader and
    re-attach. The marker lines make a restart legible in the file instead of an
    unexplained gap.
    """
    pidof = f'adb -s {serial} shell pidof {PKG} 2>/dev/null | tr -d "\\r" | cut -d" " -f1'
    return (
        f'while true; do '
        f'  p=$({pidof}); '
        f'  if [ -n "$p" ]; then '
        f'    echo "===== devlog: attached to pid $p at $(date +%H:%M:%S) =====" >> "{path}"; '
        f'    adb -s {serial} logcat --pid="$p" -v threadtime >> "{path}" 2>&1 & '
        f'    lc=$!; '
        f'    while true; do '
        f'      sleep 3; '
        f'      q=$({pidof}); '
        f'      if [ "$q" != "$p" ]; then kill $lc 2>/dev/null; break; fi; '
        f'      kill -0 $lc 2>/dev/null || break; '
        f'    done; '
        f'    echo "===== devlog: pid $p gone at $(date +%H:%M:%S) =====" >> "{path}"; '
        f'  fi; '
        f'  sleep 2; '
        f'done'
    )


def spawn(cmd):
    return subprocess.Popen(["bash", "-c", cmd], stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL, start_new_session=True).pid


def start(serials):
    LOGS.mkdir(parents=True, exist_ok=True)
    for s in serials:
        for kind in ("app", "crash"):
            if read_pid(s, kind):
                print(f"  {s} {kind}: already running (pid {read_pid(s, kind)})")
                continue
            path = LOGS / (f"{s}.log" if kind == "app" else f"{s}.crash.log")
            rotate(path)
            if kind == "app":
                pid = spawn(follower_src(s, path))
            else:
                spec = " ".join(CRASH_SPEC)
                pid = spawn(f'adb -s {s} logcat -v threadtime {spec} >> "{path}" 2>&1')
            pidfile(s, kind).write_text(str(pid))
            print(f"  {s} {kind}: started (pid {pid}) -> {path}")


def rotate(path):
    if path.exists() and path.stat().st_size > MAX_MB * 1024 * 1024:
        path.replace(path.with_suffix(path.suffix + ".1"))


def stop(serials):
    for s in serials:
        for kind in ("app", "crash"):
            pid = read_pid(s, kind)
            if not pid:
                print(f"  {s} {kind}: not running")
                continue
            # The follower is a bash loop that spawns adb; kill the group, not just the
            # shell, or the adb child keeps the file open and keeps writing.
            try:
                os.killpg(os.getpgid(pid), signal.SIGTERM)
            except OSError:
                try:
                    os.kill(pid, signal.SIGTERM)
                except OSError:
                    pass
            pidfile(s, kind).unlink(missing_ok=True)
            print(f"  {s} {kind}: stopped (pid {pid})")


def status():
    if not LOGS.exists():
        print("  nothing started yet")
        return
    seen = sorted({p.name.split(".")[0] for p in LOGS.glob("*.pid")} | set(devices()))
    for s in seen:
        for kind in ("app", "crash"):
            pid = read_pid(s, kind)
            path = LOGS / (f"{s}.log" if kind == "app" else f"{s}.crash.log")
            size = f"{path.stat().st_size/1024:.0f} KiB" if path.exists() else "-"
            print(f"  {s:20} {kind:6} {'running pid ' + str(pid) if pid else 'stopped':18} {size}")


def main():
    args = sys.argv[1:]
    cmd = args[0] if args else "status"
    rest = args[1:]
    if cmd == "start":
        start(rest or devices())
    elif cmd == "stop":
        stop(rest or sorted({p.name.split(".")[0] for p in LOGS.glob("*.pid")}))
    elif cmd == "status":
        status()
    elif cmd == "tail":
        path = LOGS / f"{rest[0]}.log"
        n = rest[1] if len(rest) > 1 else "40"
        subprocess.run(["tail", "-n", n, str(path)])
    else:
        raise SystemExit(__doc__)


if __name__ == "__main__":
    main()
