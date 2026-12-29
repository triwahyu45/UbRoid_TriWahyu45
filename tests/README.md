# GTK3 regressions

Run from the repository root on Ubuntu with `libgtk-3-dev`, `gcc`, `pkg-config`, `xvfb`, `xauth`, `python3-gi`, and `gir1.2-gtk-3.0`:

```sh
make -C src
cc tests/panel-style.c $(pkg-config --cflags --libs gtk+-3.0) -o tests/panel-style
for css in configs/gtk.css configs/profiles/{desktop,touch}/gtk.css; do
    xvfb-run -a env LD_PRELOAD="$PWD/src/libnogap.so" tests/panel-style "$css" || exit
done
xvfb-run -a python3 -B tests/popup-style.py
```

The panel test checks the XFCE-style window mapping contract, rounded transparent dock corners, a visible dock border, a flat top bar, and isolation from ordinary windows. The popup test captures a real GTK window to check that RGBA preserves both its rounded corner and its fill.
