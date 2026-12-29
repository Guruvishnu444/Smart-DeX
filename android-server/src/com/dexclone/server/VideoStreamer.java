package com.dexclone.server;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Bundle;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;

final class VideoStreamer implements AutoCloseable {
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private final Main.Options options;
    private final MediaCodec codec;
    private final Surface surface;
    private FileDescriptor output;
    private boolean started;

    VideoStreamer(Main.Options options) throws IOException {
        this.options = options;
        MediaCodec candidate;
        try {
            candidate = configuredEncoder(true);
        } catch (RuntimeException e) {
            System.err.println("MediaCodec.configure failed: " + e
                    + ". Retrying once without KEY_PRIORITY and KEY_LATENCY");
            candidate = configuredEncoder(false);
        }
        codec = candidate;
        try {
            surface = codec.createInputSurface();
        } catch (RuntimeException e) {
            codec.release();
            throw e;
        }
    }

    private MediaCodec configuredEncoder(boolean lowLatency) throws IOException {
        MediaFormat format = format(lowLatency);
        MediaCodec encoder = MediaCodec.createEncoderByType(MIME);
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            return encoder;
        } catch (RuntimeException e) {
            encoder.release();
            throw e;
        }
    }

    private MediaFormat format(boolean lowLatency) {
        MediaFormat format = MediaFormat.createVideoFormat(MIME, options.width, options.height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        format.setInteger(MediaFormat.KEY_BIT_RATE, options.bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, options.fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10);
        format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L);
        format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
        if (lowLatency) {
            format.setInteger(MediaFormat.KEY_PRIORITY, 0);
            format.setInteger(MediaFormat.KEY_LATENCY, 1);
        }
        return format;
    }

    Surface surface() {
        return surface;
    }

    void start(FileDescriptor fd, int displayId) throws IOException {
        output = fd;
        writeAll(Protocol.streamHeader(options.width, options.height, options.dpi, displayId, options.fps));
        codec.start();
        started = true;
    }

    void requestKeyframe() {
        Bundle params = new Bundle();
        params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
        codec.setParameters(params);
    }

    void drain() throws IOException, ErrnoException {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        ByteArrayOutputStream partial = null;
        int flags = 0;
        long pts = 0;
        StructPollfd poll = new StructPollfd();
        poll.fd = output;
        poll.events = (short) OsConstants.POLLIN;
        StructPollfd[] peer = {poll};
        while (!Thread.currentThread().isInterrupted()) {
            int index = codec.dequeueOutputBuffer(info, 50_000);
            if (index < 0) {
                // A static display may produce no frames. The video channel is send-only.
                if (Os.poll(peer, 0) > 0) {
                    return;
                }
                continue;
            }
            try {
                if (partial == null) {
                    pts = info.presentationTimeUs;
                    flags = 0;
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    flags |= Protocol.CONFIG;
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                    flags |= Protocol.KEYFRAME;
                }
                boolean more = (info.flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0;
                if (info.size > 0 || partial != null) {
                    ByteBuffer data = codec.getOutputBuffer(index);
                    if (data == null) {
                        throw new IOException("Missing encoder buffer " + index);
                    }
                    data.limit(info.offset + info.size).position(info.offset);
                    if (more || partial != null) {
                        if (partial == null) {
                            partial = new ByteArrayOutputStream(info.size);
                        }
                        byte[] bytes = new byte[info.size];
                        data.get(bytes);
                        partial.write(bytes, 0, bytes.length);
                        if (!more) {
                            data = ByteBuffer.wrap(partial.toByteArray());
                            partial = null;
                        }
                    }
                    if (!more && data.hasRemaining()) {
                        ByteBuffer payload = annexB(data.slice());
                        writeAll(Protocol.frameHeader(payload.remaining(), flags, pts));
                        writeAll(payload);
                    }
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    return;
                }
            } finally {
                codec.releaseOutputBuffer(index, false);
            }
        }
    }

    // Android AVC encoders normally return Annex B. Normalize length-prefixed NALs
    // when a vendor encoder returns an AVCC access unit instead.
    static ByteBuffer annexB(ByteBuffer data) throws IOException {
        if (data.remaining() >= 4 && (data.getInt(0) == 1 || (data.getInt(0) >>> 8) == 1)) {
            return data;
        }
        ByteBuffer converted = ByteBuffer.allocate(data.remaining());
        while (data.hasRemaining()) {
            if (data.remaining() < 4) {
                throw new IOException("Truncated AVC length");
            }
            int size = data.getInt();
            if (size <= 0 || size > data.remaining()) {
                throw new IOException("Invalid AVC NAL size " + size);
            }
            ByteBuffer nal = data.slice();
            nal.limit(size);
            converted.putInt(1).put(nal);
            data.position(data.position() + size);
        }
        return converted.flip();
    }

    private void writeAll(ByteBuffer data) throws IOException {
        while (data.hasRemaining()) {
            try {
                int before = data.position();
                int count = Os.write(output, data);
                if (count <= 0) {
                    throw new EOFException("Video write returned " + count);
                }
                data.position(before + count);
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.EINTR) {
                    continue;
                }
                if (e.errno == OsConstants.EPIPE || e.errno == OsConstants.ECONNRESET) {
                    throw new EOFException("Video socket closed");
                }
                throw new IOException("Video write failed", e);
            }
        }
    }

    @Override
    public void close() {
        try {
            if (started) {
                codec.stop();
            }
        } finally {
            try {
                surface.release();
            } finally {
                codec.release();
            }
        }
    }
}
