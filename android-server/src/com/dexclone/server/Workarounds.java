// Adapted for dex-desktop from Genymobile/scrcpy, Apache-2.0.
// Copyright (C) 2018 Genymobile, (C) 2018-2026 Romain Vimont.
package com.dexclone.server;

import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

final class Workarounds {
    private Workarounds() {}

    // app_process has no attached application. Populate the fields used by framework
    // services before creating the shell's context and initial Application.
    static FakeContext setup() throws Exception {
        String operation = "android.app.ActivityThread.<init>()";
        try {
            Class<?> type = Class.forName("android.app.ActivityThread");
            Object thread = instantiate(type);
            operation = "ActivityThread.sCurrentActivityThread";
            set(type, null, "sCurrentActivityThread", thread);
            operation = "ActivityThread.mSystemThread";
            set(type, thread, "mSystemThread", true);
            if (Build.VERSION.SDK_INT >= 31) {
                operation = "ConfigurationController.<init>(ActivityThreadInternal)";
                Constructor<?> ctor = Class.forName("android.app.ConfigurationController")
                        .getDeclaredConstructor(Class.forName("android.app.ActivityThreadInternal"));
                ctor.setAccessible(true);
                Object controller = ctor.newInstance(thread);
                operation = "ActivityThread.mConfigurationController";
                set(type, thread, "mConfigurationController", controller);
            }

            operation = "ActivityThread.AppBindData.<init>()";
            Class<?> bindType = Class.forName("android.app.ActivityThread$AppBindData");
            Object data = instantiate(bindType);
            ApplicationInfo info = new ApplicationInfo();
            info.packageName = FakeContext.PACKAGE;
            operation = "AppBindData.appInfo";
            set(bindType, data, "appInfo", info);
            operation = "ActivityThread.mBoundApplication";
            set(type, thread, "mBoundApplication", data);

            operation = "ActivityThread.getSystemContext()";
            Method getContext = type.getDeclaredMethod("getSystemContext");
            getContext.setAccessible(true);
            Context base = (Context) getContext.invoke(thread);
            if (base == null) {
                throw new IllegalStateException("Missing system context");
            }
            FakeContext context = new FakeContext(base);
            operation = "Instrumentation.newApplication()";
            Application app = Instrumentation.newApplication(Application.class, context);
            operation = "ActivityThread.mInitialApplication";
            set(type, thread, "mInitialApplication", app);
            return context;
        } catch (Exception e) {
            System.err.println(operation + " failed: " + e);
            throw e;
        }
    }

    private static Object instantiate(Class<?> type) throws ReflectiveOperationException {
        Constructor<?> ctor = type.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    private static void set(Class<?> type, Object receiver, String name, Object value)
            throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(receiver, value);
    }
}
