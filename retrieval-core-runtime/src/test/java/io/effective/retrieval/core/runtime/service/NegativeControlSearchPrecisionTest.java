package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 133 — service-level US1 (nonsense identifier) + US2 (wrong-kind) negative-control
 * precision over a real Lucene index. Generic, non-OpenMRS fixture ({@code com.acme.*}).
 *
 * <p>Fixture design: the three auth-style methods share generic body tokens ({@code service},
 * {@code method}, {@code handle}) in their {@code searchableText} so a token-overlapping query reaches
 * the BM25 fallback, while NONE of those tokens is a whole token of any method NAME — so a
 * negative-control query produces an all-BM25 set with zero genuine name support.
 */
class NegativeControlSearchPrecisionTest {

    @TempDir
    Path projectRoot;

    private List<Artifact> authMethods() {
        return List.of(
                method("java.method:com.acme.security.AccessGuard#authorizeUser()", "authorizeUser",
                        "authorize user lookup method handle"),
                method("java.method:com.acme.security.AccessGuard#hasPrivilege()", "hasPrivilege",
                        "check privilege lookup method guard"),
                method("java.method:com.acme.security.AccessGuard#revokeAccess()", "revokeAccess",
                        "revoke access lookup method handle"));
    }

    @Test
    void nonsenseIdentifierIsSuppressedToEmptyWithSuppressionDiagnostic() {
        RetrievalService service = indexed(authMethods());

        // "method" reaches the BM25 fallback; no nonsense token is a whole NAME token ⇒ all-BM25 + zero
        // support ⇒ suppressed.
        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("NoSuchOpenmrsMethodXYZ", null, null, null);

        assertThat(response.data()).isEmpty();                                     // SC-001
        assertThat(response.diagnostics()).contains("retrieval.bm25_suppressed");
        assertThat(response.diagnostics()).doesNotContain("retrieval.no_results");
        // INV-5: pageInfo/cursor stay consistent under an emptied page.
        assertThat(response.pageInfo().total()).isZero();
        assertThat(response.pageInfo().returned()).isZero();
        assertThat(response.pageInfo().hasMore()).isFalse();
        assertThat(response.continuation()).isNull();
    }

    @Test
    void supportedQueryIsUnaffectedBySuppression() {
        List<Artifact> artifacts = new ArrayList<>(authMethods());
        artifacts.add(method("java.method:com.acme.api.PatientServiceImpl#savePatient(Patient)",
                "savePatient", "persist patient aggregate"));
        RetrievalService service = indexed(artifacts);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("savePatient", null, null, null);

        // FR-006 / SC-004: the genuine (probe/exact) match is present and not a suppression victim.
        assertThat(response.data()).anySatisfy(r ->
                assertThat(r.artifactId()).isEqualTo("java.method:com.acme.api.PatientServiceImpl#savePatient(Patient)"));
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_suppressed");
    }

    @Test
    void wrongKindQueryWithNoSupportingArtifactSuppressesNotOverConstrained() {
        // US2 / C-2: "service"/"handle" reach BM25 across the methods, but no name supports them; the kind
        // filter is present, so the suppression diagnostic MUST win over over_constrained.
        RetrievalService service = indexed(authMethods());

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("config.pool.lookup", "java.method", null, null);

        assertThat(response.data()).isEmpty();                                     // SC-002
        assertThat(response.diagnostics()).contains("retrieval.bm25_suppressed");
        assertThat(response.diagnostics()).doesNotContain("retrieval.over_constrained");
        assertThat(response.diagnostics()).doesNotContain("retrieval.no_results");
    }

    @Test
    void wrongKindQueryWithOneGenuineMatchIsNotHidden() {
        // INV-2: a genuinely-matching same-kind artifact (probe/exact on its name) is returned — proving
        // the precision policy never hides a real match.
        List<Artifact> artifacts = new ArrayList<>(authMethods());
        artifacts.add(method("java.method:com.acme.db.ConnectionPool#timeout()", "timeout",
                "pool timeout accessor"));
        RetrievalService service = indexed(artifacts);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("timeout", "java.method", null, null);

        assertThat(response.data()).anySatisfy(r ->
                assertThat(r.artifactId()).isEqualTo("java.method:com.acme.db.ConnectionPool#timeout()"));
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_suppressed");
    }

