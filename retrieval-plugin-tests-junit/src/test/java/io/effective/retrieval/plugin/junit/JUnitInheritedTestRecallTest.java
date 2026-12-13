package io.effective.retrieval.plugin.junit;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 259 lane (a) — base-class / inherited / JUnit3 JUnit test recall. The artifact extractor
 * recognizes a test class that inherits {@code @Test} from a base class (in another file) or that is a
 * JUnit3 {@code TestCase} subclass with {@code testXxx()} methods, minting {@code test.junit.method}
 * artifacts attributed to the SUBCLASS so the existing {@code tests} link path lights up. Negative
 * controls guard against over-linking non-test subclasses (TQ-004).
 */
class JUnitInheritedTestRecallTest {

    // T020 — FooTest extends AbstractBaseTest (in another file), inheriting an @Test method.
    @Test
    void inheritedAnnotatedTestMintsAttributedToSubclass(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/AbstractBaseTest.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "abstract class AbstractBaseTest {\n"
                        + "    @Test void runsSharedAssertions() {}\n"
                        + "}\n");
        write(project, "src/test/java/com/acme/FooTest.java",
                "package com.acme;\n"
                        + "class FooTest extends AbstractBaseTest {\n"
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        // The inherited test method is attributed to the SUBCLASS FooTest (read-model-traversable source).
        assertThat(artifacts).extracting(Artifact::id)
                .contains("test.junit.method:com.acme.FooTest#runsSharedAssertions");
        Artifact inherited = artifacts.stream()
                .filter(a -> a.id().equals("test.junit.method:com.acme.FooTest#runsSharedAssertions"))
                .findFirst().orElseThrow();
        assertThat(inherited.kind()).isEqualTo("test.junit.method");
        assertThat(inherited.fields()).containsEntry("testClass", "com.acme.FooTest");
        assertThat(inherited.evidence()).singleElement().satisfies(e -> {
            assertThat(e.producer()).isEqualTo("tests-junit");
            assertThat(e.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
    }

    // T021 — JUnit3 BarTest extends TestCase with testBar(), no @Test.
    @Test
    void junit3TestCaseSubclassWithTestMethodIsRecognized(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/BarTest.java",
                "package com.acme;\n"
                        + "import junit.framework.TestCase;\n"
                        + "public class BarTest extends TestCase {\n"
                        + "    public void testBar() {}\n"
                        + "    public void helper() {}\n"
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("test.junit.method:com.acme.BarTest#testBar");
        assertThat(artifacts.get(0).fields()).containsEntry("testClass", "com.acme.BarTest");
        assertThat(artifacts.get(0).evidence().get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    // T022 — Helper extends AbstractBaseTest but has NO local/inherited test methods → zero links.
    @Test
    void subclassOfTestBaseWithNoTestMethodsMintsNothing(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/AbstractBaseTest.java",
                "package com.acme;\n"
                        + "abstract class AbstractBaseTest {\n"
                        + "    protected void setUpFixture() {}\n"
                        + "}\n");
        write(project, "src/test/java/com/acme/Helper.java",
                "package com.acme;\n"
                        + "class Helper extends AbstractBaseTest {\n"
                        + "    void doWork() {}\n"
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).isEmpty();
    }

    // T023 — production *TestCase in src/main with no test methods → not recognized.
    @Test
    void productionTestCaseNamedClassInMainWithoutTestMethodsIsNotRecognized(@TempDir Path project)
            throws IOException {
        write(project, "src/main/java/com/acme/SomethingTestCase.java",
                "package com.acme;\n"
                        + "public class SomethingTestCase {\n"
                        + "    public void process() {}\n"
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        // src/main is not a test source root; nothing recognized.
        assertThat(artifacts).isEmpty();
    }

    // T024 — multi-hop A extends B extends MatchingTestCase → recognized (transitive JUnit3).
    @Test
    void multiHopExtendsChainToTestCaseIsRecognized(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/MatchingTestCase.java",
                "package com.acme;\n"
                        + "import junit.framework.TestCase;\n"
                        + "public abstract class MatchingTestCase extends TestCase {\n"
                        + "}\n");
        write(project, "src/test/java/com/acme/MidTest.java",
                "package com.acme;\n"
                        + "public abstract class MidTest extends MatchingTestCase {\n"
                        + "    public void testFromMid() {}\n"
                        + "}\n");
        write(project, "src/test/java/com/acme/LeafTest.java",
                "package com.acme;\n"
                        + "public class LeafTest extends MidTest {\n"
                        + "    public void testLeaf() {}\n"
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        // Leaf gets its own testLeaf AND the inherited testFromMid; Mid is abstract but still a recognized
        // test class (it has its own testFromMid).
        assertThat(artifacts).extracting(Artifact::id)
                .contains("test.junit.method:com.acme.LeafTest#testLeaf",
                        "test.junit.method:com.acme.LeafTest#testFromMid",
                        "test.junit.method:com.acme.MidTest#testFromMid");
    }

    // T024 (second half) — unresolved ancestor must not cause a false positive.
    @Test
    void unresolvedAncestorDoesNotMintFalsePositive(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/MysteryTest.java",
                "package com.acme;\n"
                        // base class NOT in the project, NOT a recognized test base suffix
                        + "public class MysteryTest extends com.external.UnknownBase {\n"
                        + "    void doSomething() {}\n" // not a JUnit3 testXxx, no @Test
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).isEmpty();
    }

    // T028 — recall signal emitted when shapes detected but not fully linkable (unresolved ancestor of a
    // test-suffixed class).
    @Test
    void unresolvableTestShapeEmitsRecallIncompleteSignal(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/GadgetTest.java",
                "package com.acme;\n"
                        // base class is a test-base suffix but not resolvable in the project
                        + "public class GadgetTest extends com.external.AbstractIntegrationTests {\n"
                        + "    void shouldDoThing() {}\n"
                        + "}\n");
        ExtractionContext context = context(project);

        new JUnitTestArtifactExtractor().extract(project, context);

        assertThat(context.diagnostics()).anySatisfy(d ->
                assertThat(d.code()).isEqualTo("tests.recall_incomplete"));
    }

    // T025 PARITY — a @Test-direct class is byte-identical to the pre-feature path (no extra artifacts, no
    // changed fields). The classic direct-@Test class produces exactly its own methods.
    @Test
    void directAtTestClassIsByteIdenticalParity(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/orders/OrderServiceTest.java",
                "package com.acme.orders;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "class OrderServiceTest {\n"
                        + "    @Test void loadsOrder() {}\n"
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("test.junit.method:com.acme.orders.OrderServiceTest#loadsOrder");
        Artifact a = artifacts.get(0);
        // EXACT confidence preserved for the direct @Test path (HEURISTIC is only for inherited/JUnit3).
        assertThat(a.evidence().get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(a.evidence().get(0).lineStart()).isEqualTo(4);
        assertThat(a.searchableText())
                .isEqualTo("loadsOrder com.acme.orders.OrderServiceTest#loadsOrder");
    }

    // JUnit3 testXxx with a 0-arg non-public method is NOT a JUnit3 test (the convention requires public).
    @Test
    void nonPublicTestMethodInJunit3SubclassIsNotRecognized(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/PrivBarTest.java",
                "package com.acme;\n"
                        + "import junit.framework.TestCase;\n"
                        + "public class PrivBarTest extends TestCase {\n"
                        + "    void testHidden() {}\n" // package-private → not a JUnit3 test
                        + "    public void testShown() {}\n"
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("test.junit.method:com.acme.PrivBarTest#testShown");
    }

    // A base class that is ALSO a recognized test class gets its OWN inherited methods minted (abstract base
    // with @Test minted under the base too, when the base name matches the suffix).
    @Test
    void abstractBaseWithTestSuffixGetsItsOwnMethodMinted(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/AbstractFlowTest.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "abstract class AbstractFlowTest {\n"
                        + "    @Test void runsFlow() {}\n"
                        + "}\n");
        write(project, "src/test/java/com/acme/ConcreteFlowTest.java",
                "package com.acme;\n"
                        + "class ConcreteFlowTest extends AbstractFlowTest {\n"
                        + "    @org.junit.jupiter.api.Test void runsConcrete() {}\n"
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        // The base (its name matches Test suffix) mints its own runsFlow (direct @Test path), and the
        // concrete subclass mints BOTH runsConcrete (direct) and the inherited runsFlow (recall).
        assertThat(artifacts).extracting(Artifact::id).contains(
                "test.junit.method:com.acme.AbstractFlowTest#runsFlow",
                "test.junit.method:com.acme.ConcreteFlowTest#runsConcrete",
                "test.junit.method:com.acme.ConcreteFlowTest#runsFlow");
    }

    // The recall signal fires AT MOST once even with several unresolvable test-shaped classes (bounded noise).
    @Test
    void recallSignalEmittedAtMostOnce(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/AlphaTest.java",
                "package com.acme;\npublic class AlphaTest extends com.external.AbstractAlphaTests {}\n");
        write(project, "src/test/java/com/acme/BetaTest.java",
                "package com.acme;\npublic class BetaTest extends com.external.AbstractBetaTests {}\n");
        ExtractionContext context = context(project);

        new JUnitTestArtifactExtractor().extract(project, context);

        long signals = context.diagnostics().stream()
                .filter(d -> "tests.recall_incomplete".equals(d.code())).count();
        assertThat(signals).isEqualTo(1);
    }

    // Two test classes in ONE file: both are independently recognized.
    @Test
    void multipleTopLevelTestClassesInOneFileAreEachRecognized(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/AbstractPairTest.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "abstract class AbstractPairTest { @Test void shared() {} }\n");
        write(project, "src/test/java/com/acme/Pair.java",
                "package com.acme;\n"
                        + "class OneTest extends AbstractPairTest {}\n"
                        + "class TwoTest extends AbstractPairTest {}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id).contains(
                "test.junit.method:com.acme.OneTest#shared",
                "test.junit.method:com.acme.TwoTest#shared");
    }

    // A non-test-suffixed subclass of a recognized base is NOT minted (the name gate gates the SUBCLASS).
    @Test
    void nonTestSuffixedSubclassOfRecognizedBaseIsNotMinted(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/AbstractBaseTest.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "abstract class AbstractBaseTest {\n  @Test void shared() {}\n}\n");
        // "Helper" does NOT end with a test suffix → the recall pass never considers it as a subject.
        write(project, "src/test/java/com/acme/Helper.java",
                "package com.acme;\nclass Helper extends AbstractBaseTest {}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id)
                .doesNotContain("test.junit.method:com.acme.Helper#shared");
    }

    // A deeply nested package test class is recognized (FQN handling).
    @Test
    void deeplyNestedPackageInheritedTestIsRecognized(@TempDir Path project) throws IOException {
        write(project, "src/test/java/a/b/c/d/AbstractDeepTest.java",
                "package a.b.c.d;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "abstract class AbstractDeepTest {\n  @Test void deep() {}\n}\n");
        write(project, "src/test/java/a/b/c/d/DeepLeafTest.java",
                "package a.b.c.d;\nclass DeepLeafTest extends AbstractDeepTest {}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id)
                .contains("test.junit.method:a.b.c.d.DeepLeafTest#deep");
    }

    // The recall signal carries the offending class + path details and is INFO severity.
    @Test
    void recallSignalCarriesClassAndPathDetails(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/GadgetTest.java",
                "package com.acme;\n"
                        + "public class GadgetTest extends com.external.AbstractIntegrationTests {}\n");
        ExtractionContext context = context(project);

        new JUnitTestArtifactExtractor().extract(project, context);

        assertThat(context.diagnostics()).filteredOn(d -> "tests.recall_incomplete".equals(d.code()))
                .singleElement().satisfies(d -> {
                    assertThat(d.severity().name()).isEqualTo("INFO");
                    assertThat(d.producer()).isEqualTo("tests-junit");
                    assertThat(d.details()).containsEntry("class", "com.acme.GadgetTest");
                    assertThat(d.details()).containsKey("path");
                    assertThat(d.recommendedAction()).isNotBlank();
                });
    }

    // A JUnit3 subclass that ALSO has a java.method sibling still mints its test.junit.method (recall path is
    // additive and does not require a sibling).
    @Test
    void junit3SubclassWithMultipleTestMethodsMintsAll(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/MultiTest.java",
                "package com.acme;\n"
                        + "import junit.framework.TestCase;\n"
                        + "public class MultiTest extends TestCase {\n"
                        + "  public void testOne() {}\n"
                        + "  public void testTwo() {}\n"
                        + "  public void notATest() {}\n"
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id).containsExactlyInAnyOrder(
                "test.junit.method:com.acme.MultiTest#testOne",
                "test.junit.method:com.acme.MultiTest#testTwo");
    }

    // A subclass that OVERRIDES an inherited @Test method (same name) gets exactly ONE artifact (direct path
    // wins; no duplicate from the recall pass).
    @Test
    void overriddenInheritedMethodIsNotDoubleMinted(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/AbstractBaseTest.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "abstract class AbstractBaseTest {\n  @Test void shared() {}\n}\n");
        write(project, "src/test/java/com/acme/OverrideTest.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "class OverrideTest extends AbstractBaseTest {\n  @Test void shared() {}\n}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        long overrideShared = artifacts.stream()
                .filter(a -> a.id().equals("test.junit.method:com.acme.OverrideTest#shared")).count();
        assertThat(overrideShared).isEqualTo(1);
        // and the direct-path artifact keeps EXACT confidence (its own @Test), not the recall HEURISTIC.
        Artifact a = artifacts.stream()
                .filter(x -> x.id().equals("test.junit.method:com.acme.OverrideTest#shared"))
                .findFirst().orElseThrow();
        assertThat(a.evidence().get(0).confidence()).isEqualTo(Confidence.EXACT);
    }

    // End-to-end through the EXISTING tests-link extractor: the inherited recall artifact yields a tests link
    // to the production class (lane (a) is read-model reachable).
    @Test
    void inheritedRecallArtifactLinksToProductionClass(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/AbstractBaseTest.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "abstract class AbstractBaseTest {\n  @Test void shouldWork() {}\n}\n");
        write(project, "src/test/java/com/acme/PaymentServiceTest.java",
                "package com.acme;\nclass PaymentServiceTest extends AbstractBaseTest {}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));
        // Provide the production class artifact the link extractor resolves against.
        List<Artifact> all = new java.util.ArrayList<>(artifacts);
        all.add(new Artifact("java.class:com.acme.PaymentService", "java.class", "root",
                "PaymentService", "com.acme.PaymentService", "s", "PaymentService", "P.java",
                Map.of(), "java-source", "artifacts-1",
                List.of(new io.effective.retrieval.core.api.model.Evidence("java-source", "P.java", 1, 1,
                        "PaymentService", "class", Confidence.EXACT))));
        io.effective.retrieval.core.api.model.LinkExtractionScope scope =
                io.effective.retrieval.core.api.model.LinkExtractionScope.PROJECT_WIDE;
        io.effective.retrieval.core.api.plugin.LinkContext linkContext =
                new io.effective.retrieval.core.api.plugin.LinkContext(
                        new ProjectProfile("t", project, List.of(), List.of(), Map.of(), List.of(),
                                Map.of(), "t"),
                        q -> {
                            throw new AssertionError("no lookup");
                        }, all, scope);

        List<io.effective.retrieval.core.api.model.Link> links =
                new JUnitTestsLinkExtractor().extract(linkContext);

        assertThat(links).anySatisfy(l -> {
            assertThat(l.type()).isEqualTo("tests");
            assertThat(l.sourceId())
                    .isEqualTo("test.junit.method:com.acme.PaymentServiceTest#shouldWork");
            assertThat(l.targetId()).isEqualTo("java.class:com.acme.PaymentService");
        });
    }

    // The inherited-method evidence path points at the DECLARING class's file (where the method lives), while
    // the artifact's sourceLocation stays the subclass file.
    @Test
    void inheritedMethodEvidencePointsAtDeclaringClassButSourceLocationIsSubclass(@TempDir Path project)
            throws IOException {
        write(project, "src/test/java/com/acme/AbstractBaseTest.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "abstract class AbstractBaseTest {\n  @Test void runsShared() {}\n}\n");
        write(project, "src/test/java/com/acme/FooTest.java",
                "package com.acme;\nclass FooTest extends AbstractBaseTest {}\n");

        Artifact inherited = new JUnitTestArtifactExtractor().extract(project, context(project)).stream()
                .filter(a -> a.id().equals("test.junit.method:com.acme.FooTest#runsShared"))
                .findFirst().orElseThrow();

        assertThat(inherited.sourceLocation())
                .isEqualTo("src/test/java/com/acme/FooTest.java");
        assertThat(inherited.evidence().get(0).sourcePath())
                .isEqualTo("src/test/java/com/acme/AbstractBaseTest.java");
        assertThat(inherited.evidence().get(0).lineStart()).isEqualTo(4); // the @Test method line in the base
    }

    // A configured testBaseSuffixes set drives recognition end-to-end through the extractor.
    @Test
    void configuredTestBaseSuffixDrivesRecognition(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/AbstractFooSpec.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "abstract class AbstractFooSpec {\n  @Test void behaves() {}\n}\n");
        write(project, "src/test/java/com/acme/PaymentSpec.java",
                "package com.acme;\nclass PaymentSpec extends AbstractFooSpec {}\n");
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("tests-junit", Map.of("testBaseSuffixes", List.of("Spec"))), List.of(), Map.of(),
                "test");
        ExtractionContext context = new ExtractionContext(profile, query -> {
            throw new AssertionError("lookup not expected");
        });

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id)
                .contains("test.junit.method:com.acme.PaymentSpec#behaves");
    }

    // An extremely deep extends chain terminates (depth cap) without error and without false positives.
    @Test
    void deepChainTerminatesWithoutError(@TempDir Path project) throws IOException {
        // 40 links A0 extends A1 ... extends A39 (no test methods anywhere) — exceeds MAX_DEPTH (32).
        for (int i = 0; i < 40; i++) {
            String parent = i < 39 ? " extends A" + (i + 1) : "";
            write(project, "src/test/java/com/acme/A" + i + ".java",
                    "package com.acme;\nclass A" + i + parent + " {}\n");
        }
        // A test-suffixed leaf at the bottom of a long non-test chain.
        write(project, "src/test/java/com/acme/DeepTest.java",
                "package com.acme;\nclass DeepTest extends A0 {}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        // No test methods in the whole chain → nothing minted, no exception.
        assertThat(artifacts).isEmpty();
    }

    private static ExtractionContext context(Path project) {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new ExtractionContext(profile, lookup);
    }

    private static void write(Path project, String relative, String content) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
