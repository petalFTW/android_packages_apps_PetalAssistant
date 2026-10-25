#!/usr/bin/env python3
"""Capture CPU throughput and device snapshots; do not confuse bench depth with allocated app context."""
import argparse, json, pathlib, subprocess, time
p=argparse.ArgumentParser()
p.add_argument('--serial', required=True)
p.add_argument('--output', type=pathlib.Path, required=True)
p.add_argument('--threads', default='2,4,6')
p.add_argument('--depth', default='0')
p.add_argument('--repetitions', default='3')
a=p.parse_args(); a.output.mkdir(parents=True,exist_ok=True)
adb=['adb','-s',a.serial]
def shell(*args): return subprocess.run(adb+['shell',*args],capture_output=True,text=True,check=True).stdout
model='/data/local/tmp/petal-ai/Qwen3.5-4B-Q4_K_M.gguf'
expected='00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4'
assert shell('sha256sum',model).split()[0]==expected, 'Model checksum mismatch'
for name, cmd in [('properties',['getprop']),('memory',['cat','/proc/meminfo']),('thermal-before',['dumpsys','thermalservice']),('battery-before',['dumpsys','battery'])]:
    (a.output/(name+'.txt')).write_text(shell(*cmd))
cmd=adb+['shell','/data/local/tmp/petal-ai/llama-bench','-m',model,'-p','512','-n','128','-t',a.threads,'-d',a.depth,'-ngl','0','-b','512','-ub','128','-r',a.repetitions,'-o','json','--progress']
(a.output/'command.json').write_text(json.dumps(cmd))
start=time.monotonic()
with (a.output/'bench.json').open('w') as out, (a.output/'bench.stderr').open('w') as err:
    process=subprocess.Popen(cmd,stdout=out,stderr=err)
    samples=[]
    while process.poll() is None:
        try:
            pid=shell('pidof','llama-bench').strip().split()[0]
            snapshot=shell('dumpsys','meminfo',pid)
            samples.append({'elapsed_s':time.monotonic()-start,'pid':pid,'meminfo':snapshot,'battery':shell('dumpsys','battery')})
        except (subprocess.CalledProcessError,IndexError): pass
        time.sleep(2)
    (a.output/'samples.json').write_text(json.dumps(samples,indent=2))
    if process.returncode: raise SystemExit(process.returncode)
(a.output/'thermal-after.txt').write_text(shell('dumpsys','thermalservice'))
(a.output/'battery-after.txt').write_text(shell('dumpsys','battery'))
print(f'Benchmark completed in {time.monotonic()-start:.1f}s: {a.output}')
