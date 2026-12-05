package lobby;

import java.net.InetAddress;

public final class PeerInfo {
    private final String lobbyPeerId;
    private final String displayName;
    private volatile InetAddress address;
    private volatile int port;
    private volatile long lastSeen;

    public PeerInfo(String lobbyPeerId, String displayName, InetAddress address, int port) {
        this.lobbyPeerId = lobbyPeerId;
        this.displayName = displayName == null || displayName.isBlank() ? lobbyPeerId : displayName;
        update(address, port);
    }
    public String getLobbyPeerId() { return lobbyPeerId; }
    public String getDisplayName() { return displayName; }
    public InetAddress getAddress() { return address; }
    public int getPort() { return port; }
    public long getLastSeen() { return lastSeen; }
    public void update(InetAddress address, int port) { this.address = address; this.port = port; this.lastSeen = System.currentTimeMillis(); }
    public void updateLastSeen() { lastSeen = System.currentTimeMillis(); }
}
