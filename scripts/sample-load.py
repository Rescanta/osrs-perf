#!/usr/bin/env python3
"""Once a second, write what else the machine was doing: load.csv next to the frames.

  sample-load.py <perf-dir> <client unit>       a service, or a scope with .scope at the end

CPU figures are in cores (1.0 = one logical CPU busy) and come from cgroup counters, so
short-lived compiler processes count too. t3 is everything T3 Code and its agents run. gpu_link is the
PCIe generation the graphics card is connected at right now; it goes down when there is nothing to do.
Stops when the client's unit is gone.

Now and then the link stays down while the card is working, which halves the FPS until the client is
restarted. Then a desktop notification says so, and link-drop-<time>.txt gets what was running in the 90 seconds
before. That file has command lines and the system log in it: do not share it unread. HDOS has the login session in its
command line, that is left out.
"""
import collections, glob, os, re, subprocess, sys, threading, time

out_dir, unit = sys.argv[1:3]
uid = os.getuid()
USER = f'/sys/fs/cgroup/user.slice/user-{uid}.slice/user@{uid}.service'
APP = USER + '/app.slice'
CLIENT = f'{APP}/{unit}' if unit.endswith('.scope') else f'{APP}/{unit}.service'
SERVICES = '/sys/fs/cgroup/system.slice/*/'
HZ = os.sysconf('SC_CLK_TCK')
gpu = ['', '', '', '', '']
more = ['', '', '']  # highest PCIe generation, performance state, memory clock
gpu_lock = threading.Lock()
drop_lock = threading.Lock()
WORKING_MHZ = 1500  # the card only clocks this high when it has work, and then the link should be at its best
STUCK_AFTER = 5  # seconds
REMIND_AFTER = 600
past = collections.deque(maxlen=90)  # one entry a second, for link-drop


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


def groups(dirs=(APP + '/*/', USER + '/session.slice/')):
    g = {}
    for d in [d for pattern in dirs for d in glob.glob(pattern)]:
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
            ['nvidia-smi', '--query-gpu=utilization.gpu,clocks.gr,power.draw,temperature.gpu,pcie.link.gen.current,'
             'pcie.link.gen.max,pstate,clocks.mem',
             '--format=csv,noheader,nounits', '-l', '1'], stdout=subprocess.PIPE, text=True)
    except OSError:
        return
    for line in p.stdout:
        v = [x.strip() for x in line.split(',')]
        if len(v) >= 8:
            with gpu_lock:
                gpu[:], more[:] = v[:5], v[5:8]


def link_is_low(g, m):
    """The card works but its link is not at its best. False if the card does not tell."""
    try:
        return int(g[4]) < int(m[0]) and float(g[1]) >= WORKING_MHZ
    except (ValueError, IndexError):
        return False


def tell(text):
    try:
        subprocess.run(['notify-send', '-a', 'RuneLite Dev', '-i', 'runelite-dev', 'RuneLite: half the FPS', text], timeout=10)
    except (OSError, subprocess.SubprocessError):
        pass


def output(*cmd):
    try:
        out = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors='replace', timeout=20).stdout
    except (OSError, subprocess.SubprocessError) as e:
        out = f'{e}\n'
    out = re.sub(r'(JX_\w+=)\S+', r'\1(left out)', out)
    return f'\n== {" ".join(cmd)}\n' + ''.join(line[:240] + '\n' for line in out.splitlines())


def save_drop(name, since, rows, link):
    """What was running when the link went down."""
    def clock(t):
        return time.strftime('%H:%M:%S', time.localtime(t)) + f'{t % 1:.1f}'[1:]
    text = [f'The link of the graphics card went down to PCIe {link[0]} of {link[1]} at about {clock(since)}\n',
            '\n== Each second: link, state, MHz, memory MHz, busy %, W | cores used, most first\n']
    for t, g, m, used in rows:
        text.append(f'{clock(t)} {g[4]} {m[1]} {g[1]} {m[2]} {g[0]}% {g[2]} | '
                    + ', '.join(f'{n} {c:.2f}' for n, c in sorted(used.items(), key=lambda x: -x[1])) + '\n')
    text.append(output('nvidia-smi'))
    text.append(output('nvidia-smi', '-q'))
    text.append(output('ps', '-ewwo', 'pid,ppid,lstart,time,pcpu,args', '--sort=-start_time'))
    text.append(output('journalctl', '--no-pager', '-o', 'short-precise', '--since', f'@{since - 120:.0f}'))
    with drop_lock:
        with open(os.open(name, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600), 'a') as f:
            f.writelines(text)


