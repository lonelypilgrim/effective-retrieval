package io.effective.retrieval.plugin.junit;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Feature 118 — the {@code same_method_as} sibling link extractor (T002–T004). */
class JUnitSiblingLinkExtractorTest {

    // ===== T002: unique sibling → one EXACT link with evidence and the expected id shape =====

    @Test
    void uniqueSiblingYieldsOneExactLink() {
        Artifact sibling = javaMethod("com.acme.FooTest", "shouldDoThing", List.of());
        Artifact test = testMethod("com.acme.FooTest", "shouldDoThing");
        LinkContext context = context(List.of(sibling, test));

        List<Link> links = new JUnitSiblingLinkExtractor().extract(context);

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("same_method_as");
            assertThat(link.sourceId()).isEqualTo(test.id());
            assertThat(link.targetId()).isEqualTo(sibling.id());
            assertThat(link.id()).isEqualTo(test.id() + ":same_method_as:" + sibling.id());
            assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(link.producer()).isEqualTo("tests-junit");
            assertThat(link.evidence()).isNotEmpty();
        });
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void doesNotConfuseTheNamingTargetWithTheSibling() {
        // production method with the SAME name in a DIFFERENT class must NOT be matched as the sibling.
        Artifact production = javaMethod("com.acme.Foo", "shouldDoThing", List.of());
        Artifact sibling = javaMethod("com.acme.FooTest", "shouldDoThing", List.of());
        Artifact test = testMethod("com.acme.FooTest", "shouldDoThing");
        LinkContext context = context(List.of(production, sibling, test));

        List<Link> links = new JUnitSiblingLinkExtractor().extract(context);

        assertThat(links).singleElement()
                .satisfies(link -> assertThat(link.targetId()).isEqualTo(sibling.id()));
    }

    // ===== T003: ambiguity / missing diagnostics + budget registration =====

    @Test
    void overloadedSiblingIsAmbiguousNoLinkPlusDiagnosticWithCandidateCount() {
        Artifact a = javaMethod("com.acme.FooTest", "shouldDoThing", List.of("java.lang.String"));
        Artifact b = javaMethod("com.acme.FooTest", "shouldDoThing", List.of("int"));
        Artifact test = testMethod("com.acme.FooTest", "shouldDoThing");
        LinkContext context = context(List.of(a, b, test));

        List<Link> links = new JUnitSiblingLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("junit.ambiguous_sibling");
            assertThat(d.details()).containsEntry("candidates", 2);
            assertThat(d.details()).containsEntry("test", test.id());
        });
    }

    @Test
    void missingSiblingEmitsMissingDiagnosticAndNoLink() {
        Artifact test = testMethod("com.acme.FooTest", "shouldDoThing"); // no java.method sibling indexed
        LinkContext context = context(List.of(test));

        List<Link> links = new JUnitSiblingLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("junit.missing_sibling");
            assertThat(d.details()).containsEntry("test", test.id());
        });
    }

    @Test
    void missingSiblingDiagnosticsAreBudgetSampledAtTwentyFive() {
        // 30 tests with no siblings → at most 25 sampled diagnostics (the extractor registers its own budget).
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            artifacts.add(testMethod("com.acme.FooTest" + i, "shouldDoThing"));
        }
        LinkContext context = context(artifacts);

        new JUnitSiblingLinkExtractor().extract(context);

        assertThat(context.diagnostics()).hasSize(25);
        assertThat(context.diagnostics()).allSatisfy(d ->
                assertThat(d.code()).isEqualTo("junit.missing_sibling"));
    }

    // ===== T004: parameterized resolves when unique; determinism; non-test inputs =====

    @Test
    void parameterizedSiblingWithParameterListResolvesWhenUnique() {
        // the sibling java.method has a parameter list; the join is by class+name, not by reconstructing ().
        Artifact sibling = javaMethod("com.acme.FooTest", "shouldDoThing", List.of("java.lang.String"));
        Artifact test = testMethod("com.acme.FooTest", "shouldDoThing");
        LinkContext context = context(List.of(sibling, test));

        List<Link> links = new JUnitSiblingLinkExtractor().extract(context);

        assertThat(links).singleElement()
                .satisfies(link -> assertThat(link.targetId()).isEqualTo(sibling.id()));
    }

    @Test
    void linksAreSortedByIdAndInsertionOrderIndependent() {
        Artifact s1 = javaMethod("com.acme.ATest", "shouldA", List.of());
        Artifact t1 = testMethod("com.acme.ATest", "shouldA");
        Artifact s2 = javaMethod("com.acme.BTest", "shouldB", List.of());
        Artifact t2 = testMethod("com.acme.BTest", "shouldB");
        List<Artifact> forward = List.of(s1, t1, s2, t2);
        List<Artifact> shuffled = new ArrayList<>(forward);
        Collections.shuffle(shuffled, new java.util.Random(42));

        List<Link> a = new JUnitSiblingLinkExtractor().extract(context(forward));
        List<Link> b = new JUnitSiblingLinkExtractor().extract(context(shuffled));

        assertThat(a).extracting(Link::id).isSorted();
        assertThat(a).extracting(Link::id).isEqualTo(b.stream().map(Link::id).toList());
    }

    @Test
    void noTestArtifactsProducesNoLinksAndNoDiagnostics() {
        LinkContext context = context(List.of(javaMethod("com.acme.Foo", "bar", List.of())));

        List<Link> links = new JUnitSiblingLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    // ===== helpers (mirror JUnitTestsLinkExtractorTest) =====

    private static LinkContext context(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    private static Artifact javaMethod(String containingTypeFqn, String method, List<String> params) {
        Evidence evidence = new Evidence("java-source", "Foo.java", 1, 1, method, "method", Confidence.EXACT);
        String sig = "(" + String.join(",", params) + ")";
        return new Artifact(ArtifactIds.javaMethod(containingTypeFqn, method, params), "java.method", "root",
                method, containingTypeFqn + "#" + method + sig, "summary", method, "Foo.java",
                Map.of("containingType", containingTypeFqn), "java-source", "artifacts-1", List.of(evidence));
    }

    private static Artifact testMethod(String testFqn, String method) {
        Evidence evidence = new Evidence("tests-junit", "FooTest.java", 3, 3, method, "test", Confidence.EXACT);
        return new Artifact(ArtifactIds.junitMethod(testFqn, method), "test.junit.method", "root",
                method, testFqn + "#" + method, "summary", method, "FooTest.java",
                Map.of("testClass", testFqn), "tests-junit", "artifacts-1", List.of(evidence));
    }
}
