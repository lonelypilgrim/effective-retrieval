package io.effective.retrieval.plugin.ofbiz.testdef;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 259 lane (b) — the {@code tests} link from a testdef suite source to the production class under
 * test: naming resolution, external-class diagnostic, ambiguous-target diagnostic, the recall signal, and
 * the read-model topology (the edge originates from a {@code test.junit.method} source the read model
 * traverses).
 */
class OfbizTestdefLinkExtractorTest {

    // T040 (link half) / T041 (topology) — DelegatorUnitTests suite → tests link to Delegator (java.class).
    @Test
    void suiteSourceLinksToProductionClassByNamingConvention() {
        Artifact production = javaClass("org.apache.ofbiz.entity.Delegator");
        Artifact suiteSource = testdefSource("org.apache.ofbiz.entity.DelegatorUnitTests");
        LinkContext context = context(List.of(production, suiteSource,
                javaClass("org.apache.ofbiz.entity.DelegatorUnitTests")));

        List<Link> links = new OfbizTestdefLinkExtractor().extract(context);

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("tests");
            assertThat(link.sourceId()).isEqualTo(suiteSource.id());
            assertThat(link.targetId()).isEqualTo(production.id());
            assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
            assertThat(link.producer()).isEqualTo("ofbiz-testdef");
            // The source is a test.junit.method (read-model-traversable topology, mirrors lane a).
            assertThat(link.sourceId()).startsWith("test.junit.method:");
            assertThat(link.evidence()).isNotEmpty();
        });
        assertThat(context.diagnostics()).isEmpty();
    }

    // T045 — external class-name (suite class not indexed) → diagnostic, no dangling link.
    @Test
    void externalSuiteClassEmitsDiagnosticAndNoLink() {
        Artifact production = javaClass("com.x.Foo");
        // The suite class FooTests is NOT indexed (no java.class for it).
        Artifact suiteSource = testdefSource("com.external.FooTests");
        LinkContext context = context(List.of(production, suiteSource));

        List<Link> links = new OfbizTestdefLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).anySatisfy(d ->
                assertThat(d.code()).isEqualTo("ofbiz.testdef.external_class"));
        // T047a — the recall signal also fires so the core caveat can fire.
        assertThat(context.diagnostics()).anySatisfy(d ->
                assertThat(d.code()).isEqualTo("tests.recall_incomplete"));
    }

    // T046 — ambiguous production target → tests.production_target_unresolved + recall signal, no link.
    @Test
    void ambiguousProductionTargetEmitsUnresolvedAndNoLink() {
        Artifact suiteClass = javaClass("a.WidgetTests");
        Artifact suiteSource = testdefSource("a.WidgetTests");
        // Two production Widget classes in different packages → ambiguous simple-name match.
        LinkContext context = context(List.of(suiteClass, suiteSource,
                javaClass("a.Widget"), javaClass("b.Widget")));

        List<Link> links = new OfbizTestdefLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).anySatisfy(d ->
                assertThat(d.code()).isEqualTo("tests.production_target_unresolved"));
        assertThat(context.diagnostics()).anySatisfy(d ->
                assertThat(d.code()).isEqualTo("tests.recall_incomplete"));
    }

    // Inertness: no testdef source artifacts → emit nothing.
    @Test
    void noTestdefSourceProducesNoLinksOrDiagnostics() {
        LinkContext context = context(List.of(javaClass("com.x.Foo")));

        assertThat(new OfbizTestdefLinkExtractor().extract(context)).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    // T074 — a single (source, target) pair yields exactly ONE tests edge (no duplicate ids), even when the
    // artifact extractor deduped the synthetic source per class.
    @Test
    void oneTestsEdgePerSourceTargetPair() {
        Artifact production = javaClass("com.x.Foo");
        Artifact suiteSource = testdefSource("com.x.FooTests");
        LinkContext context = context(List.of(production, suiteSource, javaClass("com.x.FooTests")));

        List<Link> links = new OfbizTestdefLinkExtractor().extract(context);

        assertThat(links).hasSize(1);
        assertThat(links).extracting(Link::id).doesNotHaveDuplicates();
    }

    // Determinism: two runs over the same artifact set return equal, same-order links.
    @Test
    void extractIsDeterministicAcrossRuns() {
        List<Artifact> artifacts = List.of(
                javaClass("com.x.Foo"), javaClass("com.x.FooTests"), testdefSource("com.x.FooTests"),
                javaClass("com.x.Bar"), javaClass("com.x.BarTests"), testdefSource("com.x.BarTests"));

        List<Link> first = new OfbizTestdefLinkExtractor().extract(context(artifacts));
        List<Link> second = new OfbizTestdefLinkExtractor().extract(context(artifacts));

        assertThat(first).hasSize(2);
        assertThat(second).isEqualTo(first);
    }

    // A suite class that matches no naming variant → no link, no diagnostic (silent, like tests-junit).
    @Test
    void suiteClassNotMatchingNamingVariantIsSilentlySkipped() {
        Artifact suiteClass = javaClass("com.x.PlainName");
        Artifact suiteSource = testdefSource("com.x.PlainName");
        LinkContext context = context(List.of(suiteClass, suiteSource, javaClass("com.x.Other")));

        assertThat(new OfbizTestdefLinkExtractor().extract(context)).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    // Multiple distinct suites each resolve to their own production class.
    @Test
    void multipleDistinctSuitesEachLinkToTheirTarget() {
        List<Artifact> artifacts = List.of(
                javaClass("a.Foo"), javaClass("a.FooTests"), testdefSource("a.FooTests"),
                javaClass("b.Bar"), javaClass("b.BarTests"), testdefSource("b.BarTests"));

        List<Link> links = new OfbizTestdefLinkExtractor().extract(context(artifacts));

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::targetId)
                .containsExactlyInAnyOrder("java.class:a.Foo", "java.class:b.Bar");
    }

    // The suite class resolved by SIMPLE name (FQN not indexed but a unique simple-name java.class is) still
    // counts as an indexed suite class (not external) and links.
    @Test
    void suiteClassResolvedBySimpleNameIsNotTreatedAsExternal() {
        // The indexed suite class has a DIFFERENT package than the testdef-declared FQN, same simple name.
        Artifact suiteClassIndexed = javaClass("indexed.pkg.WidgetTests");
        Artifact suiteSource = testdefSource("declared.pkg.WidgetTests");
        Artifact production = javaClass("indexed.pkg.Widget");
        LinkContext context = context(List.of(suiteClassIndexed, suiteSource, production));

        List<Link> links = new OfbizTestdefLinkExtractor().extract(context);

        assertThat(links).singleElement().satisfies(l ->
                assertThat(l.targetId()).isEqualTo("java.class:indexed.pkg.Widget"));
        assertThat(context.diagnostics()).noneSatisfy(d ->
                assertThat(d.code()).isEqualTo("ofbiz.testdef.external_class"));
    }

    // The minted link carries the suite source's OWN first evidence and a stable id shape.
    @Test
    void linkCarriesSourceEvidenceAndStableId() {
        Artifact production = javaClass("com.x.Foo");
        Artifact suiteSource = testdefSource("com.x.FooTests");
        LinkContext context = context(List.of(production, suiteSource, javaClass("com.x.FooTests")));

        Link link = new OfbizTestdefLinkExtractor().extract(context).get(0);

        assertThat(link.id()).isEqualTo(suiteSource.id() + ":tests:" + production.id());
        assertThat(link.evidence()).containsExactly(suiteSource.evidence().get(0));
        assertThat(link.reason()).contains("production class");
    }

    // An external suite class with NO matching production candidate at all also emits the recall signal once.
    @Test
    void externalSuiteWithNoProductionStillSignalsRecall() {
        Artifact suiteSource = testdefSource("com.external.LonelyTests");
        LinkContext context = context(List.of(suiteSource));

        assertThat(new OfbizTestdefLinkExtractor().extract(context)).isEmpty();
        assertThat(context.diagnostics()).filteredOn(d -> "tests.recall_incomplete".equals(d.code()))
                .isNotEmpty();
    }

    private static Artifact testdefSource(String testClassFqn) {
        Evidence evidence = new Evidence("ofbiz-testdef", "testdef/x.xml", 4, 4,
                "<junit-test-suite class-name=\"" + testClassFqn + "\"/>", "suite", Confidence.HEURISTIC);
        return new Artifact(ArtifactIds.junitMethod(testClassFqn, "ofbizTestdefSuite"),
                "test.junit.method", "root", "ofbizTestdefSuite", testClassFqn + "#ofbizTestdefSuite",
                "summary", "ofbizTestdefSuite", "testdef/x.xml",
                Map.of("testClass", testClassFqn), "ofbiz-testdef", "artifacts-1", List.of(evidence));
    }

    private static Artifact javaClass(String fqn) {
        Evidence evidence = new Evidence("java-source", "Foo.java", 1, 1, simpleName(fqn), "class",
                Confidence.EXACT);
        return new Artifact(ArtifactIds.javaClass(fqn), "java.class", "root", simpleName(fqn), fqn,
                "summary", simpleName(fqn), "Foo.java", Map.of(), "java-source", "artifacts-1",
                List.of(evidence));
    }

    private static String simpleName(String fqn) {
        int boundary = Math.max(fqn.lastIndexOf('.'), fqn.lastIndexOf('$'));
        return boundary < 0 ? fqn : fqn.substring(boundary + 1);
    }

    private static LinkContext context(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        return new LinkContext(profile, query -> {
            throw new AssertionError("lookup not expected");
        }, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }
}
