#!/usr/bin/env python3
import argparse, os, pathlib, shutil, subprocess, tempfile, datetime
p=argparse.ArgumentParser(); p.add_argument('--apply', action='store_true'); a=p.parse_args()
for name in ('adb','javac','d8'):
    if not shutil.which(name): p.error(name+' is not on PATH')
base=pathlib.Path(__file__).resolve().parent
src=base/'app/src/main/java/com/notifyeverything/Engine.java'
remote='/data/local/tmp/notify-everything-'+os.urandom(8).hex()+'.dex'
def run(*cmd):
    # d8 is a .bat file on Windows; subprocess handles it through the OS shell.
    subprocess.run(list(map(str,cmd)),check=True)
with tempfile.TemporaryDirectory() as t:
    t=pathlib.Path(t); classes=t/'classes'; classes.mkdir(); dex=t/'dex';dex.mkdir()
    run('javac','--release','8','-d',classes,src)
    run('d8','--min-api','30','--output',dex,*classes.rglob('*.class'))
    run('adb','get-state'); run('adb','push',dex/'classes.dex',remote)
    try:
        name='notify-everything-'+datetime.datetime.now().strftime('%Y%m%d-%H%M%S')+'.txt'
        cmd=['adb','shell','CLASSPATH='+remote,'app_process','/system/bin','com.notifyeverything.Engine']+(['--apply'] if a.apply else [])
        with open(name,'w',encoding='utf-8') as log:
            proc=subprocess.Popen(cmd,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding='utf-8',errors='replace')
            for line in proc.stdout: print(line,end=''); log.write(line)
            if proc.wait(): raise SystemExit('ADB process failed; see '+name)
        print('Report:',name)
    finally: subprocess.run(['adb','shell','rm','-f',remote],check=False)
