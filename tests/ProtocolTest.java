package com.dexclone.server;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class ProtocolTest implements ControlReader.Handler {
    private final List<String> events = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Main.Options defaults = new Main.Options(new String[0]);
        check(defaults.width == 1920 && defaults.height == 1080 && defaults.dpi == 180
                && defaults.fps == 60 && defaults.bitrate == 8_000_000, "defaults");
        check(new Main.Options(new String[]{"dpi=300"}).dpi == 220, "dpi upper limit");
        check(new Main.Options(new String[]{"dpi=1"}).dpi == 160, "dpi lower limit");

        check(Arrays.equals(Protocol.streamHeader(1920, 1080, 180, 5, 60).array(), new byte[]{
                68, 69, 88, 86, 0, 1, 0, 0, 104, 50, 54, 52, 0, 0, 7, -128, 0, 0, 4, 56,
                0, 0, 0, -76, 0, 0, 0, 5, 0, 60, 0, 0}), "stream header");
        check(Arrays.equals(Protocol.frameHeader(256, 2, 0x0102030405060708L).array(), new byte[]{
                0, 0, 1, 0, 0, 0, 0, 2, 1, 2, 3, 4, 5, 6, 7, 8}), "frame header");

        ByteBuffer nal = ByteBuffer.wrap(new byte[]{0, 0, 0, 2, 103, 12, 0, 0, 0, 2, 104, 13});
        ByteBuffer annex = ByteBuffer.wrap(new byte[]{0, 0, 0, 1, 103, 12, 0, 0, 0, 1, 104, 13});
        check(VideoStreamer.annexB(nal).equals(annex), "AVCC conversion");
        check(VideoStreamer.annexB(annex).equals(annex), "Annex B pass-through");

        byte[][] records = {
                packet(1, ByteBuffer.allocate(12).putInt(0x01010001).putInt(9).putInt(10).array()),
                packet(2, ByteBuffer.allocate(16).putInt(11).putInt(12).putFloat(0.5f).putFloat(-1.5f).array()),
                packet(3, ByteBuffer.allocate(12).putInt(0x00020000).putInt(66).putInt(1).array()),
                packet(4, "Hi \u03bb".getBytes(StandardCharsets.UTF_8)),
                packet(5, new byte[]{-1, 2, 3}),
                packet(6, "com.android.settings".getBytes(StandardCharsets.UTF_8)),
                packet(8, new byte[]{1}),
                packet(7, new byte[0])
        };
        ProtocolTest test = new ProtocolTest();
        for (byte[] record : records) {
            StreamChecks.verify(record, input -> new ProtocolTest().parse(input));
            test.parse(new ByteArrayInputStream(record));
        }
        check(test.events.equals(Arrays.asList("mouse 1 1 1 9 10", "scroll 11 12 0.5 -1.5",
                "key 0 2 66 1", "Hi \u03bb", "com.android.settings", "sync")), "decoded events");
        test.parse(new ByteArrayInputStream(packet(5, new byte[262144])));
        reject(packet(1, new byte[11]));
        reject(packet(2, new byte[15]));
        reject(packet(3, new byte[13]));
        reject(packet(4, new byte[]{(byte) 0xc0, (byte) 0x80}));
        reject(packet(7, new byte[1]));
        reject(packet(8, new byte[0]));
        reject(packet(9, new byte[0]));
        reject(ByteBuffer.allocate(8).putInt(0x04000000).putInt(-1).array());
        reject(ByteBuffer.allocate(8).putInt(0x04000000).putInt(262145).array());
        reject(packet(2, ByteBuffer.allocate(16).putFloat(8, Float.NaN).array()));
        reject(packet(1, ByteBuffer.allocate(12).putInt(4, 1920).array()));
        System.out.println("Passed headers, options, AVC, all 8 control types, fragmentation, EOF and validation");
    }

    private static byte[] packet(int type, byte[] body) {
        return ByteBuffer.allocate(8 + body.length).put((byte) type).put((byte) 0)
                .putShort((short) 42).putInt(body.length).put(body).array();
    }

    private void parse(InputStream input) throws Exception {
        new ControlReader(input, this, 1920, 1080).readLoop();
    }

    private static void reject(byte[] record) throws Exception {
        try {
            new ProtocolTest().parse(new ByteArrayInputStream(record));
        } catch (java.net.ProtocolException | java.nio.charset.CharacterCodingException expected) {
            return;
        }
        throw new AssertionError("Malformed packet accepted");
    }

    private static void check(boolean result, String message) {
        if (!result) {
            throw new AssertionError(message);
        }
    }

    public void mouse(int action, int button, int buttons, int x, int y) {
        events.add("mouse " + action + " " + button + " " + buttons + " " + x + " " + y);
    }

    public void scroll(int x, int y, float h, float v) {
        events.add("scroll " + x + " " + y + " " + h + " " + v);
    }

    public void key(int action, int repeat, int keyCode, int meta) {
        events.add("key " + action + " " + repeat + " " + keyCode + " " + meta);
    }

    public void text(String value) { events.add(value); }
    public void launch(String name) { events.add(name); }
    public void requestKeyframe() { events.add("sync"); }
}
