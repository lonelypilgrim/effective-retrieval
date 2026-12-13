package io.effective.retrieval.cluster.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Feature 173 (rider c, FR-C2 / Q4 / I1): the deterministic projection signature the rider compares to
 * decide whether to SKIP re-clustering and reuse the prior cluster snapshot + lineage.
 *
 * <p>The signature is computed over the EXACT values Leiden consumes — the FINAL
 * {@code ClusteringGraph.adjacency} RETURNED by {@link GraphProjection#project} ({@code GraphProjection.java:154}),
 * i.e. POST hub-penalty + POST edge-prune — NOT the pre-derivation adjacency. So hub-penalty and
 * edge-prune effects (incl. an {@code edgePruningThreshold}-only change, I1) are captured by
 * construction: a pruned edge is simply absent; a penalized weight differs.
 *
 * <p>Components (sorted, length-prefixed, folded into one sha256):
 * <ol>
 *   <li>the sorted OWNED-kind artifact id set ({@code allArtifactIds});</li>
 *   <li>the FINAL weighted owned-incident undirected edges {@code (id_lo, id_hi, quantizedWeight)},
 *       sorted by {@code (id_lo, id_hi)} — weight quantized via its IEEE-754 long bits so a weight
 *       shift (tier×confidence / cross-stack bonus / hub-penalty) flips it;</li>
 *   <li>the effective {@link ClusteringConfig} fields that affect the projection / clustering
 *       (algorithm, crossStackBonus, hubDegreeThresholdPercentile, edgePruningThreshold, the hub-penalty
 *       floor is a fixed 0.05 constant baked into the FINAL adjacency, γ, seed, maxIterations,
 *       min/max cluster size, connectivity, idStability, dropUnclusteredOrphans).</li>
 * </ol>
 *
 * <p>Determinism basis (FR-C2): with the fixed Leiden seed (159) + sorted-id anchors,
 * weighted-projection-equality + identical effective config ⇒ cluster-identity, so reuse is sound.
 */
public final class ClusteringProjectionSignature {

    private static final String CURRENT_PREFIX = "cluster-policy.v2:sha256:";

    private ClusteringProjectionSignature() {
    }

    /** Only current-policy evidence can authorize reuse; old opaque tokens remain readable. */
    public static boolean isCurrentPolicy(String signature) {
        if (signature == null || signature.length() != CURRENT_PREFIX.length() + 64
                || !signature.startsWith(CURRENT_PREFIX)) {
            return false;
        }
        for (int i = CURRENT_PREFIX.length(); i < signature.length(); i++) {
            char c = signature.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    /** Computes the signature from a FINAL projected {@link ClusteringGraph} + the effective config. */
    static String of(ClusteringGraph graph, ClusteringConfig config) {
        MessageDigest digest = sha256();

        // (1) sorted owned-kind id set.
        List<String> ownedIds = new ArrayList<>(graph.allArtifactIds);
        Collections.sort(ownedIds);
        update(digest, "owned");
        for (String id : ownedIds) {
            update(digest, id);
        }

        // (2) sorted FINAL owned-incident undirected edges (id_lo,id_hi,weightBits). Each undirected
        // edge is emitted ONCE (lo<hi). An edge is owned-incident iff at least one endpoint is owned.
        update(digest, "edges");
        List<String> edgeTokens = new ArrayList<>();
        for (Map.Entry<String, Map<String, Double>> entry : graph.adjacency.entrySet()) {
            String a = entry.getKey();
            for (Map.Entry<String, Double> nbr : entry.getValue().entrySet()) {
                String b = nbr.getKey();
                if (a.compareTo(b) >= 0) {
                    continue; // emit each undirected pair once (lo<hi).
                }
                if (!graph.allArtifactIds.contains(a) && !graph.allArtifactIds.contains(b)) {
                    continue; // not owned-incident.
                }
                long bits = Double.doubleToLongBits(nbr.getValue());
                edgeTokens.add(a + "\0" + b + "\0" + bits);
            }
        }
        Collections.sort(edgeTokens);
        for (String token : edgeTokens) {
            update(digest, token);
        }

        // (3) effective config fold (every field that affects projection or clustering).
        update(digest, "config");
        update(digest, String.valueOf(config.algorithm()));
        update(digest, longBits(config.crossStackBonus()));
        update(digest, longBits(config.hubDegreeThresholdPercentile()));
        update(digest, longBits(config.edgePruningThreshold()));
        update(digest, longBits(config.gamma()));
        update(digest, String.valueOf(config.leidenSeed()));
        update(digest, String.valueOf(config.leidenMaxIterations()));
        update(digest, String.valueOf(config.maxClusterSize()));
        update(digest, String.valueOf(config.minClusterSize()));
        update(digest, longBits(config.connectivityThreshold()));
        update(digest, longBits(config.idStabilityJaccardMin()));
        update(digest, String.valueOf(config.dropUnclusteredOrphans()));

        return CURRENT_PREFIX + HexFormat.of().formatHex(digest.digest());
    }

    private static String longBits(double d) {
        return Long.toString(Double.doubleToLongBits(d));
    }

    private static void update(MessageDigest digest, String token) {
        byte[] bytes = token.getBytes(StandardCharsets.UTF_8);
        digest.update((byte) (bytes.length >>> 24));
        digest.update((byte) (bytes.length >>> 16));
        digest.update((byte) (bytes.length >>> 8));
        digest.update((byte) bytes.length);
        digest.update(bytes);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
