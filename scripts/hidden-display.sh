#!/usr/bin/env bash
# An X display nobody sees that draws with the real graphics card (Xvfb draws in software). GNOME's mutter without a
# monitor, with an X server in it. Runs until it is stopped:
#
#   systemd-run --user --collect --unit=hidden-display scripts/hidden-display.sh [:78] [1600x1000]
#   DISPLAY=:78 WAYLAND_DISPLAY= __NV_PRIME_RENDER_OFFLOAD=1 __GLX_VENDOR_LIBRARY_NAME=nvidia <client>
#   DISPLAY=:78 import -window root picture.png
set -euo pipefail
display="${1:-:78}" size="${2:-1600x1000}"
exec dbus-run-session -- mutter --headless --wayland --no-x11 --wayland-display="hidden-${display#:}" \
	--virtual-monitor "$size@165" -- Xwayland "$display" -geometry "$size" -decorate -noreset
