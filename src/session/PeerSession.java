package session;

import java.net.InetAddress;

public class PeerSession {

    private final int manifestPeerId;
    private final String displayName;
    private InetAddress address;
    private int port;

    private int seat = -1;
    private String wonderBoard;
    private String wonderSide;
    private boolean disconnected = false;

    private boolean helloSent = false;
    private boolean helloReceived = false;
    private boolean helloAckSent = false;
    private boolean helloAckReceived = false;

    private String seedCommitment;
    private String seedNonceHex;
    private boolean ringConfirmed = false;

    public PeerSession(int manifestPeerId, String displayName, InetAddress address, int port) {
        this.manifestPeerId = manifestPeerId;
        this.displayName = displayName;
        this.address = address;
        this.port = port;
    }

    public int getManifestPeerId() { return manifestPeerId; }
    public String getDisplayName() { return displayName; }
    public InetAddress getAddress() { return address; }
    public int getPort() { return port; }
    public int getSeat() { return seat; }
    public String getWonderBoard() { return wonderBoard; }
    public String getWonderSide() { return wonderSide; }
    public boolean isDisconnected() { return disconnected; }

    public void setSeat(int seat) { this.seat = seat; }
    public void setWonderBoard(String wonderBoard) { this.wonderBoard = wonderBoard; }
    public void setWonderSide(String wonderSide) { this.wonderSide = wonderSide; }
    public void markDisconnected() { this.disconnected = true; }

    public boolean isHelloSent() { return helloSent; }
    public void markHelloSent() { helloSent = true; }
    public void markHelloReceived() { helloReceived = true; }
    public void markHelloAckSent() { helloAckSent = true; }
    public void markHelloAckReceived() { helloAckReceived = true; }

    public boolean isHandshakeComplete() {
        return helloSent && helloAckReceived && helloReceived && helloAckSent;
    }

    public String getSeedCommitment() { return seedCommitment; }
    public void setSeedCommitment(String seedCommitment) { this.seedCommitment = seedCommitment; }

    public String getSeedNonceHex() { return seedNonceHex; }
    public void setSeedNonceHex(String seedNonceHex) { this.seedNonceHex = seedNonceHex; }

    public boolean isRingConfirmed() { return ringConfirmed; }
    public void markRingConfirmed() { this.ringConfirmed = true; }

    public void updateNetworkInfo(InetAddress address, int port) {
        this.address = address;
        this.port = port;
    }
}
