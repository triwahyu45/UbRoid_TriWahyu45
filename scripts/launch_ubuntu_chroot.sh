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

# Verifikasi rootfs ada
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
# Hapus symlink .ICEauthority bekas migrasi PRoot agar xfce4-session tidak gagal start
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

# --- Mode GUI (Termux:X11 + XFCE4) ---
echo "=== UBUNTU CHROOT LAUNCH $(date) ===" > "$LOG"

# Cegah overlap peluncuran (misal dari trigger apk berulang)
if [ -f "$LOCK" ]; then
    now="$(date +%s)"
    mtime="$(stat -c %Y "$LOCK" 2>/dev/null || echo 0)"
    if [ $(( now - mtime )) -lt 5 ]; then
        echo "SKIP: launch already in progress" >> "$LOG"
        exit 0
    fi
fi
touch "$LOCK"

# Bersihkan instance X11 lama tanpa membunuh shell sendiri
pkill -9 -f "^termux-x11" 2>/dev/null || true
pkill -9 -f "^/data/data/com.termux/files/usr/bin/termux-x11" 2>/dev/null || true
rm -f "$TMPDIR/.X11-unix/X0" 2>/dev/null || true
mkdir -p "$TMPDIR/.X11-unix"
chmod 1777 "$TMPDIR/.X11-unix"

# PulseAudio opsional (non-blocking)
if [ -x "/data/data/com.termux/files/usr/bin/pulseaudio" ]; then
    env -i HOME="$HOME" PREFIX=/data/data/com.termux/files/usr \
        PATH=/data/data/com.termux/files/usr/bin:/system/bin TMPDIR="$TMPDIR" \
        /data/data/com.termux/files/usr/bin/pulseaudio --start \
        --load="module-native-protocol-tcp auth-ip-acl=127.0.0.1 auth-anonymous=1" \
        --exit-idle-time=-1 >/dev/null 2>&1 || true
fi

am start -n com.termux.x11/com.termux.x11.MainActivity >/dev/null 2>&1 || true

# Jalankan Termux:X11 tanpa auth lokal agar dapat diakses root chroot
nohup /data/data/com.termux/files/usr/bin/termux-x11 "$DISPLAY_NUM" -ac >>"$LOG" 2>&1 &
for _ in $(seq 1 25); do
    [ -S "$TMPDIR/.X11-unix/X0" ] && break
    sleep 0.25
done

if [ ! -S "$TMPDIR/.X11-unix/X0" ]; then
    echo "ERROR: Socket Termux:X11 ($TMPDIR/.X11-unix/X0) tidak siap." | tee -a "$LOG" >&2
    exit 1
fi

MOUNT_CMD="$(mount_chroot_fs)"
# Gunakan su -mm (global mount namespace) agar bind-mount .X11-unix terlihat di dalam chroot
su -mm -c "$MOUNT_CMD
umount -l '$UBUNTU_ROOT/tmp/.X11-unix' 2>/dev/null || true
mkdir -p '$UBUNTU_ROOT/tmp/.X11-unix'
mount --bind '$TMPDIR/.X11-unix' '$UBUNTU_ROOT/tmp/.X11-unix'
chmod 1777 '$UBUNTU_ROOT/tmp/.X11-unix'
exec /system/bin/chroot '$UBUNTU_ROOT' /usr/bin/env -i \
    HOME=/root TERM=xterm-256color \
    PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    DISPLAY='$DISPLAY_NUM' PULSE_SERVER=127.0.0.1 \
    XDG_CURRENT_DESKTOP=XFCE XDG_SESSION_TYPE=x11 \
    NO_AT_BRIDGE=1 MALLOC_ARENA_MAX=2 LP_NUM_THREADS=4 VBLANK_MODE=0 LANG=C.UTF-8 \
    /bin/bash -c 'rm -rf /root/.cache/sessions/* 2>/dev/null; exec dbus-launch --exit-with-session startxfce4'" >>"$LOG" 2>&1
