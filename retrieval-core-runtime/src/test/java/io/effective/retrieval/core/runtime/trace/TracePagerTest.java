package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (rework) — direct unit tests for {@link TracePager}, the shared read-model tail. It adds a
 * stale/invalid {@code *.stale_cursor} diagnostic on decode, pages the segment sizes, slices per segment
 * via {@link TracePager#pick}, and builds the envelope (truncated/continuation/pageInfo/freshness/
 * confidence) — proving both read-models share ONE tested implementation.
 */
class TracePagerTest {

    private static TraceHop hop(String id, Confidence band) {
        return new TraceHop(id, "java.method", "calls", "p", "src/X.java", 1, null, "r", band);
    }

    @Test
    void decodeAddsAStaleDiagnosticWhenTheGenerationMismatchesAndRestartsAtZero() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        String token = TraceSegmentCursorCodec.encode(new TraceSegmentCursor(2, 5, "old-gen"));

        TraceSegmentCursorCodec.DecodeResult decoded =
                TracePager.decode(token, "new-gen", "entrypoint", diagnostics);

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("entrypoint.stale_cursor");
        assertThat(decoded.segment()).isZero();
        assertThat(decoded.offset()).isZero();
    }

    @Test
    void decodeAddsAStaleDiagnosticWithTheCodePrefixWhenTheTokenIsGarbled() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        TraceSegmentCursorCodec.DecodeResult decoded =
                TracePager.decode("!!garbled!!", "gen", "table", diagnostics);
        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("table.stale_cursor");
        assertThat(decoded.invalid()).isTrue();
    }

    @Test
    void decodeAddsNoDiagnosticForABlankCursor() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        TracePager.decode(null, "gen", "entrypoint", diagnostics);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void pageThenEnvelopeReportsTruncationContinuationPageInfoAndLowestConfidence() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        TraceSegmentCursorCodec.DecodeResult decoded =
                TracePager.decode(null, "gen", "entrypoint", diagnostics);
        // Two segments of 2 each; page size 3 fills segment 0 (2) + segment 1[0] (1) -> 1 item remains.
        TraceSegmentPager.Page page =
                TracePager.page(List.of(2, 2), 800, decoded, 3, "gen");

        List<TraceHop> pagedHops = List.of(hop("a", Confidence.EXACT), hop("b", Confidence.INFERRED),
                hop("c", Confidence.EXACT));
        TraceResponseEnvelope envelope = TracePager.envelope("subject", 8, 3, page, pagedHops,
                GenerationFreshnessState.CURRENT, diagnostics);

        assertThat(envelope.truncated()).isTrue();
        assertThat(envelope.continuation()).isNotNull();
        assertThat(envelope.continuation().cursor()).isNotBlank();
        assertThat(envelope.pageInfo().total()).isEqualTo(4);
        assertThat(envelope.pageInfo().returned()).isEqualTo(3);
        assertThat(envelope.pageInfo().omittedCount()).isEqualTo(1);
        assertThat(envelope.freshnessState()).isEqualTo(GenerationFreshnessState.CURRENT);
        // Lowest band across the paged hops is INFERRED.
        assertThat(envelope.responseConfidence().lowest()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void exhaustivePageHasNoContinuationAndIsNotTruncated() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        TraceSegmentCursorCodec.DecodeResult decoded =
                TracePager.decode(null, "gen", "table", diagnostics);
        TraceSegmentPager.Page page = TracePager.page(List.of(2), 400, decoded, 10, "gen");
        TraceResponseEnvelope envelope = TracePager.envelope("s", 8, 10, page,
                List.of(hop("a", Confidence.EXACT), hop("b", Confidence.EXACT)),
                GenerationFreshnessState.CURRENT, diagnostics);
        assertThat(envelope.truncated()).isFalse();
        assertThat(envelope.continuation()).isNull();
        assertThat(envelope.pageInfo().omittedCount()).isZero();
    }

    @Test
    void pickSlicesItemsDownToTheGivenIndexesPreservingOrder() {
        List<String> picked = TracePager.pick(List.of("x", "y", "z", "w"), List.of(0, 2, 3));
        assertThat(picked).containsExactly("x", "z", "w");
    }
}
