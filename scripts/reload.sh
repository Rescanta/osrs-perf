#!/usr/bin/env bash
# Puts a new build of one of our plugins into the running dev client, without a restart. It stays on or off as it was.
#
#   reload.sh plugins/gpu-markers com.rescanta.gpumarkers.GpuMarkersPlugin
#
# PID=<pid> picks the client if there is more than one. Reload the Scene Recorder after GPU Markers: it uses the same
# hook, and with the old one it records nothing. For it, give a folder with SceneRecorderPlugin, Boats and GpuInside only, and
# com.rescanta.perf.SceneRecorderPlugin.
set -euo pipefail

[ "$#" -eq 2 ] || { sed -n '2,8p' "$0"; exit 2; }
if [ -x "$HOME/.jdks/temurin-11/bin/javac" ]; then
    jdk="$HOME/.jdks/temurin-11/bin"
elif [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
    jdk="$JAVA_HOME/bin"
else
    jdk="$(dirname "$(command -v javac)")"
fi
pid="${PID:-$(pgrep -f 'com\.rescanta\.perf\.PerfMain')}" || { echo "No dev client is running" >&2; exit 1; }
[ "$(wc -w <<<"$pid")" -eq 1 ] || { echo "More than one client, set PID: $pid" >&2; exit 1; }

here="$(cd "$(dirname "$0")" && pwd)"
# Kept: the plugin reads its files later on
mkdir -p "$HOME/.cache/osrs-perf/reload"
to="$(mktemp -d "$HOME/.cache/osrs-perf/reload/$(date +%Y-%m-%d_%H-%M-%S).XXXXXX")"
mkdir -p "$to/classes" "$to/agent"
cp="$(tr '\0' '\n' <"/proc/$pid/cmdline" | grep -A1 -xE -- '-cp|-classpath' | tail -1)"
lombok="$(find "$HOME/.gradle/caches/modules-2" -name 'lombok-1.18.30.jar' | head -1)"
[ -n "$lombok" ] || { echo "lombok-1.18.30.jar not found in ~/.gradle/caches/modules-2" >&2; exit 1; }
mapfile -d '' srcs < <(find "$1" -name '*.java' -print0)
"$jdk/javac" -nowarn -g -processorpath "$lombok" -cp "$cp:$lombok" -d "$to/classes" "${srcs[@]}"
(cd "$1" && find . -type f ! -name '*.java' -exec cp --parents {} "$to/classes" \;)

# A new class name each time: the client keeps the first class it loaded under a name
class="Reload$(date +%s%N)"
sed "s/\bReload\b/$class/g" "$here/com/rescanta/perf/Reload.java" >"$to/$class.java"
"$jdk/javac" -proc:none -cp "$cp" -d "$to/agent" "$to/$class.java"
printf 'Agent-Class: com.rescanta.perf.%s\n' "$class" >"$to/manifest"
"$jdk/jar" cfm "$to/agent.jar" "$to/manifest" -C "$to/agent" com
printf '%s\n' "$2" >"$to/args"
"$jdk/jcmd" "$pid" JVMTI.agent_load "$to/agent.jar" "$to" >"$to/jcmd" 2>&1 || { cat "$to/jcmd" >&2; exit 1; }
cat "$to/result" 2>/dev/null || { cat "$to/jcmd" >&2; exit 1; }
