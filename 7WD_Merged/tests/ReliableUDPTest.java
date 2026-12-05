import network.ReliableUDPTransport;
import network.ReceivedMessage;
import protocol.MessageType;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Localhost smoke test for the consolidated session-aware reliable transport. */
public final class ReliableUDPTest {
    public static void main(String[] args) throws Exception {
        byte[] sessionId = new byte[16];
        sessionId[0] = 0x37; sessionId[1] = 0x57; sessionId[2] = 0x44;
        try (DatagramSocket socketA = new DatagramSocket(0);
             DatagramSocket socketB = new DatagramSocket(0)) {
            ReliableUDPTransport a = new ReliableUDPTransport(socketA, sessionId, 1, true);
            ReliableUDPTransport b = new ReliableUDPTransport(socketB, sessionId, 2, true);
            CountDownLatch received = new CountDownLatch(1);
            b.start(msg -> {
                if (msg.getMessage().getType() == MessageType.DIRECT_MESSAGE
                        && msg.getMessage().getPayload().contains("transport smoke test")) received.countDown();
            });
            a.start(msg -> { });
            a.sendReliableMessage(MessageType.DIRECT_MESSAGE, "{\"text\":\"transport smoke test\"}",
                    InetAddress.getLoopbackAddress(), socketB.getLocalPort());
            if (!received.await(3, TimeUnit.SECONDS)) throw new AssertionError("Message was not delivered");
            Thread.sleep(250); // allow the cumulative ACK to return
            a.stop(); b.stop();
            System.out.println("ReliableUDPTest PASSED");
        }
    }
}
