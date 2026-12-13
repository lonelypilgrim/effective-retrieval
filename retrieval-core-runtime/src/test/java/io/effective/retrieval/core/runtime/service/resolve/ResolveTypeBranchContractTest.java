package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T044) — TYPE branch type-representing removal and twin-collapse contracts. */
class ResolveTypeBranchContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void misindexedMethodWithoutContainingTypeCollidesWithType() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.T", "T", "com.example.T"),
                methodWithoutContaining("java.method:com.example.T", "T", "com.example.T")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("T", null, null));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(r -> r.artifactId())
                .containsExactlyInAnyOrder("java.class:com.example.T", "java.method:com.example.T");
    }

    @Test
    void kindHintDisambiguatesClassFromMisindexedMethod() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.T", "T", "com.example.T"),
                methodWithoutContaining("java.method:com.example.T", "T", "com.example.T")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("T", "java.class", null));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.class:com.example.T");
    }

    @Test
    void constructorTwinCollapsedWhenTypeSurvives() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.Widget", "Widget", "com.example.Widget"),
                ResolveSymbolTestFixtures.javaConstructor("java.constructor:com.example.Widget#<init>",
                        "<init>", "com.example.Widget")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Widget", null, null));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.class:com.example.Widget");
    }

    @Test
    void constructorNamedLikeTypeIsTwinCollapsed() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.Widget", "Widget", "com.example.Widget"),
                ResolveSymbolTestFixtures.javaConstructor("java.constructor:com.example.Widget#Widget",
                        "Widget", "com.example.Widget")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Widget", null, null));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.class:com.example.Widget");
    }

    @Test
    void kindHintPrunesToTypeKindBeforeRepresentingRemoval() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.T", "T", "com.example.T"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.example.T#T", "T", "com.example.T#T",
                        "com.example.T")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("T", "java.class", null));
        assertThat(outcome.unique().kind()).isEqualTo("java.class");
    }

    @Test
    void twoCompetingTypesRemainCandidates() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.a.T", "T", "com.a.T"),
                ResolveSymbolTestFixtures.javaClass("java.class:com.b.T", "T", "com.b.T")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("T", null, null));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(r -> r.artifactId())
                .containsExactlyInAnyOrder("java.class:com.a.T", "java.class:com.b.T");
    }

    @Test
    void fqnTypeFormTargetsDistinctQualifiedName() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.a.FooBar", "FooBar", "com.a.FooBar"),
                ResolveSymbolTestFixtures.javaClass("java.class:com.b.Zed", "Zed", "com.b.Zed")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("com.b.Zed", null, null));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(outcome.unique().artifactId()).isEqualTo("java.class:com.b.Zed");
    }

    @Test
    void typeRepresentingMemberWithContainingTypeNeverWinsTypeBranch() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaMethod("java.method:com.example.T#work", "work", "com.example.T#work",
                        "com.example.T")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("work", null, null));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(outcome.unique().kind()).isEqualTo("java.method");
    }

    private static Artifact methodWithoutContaining(String id, String name, String qn) {
        Evidence evidence = new Evidence("f", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, qn, "summary", name, "src/F.java:L1",
                Map.of(), "f", "gen-resolve-1", List.of(evidence));
    }
}
