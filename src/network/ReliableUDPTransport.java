package network;

import protocol.Message;
import protocol.MessageSerializer;
import protocol.MessageType;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public class ReliableUDPTransport {

    public static final int RETRY_MAX = 6;
    public static final long CHECK_INTERVAL_MS = 50;

    private final DatagramSocket socket;
    private final byte[] sessionId;
    private int localSenderPeerId;
    private volatile boolean verbose;

    private final Map<String, Integer> nextOutSeq = new ConcurrentHashMap<>();
    private final Map<String, Integer> expectedInSeq = new ConcurrentHashMap<>();
    private final Map<String, TreeMap<Integer, ReceivedMessage>> reorderBuffers = new ConcurrentHashMap<>();
    private final Map<String, Map<Integer, PendingMessage>> pendingByChannel = new ConcurrentHashMap<>();

    private Consumer<String> onChannelFailed;
    private volatile boolean running;
    private Thread receiverThread;
    private Thread retransmissionThread;

    public ReliableUDPTransport(DatagramSocket socket, byte[] sessionId, int localSenderPeerId, boolean verbose) {
        this.socket = socket;
        this.sessionId = sessionId.clone();
        this.localSenderPeerId = localSenderPeerId;
        this.verbose = verbose;
    }

    public void setVerbose(boolean verbose) { this.verbose = verbose; }
    public void setLocalSenderPeerId(int peerId) { this.localSenderPeerId = peerId; }
    public void setOnChannelFailed(Consumer<String> onChannelFailed) { this.onChannelFailed = onChannelFailed; }

    private String channelKey(InetAddress address, int port) {
        return address.getHostAddress() + ":" + port;
    }

    public synchronized int sendReliableMessage(
            MessageType type,
            String jsonPayload,
            InetAddress address,
            int port) throws IOException {

        String key = channelKey(address, port);
        int seq = nextOutSeq.getOrDefault(key, 1);
        nextOutSeq.put(key, seq + 1);

        int lastAck = expectedInSeq.getOrDefault(key, 1) - 1;
        byte flags = (lastAck > 0) ? Message.FLAG_ACK : 0;

        Message msg = new Message(type, flags, sessionId, localSenderPeerId, seq, lastAck, jsonPayload);
        byte[] packetData = MessageSerializer.serialize(msg);

        pendingByChannel.computeIfAbsent(key, k -> new ConcurrentHashMap<>())
                .put(seq, new PendingMessage(msg, address, port, Message.RTO_INIT_MS));

        socket.send(new DatagramPacket(packetData, packetData.length, address, port));

        if (verbose) {
            System.out.println("[SENT -> " + key + "] " + msg.toVerboseString());
        }
        return seq;
    }

    public void sendUnreliableMessage(
            MessageType type,
            String jsonPayload,
            InetAddress address,
            int port) throws IOException {

        Message msg = new Message(type, (byte) 0, sessionId, localSenderPeerId, 0, 0, jsonPayload);
        byte[] packetData = MessageSerializer.serialize(msg);
        socket.send(new DatagramPacket(packetData, packetData.length, address, port));

        if (verbose) {
            System.out.println("[SENT UNRELIABLE -> " + channelKey(address, port) + "] " + msg.toVerboseString());
        }
    }

    private void sendBareAck(InetAddress address, int port, int ackNum) throws IOException {
        Message ack = new Message(null, Message.FLAG_ACK, sessionId, localSenderPeerId, 0, ackNum, "");
        byte[] data = MessageSerializer.serialize(ack);
        socket.send(new DatagramPacket(data, data.length, address, port));

        if (verbose) {
            System.out.println("[SENT ACK -> " + channelKey(address, port) + "] Ack=" + ackNum);
        }
    }

    public void start(Consumer<ReceivedMessage> messageHandler) {
        if (running) return;
        running = true;

        receiverThread = new Thread(() -> receiveLoop(messageHandler), "7WD-Receiver");
        retransmissionThread = new Thread(this::retransmitLoop, "7WD-Retransmit");
        receiverThread.start();
        retransmissionThread.start();
    }

    private void receiveLoop(Consumer<ReceivedMessage> messageHandler) {
        byte[] buffer = new byte[2048];
        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);

                byte[] raw = Arrays.copyOfRange(packet.getData(), packet.getOffset(), packet.getOffset() + packet.getLength());
                Message msg = MessageSerializer.deserialize(raw);
                if (msg == null || !Arrays.equals(msg.getSessionId(), sessionId)) continue;

                String key = channelKey(packet.getAddress(), packet.getPort());
                if (verbose) {
                    System.out.println("[RECV <- " + key + "] " + msg.toVerboseString());
                }

                if (msg.isAck() && msg.getAckNumber() > 0) {
                    Map<Integer, PendingMessage> pending = pendingByChannel.get(key);
                    if (pending != null) {
                        pending.keySet().removeIf(seq -> seq <= msg.getAckNumber());
                    }
                }

                if (msg.getType() == null) continue;

                if (msg.getType() == MessageType.PING || msg.getType() == MessageType.PONG) {
                    messageHandler.accept(new ReceivedMessage(msg, packet.getAddress(), packet.getPort()));
                    continue;
                }

                int seq = msg.getSequenceNumber();
                int expected = expectedInSeq.getOrDefault(key, 1);

                if (seq < expected) {
                    sendBareAck(packet.getAddress(), packet.getPort(), expected - 1);
                    continue;
                }

                TreeMap<Integer, ReceivedMessage> reorder = reorderBuffers.computeIfAbsent(key, k -> new TreeMap<>());
                reorder.put(seq, new ReceivedMessage(msg, packet.getAddress(), packet.getPort()));

                while (reorder.containsKey(expected)) {
                    ReceivedMessage ready = reorder.remove(expected);
                    expected++;
                    expectedInSeq.put(key, expected);
                    messageHandler.accept(ready);
                }

                sendBareAck(packet.getAddress(), packet.getPort(), expected - 1);

            } catch (IOException e) {
                if (running) {
                    System.out.println("Receiver error: " + e.getMessage());
                }
            }
        }
    }

    private void retransmitLoop() {
        while (running) {
            try {
                for (Map.Entry<String, Map<Integer, PendingMessage>> chEntry : pendingByChannel.entrySet()) {
                    String key = chEntry.getKey();
                    Map<Integer, PendingMessage> pendingMap = chEntry.getValue();

                    for (Map.Entry<Integer, PendingMessage> pendingEntry : pendingMap.entrySet()) {
                        PendingMessage pending = pendingEntry.getValue();
                        if (!pending.hasTimedOut()) continue;

                        if (pending.hasReachedMaxAttempts(RETRY_MAX)) {
                            pendingMap.remove(pendingEntry.getKey(), pending);
                            System.out.println("[CHANNEL FAILED] " + key + " exceeded RETRY_MAX on Seq=" + pending.getMessage().getSequenceNumber());
                            if (onChannelFailed != null) {
                                onChannelFailed.accept(key);
                            }
                        } else {
                            byte[] resendData = pending.buildRetransmitPacket();
                            socket.send(new DatagramPacket(resendData, resendData.length, pending.getAddress(), pending.getPort()));
                            pending.markResent();
                            if (verbose) {
                                System.out.println("[RETRANSMIT -> " + key + "] " + pending.getMessage().toVerboseString());
                            }
                        }
                    }
                }
                Thread.sleep(CHECK_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (IOException e) {
                if (running) {
                    System.out.println("Retransmission error: " + e.getMessage());
                }
            }
        }
    }

    public void stop() {
        running = false;
        if (socket != null && !socket.isClosed()) socket.close();
        if (receiverThread != null) receiverThread.interrupt();
        if (retransmissionThread != null) retransmissionThread.interrupt();
    }
}