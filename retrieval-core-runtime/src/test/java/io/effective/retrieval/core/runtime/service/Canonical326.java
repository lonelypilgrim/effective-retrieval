package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.explain.TraverseWhyNot;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 326 (ROADMAP #144, stage (b) second slice) — the canonical deterministic serializer for a
 * {@code traverse} envelope: EVERY field, maps KEY-SORTED, explicit {@code null} markers. It is the
 * byte-compare referee for the committed {@code golden326/} corpus.
 *
 * <h2>Why this exists at all</h2>
 *
 * Neither committed corpus covers {@code traverse}. {@code golden196/} is the search envelope;
 * {@code golden197/}'s thirteen cases are eight {@code flow-*}, four {@code impact-*} and one
 * {@code trace-rider-fixture}. So the surface this feature moves had <b>no</b> identity oracle, and
 * "the whole suite is green" is exactly the evidence standard ROADMAP #143 rejects for a
 * decomposition. This class plus {@link TraverseEnvelopeByteIdentityTest} is that missing oracle,
 * captured from the UNCHANGED implementation before a line of the extraction landed.
 *
 * <h2>Not raw Jackson, deliberately</h2>
 *
 * {@code callerConfidences} and {@code callerVia} are built as {@code Map.of(...)} in places and
 * {@code LinkedHashMap} in others, and {@code Map.of}'s iteration order re-seeds per JVM
 * ({@code SALT32L}). Raw serialization would flake the committed goldens across JVM starts — the
 * 188/row-025 lesson, recorded again at {@code TraversalTailGoldenEnvelopeTest:28-31}. Every map
 * here goes through a {@link TreeMap}.
 *
 * <p>Mirrors {@code Canonical197}'s shape and conventions so a reader who knows one knows both.
 */
final class Canonical326 {
    private Canonical326() {
    }

    /**
     * Renders the full {@code traverseWithSnapshot} envelope.
     *
     * <p>Includes whether a snapshot was pinned, which is not part of {@code TraverseResult} but IS
     * part of the contract feature 182 added: the four pre-load short-circuits return {@code null}
     * there, and an extraction that loaded a snapshot before short-circuiting would still produce an
     * identical {@code TraverseResult}. Rendering only the result would let that regression through.
     */
    static String envelope(RetrievalService.TraverseWithSnapshot envelope) {
        if (envelope == null) {
            return "envelope=null\n";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("snapshotPinned=").append(envelope.snapshot() != null).append('\n');
        sb.append(result(envelope.result()));
        return sb.toString();
    }

    static String result(RetrievalService.TraverseResult result) {
        if (result == null) {
            return "result=null\n";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("freshness=").append(result.freshness()).append('\n');
        sb.append("truncated=").append(result.truncated()).append('\n');
        sb.append("diagnostics=").append(result.diagnostics()).append('\n');
        sb.append("pathCount=").append(result.paths().size()).append('\n');
        for (int i = 0; i < result.paths().size(); i++) {
            sb.append(path(i, result.paths().get(i)));
        }
        sb.append(whyNot(result.whyNot()));
        sb.append(confidenceMap("callerConfidences", result.callerConfidences()));
        sb.append(stringMap("callerVia", result.callerVia()));
        return sb.toString();
    }

    private static String path(int index, RetrievalService.TraversePath p) {
        StringBuilder sb = new StringBuilder();
        String prefix = "path[" + index + "].";
        sb.append(prefix).append("artifactIds=").append(p.artifactIds()).append('\n');
        sb.append(prefix).append("linkTypes=").append(p.linkTypes()).append('\n');
        sb.append(prefix).append("hopCount=").append(p.hopCount()).append('\n');
        // Fixed scale rather than Double.toString: a confidence is a product of per-edge weights
        // (1.0/0.8/0.6/0.9), so its decimal expansion is platform-formatting-sensitive in a way the
        // value is not.
        sb.append(prefix).append("totalConfidence=")
                .append(String.format(java.util.Locale.ROOT, "%.6f", p.totalConfidence())).append('\n');
        sb.append(prefix).append("sourceLocations=").append(p.sourceLocations()).append('\n');
        sb.append(prefix).append("linkReasons=").append(p.linkReasons()).append('\n');
        return sb.toString();
    }

    private static String whyNot(TraverseWhyNot whyNot) {
        if (whyNot == null) {
            return "whyNot=null\n";
        }
        return "whyNot.code=" + whyNot.code() + '\n'
                + "whyNot.message=" + whyNot.message() + '\n'
                + "whyNot.recovery=" + whyNot.recovery() + '\n';
    }

    private static String confidenceMap(String label, Map<String, Confidence> map) {
        StringBuilder sb = new StringBuilder();
        sb.append(label).append(".size=").append(map == null ? 0 : map.size()).append('\n');
        if (map == null || map.isEmpty()) {
            return sb.toString();
        }
        for (Map.Entry<String, Confidence> e : new TreeMap<>(map).entrySet()) {
            sb.append(label).append('[').append(e.getKey()).append("]=").append(e.getValue()).append('\n');
        }
        return sb.toString();
    }

    private static String stringMap(String label, Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        sb.append(label).append(".size=").append(map == null ? 0 : map.size()).append('\n');
        if (map == null || map.isEmpty()) {
            return sb.toString();
        }
        for (Map.Entry<String, String> e : new TreeMap<>(map).entrySet()) {
            sb.append(label).append('[').append(e.getKey()).append("]=").append(e.getValue()).append('\n');
        }
        return sb.toString();
    }
}
