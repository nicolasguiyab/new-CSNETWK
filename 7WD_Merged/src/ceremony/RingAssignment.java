package ceremony;

import java.util.*;

public class RingAssignment {

    public record WonderAssignment(String boardName, String side) {
        @Override
        public String toString() {
            return boardName + " (Side " + side + ")";
        }
    }

    private final byte[] sharedSeed;
    private final List<Integer> ringOrder;
    private final int localPeerId;
    private final int localSeat;
    private final int leftNeighborPeerId;
    private final int rightNeighborPeerId;
    private final Map<Integer, WonderAssignment> wondersByPeerId;
    private final List<String> selectedGuilds;

    public RingAssignment(
            byte[] sharedSeed,
            List<Integer> ringOrder,
            int localPeerId,
            int localSeat,
            int leftNeighborPeerId,
            int rightNeighborPeerId,
            Map<Integer, WonderAssignment> wondersByPeerId,
            List<String> selectedGuilds) {
        this.sharedSeed = sharedSeed.clone();
        this.ringOrder = List.copyOf(ringOrder);
        this.localPeerId = localPeerId;
        this.localSeat = localSeat;
        this.leftNeighborPeerId = leftNeighborPeerId;
        this.rightNeighborPeerId = rightNeighborPeerId;
        this.wondersByPeerId = Map.copyOf(wondersByPeerId);
        this.selectedGuilds = List.copyOf(selectedGuilds);
    }

    public byte[] getSharedSeed() { return sharedSeed.clone(); }
    public String getSharedSeedHex() { return CeremonyDerivation.toHex(sharedSeed); }
    public List<Integer> getRingOrder() { return ringOrder; }
    public int getLocalPeerId() { return localPeerId; }
    public int getLocalSeat() { return localSeat; }
    public int getLeftNeighborPeerId() { return leftNeighborPeerId; }
    public int getRightNeighborPeerId() { return rightNeighborPeerId; }
    public Map<Integer, WonderAssignment> getWondersByPeerId() { return wondersByPeerId; }
    public WonderAssignment getWonderForPeer(int peerId) { return wondersByPeerId.get(peerId); }
    public List<String> getSelectedGuilds() { return selectedGuilds; }

    public int getSeatForPeer(int peerId) {
        return ringOrder.indexOf(peerId);
    }

    public <T> List<T> shuffleAgeDeck(int age, List<T> deckCards) {
        DeterministicPrng prng = new DeterministicPrng(sharedSeed, "AGE_" + age);
        return prng.shuffled(deckCards);
    }


    /**
     * Implements RFC 7WD-1 Section 7.7.
     * Each peer independently takes its seven-card hand
     * based on its assigned seat.
     *
     * The hand is never transmitted over the network.
     */
    public <T> List<T> dealHandForLocalSeat(
            List<T> shuffledDeck, int cardsPerHand) {

        if (shuffledDeck == null) {
            throw new IllegalArgumentException(
                    "Shuffled deck cannot be null."
            );
        }

        if (cardsPerHand <= 0) {
            throw new IllegalArgumentException(
                    "Cards per hand must be positive."
            );
        }

        int expectedSize = ringOrder.size() * cardsPerHand;

        if (shuffledDeck.size() != expectedSize) {
            throw new IllegalArgumentException(
                    "Deck size mismatch: expected "
                            + expectedSize
                            + " cards, got "
                            + shuffledDeck.size()
            );
        }

        int start = localSeat * cardsPerHand;
        int end = start + cardsPerHand;

        return List.copyOf(
                shuffledDeck.subList(start, end)
        );
    }


    public String toSummaryString() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== RING & WONDER DERIVATION (RFC 7WD-1 Sec 7.6) ===\n");
        sb.append("Shared Seed : ").append(getSharedSeedHex()).append("\n");
        sb.append("Local Peer  : Peer ").append(localPeerId)
          .append(" -> Seat ").append(localSeat)
          .append(" (Left: Peer ").append(leftNeighborPeerId)
          .append(", Right: Peer ").append(rightNeighborPeerId).append(")\n");
        sb.append("Seating Ring:\n");
        for (int seat = 0; seat < ringOrder.size(); seat++) {
            int pid = ringOrder.get(seat);
            sb.append("  Seat ").append(seat).append(": Peer ").append(pid)
              .append(" -> ").append(wondersByPeerId.get(pid)).append("\n");
        }
        sb.append("Selected Guilds (").append(selectedGuilds.size()).append("): ")
          .append(String.join(", ", selectedGuilds));
        return sb.toString();
    }
}