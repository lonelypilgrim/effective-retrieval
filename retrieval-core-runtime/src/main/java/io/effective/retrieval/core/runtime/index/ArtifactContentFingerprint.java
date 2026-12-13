package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 165 (T002, FR-002): a deterministic, JVM-stable CONTENT fingerprint of an {@link Artifact}'s
 * served-document content — the fields {@code ArtifactSearchDocument.fromArtifact} writes to the
 * Lucene document, MINUS the per-document {@code generationId}.
 *
 * <p><b>Feature 347 amends one word of that sentence and it is worth stating.</b> The document now
 * writes {@code SearchableText.indexed(artifact)} while this fingerprint hashes the STORED
 * {@code searchableText} — for a java-source artifact, the id. That stays sound because the written
 * text is a pure function of inputs this fingerprint already covers (id, kind, name, qualifiedName
 * and {@code fields}), so any change to the written text also changes the hash. It is NOT
 * byte-for-byte "exactly what the document writes" any more, and one asymmetry follows: the
 * fingerprint key-SORTS {@code fields} while the flatten emits them in insertion order, so two field
 * maps with identical entries in different order share a fingerprint and would produce different
 * Lucene text. No producer emits the same keys in two orders today; if one ever does, an incremental
 * run keeps the stale document. The fingerprint is the basis for the
 * incremental changed-write-set diff: a final artifact is re-written iff its id is new OR its content
 * fingerprint differs from the prior committed fingerprint.
 *
 * <p><b>Why a content hash, not {@code Object.hashCode} / {@code Artifact.equals}.</b> The record
 * {@code equals} includes {@code generationId} (contaminated — a fresh run stamps the new gen) and
 * {@code Object.hashCode} is neither stable across JVMs nor collision-safe. The fingerprint hashes a
 * canonical, length-prefixed serialization of exactly the served fields with SHA-256, so identical served
 * content always yields the same hash on any JVM and any content change flips it.
 *
 * <p><b>Field set (canonical order, generationId EXCLUDED):</b> id, kind, module, producer,
 * sourceLocation, name, qualifiedName, summary, searchableText, confidence (the document-derived
 * {@code confidenceFromEvidence(evidence).name()}, mirroring the stored CONFIDENCE field), {@code fields}
 * (key-sorted, including {@code duplicateOccurrenceCount} which lives inside {@code fields}), and
 * {@code evidence} (in artifact order — the served document carries it ordered). The per-document
 * generation id is the ONLY served field deliberately omitted (it is provenance, excluded from the
 * incremental-vs-full byte-identity contract, FR-005).
 */
final class ArtifactContentFingerprint {

    private ArtifactContentFingerprint() {
    }

    /** The SHA-256 hex content fingerprint ({@code "sha256:" + hex}) of {@code artifact}'s served content. */
    static String of(Artifact artifact) {
        StringBuilder canonical = new StringBuilder(512);
        // Scalar served-document fields, in a fixed canonical order. generationId is NOT appended.
        field(canonical, "id", artifact.id());
        field(canonical, "kind", artifact.kind());
        field(canonical, "module", artifact.module());
        field(canonical, "producer", artifact.producer());
        field(canonical, "sourceLocation", artifact.sourceLocation());
        field(canonical, "name", artifact.name());
        field(canonical, "qualifiedName", artifact.qualifiedName());
        field(canonical, "summary", artifact.summary());
        field(canonical, "searchableText", artifact.searchableText());
        // The CONFIDENCE keyword stored on the document is derived from evidence (mirror it exactly).
        field(canonical, "confidence",
                ResponseConfidenceCalculator.confidenceFromEvidence(artifact.evidence()).name());
        // fields: key-sorted so map iteration order can never perturb the hash. Includes
        // duplicateOccurrenceCount, the dedup-survivor signal (FR-003).
        canonical.append("fields={");
        Map<String, Object> sortedFields = new TreeMap<>(artifact.fields() == null ? Map.of() : artifact.fields());
        for (Map.Entry<String, Object> entry : sortedFields.entrySet()) {
            field(canonical, entry.getKey(), encodeValue(entry.getValue()));
        }
        canonical.append("}");
        // evidence: in artifact order (the served document carries the merged, capped list ordered).
        canonical.append("evidence=[");
        List<Evidence> evidence = artifact.evidence();
        for (Evidence e : evidence) {
            canonical.append("(");
            field(canonical, "producer", e.producer());
            field(canonical, "sourcePath", e.sourcePath());
            field(canonical, "lineStart", String.valueOf(e.lineStart()));
            field(canonical, "lineEnd", String.valueOf(e.lineEnd()));
            field(canonical, "snippet", e.snippet());
            field(canonical, "reason", e.reason());
            field(canonical, "confidence", e.confidence() == null ? "null" : e.confidence().name());
            canonical.append(")");
        }
        canonical.append("]");
        // Lucene stores only the primary precision. Preserve the previous encoding when absent.
        if (!evidence.isEmpty() && evidence.getFirst().precision() != null) {
            field(canonical, "evidencePrecision", evidence.getFirst().precision().name());
        }
        return hash(canonical.toString());
    }

