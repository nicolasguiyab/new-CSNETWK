package ceremony;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

public class CeremonyDerivation {

    public static final int NONCE_BYTES = 32;

    public static final List<String> OFFICIAL_WONDERS = List.of(
            "The Colossus of Rhodes",
            "The Lighthouse of Alexandria",
            "The Temple of Artemis in Ephesus",
            "The Hanging Gardens of Babylon",
            "The Statue of Zeus in Olympia",
            "The Mausoleum of Halikarnassus",
            "The Pyramids of Giza"
    );

    public static final List<String> OFFICIAL_GUILDS = List.of(
            "Workers Guild",
            "Craftsmens Guild",
            "Traders Guild",
            "Philosophers Guild",
            "Spies Guild",
            "Strategists Guild",
            "Shipowners Guild",
            "Scientists Guild",
            "Magistrates Guild",
            "Builders Guild"
    );

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public static byte[] generateNonce() {
        byte[] nonce = new byte[NONCE_BYTES];
        SECURE_RANDOM.nextBytes(nonce);
        return nonce;
    }

    public static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 unavailable", e);
        }
    }

    public static String sha256Hex(byte[] input) {
        return toHex(sha256(input));
    }

    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    public static byte[] fromHex(String hex) {
        if (hex == null || hex.length() % 2 != 0) {
            throw new IllegalArgumentException("Invalid hex string");
        }
        int len = hex.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Non-hex character in string");
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    public static byte[] computeSharedSeed(Map<Integer, byte[]> verifiedNoncesByPeerId) {
        List<Integer> sortedPeerIds = new ArrayList<>(verifiedNoncesByPeerId.keySet());
        Collections.sort(sortedPeerIds);

        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (int peerId : sortedPeerIds) {
                byte[] nonce = verifiedNoncesByPeerId.get(peerId);
                if (nonce == null || nonce.length != NONCE_BYTES) {
                    throw new IllegalArgumentException("Missing or invalid 32-byte nonce for peer " + peerId);
                }
                md.update(nonce);
            }
            return md.digest();
        } catch (Exception e) {
            throw new RuntimeException("Failed computing shared seed", e);
        }
    }

    public static List<Integer> deriveRingOrder(byte[] seed, Collection<Integer> livePeerIds) {
        List<Integer> peers = new ArrayList<>(livePeerIds);
        peers.sort((a, b) -> {
            byte[] hashA = hashSeedWithByte(seed, (byte) (a & 0xFF));
            byte[] hashB = hashSeedWithByte(seed, (byte) (b & 0xFF));
            return Arrays.compareUnsigned(hashA, hashB);
        });
        return peers;
    }

    public static Map<Integer, RingAssignment.WonderAssignment> deriveWonderAssignments(
            byte[] seed,
            List<Integer> ringOrder,
            boolean useBothSides) {
        return deriveWonderAssignments(seed, ringOrder, useBothSides, OFFICIAL_WONDERS);
    }

    public static Map<Integer, RingAssignment.WonderAssignment> deriveWonderAssignments(
            byte[] seed,
            List<Integer> ringOrder,
            boolean useBothSides,
            List<String> availableBoards) {

        List<String> sortedBoards = new ArrayList<>(availableBoards);
        sortedBoards.sort((a, b) -> {
            byte[] hashA = hashSeedWithString(seed, a);
            byte[] hashB = hashSeedWithString(seed, b);
            return Arrays.compareUnsigned(hashA, hashB);
        });

        Map<Integer, RingAssignment.WonderAssignment> assignments = new LinkedHashMap<>();
        for (int seat = 0; seat < ringOrder.size(); seat++) {
            int peerId = ringOrder.get(seat);
            String boardName = sortedBoards.get(seat);
            String side = "A";
            if (useBothSides) {
                byte[] sideHash = hashSeedWithString(seed, boardName + "side");
                side = ((sideHash[sideHash.length - 1] & 0x01) == 0) ? "A" : "B";
            }
            assignments.put(peerId, new RingAssignment.WonderAssignment(boardName, side));
        }
        return assignments;
    }

    public static List<String> deriveSelectedGuilds(byte[] seed, int playerCount) {
        return deriveSelectedGuilds(seed, playerCount, OFFICIAL_GUILDS);
    }

    public static List<String> deriveSelectedGuilds(byte[] seed, int playerCount, List<String> availableGuilds) {
        int guildCount = Math.min(playerCount + 2, availableGuilds.size());
        List<String> sortedGuilds = new ArrayList<>(availableGuilds);
        sortedGuilds.sort((a, b) -> {
            byte[] hashA = hashSeedWithString(seed, a);
            byte[] hashB = hashSeedWithString(seed, b);
            return Arrays.compareUnsigned(hashA, hashB);
        });
        return new ArrayList<>(sortedGuilds.subList(0, guildCount));
    }

    public static RingAssignment deriveAll(
            byte[] seed,
            int localPeerId,
            Collection<Integer> livePeerIds,
            boolean useBothSides) {
        return deriveAll(seed, localPeerId, livePeerIds, useBothSides, OFFICIAL_WONDERS, OFFICIAL_GUILDS);
    }

    public static RingAssignment deriveAll(
            byte[] seed,
            int localPeerId,
            Collection<Integer> livePeerIds,
            boolean useBothSides,
            List<String> availableBoards,
            List<String> availableGuilds) {

        List<Integer> ringOrder = deriveRingOrder(seed, livePeerIds);
        int localSeat = ringOrder.indexOf(localPeerId);
        if (localSeat < 0) {
            throw new IllegalStateException("Local peer " + localPeerId + " missing from live ring");
        }

        int k = ringOrder.size();
        int leftSeat = (localSeat - 1 + k) % k;
        int rightSeat = (localSeat + 1) % k;

        Map<Integer, RingAssignment.WonderAssignment> wonders =
                deriveWonderAssignments(seed, ringOrder, useBothSides, availableBoards);
        List<String> selectedGuilds = deriveSelectedGuilds(seed, k, availableGuilds);

        return new RingAssignment(
                seed,
                ringOrder,
                localPeerId,
                localSeat,
                ringOrder.get(leftSeat),
                ringOrder.get(rightSeat),
                wonders,
                selectedGuilds
        );
    }

    private static byte[] hashSeedWithByte(byte[] seed, byte value) {
        byte[] combined = Arrays.copyOf(seed, seed.length + 1);
        combined[seed.length] = value;
        return sha256(combined);
    }

    private static byte[] hashSeedWithString(byte[] seed, String text) {
        byte[] textBytes = text.getBytes(StandardCharsets.UTF_8);
        byte[] combined = new byte[seed.length + textBytes.length];
        System.arraycopy(seed, 0, combined, 0, seed.length);
        System.arraycopy(textBytes, 0, combined, seed.length, textBytes.length);
        return sha256(combined);
    }
}