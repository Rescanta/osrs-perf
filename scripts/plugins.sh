#!/usr/bin/env bash
# Turns plugins on or off in the running dev client, by their names in the plugin list. The client saves
# it like a click. Only when the user asks for it. doommetrics, the larva tracker and the recorder stay on.
#
#   plugins.sh "Ground Markers=off" "HD World Markers=on"
#   plugins.sh "Ground Markers"                              only say whether it is on
#   plugins.sh --only "GPU" "Key Remapping"                  stop all others for a test, without saving it
#   plugins.sh --stop "Tempoross" "Wintertodt"               stop only these, also without saving it
#   plugins.sh --restore                                     start them again; so does a restart
#
# PID=<pid> picks the client if there is more than one.
set -euo pipefail

[ "$#" -gt 0 ] || { sed -n '2,11p' "$0"; exit 2; }
if [ -x "$HOME/.jdks/temurin-11/bin/javac" ]; then
    jdk="$HOME/.jdks/temurin-11/bin"
elif [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
    jdk="$JAVA_HOME/bin"
else
    jdk="$(dirname "$(command -v javac)")"
fi
pid="${PID:-$(pgrep -f 'com\.rescanta\.perf\.PerfMain')}" || { echo "No dev client is running" >&2; exit 1; }
[ "$(wc -w <<<"$pid")" -eq 1 ] || { echo "More than one client, set PID: $pid" >&2; exit 1; }

src="$(cd "$(dirname "$0")" && pwd)/com/rescanta/perf/PluginSwitch.java"
tmp="$(mktemp -d /tmp/runelite-plugins.XXXXXX)"
trap 'rm -rf "$tmp"' EXIT
cp="$(tr '\0' '\n' <"/proc/$pid/cmdline" | grep -A1 -xE -- '-cp|-classpath' | tail -1)"
# A new class name each time: the client keeps the first class it loaded under a name
class="PluginSwitch$(date +%s%N)"
sed "s/\bPluginSwitch\b/$class/g" "$src" >"$tmp/$class.java"
"$jdk/javac" -proc:none -cp "$cp" -d "$tmp" "$tmp/$class.java"
printf 'Agent-Class: com.rescanta.perf.%s\n' "$class" >"$tmp/manifest"
"$jdk/jar" cfm "$tmp/agent.jar" "$tmp/manifest" -C "$tmp" com

# In a file, as jcmd takes about 1,000 characters at most
printf '%s\n' "$@" >"$tmp/args"
"$jdk/jcmd" "$pid" JVMTI.agent_load "$tmp/agent.jar" "$tmp" >"$tmp/jcmd" 2>&1 || { cat "$tmp/jcmd" >&2; exit 1; }
cat "$tmp/result" 2>/dev/null || { cat "$tmp/jcmd" >&2; exit 1; }
