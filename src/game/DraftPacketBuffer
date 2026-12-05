package game;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Buffers out-of-order CARD_REVEAL and ACTION_ANNOUNCE payloads that arrive
 * one phase ahead over UDP so they can be replayed as soon as the local
 * DraftManager transitions to REVEAL or RESOLVED.
 */
public class DraftPacketBuffer {

    public record BufferedPacket(int peerId, int age, int turn, String payload) {}

    private final Map<Integer, BufferedPacket> earlyReveals = new LinkedHashMap<>();
    private final Map<Integer, BufferedPacket> earlyAnnounces = new LinkedHashMap<>();

    public synchronized void clear() {
        earlyReveals.clear();
        earlyAnnounces.clear();
    }

    public synchronized void bufferReveal(int peerId, int age, int turn, String payload) {
        earlyReveals.putIfAbsent(peerId, new BufferedPacket(peerId, age, turn, payload));
    }

    public synchronized void bufferAnnounce(int peerId, int age, int turn, String payload) {
        earlyAnnounces.putIfAbsent(peerId, new BufferedPacket(peerId, age, turn, payload));
    }

    public synchronized List<BufferedPacket> drainMatchingReveals(int age, int turn) {
        List<BufferedPacket> ready = new ArrayList<>();
        for (BufferedPacket pkt : earlyReveals.values()) {
            if (pkt.age() == age && pkt.turn() == turn) {
                ready.add(pkt);
            }
        }
        earlyReveals.clear();
        return ready;
    }

    public synchronized List<BufferedPacket> drainMatchingAnnounces(int age, int turn) {
        List<BufferedPacket> ready = new ArrayList<>();
        for (BufferedPacket pkt : earlyAnnounces.values()) {
            if (pkt.age() == age && pkt.turn() == turn) {
                ready.add(pkt);
            }
        }
        earlyAnnounces.clear();
        return ready;
    }
}
