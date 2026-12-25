#!/bin/bash
# Plays a recording of the Scene Recorder back off screen, on the real graphics card.
#   run.sh check RECORDING [PICTURES]    compare with the client's pictures
#   run.sh fake FOLDER                   test recorder and replay with a made-up scene
# Needs a run spec with the client's classpath (SPEC, see AGENTS.md) and LWJGL's EGL (EGL_JAR).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
spec="${SPEC:-$HOME/.cache/osrs-perf/build/spec}"
egl="${EGL_JAR:-$HOME/.cache/osrs-perf/proto/lib/lwjgl-egl-3.3.2.jar}"
java="$(grep ^JAVA "$spec" | cut -f2)"
cp="$(grep ^CP "$spec" | cut -f2)"
out="$(mktemp -d "${TMPDIR:-/tmp}/osrs-perf-replay.XXXXXX")"
trap 'rm -rf "$out"' EXIT
mkdir -p "$HOME/.cache/osrs-perf/replay-home"
mapfile -d '' srcs < <(find "$here" -name '*.java' -print0)
"$(dirname "$java")/javac" -nowarn -proc:none -cp "$egl:$cp" -d "$out" "${srcs[@]}"
"$java" -Duser.home="$HOME/.cache/osrs-perf/replay-home" ${JVM_ARGS:-} -Xmx3G -XX:+EnableDynamicAgentLoading -XX:+IgnoreUnrecognizedVMOptions -cp "$out:$egl:$cp" "${MAIN:-com.rescanta.perf.Replay}" "$@"
