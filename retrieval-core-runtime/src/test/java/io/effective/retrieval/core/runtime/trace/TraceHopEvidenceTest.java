package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T006, TQ-003) — the per-hop evidence contract. Every emitted hop carries
 * producer + project-root-relative source path + 1-based line(+range) + reason + confidence;
 * {@code advisory} is true iff the band is INFERRED/HEURISTIC; confidence is never upgraded;
 * the aggregate response band is the LOWEST band present (no upgrade).
 */
class TraceHopEvidenceTest {

    @Test
    void hopCarriesProducerSourceLineReasonAndConfidence() {
        TraceHop hop = new TraceHop("java.method:Svc.find", "java.method", "spring.endpoint.handled_by",
                "spring-mvc-plugin", "src/main/java/Svc.java", 42, 48,
                "endpoint handled by method", Confidence.EXACT);

        assertThat(hop.artifactId()).isEqualTo("java.method:Svc.find");
        assertThat(hop.kind()).isEqualTo("java.method");
        assertThat(hop.linkType()).isEqualTo("spring.endpoint.handled_by");
        assertThat(hop.producer()).isEqualTo("spring-mvc-plugin");
        assertThat(hop.sourcePath()).isEqualTo("src/main/java/Svc.java");
        assertThat(hop.sourceLine()).isEqualTo(42);
        assertThat(hop.sourceLineEnd()).isEqualTo(48);
        assertThat(hop.reason()).isEqualTo("endpoint handled by method");
        assertThat(hop.confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void advisoryTrueForInferredAndHeuristicFalseForExactAndManual() {
        assertThat(hopWith(Confidence.EXACT).advisory()).isFalse();
        assertThat(hopWith(Confidence.MANUAL).advisory()).isFalse();
        assertThat(hopWith(Confidence.INFERRED).advisory()).isTrue();
        assertThat(hopWith(Confidence.HEURISTIC).advisory()).isTrue();
    }

    @Test
    void confidenceIsNeverUpgradedAConstructedInferredHopStaysInferred() {
        TraceHop inferred = hopWith(Confidence.INFERRED);
        // No mutator exists that could raise the band; the field is the producing link's band verbatim.
        assertThat(inferred.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(inferred.advisory()).isTrue();
    }

    @Test
    void responseConfidenceLowestEqualsLowestBandAcrossHops() {
        List<TraceHop> hops = List.of(
                hopWith(Confidence.EXACT),
                hopWith(Confidence.INFERRED),
                hopWith(Confidence.HEURISTIC));
        TraceResponseConfidence band = TraceResponseConfidence.from(hops);

        // HEURISTIC is the lowest band present (weight 0.55), EXACT the highest.
        assertThat(band.lowest()).isEqualTo(Confidence.HEURISTIC);
        assertThat(band.highest()).isEqualTo(Confidence.EXACT);
        assertThat(band.countsByBand()).containsEntry("EXACT", 1)
                .containsEntry("INFERRED", 1)
                .containsEntry("HEURISTIC", 1);
    }

    @Test
    void countsByBandKeyOrderIsCanonicalAndSurvivesTheRecordConstructor() {
        // Hops fed in NON-canonical band order; the emitted key order MUST be the canonical
        // EXACT,(MANUAL),INFERRED,HEURISTIC regardless. This guards the FR-018 cross-run byte-stability
        // defect the OpenMRS drift gate caught: the compact constructor must NOT Map.copyOf (which yields
        // a hash-seed-dependent, per-JVM iteration order) — it must preserve the factory's insertion order.
        List<TraceHop> hops = List.of(
                hopWith(Confidence.HEURISTIC),
                hopWith(Confidence.INFERRED),
                hopWith(Confidence.EXACT),
                hopWith(Confidence.HEURISTIC));
        TraceResponseConfidence band = TraceResponseConfidence.from(hops);

        // Exact, ordered key sequence — not just membership.
        assertThat(band.countsByBand().keySet())
                .containsExactly("EXACT", "INFERRED", "HEURISTIC");
        assertThat(band.countsByBand().values())
                .containsExactly(1, 1, 2);
    }

    @Test
    void responseConfidenceOfNoHopsHasNullBands() {
        TraceResponseConfidence band = TraceResponseConfidence.from(List.of());
        assertThat(band.lowest()).isNull();
        assertThat(band.highest()).isNull();
        assertThat(band.countsByBand()).isEmpty();
    }

    private static TraceHop hopWith(Confidence confidence) {
        return new TraceHop("java.method:X.y", "java.method", "calls", "java-plugin",
                "src/X.java", 10, 10, "calls", confidence);
    }
}
