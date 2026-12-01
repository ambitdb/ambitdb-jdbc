package io.github.nirberko.ambitdb.jdbc.wire;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Builds a message body from the basic types of section 3 (big-endian). */
public final class BodyWriter {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    public BodyWriter u8(int v) {
        out.write(v);
        return this;
    }

    public BodyWriter u16(int v) {
        out.write(v >>> 8);
        out.write(v);
        return this;
    }

    public BodyWriter u32(long v) {
        for (int shift = 24; shift >= 0; shift -= 8) {
            out.write((int) (v >>> shift));
        }
        return this;
    }

    public BodyWriter u64(long v) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) (v >>> shift));
        }
        return this;
    }

    public BodyWriter str(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        u32(b.length);
        out.write(b, 0, b.length);
        return this;
    }

    public byte[] bytes() {
        return out.toByteArray();
    }
}
