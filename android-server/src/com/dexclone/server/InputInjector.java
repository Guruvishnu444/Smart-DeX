package com.dexclone.server;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;

import com.dexclone.server.wrappers.InputManagerWrapper;

import java.io.IOException;
import java.net.ProtocolException;
import java.util.HashMap;
import java.util.Map;

final class InputInjector implements ControlReader.Handler {
    private final InputManagerWrapper input;
    private final KeyCharacterMap keyboard = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
    private final Map<Integer, Long> keyDownTimes = new HashMap<>();
    private final AppLauncher launcher;
    private final VideoStreamer video;
    private long mouseDownTime;
    private int buttons;

    InputInjector(FakeContext context, int displayId, VideoStreamer video) throws ReflectiveOperationException {
        input = new InputManagerWrapper(context, displayId);
        launcher = new AppLauncher(context, displayId);
        this.video = video;
    }

    @Override
    public void mouse(int action, int button, int mask, int x, int y) throws ProtocolException {
        // The wire mask describes the buttons held after this transition.
        long now = SystemClock.uptimeMillis();
        if (action == 0) {
            if (mask != buttons) {
                throw new ProtocolException("Mouse move changed button state");
            }
            motion(now, buttons == 0 ? MotionEvent.ACTION_HOVER_MOVE : MotionEvent.ACTION_MOVE,
                    x, y, 0, 0, 0);
            return;
        }
        int changed = 1 << (button - 1);
        if ((buttons ^ mask) != changed || ((mask & changed) != 0) != (action == 1)) {
            throw new ProtocolException("Inconsistent mouse button state");
        }
        boolean first = buttons == 0;
        buttons = mask;
        if (action == 1) {
            if (first) {
                mouseDownTime = now;
                motion(now, MotionEvent.ACTION_DOWN, x, y, 0, 0, 0);
            }
            motion(now, MotionEvent.ACTION_BUTTON_PRESS, x, y, changed, 0, 0);
        } else {
            motion(now, MotionEvent.ACTION_BUTTON_RELEASE, x, y, changed, 0, 0);
            if (buttons == 0) {
                motion(now, MotionEvent.ACTION_UP, x, y, 0, 0, 0);
                mouseDownTime = 0;
            }
        }
    }

    @Override
    public void scroll(int x, int y, float h, float v) {
        motion(SystemClock.uptimeMillis(), MotionEvent.ACTION_SCROLL, x, y, 0, h, v);
    }

    private void motion(long now, int action, int x, int y, int changed, float h, float v) {
        MotionEvent.PointerProperties pointer = new MotionEvent.PointerProperties();
        pointer.id = 0;
        pointer.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords point = new MotionEvent.PointerCoords();
        point.x = x;
        point.y = y;
        point.pressure = buttons == 0 ? 0 : 1;
        if (action == MotionEvent.ACTION_SCROLL) {
            point.setAxisValue(MotionEvent.AXIS_HSCROLL, h);
            point.setAxisValue(MotionEvent.AXIS_VSCROLL, v);
        }
        MotionEvent event = MotionEvent.obtain(mouseDownTime == 0 ? now : mouseDownTime, now,
                action, 1, new MotionEvent.PointerProperties[]{pointer}, new MotionEvent.PointerCoords[]{point},
                0, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            input.send(event, changed);
        } finally {
            event.recycle();
        }
    }

    @Override
    public void key(int action, int repeat, int code, int meta) throws ProtocolException {
        if (code > KeyEvent.getMaxKeyCode()) {
            throw new ProtocolException("Invalid key code");
        }
        long now = SystemClock.uptimeMillis();
        if (action == KeyEvent.ACTION_DOWN && repeat == 0) {
            keyDownTimes.put(code, now);
        }
        long down = keyDownTimes.getOrDefault(code, now);
        if (action == KeyEvent.ACTION_UP) {
            keyDownTimes.remove(code);
        }
        input.send(new KeyEvent(down, now, action, code, repeat, meta, KeyCharacterMap.VIRTUAL_KEYBOARD,
                0, 0, InputDevice.SOURCE_KEYBOARD), 0);
    }

    @Override
    public void text(String value) throws InterruptedException {
        for (int i = 0; i < value.length();) {
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            int codePoint = value.codePointAt(i);
            i += Character.charCount(codePoint);
            KeyEvent[] events = keyboard.getEvents(Character.toChars(codePoint));
            if (events == null) {
                System.err.printf("KeyCharacterMap cannot map U+%04X%n", codePoint);
            } else {
                for (KeyEvent event : events) {
                    input.send(event, 0);
                }
            }
        }
    }

    @Override
    public void launch(String packageName) throws IOException, InterruptedException {
        launcher.launch(packageName);
    }

    @Override
    public void requestKeyframe() {
        video.requestKeyframe();
    }
}
