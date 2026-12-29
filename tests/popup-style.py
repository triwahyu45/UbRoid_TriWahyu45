"""Run on a GTK3 X11 display exposing an RGBA visual (e.g. xvfb-run -a)."""
import sys
from pathlib import Path

import gi

gi.require_version("Gtk", "3.0")
gi.require_version("Gdk", "3.0")
from gi.repository import Gtk, Gdk

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "bin"))
from _ubroid_gtk import use_rgba_visual

popup = Gtk.Window(decorated=False)
screen = popup.get_screen()
assert screen.get_rgba_visual() is not None, "test requires an ARGB visual"
use_rgba_visual(popup)
assert popup.get_visual() == screen.get_rgba_visual()

# GTK must draw the CSS surface itself; app-paintable skips that draw.
assert not popup.get_app_paintable()
css = Gtk.CssProvider()
css.load_from_data(b"window { background: #222222; border-radius: 12px; }")
popup.get_style_context().add_provider(css, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
popup.set_default_size(80, 60)
popup.show_all()
Gdk.Display.get_default().sync()
while Gtk.events_pending():
    Gtk.main_iteration_do(False)

pixbuf = Gdk.pixbuf_get_from_window(popup.get_window(), 0, 0, 80, 60)
assert pixbuf.get_has_alpha(), "expected RGBA pixels"
pixels = pixbuf.get_pixels()
assert pixels[3] == 0, "outer corner must remain transparent"
center = 30 * pixbuf.get_rowstride() + 40 * pixbuf.get_n_channels()
assert pixels[center:center + 4] == bytes((34, 34, 34, 255)), "missing popup fill"
popup.destroy()
