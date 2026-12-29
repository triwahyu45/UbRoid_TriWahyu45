"""Shared visual setup for UbRoid's GTK3 windows."""


def use_rgba_visual(window):
    """Request alpha before realization; keep GTK's normal CSS background draw."""
    visual = window.get_screen().get_rgba_visual()
    if visual is not None:
        window.set_visual(visual)
