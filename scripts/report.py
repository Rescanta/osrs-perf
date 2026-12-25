#!/usr/bin/env python3
"""Report on a --perf recording, leaving out the time the machine was busy with other work.

  report.py [dir]          default: the newest recording
    --t3 0.5               T3 Code CPU use, in cores, that counts as busy
    --other 1.5            the same for everything else but OBS and the desktop
    --before 3 --after 10  seconds also left out around busy time (clocks and heat recover late)
    --slow-ms 25           a frame at least this long is slow
    --all                  leave nothing out
    --no-profile           skip the Flight Recorder part
"""
import argparse, bisect, csv, glob, os, shutil, struct, subprocess, tempfile
from datetime import datetime

ROOT = os.path.expanduser('~/.local/share/osrs-perf')
a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
a.add_argument('dir', nargs='?')
a.add_argument('--t3', type=float, default=0.5)
a.add_argument('--other', type=float, default=1.5)
a.add_argument('--before', type=float, default=3)
a.add_argument('--after', type=float, default=10)
a.add_argument('--slow-ms', type=float, default=25)
a.add_argument('--all', action='store_true')
a.add_argument('--no-profile', action='store_true')
o = a.parse_args()
d = o.dir or max((os.path.dirname(p) for p in glob.glob(ROOT + '/*/frames.bin')), default=None)
if not d:
    raise SystemExit('No recordings in ' + ROOT)


def num(x):
    try:
        return float(x)
    except (TypeError, ValueError):
        return 0.0


def merge(spans):
    out = []
    for s, e in sorted(spans):
        if out and s <= out[-1][1]:
            out[-1][1] = max(out[-1][1], e)
        else:
            out.append([s, e])
    return out


class Spans:
    def __init__(self, spans):
        self.s = merge(spans)
        self.starts = [x[0] for x in self.s]

    def hit(self, t, end):
        i = bisect.bisect_right(self.starts, end) - 1
        return i >= 0 and self.s[i][1] > t


load = []
if os.path.exists(d + '/load.csv'):
    with open(d + '/load.csv') as f:
        load = [r for r in csv.DictReader(f) if r.get('gpu_c') is not None]
busy, why = [], {'t3': 0.0, 'other': 0.0}
for r in load:
    t, dt = num(r['epoch']), num(r['seconds'])
    t3, other = num(r['t3']) >= o.t3, num(r['other']) >= o.other
    if t3 or other:
        busy.append((t - o.before, t + dt + o.after))
        why['t3' if t3 else 'other'] += dt
busy = Spans([] if o.all else busy)

state, since, away, loads = None, 0.0, [], []
with open(d + '/events.csv') as f:
    for line in f:
        p = line.strip().split(',')
        if len(p) != 3 or p[1] != 'state':
            continue
        t = int(p[0]) / 1e6
        if state == 'LOADING':
            loads.append((since, t + 1))
        elif state != 'LOGGED_IN':
            away.append((since, t))
        state, since = p[2], t
if state not in ('LOGGED_IN', 'LOADING'):
    away.append((since, float('inf')))
away, loads = Spans(away), Spans(loads)

clean, dirty, loading = [], [], []
with open(d + '/frames.bin', 'rb') as f:
    raw = f.read()
