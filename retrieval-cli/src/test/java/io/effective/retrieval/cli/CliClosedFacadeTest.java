package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest;
import io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest;
import io.effective.retrieval.core.runtime.cluster.ListClustersRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.fixcontext.Intent;
import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.core.runtime.index.ProjectRootGuard;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.smells.DetectSmellsRequest;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Feature 436: a closed facade cannot start service work, even through explicit-root overloads. */
class CliClosedFacadeTest {
    private static final String SUBJECT = CliLifecycleFixture.SUBJECT;
    private static final String TARGET = "java.method:example.Orders#normalize()";
    private static final RetrievalControls CONTROLS = RetrievalControls.defaults();
    private static final String STACK = "java.lang.IllegalStateException: failed\n"
            + "\tat example.Orders.submit(Orders.java:3)\n";
    private static final List<ReviewTarget> REVIEW_TARGETS =
            List.of(new ReviewTarget(SUBJECT, TargetKind.ARTIFACT_ID));

    // The only invocation inventory: explicit, valid arguments make overload coverage reviewable.
    // Reflection below checks completeness; it never manufactures arguments or invokes methods.
    private static final List<Operation> OPERATIONS = List.of(
            op("index(Path)", (f, p) -> f.index(p)),
            op("index(Path,boolean)", (f, p) -> f.index(p, true)),
            op("status()", (f, p) -> f.status()),
            op("switchProject(Path)", (f, p) -> f.switchProject(p)),
            op("search(String,String,String,RetrievalControls)",
                    (f, p) -> f.search("submit", "java.method", null, CONTROLS)),
            op("searchForAgent(String,String,String,RetrievalControls)",
                    (f, p) -> f.searchForAgent("submit", "java.method", null, CONTROLS)),
            op("searchForAgent(String,String,String,RetrievalControls,String)",
                    (f, p) -> f.searchForAgent("submit", "java.method", null, CONTROLS, null)),
            op("searchForAgent(String,String,String,RetrievalControls,String,boolean)",
                    (f, p) -> f.searchForAgent("submit", "java.method", null, CONTROLS, null, false)),
            op("searchForAgent(String,String,String,RetrievalControls,String,boolean,boolean,boolean)",
                    (f, p) -> f.searchForAgent("submit", "java.method", null, CONTROLS, null,
                            false, false, false)),
            op("get(String)", (f, p) -> f.get(SUBJECT)),
            op("describeStructure(StructureRequest)", (f, p) -> f.describeStructure(StructureRequest.of(SUBJECT))),
            op("clusterForArtifact(ClusterForArtifactRequest)",
                    (f, p) -> f.clusterForArtifact(ClusterForArtifactRequest.of(SUBJECT))),
            op("describeCluster(DescribeClusterRequest)",
                    (f, p) -> f.describeCluster(DescribeClusterRequest.of("cluster:orders"))),
            op("listClusters(ListClustersRequest)", (f, p) -> f.listClusters(ListClustersRequest.defaults())),
            op("getArchitecture()", (f, p) -> f.getArchitecture()),
            op("getArchitecture(Path)", (f, p) -> f.getArchitecture(p)),
            op("coveragePage(String,Path,CoveragePageRequest)", (f,p) -> f.coveragePage(SUBJECT, p,
                    io.effective.retrieval.mcp.tools.GetTestCoverageTool.request(null))),
            op("getTestCoverage(String)", (f, p) -> f.getTestCoverage(SUBJECT)),
            op("getTestCoverage(String,Path)", (f, p) -> f.getTestCoverage(SUBJECT, p)),
            op("assembleFixContext(String)", (f, p) -> f.assembleFixContext(SUBJECT)),
            op("assembleFixContext(String,Path)", (f, p) -> f.assembleFixContext(SUBJECT, p)),
            op("assembleFixContext(String,Integer,Intent)",
                    (f, p) -> f.assembleFixContext(SUBJECT, 4096, Intent.NEUTRAL)),
            op("assembleFixContext(String,Integer,Intent,Path)",
                    (f, p) -> f.assembleFixContext(SUBJECT, 4096, Intent.NEUTRAL, p)),
            op("risk(String)", (f, p) -> f.risk(SUBJECT)),
            op("risk(String,Path)", (f, p) -> f.risk(SUBJECT, p)),
            op("assembleRelatedContext(RelatedContextRequest)",
                    (f, p) -> f.assembleRelatedContext(RelatedContextRequest.of("submit"))),
            op("assembleRelatedContext(RelatedContextRequest,Path)",
                    (f, p) -> f.assembleRelatedContext(RelatedContextRequest.of("submit"), p)),
            op("assembleReviewContext(String,List,List,ReviewControls,ReviewExecution,String)",
                    (f, p) -> f.assembleReviewContext("code-reviewer", REVIEW_TARGETS, List.of(),
                            ReviewControls.defaults(), ReviewExecution.defaults(), null)),
            op("assembleReviewContext(String,List,List,ReviewControls,ReviewExecution,String,Path)",
                    (f, p) -> f.assembleReviewContext("code-reviewer", REVIEW_TARGETS, List.of(),
                            ReviewControls.defaults(), ReviewExecution.defaults(), null, p)),
            op("validateRefactoring(String,String,String,String,String,boolean)",
                    (f, p) -> f.validateRefactoring(SUBJECT, "rename", "placeOrder", null, null, false)),
            op("validateRefactoring(String,String,String,String,String,boolean,Path)",
                    (f, p) -> f.validateRefactoring(SUBJECT, "rename", "placeOrder", null, null, false, p)),
            op("recommendTests(List,boolean,int)", (f, p) -> f.recommendTests(List.of(SUBJECT), false, 10)),
            op("recommendTests(List,boolean,int,Path)", (f, p) -> f.recommendTests(List.of(SUBJECT), false, 10, p)),
            op("findUnreferenced(FindUnreferencedRequest)", (f, p) -> f.findUnreferenced(
                    new FindUnreferencedRequest("no_test", null, null, null, null, "10", null, true))),
            op("checkFacts(List)", (f, p) -> f.checkFacts(List.of(new FactClaim(ClaimPredicate.HAS_KIND,
                    ClaimReference.of(SUBJECT), null, null, List.of(), "java.method", null, null)))),
            op("detectSmells(DetectSmellsRequest)", (f, p) -> f.detectSmells(DetectSmellsRequest.wholeProject())),
            op("explainStackTrace(String,long)", (f, p) -> f.explainStackTrace(STACK, STACK.length())),
            op("getCodeFragment(Path,String,Integer,int)", (f, p) -> f.getCodeFragment(p, SUBJECT, 0, 2)),
            op("exportSnapshot(Path)", (f, p) -> f.exportSnapshot(p.resolve("export.zip"))),
            op("importSnapshot(Path,boolean)", (f, p) -> f.importSnapshot(p.resolve("import.zip"), false)),
            op("receipts(Request)", (f, p) -> f.receipts( // Feature 533 (US3)
                    io.effective.retrieval.core.runtime.index.receipts.SkipReceiptQuery.Request.listing())),
            op("traverse(TraverseQuery)", (f, p) -> f.traverse(new RetrievalService.TraverseQuery(
                    SUBJECT, TARGET, 3, 2, Set.of(), RetrievalService.TraverseDirection.FORWARD))),
            op("trace(String,String)", (f, p) -> f.trace(SUBJECT, TARGET)),
            op("impact(ImpactQuery)", (f, p) -> f.impact(new ImpactQuery(SUBJECT, CONTROLS, null))),
            op("structuralSearch(StructuralSearchRequest)", (f, p) -> f.structuralSearch(
                    new StructuralSearchRequest(new StructuralPredicate.Leaf("kind", "java.method")))),
            op("resolveSymbol(ResolveSymbolRequest)",
                    (f, p) -> f.resolveSymbol(new ResolveSymbolRequest("submit", "java.method", 10))),
            op("explainFlow(FlowExplanationQuery)", (f, p) -> f.explainFlow(new FlowExplanationQuery(SUBJECT))),
            op("explainRelated(ExplainRelatedRequest)",
                    (f, p) -> f.explainRelated(ExplainRelatedRequest.of(SUBJECT, TARGET))),
            op("traceFromEntrypoint(String,String,RetrievalControls,String)",
                    (f, p) -> f.traceFromEntrypoint("/orders", "POST", CONTROLS, null)),
            op("traceFromTable(String,RetrievalControls,String)",
                    (f, p) -> f.traceFromTable("orders", CONTROLS, null)));

