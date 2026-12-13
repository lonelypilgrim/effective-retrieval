package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 329 (ROADMAP #144, stage (b) fifth slice) — the canonical deterministic serializer for a
 * {@code queryGraph} envelope: EVERY field, maps KEY-SORTED, explicit {@code null} markers. It is the
 * byte-compare referee for the committed {@code golden329/} corpus.
 *
 * <h2>The generation id reaches this envelope by ONE route only</h2>
 *
 * {@link RetrievalService.GraphQueryResult} has <b>no generation field</b> — it is freshness, nodes,
 * buckets, expansionCount, truncated, diagnostics. A generation id appears only inside a
 * {@link Diagnostic}, put there by {@code graphQueryDiagnostic}. Rendering
 * {@code diagnostics[i].generationId} is therefore not optional decoration: it is the only thing that
 * makes the seam's {@code status()} operation observable in the corpus at all, and a clean success
 * (in-ceiling bounds, non-empty result, no truncation) emits <b>zero</b> diagnostics and so carries no
 * generation id anywhere.
 *
 * <h2>Minted ids symbolize; the {@code "not-indexed"} sentinel does not</h2>
 *
 * The rule is {@link Canonical328}'s — replace strings matching {@link #MINTED_ID} with
 * {@code <gen:A>}, {@code <gen:B>}, … in first-appearance order — with one addition this surface
 * forces. {@code queryGraph} substitutes the literal {@code "not-indexed"} for a blank generation id
 * twice ({@code GraphQueryReadModel.java:98-99} and again in {@code graphQueryDiagnostic}), so that
 * token is a <b>stable vocabulary value</b>, not an id. Symbolizing every non-null generation id
 * would erase it. Only the minted shape is symbolized; every other value stays literal.
 *
 * <p>The corpus's success cells therefore have to be built on a UUID-shaped generation — see
 * {@link QueryGraphGolden329Fixture#mintedGeneration(String)}. Built on the literal
 * {@code "generation-1"} the neighbouring tests use, nothing would match {@link #MINTED_ID} and the
 * dual-capture check would pass against a purely literal serializer too.
 *
 * <h2>What this corpus proves — and what it does not</h2>
 *
 * <b>Proves:</b> field presence and order; the freshness vocabulary; node and bucket contents and
 * ordering; the truncation flag; and diagnostic code / severity / producer / details, including the
 * {@code bound} key that names which ceiling truncated a result.
 *
 * <p><b>Does not prove:</b> literal generation-id values. It also does not separate arm 1
 * (null-request normalization), which is input handling rather than a terminal envelope.
 */
final class Canonical329 {

    /** The minted shapes {@code IndexingCoordinator} produces. Anything else stays literal. */
    private static final Pattern MINTED_ID = Pattern.compile(
            "(?:generation|unknown)-[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}"
                    + "-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private Canonical329() {
    }

    static String result(RetrievalService.GraphQueryResult result) {
        if (result == null) {
            return "result=null\n";
        }
        Symbols symbols = new Symbols();
        // Scan in the same order the fields are emitted, so symbol assignment is a function of the
        // envelope alone. The scan set must cover EVERYTHING render() is applied to below — including
        // each node's sourceLocation, which the first version of this class rendered without ever
        // scanning. No current fixture puts a minted id there, so nothing failed; a future cell with
        // real paths would have produced a golden that flakes per capture.
        symbols.scan(result.freshness());
        for (RetrievalService.GraphNodeRef n : result.nodes() == null ? List.<RetrievalService.GraphNodeRef>of() : result.nodes()) {
            symbols.scan(n.sourceLocation());
        }
        for (Diagnostic d : nullSafe(result.diagnostics())) {
            symbols.scan(d.message());
            symbols.scan(d.sourceLocation());
            symbols.scan(d.recommendedAction());
            symbols.scan(d.generationId());
            if (d.details() != null) {
                for (Map.Entry<String, Object> e : new TreeMap<>(d.details()).entrySet()) {
                    symbols.scan(String.valueOf(e.getValue()));
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("freshness=").append(symbols.render(result.freshness())).append('\n');
        sb.append("expansionCount=").append(result.expansionCount()).append('\n');
        sb.append("truncated=").append(result.truncated()).append('\n');
        List<RetrievalService.GraphNodeRef> nodes = result.nodes() == null ? List.of() : result.nodes();
        sb.append("nodes.size=").append(nodes.size()).append('\n');
        for (int i = 0; i < nodes.size(); i++) {
            RetrievalService.GraphNodeRef n = nodes.get(i);
            sb.append("nodes[").append(i).append("]=").append(n.artifactId())
                    .append('|').append(n.kind()).append('|').append(n.module())
                    .append('|').append(n.depth()).append('|').append(symbols.render(n.sourceLocation()))
                    .append('\n');
        }
        List<RetrievalService.AggregationBucket> buckets =
                result.buckets() == null ? List.of() : result.buckets();
        sb.append("buckets.size=").append(buckets.size()).append('\n');
        for (int i = 0; i < buckets.size(); i++) {
            RetrievalService.AggregationBucket b = buckets.get(i);
            sb.append("buckets[").append(i).append("]=").append(b.key()).append('|').append(b.count())
                    .append('\n');
        }
        List<Diagnostic> diagnostics = nullSafe(result.diagnostics());
        sb.append("diagnostics.size=").append(diagnostics.size()).append('\n');
        for (int i = 0; i < diagnostics.size(); i++) {
            diagnostic(sb, "diagnostics[" + i + "].", diagnostics.get(i), symbols);
        }
        return sb.toString();
    }

    private static void diagnostic(StringBuilder sb, String prefix, Diagnostic d, Symbols symbols) {
        if (d == null) {
            sb.append(prefix).append("=null\n");
            return;
        }
        sb.append(prefix).append("code=").append(d.code()).append('\n');
        sb.append(prefix).append("severity=").append(d.severity()).append('\n');
        sb.append(prefix).append("message=").append(symbols.render(d.message())).append('\n');
        sb.append(prefix).append("affectedArtifactIds=").append(d.affectedArtifactIds()).append('\n');
        sb.append(prefix).append("sourceLocation=").append(symbols.render(d.sourceLocation())).append('\n');
        sb.append(prefix).append("evidence.size=")
                .append(d.evidence() == null ? 0 : d.evidence().size()).append('\n');
        sb.append(prefix).append("recommendedAction=").append(symbols.render(d.recommendedAction())).append('\n');
        // The ONLY route by which a generation id reaches this envelope — see the class javadoc.
        sb.append(prefix).append("generationId=").append(symbols.render(d.generationId())).append('\n');
        sb.append(prefix).append("producer=").append(d.producer()).append('\n');
        Map<String, Object> details = d.details();
        sb.append(prefix).append("details.size=").append(details == null ? 0 : details.size()).append('\n');
        if (details != null && !details.isEmpty()) {
            // TreeMap for the Canonical197/326/328 reason: details are built as Map.of(...) /
            // LinkedHashMap whose iteration order re-seeds per JVM (SALT32L).
            for (Map.Entry<String, Object> e : new TreeMap<>(details).entrySet()) {
                sb.append(prefix).append("details[").append(e.getKey()).append("]=")
                        .append(symbols.render(String.valueOf(e.getValue()))).append('\n');
            }
        }
    }

    private static List<Diagnostic> nullSafe(List<Diagnostic> diagnostics) {
        return diagnostics == null ? List.of() : diagnostics;
    }

    /** First-appearance symbol table for minted ids. */
    private static final class Symbols {
        private final Map<String, String> assigned = new LinkedHashMap<>();

        private void scan(String text) {
            if (text == null) {
                return;
            }
            Matcher m = MINTED_ID.matcher(text);
            while (m.find()) {
                assigned.computeIfAbsent(m.group(), ignored -> "<gen:" + nextSymbol() + ">");
            }
        }

        private String nextSymbol() {
            int index = assigned.size();
            StringBuilder name = new StringBuilder();
            do {
                name.insert(0, (char) ('A' + index % 26));
                index = index / 26 - 1;
            } while (index >= 0);
            return name.toString();
        }

        private String render(String text) {
            if (text == null) {
                return "null";
            }
            String rendered = text;
            for (Map.Entry<String, String> e : assigned.entrySet()) {
                rendered = rendered.replace(e.getKey(), e.getValue());
            }
            return rendered;
        }
    }
}
