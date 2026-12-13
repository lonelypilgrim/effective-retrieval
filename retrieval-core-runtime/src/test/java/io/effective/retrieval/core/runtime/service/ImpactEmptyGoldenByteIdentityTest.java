package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 229 (I-1 / AC4) — the histogram is NOT emitted by {@link Canonical197#impact} and the
 * honest-empty impact path carries a {@code null} histogram, so the committed
 * {@code golden197/impact-honest-empty.golden} bytes are UNCHANGED by this feature.
 *
 * <p>I-1 decision: {@code Canonical197.impact} is left UNRENDERED for the histogram (option a) — the
 * histogram is covered by service-level + MCP tests instead. This test locks the empty golden's
 * byte-identity directly through the live service path that produced it.
 */
class ImpactEmptyGoldenByteIdentityTest {

    @TempDir
    Path projectRoot;

    @Test
    void honestEmptyImpactRendersByteIdenticalToTheCommittedGolden() throws IOException {
        TraversalTailFixture.Wiring wiring = TraversalTailFixture.build(projectRoot);
        ImpactResult result = wiring.service().impact(new ImpactQuery(
                TraversalTailFixture.ISOLATED_ID, controls(20, 32768, 3), null));

        // Precondition for byte-parity: an empty impacted set carries no histogram.
        assertThat(result.impacted()).isEmpty();
        assertThat(result.impactedKindHistogram()).isNull();

        byte[] actual = Canonical197.impact(result).getBytes(StandardCharsets.UTF_8);
        assertThat(actual).isEqualTo(golden("impact-honest-empty"));
    }

    @Test
    void canonicalSerializerOmitsHistogramEvenWhenPresent() {
        // Even a NON-empty histogram must add no line to the canonical golden serializer (I-1 option a),
        // so the golden197 impact goldens never gain a histogram field.
        ImpactResult result = new ImpactResult("java.class:fixture.X",
                java.util.List.of(new io.effective.retrieval.core.api.model.ImpactHop(
                        "java.method:fixture.m", "java.method", "m", 1, "calls", null)),
                io.effective.retrieval.core.api.model.GenerationFreshnessState.CURRENT, null, java.util.List.of())
                .withImpactedKindHistogram(java.util.List.of(
                        new io.effective.retrieval.core.api.model.KindCount("java.method", 1)));

        assertThat(Canonical197.impact(result)).doesNotContain("impactedKindHistogram");
        assertThat(Canonical197.impact(result)).doesNotContain("KindCount");
    }

    private static RetrievalControls controls(int maxResults, int maxResponseSize, int maxDepth) {
        RetrievalControls defaults = RetrievalControls.defaults();
        return new RetrievalControls(defaults.minScore(), maxResults, maxResponseSize, defaults.maxHops(),
                maxDepth, defaults.bm25MaxCandidates(), defaults.includeLowConfidence(), Set.of(), Set.of());
    }

    private static byte[] golden(String label) throws IOException {
        try (InputStream in = ImpactEmptyGoldenByteIdentityTest.class
                .getResourceAsStream("/golden197/" + label + ".golden")) {
            if (in == null) {
                throw new IllegalStateException("Missing committed golden for " + label);
            }
            return in.readAllBytes();
        }
    }
}
