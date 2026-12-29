// Adapted for dex-desktop from Genymobile/scrcpy, Apache-2.0.
// Copyright (C) 2018 Genymobile, (C) 2018-2026 Romain Vimont.
package com.dexclone.server;

import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;

final class FakeContext extends ContextWrapper {
    static final String PACKAGE = "com.android.shell";
    static final int SHELL_UID = 2000;

    FakeContext(Context base) {
        super(base);
    }

    @Override
    public String getPackageName() {
        return PACKAGE;
    }

    @Override
    public String getOpPackageName() {
        return PACKAGE;
    }

    @Override
    public AttributionSource getAttributionSource() {
        return new AttributionSource.Builder(SHELL_UID).setPackageName(PACKAGE).build();
    }

    @Override
    public int getDeviceId() {
        return 0;
    }

    @Override
    public Context getApplicationContext() {
        return this;
    }
}
