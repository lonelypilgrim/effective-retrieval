package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 317 US2 (FR-006/FR-008) — the shared {@code toPayload} shape for MCP and CLI.
 *
 * <p>{@code nearMisses} is present on {@code NONE} and <b>absent</b> on {@code UNIQUE} and
 * {@code CANDIDATES}. The two success variants are asserted <b>separately</b> on purpose: they are
 * built by different factory methods and a regression could reach one without the other, which a
 * single "success payload" assertion would miss.
 */
class ResolveSymbolNearMissPayloadTest {

    // --- success payloads must be byte-identical to their pre-317 shape ----------------------

    @Test
    void uniquePayloadHasExactlyItsPreFeatureKeysAndNoNearMisses() {
        Map<String, Object> payload = ResolveSymbolTool.toPayload(
                ResolveSymbolOutcome.unique(ref(), "gen-1", GenerationFreshnessState.CURRENT, List.of()));

        assertThat(payload.keySet())
                .containsExactly("unique", "generationId", "freshness", "diagnostics");
        assertThat(payload).doesNotContainKey("nearMisses");
    }

    @Test
    void candidatesPayloadHasExactlyItsPreFeatureKeysAndNoNearMisses() {
        Map<String, Object> payload = ResolveSymbolTool.toPayload(
                ResolveSymbolOutcome.candidates(List.of(ref(), ref()), 0, "gen-1",
                        GenerationFreshnessState.CURRENT, List.of()));

        assertThat(payload.keySet())
                .containsExactly("candidates", "omittedCount", "truncated", "generationId",
                        "freshness", "diagnostics");
        assertThat(payload).doesNotContainKey("nearMisses");
    }

    @Test
    void aUniqueOutcomeCannotSmuggleNearMissesOntoTheSuccessPayload() {
        // Even if a future caller constructs a UNIQUE outcome carrying near-misses, the payload
        // must not grow a key: byte-identity is a property of the wire shape, not of the caller's
        // discipline.
        ResolveSymbolOutcome smuggled = new ResolveSymbolOutcome(
                ResolveSymbolOutcome.Variant.UNIQUE, ref(), List.of(), 0, false, "gen-1",
                GenerationFreshnessState.CURRENT, List.of(),
                List.of(new NearMissCandidate("OrderService", 1, "java.class:OrderService")));

        assertThat(ResolveSymbolTool.toPayload(smuggled)).doesNotContainKey("nearMisses");
    }

    // --- the NONE payload --------------------------------------------------------------------

