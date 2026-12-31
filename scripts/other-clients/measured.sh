#!/bin/sh
# Bolt runs this inside its sandbox in place of the game: measured.sh RECORDINGS %command%
# Starts the game on the NVIDIA card, with MangoHud writing down every frame. The overlay itself is see-through.
umask 077
root=$1; shift
case "$*" in
	*hdos*) client=hdos process=java ;;
	*) client=official process=$(basename "$2") ;;
esac
dir=$root/$(date +%Y-%m-%d_%H-%M-%S)_$client
mkdir -p "$dir" && echo "$process" > "$dir/process"

if [ -e /dev/nvidia0 ]; then
	export __NV_PRIME_RENDER_OFFLOAD=1 __GLX_VENDOR_LIBRARY_NAME=nvidia __VK_LAYER_NV_optimus=NVIDIA_only
fi
if [ $client = official ]; then
	# No pop-ups for .NET and Internet Explorer, which the game does not need
	export WINEDLLOVERRIDES="mscoree,mshtml=" WINEDEBUG=-all
	# Wine 11 opens OpenGL through EGL, and that ends up on the Intel graphics of a laptop. GLX follows the lines above
	grep -q '"UseEGL"="N"' "$WINEPREFIX/user.reg" 2>/dev/null ||
		"$1" reg add 'HKCU\Software\Wine\X11 Driver' /v UseEGL /t REG_SZ /d N /f >/dev/null 2>&1
fi

# Not no_display: with it MangoHud 0.8.4 never starts the log
# gl_vsync=0: HDOS runs at the screen's refresh rate and we found no setting for it. NVIDIA's __GL_SYNC_TO_VBLANK=0 does
# nothing when a program asks for VSync itself
export MANGOHUD=1 MANGOHUD_CONFIG="fps_only,alpha=0,background_alpha=0,font_size=8,output_folder=$dir,log_interval=0,autostart_log=1,log_duration=0,gl_vsync=0"
export LD_PRELOAD='/usr/lib/extensions/vulkan/MangoHud/$LIB/libMangoHud_shim.so'
exec "$@"
