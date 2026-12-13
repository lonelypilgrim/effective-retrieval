package io.effective.retrieval.core.api.model.smell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 236 (T003): the bounded {@link DetectSmellsResult} envelope — the not_indexed factory + defaults.
 */
class DetectSmellsResultTest {

    @Test
    void notIndexedFactoryProducesHonestNotIndexedEnvelope() {
        DetectSmellsResult r = DetectSmellsResult.notIndexed();
        assertThat(r.status()).isEqualTo(DetectSmellsResult.STATUS_NOT_INDEXED);
        assertThat(r.status()).isEqualTo("detect_smells.not_indexed");
        assertThat(r.findings()).isEmpty();
        assertThat(r.findingsCount()).isZero();
        assertThat(r.omittedCount()).isZero();
        assertThat(r.nextCursor()).isNull();
        assertThat(r.freshness()).isEqualTo("NOT_INDEXED");
    }

    @Test
    void nullCollectionsDefaultToEmptyImmutable() {
        DetectSmellsResult r = new DetectSmellsResult("ok", "g1", "g2", "CURRENT", null,
                null, 0, 0, null, null, null);
        assertThat(r.findings()).isEmpty();
        assertThat(r.diagnostics()).isEmpty();
        assertThat(r.scopeEcho()).isEmpty();
    }
}
