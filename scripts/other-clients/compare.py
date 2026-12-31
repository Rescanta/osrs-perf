#!/usr/bin/env python3
"""Puts recordings of different clients side by side: RuneLite's own and those of HDOS and the official client.

  compare.py NAME=RECORDING[@FROM-TO[,FROM-TO]] ...     times as 18:05 or 18:05:30
  compare.py --list                                     what there is

  RECORDING is a folder, or its name in ~/.local/share/osrs-perf/ or other-clients/ in there.
  Seconds in which other programs were busy are left out, with the limits of report.py; --all keeps them.
"""
import csv, glob, os, struct, sys
from datetime import datetime, timedelta

ROOT = os.path.expanduser('~/.local/share/osrs-perf')
T3, OTHER, BEFORE, AFTER = 0.5, 1.5, 3, 10


def num(x):
    try:
        return float(x)
    except (TypeError, ValueError):
        return 0.0


def rows(path):
    if not os.path.exists(path):
        return []
    with open(path) as f:
        return [r for r in csv.DictReader(f) if None not in r.values()]


def log_of(folder):
    """MangoHud's file with a line for each frame."""
    logs = [p for p in glob.glob(folder + '/*.csv') if os.path.basename(p) not in ('threads.csv', 'load.csv') and 'summary' not in os.path.basename(p)]
    return max(logs, key=os.path.getsize, default=None)


