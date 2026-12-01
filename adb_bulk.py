#!/usr/bin/env python3
"""Compile the same audited engine and run it as ADB shell (never as root)."""
import argparse
import datetime
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


def run(*args, **kwargs):
    """Use argument vectors; no user-supplied shell command strings."""
    return subprocess.run([str(arg) for arg in args], check=True, **kwargs)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apply', action='store_true', help='Explicitly request bulk changes')
    options = parser.parse_args()
    tools = {name: shutil.which(name) for name in ('adb', 'javac', 'd8')}
    for name, path in tools.items():
        if not path:
            parser.error(f'{name} is not on PATH')
    adb = tools['adb']
    # Pin the device once, including when ANDROID_SERIAL chooses among multiple devices.
    serial = run(adb, 'get-serialno', capture_output=True, text=True).stdout.strip()
    if not serial or serial == 'unknown':
        parser.error('Connect exactly one authorized device or set ANDROID_SERIAL')
    device = [adb, '-s', serial]
    uid = run(*device, 'shell', 'id', '-u', capture_output=True, text=True).stdout.strip()
    if uid != '2000':
        parser.error('ADB must run as shell UID 2000, not root')
    if options.apply:
        print('WARNING: applies to all configurable notification channels, including system apps.')
        print('No automatic undo. An independent preflight must pass.')
    base = Path(__file__).resolve().parent
    source = base / 'app/src/main/java/com/notifyeverything/Engine.java'
    token = os.urandom(16).hex()
    remote = f'/data/local/tmp/notify-everything-{token}.dex'
    with tempfile.TemporaryDirectory(prefix='notify-everything-') as tmp:
        classes = Path(tmp) / 'classes'
        dex = Path(tmp) / 'dex'
        classes.mkdir()
        dex.mkdir()
        run(tools['javac'], '--release', '8', '-d', classes, source)
        run(tools['d8'], '--min-api', '30', '--output', dex, *sorted(classes.rglob('*.class')))
        name = Path(f'notify-everything-{datetime.datetime.now():%Y%m%d-%H%M%S}-{token[:8]}.txt')
        try:
            run(*device, 'push', dex / 'classes.dex', remote)
            run(*device, 'shell', 'chmod', '400', remote)
            command = [*device, 'shell', f'CLASSPATH={remote}', 'app_process', '/system/bin',
                       'com.notifyeverything.Engine']
            if options.apply:
                command.append('--apply')
            # Exclusive creation; private diagnostic report is not echoed to the console.
            fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, 'w', encoding='utf-8') as log:
                run(*command, stdout=log, stderr=subprocess.STDOUT, text=True)
            print('Report saved:', name.resolve())
            print('Review the combined audit and all errors. Report may contain private identifiers.')
        finally:
            result = subprocess.run([*device, 'shell', 'rm', '-f', remote], check=False)
            if result.returncode:
                print('Warning: could not remove temporary device file:', remote)


if __name__ == '__main__':
    main()
