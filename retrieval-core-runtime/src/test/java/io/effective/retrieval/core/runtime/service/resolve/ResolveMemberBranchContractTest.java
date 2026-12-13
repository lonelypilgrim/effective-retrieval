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

/** Feature 292 (T044) — MEMBER branch containment sub-case (a) exact FQN vs (b) suffix path. */
class ResolveMemberBranchContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void subCaseAUsesExactContainingTypeTermWhenOwnerFqnPresent() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:org.example.OpenCmsServlet",
                        "OpenCmsServlet", "org.example.OpenCmsServlet"),
                ResolveSymbolTestFixtures.javaMethod("java.method:org.example.OpenCmsServlet#doGet",
                        "doGet", "org.example.OpenCmsServlet#doGet", "org.example.OpenCmsServlet"),
                ResolveSymbolTestFixtures.javaMethod("java.method:org.example.Other#doGet",
                        "doGet", "org.example.Other#doGet", "org.example.Other")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("org.example.OpenCmsServlet#doGet", null, null));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.method:org.example.OpenCmsServlet#doGet");
    }

    @Test
    void subCaseBFallsBackToSuffixWhenShorthandTypePart() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.Outer.Inner",
                        "Inner", "com.example.Outer.Inner"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.example.Outer.Inner#run",
                        "run", "com.example.Outer.Inner#run", "com.example.Outer.Inner")));
        var dot = service.resolveSymbol(new ResolveSymbolRequest("Outer.Inner.run", null, null));
        var hash = service.resolveSymbol(new ResolveSymbolRequest("Outer.Inner#run", null, null));
        assertThat(dot.unique().artifactId()).isEqualTo(hash.unique().artifactId());
    }

    @Test
    void wrongTypePartYieldsNoneDespiteGlobalHits() {
        RetrievalService service = ResolveMemberFormTest.servletFixture(projectRoot);
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("WrongServlet#doGet", null, null));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
    }

    @Test
    void bareMemberReturnsAllOwnersAsCandidates() {
        RetrievalService service = ResolveMemberFormTest.servletFixture(projectRoot);
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("doGet", null, 10));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(r -> r.artifactId())
                .containsExactlyInAnyOrder(
                        "java.method:org.example.OpenCmsServlet#doGet",
                        "java.method:org.example.Other#doGet");
    }

    @Test
    void shorthandTypePartRequiredForNestedOwner() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.pkg.Outer.Inner", "Inner", "com.pkg.Outer.Inner"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.pkg.Outer.Inner#go", "go",
                        "com.pkg.Outer.Inner#go", "com.pkg.Outer.Inner")));
        assertThat(service.resolveSymbol(new ResolveSymbolRequest("Wrong.Inner#go", null, null)).variant())
                .isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Outer.Inner#go", null, null));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.method:com.pkg.Outer.Inner#go");
    }

    @Test
    void memberKindHintPrunesBeforeContainment() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.T", "T", "com.example.T"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.example.T#save", "save", "com.example.T#save",
                        "com.example.T")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("com.example.T.save", "java.method", null));
        assertThat(outcome.unique().kind()).isEqualTo("java.method");
    }

    @Test
    void preLimitContainmentRetainsOwnedHitAmongManyGlobals() {
        var artifacts = new java.util.ArrayList<Artifact>();
        artifacts.add(ResolveSymbolTestFixtures.javaClass("java.class:com.target.Owner", "Owner", "com.target.Owner"));
        artifacts.add(ResolveSymbolTestFixtures.javaMethod("java.method:com.target.Owner#hit", "hit",
                "com.target.Owner#hit", "com.target.Owner"));
        for (int i = 0; i < 20; i++) {
            artifacts.add(ResolveSymbolTestFixtures.javaMethod("java.method:noise" + i + "#hit", "hit",
                    "noise" + i + "#hit", "noise" + i));
        }
        RetrievalService service =
                io.effective.retrieval.core.runtime.service.ResolveTestSeams.withCandidateScanCap(
                        ResolveSymbolTestFixtures.service(projectRoot, artifacts), 5);
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Owner#hit", null, 10));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.method:com.target.Owner#hit");
    }

    @Test
    void containmentRejectsUnrelatedContainingType() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaMethod("java.method:com.a.A#m", "m", "com.a.A#m", "com.a.A")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("com.other.B#m", null, null));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
    }

    private static Artifact methodWithoutContaining(String id, String name, String qn) {
        Evidence evidence = new Evidence("f", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, qn, "summary", name, "src/F.java:L1",
                Map.of(), "f", "gen-resolve-1", List.of(evidence));
    }
}