def frames(folder):
    """(end of the frame as epoch, its length in ms, the client thread's CPU in ms or None)"""
    if os.path.exists(folder + '/frames.bin'):
        with open(folder + '/frames.bin', 'rb') as f:
            raw = f.read()
        return [((us + wall) / 1e6, wall / 1000, cpu / 1000) for us, wall, cpu, _ in struct.iter_unpack('>qiii', raw[:len(raw) // 20 * 20])]
    log = log_of(folder)
    if not log:
        raise SystemExit(f'No frames in {folder}')
    start = 0.0
    if os.path.exists(folder + '/start'):
        with open(folder + '/start') as f:
            start = num(f.read())
    if start <= 0:
        start = datetime.strptime(log[-23:-4], '%Y-%m-%d_%H-%M-%S').timestamp()
    out, first = [], None
    with open(log) as f:
        next(f), next(f)
        for r in csv.DictReader(f):
            if r.get('elapsed') is None:
                continue
            at = num(r['elapsed']) / 1e9
            first = at if first is None else first
            out.append((start + at - first, num(r['frametime']), None))
    return out


def find(name):
    for d in (name, f'{ROOT}/{name}', f'{ROOT}/other-clients/{name}'):
        if os.path.isdir(d):
            return d.rstrip('/')
    raise SystemExit(f'No recording {name}')


def spans(text, day):
    """Clock times to epoch. One before the recording's start means the next day."""
    out = []
    for part in text.split(','):
        ends = []
        for t in part.split('-'):
            h, m, s = (t + ':00').split(':')[:3]
            at = day.replace(hour=int(h), minute=int(m), second=int(s), microsecond=0)
            if at < day - timedelta(minutes=1):
                at += timedelta(days=1)
            ends.append(at.timestamp())
        out.append(tuple(ends))
    return out


def inside(t, parts):
    return any(s <= t < e for s, e in parts)


def read(name, spec, keep):
    where, _, when = spec.partition('@')
    d = find(where)
    fr = frames(d)
    if not fr:
        raise SystemExit(f'{d} has no frames yet')
    parts = spans(when, datetime.fromtimestamp(fr[0][0])) if when else [(fr[0][0], fr[-1][0])]
    load = rows(d + '/load.csv')
    busy = set()
    for r in load:
        if not keep and (num(r['t3']) >= T3 or num(r['other']) >= OTHER):
            t = int(num(r['epoch']))
            busy.update(range(t - BEFORE, t + 1 + AFTER))
    fr = [f for f in fr if inside(f[0], parts) and int(f[0]) not in busy]
    load = [r for r in load if inside(num(r['epoch']), parts) and int(num(r['epoch'])) not in busy]
    threads = [r for r in rows(d + '/threads.csv') if inside(num(r['epoch']), parts) and int(num(r['epoch'])) not in busy]
    if not fr:
        raise SystemExit(f'{name}: nothing left. The time is wrong, or other programs were busy all along (--all)')
    ms = sorted(f[1] for f in fr)
    secs = sum(ms) / 1000
    worst = ms[-max(1, len(ms) // 100):]
    out = {'minutes': f'{secs / 60:.1f}', 'FPS': f'{len(ms) / secs:.0f}', '1% low': f'{1000 * len(worst) / sum(worst):.0f}',
           'median ms': f'{ms[len(ms) // 2]:.2f}', '99th ms': f'{ms[int(len(ms) * .99)]:.1f}', 'worst ms': f'{ms[-1]:.0f}',
           '20 ms or more, a minute': f'{60 * sum(m >= 20 for m in ms) / secs:.1f}',
           '25 ms or more, a minute': f'{60 * sum(m >= 25 for m in ms) / secs:.1f}'}
    log = None if os.path.exists(d + '/frames.bin') else log_of(d)
    if log:
        with open(log) as f:
            next(f)
            out['drawn by'] = next(f).split(',')[2].split('/')[0].replace(' Laptop GPU', '').replace('GeForce ', '').strip()
    if load:
        def avg(k):
            return sum(num(r[k]) for r in load) / len(load)
        out['CPU cores used'] = f'{avg("client"):.2f}'
        out['CPU ms a frame, all threads'] = f'{1000 * avg("client") * secs / len(ms):.1f}'
        out['waited for a CPU'] = f'{100 * avg("client_waited"):.1f}%'
        out['graphics card busy'] = f'{avg("gpu_pct"):.0f}%'
        out['its ms a frame'] = f'{10 * avg("gpu_pct") * secs / len(ms):.2f}'
        out['its MHz / W'] = f'{avg("gpu_mhz"):.0f} / {avg("gpu_w"):.0f}'
        out['CPU MHz'] = f'{avg("max_mhz"):.0f}'
        out['OBS cores'] = f'{avg("obs"):.2f}'
        out['PCIe'] = '/'.join(sorted({r['gpu_link'] for r in load}))
    top = {}
    for r in threads:
        k = (r['name'], r['thread'])
        top[k] = top.get(k, 0.0) + num(r['cores']) * num(r['seconds'])
    total = max(1, len({r['epoch'] for r in threads}))
    top = sorted(((c / total, n) for (n, _), c in top.items()), reverse=True)
    if top:
        out['busiest thread'] = f'{100 * top[0][0]:.0f}%'
        out['threads over 10%'] = str(sum(c >= 0.1 for c, _ in top))
    elif fr[0][2] is not None:
        out['busiest thread'] = f'{100 * sum(f[2] for f in fr) / 1000 / secs:.0f}%'
    return out, top


def table(cols):
    keys = list(dict.fromkeys(k for _, c, _ in cols for k in c))
    wide = [max(9, len(n), *(len(c.get(k, '-')) for k in keys)) for n, c, _ in cols]
    print(' ' * 29 + '  '.join(n.rjust(w) for (n, _, _), w in zip(cols, wide)))
    for k in keys:
        print(f'{k:<29}' + '  '.join(c.get(k, '-').rjust(w) for (_, c, _), w in zip(cols, wide)))
    for n, _, top in cols:
        if top:
            print(f'\n{n}, share of a core by thread: ' + ', '.join(f'{name} {100 * c:.0f}%' for c, name in top[:10] if c >= 0.02))


args = sys.argv[1:]
keep = '--all' in args
args = [a for a in args if a != '--all']
if args == ['--list']:
    for d in sorted(glob.glob(ROOT + '/2*') + glob.glob(ROOT + '/other-clients/2*'), key=os.path.basename):
        log = d + '/frames.bin' if os.path.exists(d + '/frames.bin') else log_of(d)
        if log:
            print(f'{os.path.basename(d):<32} until {datetime.fromtimestamp(os.path.getmtime(log)):%H:%M:%S}  {os.path.getsize(log) / 1e6:.0f} MB')
elif args and all('=' in a for a in args):
    table([(n, *read(n, spec, keep)) for n, spec in (a.split('=', 1) for a in args)])
    print('\nms are times between two finished frames. 1% low: FPS of the slowest hundredth of the frames.')
else:
    print(__doc__)
