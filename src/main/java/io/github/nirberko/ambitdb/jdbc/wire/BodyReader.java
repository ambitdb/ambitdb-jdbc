package io.github.nirberko.ambitdb.jdbc.wire;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

/**
 * Reads the basic types of section 3 from a message body. Bytes left after the fields a reader
 * knows are ignored, because a newer minor version may add fields at the end (section 9).
 */
public final class BodyReader {
    private final ByteBuffer buf;

    public BodyReader(byte[] body) {
        this.buf = ByteBuffer.wrap(body); // big-endian by default
    }

    /** Whether bytes are left: how a reader tells a newer message with more fields. */
    public boolean hasMore() {
        return buf.hasRemaining();
    }

    public int u8() throws ProtocolException {
        return take(1).get() & 0xff;
    }

    public int u16() throws ProtocolException {
        return take(2).getShort() & 0xffff;
    }

    public long u32() throws ProtocolException {
        return take(4).getInt() & 0xffffffffL;
    }

    public int i32() throws ProtocolException {
        return take(4).getInt();
    }

    public long u64() throws ProtocolException {
        return take(8).getLong();
    }

    public long i64() throws ProtocolException {
        return take(8).getLong();
    }

    public double f64() throws ProtocolException {
        return take(8).getDouble();
    }

    public String str() throws ProtocolException {
        long n = u32();
        if (n > buf.remaining()) {
            throw new ProtocolException("a text field is longer than its message");
        }
        byte[] b = new byte[(int) n];
        buf.get(b);
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new ProtocolException("a text field is not valid UTF-8");
        }
    }

    public String optStr() throws ProtocolException {
        int flag = u8();
        if (flag == 0) {
            return null;
        }
        if (flag != 1) {
            throw new ProtocolException("an optional text field has flag " + flag);
        }
        return str();
    }

    /** A day number (section 3) as a date. */
    public LocalDate day() throws ProtocolException {
        return LocalDate.ofEpochDay(i32());
    }

    /**
     * One value of a row (section 6): {@code null}, a {@link String}, a {@link Long} or a
     * {@link LocalDate}.
     */
    public Object value() throws ProtocolException {
        int tag = u8();
        switch (tag) {
            case Protocol.TAG_NULL:
                return null;
            case Protocol.KIND_TEXT:
                return str();
            case Protocol.KIND_INT:
                return i64();
            case Protocol.KIND_DATE:
                return day();
            default:
                throw new ProtocolException("unknown value tag " + tag);
        }
    }

    private ByteBuffer take(int n) throws ProtocolException {
        if (buf.remaining() < n) {
            throw new ProtocolException("a message is shorter than its fields");
        }
        return buf;
    }
}
