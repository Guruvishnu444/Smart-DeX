package com.dexclone.server;

import java.nio.ByteBuffer;

final class Protocol {
    static final String VIDEO = "dex_desktop_video";
    static final String CONTROL = "dex_desktop_control";

    static final int CONFIG = 1;
    static final int KEYFRAME = 2;

    static final int MOUSE = 1;
    static final int SCROLL = 2;
    static final int KEY = 3;
    static final int TEXT = 4;
    static final int CLIPBOARD = 5;
    static final int LAUNCH_APP = 6;
    static final int REQUEST_KEYFRAME = 7;
    static final int SCREEN_POWER = 8;
    static final int MAX_PAYLOAD = 262144;

    private Protocol() {}

    // ByteBuffer defaults to network byte order.
    static ByteBuffer streamHeader(int width, int height, int dpi, int displayId, int fps) {
        return ByteBuffer.allocate(32)
                .putInt(0x44455856).putShort((short) 1).putShort((short) 0) // DEXV v1
                .putInt(0x68323634) // h264
                .putInt(width).putInt(height).putInt(dpi).putInt(displayId)
                .putShort((short) fps).putShort((short) 0).flip();
    }

    static ByteBuffer frameHeader(int size, int flags, long ptsUs) {
        return ByteBuffer.allocate(16).putInt(size).putInt(flags).putLong(ptsUs).flip();
    }
}
