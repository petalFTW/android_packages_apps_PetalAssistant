#!/usr/bin/env python3
"""Fetch the measured voice pack snapshot to host storage; activate each file only after SHA-256 verification."""
import argparse,hashlib,json,pathlib,subprocess
root=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser();p.add_argument('pack',choices=['moonshine','moonshine.medium','kokoro','zipvoice','chatterbox','qwen.tts','supertonic']);p.add_argument('directory',type=pathlib.Path);a=p.parse_args()
manifest=json.loads((root/(a.pack+'.assets.lock.json')).read_text())
for entry in manifest['files']:
    name=entry.get('file',entry.get('name'));relative=pathlib.Path(name)
    if relative.is_absolute() or '..' in relative.parts:raise SystemExit('Invalid pack path')
    target=a.directory/relative;target.parent.mkdir(parents=True,exist_ok=True)
    def valid(path):
        if not path.is_file():return False
        with path.open('rb') as stream:return hashlib.file_digest(stream,'sha256').hexdigest()==entry['sha256']
    if not valid(target):
        part=target.with_suffix(target.suffix+'.part')
        url=entry.get('url','https://download.moonshine.ai/tts/'+name)
        subprocess.run(['curl','-fsSL','--retry','3','-o',str(part),url],check=True)
        if not valid(part):raise SystemExit('Pack checksum mismatch: '+name)
        part.replace(target)
    print(target)
