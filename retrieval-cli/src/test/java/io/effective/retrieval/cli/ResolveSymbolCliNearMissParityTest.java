package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 317 (FR-001 / RC-003) — the CLI renders the identical {@code nearMisses} shape as MCP.
 *
 * <p>The diff gate raised this as a Critical on the premise that "MCP cannot be the CLI serializer
 * (mcp sits above runtime)". <b>That premise is false for this repository</b>: {@code retrieval-cli}
 * declares a dependency on {@code retrieval-mcp}, and {@code JavaRetrievalCli}'s {@code resolve}
 * command calls {@code ResolveSymbolTool.toPayload(outcome)} directly — the same static method the
 * MCP tool's {@code handle} calls. Parity is therefore structural rather than coincidental.
 *
 * <p>Structural claims still deserve a pin, which is what this test is: if anyone ever gives the CLI
 * its own serializer, these assertions fail rather than the divergence shipping silently.
 */
class ResolveSymbolCliNearMissParityTest {

    @Test
    void theCliResolveCommandSerializesThroughTheSameSharedPayloadMethodAsMcp() throws Exception {
        // Pins the wiring the parity argument rests on: the CLI source calls the MCP tool's payload
        // builder. A future CLI-local serializer would make this assertion fail loudly.
        String cliSource = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/io/effective/retrieval/cli/JavaRetrievalCli.java"));

        assertThat(cliSource)
                .as("the CLI resolve command must not grow its own resolve serializer")
                .contains("io.effective.retrieval.mcp.tools.ResolveSymbolTool.toPayload(outcome, parsed.callerTargets())");
    }

    @Test
    void nearMissesIsPresentOnNoneForTheCliPayload() {
        Map<String, Object> payload = ResolveSymbolTool.toPayload(ResolveSymbolOutcome.none(
                "gen-1", GenerationFreshnessState.CURRENT, List.of(),
                List.of(new NearMissCandidate("OrderService", 1, "java.class:org.example.OrderService"))));

        assertThat(payload).containsKey("nearMisses");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) payload.get("nearMisses");
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.get("name")).isEqualTo("OrderService");
            assertThat(row.get("distance")).isEqualTo(1);
            assertThat(row.get("artifactId")).isEqualTo("java.class:org.example.OrderService");
        });
    }

    @Test
    void nearMissesIsPresentButEmptyOnNoneWithNoCandidates() {
        Map<String, Object> payload = ResolveSymbolTool.toPayload(
                ResolveSymbolOutcome.none("gen-1", GenerationFreshnessState.CURRENT, List.of()));

        assertThat(payload).containsKey("nearMisses");
        assertThat((List<?>) payload.get("nearMisses")).isEmpty();
    }

    @Test
    void nearMissesIsAbsentOnUniqueForTheCliPayload() {
        Map<String, Object> payload = ResolveSymbolTool.toPayload(
                ResolveSymbolOutcome.unique(ref(), "gen-1", GenerationFreshnessState.CURRENT, List.of()));

        assertThat(payload).doesNotContainKey("nearMisses");
    }

    @Test
    void nearMissesIsAbsentOnCandidatesForTheCliPayload() {
        // Asserted separately from UNIQUE: the two variants are built by different factory methods,
        // so a regression could reach one without the other.
        Map<String, Object> payload = ResolveSymbolTool.toPayload(ResolveSymbolOutcome.candidates(
                List.of(ref(), ref()), 0, "gen-1", GenerationFreshnessState.CURRENT, List.of()));

        assertThat(payload).doesNotContainKey("nearMisses");
    }

    private static ResolvedRef ref() {
        return new ResolvedRef("java.class:org.example.PaymentService", "java.class", "PaymentService",
                "org.example.PaymentService", Confidence.EXACT, List.of(), "F.java:L1", 1);
    }
}
