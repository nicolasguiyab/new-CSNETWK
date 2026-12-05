package lobby;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Maintains a deterministic lobby roster and start-vote quorum. */
public final class LobbyManager {
    public static final int MIN_PLAYERS = 3;
    private static final long STALE_AFTER_MS = 7_000L;
    private final Map<String, PeerInfo> peers = new LinkedHashMap<>();
    private final Map<String, Set<String>> acknowledgements = new HashMap<>();
    private final Set<String> completedHashes = new HashSet<>();

    public synchronized void addOrRefreshPeer(String id, String name, InetAddress address, int port) {
        PeerInfo existing = peers.get(id);
        if (existing == null) peers.put(id, new PeerInfo(id, name, address, port));
        else existing.update(address, port);
    }
    public synchronized void pruneStalePeers(String localId) {
        long now = System.currentTimeMillis();
        peers.entrySet().removeIf(e -> !e.getKey().equals(localId) && now - e.getValue().getLastSeen() > STALE_AFTER_MS);
    }
    public synchronized void removePeer(String id) { peers.remove(id); }
    public synchronized Collection<PeerInfo> getAllPeers() { return new ArrayList<>(peers.values()); }
    public synchronized int getPeerCount() { return peers.size(); }
    public synchronized List<String> getSortedParticipantIds() {
        List<String> ids = new ArrayList<>(peers.keySet());
        Collections.sort(ids);
        return ids;
    }
    public synchronized boolean matchesLocalRoster(List<String> proposed) {
        if (proposed == null) return false;
        List<String> a = new ArrayList<>(proposed); Collections.sort(a);
        return a.equals(getSortedParticipantIds()) && a.size() >= MIN_PLAYERS;
    }
    public String computeParticipantsHash(List<String> ids) throws Exception {
        List<String> sorted = new ArrayList<>(ids); Collections.sort(sorted);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(String.join("\n", sorted).getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        for (byte b : digest) out.append(String.format("%02x", b & 0xff));
        return out.toString();
    }
    public synchronized boolean recordAckAndCheckQuorum(String hash, String senderId) {
        if (hash == null || senderId == null || !peers.containsKey(senderId)) return false;
        Set<String> acks = acknowledgements.computeIfAbsent(hash, k -> new HashSet<>());
        acks.add(senderId);
        if (completedHashes.contains(hash)) return false;
        List<String> participants = getSortedParticipantIds();
        if (participants.size() < MIN_PLAYERS || acks.containsAll(participants)) {
            completedHashes.add(hash);
            return true;
        }
        return false;
    }
    public synchronized Map<Integer, PeerInfo> buildSessionManifest() {
        List<String> ids = getSortedParticipantIds();
        Map<Integer, PeerInfo> manifest = new LinkedHashMap<>();
        for (int i = 0; i < ids.size(); i++) manifest.put(i, peers.get(ids.get(i)));
        return manifest;
    }
}
