#!/data/data/com.termux/files/usr/bin/bash
# ==============================================================================
# UbRoid - Native Root Chroot Launcher (KernelSU / KernelSU-Next / Magisk)
# Repository: https://github.com/triwahyu45/UbRoid_TriWahyu45
# Author: Tri Wahyu Handoyo (DetronicsID)
#
# Usage:
#   bash launch_ubuntu_chroot.sh         # Launch Ubuntu XFCE4 GUI via Termux:X11
#   bash launch_ubuntu_chroot.sh --cli   # Enter native Ubuntu chroot shell
#
# Env overrides:
#   UBUNTU_ROOT=/data/local/ubuntu       # Path to Ubuntu rootfs
#   DISPLAY_NUM=:0                       # Termux:X11 display number
#   SHM_SIZE=512M                        # /dev/shm tmpfs size
# ==============================================================================

set -u

export PATH=/data/data/com.termux/files/usr/bin:$PATH
export TMPDIR=/data/data/com.termux/files/usr/tmp

UBUNTU_ROOT="${UBUNTU_ROOT:-/data/local/ubuntu}"
DISPLAY_NUM="${DISPLAY_NUM:-:0}"
SHM_SIZE="${SHM_SIZE:-512M}"
MODE="${1:-gui}"
LOG="$TMPDIR/ubroid_chroot.log"
LOCK="$TMPDIR/ubroid_launch.lock"

if ! command -v su >/dev/null 2>&1; then
    echo "[!] 'su' tidak ditemukan. Pastikan perangkat sudah root dan izin Superuser aktif untuk Termux." >&2
    exit 1
fi

if ! su -mm -c "[ -d '$UBUNTU_ROOT/bin' ]"; then
    echo "[!] Rootfs Ubuntu tidak ditemukan di $UBUNTU_ROOT" >&2
    exit 1
fi

mount_chroot_fs() {
    cat <<EOF
set -e
UB="$UBUNTU_ROOT"
mkdir -p "\$UB/dev" "\$UB/proc" "\$UB/sys" "\$UB/tmp" "\$UB/sdcard"
mountpoint -q "\$UB/dev" || mount --bind /dev "\$UB/dev"
mkdir -p "\$UB/dev/pts" "\$UB/dev/shm"
mountpoint -q "\$UB/dev/pts" || mount -t devpts devpts "\$UB/dev/pts" -o gid=5,mode=620
mountpoint -q "\$UB/proc" || mount -t proc proc "\$UB/proc"
mountpoint -q "\$UB/sys" || mount -t sysfs sysfs "\$UB/sys"
mountpoint -q "\$UB/dev/shm" || mount -t tmpfs tmpfs "\$UB/dev/shm" -o mode=1777,size=$SHM_SIZE
if [ -d /sdcard ]; then
    mountpoint -q "\$UB/sdcard" || mount --bind /sdcard "\$UB/sdcard"
fi
if [ ! -s "\$UB/etc/resolv.conf" ] || [ -L "\$UB/etc/resolv.conf" ]; then
    rm -f "\$UB/etc/resolv.conf"
    printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' > "\$UB/etc/resolv.conf"
fi
if [ -L "\$UB/root/.ICEauthority" ]; then
    rm -f "\$UB/root/.ICEauthority"
fi
if [ ! -f "\$UB/root/.ICEauthority" ]; then
    touch "\$UB/root/.ICEauthority"
    chmod 600 "\$UB/root/.ICEauthority"
fi
EOF
}

if [ "$MODE" = "--cli" ] || [ "$MODE" = "cli" ]; then
    MOUNT_CMD="$(mount_chroot_fs)"
    exec su -mm -c "$MOUNT_CMD
exec /system/bin/chroot '$UBUNTU_ROOT' /usr/bin/env -i \
    HOME=/root TERM=xterm-256color \
    PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    LANG=C.UTF-8 \
    /bin/bash -l"
fi

# --- Mode GUI (Termux:X11 + XFCE4 + PulseAudio + Touch/Touchpad Bridge) ---
echo "=== UBUNTU CHROOT LAUNCH $(date) ===" > "$LOG"

if [ -f "$LOCK" ]; then
    now="$(date +%s)"
    mtime="$(stat -c %Y "$LOCK" 2>/dev/null || echo 0)"
    if [ $(( now - mtime )) -lt 5 ]; then
        echo "SKIP: launch already in progress" >> "$LOG"
        exit 0
    fi
