package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T-b, SC-004) — the entrypoint tool pages ACROSS the candidate→downstream segment boundary
 * with zero re-emit and exact reassembled order. Segment order is candidates → downstreamCalls → tables →
 * tests; a small page that fills mid-way through one segment must resume in the SAME segment, and a page
 * that fills exactly at the candidate/downstream boundary must resume at downstream offset 0.
 */
class EntrypointCursorBoundaryTest {

    @TempDir
    Path projectRoot;

    private RetrievalControls maxResults(int n) {
        RetrievalControls d = RetrievalControls.defaults();
        return new RetrievalControls(d.minScore(), n, d.maxResponseSize(), d.maxHops(), d.maxDepth(),
                d.bm25MaxCandidates(), d.includeLowConfidence(), Set.of(), Set.of());
    }

    @Test
    void pagingAcrossCandidateThenDownstreamBoundaryReassemblesExactlyOnceInOrder() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.springMyBatisUsers());
        RetrievalControls controls = maxResults(2);

        List<String> emitted = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        EntrypointTraceResult result;
        do {
            result = service.traceFromEntrypoint("/users/{id}", null, controls, cursor);
            for (EntrypointCandidate c : result.candidates()) {
                emitted.add("CAND:" + c.artifactId());
            }
            for (TraceHop h : result.downstreamCalls()) {
                emitted.add("DOWN:" + h.artifactId());
            }
            for (TraceHop h : result.tables()) {
                emitted.add("TAB:" + h.artifactId());
            }
            for (TraceHop h : result.tests()) {
                emitted.add("TEST:" + h.artifactId());
            }
            cursor = result.envelope().continuation() == null ? null
                    : result.envelope().continuation().cursor();
            pages++;
        } while (cursor != null && pages < 10);

        // Fixture totals: 1 candidate + 2 downstream (UserService.find, UserMapper.selectById) + 0 tables
        // + 1 test = 4 items; at 2/page -> exactly 2 pages, with the candidate→downstream boundary crossed.
        assertThat(pages).isEqualTo(2);
        // Exact reassembled order: candidate (segment 0) first; the two downstream hops in (distance, id)
        // order (UserService.find at distance 1, then UserMapper.selectById at distance 2); the covering
        // test last (segment 3). The candidate→downstream boundary is crossed between pages.
        assertThat(emitted).containsExactly(
                "CAND:spring.endpoint:UsersController.get",
                "DOWN:java.method:UserService.find",
                "DOWN:java.method:UserMapper.selectById",
                "TEST:test.junit.method:UsersControllerTest.getReturnsUser");
        // Zero re-emit: every emitted entry is unique.
        assertThat(Set.copyOf(emitted)).hasSize(emitted.size());
    }
}
