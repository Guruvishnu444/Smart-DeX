package com.dexclone.server;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

import java.io.IOException;
import java.net.ProtocolException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class AppLauncher {
    private static final Pattern PACKAGE = Pattern.compile("^[A-Za-z0-9_.]+$");
    private final Context context;
    private final int displayId;

    AppLauncher(Context context, int displayId) {
        this.context = context;
        this.displayId = displayId;
    }

    void launch(String name) throws IOException, InterruptedException {
        if (!PACKAGE.matcher(name).matches()) {
            throw new ProtocolException("Invalid package name");
        }
        Intent intent = context.getPackageManager().getLaunchIntentForPackage(name);
        ComponentName component = intent == null ? null : intent.getComponent();
        if (component == null || !name.equals(component.getPackageName())) {
            System.err.println("No launchable component for " + name);
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ActivityOptions options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId);
        int target = options.getLaunchDisplayId();
        if (target <= 0 || target != displayId) {
            throw new IllegalStateException("Refusing launch on display " + target);
        }
        Process process = new ProcessBuilder("am", "start", "--display", Integer.toString(target),
                "-n", component.flattenToShortString(), "-f", Integer.toString(intent.getFlags()))
                .redirectOutput(ProcessBuilder.Redirect.INHERIT)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                throw new IOException("am start timed out");
            }
            if (process.exitValue() != 0) {
                System.err.println("am start failed for " + name + " with exit " + process.exitValue());
            }
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }
}
