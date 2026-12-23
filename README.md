# osrs-perf

Finding and fixing FPS drops in Old School RuneScape on [RuneLite](https://runelite.net), with the regular GPU plugin.
A recorder for a RuneLite dev client, a report that explains the slow frames, and fixes for what it found.

## Results so far

Measured at the Doom of Mokhaiotl, mostly in fights, on a laptop with an i5-13420H and an RTX 4050, with an FPS limit of 200.
The CPU is the limit there, more exactly RuneLite's client thread. Each number is from one or two runs, so take them as a direction.

| Cause | Cost | Fix |
|---|---|---|
| Ground Markers draws every tile with slow Java2D shapes | about 2 ms on every frame with 68 tiles | [Fast Ground Markers](plugins/fast-ground-markers), 121 to 147 FPS |
| The game redraws the whole chat on most weapon switches, though nothing in it changed | about 10 ms per switch | [Fewer Chat Redraws](plugins/fewer-chat-redraws), slowest frame on a switch 27 to 20 ms |
| Clean Chat works out the same text again for every message on each chat redraw | about 8 ms per switch with a full All tab | [patch](patches/clean-chat-faster-redraw.patch), 35 to 27 ms |
| Radius Markers and Line Markers outline the minimap again on every frame while it is hidden | 0.3 ms a frame each | "Show on minimap" off in both |

Made no measurable difference to the drops: Animation Smoothing, Mouse Tooltips, Glamourer, an FPS limit of 300, and turning off 86 plugins
that are for other content (9 FPS more on average).

What is left is mostly the chat being redrawn for new messages.

## The plugins

They are not on the Plugin Hub and only run in a dev client. Fast Ground Markers uses reflection, which the hub does not allow.

- **Fast Ground Markers** takes over the drawing of RuneLite's Ground Markers. Marking, settings, sharing and the minimap stay as they are.
- **Fewer Chat Redraws** lets the game redraw the chat for a changed filter or color only if one really changed. New messages are not affected.
- **Clean Chat** is a copy of [ldavid432/chat-cleanup](https://github.com/ldavid432/chat-cleanup) with the patch above.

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

[BSD 2-Clause](LICENSE). Clean Chat is by ldavid432, under [its own BSD 2-Clause license](plugins/clean-chat/LICENSE).