    @TempDir Path temp;

    @Test
    void invocationTableCoversEveryPublicServiceOperationExactlyOnce() {
        List<String> publicOperations = Arrays.stream(RetrievalCliFacade.class.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()) && !Modifier.isStatic(m.getModifiers()))
                .filter(m -> !m.getName().equals("edgeTypeRegistry") && !m.getName().equals("close"))
                .map(m -> m.getName() + "(" + Arrays.stream(m.getParameterTypes())
                        .map(Class::getSimpleName).collect(Collectors.joining(",")) + ")")
                .toList();
        assertThat(OPERATIONS).extracting(Operation::signature).doesNotHaveDuplicates()
                .containsExactlyInAnyOrderElementsOf(publicOperations);
    }

    static Stream<Arguments> serviceOperations() {
        return OPERATIONS.stream().flatMap(operation -> Stream.of(false, true)
                .map(factory -> Arguments.of(operation, factory)));
    }

    @ParameterizedTest(name = "{0}; factory={1}")
    @MethodSource("serviceOperations")
    void everyServiceOperationRejectsClosedFacade(Operation operation, boolean factory) throws Exception {
        Path root = Files.createDirectory(temp.resolve("project"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Probe probe = new Probe(factory);
        CliLifecycleFixture.closeFacade(probe.facade);

        assertClosed(() -> operation.invoke.accept(probe.facade, root));

        probe.assertNoServiceWork();
        assertThat(CliLifecycleFixture.active(probe.facade)).isNull();
        assertThat(CliLifecycleFixture.activeRoot(probe.facade)).isNull();
        assertThat(root.resolve(".effective-retrieval")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unusedCloseIsIdempotentAndPreservesMetadataWithoutTouchingService(boolean factory) throws Exception {
        Probe probe = new Probe(factory);
        var registry = probe.facade.edgeTypeRegistry();
        if (factory) assertThat(registry).isSameAs(probe.factory.edgeTypeRegistry());
        else assertThat(registry).isNull();

        CliLifecycleFixture.closeFacade(probe.facade);
        CliLifecycleFixture.closeFacade(probe.facade);

        assertThat(probe.facade.edgeTypeRegistry()).isSameAs(registry);
        probe.assertNoServiceWork();
        assertThat(probe.service.releases).isZero();
        assertThat(CliLifecycleFixture.active(probe.facade)).isNull();
        assertThat(CliLifecycleFixture.activeRoot(probe.facade)).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void closedIndexRejectsBeforeRootRefusalOrDirectoryCreation(boolean factory) throws Exception {
        Path absent = temp.resolve("absent");
        assertThat(ProjectRootGuard.evaluate(absent, false)).isInstanceOf(ProjectRootGuard.Refusal.class);
        Probe probe = new Probe(factory);
        CliLifecycleFixture.closeFacade(probe.facade);

        assertClosed(() -> probe.facade.index(absent));
        assertClosed(() -> probe.facade.index(absent, true));

        assertThat(absent).doesNotExist();
        probe.assertNoServiceWork();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void closedIndexRejectsBeforeBusyWriterResultAndPreservesExistingOwner(boolean factory) throws Exception {
        Path root = Files.createDirectory(temp.resolve("project"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        IndexWriterLock locks = new IndexWriterLock();
        try (var owner = locks.tryAcquire(root).orElseThrow()) {
            byte[] before = Files.readAllBytes(owner.lockPath());
            Probe probe = new Probe(factory);
            CliLifecycleFixture.closeFacade(probe.facade);

            assertClosed(() -> probe.facade.index(root));
            assertClosed(() -> probe.facade.index(root, true));

            owner.requireRoot(root);
            assertThat(locks.tryAcquire(root)).isEmpty();
            assertThat(Files.readAllBytes(owner.lockPath())).isEqualTo(before);
            try (var files = Files.list(root.resolve(".effective-retrieval"))) {
                assertThat(files.toList()).containsExactly(owner.lockPath());
            }
            probe.assertNoServiceWork();
        }
        try (var nextOwner = locks.tryAcquire(root).orElseThrow()) {
            nextOwner.requireRoot(root);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nullRootFragmentCannotRepopulateReadBindingAfterClose(boolean factory) throws Exception {
        Probe probe = new Probe(factory);
        CliLifecycleFixture.closeFacade(probe.facade);

        assertClosed(() -> probe.facade.getCodeFragment(null, SUBJECT, null, 2));

        assertThat(CliLifecycleFixture.activeRoot(probe.facade)).isNull();
        assertThat(CliLifecycleFixture.active(probe.facade)).isNull();
        probe.assertNoServiceWork();
    }

    private static void assertClosed(Runnable operation) {
        assertThatThrownBy(operation::run).isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("CLI facade is closed");
    }

    private static Operation op(String signature, BiConsumer<RetrievalCliFacade, Path> invoke) {
        return new Operation(signature, invoke);
    }

    private record Operation(String signature, BiConsumer<RetrievalCliFacade, Path> invoke) {
        @Override public String toString() { return signature; }
    }

    private static final class Probe {
        final AtomicInteger creations = new AtomicInteger();
        final ServiceProbe service = new ServiceProbe();
        final RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of());
        final RetrievalCliFacade facade;

        Probe(boolean factoryBacked) {
            facade = factoryBacked ? new RetrievalCliFacade(service, factory, root -> {
                creations.incrementAndGet();
                throw new AssertionError("closed facade must not create a service");
            }) : new RetrievalCliFacade(service);
        }

        void assertNoServiceWork() {
            assertThat(creations).hasValue(0);
            assertThat(service.operations).isZero();
            assertThat(service.releases).isZero();
        }
    }

    /** Fail at shared read/status/index boundaries if a closed borrowed facade delegates. */
    private static final class ServiceProbe extends RetrievalService {
        int operations;
        int releases;

        private AssertionError unexpectedWork() {
            operations++;
            return new AssertionError("closed facade must not delegate service work");
        }

        @Override public <T> T readVerified(Supplier<T> operation) { throw unexpectedWork(); }
        @Override public RetrievalStatus status() { throw unexpectedWork(); }
        @Override public RetrievalStatus indexProject(Path root) { throw unexpectedWork(); }
        @Override public RetrievalStatus indexProjectForced(Path root) { throw unexpectedWork(); }
        @Override public void release() { releases++; }
    }
}
