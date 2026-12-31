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
- `scripts/other-clients/` - HDOS and the official client, measured from outside: `launch.sh` opens [Bolt](https://codeberg.org/Adamcake/Bolt), which starts both, `measured.sh` is its launch command and puts
  MangoHud in front, `watch.py` samples the threads, `compare.py` sets recordings of all clients side by side (`compare.py --list`). MangoHud and our recorder count the same frames, checked in one client
- `scripts/hidden-display.sh` - an X display nobody sees, with the real graphics card
- `scripts/plugins.sh`, `PluginSwitch.java` - turn plugins on or off in the running dev client. `Name=on|off` is saved like a click in the
  plugin list; `--only` and `--stop` are not saved, and `--restore` undoes them
- `scripts/reload.sh`, `Reload.java` - puts a new build of one of our plugins into the running dev client, without a restart. After GPU Markers reload the Scene Recorder too, or it
  records nothing: it draws through the same hook
- `scripts/com/rescanta/perf/SceneRecorderPlugin.java` - saves the 3D scene as the graphics card gets it, for `scene-replay/`. Off by default; its pictures contain the game chat, so
  keep recordings private. `Boats.java` adds the boats, which are small maps of their own
- `scene-replay/` - plays such a recording back off screen: `run.sh check` compares with the client's own pictures, `MAIN=com.rescanta.perf.MarksBench run.sh RECORDING OUT` measures
  GPU Markers (time, wiggle, shared sides, outlines), `TakeoverBench` one plugin's marks against its own overlay, `PathBench` the same for a route of Shortest Path, in all its styles (`run.sh RECORDING OUT shortest-path.jar`; the jar is in
  `~/.runelite/plugins/`),
  `HdBench` the same marks through 117 HD's camera and command list (`run.sh RECORDING OUT 117HD.jar`), `BoatBench` marks on boats (with the jar both ways), `ToaBench` the marks of Tombs of Amascut in made-up rooms, by the plugin's own code (`run.sh RECORDING OUT tombs-of-amascut.jar`), `QuestBench` the same for the steps of Quest Helper, with the minimap (`run.sh RECORDING OUT quest-helper.jar`; `Props` has the made-up objects and NPCs of both), `MapBench` marks on the minimap (`run.sh OUT`, no recording needed), and `UnitTests` runs standalone checks (`FaceSorter` bit-exactness vs `ModelUploader`, `MapEdges`, `MapArt`, `Minimap`, `Takeover.Mute`, `TilePainter`, `DetachedMap`'s logout button; no recording or GPU needed).
  `run.sh` reads `SPEC` (default `~/.cache/osrs-perf/build/spec`, tab-separated `JAVA`/`CP` lines with the JDK binary and client classpath) and `EGL_JAR` (default `~/.cache/osrs-perf/proto/lib/lwjgl-egl-3.3.2.jar`)
- `plugins/gpu-markers/` - draws the marks of seventeen marker plugins with the graphics card. `SceneHook` stands in front of RuneLite's GPU plugin, `Takeover` is the base for one plugin
  whose marks are drawn, `Layer` and `Outlines` take what is to be drawn. `Icons` and `Signs` are pictures and arrows of other plugins. `QuestMarks` draws a step of Quest Helper only if its class draws with code we know; the others go on drawing themselves (`Takeover.rest`). `Characters` and `FaceSorter` hand players, NPCs and animated objects to the GPU plugin in half its own time;
  their result has to stay the same as `ModelUploader`'s, bit by bit. `HdScene` is the
  way into 117 HD, by reflection: it draws marks on water separately, after 117 HD's own water. `GpuMap` draws the whole minimap into the picture of the scene and
  cuts a hole for it into the interface (in resizable mode, fixed mode with RuneLite's GPU plugin, `DetachedMap`'s own movable minimap in `VIEWPORT_TRACKER_FRONT`, and Compact Orbs' map: `Minimap.apart`, `GpuMap.paintedApart`): `MapSheet` reads the map by the game's rules, `MapEdges` takes the stairs out of paths, `MapArt` enlarges icons, `MapRenderer` and `map*.vert/frag` draw. `Minimap` paints only the marks, with the CPU, where the game's own map stays (fixed mode with 117 HD, unknown boats)
- `plugins/dev-panel/` - Dev Plugins, the sidebar panel that lists our plugins and recorders. A new one needs its folder in `with-perf.gradle` and its class in `PerfMain`, the panel then
  finds it by itself (`com.rescanta.perf` counts as a recorder). doommetrics and the larva tracker are left out on purpose. `SettingsPages` shows RuneLite's own settings pages in it, by
  reflection; if that fails after an update, they open in RuneLite's Configuration tab
- `plugins/fast-ground-markers/` - takes over the drawing of RuneLite's Ground Markers
- `plugins/fewer-chat-redraws/` - stops the needless chat redraw on weapon switches
- `plugins/safe-renderer-stop/` - puts `LoaderGuard` in place of the GPU plugin's `clientThread`, by reflection. Its `shutDown` then waits for the game's "Map Loader" thread, which writes
  into the driver's memory, and a load that only begins after the stop is ended (RuneLite would leave that thread waiting forever). 117 HD waits by itself
- `plugins/clean-chat/` - [Clean Chat](https://github.com/ldavid432/chat-cleanup) 56ca256 with `patches/clean-chat-faster-redraw.patch` and, on top of it, `patches/clean-chat-lost-messages.patch`. RuneLite skips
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
- Timing a few OpenGL calls alone misleads once they bind another framebuffer: the graphics card then finishes what it kept back of the scene (1.2 ms for an outline that adds
  0.05). Time whole frames, taking turns with and without.
- `gpu_link` 1 in `load.csv` with the card busy: its PCIe link is stuck at the slowest speed, which halves the FPS. Nothing measured then counts. `report.py` warns. `sample-load.py` shows a notification and writes `link-drop-<time>.txt`.
  Restarting the client brings it back, the cause is not known. Healthy, the card is busy 2-3 ms a frame, stuck 9-13
- A replay test has nothing that shows its frames, so call `glFinish` every few frames, or the driver keeps the buffers of all of them. `Bench` stops a test at 5 GB, or when the computer
  has less than 5 GB left: one without that froze it.
- Binding the picture of the scene again after the interface costs 0.06 ms or more: the driver finishes work first. Draw at `sceneEnding`, while it is still bound.
- Small differences in a live client: turns of half a second with and without, FPS limit 200, and compare neighbouring turns. With a 60 FPS cap or turns of 3 s they drown.
- With an FPS cap, a client that waits longer between frames has slower slow frames. Compare without the cap.
- NVIDIA runs the fragment shader 4 times a pixel at 16x antialiasing and halves `dFdx`: never take a line's width from `fwidth`.
- When the game fades the screen, the GPU plugin lays that colour over the scene but not over the interface. What we draw into the scene in place of something in the interface, such as
  the minimap, has to be drawn after it: `GpuMap.fading`.
- Under the "Click here to play" screen the chatbox sits in a place of 1x1 and its messages have a height of -50. Script 924 (it calls 113) gives them their size, script 84 only draws the text.
  `Widget.isHidden()` is also true when a parent is hidden, such as the chat under a dialogue: for one line use `isSelfHidden()`.
- The client jar is signed: a class of ours in one of RuneLite's packages throws a SecurityException,
  and can stop RuneLite's own classes there from loading. Use reflection for package-private things.
- Jagex's classes are obfuscated and their names change with each game update.
- HDOS has the login session in its command line and writes it to `launcher.log`: never print or keep either. `sample-load.py` takes it out of `link-drop-*.txt`.
- The official client draws with OpenGL. Wine 11 opens that through EGL, which ends up on the Intel graphics of a laptop: `measured.sh` switches Wine to GLX. `compare.py` shows the card in the row "drawn by".
- MangoHud 0.8.4 never starts its log with `no_display`. An overlay with `alpha=0` does.
- HDOS runs at the screen's refresh rate and we found no VSync setting in it: `measured.sh` turns it off with MangoHud's `gl_vsync=0`. `__GL_SYNC_TO_VBLANK=0` does nothing when a program asks for VSync itself.

## Testing without your profile

Start `Xvfb :77 -screen 0 1280x900x24` and run the client with `DISPLAY=:77 WAYLAND_DISPLAY=`, `ALSA_CONFIG_PATH=/dev/null` (or it plays the
login music out loud), and `-Duser.home=<tmp>/home -Dperf.dir=<tmp>/rec`. It reaches the login screen in about 10 s, rendering in
software. `scripts/hidden-display.sh` renders with the card. Building rewrites the class files a running client uses: with one open, build in a copy of doommetrics.

## RuneLite source

Not checked out here. `git clone --filter=blob:none https://github.com/runelite/runelite.git`.
GPU plugin: `runelite-client/src/main/java/net/runelite/client/plugins/gpu/`. Java 11.
The dev client uses `latest.release` (1.13.10 on 2026-12-23), so match the tag when patching.