    @Test
    void fuzzyOptInRestoresSuppressedRowsCappedHeuristicWithAdvisory() {
        // SC-005: the opt-in is the ONLY difference between empty (default) and returned (opt-in).
        RetrievalService service = indexed(authMethods());

        AgentNavigationResponse<RankedResult> suppressed =
                service.searchArtifactsForAgent("methodNoSuchXyz", null, null, null);
        assertThat(suppressed.data()).isEmpty();
        assertThat(suppressed.diagnostics()).contains("retrieval.bm25_suppressed");

        AgentNavigationResponse<RankedResult> fuzzy = service.searchArtifactsForAgent(
                "methodNoSuchXyz", null, null,
                RetrievalControls.defaults().withIncludeFuzzyMatches(true), null);
        assertThat(fuzzy.data()).isNotEmpty();
        assertThat(fuzzy.data()).allSatisfy(r -> assertThat(r.confidence()).isEqualTo(Confidence.HEURISTIC));
        assertThat(fuzzy.responseConfidence().highest()).isEqualTo(Confidence.HEURISTIC);  // aggregate honesty (Q8)
        assertThat(fuzzy.diagnostics()).contains("retrieval.bm25_false_positive_risk");
    }

    @Test
    void mixedSetNeverSuppressesTheBm25TailButFeature289DemotesItsConfidence() {
        // FR-006 / SC-003 mixed-set clause at the SERVICE level: a query with a genuine probe/exact hit
        // PLUS a BM25 tail never suppresses (drops) the tail. Feature 289 (FR-001/FR-004) additionally
        // re-bands the tail's reported confidence to HEURISTIC — it no longer keeps the matched
        // artifact's intrinsic (here EXACT) band, closing the honesty hole this test previously
        // (incorrectly) asserted as "the BM25 tail keeps its intrinsic band."
        List<Artifact> artifacts = new ArrayList<>(authMethods());  // contain "handle" in searchableText
        artifacts.add(method("java.method:com.acme.api.HandleRegistry#handle()", "handle",
                "registry handle accessor"));
        RetrievalService service = indexed(artifacts);

        // "handle" exact/probe-matches the HandleRegistry#handle method NAME, and BM25-matches the auth
        // methods whose searchableText contains "handle" — a mixed set.
        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("handle", null, null, null);

        assertThat(response.data()).anySatisfy(r ->
                assertThat(r.artifactId()).isEqualTo("java.method:com.acme.api.HandleRegistry#handle()"));
        assertThat(response.data()).anySatisfy(r -> assertThat(r.matchPhase()).isEqualTo(MatchPhase.BM25));
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_suppressed");
        // Feature 289: every co-existing BM25 row is honestly capped to HEURISTIC (never above it).
        assertThat(response.data())
                .filteredOn(r -> r.matchPhase() == MatchPhase.BM25)
                .isNotEmpty()
                .allSatisfy(r -> assertThat(r.confidence()).isEqualTo(Confidence.HEURISTIC));
    }

    @Test
    void cursorMintedUnderFuzzyIsRejectedAtDefault() {
        // INV-6 end-to-end: a cursor minted with includeFuzzyMatches=true must not replay under the
        // default mode — the fingerprint folds the opt-in, so the cursor trips a parameter mismatch.
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            artifacts.add(method("java.method:com.acme.api.Svc" + i + "#alphaItem" + i + "()",
                    "alphaItem" + i, "lookup catalog handle entry " + i));
        }
        RetrievalService service = indexed(artifacts);

        // Tiny page size forces a continuation cursor on page 1. "catalog" reaches BM25 across all rows;
        // fuzzy opt-in returns them.
        RetrievalControls fuzzy = new RetrievalControls(0.0, 2, 32768, 8, 8, 200, true,
                java.util.Set.of(), java.util.Set.of(),
                io.effective.retrieval.core.api.model.DetailLevel.FULL,
                io.effective.retrieval.core.api.model.QueryFilters.empty(), true);
        AgentNavigationResponse<RankedResult> fuzzyPage1 =
                service.searchArtifactsForAgent("catalog", null, null, fuzzy, null);
        assertThat(fuzzyPage1.data()).isNotEmpty();
        String fuzzyCursor = fuzzyPage1.pageInfo().cursor();
        assertThat(fuzzyCursor).isNotNull();

