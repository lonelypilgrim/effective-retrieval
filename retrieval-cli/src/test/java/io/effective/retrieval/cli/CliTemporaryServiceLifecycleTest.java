package io.effective.retrieval.cli;

import static io.effective.retrieval.cli.CliLifecycleFixture.SUBJECT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.fixcontext.ChangePacketWire;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.Intent;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.validate.ValidationPayload;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import io.effective.retrieval.mcp.tools.AssembleReviewContextTool;
import io.effective.retrieval.mcp.tools.GetArchitectureTool;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;
import io.effective.retrieval.mcp.tools.RecommendTestsTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.apache.lucene.index.DirectoryReader;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** Every temporary creation site, with real factory wiring and a pre-release resource observer. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CliTemporaryServiceLifecycleTest {
    private static final String SECOND = "java.method:example.Orders#normalize()";
    private static final List<String> IDS = List.of(SUBJECT, SECOND);
    private static final RelatedContextRequest RELATED_REQUEST = RelatedContextRequest.builder("understand Orders submit")
            .seedArtifactIds(List.of(SUBJECT)).maxArtifacts(7).maxLinks(9).maxRelationshipPaths(3).build();
    private static final List<ReviewTarget> TARGETS = List.of(new ReviewTarget(SUBJECT, TargetKind.ARTIFACT_ID));
    private static final List<ReviewFragment> FRAGMENTS = List.of(new ReviewFragment("candidate", "source",
            SUBJECT, "src/main/java/example/Orders.java", "3-3", "java", "return normalize();"));
    private static final ReviewControls CONTROLS = new ReviewControls(List.of(), 2, Confidence.INFERRED,
            17, 24576, 11);
    private static final ReviewExecution EXECUTION = ReviewExecution.defaults();
    private static final String NEW_SIGNATURE = "(int count)";
    private static final String NEW_PATH = "src/main/java/example/UpdatedOrders.java";
    @TempDir static Path directory;
    private CliLifecycleFixture fixture;

    @BeforeAll
    void createPersistedGeneration() throws Exception {
        fixture = new CliLifecycleFixture(directory.resolve("project"));
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void resultSurvivesTemporaryReleaseWithoutReleasingSameRootActiveBinding(Operation operation) {
        List<ObservedService> created = new ArrayList<>();
        RetrievalCliFacade facade = ownedFacade(created);
        RetrievalService control = fixture.loadedService();
        try {
            assertThat(facade.switchProject(fixture.root).artifactGenerationId()).isEqualTo(fixture.generation);
            ObservedService active = created.getFirst();
            String expected = render(operation, operation.on(control));
            Object result = operation.on(facade, fixture.root.resolve("."));
            // These resource assertions precede every later query: released services can reopen on read.
            assertThat(created).hasSize(2);
            ObservedService temporary = created.getLast();
            assertReleased(temporary);
            assertThat(temporary.loadedRoots).containsExactly(fixture.root);
            assertThat(temporary.calls).containsExactly(operation.call());
            assertActiveUntouched(facade, active);
            String renderedAfterReturn = render(operation, result);
            assertThat(renderedAfterReturn).isEqualTo(expected);
            assertWitness(operation, result, renderedAfterReturn);
            assertThat(CliLifecycleFixture.openReader(control).getRefCount()).isPositive();
            assertThat(active.getArtifact(SUBJECT)).isPresent();
        } finally {
            control.release();
            created.forEach(s -> s.inner.release());
        }
    }

    static Stream<Arguments> failingOperations() {
        return Arrays.stream(Operation.values()).flatMap(operation -> Stream.of(
                Arguments.of(operation, true), Arguments.of(operation, false)));
    }

    @ParameterizedTest(name = "{0}, load failure={1}")
    @MethodSource("failingOperations")
    void releasesFailedTemporaryAndPreservesOriginalFailure(Operation operation, boolean duringLoad) {
        List<ObservedService> created = new ArrayList<>();
        RuntimeException primary = new IllegalArgumentException("exact primary " + operation);
        RetrievalCliFacade facade = new RetrievalCliFacade(new RetrievalService(), fixture.factory, root -> {
            assertThat(root).isEqualTo(fixture.root);
            ObservedService candidate = new ObservedService(fixture.factory.create(root));
            if (!created.isEmpty()) {
                candidate.loadFailure = duringLoad ? primary : null;
                candidate.operationFailure = duringLoad ? null : primary;
            }
            created.add(candidate);
            return candidate;
        });
        try {
            facade.switchProject(fixture.root);
            ObservedService active = created.getFirst();
            assertThat(catchThrowable(() -> operation.on(facade, fixture.root))).isSameAs(primary);
            assertThat(created).hasSize(2);
            ObservedService temporary = created.getLast();
            assertReleased(temporary);
            assertThat(temporary.loadedRoots).containsExactly(fixture.root);
            assertThat(temporary.calls).containsExactlyElementsOf(duringLoad ? List.of() : List.of(operation.call()));
            assertActiveUntouched(facade, active);
        } finally {
            created.forEach(s -> s.inner.release());
        }
    }

    enum Borrowing { FACTORY_NULL_ROOT, BORROWED_NULL_ROOT, BORROWED_EXPLICIT_ROOT }

    static Stream<Arguments> preservedServices() {
        return Arrays.stream(Operation.values()).flatMap(operation -> Arrays.stream(Borrowing.values())
                .map(borrowing -> Arguments.of(operation, borrowing)));
    }

    @ParameterizedTest(name = "{0}, {1}")
    @MethodSource("preservedServices")
    void nonTemporaryRoutesPreserveBorrowedOrActiveService(Operation operation, Borrowing borrowing) {
        List<ObservedService> created = new ArrayList<>();
        ObservedService service = null;
        RetrievalService control = fixture.loadedService();
        try {
            RetrievalCliFacade facade;
            if (borrowing == Borrowing.FACTORY_NULL_ROOT) {
                facade = ownedFacade(created);
                facade.switchProject(fixture.root);
                service = created.getFirst();
            } else {
                service = new ObservedService(fixture.factory.create(fixture.root));
                service.loadStoredIndex(fixture.root);
                facade = new RetrievalCliFacade(service);
            }
            Object result = operation.on(facade,
                    borrowing == Borrowing.BORROWED_EXPLICIT_ROOT ? directory.resolve("ignored-root") : null);
            assertThat(service.releaseCount).isZero();
            assertThat(service.captured.getRefCount()).isPositive();
            assertThat(service.loadedRoots).containsExactly(fixture.root);
            assertThat(service.calls).containsExactly(operation.call());
            String rendered = render(operation, result);
            assertThat(rendered).isEqualTo(render(operation, operation.on(control)));
            assertWitness(operation, result, rendered);
            if (borrowing == Borrowing.FACTORY_NULL_ROOT) {
                assertThat(created).containsExactly(service);
                assertActiveUntouched(facade, service);
            }
        } finally {
            if (service != null) service.inner.release();
            control.release();
        }
    }

    @ParameterizedTest
    @EnumSource(value = Operation.class, names = "LEGACY_FIX", mode = EnumSource.Mode.EXCLUDE)
    void actualProjectRootDispatchRendersAfterTemporaryResourceCloses(Operation operation) {
        List<ObservedService> created = new ArrayList<>();
        RetrievalCliFacade facade = ownedFacade(created);
        RetrievalService control = fixture.loadedService();
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
             PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
            Object expected = operation == Operation.REVIEW
                    ? control.assembleReviewContext("code-reviewer", TARGETS, List.of(), null, null, null)
                    : operation.on(control);
            assertThat(JavaRetrievalCli.execute(operation.argv(fixture.root), facade, out, err)).isZero();
            assertThat(stderr.toString(StandardCharsets.UTF_8)).isEmpty();
            assertThat(created).hasSize(1);
            ObservedService temporary = created.getFirst();
            assertReleased(temporary);
            assertThat(temporary.loadedRoots).containsExactly(fixture.root);
            assertThat(temporary.calls).containsExactly(operation == Operation.REVIEW
                    ? Call.of("review", "code-reviewer", TARGETS, List.of(), null, null, null) : operation.call());
            String json = stdout.toString(StandardCharsets.UTF_8);
            assertThat(json).isEqualTo(render(operation, expected) + "\n");
            assertWitness(operation, expected, json);
            assertThat(CliLifecycleFixture.active(facade)).isNull();
            assertThat(CliLifecycleFixture.activeRoot(facade)).isNull();
        } finally {
            control.release();
            created.forEach(s -> s.inner.release());
        }
    }

    @Test
    void cleanupRuntimeFailurePreservesSuccessAndPrimaryError() {
        for (boolean failOperation : List.of(false, true)) {
            ObservedService temporary = new ObservedService(fixture.factory.create(fixture.root));
            AssertionError primary = new AssertionError("original operation error");
            temporary.operationFailure = failOperation ? primary : null;
            temporary.releaseFailure = new IllegalStateException("cleanup failure");
            RetrievalCliFacade facade = new RetrievalCliFacade(new RetrievalService(), fixture.factory,
                    root -> temporary);
            try {
                if (failOperation) {
                    assertThat(catchThrowable(() -> facade.getArchitecture(fixture.root))).isSameAs(primary);
                } else {
                    assertThat(facade.getArchitecture(fixture.root).generation().generationId())
                            .isEqualTo(fixture.generation);
                }
                assertReleased(temporary);
            } finally {
                temporary.inner.release();
            }
        }
    }

    private RetrievalCliFacade ownedFacade(List<ObservedService> created) {
        return new RetrievalCliFacade(new RetrievalService(), fixture.factory, root -> {
            assertThat(root).isEqualTo(fixture.root);
            ObservedService service = new ObservedService(fixture.factory.create(root));
            created.add(service);
            return service;
        });
    }

    private void assertActiveUntouched(RetrievalCliFacade facade, ObservedService active) {
        assertThat(CliLifecycleFixture.active(facade)).isSameAs(active);
        assertThat(CliLifecycleFixture.activeRoot(facade)).isEqualTo(fixture.root);
        assertThat(active.releaseCount).isZero();
        assertThat(active.captured.getRefCount()).as("same-root temporary must not release active reader").isPositive();
    }

    private static void assertReleased(ObservedService service) {
        assertThat(service.captured).isNotNull();
        assertThat(service.captured.getRefCount()).as("captured temporary reader must close before return").isZero();
        assertThat(service.releaseCount).as("exactly one ownership release").isEqualTo(1);
    }

    private String render(Operation operation, Object result) {
        Object payload = switch (operation) {
            case ARCHITECTURE -> GetArchitectureTool.toPayload((ArchitectureOverview) result);
            case COVERAGE -> GetTestCoverageTool.toPayload((TestCoverageView) result);
            case RISK -> ChangePacketWire.riskWire((RiskBlock) result);
            case RELATED -> result;
            case LEGACY_FIX, EVOLVED_FIX -> AssembleFixContextTool.toPayload((FixContextPacket) result);
            case REVIEW -> AssembleReviewContextTool.toPayload((ReviewPacket) result, fixture.factory.edgeTypeRegistry());
            case VALIDATE -> ValidationPayload.toPayload((ValidationResult) result);
            case RECOMMEND -> RecommendTestsTool.toPayload((RecommendTestsResult) result);
        };
        return ResponseJson.toJson(payload);
    }

    private void assertWitness(Operation operation, Object result, String json) {
        switch (operation) {
            case ARCHITECTURE -> {
                assertThat(((ArchitectureOverview) result).generation().generationId()).isEqualTo(fixture.generation);
                assertThat(json).contains(fixture.generation, "java.method");
            }
            case RISK -> {
                RiskBlock risk = (RiskBlock) result;
                assertThat(risk.subScores()).hasSize(4);
                assertThat(risk.subScores()).anySatisfy(score -> assertThat(score.missingEvidence()).isNotEmpty());
                assertThat(json).contains(RiskBlock.BASIS, "missingEvidence");
            }
            case RELATED -> assertThat(json).contains(fixture.generation, SUBJECT);
            case COVERAGE, LEGACY_FIX, EVOLVED_FIX, REVIEW, VALIDATE, RECOMMEND -> assertThat(json).contains(SUBJECT);
        }
    }

    private record Call(String method, List<Object> arguments) {
        static Call of(String method, Object... arguments) {
            return new Call(method, Arrays.asList(arguments));
        }
    }

    enum Operation {
        ARCHITECTURE, COVERAGE, RISK, RELATED, LEGACY_FIX, REVIEW, EVOLVED_FIX, VALIDATE, RECOMMEND;

        Object on(RetrievalCliFacade facade, Path root) {
            return switch (this) {
                case ARCHITECTURE -> facade.getArchitecture(root);
                case COVERAGE -> facade.getTestCoverage(SUBJECT, root);
                case RISK -> facade.risk(SUBJECT, root);
                case RELATED -> facade.assembleRelatedContext(RELATED_REQUEST, root);
                case LEGACY_FIX -> facade.assembleFixContext(SUBJECT, root);
                case REVIEW -> facade.assembleReviewContext("code-reviewer", TARGETS, FRAGMENTS, CONTROLS, EXECUTION, null, root);
                case EVOLVED_FIX -> facade.assembleFixContext(SUBJECT, 8192, Intent.ADD_TEST, root);
                case VALIDATE -> facade.validateRefactoring(SUBJECT, "rename", "submitChanged", NEW_SIGNATURE, NEW_PATH, false, root);
                case RECOMMEND -> facade.recommendTests(IDS, false, 7, root);
            };
        }

        Object on(RetrievalService service) {
            return switch (this) {
                case ARCHITECTURE -> service.getArchitecture();
                case COVERAGE -> service.getTestCoverage(SUBJECT);
                case RISK -> service.risk(SUBJECT);
                case RELATED -> service.assembleRelatedContext(RELATED_REQUEST);
                case LEGACY_FIX -> service.assembleFixContext(SUBJECT);
                case REVIEW -> service.assembleReviewContext("code-reviewer", TARGETS, FRAGMENTS, CONTROLS, EXECUTION, null);
                case EVOLVED_FIX -> service.assembleFixContext(SUBJECT, 8192, Intent.ADD_TEST);
                case VALIDATE -> service.validateRefactoring(SUBJECT, "rename", "submitChanged", NEW_SIGNATURE, NEW_PATH, false);
                case RECOMMEND -> service.recommendTests(IDS, false, 7);
            };
        }

        Call call() {
            return switch (this) {
                case ARCHITECTURE -> Call.of("architecture");
                case COVERAGE -> Call.of("coverage", SUBJECT);
                case RISK -> Call.of("risk", SUBJECT);
                case RELATED -> Call.of("related", RELATED_REQUEST);
                case LEGACY_FIX -> Call.of("legacy-fix", SUBJECT);
                case REVIEW -> Call.of("review", "code-reviewer", TARGETS, FRAGMENTS, CONTROLS, EXECUTION, null);
                case EVOLVED_FIX -> Call.of("evolved-fix", SUBJECT, 8192, Intent.ADD_TEST);
                case VALIDATE -> Call.of("validate", SUBJECT, "rename", "submitChanged", NEW_SIGNATURE, NEW_PATH, false);
                case RECOMMEND -> Call.of("recommend", IDS, false, 7);
            };
        }

        String[] argv(Path root) {
            List<String> args = new ArrayList<>(switch (this) {
                case ARCHITECTURE -> List.of("architecture");
                case COVERAGE -> List.of("test-coverage", SUBJECT);
                case RISK -> List.of("risk", SUBJECT);
                case RELATED -> List.of("related-context", RELATED_REQUEST.prompt(), "--seeds", SUBJECT,
                        "--max-artifacts", "7", "--max-links", "9", "--max-paths", "3");
                case REVIEW -> List.of("review-context", "--role", "code-reviewer", "--target", SUBJECT + ":artifactId");
                case EVOLVED_FIX -> List.of("fix-context", SUBJECT, "--token-budget", "8192", "--intent", "add-test");
                case VALIDATE -> List.of("validate-refactoring", SUBJECT, "--change-type", "rename", "--new-name",
                        "submitChanged", "--new-signature", NEW_SIGNATURE, "--new-path", NEW_PATH, "--no-inferred");
                case RECOMMEND -> List.of("recommend-tests", SUBJECT, SECOND, "--no-extended", "--max-tests-per-tier", "7");
                case LEGACY_FIX -> throw new AssertionError("CLI dispatch uses the evolved fix overload");
            });
            args.addAll(List.of("--project-root", root.toString(), "--format", "json"));
            return args.toArray(String[]::new);
        }
    }

    /** Observe the fully wired inner service, without reconstructing factory registries or coordinators. */
    private static final class ObservedService extends RetrievalService {
        final RetrievalService inner;
        final List<Path> loadedRoots = new ArrayList<>();
        final List<Call> calls = new ArrayList<>();
        DirectoryReader captured;
        int releaseCount;
        RuntimeException loadFailure;
        Throwable operationFailure;
        RuntimeException releaseFailure;

        ObservedService(RetrievalService inner) { this.inner = inner; }

        @Override public RetrievalStatus loadStoredIndex(Path root) {
            loadedRoots.add(root);
            RetrievalStatus status = inner.loadStoredIndex(root);
            captured = CliLifecycleFixture.openReader(inner);
            if (loadFailure != null) throw loadFailure;
            return status;
        }

        private void entered(String method, Object... arguments) {
            calls.add(Call.of(method, arguments));
            assertThat(captured).as("real load captured a reader before " + method).isNotNull();
            assertThat(captured.getRefCount()).as("must stay open until " + method + " finishes").isPositive();
            if (operationFailure instanceof RuntimeException failure) throw failure;
            if (operationFailure instanceof Error failure) throw failure;
        }

        @Override public ArchitectureOverview getArchitecture() {
            entered("architecture");
            return inner.getArchitecture();
        }
        @Override public io.effective.retrieval.core.runtime.coverage.CoveragePageRead getTestCoveragePage(
                String subject, io.effective.retrieval.core.runtime.coverage.CoveragePageRequest request) {
            entered("coverage", subject);
            return inner.getTestCoveragePage(subject, request);
        }
        @Override public TestCoverageView getTestCoverage(String subject) {
            entered("coverage", subject);
            return inner.getTestCoverage(subject);
        }
        @Override public RiskBlock risk(String subject) {
            entered("risk", subject);
            return inner.risk(subject);
        }
        @Override public RelatedContextResponse assembleRelatedContext(RelatedContextRequest request) {
            entered("related", request);
            return inner.assembleRelatedContext(request);
        }
        @Override public FixContextPacket assembleFixContext(String subject) {
            entered("legacy-fix", subject);
            return inner.assembleFixContext(subject);
        }
        @Override public FixContextPacket assembleFixContext(String subject, Integer budget, Intent intent) {
            entered("evolved-fix", subject, budget, intent);
            return inner.assembleFixContext(subject, budget, intent);
        }
        @Override public ReviewPacket assembleReviewContext(String role, List<ReviewTarget> targets,
                List<ReviewFragment> fragments, ReviewControls controls, ReviewExecution execution, String cursor) {
            entered("review", role, targets, fragments, controls, execution, cursor);
            return inner.assembleReviewContext(role, targets, fragments, controls, execution, cursor);
        }
        @Override public ValidationResult validateRefactoring(String subject, String type, String name,
                String signature, String path, boolean inferred) {
            entered("validate", subject, type, name, signature, path, inferred);
            return inner.validateRefactoring(subject, type, name, signature, path, inferred);
        }
        @Override public RecommendTestsResult recommendTests(List<String> ids, boolean extended, int maximum) {
            entered("recommend", ids, extended, maximum);
            return inner.recommendTests(ids, extended, maximum);
        }
        @Override public RetrievalStatus status() { return inner.status(); }
        @Override public Optional<Artifact> getArtifact(String id) { return inner.getArtifact(id); }
        @Override public void release() {
            releaseCount++;
            inner.release();
            if (releaseFailure != null) throw releaseFailure;
        }
    }
}
