package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T044) — evidence fields on every unique and candidate row. */
class ResolveEvidenceContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void uniqueRowCarriesNameQualifiedNameAndSourceLocation() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.T", "T", "com.example.T")));
        var ref = service.resolveSymbol(new ResolveSymbolRequest("T", null, null)).unique();
        assertThat(ref.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(ref.sourceLocation()).isEqualTo("src/F.java:L1");
        assertThat(ref.matchedAttributes()).extracting(MatchedAttribute::key)
                .contains("name", "qualifiedName");
        assertThat(attributeValues(ref, "name")).containsExactly("T");
        assertThat(attributeValues(ref, "qualifiedName")).containsExactly("com.example.T");
    }

    @Test
    void memberUniqueRowDisclosesContainingType() {
        RetrievalService service = ResolveMemberFormTest.servletFixture(projectRoot);
        var ref = service.resolveSymbol(new ResolveSymbolRequest("OpenCmsServlet#doGet", null, null)).unique();
        assertThat(ref.matchedAttributes()).extracting(MatchedAttribute::key)
                .contains("containingType");
        assertThat(attributeValues(ref, "containingType")).containsExactly("org.example.OpenCmsServlet");
    }

    @Test
    void everyCandidateRowHasNonEmptyEvidenceBundle() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaMethod("java.method:com.a.A#save", "save", "com.a.A#save", "com.a.A"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.b.B#save", "save", "com.b.B#save", "com.b.B"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.c.C#save", "save", "com.c.C#save", "com.c.C")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("save", null, 10));
        assertThat(outcome.candidates()).allSatisfy(row -> {
            assertThat(row.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(row.sourceLocation()).isNotBlank();
            assertThat(row.matchedAttributes()).isNotEmpty();
            assertThat(row.matchedAttributes()).extracting(MatchedAttribute::key).contains("name");
            assertThat(attributeValues(row, "name")).containsExactly("save");
            assertThat(row.artifactId()).isNotBlank();
            assertThat(row.kind()).isEqualTo("java.method");
        });
    }

    @Test
    void truncatedCandidatesStillCarryEvidenceOnReturnedRows() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaMethod("java.method:a#m", "m", "a#m", "a"),
                ResolveSymbolTestFixtures.javaMethod("java.method:b#m", "m", "b#m", "b")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("m", null, 1));
        assertThat(outcome.candidates()).hasSize(1);
        var row = outcome.candidates().get(0);
        assertThat(row.matchedAttributes()).isNotEmpty();
        assertThat(row.sourceLocation()).isEqualTo("src/F.java:L1");
    }

    @Test
    void buildMatchedAttributesIncludesDeclaredStructuralFields() {
        var candidate = new io.effective.retrieval.index.lucene.ResolveCandidate(
                "java.method:x#run", "run", "x#run", "java.method", "src/X.java:10",
                null, Confidence.EXACT,
                java.util.Map.of("containingType", List.of("com.example.X")),
                io.effective.retrieval.index.lucene.ResolveMatchStrength.SIMPLE_NAME);
        var matched = ResolveSymbolService.buildMatchedAttributes(candidate);
        assertThat(matched).extracting(MatchedAttribute::key)
                .containsExactly("name", "qualifiedName", "containingType");
        assertThat(matched.stream().filter(a -> "containingType".equals(a.key())).findFirst().orElseThrow()
                .matchedValues()).containsExactly("com.example.X");
    }

    @Test
    void generationIdPropagatesOnSuccessEnvelope() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot,
                List.of(ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")), "gen-evidence-9");
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("A", null, null));
        assertThat(outcome.generationId()).isEqualTo("gen-evidence-9");
    }

    @Test
    void generationIdPropagatesOnNoneEnvelope() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")), "gen-empty-1");
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Missing", null, null));
        assertThat(outcome.generationId()).isEqualTo("gen-empty-1");
    }

    private static List<String> attributeValues(ResolvedRef ref, String key) {
        return ref.matchedAttributes().stream()
                .filter(a -> key.equals(a.key()))
                .findFirst()
                .orElseThrow()
                .matchedValues();
    }
}
