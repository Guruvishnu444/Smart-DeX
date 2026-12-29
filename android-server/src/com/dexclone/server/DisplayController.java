// Adapted for dex-desktop from Genymobile/scrcpy, Apache-2.0.
// Copyright (C) 2018 Genymobile, (C) 2018-2026 Romain Vimont.
package com.dexclone.server;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.view.Surface;

import java.lang.reflect.Constructor;

final class DisplayController implements AutoCloseable {
    // DisplayManager and NewDisplayCapture flags, fixed to the requested API 34+ set.
    private static final int FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
            | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            | (1 << 6)   // SUPPORTS_TOUCH
            | (1 << 7)   // ROTATES_WITH_CONTENT
            | (1 << 8)   // DESTROY_CONTENT_ON_REMOVAL
            | (1 << 10)  // TRUSTED
            | (1 << 11)  // OWN_DISPLAY_GROUP
            | (1 << 12)  // ALWAYS_UNLOCKED
            | (1 << 13)  // TOUCH_FEEDBACK_DISABLED
            | (1 << 14)  // OWN_FOCUS
            | (1 << 15); // DEVICE_DISPLAY_GROUP

    private final VirtualDisplay display;
    final int id;

    DisplayController(FakeContext context, Main.Options options, Surface surface)
            throws ReflectiveOperationException {
        DisplayManager manager;
        try {
            Constructor<DisplayManager> ctor = DisplayManager.class.getDeclaredConstructor(Context.class);
            ctor.setAccessible(true);
            manager = ctor.newInstance(context);
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.err.println("DisplayManager.<init>(Context) failed: " + e);
            throw e;
        }
        try {
            display = manager.createVirtualDisplay("dexclone", options.width, options.height,
                    options.dpi, surface, FLAGS);
        } catch (SecurityException e) {
            System.err.println("DisplayManager.createVirtualDisplay refused flags 0x"
                    + Integer.toHexString(FLAGS) + ": " + e);
            throw e;
        }
        if (display == null) {
            throw new IllegalStateException("createVirtualDisplay returned null");
        }
        try {
            id = display.getDisplay().getDisplayId();
            if (id <= 0) {
                throw new IllegalStateException("Refusing display " + id);
            }
        } catch (RuntimeException e) {
            display.release();
            throw e;
        }
    }

    @Override
    public void close() {
        display.release();
    }
}
