// Adapted for dex-desktop from Genymobile/scrcpy, Apache-2.0.
// Copyright (C) 2018 Genymobile, (C) 2018-2026 Romain Vimont.
package com.dexclone.server.wrappers;

import android.content.Context;
import android.hardware.input.InputManager;
import android.view.InputEvent;
import android.view.MotionEvent;

import java.lang.reflect.Method;
import java.util.Objects;

public final class InputManagerWrapper {
    private final InputManager manager;
    private final int displayId;
    private final Method inject;
    private final Method setDisplayId;
    private final Method setActionButton;

    public InputManagerWrapper(Context context, int displayId) throws ReflectiveOperationException {
        if (displayId <= 0) {
            throw new IllegalArgumentException("Input requires a virtual display");
        }
        this.displayId = displayId;
        manager = Objects.requireNonNull((InputManager) context.getSystemService(Context.INPUT_SERVICE));
        inject = method(InputManager.class, "injectInputEvent", InputEvent.class, int.class);
        setDisplayId = method(InputEvent.class, "setDisplayId", int.class);
        setActionButton = method(MotionEvent.class, "setActionButton", int.class);
    }

    private static Method method(Class<?> owner, String name, Class<?>... types) throws NoSuchMethodException {
        try {
            return owner.getMethod(name, types);
        } catch (NoSuchMethodException | RuntimeException e) {
            System.err.println(owner.getName() + "." + name + " lookup failed: " + e);
            throw e;
        }
    }

    public boolean send(InputEvent event, int actionButton) {
        Method operation = setDisplayId;
        try {
            // No injection path may bypass this call, even for synthesized text.
            operation.invoke(event, displayId);
            if (actionButton != 0) {
                operation = setActionButton;
                operation.invoke(event, actionButton);
            }
            operation = inject;
            boolean accepted = (boolean) operation.invoke(manager, event, 0);
            if (!accepted) {
                System.err.println("InputManager.injectInputEvent rejected event on display " + displayId);
            }
            return accepted;
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.err.println(operation.getName() + " failed, dropping event: " + e
                    + (e.getCause() == null ? "" : " (" + e.getCause() + ")"));
            return false;
        }
    }
}
