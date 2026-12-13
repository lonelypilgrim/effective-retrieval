package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 067 — the {@code tests} link: convention-resolved test→production-method, exactly-one-match
 * rule, unresolved/ambiguous diagnostics, containingType-based (nested-class-robust) resolution, and
 * NO hardcoded/speculative target (the prototype stub's bug).
 */
class JUnitTestsLinkExtractorTest {

    @Test
    void linksTestMethodsToUniqueProductionMethodByConvention() {
        Artifact production = javaMethod("com.acme.Foo", "bar");
        LinkContext context = context(List.of(production,
                testMethod("com.acme.FooTest", "bar"),        // bar → bar
                testMethod("com.acme.FooTest", "testBar")));   // testBar → bar

        List<Link> links = new JUnitTestsLinkExtractor().extract(context);

        assertThat(links).hasSize(2);
        assertThat(links).allSatisfy(link -> {
            assertThat(link.type()).isEqualTo("tests");
            assertThat(link.targetId()).isEqualTo(production.id());
            assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(link.producer()).isEqualTo("tests-junit");
            assertThat(link.evidence()).isNotEmpty();
        });
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void exactMethodMatchEmitsExactlyOneExactLinkAndNoClassLinkOrDiagnostic() {
        Artifact method = javaMethod("com.acme.WidgetService", "save");
        Artifact clazz = javaClass("com.acme.WidgetService");
        LinkContext context = context(List.of(method, clazz,
                testMethod("com.acme.WidgetServiceTest", "testSave"))); // testSave → save

        List<Link> links = new JUnitTestsLinkExtractor().extract(context);

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("tests");
            assertThat(link.targetId()).isEqualTo(method.id());
            assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(link.producer()).isEqualTo("tests-junit");
            assertThat(link.evidence()).isNotEmpty();
        });
        // exact precedence / no double-link: the class artifact is present but NOT linked.
        assertThat(links).extracting(Link::targetId).doesNotContain(clazz.id());
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void emitsUnresolvedDiagnosticAndNoLinkWhenNoProductionMatch() {
        LinkContext context = context(List.of(testMethod("com.acme.FooTest", "bar")));

        assertThat(new JUnitTestsLinkExtractor().extract(context)).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("tests.production_target_unresolved");
            assertThat(diagnostic.producer()).isEqualTo("tests-junit");
        });
    }

    @Test
    void emitsUnresolvedDiagnosticAndNoLinkWhenAmbiguous() {
        LinkContext context = context(List.of(
                javaMethod("com.a.Foo", "bar"),
                javaMethod("com.b.Foo", "bar"), // same simple name + method in two packages → ambiguous
                // a matching java.class is ALSO present to prove the ambiguous METHOD is not papered
                // over with a class-level downgrade.
                javaClass("com.a.Foo"),
                testMethod("com.a.FooTest", "bar")));

        assertThat(new JUnitTestsLinkExtractor().extract(context)).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("tests.production_target_unresolved");
            assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO);
            assertThat(diagnostic.producer()).isEqualTo("tests-junit");
            // the candidate count of the ambiguous overload is recorded (2 matching methods).
            assertThat(diagnostic.details()).containsEntry("candidates", 2);
        });
    }

    @Test
    void emitsNoLinkAndNoDiagnosticForNonTestNamedClass() {
        LinkContext context = context(List.of(
                javaMethod("com.acme.Foo", "bar"),
                testMethod("com.acme.Helper", "bar"))); // "Helper" matches no test-naming variant

        assertThat(new JUnitTestsLinkExtractor().extract(context)).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void resolvesEnclosingClassFromContainingTypeForNestedRobustness() {
        // containingType carries the real (nested) FQN; simple name must be derived from it.
        Artifact nested = javaMethod("com.acme.Outer$Foo", "bar");
        LinkContext context = context(List.of(nested, testMethod("com.acme.FooTest", "bar")));

        assertThat(new JUnitTestsLinkExtractor().extract(context)).singleElement()
                .satisfies(link -> assertThat(link.targetId()).isEqualTo(nested.id()));
    }

    // T005(a) — BDD method name maps to no production method, but the test class resolves to a unique
    // production java.class → exactly one HEURISTIC class-level link, no unresolved diagnostic.
    @Test
    void bddTestLinksToProductionClassWithHeuristicWhenNoMethodMatches() {
        Artifact clazz = javaClass("org.openmrs.api.PatientService");
        // a non-matching method (different name) so the method index yields 0 for "create".
        Artifact decoy = javaMethod("org.openmrs.api.PatientService", "save");
        LinkContext context = context(List.of(clazz, decoy,
                testMethod("org.openmrs.api.PatientServiceTest", "shouldCreatePatient")));

        List<Link> links = new JUnitTestsLinkExtractor().extract(context);

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("tests");
            assertThat(link.targetId()).isEqualTo("java.class:org.openmrs.api.PatientService");
            assertThat(link.targetId()).isEqualTo(clazz.id());
            assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
            assertThat(link.producer()).isEqualTo("tests-junit");
            assertThat(link.reason()).containsIgnoringCase("class");
            assertThat(link.evidence()).isNotEmpty();
        });
        assertThat(context.diagnostics()).isEmpty();
    }

    // T005(b) — resolves to neither a unique method nor a class → no link + exactly one unresolved.
    @Test
    void emitsUnresolvedWhenNeitherMethodNorClassMatches() {
        LinkContext context = context(List.of(
                testMethod("org.openmrs.api.PatientServiceTest", "shouldCreatePatient")));

        assertThat(new JUnitTestsLinkExtractor().extract(context)).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("tests.production_target_unresolved");
            assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO);
        });
    }

    // T005(c) — a class matching no test-naming variant → no link, no diagnostic.
    @Test
    void nonTestNamedClassIsSkippedEvenWhenAClassWouldMatch() {
        LinkContext context = context(List.of(
                javaClass("com.acme.RandomHelper"),
                testMethod("com.acme.RandomHelper", "bar"))); // "RandomHelper" is no *Test/*IT variant

        assertThat(new JUnitTestsLinkExtractor().extract(context)).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    // T005(d) — 0 method matches but TWO java.class artifacts share the resolved simple name → no link +
    // exactly one unresolved (an ambiguous class target is unresolvable, NOT a guess).
    @Test
    void emitsUnresolvedAndNoLinkWhenClassFallbackIsAmbiguous() {
        LinkContext context = context(List.of(
                javaClass("com.a.PatientService"),
                javaClass("com.b.PatientService"), // same simple name in two packages → ambiguous
                testMethod("com.a.PatientServiceTest", "shouldCreatePatient")));

        assertThat(new JUnitTestsLinkExtractor().extract(context)).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("tests.production_target_unresolved");
            assertThat(diagnostic.details()).containsEntry("candidates", 2);
        });
    }

    // T005(e) — determinism: two extract() runs on the same artifact list return equal, same-order links.
    @Test
    void extractIsDeterministicAcrossRunsForTheSameArtifactSet() {
        List<Artifact> artifacts = List.of(
                javaMethod("com.acme.WidgetService", "save"),
                javaClass("org.openmrs.api.PatientService"),
                javaClass("com.acme.OrderService"),
                testMethod("com.acme.WidgetServiceTest", "testSave"),        // EXACT method
                testMethod("org.openmrs.api.PatientServiceTest", "shouldCreatePatient"), // HEURISTIC class
                testMethod("com.acme.OrderServiceTest", "shouldPlaceOrder"));            // HEURISTIC class

        List<Link> first = new JUnitTestsLinkExtractor().extract(context(artifacts));
        List<Link> second = new JUnitTestsLinkExtractor().extract(context(artifacts));

        assertThat(first).hasSize(3);
        assertThat(second).isEqualTo(first); // equal, same order
        assertThat(first).extracting(Link::confidence)
                .containsExactlyInAnyOrder(Confidence.EXACT, Confidence.HEURISTIC, Confidence.HEURISTIC);
    }

    // T005(f) — the HEURISTIC class link carries the TEST'S OWN first Evidence (no synthetic evidence).
    @Test
    void heuristicClassLinkCarriesTheTestsOwnFirstEvidence() {
        Artifact clazz = javaClass("org.openmrs.api.PatientService");
        Artifact test = testMethod("org.openmrs.api.PatientServiceTest", "shouldCreatePatient");
        LinkContext context = context(List.of(clazz, test));

        assertThat(new JUnitTestsLinkExtractor().extract(context)).singleElement().satisfies(link -> {
            assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
            assertThat(link.targetId()).isEqualTo(clazz.id());
            // the link's evidence is the test's OWN first Evidence, not a fabricated one.
            assertThat(link.evidence()).containsExactly(test.evidence().get(0));
        });
    }

    private static Artifact javaMethod(String containingTypeFqn, String method) {
        Evidence evidence = new Evidence("java-source", "Foo.java", 1, 1, method, "method", Confidence.EXACT);
        return new Artifact(ArtifactIds.javaMethod(containingTypeFqn, method, List.of()), "java.method", "root",
                method, containingTypeFqn + "#" + method + "()", "summary", method, "Foo.java",
                Map.of("containingType", containingTypeFqn), "java-source", "artifacts-1", List.of(evidence));
    }

    private static Artifact javaClass(String fqn) {
        Evidence evidence = new Evidence("java-source", "Foo.java", 1, 1, simpleName(fqn), "class", Confidence.EXACT);
        return new Artifact(ArtifactIds.javaClass(fqn), "java.class", "root",
                simpleName(fqn), fqn, "summary", simpleName(fqn), "Foo.java",
                Map.of(), "java-source", "artifacts-1", List.of(evidence));
    }

    private static String simpleName(String fqn) {
        int boundary = Math.max(fqn.lastIndexOf('.'), fqn.lastIndexOf('$'));
        return boundary < 0 ? fqn : fqn.substring(boundary + 1);
    }

    private static Artifact testMethod(String testFqn, String method) {
        Evidence evidence = new Evidence("tests-junit", "FooTest.java", 3, 3, method, "test", Confidence.EXACT);
        return new Artifact(ArtifactIds.junitMethod(testFqn, method), "test.junit.method", "root",
                method, testFqn + "#" + method, "summary", method, "FooTest.java",
                Map.of("testClass", testFqn), "tests-junit", "artifacts-1", List.of(evidence));
    }

    private static LinkContext context(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }
}
