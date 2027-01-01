package com.dexclone.server;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Looper;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.EOFException;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

public final class Main {
    private Main() {}

    static final class Options {
        int width = 1920;
        int height = 1080;
        int dpi = 180;
        int fps = 60;
        int bitrate = 16_000_000;

        Options(String[] args) {
            for (String arg : args) {
                int split = arg.indexOf('=');
                if (split < 1) {
                    throw new IllegalArgumentException("Expected name=value, got " + arg);
                }
                int value = Integer.parseInt(arg.substring(split + 1));
                switch (arg.substring(0, split)) {
                    case "width": width = value; break;
                    case "height": height = value; break;
                    case "dpi": dpi = Math.max(160, Math.min(220, value)); break;
                    case "fps": fps = value; break;
                    case "bitrate": bitrate = value; break;
                    default: throw new IllegalArgumentException("Unknown option " + arg);
                }
            }
            if (width <= 0 || height <= 0 || bitrate <= 0 || fps <= 0 || fps > 65535) {
                throw new IllegalArgumentException("Dimensions and bitrate must be positive, fps must be 1..65535");
            }
        }
    }

    @SuppressWarnings("deprecation")
    public static void main(String[] args) {
        int status = 0;
        try {
            Looper.prepareMainLooper();
            int api = Build.VERSION.SDK_INT;
            System.err.println("dex-desktop on Android API " + api);
            if (api < 34) {
                throw new UnsupportedOperationException("Android API 34 or later required");
            }
            Options options = new Options(args);
            FakeContext context = Workarounds.setup();
            serve(context, options);
        } catch (Exception e) {
            e.printStackTrace(System.err);
            status = 1;
        }
        System.exit(status);
    }

    private static void serve(FakeContext context, Options options) throws Exception {
        try (LocalServerSocket videos = new LocalServerSocket(Protocol.VIDEO);
             LocalServerSocket controls = new LocalServerSocket(Protocol.CONTROL)) {
            System.err.println("Waiting for ADB video and control connections");
            try (LocalSocket video = acceptAdb(videos)) {
                // Notice a lost first connection even if the second one never arrives.
                StructPollfd[] pending = {readable(video.getFileDescriptor()), readable(controls.getFileDescriptor())};
                Os.poll(pending, -1);
                if (pending[0].revents != 0) {
                    return;
                }
                try (LocalSocket control = acceptAdb(controls);
                     VideoStreamer encoder = new VideoStreamer(options);
                     DisplayController display = new DisplayController(context, options, encoder.surface())) {
                    System.err.println("Virtual display " + display.id);
                    InputInjector handler = new InputInjector(context, display.id, encoder);
                    ControlReader reader = new ControlReader(control.getInputStream(), handler,
                            options.width, options.height);
                    try {
                        encoder.start(video.getFileDescriptor(), display.id);
                        runSession(video, control, encoder, reader);
                    } catch (EOFException e) {
                        System.err.println("Peer disconnected: " + e.getMessage());
                    }
                }
            }
        }
    }

    private static StructPollfd readable(java.io.FileDescriptor fd) {
        StructPollfd poll = new StructPollfd();
        poll.fd = fd;
        poll.events = (short) OsConstants.POLLIN;
        return poll;
    }

    private static LocalSocket acceptAdb(LocalServerSocket server) throws IOException {
        LocalSocket peer = server.accept();
        try {
            // Abstract sockets are also visible to local apps. Only accept adbd peers.
            int uid = peer.getPeerCredentials().getUid();
            if (uid != FakeContext.SHELL_UID && uid != 0) {
                throw new IOException("Refusing non-ADB socket peer uid " + uid);
            }
            return peer;
        } catch (IOException | RuntimeException e) {
            peer.close();
            throw e;
        }
    }

    private static void runSession(LocalSocket video, LocalSocket control, VideoStreamer encoder,
            ControlReader reader) throws Exception {
        AtomicReference<Exception> failure = new AtomicReference<>();
        Thread main = Thread.currentThread();
        Thread drain = new Thread(() -> {
            try {
                encoder.drain();
            } catch (Exception e) {
                if (!Thread.currentThread().isInterrupted()) {
                    failure.set(e);
                }
            } finally {
                main.interrupt();
                shutdown(control);
            }
        }, "dex-video");

        drain.start();
        try {
            reader.readLoop();
        } catch (IOException | InterruptedException e) {
            if (!Thread.currentThread().isInterrupted() && !(e instanceof InterruptedException)) {
                throw e;
            }
        } finally {
            // Interrupt alone cannot wake a blocking write to a stalled peer.
            drain.interrupt();
            shutdown(video);
            while (drain.isAlive()) {
                try {
                    drain.join();
                } catch (InterruptedException e) {
                    // The drain thread also wakes the control reader on disconnect.
                }
            }
            Thread.interrupted();
        }
        if (failure.get() != null) {
            throw failure.get();
        }
    }

    private static void shutdown(LocalSocket socket) {
        try {
            Os.shutdown(socket.getFileDescriptor(), OsConstants.SHUT_RDWR);
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.ENOTCONN) {
                System.err.println("Socket shutdown failed: " + e);
            }
        }
    }
}
