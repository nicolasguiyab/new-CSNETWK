package network;

import protocol.Message;
import java.net.InetAddress;

public final class ReceivedMessage {
    private final Message message;
    private final InetAddress senderAddress;
    private final int senderPort;
    public ReceivedMessage(Message message, InetAddress senderAddress, int senderPort) {
        this.message = message; this.senderAddress = senderAddress; this.senderPort = senderPort;
    }
    public Message getMessage() { return message; }
    public InetAddress getSenderAddress() { return senderAddress; }
    public int getSenderPort() { return senderPort; }
}
