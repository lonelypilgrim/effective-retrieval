package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * Feature 173 (lever a, Q2 option ii / FR-A2): the deterministic, JVM-stable signature of the on-disk
 * graph snapshot's served BODY — an ordered fold over per-artifact + per-link signatures, each hashed
 * over the CANONICAL serialized bytes the snapshot body emits (sorted map entries via the C1
 * {@code ORDER_MAP_ENTRIES_BY_KEYS} mapper), with the 165 provenance {@code generationId} normalized.
 *
 * <p>Completeness by construction: the per-artifact / per-link signature is hashed over the EXACT bytes
 * {@code GraphSnapshotStore} would write for that record (modulo generationId), so ANY served-field
 * change — including a {@code fields}-map value/fidelity change — flips the signature, while a pure
 * {@code fields}-map key-ORDER difference across JVMs (SALT32L) does NOT (both sides are sorted-key
 * canonical). The ORDERED fold (artifacts in {@code artifacts()} order, links in
 * {@code linksUnboundedScan()} order) flips the digest on an ordering change too, since adjacency on
 * disk iterates {@code artifacts()} order.
 *
 * <p>The SOLE byte-identity exclusion is the per-artifact / per-link generationId (165 provenance,
 * FR-X3); no new exclusion is introduced.
 */
public final class SnapshotSignature {

    private SnapshotSignature() {
    }

    /** Per-artifact signature: {@code sha256(canonicalArtifactBytes(artifact))}, hex. */
    public static String ofArtifact(Artifact artifact) {
        return "sha256:" + hex(GraphSnapshotStore.canonicalArtifactBytes(artifact));
    }

    /** Per-link signature: {@code sha256(canonicalLinkBytes(link))}, hex. */
    public static String ofLink(Link link) {
        return "sha256:" + hex(GraphSnapshotStore.canonicalLinkBytes(link));
    }

    /**
     * The snapshot-level digest: an ordered fold over the per-artifact signatures (in iteration order)
     * then the per-link signatures (in iteration order). The fold length-prefixes each element so a
     * boundary shift cannot collide, and folds artifacts BEFORE links so cross-section reordering is
     * caught. Returns {@code "sha256:" + hex}.
     */
    public static String digest(Iterable<Artifact> artifacts, Iterable<Link> links) {
        MessageDigest digest = sha256();
        for (Artifact artifact : artifacts) {
            update(digest, GraphSnapshotStore.canonicalArtifactBytes(artifact));
        }
        // A fixed section separator so an empty-artifacts / empty-links boundary cannot be ambiguous.
        digest.update((byte) 0x1f);
        for (Link link : links) {
            update(digest, GraphSnapshotStore.canonicalLinkBytes(link));
        }
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    /** Convenience overload for the coordinator's working lists. */
    public static String digest(List<Artifact> artifacts, List<Link> links) {
        return digest((Iterable<Artifact>) artifacts, (Iterable<Link>) links);
    }

    private static void update(MessageDigest digest, byte[] bytes) {
        // Length-prefix (big-endian int) so concatenation is unambiguous (no boundary collisions).
        digest.update((byte) (bytes.length >>> 24));
        digest.update((byte) (bytes.length >>> 16));
        digest.update((byte) (bytes.length >>> 8));
        digest.update((byte) bytes.length);
        digest.update(bytes);
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(sha256().digest(bytes));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
