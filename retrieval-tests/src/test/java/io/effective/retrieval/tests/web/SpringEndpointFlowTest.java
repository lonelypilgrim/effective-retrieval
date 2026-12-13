package io.effective.retrieval.tests.web;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T034, US3/SC-007) — a {@code spring.endpoint} → EXACT {@code java.method} anchors
 * {@code explain_flow} into the data layer ({@code db.table}); the INFERRED {@code java.class} fallback link
 * (weight 0.85) is NOT confidence-filtered by the default flow {@code minScore} (0.25) and still traverses;
 * FR-012 searchable URLs: {@code kind:spring.endpoint} / {@code kind:web.servlet} / url-pattern search work.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SpringEndpointFlowTest {

    private RetrievalService service;
    private GraphSnapshot snapshot;

    @BeforeAll
    void index(@TempDir Path projectRoot) throws IOException {
        WebXmlFixtureHarness.Loaded loaded = WebXmlFixtureHarness.loadInto(projectRoot);
        service = loaded.service();
        snapshot = loaded.snapshot();
    }

    @Test
    void endpointHasExactJavaMethodLinkAndCarriesRoleEntry() {
        Artifact endpoint = artifact("spring.endpoint:com.acme.PatientController#save(String)");
        assertThat(endpoint).isNotNull();
        assertThat(endpoint.fields()).containsEntry("urlPatterns", List.of("/patient/{id}"))
                .containsEntry("httpMethods", List.of("POST"));
        assertThat(endpoint.fields().get("architecturalRole")).isEqualTo("role.entry");

        List<Link> handledBy = new ArrayList<>();
        snapshot.linksFrom(endpoint.id()).forEach(l -> {
            if ("spring.endpoint.handled_by".equals(l.type())) {
                handledBy.add(l);
            }
        });
        assertThat(handledBy).hasSize(1);
        assertThat(handledBy.get(0).targetId())
                .isEqualTo("java.method:com.acme.PatientController#save(String)");
        assertThat(handledBy.get(0).confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void explainFlowFromEndpointReachesRepositoryMethodAndRepositoryClassReachesDbTable() {
        // D2 semantics (honest): the endpoint anchors the handler-method call chain (controller → service →
        // repository) and lands at the repository method — the data-layer boundary in the call chain. The
        // MyBatis data bridge is CLASS-rooted (java.class → class.implements_statement → mybatis.statement →
        // writes → db.table), and the FlowExplanationEngine follows only forward links with no
        // java.method → declaring-java.class hop, so a single method-rooted traversal stops at the repository
        // method; the repository CLASS hop forwards to the table. (Single-traversal endpoint→db.table is a
        // documented engine limitation, follow-on noted in ANALYSIS.md D2.)
        FlowExplanationResult endpointFlow = service.explainFlow(
                new FlowExplanationQuery("spring.endpoint:com.acme.PatientController#save(String)"));
        // The endpoint reaches the repository handler method (the data-layer boundary in the call chain).
        assertThat(endpointFlow.steps()).extracting(io.effective.retrieval.core.api.model.FlowStep::artifactId)
                .contains("java.method:com.acme.PatientRepository#persist(String)");

        // And the repository class (the next hop) reaches db.table:PATIENT — i.e. the endpoint anchors a
        // graph that is fully connected to the table. (The mybatis data bridge is class-rooted, so a
        // method-rooted flow lands at the repository; the class hop forwards to the table.)
        FlowExplanationResult repoFlow = service.explainFlow(
                new FlowExplanationQuery("java.class:com.acme.PatientRepository"));
        List<String> reached = repoFlow.dataStoresReached().stream().map(FlowDataStore::artifactId).toList();
        assertThat(reached).anyMatch(id -> id.startsWith("db.table:") && id.toUpperCase().contains("PATIENT"));
    }

    // NOTE: the INFERRED java.class fallback TRAVERSAL (an INFERRED spring.endpoint.handled_by edge of weight
    // 0.85 is NOT confidence-filtered by the default flow minScore 0.25 and reaches db.table) is covered by a
    // REAL graph traversal in
    // retrieval-core-runtime SpringEndpointInferredFlowTest (the earlier tautological minScore<weight
    // assertion was replaced per gate-4 fix #3). On this fixture every handler method resolves EXACT, so it
    // cannot exercise the fallback branch.

    @Test
    void searchSurfacesEndpointAndServletByKindAndUrlPattern() {
        RetrievalControls controls = RetrievalControls.defaults();
        // Open-namespaced kind filtering: no central allowlist to update for the new kinds.
        assertThat(searchIds("patient", "spring.endpoint", controls))
                .contains("spring.endpoint:com.acme.PatientController#save(String)");
        assertThat(searchIds("dispatcher", "web.servlet", controls))
                .anyMatch(id -> id.startsWith("web.servlet:") && id.endsWith("#dispatcher"));
        // url-pattern text search surfaces the endpoint by its /patient path (no kind filter).
        assertThat(searchIds("patient", null, controls))
                .anyMatch(id -> id.equals("spring.endpoint:com.acme.PatientController#save(String)"));
    }

    private List<String> searchIds(String query, String kindFilter, RetrievalControls controls) {
        List<RankedResult> results = service.searchArtifacts(query, kindFilter, null, controls);
        return results.stream().map(RankedResult::artifactId).toList();
    }

    private Artifact artifact(String id) {
        return snapshot.artifact(id).orElse(null);
    }
}
