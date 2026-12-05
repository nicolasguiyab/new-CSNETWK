package game;

import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

public class DraftManager {

    private LocalSelection localSelection;

    public enum Phase {
        IDLE,
        COMMIT,
        REVEAL,
        RESOLVED
    }

    public static class CardReveal {
        private final String action;
        private final String nonce;
        private final String cardId;

        public CardReveal(String action, String nonce, String cardId) {
            this.action = action;
            this.nonce = nonce;
            this.cardId = cardId;
        }

        public String getAction() {
            return action;
        }

        public String getNonce() {
            return nonce;
        }

        public String getCardId() {
            return cardId;
        }
    }

    private int currentAge;
    private int currentTurn;

    private Phase phase = Phase.IDLE;

    private final Set<Integer> activePeers = new HashSet<>();

    private final Map<Integer, String> commitments =
            new HashMap<>();

    private final Map<Integer, CardReveal> reveals =
            new HashMap<>();

    public synchronized void beginTurn(
            int age,
            int turn,
            Set<Integer> livePeerIds) {

        if (age < 1 || age > 3) {
            throw new IllegalArgumentException("Invalid Age.");
        }

        if (turn < 1 || turn > 6) {
            throw new IllegalArgumentException("Invalid turn.");
        }

        if (livePeerIds == null || livePeerIds.isEmpty()) {
            throw new IllegalArgumentException(
                    "At least one active peer is required."
            );
        }

        currentAge = age;
        currentTurn = turn;

        activePeers.clear();
        activePeers.addAll(livePeerIds);

        commitments.clear();
        reveals.clear();
        localSelection = null;

        phase = Phase.COMMIT;

        System.out.println(
                "[DRAFT] Age " + currentAge
                        + ", Turn " + currentTurn
                        + " — COMMIT phase started."
        );
    }

    public synchronized void removeActivePeer(int peerId) {
        activePeers.remove(peerId);
    }

    public synchronized boolean recordCommit(
            int peerId,
            String commitment) {

        if (phase != Phase.COMMIT) {
            return false;
        }

        if (!activePeers.contains(peerId)) {
            return false;
        }

        if (commitment == null ||
                !commitment.matches("[0-9a-fA-F]{64}")) {
            return false;
        }

        if (commitments.containsKey(peerId)) {
            return false;
        }

        commitments.put(peerId, commitment);

        return true;
    }

    public synchronized boolean allCommitsReceived() {
        return phase == Phase.COMMIT
                && commitments.keySet().containsAll(activePeers);
    }

    public synchronized boolean beginRevealPhase() {
        if (!allCommitsReceived()) {
            return false;
        }

        phase = Phase.REVEAL;

        System.out.println(
                "[DRAFT] All commitments received. "
                        + "REVEAL phase started."
        );

        return true;
    }

    public synchronized boolean recordReveal(
            int peerId,
            CardReveal reveal) {

        if (phase != Phase.REVEAL) {
            return false;
        }

        if (!activePeers.contains(peerId) || reveal == null) {
            return false;
        }

        if (reveals.containsKey(peerId)) {
            return false;
        }

        reveals.put(peerId, reveal);

        return true;
    }

    public synchronized boolean allRevealsReceived() {
        return phase == Phase.REVEAL
                && reveals.keySet().containsAll(activePeers);
    }

    public synchronized String getCommitment(int peerId) {
        return commitments.get(peerId);
    }

    public synchronized CardReveal getReveal(int peerId) {
        return reveals.get(peerId);
    }

    public synchronized int getCurrentAge() {
        return currentAge;
    }

    public synchronized int getCurrentTurn() {
        return currentTurn;
    }

    public synchronized Phase getPhase() {
        return phase;
    }

    public synchronized void markResolved() {
        if (!allRevealsReceived()) {
            throw new IllegalStateException(
                    "Cannot resolve before all reveals are received."
            );
        }

        phase = Phase.RESOLVED;
    }

    public synchronized void reset() {
        currentAge = 0;
        currentTurn = 0;

        activePeers.clear();
        commitments.clear();
        reveals.clear();
        localSelection = null;

        phase = Phase.IDLE;
    }

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /**
     * Generates a fresh 16-byte random nonce,
     * represented as 32 hexadecimal characters.
     */
    public static String generateNonce() {
        byte[] nonce = new byte[16];
        SECURE_RANDOM.nextBytes(nonce);

        return bytesToHex(nonce);
    }

    /**
     * Computes the SHA-256 commitment.
     *
     * RFC formula:
     * SHA256(card_id || action || nonce)
     */
    public static String computeCommitment(
            String cardId,
            String action,
            String nonce) {

        if (cardId == null || cardId.isBlank()) {
            throw new IllegalArgumentException("Card ID cannot be empty.");
        }

        if (action == null ||
                !Set.of("BUILD", "WONDER_STAGE", "DISCARD")
                        .contains(action)) {
            throw new IllegalArgumentException("Invalid draft action.");
        }

        if (nonce == null || nonce.isBlank()) {
            throw new IllegalArgumentException("Nonce cannot be empty.");
        }

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");

            String combined = cardId + action + nonce;

            byte[] hash = digest.digest(
                    combined.getBytes(StandardCharsets.UTF_8)
            );

            return bytesToHex(hash);

        } catch (Exception e) {
            throw new IllegalStateException(
                    "Could not calculate SHA-256 commitment.", e
            );
        }
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder result = new StringBuilder();

        for (byte b : bytes) {
            result.append(String.format("%02x", b & 0xFF));
        }

        return result.toString();
    }

    public static class LocalSelection {
        private final String cardId;
        private final String action;
        private final String nonce;
        private final String commitment;

        public LocalSelection(
                String cardId,
                String action,
                String nonce,
                String commitment) {

            this.cardId = cardId;
            this.action = action;
            this.nonce = nonce;
            this.commitment = commitment;
        }

        public String getCardId() {
            return cardId;
        }

        public String getAction() {
            return action;
        }

        public String getNonce() {
            return nonce;
        }

        public String getCommitment() {
            return commitment;
        }
    }

    public synchronized LocalSelection selectCard(
            List<String> currentHand,
            String cardId,
            String action) {

        if (phase != Phase.COMMIT) {
            throw new IllegalStateException(
                    "Card selection is only allowed during COMMIT phase."
            );
        }

        if (localSelection != null) {
            throw new IllegalStateException(
                    "You have already selected a card for this turn."
            );
        }

        if (currentHand == null || !currentHand.contains(cardId)) {
            throw new IllegalArgumentException(
                    "Selected card is not in your current hand."
            );
        }

        if (action == null ||
                !Set.of("BUILD", "WONDER_STAGE", "DISCARD")
                        .contains(action)) {
            throw new IllegalArgumentException("Invalid action.");
        }

        String nonce = generateNonce();

        String commitment = computeCommitment(
                cardId,
                action,
                nonce
        );

        localSelection = new LocalSelection(
                cardId,
                action,
                nonce,
                commitment
        );

        System.out.println("[DRAFT] Private selection prepared.");
        System.out.println("[DRAFT] Action: " + action);
        System.out.println("[DRAFT] Commitment: " + commitment);

        return localSelection;
    }

    public synchronized LocalSelection getLocalSelection() {
        return localSelection;
    }

    public synchronized Map<Integer, CardReveal> getAllReveals() {
        return Collections.unmodifiableMap(
                new HashMap<>(reveals)
        );
    }

    public synchronized Set<Integer> getActivePeers() {
        return Collections.unmodifiableSet(
                new HashSet<>(activePeers)
        );
    }
}
