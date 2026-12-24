package com.scanwhirl.app.tools;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Exactly a format marker and a positive byte limit. No user or document data is representable. */
public final class CompressLimitRecord {
    private static final int VERSION_1 = 0x53574C01;

    public static void write(OutputStream output, long bytes, long ceiling) throws IOException {
        if (bytes < 1 || bytes > ceiling) throw new IllegalArgumentException("Invalid byte limit");
        DataOutputStream data = new DataOutputStream(output);
        data.writeInt(VERSION_1);
        data.writeLong(bytes);
    }

    public static Long read(InputStream input, long ceiling) throws IOException {
        DataInputStream data = new DataInputStream(input);
        try {
            if (data.readInt() != VERSION_1) return null;
            long bytes = data.readLong();
            return bytes >= 1 && bytes <= ceiling && data.read() == -1 ? bytes : null;
        } catch (EOFException invalid) {
            return null;
        }
    }

    private CompressLimitRecord() {}
}
