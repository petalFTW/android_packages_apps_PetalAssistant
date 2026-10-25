#!/usr/bin/env python3
"""Repackage Moonshine 0.1.5 with full ORT 1.25.0; the upstream reduced build lacks G2P QLinearMatMul."""
import hashlib, pathlib, urllib.request, zipfile, xml.etree.ElementTree as ET
root=pathlib.Path(__file__).resolve().parents[1]
cache=root/'third_party/downloads';cache.mkdir(parents=True,exist_ok=True)
artifacts=[
('moonshine.aar','ai/moonshine/moonshine-voice/0.1.5/moonshine-voice-0.1.5.aar','ee2d95c21150683c743db8f3aef66281fd5408bcefc94be3ca1d2545ada1f571'),
('moonshine.pom','ai/moonshine/moonshine-voice/0.1.5/moonshine-voice-0.1.5.pom','7d3139c1bf92df6892bbb4e393d50712863179c3df04d4c2978fd485d45154e4'),
('full-ort.aar','com/microsoft/onnxruntime/onnxruntime-android/1.25.0/onnxruntime-android-1.25.0.aar','22b8f3741ecb2566abfe9486b8dd040057536c3d020dc5de7e38e692275ea282')]
for name,url,expected in artifacts:
    target=cache/name
    if not target.exists():
        with urllib.request.urlopen('https://repo.maven.apache.org/maven2/'+url,timeout=120) as response:
            target.write_bytes(response.read())
    if hashlib.sha256(target.read_bytes()).hexdigest()!=expected: raise SystemExit(f'Checksum mismatch: {target}')
version='0.1.5-petal-ort1250'
repo=root/'third_party/maven/ai/moonshine/moonshine-voice'/version;repo.mkdir(parents=True,exist_ok=True)
output=repo/f'moonshine-voice-{version}.aar'
with zipfile.ZipFile(cache/'moonshine.aar') as upstream, zipfile.ZipFile(cache/'full-ort.aar') as full, zipfile.ZipFile(output,'w',compression=zipfile.ZIP_DEFLATED) as patched:
    for entry in upstream.infolist():
        if entry.filename.endswith('/libonnxruntime.so'):
            renamed = entry.filename.replace('libonnxruntime.so', 'libpetal_onnxruntime.so')
            patched.writestr(renamed, full.read(entry.filename))
        else:
            patched.writestr(entry, upstream.read(entry))
    # Preserve Microsoft's runtime notice in addition to Moonshine's POM license.
    patched.writestr('META-INF/PETAL-ORT-PROVENANCE.txt','Full ONNX Runtime Android 1.25.0 from Microsoft, MIT license. Original Moonshine native libraries unchanged.\n')
ET.register_namespace('','http://maven.apache.org/POM/4.0.0')
pom=ET.fromstring((cache/'moonshine.pom').read_bytes());pom.find('{http://maven.apache.org/POM/4.0.0}version').text=version
ET.ElementTree(pom).write(repo/f'moonshine-voice-{version}.pom',encoding='utf-8',xml_declaration=True)
print(output)
