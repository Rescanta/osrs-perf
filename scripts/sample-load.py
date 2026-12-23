#!/usr/bin/env python3
"""Once a second, write what else the machine was doing: load.csv next to the frames.

  sample-load.py <perf-dir> <client unit>

CPU figures are in cores (1.0 = one logical CPU busy) and come from cgroup counters, so
short-lived compiler processes count too. t3 is everything T3 Code and its agents run.
Stops when the client's unit is gone.
"""
import glob, os, subprocess, sys, threading, time

out_dir, unit = sys.argv[1:3]
uid = os.getuid()
USER = f'/sys/fs/cgroup/user.slice/user-{uid}.slice/user@{uid}.service'
APP = USER + '/app.slice'
CLIENT = f'{APP}/{unit}.service'
HZ = os.sysconf('SC_CLK_TCK')
gpu = ['', '', '', '']


def usage(path):
    try:
        with open(path + '/cpu.stat') as f:
            return int(f.readline().split()[1]) / 1e6
    except (OSError, ValueError, IndexError):
        return None


def total():
    with open('/proc/stat') as f:
        v = [int(x) for x in f.readline().split()[1:9]]
    return (sum(v) - v[3] - v[4]) / HZ  # all but idle and iowait


def waited():
    """Seconds in which some client thread was ready to run but had no CPU."""
    try:
        with open(CLIENT + '/cpu.pressure') as f:
            return int(f.readline().rsplit('total=', 1)[1]) / 1e6
    except (OSError, IndexError):
        return 0.0


def number(path, scale=1.0):
    try:
        with open(path) as f:
            return int(f.read()) / scale
    except (OSError, ValueError, TypeError):
        return 0


def groups():
    g = {}
    for d in glob.glob(APP + '/*/') + [USER + '/session.slice/']:
        d = d.rstrip('/')
        u = usage(d)
        if u is not None:
            g[d] = u
    return g


def kind(path):
    n = os.path.basename(path).lower().replace('\\x2d', '-')
    if path == CLIENT:
        return 'client'
    if 't3code' in n or 't3-code' in n:
        return 't3'
    if 'obs' in n.replace('-', '.').split('.') or 'obsproject' in n:
        return 'obs'
    if n == 'session.slice':
        return 'desktop'
    return 'other'


def watch_gpu():
    try:
        p = subprocess.Popen(
            ['nvidia-smi', '--query-gpu=utilization.gpu,clocks.gr,power.draw,temperature.gpu',
             '--format=csv,noheader,nounits', '-l', '1'], stdout=subprocess.PIPE, text=True)
    except OSError:
        return
    for line in p.stdout:
        gpu[:] = [x.strip() for x in line.split(',')][:4]


temp = next((p.replace('name', 'temp1_input') for p in glob.glob('/sys/class/hwmon/*/name')
             if open(p).read().strip() == 'coretemp'), None)
freqs = glob.glob('/sys/devices/system/cpu/cpu[0-9]*/cpufreq/scaling_cur_freq')
threading.Thread(target=watch_gpu, daemon=True).start()

for _ in range(50):
    if os.path.isdir(CLIENT):
        break
    time.sleep(0.1)

with open(out_dir + '/load.csv', 'w', buffering=1) as f:
    f.write('epoch,seconds,total,client,t3,obs,desktop,other,top_other,client_waited,'
            'max_mhz,cpu_c,gpu_pct,gpu_mhz,gpu_w,gpu_c\n')
    t0, all0, g0, w0 = time.time(), total(), groups(), waited()
    while os.path.isdir(CLIENT):
        time.sleep(1)
        t1, all1, g1, w1 = time.time(), total(), groups(), waited()
        dt = t1 - t0
        sums = dict.fromkeys(('client', 't3', 'obs', 'desktop', 'other'), 0.0)
        top = ('', 0.0)
        for path, u in g1.items():
            cores = max(0.0, u - g0.get(path, 0.0 if path not in g0 else u)) / dt
            k = kind(path)
            sums[k] += cores
            if k == 'other' and cores > top[1]:
                top = (os.path.basename(path), cores)
        busy = (all1 - all0) / dt
        # Whatever has no app group: system services, kernel threads, terminals elsewhere
        sums['other'] = max(0.0, busy - sum(v for k, v in sums.items() if k != 'other'))
        mhz = max((number(p, 1000) for p in freqs), default=0)
        f.write(','.join([f'{t0:.3f}', f'{dt:.3f}', f'{busy:.2f}']
                         + [f'{sums[k]:.2f}' for k in ('client', 't3', 'obs', 'desktop', 'other')]
                         + [top[0].replace(',', ' '), f'{max(0.0, w1 - w0) / dt:.4f}', f'{mhz:.0f}',
                            f'{number(temp, 1000):.0f}'] + gpu) + '\n')
        t0, all0, g0, w0 = t1, all1, g1, w1
