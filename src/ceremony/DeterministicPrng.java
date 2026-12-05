package ceremony;

import javax.crypto.Cipher;
import javax.crypto.spec.ChaCha20ParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class DeterministicPrng {

    private final byte[] seedKey;
    private final byte[] nonce12;
    private int counter = 1;
    private byte[] buffer = new byte[0];
    private int bufferOffset = 0;

    public DeterministicPrng(byte[] sharedSeed, String domainLabel) {
        if (sharedSeed == null || sharedSeed.length != 32) {
            throw new IllegalArgumentException("Shared seed must be exactly 32 bytes (256 bits).");
        }
        this.seedKey = sharedSeed.clone();
        this.nonce12 = deriveDomainNonce(domainLabel);
    }

    private byte[] deriveDomainNonce(String domainLabel) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(("7WD-PRNG:" + domainLabel).getBytes(StandardCharsets.UTF_8));
            return Arrays.copyOf(hash, 12);
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 unavailable", e);
        }
    }

    private void refillBlock() {
        try {
            Cipher cipher = Cipher.getInstance("ChaCha20");
            SecretKeySpec keySpec = new SecretKeySpec(seedKey, "ChaCha20");
            ChaCha20ParameterSpec paramSpec = new ChaCha20ParameterSpec(nonce12, counter++);
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, paramSpec);
            buffer = cipher.doFinal(new byte[64]);
            bufferOffset = 0;
        } catch (Exception e) {
            throw new RuntimeException("ChaCha20 PRNG failure", e);
        }
    }

    public int nextInt() {
        if (bufferOffset + 4 > buffer.length) {
            refillBlock();
        }
        int val = ByteBuffer.wrap(buffer, bufferOffset, 4).getInt();
        bufferOffset += 4;
        return val;
    }

    public int nextInt(int bound) {
        if (bound <= 0) {
            throw new IllegalArgumentException("Bound must be positive.");
        }
        int threshold = Integer.remainderUnsigned(-bound, bound);
        while (true) {
            int r = nextInt();
            if (Integer.compareUnsigned(r, threshold) >= 0) {
                return Integer.remainderUnsigned(r, bound);
            }
        }
    }

    public <T> List<T> shuffled(List<T> items) {
        List<T> copy = new ArrayList<>(items);
        for (int i = copy.size() - 1; i > 0; i--) {
            int j = nextInt(i + 1);
            T tmp = copy.get(i);
            copy.set(i, copy.get(j));
            copy.set(j, tmp);
        }
        return copy;
    }
}