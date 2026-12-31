# osrs-perf

Finding and fixing FPS drops in Old School RuneScape on [RuneLite](https://runelite.net), with the regular GPU plugin.
A recorder for a RuneLite dev client, a report that explains the slow frames, and fixes for what it found.

## Results so far

Measured at the Doom of Mokhaiotl, mostly in fights, on a laptop with an i5-13420H and an RTX 4050, with an FPS limit of 200.
The CPU is the limit there, more exactly RuneLite's client thread. Each number is from one or two runs, so take them as a direction.

| Cause | Cost | Fix |
|---|---|---|
| Marked tiles, lines, outlines and labels are drawn again by the CPU on every frame, one by one | about 2 ms a frame for 68 marked tiles alone | [GPU Markers](plugins/gpu-markers), 195 FPS in the latest run. Before it [Fast Ground Markers](plugins/fast-ground-markers), 121 to 147 FPS |
| The game redraws the whole chat on most weapon switches, though nothing in it changed | about 10 ms per switch | [Fewer Chat Redraws](plugins/fewer-chat-redraws), slowest frame on a switch 27 to 20 ms |
| Clean Chat works out the same text again for every message on each chat redraw | about 8 ms per switch with a full All tab | [patch](patches/clean-chat-faster-redraw.patch), 35 to 27 ms |
| Radius Markers and Line Markers outline the minimap again on every frame while it is hidden | 0.3 ms a frame each | GPU Markers, or "Show on minimap" off in both |

Made no measurable difference to the drops: Animation Smoothing, Mouse Tooltips, Glamourer, an FPS limit of 300, and turning off 86 plugins
that are for other content (9 FPS more on average).

What is left is mostly the chat being redrawn for new messages.

The same fight over time, all with the marked tiles:

| | FPS | 1% low | frames of 25 ms or more, a minute |
|---|---|---|---|
| RuneLite's own drawing | 121 | 53 | 11.8 |
| Fast Ground Markers | 148 | 60 | 9.7 |
| Fast Ground Markers, Fewer Chat Redraws, 86 other plugins off | 166 | 69 | 2.7 |
| GPU Markers, Fewer Chat Redraws, all plugins on, first run | 192 | 77 | 1.2 |
| the same, second run, right after starting the client | 195 | 77 | 2.1 |

## The plugins

They are not on the Plugin Hub and only run in a dev client. GPU Markers, Fast Ground Markers and Safe Renderer Stop use reflection, which the hub does not allow.

- **GPU Markers** lets the graphics card draw the marks of other plugins, see below.
- **Dev Plugins** is an icon in the sidebar with all of these and the recorders in one list, to turn them on and off and change their settings.
- **Fast Ground Markers** takes over the drawing of RuneLite's Ground Markers. Marking, settings, sharing and the minimap stay as they are.
- **Fewer Chat Redraws** lets the game redraw the chat for a changed filter or color only if one really changed. New messages are not affected.
- **Safe Renderer Stop** lets a map finish loading before RuneLite's GPU plugin stops. Otherwise the plugin frees memory the map is still written to, which can
  crash the client, for example when a login changes to a profile with 117 HD.
- **Clean Chat** is a copy of [ldavid432/chat-cleanup](https://github.com/ldavid432/chat-cleanup) with the patch above, and [one](patches/clean-chat-lost-messages.patch) for messages that
  ended up out of view after a login or a dialogue.

## GPU Markers

RuneLite's plugins draw their marks on top of the finished picture, with the CPU and from scratch on every frame. GPU Markers puts them into the 3D
scene instead. Marks that do not move are worked out once and then cost next to nothing. They are sharp and do not wiggle when the camera moves,
and players and NPCs stand in front of tiles and lines.

It has no marks of its own. You mark things and set colors and widths in the plugins you know, and it takes over the drawing for these:

- **Tiles and lines:** Ground Markers, Tile Packs, Line Markers, Radius Markers, Tile Indicators
- **NPCs and objects:** Better NPC Highlight, Demonic Larva Tracker, Object Markers, Fishing
- **Others:** Agility, Rooftop Agility Improved, Ground Items, Sailing, [Shortest Path](https://github.com/Skretzo/shortest-path) (its route in the scene and on the minimap; the world map and the style Sprite markers stay with it)
- **Raids:** [Tombs of Amascut](https://github.com/LlemonDuck/tombs-of-amascut) (at Het the mirrors, beam timer and pickaxe reminder, the puzzles of Scabaras, Apmeken's baboons, Ba-Ba's sarcophagi, the numbers on Akkha's shadows and Kephri's swarms; its panels stay with it)
- **Quests:** [Quest Helper](https://github.com/Zoinkwiz/quest-helper) (what a step highlights in the scene, its arrow, pictures and lines, also on the minimap; its panels and the world map stay with it, and so do a few steps that draw something special)

Each can be turned off in its settings. Improved Tile Indicators' slow way to put marks below characters is turned off too, since it is not needed any more.
Menus, most round timers and pictures (except Quest Helper's) stay with the plugins. If a plugin has changed too much
to be taken over, it draws for itself as before.

What marks add to the client thread, in milliseconds a frame, measured in Ardougne market without an FPS limit:

| | RuneLite and its plugins | GPU Markers |
|---|---|---|
| 105 marked tiles | 1.9 | not measurable |
| 105 tiles following NPCs | 2.0 | 0.3 |
| 1,024 marked tiles | 18.1 (45 FPS) | 0.1 (264 FPS) |
| 10,816 marked tiles, the whole map | 37.6 (24 FPS) | not measurable (274 FPS) |
| 1,024 lines | 1.1 | not measurable |

RuneLite draws tiles only up to 32 tiles away, GPU Markers all of them.

**Sharp minimap**, a setting that is on, lets the graphics card draw the whole minimap in the resolution of the screen: ground, paths, water, walls, doors, symbols, icons, dots
and marks. Straight lines stay straight, paths have no stairs, and nothing wiggles while you walk. The game is spared painting its own, so it is faster too: at a full Grand Exchange 9.0 ms a frame
instead of 9.9 (107 FPS instead of 101). It works in resizable and fixed modes (with RuneLite's GPU plugin), at sea with boats and their crews, and on a detached minimap (GPU Markers' own or [Compact Orbs](https://github.com/its-cue/compact-orbs)'s), where other plugins cannot show anything.
With **Classic minimap movement** (off unless you turn it on) it moves in steps of a quarter of a tile, as the game's own does, instead of smoothly.
The game's own map stays in fixed mode with 117 HD, and while an arrow points to a boat or a boat of a kind not seen so far is near.

There GPU Markers still paints the marks of these plugins into the game's map, with the CPU but without Java's slow drawing. Milliseconds a frame, measured in Ardougne with an FPS limit of 200:

| | The plugins | GPU Markers |
|---|---|---|
| Minimap hidden, Line and Radius Markers set to show on it | 0.7 | 0.001 |
| Minimap shown, 68 tiles, 40 lines, 2 squares and 48 NPCs | 0.8 | 0.04 |
| Minimap shown, every tile of the map marked too | 8.1 | 0.2 |

**Faster players and NPCs**, a setting that is on, also prepares characters for the GPU plugin in about half the time, 0.3 ms a frame in the same market.
The result is the same to the last bit.

To use it, start the dev client as below and turn on GPU Markers in the plugin list. It needs RuneLite's GPU plugin or
[117 HD](https://github.com/117HD/RLHD). Turning it off gives everything back to the other plugins. Do not switch between the GPU plugin and 117 HD while
the client runs, restart it instead.

Seen on one computer only, with an NVIDIA card on Linux.

## Recording

Needs Linux, JDK 11 and a checkout of [doommetrics](https://github.com/Rescanta/doommetrics), whose dev client it extends:

    cd doommetrics
    ./gradlew -I ../osrs-perf/scripts/with-perf.gradle run

Play, close the client, then:

    ../osrs-perf/scripts/report.py

Recordings are in `~/.local/share/osrs-perf/`. `report.py --help` lists its options. With the client in a systemd user unit,
`scripts/sample-load.py <recording> <unit>` also records what other programs, the clocks and the GPU were doing, and the report leaves out the
times when the machine was busy. [AGENTS.md](AGENTS.md) describes the files and the pitfalls.

## License

[BSD 2-Clause](LICENSE). Clean Chat is by ldavid432, under [its own BSD 2-Clause license](plugins/clean-chat/LICENSE). Parts of GPU Markers follow
RuneLite's GPU plugin, Copyright (c) 2018 Adam, also BSD 2-Clause.
