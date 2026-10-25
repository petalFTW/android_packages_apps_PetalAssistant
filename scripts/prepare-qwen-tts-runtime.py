#!/usr/bin/env python3
"""Build a pinned, private CPU GGML runtime for the optional high-tier voice."""
import hashlib, json, os, pathlib, shutil, subprocess
root = pathlib.Path(__file__).resolve().parents[1]
source = root / 'third_party/qwen3-tts.cpp'
revision = '16bb5afcd06311031c72a8488f8d59660dc2fb46'
if not source.exists():
    subprocess.run(['git','clone','https://github.com/Danmoreng/qwen3-tts.cpp',str(source)],check=True)
    subprocess.run(['git','-C',str(source),'checkout','--detach',revision],check=True)
    subprocess.run(['git','-C',str(source),'submodule','update','--init','--recursive'],check=True)
if subprocess.check_output(['git','-C',str(source),'rev-parse','HEAD'],text=True).strip() != revision:
    raise SystemExit('Unexpected Qwen source revision')
ggml = subprocess.check_output(['git','-C',str(source/'ggml'),'rev-parse','HEAD'],text=True).strip()
if ggml != 'af97976c7810cdabb1863172f31c432dab767de7': raise SystemExit('Unexpected Qwen GGML revision')
patch = root/'scripts/qwen-tts-mobile.patch'
if subprocess.run(['git','-C',str(source),'apply','--reverse','--check',str(patch)],capture_output=True).returncode:
    subprocess.run(['git','-C',str(source),'apply',str(patch)],check=True)
if subprocess.check_output(['git','-C',str(source),'diff']) != patch.read_bytes(): raise SystemExit('Unexpected Qwen source changes')
if subprocess.check_output(['git','-C',str(source/'ggml'),'diff']): raise SystemExit('Unexpected Qwen GGML changes')
sdk = pathlib.Path(os.environ.get('ANDROID_HOME',str(pathlib.Path.home()/'Android/Sdk')))
build = root/'prebuilt/qwen-tts-build'
cmake = str(sdk/'cmake/3.22.1/bin/cmake')
subprocess.run([cmake,'-S',str(root/'app/src/main/cpp/qwen-runtime'),'-B',str(build),'-G','Ninja',
    '-DCMAKE_MAKE_PROGRAM='+str(sdk/'cmake/3.22.1/bin/ninja'),
    '-DCMAKE_TOOLCHAIN_FILE='+str(sdk/'ndk/28.2.13676358/build/cmake/android.toolchain.cmake'),
    '-DANDROID_ABI=arm64-v8a','-DANDROID_PLATFORM=android-28','-DANDROID_STL=c++_static',
    '-DPETAL_QWEN_SOURCE='+str(source)],check=True)
subprocess.run([cmake,'--build',str(build),'--target','petal_qwen_tts','-j','6'],check=True)
target = root/'qwen-runtime/arm64-v8a/libpetal_qwen_tts.so'
target.parent.mkdir(parents=True,exist_ok=True); shutil.copy2(build/'libpetal_qwen_tts.so',target)
metadata={'source_revision':revision,'ggml_revision':ggml,'patch_sha256':hashlib.sha256(patch.read_bytes()).hexdigest(),
    'binary_sha256':hashlib.sha256(target.read_bytes()).hexdigest(),'backend':'CPU','arch':'armv8.2-a+dotprod+i8mm','threads':4}
metadata['inputs'] = {str(p.relative_to(root)): hashlib.sha256(p.read_bytes()).hexdigest()
    for p in [patch, root/'app/src/main/cpp/qwen-runtime/CMakeLists.txt',root/'app/src/main/cpp/qwen-runtime/petal_qwen_jni.cpp',root/'app/src/main/cpp/qwen-runtime/exports.map']}
(target.parent.parent/'build.json').write_text(json.dumps(metadata,indent=2)+'\n')
