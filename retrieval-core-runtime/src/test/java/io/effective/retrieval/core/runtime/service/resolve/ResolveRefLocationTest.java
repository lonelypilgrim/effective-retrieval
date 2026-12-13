package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.index.lucene.ResolveCandidate;
import io.effective.retrieval.index.lucene.ResolveMatchStrength;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 505 (FR-001, plan D1 and plan gate r1): the resolved ref carries the candidate's stored
 * location unchanged, and a candidate without one gets the honest UNKNOWN/NONE coordinate, so the served
 * row never drops its {@code location} key silently.
 */
class ResolveRefLocationTest {

    private static ResolveCandidate candidate(SourceLocation location) {
        return new ResolveCandidate("java.class:com.acme.OrderService", "OrderService", "com.acme.OrderService",
                "java.class", "src/main/java/com/acme/OrderService.java", location, Confidence.EXACT, Map.of(),
                ResolveMatchStrength.QUALIFIED_NAME);
    }

    @Test
    void theStoredLocationIsCarriedAsIs() {
        SourceLocation stored = new SourceLocation("src/main/java/com/acme/OrderService.java", 3, 40,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);

        ResolvedRef ref = ResolveSymbolService.toRef(candidate(stored), 1);

        assertThat(ref.location()).isSameAs(stored);
        assertThat(ref.sourceLocation()).isEqualTo("src/main/java/com/acme/OrderService.java");
        assertThat(ref.rank()).isEqualTo(1);
    }

    @Test
    void aCandidateWithoutALocationGetsTheHonestUnknownCoordinate() {
        ResolvedRef ref = ResolveSymbolService.toRef(candidate(null), 2);

        assertThat(ref.location()).isEqualTo(
                new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE));
    }
}
