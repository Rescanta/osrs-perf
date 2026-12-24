# RuneLite performance

Goal: fewer and smaller FPS drops in Old School RuneScape on RuneLite with the regular GPU plugin (not 117 HD). Drops
matter more than average FPS. The limit is the CPU, more exactly RuneLite's client thread. Results are in the README.

## Rules

- Never control the game, not even for a benchmark: that is automation. A person plays.
- Rendering and performance only. No combat helpers, no automation.
- Test client changes on a virtual display with a throwaway home first (below), not in a real profile.
- Decide from slow against normal frames whether it is the client thread, the GPU, garbage collection or a plugin. Then
  pick one fix, and measure before and after with the same place and settings, at least twice each.

## Files

- `scripts/with-perf.gradle` - swaps the `run` task of [doommetrics](https://github.com/Rescanta/doommetrics) to `PerfMain`: no
  `--debug`, assertions only in the two classes that insist on them, `-Xmx2G` like the normal launcher
- `scripts/com/rescanta/perf/PerfMain.java` - loads doommetrics, the larva tracker (if on the classpath), the plugins from
  `plugins/` and the recorder; starts Flight Recorder (10 ms stack samples)
- `scripts/com/rescanta/perf/PerfRecorderPlugin.java` - one record per drawn frame
- `scripts/sample-load.py` - once a second, CPU by control group, clocks, heat and GPU. Needs the client in a systemd unit
- `scripts/report.py`, `scripts/JfrFrames.java` - the report; `--help` lists the thresholds
- `scripts/plugins.sh`, `PluginSwitch.java` - turn plugins on or off in the running dev client. `Name=on|off` is saved like a click in the
  plugin list; `--only` and `--stop` are not saved, and `--restore` undoes them
- `plugins/fast-ground-markers/` - takes over the drawing of RuneLite's Ground Markers
- `plugins/fewer-chat-redraws/` - stops the needless chat redraw on weapon switches
- `plugins/clean-chat/` - [Clean Chat](https://github.com/ldavid432/chat-cleanup) 56ca256 with `patches/clean-chat-faster-redraw.patch`. RuneLite skips
  the hub version while it is loaded, so updates from the hub do not arrive

## A recording

`~/.local/share/osrs-perf/<start time>/`, or the folder in `-Dperf.dir`:

| File | Content |
|---|---|
| `frames.bin` | big endian, 20 bytes a frame: long start (epoch us), int time to next frame (us), int client thread CPU (us), int bytes it allocated |
| `events.csv` | epoch us, kind (`state`, `tick`, `region`, `focus`), value |
| `scripts.csv` | per frame with 3 ms or more of game scripts: epoch us, total us, then the longest as id:us:runs |
| `load.csv` | per second, in cores: total, client, t3, obs, desktop, other; time the client waited for a CPU; MHz, heat, GPU, PCIe generation of its link |
| `link-drop-<time>.txt` | only when the card's link got stuck: what ran in the 90 s before, processes, system log. Has command lines in it, so keep it private |
| `client.jfr` | the profile, at most 1 GB, written when the client closes |
| `jfr/` | profile chunks while it runs; the report uses them after a crash |

Ticks in `events.csv` match the tick numbers in the logs of doommetrics.

## Pitfalls found so far

- Do not build or run a second client while recording something to compare. `report.py` leaves that time out as busy.
- `BeforeRender` fires on every pass of the client loop, not per drawn frame (300 a second at
  50 FPS). Frames come from `DrawManager.registerEveryFrameListener`.
- The GPU plugin calls `glGetError` when its logger is at DEBUG, so never profile with `--debug`.
- A tick in `events.csv` is written after the frame that did its work, up to 50 ms later. Look for the longest
  frame in the 100 ms before it, not the one next to it.
- Client thread CPU time includes any busy-waiting in the driver or frame limiter. Check the
  native samples before calling a frame CPU-bound.
- Flight Recorder samples native calls less often than Java code. For OpenGL cost use
  async-profiler (not installed, ask first). Java2D drawing in overlays is undercounted too: Ground
  Markers showed 1 ms a frame and cost 2. Confirm with the plugin off.
- The normal launcher blocks attaching (`-XX:+DisableAttachMechanism`), so profile the dev client.
- GPU plugin zone and scene upload lines are missing from recorded sessions (DEBUG only).
- `gpu_link` 1 in `load.csv` with the card busy: its PCIe link is stuck at the slowest speed, which halves the FPS. Nothing measured then counts. `report.py` warns. `sample-load.py` shows a notification and writes `link-drop-<time>.txt`.
  Restarting the client brings it back, the cause is not known. Healthy, the card is busy 2-3 ms a frame, stuck 9-13
- The client jar is signed: a class of ours in one of RuneLite's packages throws a SecurityException,
  and can stop RuneLite's own classes there from loading. Use reflection for package-private things.
- Jagex's classes are obfuscated and their names change with each game update.

## Testing without your profile

Start `Xvfb :77 -screen 0 1280x900x24` and run the client with `DISPLAY=:77 WAYLAND_DISPLAY=`, `ALSA_CONFIG_PATH=/dev/null` (or it plays the
login music out loud), and `-Duser.home=<tmp>/home -Dperf.dir=<tmp>/rec`. It reaches the login screen in about 10 s, rendering in
software. Building rewrites the class files a running client uses: with one open, build in a copy of doommetrics.

## RuneLite source

Not checked out here. `git clone --filter=blob:none https://github.com/runelite/runelite.git`.
GPU plugin: `runelite-client/src/main/java/net/runelite/client/plugins/gpu/`. Java 11.
The dev client uses `latest.release` (1.13.10 on 2026-12-23), so match the tag when patching.
