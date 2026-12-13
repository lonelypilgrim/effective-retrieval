package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T-c, FR-016) — a cursor minted for a DIFFERENT index generation is detected as stale on
 * the entrypoint tool: the response carries {@code entrypoint.stale_cursor} and RESTARTS at offset 0
 * (segment 0, the first candidate), never an error.
 */
class EntrypointStaleCursorTest {

    @TempDir
    Path projectRoot;

    @Test
    void staleEntrypointCursorEmitsStaleDiagnosticAndRestartsAtOffsetZero() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.springMultiEndpoint());
        // A cursor that would resume mid-stream, but minted for a foreign generation.
        String staleToken = TraceSegmentCursorCodec.encode(
                new TraceSegmentCursor(1, 3, "a-different-generation"));

        EntrypointTraceResult result = service.traceFromEntrypoint("/orders", null,
                RetrievalControls.defaults(), staleToken);

        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("entrypoint.stale_cursor");
        // Restart at segment 0 offset 0: the first id-sorted candidate at /orders is ordersGet.
        assertThat(result.candidates()).extracting(EntrypointCandidate::artifactId)
                .containsExactly("spring.endpoint:ordersGet", "spring.endpoint:ordersPost");
    }
}
