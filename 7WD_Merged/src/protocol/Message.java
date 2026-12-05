package protocol;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** One 7WD protocol message. Header fields are serialized by MessageSerializer. */
public final class Message {
    public static final byte FLAG_ACK = 0x01;
    public static final int LOBBY_SENDER_SENTINEL = -1;
    public static final int SESSION_ID_LENGTH = 16;
    public static final int RTO_INIT_MS = 500;

    private final MessageType type;
    private final byte flags;
    private final byte[] sessionId;
    private final int senderPeerId;
    private final int sequenceNumber;
    private final int ackNumber;
    private final String payload;

    public Message(MessageType type, byte flags, byte[] sessionId, int senderPeerId,
                   int sequenceNumber, int ackNumber, String payload) {
        if (sessionId == null || sessionId.length != SESSION_ID_LENGTH)
            throw new IllegalArgumentException("Session ID must be exactly 16 bytes");
        this.type = type;
        this.flags = flags;
        this.sessionId = sessionId.clone();
        this.senderPeerId = senderPeerId;
        this.sequenceNumber = sequenceNumber;
        this.ackNumber = ackNumber;
        this.payload = payload == null ? "" : payload;
    }

    public MessageType getType() { return type; }
    public byte getFlags() { return flags; }
    public byte[] getSessionId() { return sessionId.clone(); }
    public int getSenderPeerId() { return senderPeerId; }
    public int getSequenceNumber() { return sequenceNumber; }
    public int getAckNumber() { return ackNumber; }
    public String getPayload() { return payload; }
    public boolean isAck() { return (flags & FLAG_ACK) != 0; }

    public String toVerboseString() {
        return "type=" + (type == null ? "ACK" : type) +
                ", sender=" + senderPeerId + ", seq=" + sequenceNumber +
                ", ack=" + ackNumber + ", flags=0x" + String.format("%02X", flags) +
                ", payload=" + payload;
    }

    @Override public String toString() { return toVerboseString(); }
}
