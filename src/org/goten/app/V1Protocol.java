package org.goten.app;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Bluetooth framing and the v1 local identity command. */
final class V1Protocol {
    static final int SET_GID = 0x01;
    static final int SEND_MESSAGE = 0x03;
    static final int SYSTEM_INFO = 0x04;

    static int batteryPercent(byte[] reply) {
        if ((reply.length != 30 && reply.length != 32) || (reply[0] & 255) != 0x44) return -1;
        int millivolts = (reply[4] & 255) << 8 | (reply[5] & 255);
        if (millivolts < 2500 || millivolts > 5000) return -1;
        int[] volts = {3317, 3575, 3677, 3728, 3766, 3796, 3833, 3883, 3942, 4028, 4185};
        for (int i = 1; i < volts.length; i++) {
            if (millivolts <= volts[i]) {
                return (i - 1) * 10 + Math.round(10f * Math.max(0, millivolts - volts[i - 1])
                        / (volts[i] - volts[i - 1]));
            }
        }
        return 100;
    }
    static final int READ_MESSAGE = 0x06;
    static final int NEXT_MESSAGE = 0x07;
    static final int DIRECT = 0;
    static final int GROUP = 1;
    static final int SHOUT = 2;
    static final int EMERGENCY = 3;
    private static final int ESCAPE = 0x10;
    private static final int MAX_FRAME = 1024;
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private boolean receiving;
    private boolean escaped;

    static byte[] identity(long gid, int appId) {
        if (gid <= 0 || gid > 0xffffffffffffL || (appId & ~0xffff) != 0) {
            throw new IllegalArgumentException("Invalid radio address");
        }
        byte[] address = ByteBuffer.allocate(8).putLong(gid).array();
        return ByteBuffer.allocate(10).put((byte) 0).putShort((short) appId)
                .put(address, 2, 6).put((byte) 0).array();
    }

    static byte[] textMessage(int mode, long to, long from, String name, String text,
                              int epochSeconds, int counter, int appId) {
        if (mode < DIRECT || mode > EMERGENCY) throw new IllegalArgumentException("Invalid message mode");
        byte[] nickname = name.getBytes(StandardCharsets.UTF_8);
        byte[] message = text.getBytes(StandardCharsets.UTF_8);
        if (message.length == 0 || nickname.length + message.length > 180) {
            throw new IllegalArgumentException("Text and screen name must fit in 180 UTF-8 bytes");
        }
        ByteArrayOutputStream blob = new ByteArrayOutputStream();
        field(blob, 1, new byte[]{'0'});
        if (nickname.length != 0) field(blob, 3, nickname);
        field(blob, 4, message);
        byte[] content = blob.toByteArray();
        byte[] destination = mode >= SHOUT
                ? new byte[]{(byte) mode, (byte) (appId >>> 8), (byte) appId}
                : identity(to, appId);
        destination[0] = (byte) mode;
        int crc = checksum(content, content.length);
        byte[] header = ByteBuffer.allocate(15).put((byte) 0).putLong(from)
                .putInt(epochSeconds).putShort((short) counter).array();
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        field(data, 0xfb, header);
        data.write(content, 0, content.length);
        data.write(crc >>> 8);
        data.write(crc & 255);
        ByteArrayOutputStream command = new ByteArrayOutputStream();
        field(command, 6, destination);
        // The original v1 client includes a key hint and hop limit on direct sends.
        if (mode == DIRECT) field(command, 4, new byte[]{(byte) 0xff, 0, 0});
        field(command, 5, data.toByteArray());
        if (mode == DIRECT) field(command, 0x22, new byte[]{1});
        return command.toByteArray();
    }

    static int sendRejectionReason(byte[] packet) {
        if (packet.length < 2) return -1;
        int reply = packet[0] & 255;
        if (reply != 0x43 && reply != 0xc3) return -1;
        int reason = -1;
        boolean busy = false;
        for (int offset = 2; offset < packet.length;) {
            if (packet.length - offset < 2) return -1;
            int tag = packet[offset++] & 255;
            int length = packet[offset++] & 255;
            if (length > packet.length - offset) return -1;
            if (tag == 0x1e) busy = true;
            if (tag == 0x3a && length > 0) reason = packet[offset] & 255;
            offset += length;
        }
        return busy ? 32 : reply == 0xc3 ? reason : -1;
    }

    static String rejectionStatus(int reason) {
        switch (reason) {
            case 1: return "Radio rejected: missing hop limit";
            case 2: return "Radio rejected: missing Morse field";
            case 3: return "Radio rejected: missing Mesh receive field";
            case 4: return "Radio rejected: missing message header";
            case 5: return "Radio rejected: missing payload";
            case 6: return "Radio rejected: missing encryption header";
            case 7: return "Radio rejected: message overrun";
            case 21: return "Radio transmission disabled";
            case 22: return "Radio rejected: invalid operation mode";
            case 31: return "Radio temperature backoff";
            case 32: return "Radio channel busy";
            default: return reason < 0 ? "Radio rejected (0xC3)" : "Radio rejected (reason " + reason + ")";
        }
    }