def find_cpu_temp():
    for p in glob.glob('/sys/class/hwmon/*/name'):
        try:
            with open(p) as f:
                if f.read().strip() in ('coretemp', 'k10temp', 'zenpower'):
                    return p.replace('name', 'temp1_input')
        except OSError:
            continue
    return None


temp = find_cpu_temp()
freqs = glob.glob('/sys/devices/system/cpu/cpu[0-9]*/cpufreq/scaling_cur_freq')
threading.Thread(target=watch_gpu, daemon=True).start()

for _ in range(50):
    if os.path.isdir(CLIENT):
        break
    time.sleep(0.1)

with open(out_dir + '/load.csv', 'w', buffering=1) as f:
    f.write('epoch,seconds,total,client,t3,obs,desktop,other,top_other,client_waited,'
            'max_mhz,cpu_c,gpu_pct,gpu_mhz,gpu_w,gpu_c,gpu_link\n')
    t0, all0, g0, w0 = time.time(), total(), groups(), waited()
    s0 = groups([SERVICES])
    low, told, drop, drop_thread = 0, 0.0, None, None
    while os.path.isdir(CLIENT):
        time.sleep(1)
        t1, all1, g1, w1 = time.time(), total(), groups(), waited()
        dt = t1 - t0
        sums = dict.fromkeys(('client', 't3', 'obs', 'desktop', 'other'), 0.0)
        top = ('', 0.0)
        used = {}
        for path, u in g1.items():
            cores = max(0.0, u - g0.get(path, 0.0 if path not in g0 else u)) / dt
            k = kind(path)
            sums[k] += cores
            if cores >= 0.01:
                used[os.path.basename(path)] = cores
            if k == 'other' and cores > top[1]:
                top = (os.path.basename(path), cores)
        busy = (all1 - all0) / dt
        # Whatever has no app group: system services, kernel threads, terminals elsewhere
        sums['other'] = max(0.0, busy - sum(v for k, v in sums.items() if k != 'other'))
        mhz = max((number(p, 1000) for p in freqs), default=0)
        with gpu_lock:
            g, m = list(gpu), list(more)
        f.write(','.join([f'{t0:.3f}', f'{dt:.3f}', f'{busy:.2f}']
                         + [f'{sums[k]:.2f}' for k in ('client', 't3', 'obs', 'desktop', 'other')]
                         + [top[0].replace(',', ' '), f'{max(0.0, w1 - w0) / dt:.4f}', f'{mhz:.0f}',
                            f'{number(temp, 1000):.0f}'] + g) + '\n')
        s1 = groups([SERVICES])
        for path, u in s1.items():
            cores = max(0.0, u - s0.get(path, u)) / dt
            if cores >= 0.01:
                used[os.path.basename(path)] = cores
        past.append((t1, g, m, used))
        low = low + 1 if link_is_low(g, m) else 0
        if low == STUCK_AFTER and drop is None:
            since = t1 - STUCK_AFTER + 1
            drop = f'{out_dir}/link-drop-{time.strftime("%H-%M-%S", time.localtime(since))}.txt'
            drop_thread = threading.Thread(target=save_drop, args=(drop, since, list(past), (g[4], m[0])))
            drop_thread.start()
        if low >= STUCK_AFTER and t1 - told > REMIND_AFTER:
            told = t1
            threading.Thread(target=tell, args=('The link to the graphics card dropped to PCIe '
                             f'{g[4]}. Close RuneLite and start it again.',)).start()
        if drop and g[4] and g[4] == m[0]:
            msg = f'\nBack at PCIe {g[4]} at {time.strftime("%H:%M:%S")}\n'
            def append_back(path, line, prev):
                if prev is not None:
                    prev.join()
                with drop_lock:
                    with open(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600), 'a') as d:
                        d.write(line)
            threading.Thread(target=append_back, args=(drop, msg, drop_thread)).start()
            drop, drop_thread, told = None, None, 0.0
        t0, all0, g0, w0, s0 = t1, all1, g1, w1, s1
