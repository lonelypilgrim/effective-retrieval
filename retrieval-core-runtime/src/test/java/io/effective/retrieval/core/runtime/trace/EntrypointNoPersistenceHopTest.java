package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T015, C-1 NEGATIVE regression guard, STANDALONE) — on a Spring+MyBatis fixture the forward
 * {@code calls}* walk reaches the mapper {@code java.method} but the mapper TYPE is ABSENT from the
 * traversal, the {@code tables} segment is EMPTY, and {@code entrypoint.no_persistence_hop} is present.
 * The entrypoint walk uses {@code allowedLinkTypes == {calls}} ONLY. This guards against a future
 * wrong-direction edge silently enabling table-reach from an entrypoint forward walk.
 */
class EntrypointNoPersistenceHopTest {

    @TempDir
    Path projectRoot;

    @Test
    void forwardCallsWalkReachesMapperMethodButNeverTheMapperTypeAndTablesIsEmpty() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.springMyBatisUsers());

        EntrypointTraceResult result = service.traceFromEntrypoint("/users/{id}", null,
                RetrievalControls.defaults(), null);

        List<String> downstreamIds = result.downstreamCalls().stream().map(TraceHop::artifactId).toList();
        // The mapper METHOD is reached via calls*.
        assertThat(downstreamIds).contains("java.method:UserMapper.selectById");
        // The mapper TYPE (java.interface) is NEVER reached by the forward calls* walk.
        assertThat(downstreamIds).doesNotContain("java.interface:UserMapper");
        // No mybatis.statement and no db.table are reachable forward from a java.method.
        assertThat(downstreamIds).noneMatch(id -> id.startsWith("mybatis.statement:"));
        assertThat(downstreamIds).noneMatch(id -> id.startsWith("db.table:"));

        // The tables segment is present-and-EMPTY with the no_persistence_hop diagnostic.
        assertThat(result.tables()).isEmpty();
        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("entrypoint.no_persistence_hop");
    }

    @Test
    void entrypointWalkAllowsOnlyTheCallsLinkType() {
        // Assert the walk is calls-only by construction: the only non-handler downstream link types seen
        // are "calls" (no class.implements_statement / reads / writes leaked in).
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.springMyBatisUsers());

        EntrypointTraceResult result = service.traceFromEntrypoint("/users/{id}", null,
                RetrievalControls.defaults(), null);

        assertThat(result.downstreamCalls()).allSatisfy(hop ->
                assertThat(hop.linkType()).isEqualTo("calls"));
    }
}
