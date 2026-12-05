package lobby;

import protocol.Message;
import protocol.MessageSerializer;
import protocol.MessageType;

import java.net.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** UDP broadcast discovery and unanimous start-vote coordination. */
public final class LobbyService {
    private final byte[] lobbyId;
    private final String localLobbyPeerId;
    private final String displayName;
    private final int gamePort;
    private final int lobbyPort;
    private final LobbyManager lobbyManager;
    private volatile boolean verbose;
    private volatile boolean running;
    private DatagramSocket socket;
    private Consumer<Map<Integer, PeerInfo>> onLobbyClosed;

    public LobbyService(byte[] lobbyId, String localLobbyPeerId, String displayName,
                        int gamePort, int lobbyPort, LobbyManager lobbyManager, boolean verbose) {
        this.lobbyId = lobbyId.clone(); this.localLobbyPeerId = localLobbyPeerId;
        this.displayName = displayName; this.gamePort = gamePort; this.lobbyPort = lobbyPort;
        this.lobbyManager = lobbyManager; this.verbose = verbose;
    }
    public void setVerbose(boolean value) { verbose = value; }
    public void setOnLobbyClosed(Consumer<Map<Integer, PeerInfo>> handler) { onLobbyClosed = handler; }

    public void start() throws Exception {
        lobbyManager.addOrRefreshPeer(localLobbyPeerId, displayName, InetAddress.getLocalHost(), gamePort);
        socket = new DatagramSocket(null); socket.setReuseAddress(true); socket.setBroadcast(true);
        socket.bind(new InetSocketAddress(lobbyPort)); running = true;
        Thread receiver = new Thread(this::receiveLoop, "7WD-Lobby-Recv"); receiver.setDaemon(true); receiver.start();
        Thread broadcaster = new Thread(this::presenceLoop, "7WD-Lobby-Presence"); broadcaster.setDaemon(true); broadcaster.start();
        System.out.println("Lobby service started. Waiting for peers on lobby port " + lobbyPort);
    }
    private void sendBroadcast(MessageType type, String payload) throws Exception {
        Message msg = new Message(type, (byte) 0, lobbyId, Message.LOBBY_SENDER_SENTINEL, 0, 0, payload);
        byte[] data = MessageSerializer.serialize(msg);
        socket.send(new DatagramPacket(data, data.length, InetAddress.getByName("255.255.255.255"), lobbyPort));
        if (verbose) System.out.println("[LOBBY SENT] " + msg.toVerboseString());
    }
    private void presenceLoop() {
        while (running) {
            try {
                lobbyManager.pruneStalePeers(localLobbyPeerId);
                String host = InetAddress.getLocalHost().getHostAddress();
                String json = "{\"lobby_peer_id\":\"" + escape(localLobbyPeerId) + "\",\"display_name\":\"" + escape(displayName) + "\",\"host\":\"" + host + "\",\"port\":" + gamePort + "}";
                sendBroadcast(MessageType.LOBBY_PRESENCE, json);
                Thread.sleep(2000);
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
              catch (Exception e) { if (running) System.out.println("Lobby presence error: " + e.getMessage()); }
        }
    }
    public void broadcastStartVote() {
        try {
            List<String> participants = lobbyManager.getSortedParticipantIds();
            if (participants.size() < LobbyManager.MIN_PLAYERS) {
                System.out.println("Need at least " + LobbyManager.MIN_PLAYERS + " peers in the lobby to start."); return;
            }
            StringBuilder arr = new StringBuilder("[");
            for (int i = 0; i < participants.size(); i++) { if (i > 0) arr.append(','); arr.append('"').append(escape(participants.get(i))).append('"'); }
            arr.append(']');
            sendBroadcast(MessageType.LOBBY_START_VOTE, "{\"participants\":" + arr + "}");
            String hash = lobbyManager.computeParticipantsHash(participants);
            sendStartAck(hash);
            System.out.println("Start proposal broadcast. Waiting for unanimous acknowledgments...");
        } catch (Exception e) { System.out.println("Start vote error: " + e.getMessage()); }
    }
    private void sendStartAck(String hash) throws Exception {
        sendBroadcast(MessageType.LOBBY_START_ACK, "{\"participants_hash\":\"" + hash + "\",\"lobby_peer_id\":\"" + escape(localLobbyPeerId) + "\"}");
        checkQuorum(hash, localLobbyPeerId);
    }
    private void receiveLoop() {
        byte[] buffer = new byte[4096];
        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length); socket.receive(packet);
                byte[] raw = Arrays.copyOfRange(packet.getData(), packet.getOffset(), packet.getOffset() + packet.getLength());
                Message msg = MessageSerializer.deserialize(raw);
                if (msg == null || !Arrays.equals(msg.getSessionId(), lobbyId)) continue;
                if (verbose) System.out.println("[LOBBY RECV <- " + packet.getAddress().getHostAddress() + "] " + msg.toVerboseString());
                switch (msg.getType()) {
                    case LOBBY_PRESENCE -> handlePresence(msg.getPayload(), packet.getAddress());
                    case LOBBY_LEAVE -> handleLeave(msg.getPayload());
                    case LOBBY_START_VOTE -> handleStartVote(msg.getPayload());
                    case LOBBY_START_ACK -> handleStartAck(msg.getPayload());
                    default -> { }
                }
            } catch (SocketException e) { if (running) System.out.println("Lobby socket error: " + e.getMessage()); }
              catch (Exception e) { if (running) System.out.println("Lobby receive error: " + e.getMessage()); }
        }
    }
    private void handlePresence(String json, InetAddress senderIp) {
        String id = stringField(json, "lobby_peer_id"), name = stringField(json, "display_name");
        int port = intField(json, "port");
        if (id == null || id.equals(localLobbyPeerId) || port < 1 || port > 65535) return;
        boolean wasNew = lobbyManager.getAllPeers().stream().noneMatch(p -> p.getLobbyPeerId().equals(id));
        lobbyManager.addOrRefreshPeer(id, name == null ? id : name, senderIp, port);
        if (wasNew) System.out.println("[LOBBY] Discovered " + (name == null ? id : name) + " at " + senderIp.getHostAddress() + ":" + port);
    }
    private void handleLeave(String json) { String id = stringField(json, "lobby_peer_id"); if (id != null) lobbyManager.removePeer(id); }
    private void handleStartVote(String json) throws Exception {
        List<String> proposed = arrayField(json, "participants");
        if (lobbyManager.matchesLocalRoster(proposed)) sendStartAck(lobbyManager.computeParticipantsHash(proposed));
    }
    private void handleStartAck(String json) {
        String hash = stringField(json, "participants_hash"), id = stringField(json, "lobby_peer_id");
        if (hash != null && id != null) checkQuorum(hash, id);
    }
    private void checkQuorum(String hash, String senderId) {
        if (lobbyManager.recordAckAndCheckQuorum(hash, senderId)) {
            Map<Integer, PeerInfo> manifest = lobbyManager.buildSessionManifest();
            stopWithoutLeave();
            System.out.println("[LOBBY] Unanimous start vote accepted. Session manifest created.");
            if (onLobbyClosed != null) onLobbyClosed.accept(manifest);
        }
    }
    public void stop() {
        if (!running) return;
        try { sendBroadcast(MessageType.LOBBY_LEAVE, "{\"lobby_peer_id\":\"" + escape(localLobbyPeerId) + "\"}"); } catch (Exception ignored) { }
        stopWithoutLeave();
    }
    private void stopWithoutLeave() { running = false; if (socket != null && !socket.isClosed()) socket.close(); }
    private static String escape(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\""); }
    private static String stringField(String json, String key) {
        Matcher m = Pattern.compile("\\\"" + Pattern.quote(key) + "\\\"\\s*:\\s*\\\"((?:\\\\.|[^\\\"])*)\\\"").matcher(json);
        if (!m.find()) return null;
        return m.group(1).replace("\\\"", "\"").replace("\\\\", "\\");
    }
    private static int intField(String json, String key) {
        Matcher m = Pattern.compile("\\\"" + Pattern.quote(key) + "\\\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }
    private static List<String> arrayField(String json, String key) {
        List<String> values = new ArrayList<>();
        Matcher outer = Pattern.compile("\\\"" + Pattern.quote(key) + "\\\"\\s*:\\s*\\[(.*?)]").matcher(json);
        if (outer.find()) { Matcher item = Pattern.compile("\\\"((?:\\\\.|[^\\\"])*)\\\"").matcher(outer.group(1)); while (item.find()) values.add(item.group(1).replace("\\\"", "\"").replace("\\\\", "\\")); }
        return values;
    }
}
