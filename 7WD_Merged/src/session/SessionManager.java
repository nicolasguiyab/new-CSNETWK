package session;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

public class SessionManager {

    private final Map<String, PeerSession> sessions;

    public SessionManager() {
        sessions = new HashMap<>();
    }

    public synchronized PeerSession addSession(
            String peerId,
            InetAddress address,
            int port) {
        return addSession(peerId, "Peer-" + peerId, address, port);
    }

    public synchronized PeerSession addSession(
            String peerId,
            String displayName,
            InetAddress address,
            int port) {

        if (sessions.containsKey(peerId)) {
            PeerSession existingSession = sessions.get(peerId);
            existingSession.updateNetworkInfo(address, port);
            return existingSession;
        }

        PeerSession session = new PeerSession(
                Integer.parseInt(peerId),
                displayName,
                address,
                port
        );

        sessions.put(peerId, session);
        return session;
    }

    public synchronized PeerSession getSession(String peerId) {
        return sessions.get(peerId);
    }

    public synchronized PeerSession getSessionByChannelKey(String channelKey) {
        for (PeerSession session : sessions.values()) {
            String key = session.getAddress().getHostAddress() + ":" + session.getPort();
            if (key.equals(channelKey)) {
                return session;
            }
        }
        return null;
    }

    public synchronized PeerSession removeSession(String peerId) {
        return sessions.remove(peerId);
    }

    public synchronized Collection<PeerSession> getAllSessions() {
        return new ArrayList<>(sessions.values());
    }
}