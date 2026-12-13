package io.effective.retrieval.cluster.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public class ClusterIdGenerator {

    public String generateId(List<String> entrypointArtifactIds) {
        String sorted = entrypointArtifactIds.stream().sorted().collect(Collectors.joining("\n"));
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(sorted.getBytes(StandardCharsets.UTF_8));
            return "cluster:" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not available", e);
        }
    }

    public double jaccard(Set<String> prior, Set<String> current) {
        if (prior.isEmpty() && current.isEmpty()) return 1.0;
        Set<String> intersection = new java.util.HashSet<>(prior);
        intersection.retainAll(current);
        Set<String> union = new java.util.HashSet<>(prior);
        union.addAll(current);
        return union.isEmpty() ? 0.0 : (double) intersection.size() / union.size();
    }
}
