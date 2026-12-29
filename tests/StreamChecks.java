package com.dexclone.server;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Objects;

public final class StreamChecks {
    @FunctionalInterface
    public interface Parser {
        void parse(InputStream input) throws Exception;
    }

    public static void verify(byte[] singleRecord, Parser parser) throws Exception {
        Objects.requireNonNull(singleRecord, "singleRecord");
        Objects.requireNonNull(parser, "parser");

        succeeds(new byte[0], parser);
        succeeds(singleRecord, parser);
        byte[] twoRecords = Arrays.copyOf(singleRecord, singleRecord.length * 2);
        System.arraycopy(singleRecord, 0, twoRecords, singleRecord.length, singleRecord.length);
        succeeds(twoRecords, parser);

        for (int length = 1; length < singleRecord.length; length++) {
            LimitedInput input = new LimitedInput(Arrays.copyOf(singleRecord, length));
            try {
                parser.parse(input);
            } catch (EOFException expected) {
                continue;
            }
            throw new AssertionError("Expected EOFException for prefix of length " + length);
        }
    }

    private static void succeeds(byte[] bytes, Parser parser) throws Exception {
        LimitedInput input = new LimitedInput(bytes);
        parser.parse(input);
        if (input.consumed != bytes.length)
            throw new AssertionError("Parser consumed " + input.consumed + " of " + bytes.length + " bytes");
    }

    private static final class LimitedInput extends FilterInputStream {
        private int consumed;

        LimitedInput(byte[] bytes) {
            super(new ByteArrayInputStream(bytes));
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value != -1) consumed++;
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = super.read(buffer, offset, Math.min(length, 1));
            if (count > 0) consumed += count;
            return count;
        }
    }
}
