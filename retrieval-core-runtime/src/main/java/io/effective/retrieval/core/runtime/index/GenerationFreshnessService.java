package io.effective.retrieval.core.runtime.index;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

public class GenerationFreshnessService {
    public String fingerprint(String profileHash, List<String> matchedFiles) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((profileHash == null ? "" : profileHash).getBytes(StandardCharsets.UTF_8));
            for (String file : matchedFiles.stream().sorted().toList()) {
                digest.update((byte) 0);
                digest.update(file.getBytes(StandardCharsets.UTF_8));
            }
            return "sha256:" + HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
