package network;

import protocol.Message;
import protocol.MessageSerializer;
import java.io.IOException;
import java.net.InetAddress;

public final class PendingMessage {
    private final Message message;
    private final InetAddress address;
    private final int port;
    private final int rtoMillis;
    private volatile long lastSentTime;
    private volatile int attempts;
    public PendingMessage(Message message, InetAddress address, int port, int rtoMillis) {
        this.message = message; this.address = address; this.port = port;
        this.rtoMillis = rtoMillis; this.lastSentTime = System.currentTimeMillis(); this.attempts = 1;
    }
    public Message getMessage() { return message; }
    public InetAddress getAddress() { return address; }
    public int getPort() { return port; }
    public boolean hasTimedOut() { return System.currentTimeMillis() - lastSentTime >= rtoMillis; }
    public boolean hasReachedMaxAttempts(int max) { return attempts >= max; }
    public synchronized void markResent() { attempts++; lastSentTime = System.currentTimeMillis(); }
    public byte[] buildRetransmitPacket() throws IOException { return MessageSerializer.serialize(message); }
}