for us, wall, cpu, alloc in struct.iter_unpack('>qiii', raw[:len(raw) // 20 * 20]):
    t, e = us / 1e6, (us + wall) / 1e6
    if away.hit(t, e):
        continue
    row = (us, wall / 1000, cpu / 1000, alloc)
    if busy.hit(t, e):
        dirty.append(row)
    elif loads.hit(t, e):
        loading.append(row)
    else:
        clean.append(row)


def show(name, rows):
    if not rows:
        print(f'{name:<22} -')
        return
    w = sorted(r[1] for r in rows)
    c = sorted(r[2] for r in rows)
    n, secs = len(w), sum(w) / 1000
    if secs <= 0:
        print(f'{name:<22} -')
        return
    worst = w[-max(1, n // 100):]
    worst_sum = sum(worst)
    low1 = 1000 * len(worst) / worst_sum if worst_sum > 0 else 0.0
    slow = [r for r in rows if r[1] >= o.slow_ms]
    # Most of a slow frame spent computing on the client thread, or waiting for something
    bound = sum(1 for r in slow if r[2] >= 0.7 * r[1])
    print(f'{name:<22} {secs / 60:6.1f} {n / secs:7.1f} {low1:7.1f} '
          f'{w[n // 2]:7.1f} {w[int(n * .99)]:7.1f} {w[-1]:7.0f} {c[n // 2]:7.1f} {c[int(n * .99)]:7.1f} '
          f'{60 * len(slow) / secs:8.1f} {100 * bound / max(1, len(slow)):7.0f}%')


print(d)
print(f'\n{"":<22} {"min":>6} {"avg fps":>7} {"1% low":>7} {"med ms":>7} {"p99 ms":>7} {"max ms":>7} '
      f'{"cpu med":>7} {"cpu p99":>7} {"slow/min":>8} {"cpu-bound":>8}')
show('clean', clean)
show('around map loads', loading)
show('left out (busy)', dirty)
print(f'\nslow: {o.slow_ms:g} ms or more. cpu: client thread time per frame. cpu-bound: share of slow '
      'frames that were\nmostly client thread work, not waiting on the GPU, the frame limiter or other threads.')

if load:
    print(f'\nBusy: T3 Code {why["t3"] / 60:.1f} min, other programs {why["other"] / 60:.1f} min'
          + (' (kept: --all)' if o.all else f', left out in {len(busy.s)} stretch(es)'))
    for s, e in busy.s[:12]:
        print(f'  {datetime.fromtimestamp(s):%H:%M:%S} - {datetime.fromtimestamp(e):%H:%M:%S}')
    if len(busy.s) > 12:
        print(f'  ... and {len(busy.s) - 12} more')
    quiet = [r for r in load if not busy.hit(num(r['epoch']), num(r['epoch']) + num(r['seconds']))
             and not away.hit(num(r['epoch']), num(r['epoch']) + num(r['seconds']))]
    if quiet:
        def avg(k):
            return sum(num(r[k]) for r in quiet) / len(quiet)
        print(f'Clean time, on average: client {avg("client"):.1f} cores, T3 {avg("t3"):.2f}, OBS {avg("obs"):.2f}, '
              f'desktop {avg("desktop"):.2f}, other {avg("other"):.2f}\n'
              f'  GPU {avg("gpu_pct"):.0f}% busy at {avg("gpu_mhz"):.0f} MHz, CPU {avg("cpu_c"):.0f} C, '
              f'client threads kept waiting for a CPU {100 * avg("client_waited"):.1f}% of the time')

# At full clock the link should be at its best; without work both go down
slow = [r for r in load if r.get('gpu_link') == '1' and num(r['gpu_mhz']) >= 1500]
if len(slow) > 10:
    print(f'\nWARNING: for {len(slow) / 60:.1f} min, from {datetime.fromtimestamp(num(slow[0]["epoch"])):%H:%M:%S}, the graphics card was busy but '
          'connected at PCIe 1.\n  That alone halves the FPS: do not compare this time. Restarting the client brings it back. Why is not known: see link-drop-*.txt')

jfr = [p for p in [d + '/client.jfr'] if os.path.exists(p) and os.path.getsize(p)]
# After a crash the finished chunks are still in the repository
jfr = jfr or sorted(p for p in glob.glob(d + '/jfr/**/*.jfr', recursive=True) if os.path.getsize(p))
if clean and jfr and not o.no_profile:
    temurin = os.path.expanduser('~/.jdks/temurin-11/bin/java')
    java_home = os.path.join(os.environ['JAVA_HOME'], 'bin', 'java') if os.environ.get('JAVA_HOME') else None
    java = temurin if os.path.isfile(temurin) else (java_home if java_home and os.path.isfile(java_home) else shutil.which('java'))
    if not java:
        raise SystemExit('No java executable found for JFR analysis')
    with tempfile.TemporaryDirectory() as tmp:
        with open(tmp + '/w.csv', 'w') as f:
            for us, wall, _, _ in clean:
                f.write(f'{us},{us + int(wall * 1000)},{"slow" if wall >= o.slow_ms else "ok"}\n')
        print(flush=True)
        subprocess.run([java, os.path.join(os.path.dirname(os.path.realpath(__file__)), 'JfrFrames.java'),
                        tmp + '/w.csv', *jfr])
elif not jfr:
    print('\nNo profile yet: it is written when the client closes.')
