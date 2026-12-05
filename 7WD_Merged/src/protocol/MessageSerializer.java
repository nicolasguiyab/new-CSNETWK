package protocol;

import java.io.*;
import java.nio.charset.StandardCharsets;

/** Binary wire codec shared by lobby broadcasts and game-channel messages. */
public final class MessageSerializer {
    private static final int MAGIC = 0x37574431; // "7WD1"
    private static final byte VERSION = 1;
    private static final int HEADER_BYTES = 4 + 1 + 1 + 1 + 16 + 4 + 4 + 4 + 4;
    private static final int MAX_PAYLOAD_BYTES = 60_000;
    private MessageSerializer() {}

    public static byte[] serialize(Message message) throws IOException {
        byte[] payload = message.getPayload().getBytes(StandardCharsets.UTF_8);
        if (payload.length > MAX_PAYLOAD_BYTES) throw new IOException("Payload too large");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(HEADER_BYTES + payload.length);
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(MAGIC);
        out.writeByte(VERSION);
        out.writeByte(message.getType() == null ? 0 : message.getType().getId());
        out.writeByte(message.getFlags());
        out.write(message.getSessionId());
        out.writeInt(message.getSenderPeerId());
        out.writeInt(message.getSequenceNumber());
        out.writeInt(message.getAckNumber());
        out.writeInt(payload.length);
        out.write(payload);
        out.flush();
        return bytes.toByteArray();
    }

    public static Message deserialize(byte[] data) {
        if (data == null || data.length < HEADER_BYTES) return null;
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            if (in.readInt() != MAGIC || in.readByte() != VERSION) return null;
            int typeId = in.readUnsignedByte();
            byte flags = in.readByte();
            byte[] sessionId = new byte[Message.SESSION_ID_LENGTH];
            in.readFully(sessionId);
            int sender = in.readInt();
            int seq = in.readInt();
            int ack = in.readInt();
            int length = in.readInt();
            if (length < 0 || length > MAX_PAYLOAD_BYTES || length != in.available()) return null;
            byte[] payload = new byte[length];
            in.readFully(payload);
            MessageType type = typeId == 0 ? null : MessageType.fromId(typeId);
            if (typeId != 0 && type == null) return null;
            return new Message(type, flags, sessionId, sender, seq, ack,
                    new String(payload, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
