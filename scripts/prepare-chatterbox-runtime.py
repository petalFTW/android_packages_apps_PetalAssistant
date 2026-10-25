#!/usr/bin/env python3
"""Prepare the optional expressive voice source with a pinned mobile patch and existing verified ORT."""
import hashlib, pathlib, subprocess, zipfile
root = pathlib.Path(__file__).resolve().parents[1]
source = root / 'third_party/chatterboxcpp'
revision = '1a9a4fc00a6caa8c8bb9bee533225f40661e4220'
if not source.exists():
    subprocess.run(['git', 'clone', 'https://github.com/birdup000/chatterboxcpp', str(source)], check=True)
    subprocess.run(['git', '-C', str(source), 'checkout', '--detach', revision], check=True)
actual = subprocess.check_output(['git', '-C', str(source), 'rev-parse', 'HEAD'], text=True).strip()
if actual != revision: raise SystemExit('Unexpected Chatterbox source revision')
patch = root / 'scripts/chatterbox-mobile.patch'
if subprocess.run(['git', '-C', str(source), 'apply', '--reverse', '--check', str(patch)], capture_output=True).returncode:
    subprocess.run(['git', '-C', str(source), 'apply', str(patch)], check=True)
aar = root / 'third_party/downloads/full-ort.aar'
with aar.open('rb') as stream:
    if hashlib.file_digest(stream, 'sha256').hexdigest() != '22b8f3741ecb2566abfe9486b8dd040057536c3d020dc5de7e38e692275ea282': raise SystemExit('Unexpected ORT archive')
headers = root / 'third_party/chatterbox-ort/include'
headers.mkdir(parents=True, exist_ok=True)
with zipfile.ZipFile(aar) as archive:
    for name in archive.namelist():
        if name.startswith('headers/') and name.endswith('.h'): (headers / pathlib.Path(name).name).write_bytes(archive.read(name))
print(source)
