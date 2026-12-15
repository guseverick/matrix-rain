# SPDX-License-Identifier: GPL-3.0-or-later
"""Cross-platform windowing via moderngl-window (pyglet backend).

Replaces the original glx.py/xwindow.py (ctypes libX11/GLX, python-xlib) for
desktop use on macOS/Windows/Linux — moderngl-window creates the GL 3.3 core
context and pumps the platform event loop for us. Exposes the same minimal
surface the render loop needs: width/height, poll_resize(), swap(), close(),
plus a key callback used for Esc-to-quit and the language-toggle hotkey.
"""

import time

import pyglet.display

# moderngl-window 3.1.1's pyglet backend still calls pyglet.canvas.get_display()
# (fullscreen mode only) — pyglet 2.x renamed that module to pyglet.display
# with an identical get_display()/get_default_screen() API, so alias it back
# rather than pinning an older, otherwise-incompatible pyglet.
pyglet.canvas = pyglet.display

import moderngl_window as mglw

# Windows' own screensaver contract (learn.microsoft.com/.../screen-saver-command-line)
# requires a real .scr to exit on ANY mouse movement/click/scroll or key press, not
# just Esc — otherwise Windows never gets to show the lock screen on resume. macOS's
# fullscreen overlay is dismissed externally instead (see macos/idle_watcher.py, which
# kills the subprocess itself on activity), so this only needs to be opt-in.
INPUT_GRACE_SECONDS = 1.0  # ignore input right after launch (Windows' cursor still settling from /s)
MOUSE_MOVE_THRESHOLD = 4  # pixels; filters cursor jitter, not a real "user is back" move


class AppWindow:
    def __init__(self, width, height, *, fullscreen=False, title="matrix-rain",
                 on_language_toggle=None, close_on_any_input=False):
        window_cls = mglw.get_local_window_cls("pyglet")
        self._win = window_cls(
            title=title,
            gl_version=(3, 3),
            size=(width, height),
            fullscreen=fullscreen,
            resizable=not fullscreen,
            vsync=True,
            cursor=False,
        )
        self._resized = None
        self._closing = False
        self._on_language_toggle = on_language_toggle
        self._close_on_any_input = close_on_any_input
        self._start_time = time.monotonic()
        self._win.resize_func = self._on_resize
        self._win.key_event_func = self._on_key
        if close_on_any_input:
            self._win.mouse_position_event_func = self._on_mouse_move
            self._win.mouse_press_event_func = self._on_mouse_press
            self._win.mouse_scroll_event_func = self._on_mouse_scroll

    @property
    def ctx(self):
        return self._win.ctx

    @property
    def width(self):
        """Physical framebuffer width in pixels (not logical window points) —
        on a Retina/HiDPI display these differ, and rendering at the logical
        size upscales blurrily onto the real backing store."""
        return self._win.buffer_width

    @property
    def height(self):
        return self._win.buffer_height

    def _on_resize(self, width, height):
        self._resized = (width, height)

    def _on_key(self, key, action, modifiers):
        keys = self._win.keys
        if action != keys.ACTION_PRESS:
            return
        if self._close_on_any_input:
            self._closing = True
            return
        if key == keys.ESCAPE:
            self._closing = True
        elif key == keys.L and self._on_language_toggle is not None:
            self._on_language_toggle()

    def _past_grace_period(self) -> bool:
        return time.monotonic() - self._start_time >= INPUT_GRACE_SECONDS

    def _on_mouse_move(self, x, y, dx, dy):
        if self._past_grace_period() and (abs(dx) > MOUSE_MOVE_THRESHOLD or abs(dy) > MOUSE_MOVE_THRESHOLD):
            self._closing = True

    def _on_mouse_press(self, x, y, button):
        if self._past_grace_period():
            self._closing = True

    def _on_mouse_scroll(self, x_offset, y_offset):
        if self._past_grace_period():
            self._closing = True

    def poll_resize(self):
        """Return (w, h) if the window was resized since the last call, else None."""
        resized, self._resized = self._resized, None
        return resized

    @property
    def should_close(self) -> bool:
        return self._closing or self._win.is_closing

    def swap(self):
        """Bind the default framebuffer, present the frame, pump window events."""
        self._win.use()
        self._win.swap_buffers()

    def close(self):
        self._win.destroy()
