#!/usr/bin/env python3
"""Run a staged Qwen/Kokoro benchmark and sample both app processes without logging prompts."""
import argparse, json, pathlib, subprocess, time
p=argparse.ArgumentParser(); p.add_argument('--serial',required=True); p.add_argument('--mode',choices=['qwen','kokoro','stt'],required=True); p.add_argument('--context',type=int,choices=[4096,8192],default=4096); p.add_argument('--seconds',type=int,default=90); p.add_argument('--output',type=pathlib.Path,required=True); a=p.parse_args()
a.output.mkdir(parents=True,exist_ok=True)
adb=['adb','-s',a.serial]; package='org.petalos.assistant'
def shell(*args): return subprocess.run(adb+['shell',*args],capture_output=True,text=True,check=True).stdout
(a.output/'power-before.txt').write_text(shell('dumpsys','power'))
shell('input','keyevent','KEYCODE_WAKEUP')
shell('am','force-stop',package)
log=subprocess.Popen(adb+['logcat','-v','monotonic','-T','1','PetalBench:I','AndroidRuntime:E','Native:W','libc:F','*:S'],stdout=(a.output/'events.log').open('w'))
try:
    shell('am','start','-n',package+'/org.petalos.assistant.BenchmarkActivity','--es','benchmark',a.mode,'--ei','context',str(a.context))
    start=time.monotonic(); samples=[]
    while time.monotonic()-start < a.seconds:
        sample={'elapsed_s':time.monotonic()-start}
        for name in [package,package+':ai']:
            sample[name]=shell('dumpsys','meminfo',name)
        sample['battery']=shell('dumpsys','battery'); sample['power']=shell('dumpsys','power'); samples.append(sample)
        time.sleep(2)
    (a.output/'samples.json').write_text(json.dumps(samples,indent=2))
    (a.output/'thermal-after.txt').write_text(shell('dumpsys','thermalservice'))
finally:
    log.terminate(); log.wait(timeout=10)

events=(a.output/'events.log').read_text()
required={'qwen':'ttft_ms=', 'kokoro':'kokoro_words=100 elapsed_ms=', 'stt':'ready=true'}[a.mode]
if required not in events:
    (a.output/'exit-info.txt').write_text(shell('dumpsys','activity','exit-info',package))
    raise SystemExit('Benchmark did not complete; inspect events.log and exit-info.txt')