fi
touch "$LOCK"

pkill -9 -f "^termux-x11" 2>/dev/null || true
pkill -9 -f "^/data/data/com.termux/files/usr/bin/termux-x11" 2>/dev/null || true
pkill -9 -f "ubroid_x11_bridge" 2>/dev/null || true
rm -f "$TMPDIR/.X11-unix/X0" 2>/dev/null || true
mkdir -p "$TMPDIR/.X11-unix"
chmod 1777 "$TMPDIR/.X11-unix"

# PulseAudio OpenSL ES bridge (needs `pkg install pulseaudio` in Termux)
if [ -x "/data/data/com.termux/files/usr/bin/pulseaudio" ]; then
    env -i HOME="$HOME" PREFIX=/data/data/com.termux/files/usr \
        PATH=/data/data/com.termux/files/usr/bin:/system/bin TMPDIR="$TMPDIR" \
        /data/data/com.termux/files/usr/bin/pulseaudio --start \
        --load="module-native-protocol-tcp auth-ip-acl=127.0.0.1 auth-anonymous=1" \
        --exit-idle-time=-1 >>"$LOG" 2>&1 || true
fi

# VirGL Vulkan GPU server (Mali-G57 / ANGLE Vulkan, multi-client; must run as Termux user)
VIRGL_SOCK_DIR="$TMPDIR/virgl_sock"
if [ -x "/data/data/com.termux/files/usr/bin/virgl_test_server_android" ]; then
    for _vp in $(pgrep -f "[v]irgl_test_server_android" 2>/dev/null || true); do kill -9 "$_vp" 2>/dev/null || true; done
    rm -rf "$VIRGL_SOCK_DIR" 2>/dev/null || true
    mkdir -p "$VIRGL_SOCK_DIR" && chmod 777 "$VIRGL_SOCK_DIR"
    nohup /data/data/com.termux/files/usr/bin/virgl_test_server_android \
        --multi-clients --angle-vulkan --socket-path "$VIRGL_SOCK_DIR/.virgl_test" \
        >>"$TMPDIR/virgl_gpu.log" 2>&1 </dev/null &
    for _ in $(seq 1 15); do [ -S "$VIRGL_SOCK_DIR/.virgl_test" ] && break; sleep 0.15; done
    chmod 777 "$VIRGL_SOCK_DIR/.virgl_test" 2>/dev/null || true
fi

DENSITY=$(/system/bin/dumpsys display 2>/dev/null | grep -o 'density [0-9]*' | head -n1 | awk '{print $2}')
[ -z "$DENSITY" ] || [ "$DENSITY" -le 0 ] 2>/dev/null && DENSITY=240
SCALE=$(( (DENSITY * 100) / 160 ))
[ "$SCALE" -lt 120 ] && SCALE=120
[ "$SCALE" -gt 320 ] && SCALE=320

/system/bin/am broadcast --user 0 -a com.termux.x11.CHANGE_PREFERENCE -p com.termux.x11 \
    --es fullscreen true \
    --es hideCutout true \
    --es screenIdleTimeout "Never (keep screen on)" \
    --es PIP false \
    --es dexMetaKeyCapture true \
    --es filterOutWinkey true \
    --es showAdditionalKbd false \
    --es displayResolutionMode scaled \
    --es displayScale "$SCALE" \
    --es forceOrientation landscape \
    --es touchMode "Direct touch" \
    --es swipeUpAction "toggle soft keyboard" \
    --es backButtonAction "toggle soft keyboard" \
    --es swipeDownAction "toggle additional key bar" \
    --es notificationButton0Action "toggle soft keyboard" \
    --es volumeUpAction "send volume up" \
    --es volumeDownAction "send volume down" >/dev/null 2>&1 || true

am start -n com.termux.x11/com.termux.x11.MainActivity >/dev/null 2>&1 || true

nohup /data/data/com.termux/files/usr/bin/termux-x11 "$DISPLAY_NUM" -ac >>"$LOG" 2>&1 &
for _ in $(seq 1 25); do
    [ -S "$TMPDIR/.X11-unix/X0" ] && break
    sleep 0.25
done

if [ ! -S "$TMPDIR/.X11-unix/X0" ]; then
    echo "ERROR: Socket Termux:X11 ($TMPDIR/.X11-unix/X0) tidak siap." | tee -a "$LOG" >&2
    exit 1
