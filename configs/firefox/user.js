// UbRoid anti-tearing, hybrid Mali-G57 WebGL (EGL), & 4GB RAM config for Firefox on Termux:X11
user_pref("gfx.webrender.all", true);
user_pref("gfx.webrender.software", false);
user_pref("gfx.x11-egl.force-enabled", true);
user_pref("gfx.x11-egl.force-disabled", false);
user_pref("gfx.webrender.max-partial-present-rects", 0);
user_pref("gfx.webrender.allow-partial-present-buffer-age", false);
user_pref("webgl.force-enabled", true);
user_pref("media.av1.enabled", false);
user_pref("media.hardware-video-decoding.enabled", false);
user_pref("browser.tabs.unloadOnLowMemory", true);
user_pref("dom.ipc.processCount", 2);
user_pref("browser.cache.memory.capacity", 65536);
user_pref("browser.sessionhistory.max_total_viewers", 1);
user_pref("toolkit.legacyUserProfileCustomizations.stylesheets", true);