        // Replaying that cursor at DEFAULT controls (suppression on, includeFuzzyMatches=false) trips the
        // fingerprint mismatch because the opt-in is result-set-defining.
        AgentNavigationResponse<RankedResult> replayed =
                service.searchArtifactsForAgent("catalog", null, null, null, fuzzyCursor);
        assertThat(replayed.diagnostics()).contains("search.cursor_parameter_mismatch");
    }

    @Test
    void suppressionIsDeterministicAcrossIndexInsertionOrder() {
        // RC-005 end-to-end: the index→rank→suppress pipeline is order-independent.
        List<Artifact> forward = authMethods();
        List<Artifact> reversed = new ArrayList<>(forward);
        java.util.Collections.reverse(reversed);

        AgentNavigationResponse<RankedResult> a =
                indexed(forward).searchArtifactsForAgent("NoSuchOpenmrsMethodXYZ", null, null, null);
        AgentNavigationResponse<RankedResult> b =
                indexed(reversed).searchArtifactsForAgent("NoSuchOpenmrsMethodXYZ", null, null, null);

        assertThat(a.data()).isEmpty();
        assertThat(b.data()).isEmpty();
        assertThat(a.diagnostics()).isEqualTo(b.diagnostics());
    }

    // ── Feature 137: kind-aware recall (US1) + generic-token precision (US2) ──────

    @Test
    void liquibaseChangesetContentSearchIsNotSuppressed() {
        // SC-001 (rows 022/060): changesets whose searchableText references the table are content-matched
        // (all-BM25, no name support) but must be RETURNED — never suppressed.
        List<Artifact> artifacts = new ArrayList<>(authMethods());
        artifacts.add(changeset("liquibase.changeset:db/global.xml::adam:add-gp",
                "global_property add column datatype migration"));
        artifacts.add(changeset("liquibase.changeset:db/global.xml::beth:idx-gp",
                "global_property create index migration"));
        RetrievalService service = indexed(artifacts);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("global_property", "liquibase.changeset", null, null);

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .contains("liquibase.changeset:db/global.xml::adam:add-gp",
                        "liquibase.changeset:db/global.xml::beth:idx-gp");
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_suppressed");
        assertThat(response.diagnostics()).doesNotContain("retrieval.no_results");
        // The set is still all-BM25 (lexical content matches), so the HONEST advisory fires — recall is
        // restored, but the agent is told these are BM25 matches (not silently confident).
        assertThat(response.diagnostics()).contains("retrieval.bm25_false_positive_risk");
    }

    @Test
    void nonsenseJavaQueryWithOnlyGenericTokenSupportIsSuppressed() {
        // SC-002 (row 091): a java.method whose only overlap with the nonsense query is the generic token
        // "method" is dropped by default.
        List<Artifact> artifacts = new ArrayList<>(authMethods());
        artifacts.add(method("java.method:com.acme.Helpers#methodNameEndsWithClassName",
                "methodNameEndsWithClassName", "checks suffix lookup"));
        RetrievalService service = indexed(artifacts);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("NoSuchOpenmrsMethodXYZ", null, null, null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).contains("retrieval.bm25_suppressed");
    }

    @Test
    void genuineIdentifierQueryIsNotOverSuppressedByTheGenericStopSet() {
        // SC-003: savePatient still resolves its method (the whole compound token is never generic).
        List<Artifact> artifacts = new ArrayList<>(authMethods());
        artifacts.add(method("java.method:com.acme.api.PatientServiceImpl#savePatient(Patient)",
                "savePatient", "persist patient aggregate"));
        RetrievalService service = indexed(artifacts);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("savePatient", null, null, null);

        assertThat(response.data()).anySatisfy(r ->
                assertThat(r.artifactId()).isEqualTo("java.method:com.acme.api.PatientServiceImpl#savePatient(Patient)"));
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_suppressed");
    }

    private static Artifact changeset(String id, String searchableText) {
        String name = id.substring(id.lastIndexOf(':') + 1);
        return new Artifact(id, "liquibase.changeset", "module", name, id.substring(id.indexOf(':') + 1),
                "summary " + name, searchableText, "src/db/" + name + ".xml", Map.of(), "liquibase", "gen-1",
                List.of(new Evidence("liquibase", "src/db/" + name + ".xml", 1, 1, "", "fixture",
                        Confidence.EXACT)));
    }

    private RetrievalService indexed(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("gen-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-05-27T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);
    }

    private static Artifact method(String id, String name, String searchableText) {
        String qualified = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.method", "module", name, qualified, "summary " + name,
                searchableText, "src/" + name + ".java", Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, "",
                        "fixture", Confidence.EXACT)));
    }
}
