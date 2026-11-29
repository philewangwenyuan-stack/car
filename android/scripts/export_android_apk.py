#!/usr/bin/env python3
"""Export the successfully tested APKs and verify their signatures and metadata."""
from datetime import date
import hashlib
import json
import os
import sys
from pathlib import Path
import shutil
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/build/outputs/apk/prod/debug'
DEST = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else ROOT / 'artifacts'
SDK = Path(os.getenv('ANDROID_HOME') or os.getenv('ANDROID_SDK_ROOT') or ROOT / '.tools/sdk')
BUILD_TOOLS = SDK / 'build-tools/35.0.0'
APK_SIGNER = BUILD_TOOLS / ('apksigner.bat' if os.name == 'nt' else 'apksigner')
AAPT = BUILD_TOOLS / ('aapt2.exe' if os.name == 'nt' else 'aapt2')
ENV = os.environ.copy()
local_jdk = ROOT / '.tools/jdk-17.0.21+9'
if not ENV.get('JAVA_HOME') and local_jdk.is_dir():
    ENV['JAVA_HOME'] = str(local_jdk)


def main():
    log = ROOT / 'logs/build-final.log'
    if not log.is_file() or 'BUILD SUCCESSFUL' not in log.read_text(encoding='utf-8', errors='replace'):
        raise SystemExit(f'Successful build log required: {log}')
    if not APK_SIGNER.is_file() or not AAPT.is_file():
        raise SystemExit(f'Android SDK Build Tools 35.0.0 required: {BUILD_TOOLS}')
    tests = {}
    for module in ('core/mqtt', 'feature/monitor', 'feature/task'):
        reports = list((ROOT / module /
                        'build/test-results/testProdDebugUnitTest').glob('TEST-*.xml'))
        if not reports:
            raise SystemExit(f'Missing test reports: {module}')
        roots = [ET.parse(p).getroot() for p in reports]
        tests[module] = {key: sum(int(r.get(key, 0)) for r in roots)
                         for key in ('tests', 'failures', 'errors', 'skipped')}
        if tests[module]['failures'] or tests[module]['errors']:
            raise SystemExit(f'Tests failed: {module}')

    DEST.mkdir(parents=True, exist_ok=True)
    artifacts = []
    for abi in ('universal', 'arm64-v8a', 'armeabi-v7a'):
        target = DEST / f'transporter-relocalization-{abi}.apk'
        shutil.copy2(SOURCE / f'app-prod-{abi}-debug.apk', target)
        verification = subprocess.run(
            [str(APK_SIGNER), 'verify', '--verbose', str(target)],
            env=ENV, check=True, capture_output=True, text=True)
        (DEST / f'{abi}-signature.txt').write_text(verification.stdout)
        badging = subprocess.run([str(AAPT), 'dump', 'badging', str(target)],
                                 check=True, capture_output=True, text=True).stdout
        if "name='com.sinelynx.bricktransporter.relocalization'" not in badging:
            raise SystemExit('Unexpected application ID')
        (DEST / f'{abi}-metadata.txt').write_text(badging)
        artifacts.append(dict(file=target.name, bytes=target.stat().st_size,
                              sha256=hashlib.sha256(target.read_bytes()).hexdigest(),
                              signature_verified=True))
    report = dict(date=date.today().isoformat(), variant='prodDebug',
                  application_id='com.sinelynx.bricktransporter.relocalization',
                  tests=tests, artifacts=artifacts,
                  tablet_tested=False, real_vehicle_commands_sent=False,
                  build_log=str(log.relative_to(ROOT)))
    (DEST / 'verification.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
    (DEST / 'SHA256SUMS').write_text(''.join(f"{a['sha256']}  {a['file']}\n" for a in artifacts))
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
