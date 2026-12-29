package com.dexclone.server;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ProtocolException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

final class ControlReader {
    interface Handler {
        void mouse(int action, int button, int buttons, int x, int y) throws ProtocolException;
        void scroll(int x, int y, float h, float v);
        void key(int action, int repeat, int keyCode, int meta) throws ProtocolException;
        void text(String value) throws InterruptedException;
        void launch(String packageName) throws IOException, InterruptedException;
        void requestKeyframe();
    }

    private final DataInputStream in;
    private final Handler handler;
    private final int width;
    private final int height;

    ControlReader(InputStream input, Handler handler, int width, int height) {
        in = new DataInputStream(new BufferedInputStream(input));
        this.handler = handler;
        this.width = width;
        this.height = height;
    }

    void readLoop() throws IOException, InterruptedException {
        int type;
        while ((type = in.read()) != -1) {
            in.readUnsignedByte(); // flags
            int seq = in.readUnsignedShort();
            int size = in.readInt();
            if (!validSize(type, size)) {
                throw new ProtocolException("Invalid control type/length " + type + "/" + size + " at seq " + seq);
            }
            byte[] bytes = new byte[size];
            in.readFully(bytes);
            dispatch(type, ByteBuffer.wrap(bytes));
        }
    }

    private static boolean validSize(int type, int size) {
        if (size < 0 || size > Protocol.MAX_PAYLOAD) {
            return false;
        }
        switch (type) {
            case Protocol.MOUSE:
            case Protocol.KEY:
                return size == 12;
            case Protocol.SCROLL:
                return size == 16;
            case Protocol.TEXT:
            case Protocol.CLIPBOARD:
                return true;
            case Protocol.LAUNCH_APP:
                return size > 0;
            case Protocol.REQUEST_KEYFRAME:
                return size == 0;
            case Protocol.SCREEN_POWER:
                return size == 1;
            default:
                return false;
        }
    }

    private void checkPosition(int x, int y) throws ProtocolException {
        if (x < 0 || x >= width || y < 0 || y >= height) {
            throw new ProtocolException("Position outside virtual display");
        }
    }

    private void dispatch(int type, ByteBuffer data) throws IOException, InterruptedException {
        switch (type) {
            case Protocol.MOUSE: {
                int action = Byte.toUnsignedInt(data.get());
                int button = Byte.toUnsignedInt(data.get());
                int buttons = Short.toUnsignedInt(data.getShort());
                int x = data.getInt();
                int y = data.getInt();
                checkPosition(x, y);
                if (action > 2 || button > 3 || buttons > 7 || (action == 0) != (button == 0)) {
                    throw new ProtocolException("Invalid mouse action or button");
                }
                handler.mouse(action, button, buttons, x, y);
                break;
            }
            case Protocol.SCROLL: {
                int x = data.getInt();
                int y = data.getInt();
                float h = data.getFloat();
                float v = data.getFloat();
                checkPosition(x, y);
                if (!Float.isFinite(h) || !Float.isFinite(v)) {
                    throw new ProtocolException("Invalid scroll delta");
                }
                handler.scroll(x, y, h, v);
                break;
            }
            case Protocol.KEY: {
                int action = Byte.toUnsignedInt(data.get());
                int repeat = Byte.toUnsignedInt(data.get());
                int padding = data.getShort();
                int code = data.getInt();
                int meta = data.getInt();
                if (action > 1 || padding != 0 || code < 0) {
                    throw new ProtocolException("Invalid key packet");
                }
                handler.key(action, repeat, code, meta);
                break;
            }
            case Protocol.TEXT:
                handler.text(StandardCharsets.UTF_8.newDecoder().decode(data).toString());
                break;
            case Protocol.LAUNCH_APP:
                handler.launch(StandardCharsets.UTF_8.newDecoder().decode(data).toString());
                break;
            case Protocol.REQUEST_KEYFRAME:
                handler.requestKeyframe();
                break;
            case Protocol.CLIPBOARD:
            case Protocol.SCREEN_POWER:
                break; // Reserved for M4. The entire payload has already been consumed.
            default:
                throw new ProtocolException("Unknown type " + type);
        }
    }
}