    /**
     * Appends a length-prefixed {@code name:<len>:<value>;} term so no concatenation of distinct fields can
     * collide with another (a classic length-prefix canonicalization). A null value is encoded distinctly
     * from the empty string.
     */
    private static void field(StringBuilder sb, String name, String value) {
        sb.append(name).append(':');
        if (value == null) {
            sb.append("#null#;");
            return;
        }
        sb.append(value.length()).append(':').append(value).append(';');
    }

    /**
     * Canonicalizes a {@code fields} value to a deterministic string. Lists are rendered element-by-element
     * with length prefixes (order-preserving) so {@code ["a", "bc"]} cannot collide with {@code ["ab", "c"]}.
     * Maps/Sets are sorted to a stable order BEFORE rendering — an unsorted {@code String.valueOf} of a
     * {@code HashMap}/{@code HashSet} would hash differently across runs (false "changed" every run, silently
     * disabling the incremental-commit optimization). Scalars use {@code String.valueOf} (stable for
     * String/Boolean/Integer/Long, the value types plugins mint today).
     */
    private static String encodeValue(Object value) {
        if (value == null) {
            return "#null#";
        }
        if (value instanceof List<?> list) {
            StringBuilder sb = new StringBuilder("[");
            for (Object item : list) {
                sb.append(lenPrefixed(item));
            }
            return sb.append(']').toString();
        }
        if (value instanceof java.util.Map<?, ?> map) {
            // Sort by canonical key so HashMap iteration order cannot affect the hash (determinism).
            java.util.TreeMap<String, String> sorted = new java.util.TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), encodeValue(v)));
            StringBuilder sb = new StringBuilder("{");
            sorted.forEach((k, v) -> sb.append(lenPrefixed(k)).append("=>").append(lenPrefixed(v)));
            return sb.append('}').toString();
        }
        if (value instanceof java.util.Set<?> set) {
            // Sort the rendered elements so HashSet iteration order cannot affect the hash (determinism).
            java.util.List<String> rendered = new java.util.ArrayList<>();
            for (Object item : set) {
                rendered.add(lenPrefixed(item));
            }
            java.util.Collections.sort(rendered);
            return "(" + String.join("", rendered) + ")";
        }
        return String.valueOf(value);
    }

    /** Length-prefixed rendering of a single value so adjacent values cannot collide at their boundary. */
    private static String lenPrefixed(Object item) {
        String s = item == null ? "#null#" : (item instanceof List || item instanceof java.util.Map
                || item instanceof java.util.Set ? encodeValue(item) : String.valueOf(item));
        return s.length() + ":" + s + ",";
    }

    private static String hash(String canonical) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] out = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return "sha256:" + java.util.HexFormat.of().formatHex(out);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
