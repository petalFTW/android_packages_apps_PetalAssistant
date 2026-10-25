#!/usr/bin/env python3
"""Download only the pinned Qwen pack, verify before activation, preserve the prior file on failure."""
import argparse, hashlib, json, pathlib, urllib.request
root=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser(); p.add_argument('directory',type=pathlib.Path); a=p.parse_args()
pack=json.loads((root/'runtime.lock.json').read_text())['qwen']; a.directory.mkdir(parents=True,exist_ok=True)
target=a.directory/pack['file']; part=target.with_suffix(target.suffix+'.part')
def valid(path):
    return path.exists() and path.stat().st_size == pack['bytes'] and hashlib.file_digest(path.open('rb'),'sha256').hexdigest() == pack['sha256']
if valid(target): print(target); raise SystemExit(0)
url=f"https://huggingface.co/{pack['repo']}/resolve/{pack['revision']}/{pack['file']}"
with urllib.request.urlopen(url,timeout=120) as response, part.open('wb') as output:
    while chunk:=response.read(1024*1024): output.write(chunk)
if not valid(part): raise SystemExit('Downloaded model failed size/SHA-256 validation; existing model preserved')
part.replace(target); print(target)
