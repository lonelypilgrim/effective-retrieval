package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.artifact;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.indexedService;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.link;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (gate-4 fix #3, FR-011/FR-014, TQ-005 item 12) — the INFERRED {@code java.class} fallback link
 * that the {@code spring.endpoint} linker emits when a handler-method signature cannot be uniquely resolved
 * MUST actually TRAVERSE under {@code explain_flow}'s default {@code minScore}, anchoring the chain into the
 * data layer ({@code db.table}).
 *
 * <p>This replaces the earlier tautological "{@code minScore < INFERRED.weight()}" assertion with a REAL
 * traversal over the production {@link FlowExplanationEngine}: a {@code spring.endpoint} (role.entry) whose
 * ONLY outgoing link is an INFERRED {@code spring.endpoint.handled_by → java.class} fallback, followed by the
 * class-rooted data bridge ({@code java.class → writes → db.table}) — exactly the D2 graph shape. With the
 * default controls the INFERRED edge (weight 0.85 &gt; default minScore 0.25) is NOT confidence-filtered and
 * the flow reaches the table; the negative control (minScore 0.9 &gt; 0.85) prunes it, proving the assertion
 * is non-vacuous.
 */
class SpringEndpointInferredFlowTest {
    @TempDir
    Path projectRoot;

    private static final String ENDPOINT = "spring.endpoint:com.acme.PatientController#save(String)";
    private static final String HANDLER_CLASS = "java.class:com.acme.PatientController";
    private static final String TABLE = "db.table:PATIENT";

    @Test
    void inferredJavaClassFallbackLinkTraversesUnderDefaultMinScoreAndReachesDbTable() {
        var service = service();

        FlowExplanationResult result = service.explainFlow(
                new FlowExplanationQuery(ENDPOINT, RetrievalControls.defaults(), null));

        // The INFERRED endpoint→class edge traversed (it is the ONLY path out of the endpoint), then the
        // class-rooted write reaches the table.
        assertThat(result.steps()).extracting(FlowStep::artifactId)
                .contains(HANDLER_CLASS, TABLE);
        assertThat(result.dataStoresReached()).extracting(FlowDataStore::artifactId).contains(TABLE);
    }

    @Test
    void minScoreAboveInferredWeightPrunesTheFallbackEdge() {
        var service = service();
        // 0.9 > Confidence.INFERRED.weight() (0.85): the fallback edge is now confidence-filtered, so the
        // flow no longer reaches the class or the table — proves the positive case is not vacuous.
        RetrievalControls strict = new RetrievalControls(0.9, 10, 32768, 8, 8, 200, true, Set.of(), Set.of());

        FlowExplanationResult result = service.explainFlow(new FlowExplanationQuery(ENDPOINT, strict, null));

        assertThat(result.steps()).extracting(FlowStep::artifactId)
                .doesNotContain(HANDLER_CLASS, TABLE);
        assertThat(result.dataStoresReached()).extracting(FlowDataStore::artifactId).doesNotContain(TABLE);
    }

    private RetrievalService service() {
        var endpoint = artifact(ENDPOINT, "spring.endpoint", "/patient/{id}",
                "com.acme.PatientController#save(String)", "role.entry");
        var handlerClass = artifact(HANDLER_CLASS, "java.class", "PatientController",
                "com.acme.PatientController", "role.controller");
        var table = artifact(TABLE, "db.table", "PATIENT", "PATIENT", "role.data");
        return indexedService(projectRoot, "generation-1", List.of(endpoint, handlerClass, table),
                List.of(
                        // The endpoint's ONLY outgoing edge is the INFERRED java.class fallback.
                        link(ENDPOINT, HANDLER_CLASS, "spring.endpoint.handled_by", Confidence.INFERRED),
                        // Class-rooted data bridge (D2 shape) — EXACT write into the table.
                        link(HANDLER_CLASS, TABLE, "writes", Confidence.EXACT)));
    }
}
