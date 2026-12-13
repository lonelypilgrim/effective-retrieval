package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T044) — request defaults, public API surface, and branch unit seams. */
class ResolveApiSurfaceContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void requestDefaultsExposeTenAndFiftyBounds() {
        assertThat(ResolveSymbolRequest.DEFAULT_LIMIT).isEqualTo(10);
        assertThat(ResolveSymbolRequest.MAX_LIMIT).isEqualTo(50);
    }

    @Test
    void diagnosticCodesClosedSetMatchesSpec() {
        assertThat(ResolveDiagnosticCodes.all()).containsExactlyInAnyOrder(
                ResolveDiagnosticCodes.NO_MATCH,
                ResolveDiagnosticCodes.BLANK_NAME,
                ResolveDiagnosticCodes.INVALID_KIND,
                ResolveDiagnosticCodes.INDEX_UNAVAILABLE,
                ResolveDiagnosticCodes.LIMIT_CLAMPED,
                ResolveDiagnosticCodes.CANDIDATE_SCAN_TRUNCATED,
                ResolveDiagnosticCodes.TOKEN_NEAR_MISS_SCAN_TRUNCATED);
    }

    @Test
    void typeBranchDropsRepresentingMembersWithContainingType() {
        var raw = List.of(candidate("java.class:t", "T", "t.T", null),
                candidate("java.method:t#T", "T", "t.T#T", "t.T"));
        var filtered = TypeBranch.apply(raw, null, false);
        assertThat(filtered).extracting(c -> c.id()).containsExactly("java.class:t");
    }

    @Test
    void memberBranchSuffixMatchesNestedOwner() {
        var raw = List.of(candidate("java.method:o.i#m", "m", "o.i#m", "com.pkg.Outer.Inner"));
        var filtered = MemberBranch.apply(raw, "Outer.Inner", null, false);
        assertThat(filtered).extracting(c -> c.id()).containsExactly("java.method:o.i#m");
    }

    @Test
    void memberBranchExactOwnerFqnMatchesSubCaseA() {
        var raw = List.of(
                candidate("java.method:a#m", "m", "a#m", "com.owner.A"),
                candidate("java.method:b#m", "m", "b#m", "com.other.B"));
        var filtered = MemberBranch.apply(raw, "com.owner.A", null, false);
        assertThat(filtered).extracting(c -> c.id()).containsExactly("java.method:a#m");
    }

    @Test
    void luceneHasIndexReflectsBoundGeneration() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        assertThat(lucene.hasIndex()).isFalse();
        lucene.index(List.of(ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")), "g1");
        assertThat(lucene.hasIndex()).isTrue();
        assertThat(lucene.currentGenerationId()).contains("g1");
    }

    @Test
    void serviceResolveSymbolIsDeterministicAcrossCalls() {
        var artifacts = List.of(ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A"));
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, artifacts);
        var first = service.resolveSymbol(new ResolveSymbolRequest("A", null, null));
        var second = service.resolveSymbol(new ResolveSymbolRequest("A", null, null));
        assertThat(second.unique().artifactId()).isEqualTo(first.unique().artifactId());
        assertThat(second.generationId()).isEqualTo(first.generationId());
    }

    private static io.effective.retrieval.index.lucene.ResolveCandidate candidate(
            String id, String name, String qn, String containing) {
        java.util.Map<String, List<String>> attrs = containing == null
                ? java.util.Map.of()
                : java.util.Map.of("containingType", List.of(containing));
        return new io.effective.retrieval.index.lucene.ResolveCandidate(
                id, name, qn, id.startsWith("java.class") ? "java.class" : "java.method",
                "src/F.java:1", null, io.effective.retrieval.core.api.model.Confidence.EXACT, attrs,
                io.effective.retrieval.index.lucene.ResolveMatchStrength.SIMPLE_NAME);
    }
}