fi

# Lightweight Termux bridge: switches Direct Touch <-> Simulated Touchpad Mouse & Gboard from inside chroot (no ADB needed!)
(
    exec -a ubroid_x11_bridge bash -c '
        TM_FILE="/sdcard/.ubroid_touchmode"
        KB_FILE="/sdcard/.ubroid_keyboard"
        while true; do
            if [ -f "$TM_FILE" ]; then
                MODE="$(cat "$TM_FILE" 2>/dev/null | tr -d " \r\n")"
                rm -f "$TM_FILE" 2>/dev/null || true
                if [ "$MODE" = "touchpad" ]; then
                    /system/bin/am broadcast --user 0 -a com.termux.x11.CHANGE_PREFERENCE -p com.termux.x11 --es touchMode "Trackpad" >/dev/null 2>&1 || true
                elif [ "$MODE" = "direct" ]; then
                    /system/bin/am broadcast --user 0 -a com.termux.x11.CHANGE_PREFERENCE -p com.termux.x11 --es touchMode "Direct touch" >/dev/null 2>&1 || true
                fi
            fi
            if [ -f "$KB_FILE" ]; then
                rm -f "$KB_FILE" 2>/dev/null || true
                /system/bin/am broadcast --user 0 -a com.termux.x11.ACTION_CUSTOM -p com.termux.x11 --es what "swipeUp" >/dev/null 2>&1 || true
            fi
            sleep 0.35
        done
    '
) >/dev/null 2>&1 &
BRIDGE_PID=$!
trap "kill $BRIDGE_PID 2>/dev/null || true" EXIT INT TERM

MOUNT_CMD="$(mount_chroot_fs)"
su -mm -c "$MOUNT_CMD
umount -l '$UBUNTU_ROOT/tmp/.X11-unix' 2>/dev/null || true
mkdir -p '$UBUNTU_ROOT/tmp/.X11-unix'
mount --bind '$TMPDIR/.X11-unix' '$UBUNTU_ROOT/tmp/.X11-unix'
chmod 1777 '$UBUNTU_ROOT/tmp/.X11-unix'
if [ -S '$VIRGL_SOCK_DIR/.virgl_test' ]; then
    umount -l '$UBUNTU_ROOT/tmp/virgl_sock' 2>/dev/null || true
    mkdir -p '$UBUNTU_ROOT/tmp/virgl_sock'
    mount --bind '$VIRGL_SOCK_DIR' '$UBUNTU_ROOT/tmp/virgl_sock'
    cat << 'GPROF' > '$UBUNTU_ROOT/etc/profile.d/ubroid-gpu.sh'
if [ -S /tmp/virgl_sock/.virgl_test ]; then
  export GALLIUM_DRIVER=virpipe
  export VTEST_SOCKET_NAME=/tmp/virgl_sock/.virgl_test
  export MESA_GL_VERSION_OVERRIDE=4.0
fi
export PULSE_SERVER=tcp:127.0.0.1:4713
export PULSE_LATENCY_MSEC=60
GPROF
    chmod 644 '$UBUNTU_ROOT/etc/profile.d/ubroid-gpu.sh'
fi
# Shield core Termux/X11/GPU/Audio processes from Android LMK kills on 4 GB devices
for _pat in "com.termux$" "com.termux.x11" "virgl_test_server_android" "pulseaudio" "termux-x11"; do
    for _p in \$(pgrep -f "\$_pat" 2>/dev/null || true); do
        echo -900 > "/proc/\$_p/oom_score_adj" 2>/dev/null || true
    done
done
exec /system/bin/chroot '$UBUNTU_ROOT' /usr/bin/env -i \
    HOME=/root TERM=xterm-256color \
    PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    DISPLAY='$DISPLAY_NUM' PULSE_SERVER=tcp:127.0.0.1:4713 PULSE_LATENCY_MSEC=60 \
    XDG_CURRENT_DESKTOP=XFCE XDG_SESSION_TYPE=x11 \
    NO_AT_BRIDGE=1 MALLOC_ARENA_MAX=2 LP_NUM_THREADS=4 LANG=C.UTF-8 \
    /bin/bash -c 'rm -rf /root/.cache/sessions/* 2>/dev/null; exec dbus-launch --exit-with-session startxfce4'" >>"$LOG" 2>&1