    @Test
    void nonePayloadCarriesNearMissRowsInOrderWithNameDistanceAndArtifactId() {
        ResolveSymbolOutcome outcome = ResolveSymbolOutcome.none("gen-1",
                GenerationFreshnessState.CURRENT,
                List.of(noMatch()),
                List.of(new NearMissCandidate("OrderService", 1, "java.class:org.example.OrderService"),
                        new NearMissCandidate("OrderServiceImpl", 2, "java.class:org.example.OrderServiceImpl")));

        Map<String, Object> payload = ResolveSymbolTool.toPayload(outcome);

        assertThat(payload).containsKey("nearMisses");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) payload.get("nearMisses");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsExactly(
                Map.entry("name", "OrderService"),
                Map.entry("distance", 1),
                Map.entry("artifactId", "java.class:org.example.OrderService"));
        assertThat(rows.get(1).get("name")).isEqualTo("OrderServiceImpl");
        assertThat(rows.get(1).get("distance")).isEqualTo(2);
    }

    @Test
    void nonePayloadCarriesAnEmptyListRatherThanOmittingTheKey() {
        // An empty list is the honest answer to "did you mean"; omitting the key on NONE would make
        // "we looked and found nothing" indistinguishable from "we did not look".
        Map<String, Object> payload = ResolveSymbolTool.toPayload(
                ResolveSymbolOutcome.none("gen-1", GenerationFreshnessState.CURRENT, List.of(noMatch())));

        assertThat(payload).containsKey("nearMisses");
        assertThat((List<?>) payload.get("nearMisses")).isEmpty();
    }

    @Test
    void nearMissRowsArePresentedInTheOrderSuppliedAndAreNotReSorted() {
        // The Lucene read already applied the (distance, name, id) total order. Re-sorting here
        // would be a second, unpinned ranking — so a deliberately "wrong-looking" order survives.
        ResolveSymbolOutcome outcome = ResolveSymbolOutcome.none("gen-1",
                GenerationFreshnessState.CURRENT, List.of(noMatch()),
                List.of(new NearMissCandidate("Zeta", 1, "a"), new NearMissCandidate("Alpha", 1, "b")));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows =
                (List<Map<String, Object>>) ResolveSymbolTool.toPayload(outcome).get("nearMisses");

        assertThat(rows).extracting(row -> row.get("name")).containsExactly("Zeta", "Alpha");
    }

    // --- FR-008 byte-identity, compared as BYTES ----------------------------------------------

    @Test
    void uniqueAndCandidatesPayloadsSerializeToTheExactPreFeatureBytes() throws Exception {
        // The key-set assertions above are a smoke check; FR-008 says "byte-identical", so compare
        // the serialized JSON against literals captured from the pre-317 shape. A key-set check
        // would pass if a value changed, or if key ORDER changed — and key order is observable to
        // any client diffing responses, which is why feature 188 pins it elsewhere in this repo.
        String unique = CliJsonLike.write(ResolveSymbolTool.toPayload(
                ResolveSymbolOutcome.unique(ref(), "gen-1", GenerationFreshnessState.CURRENT, List.of())));
        assertThat(unique).isEqualTo(
                "{\"unique\":{\"artifactId\":\"java.class:org.example.PaymentService\","
                        + "\"kind\":\"java.class\",\"name\":\"PaymentService\","
                        + "\"qualifiedName\":\"org.example.PaymentService\",\"confidence\":\"EXACT\","
                        + "\"matchedAttributes\":[],\"sourceLocation\":\"F.java:L1\",\"rank\":1},"
                        + "\"generationId\":\"gen-1\",\"freshness\":\"CURRENT\",\"diagnostics\":[]}");

        String candidates = CliJsonLike.write(ResolveSymbolTool.toPayload(
                ResolveSymbolOutcome.candidates(List.of(ref()), 0, "gen-1",
                        GenerationFreshnessState.CURRENT, List.of())));
        assertThat(candidates).isEqualTo(
                "{\"candidates\":[{\"artifactId\":\"java.class:org.example.PaymentService\","
                        + "\"kind\":\"java.class\",\"name\":\"PaymentService\","
                        + "\"qualifiedName\":\"org.example.PaymentService\",\"confidence\":\"EXACT\","
                        + "\"matchedAttributes\":[],\"sourceLocation\":\"F.java:L1\",\"rank\":1}],"
                        + "\"omittedCount\":0,\"truncated\":false,\"generationId\":\"gen-1\","
                        + "\"freshness\":\"CURRENT\",\"diagnostics\":[]}");

        assertThat(unique).doesNotContain("nearMisses");
        assertThat(candidates).doesNotContain("nearMisses");
    }

    /** Minimal deterministic JSON writer — key order preserved, so the comparison is on bytes. */
    private static final class CliJsonLike {
        static String write(Object value) {
            StringBuilder sb = new StringBuilder();
            append(sb, value);
            return sb.toString();
        }

        private static void append(StringBuilder sb, Object value) {
            switch (value) {
                case null -> sb.append("null");
                case Map<?, ?> map -> {
                    sb.append('{');
                    boolean first = true;
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (!first) {
                            sb.append(',');
                        }
                        first = false;
                        sb.append('"').append(entry.getKey()).append("\":");
                        append(sb, entry.getValue());
                    }
                    sb.append('}');
                }
                case List<?> list -> {
                    sb.append('[');
                    for (int i = 0; i < list.size(); i++) {
                        if (i > 0) {
                            sb.append(',');
                        }
                        append(sb, list.get(i));
                    }
                    sb.append(']');
                }
                case String str -> sb.append('"').append(str).append('"');
                default -> sb.append(value);
            }
        }
    }

    private static ResolvedRef ref() {
        return new ResolvedRef("java.class:org.example.PaymentService", "java.class", "PaymentService",
                "org.example.PaymentService", Confidence.EXACT, List.of(), "F.java:L1", 1);
    }

    private static Diagnostic noMatch() {
        return new Diagnostic(ResolveDiagnosticCodes.NO_MATCH, DiagnosticSeverity.INFO, "no match",
                List.of(), null, List.of(), "", "gen-1", "resolve-symbol", Map.of());
    }
}
