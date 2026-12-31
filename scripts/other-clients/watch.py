#!/usr/bin/env python3
"""Measures HDOS and the official client from outside, next to the frames that MangoHud writes.

  watch.py RECORDINGS       waits for clients started by measured.sh, ends when Bolt is closed
  watch.py --pid PID DIR    only threads.csv of any running program, such as RuneLite, until it ends or Ctrl+C

threads.csv, once a second: epoch, seconds, thread, name, cores it used, cores it waited for a free CPU.
load.csv comes from sample-load.py. start is when the first frame was written, as epoch.

Never writes down command lines: HDOS has the login session in its own.
"""
import glob, os, signal, subprocess, sys, time

HERE = os.path.dirname(os.path.realpath(__file__))
SCOPES = f'/sys/fs/cgroup/user.slice/user-{os.getuid()}.slice/user@{os.getuid()}.service/app.slice/app-flatpak-com.adamcake.Bolt-*.scope'
BOLT_STARTS = 60  # seconds it may take to appear


def read(path, mode='r'):
    try:
        with open(path, mode) as f:
            return f.read()
    except OSError:
        return '' if mode == 'r' else b''


def bolt_is_open():
    # Not just the scope: a crashed game can leave parts of Wine behind in it
    return any(read(f'/proc/{pid}/comm').strip() == 'bolt' for s in glob.glob(SCOPES) for pid in read(s + '/cgroup.procs').split())


def find(process):
    """The game's pid and the name of its scope."""
    for scope in glob.glob(SCOPES):
        for pid in read(scope + '/cgroup.procs').split():
            if read(f'/proc/{pid}/comm').strip() != process[:15]:
                continue
            # HDOS has a launcher in front of it that is Java too
            if process != 'java' or b'\0hdos.Main' in read(f'/proc/{pid}/cmdline', 'rb'):
                return int(pid), os.path.basename(scope)
    return None, None


def threads(pid):
    out = {}
    for t in glob.glob(f'/proc/{pid}/task/*'):
        v = read(t + '/schedstat').split()
        if len(v) == 3:
            out[os.path.basename(t)] = (int(v[0]) / 1e9, int(v[1]) / 1e9, read(t + '/comm').strip())
    return out


def sample(pid, folder):
    with open(folder + '/threads.csv', 'w', buffering=1) as f:
        f.write('epoch,seconds,thread,name,cores,waited\n')
        t0, before = time.time(), threads(pid)
        while True:
            time.sleep(1)
            t1, now = time.time(), threads(pid)
            if not now:
                return
            for t, (ran, waited, name) in now.items():
                old = before.get(t, (0.0, 0.0))
                cores = (ran - old[0]) / (t1 - t0)
                if cores >= 0.005:
                    f.write(f'{t0:.3f},{t1 - t0:.3f},{t},{name.replace(",", " ")},{cores:.3f},{(waited - old[1]) / (t1 - t0):.4f}\n')
            t0, before = t1, now


def measure(folder):
    process = read(folder + '/process').strip()
    end = time.time() + 600  # HDOS downloads itself at the first start
    pid = None
    while pid is None and time.time() < end:
        time.sleep(1)
        pid, scope = find(process)
    if pid is None:
        return
    load = subprocess.Popen([sys.executable, HERE + '/../sample-load.py', folder, scope])
    try:
        sample(pid, folder)
    finally:
        load.terminate()
        logs = [p for p in glob.glob(folder + '/*.csv') if os.path.basename(p) not in ('threads.csv', 'load.csv') and 'summary' not in os.path.basename(p)]
        if logs:
            # A copy of the file would lose the time it was made
            main = max(logs, key=os.path.getsize)
            born = subprocess.run(['stat', '-c', '%.6W', main], stdout=subprocess.PIPE, text=True).stdout.strip()
            try:
                if float(born) > 0:
                    with open(folder + '/start', 'w') as f:
                        f.write(born + '\n')
            except ValueError:
                pass


def stop(*_):
    raise SystemExit


signal.signal(signal.SIGTERM, stop)
if sys.argv[1:2] == ['--pid']:
    try:
        sample(int(sys.argv[2]), sys.argv[3])
    except KeyboardInterrupt:
        pass
    raise SystemExit
root, started = sys.argv[1], time.time()
seen = set(os.listdir(root))
measuring = set()
while time.time() - started < BOLT_STARTS or measuring or bolt_is_open():
    for name in sorted(set(os.listdir(root)) - seen):
        if os.path.exists(f'{root}/{name}/process'):
            seen.add(name)
            # A process each, as both clients can run at once
            child = os.fork()
            if child == 0:
                measure(f'{root}/{name}')
                os._exit(0)
            measuring.add(child)
    measuring = {c for c in measuring if os.waitpid(c, os.WNOHANG)[0] == 0}
    time.sleep(1)
