#!/usr/bin/env bash
# Opens Bolt, which starts HDOS and the official client, and measures whichever is started from it.
#
#   launch.sh           open Bolt and measure
#   launch.sh --setup   once: what Bolt may see, its launch commands, and this script behind its icon
#   launch.sh --undo    take that back; Bolt itself stays (flatpak uninstall com.adamcake.Bolt)
#
# Needs: flatpak install flathub com.adamcake.Bolt org.freedesktop.Platform.VulkanLayer.MangoHud//26.08
# Recordings: ~/.local/share/osrs-perf/other-clients/<start time>_<client>/, read by compare.py
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
app=com.adamcake.Bolt
root="$HOME/.local/share/osrs-perf/other-clients"
settings="$HOME/.var/app/$app/config/bolt-launcher/launcher.json"
icon="$HOME/.local/share/applications/$app.desktop"

commands() { # sets the launch commands of both clients, or takes them out with ""
	pgrep -x bolt >/dev/null && { echo "Close Bolt first, it would write its settings over ours" >&2; exit 1; }
	mkdir -p "$(dirname "$settings")"
	python3 - "$settings" "$1" <<'P'
import json, os, sys
path, command = sys.argv[1:]
c = dict(use_dark_theme=True, rs_plugin_loader=False, close_after_launch=False, check_announcements=True, fetch_rss_feeds=True,
         flatpak_rich_presence=False, runelite_use_custom_jar=False, use_custom_rs_config_uri=False, discard_expired_sessions=True,
         rs_launch_command=None, runelite_custom_jar=None, runelite_launch_command=None,
         selected=dict(game='osrs', client='HDOS', user_id=None), userDetails={})
if os.path.exists(path):
    with open(path) as f:
        c = json.load(f)
c['hdos_launch_command'] = c['osrs_launch_command'] = command or None
with open(path, 'w') as f:
    json.dump(c, f)
P
}

case "${1:-}" in
--setup)
	case "$here$root" in *' '*) echo "Bolt cannot handle a space in $here or $root" >&2; exit 1 ;; esac
	mkdir -p "$root"
	flatpak override --user --filesystem="$here:ro" --filesystem="$root" "$app"
	commands "$here/measured.sh $root %command%"
	mkdir -p "$(dirname "$icon")"
	sed "s|^Exec=.*|Exec=$here/launch.sh|; s|^Name=.*|Name=Bolt (HDOS, official client, measured)|" \
		"$(flatpak info --show-location "$app")/export/share/applications/$app.desktop" > "$icon"
	echo "Set up. Start it with the Bolt icon or $here/launch.sh"
	;;
--undo)
	commands ""
	flatpak override --user --nofilesystem="$here" --nofilesystem="$root" "$app"
	rm -f "$icon"
	;;
"")
	mkdir -p "$root"
	systemd-run --user --collect --quiet --slice=app.slice "--unit=osrs-other-clients-$$" \
		"--description=Measures HDOS and the official client" /usr/bin/python3 "$here/watch.py" "$root"
	exec flatpak run "$app"
	;;
*)
	sed -n '2,10p' "$0"; exit 2 ;;
esac
