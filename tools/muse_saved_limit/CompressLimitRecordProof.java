package com.scanwhirl.app.tools;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

public final class CompressLimitRecordProof {
    private static final long LIMIT = 2147483648L;
    private static int tested;

    private static byte[] encode(long bytes) throws IOException {
        var out = new ByteArrayOutputStream();
        CompressLimitRecord.write(out, bytes, LIMIT);
        return out.toByteArray();
    }
    private static Long restore(byte[] bytes, long ceiling) throws IOException {
        return CompressLimitRecord.read(new ByteArrayInputStream(bytes), ceiling);
    }
    private static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Case " + (tested + 1));
        tested++;
    }
    public static void main(String[] args) throws Exception {
        long[] caps = {1, 47, 175123, 1001001, LIMIT};
        for (long choice : caps) {
            var record = encode(choice);
            equal(12, record.length);
            equal(choice, restore(record, LIMIT));
            equal(null, restore(Arrays.copyOf(record, 13), LIMIT));
        }
        equal(null, restore(encode(LIMIT), LIMIT - 1));
        for (int size = 0; size < 12; size++) equal(null, restore(Arrays.copyOf(encode(175123), size), LIMIT));
        for (long bad : new long[] {-1, 0, LIMIT + 1, Long.MAX_VALUE}) {
            var out = new ByteArrayOutputStream();
            try {
                CompressLimitRecord.write(out, bad, LIMIT);
                throw new AssertionError("Invalid limit was accepted");
            } catch (IllegalArgumentException expected) {
                equal(0, out.size());
            }
        }
        var version = encode(175123);
        version[3] = 2;
        equal(null, restore(version, LIMIT));
        equal(null, restore("filename.pdf".getBytes(StandardCharsets.UTF_8), LIMIT));
        var zero = encode(1);
        zero[11] = 0;
        equal(null, restore(zero, LIMIT));
        var neg = encode(1);
        neg[4] = (byte) 0xff;
        equal(null, restore(neg, LIMIT));
        System.out.println("Saved-limit record checks passed: " + tested);
    }
}
