#!/usr/bin/env python3
"""Recreate the macOS native-library symlinks in lib-macos/.

The macOS daemon is built in its own checkout (a git worktree of the iOS daemon at the same
revision, see doc/plan_macos.md, M1), so lib-macos/ links to:

    <daemon>/build-macos-arm64/libjami-core.a
    <daemon>/contrib/arm64-apple-darwin*/lib/*.a        (every contrib archive, discovered)
    lib/libJamiBridge_macos.a                           (built by build-jamibridge.sh --macos-only)

    JAMI_DAEMON_MACOS   path to that daemon checkout
                        (default: a sibling of this repository named jami-daemon-macos)

Only symlinks are removed from lib-macos/; anything else there is left alone.
"""

import os
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
CINTEROP = REPO_ROOT / 'shared' / 'src' / 'nativeInterop' / 'cinterop'
MACOS_LIB = CINTEROP / 'lib-macos'
BRIDGE_LIB = CINTEROP / 'lib' / 'libJamiBridge_macos.a'

daemon = Path(
    os.environ.get('JAMI_DAEMON_MACOS', REPO_ROOT.parent / 'jami-daemon-macos')
).expanduser()


def main() -> int:
    core = daemon / 'build-macos-arm64' / 'libjami-core.a'
    # The contrib folder name embeds the host's Darwin version (arm64-apple-darwin25.6.0).
    contribs = sorted(p for p in (daemon / 'contrib').glob('arm64-apple-darwin*') if (p / 'lib').is_dir())
    missing = [str(p) for p in (core, BRIDGE_LIB) if not p.is_file()]
    if missing or len(contribs) != 1:
        for m in missing:
            print(f'missing: {m}')
        if len(contribs) != 1:
            print(f'expected exactly one contrib/arm64-apple-darwin*/lib in {daemon}, found {len(contribs)}')
        return 1

    archives = sorted((contribs[0] / 'lib').glob('*.a'))
    MACOS_LIB.mkdir(exist_ok=True)
    removed = 0
    for entry in MACOS_LIB.iterdir():
        if entry.is_symlink():
            entry.unlink()
            removed += 1

    for src in [core, BRIDGE_LIB, *archives]:
        (MACOS_LIB / src.name).symlink_to(src)

    print(f'daemon: {daemon}')
    print(f'removed {removed} old symlinks, created {len(archives) + 2}')
    print(f'  libjami-core.a, libJamiBridge_macos.a, {len(archives)} contrib archives')
    return 0


if __name__ == '__main__':
    sys.exit(main())