    private static void field(ByteArrayOutputStream output, int tag, byte[] value) {
        output.write(tag);
        output.write(value.length);
        output.write(value, 0, value.length);
    }

    static final class Incoming {
        final long sender;
        final String name;
        final String text;
        final int mode;
        final long destination;
        final long receivedAt;
        final String receiptId;

        Incoming(long sender, String name, String text) {
            this(sender, name, text, -1, 0);
        }

        Incoming(long sender, String name, String text, int mode, long destination) {
            this(sender, name, text, mode, destination, System.currentTimeMillis());
        }

        Incoming(long sender, String name, String text, int mode, long destination, long receivedAt) {
            this(sender, name, text, mode, destination, receivedAt, "");
        }

        Incoming(long sender, String name, String text, int mode, long destination, long receivedAt,
                 String receiptId) {
            this.receiptId = receiptId;
            this.receivedAt = receivedAt;
            this.sender = sender;
            this.name = name;
            this.text = text;
            this.mode = mode;
            this.destination = destination;
        }
    }

    static Incoming decodeMessage(byte[] packet) {
        Incoming message = null;
        int mode = -1;
        long destination = 0;
        for (int i = 2; i + 2 <= packet.length;) {
            int tag = packet[i++] & 255;
            int length = packet[i++] & 255;
            int end = i + length;
            if (end > packet.length) return null;
            if (tag == 5) message = decodeBody(packet, i, end);
            if (tag == 6 && length >= 3) {
                mode = packet[i] & 255;
                if (mode == GROUP && length >= 9) {
                    destination = 0;
                    for (int offset = i + 3; offset < i + 9; offset++) {
                        destination = (destination << 8) | (packet[offset] & 255);
                    }
                }
            }
            i = end;
        }
        return message == null ? null : new Incoming(message.sender, message.name, message.text, mode, destination);
    }

    private static Incoming decodeBody(byte[] bytes, int start, int end) {
        if (end - start < 22 || (bytes[start] & 255) != 0xfb
                || bytes[start + 1] != 15 || bytes[start + 2] != 0) return null;
        long sender = ByteBuffer.wrap(bytes, start + 3, 8).getLong();
        byte[] blob = Arrays.copyOfRange(bytes, start + 17, end - 2);
        int crc = (bytes[end - 2] & 255) << 8 | (bytes[end - 1] & 255);
        if (checksum(blob, blob.length) != crc) return null;
        String kind = "", name = "", text = "";
        for (int i = 0; i < blob.length;) {
            if (i + 2 > blob.length) return null;
            int tag = blob[i++] & 255;
            int length = blob[i++] & 255;
            if (i + length > blob.length) return null;
            if (tag >= 1 && tag <= 4) {
                String value = new String(blob, i, length, StandardCharsets.UTF_8);
                if (tag == 1) kind = value;
                if (tag == 3) name = value;
                if (tag == 4) text = value;
            }
            i += length;
        }
        return kind.equals("0") && !text.isEmpty() ? new Incoming(sender, name, text) : null;
    }

    static byte[] frame(int opcode, int sequence, byte[] data) {
        if (data.length > MAX_FRAME - 4) throw new IllegalArgumentException("Frame too large");
        byte[] payload = ByteBuffer.allocate(2 + data.length)
                .put((byte) opcode).put((byte) sequence).put(data).array();
        int crc = checksum(payload, payload.length);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(ESCAPE);
        output.write(2);
        for (byte value : payload) writeEscaped(output, value & 255);
        writeEscaped(output, crc >>> 8);
        writeEscaped(output, crc & 255);
        output.write(ESCAPE);
        output.write(3);
        return output.toByteArray();
    }

    private static void writeEscaped(ByteArrayOutputStream output, int value) {
        output.write(value);
        if (value == ESCAPE) output.write(ESCAPE);
    }

    interface FrameListener {
        void onFrame(byte[] payload);
    }

    void accept(byte[] bytes, FrameListener listener) {
        for (byte raw : bytes) {
            int value = raw & 255;
            if (!escaped) {
                if (value == ESCAPE) escaped = true;
                else if (receiving) append(value);
                continue;
            }
            escaped = false;
            if (value == 2) {
                pending.reset();
                receiving = true;
            } else if (receiving && value == ESCAPE) {
                append(value);
            } else if (receiving) {
                byte[] packet = pending.toByteArray();
                reset();
                int size = packet.length - 2;
                if (value == 3 && size >= 2 &&
                        checksum(packet, size) == ((packet[size] & 255) << 8 | (packet[size + 1] & 255))) {
                    listener.onFrame(Arrays.copyOf(packet, size));
                }
            }
        }
    }

    private void append(int value) {
        if (pending.size() == MAX_FRAME) reset();
        else pending.write(value);
    }

    void reset() {
        receiving = false;
        escaped = false;
        pending.reset();
    }

    static int checksum(byte[] bytes, int length) {
        int crc = 0;
        for (int i = 0; i < length; i++) {
            crc ^= (bytes[i] & 255) << 8;
            for (int bit = 0; bit < 8; bit++) {
                crc = ((crc << 1) ^ ((crc & 0x8000) == 0 ? 0 : 0x1021)) & 0xffff;
            }
        }
        return crc;
    }
}
