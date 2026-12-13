package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 518 — a project whose graph carries JUnit test methods that call one production method, so
 * {@code get_test_coverage} and {@code recommend_tests} can serve row-bearing replies. The JUnit plugin is not on
 * {@code retrieval-mcp}'s test classpath (adding it would move unrelated goldens), so a fixture plugin emits the
 * same shape it does: {@code test.junit.method} artifacts with {@code calls} and {@code tests} links to the subject
 * (the {@link ClusterRecoveryFixture} pattern). {@link #TESTS} is one more than the coverage entry cap (100), so the
 * subject's coverage page carries {@code pageInfo.hasMore = true}.
 */
final class ServedReplyCoverageFixture implements AutoCloseable {

    static final String SUBJECT = "java.method:example.Greeter#greet()";
    static final String UNTESTED = "java.method:example.Greeter#shout()";
    static final int TESTS = 101;

    /**
     * A method whose one caller reaches it through a link whose evidence path is longer than validate_refactoring's
     * 262144-byte response ceiling, so its only finding cannot be delivered and the core packer serves
     * {@code validate_refactoring.delivery_refused}.
     */
    static final String OVERSIZED_TARGET = "java.method:example.Big#target()";
    static final String OVERSIZED_CALLER = "java.method:example.Big#caller()";
    static final String OVERSIZED_PATH = "src/main/java/example/" + "x".repeat(300_000) + ".java";
    private static final String SOURCE = "src/main/java/example/Greeter.java";
    private static final String TEST_SOURCE = "src/test/java/example/GreeterTest.java";

    private final RetrievalService service;
    final McpToolGateway gateway;

    ServedReplyCoverageFixture(Path root) throws Exception {
        this(root, 0);
    }

    /** {@code traceNodeBudget > 0} replaces the service's trace node budget (the BUDGET fixture). */
    ServedReplyCoverageFixture(Path root, int traceNodeBudget) throws Exception {
        Files.createDirectories(root.resolve("src/main/java/example"));
        Files.createDirectories(root.resolve("src/test/java/example"));
        Files.writeString(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion><groupId>fixture"
                + "</groupId><artifactId>coverage</artifactId><version>1</version></project>");
        Files.writeString(root.resolve(SOURCE), "package example;\nclass Greeter {}\n");
        Files.writeString(root.resolve(TEST_SOURCE), "package example;\nclass GreeterTest {}\n");
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin()));
        service = factory.create(root);
        var status = service.indexProjectForced(root);
        if (!"FRESH".equals(status.freshness())) {
            service.release();
            throw new IllegalStateException("coverage fixture did not index FRESH: " + status);
        }
        if (traceNodeBudget > 0) {
            service.withTraceNodeBudget(traceNodeBudget);
        }
        gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), factory);
    }

    static String testId(int i) {
        return "test.junit.method:example.GreeterTest#greets" + i + "()";
    }

    private static RetrievalPlugin plugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("served-reply-518-coverage", "1", List.of(), List.of(),
                        List.of("java.method", "test.junit.method"), List.of("calls", "tests"), List.of(), List.of(),
                        List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> {
                    List<Artifact> out = new ArrayList<>();
                    out.add(artifact(SUBJECT, "java.method", "greet", "example.Greeter#greet()", SOURCE));
                    out.add(artifact(UNTESTED, "java.method", "shout", "example.Greeter#shout()", SOURCE));
                    out.add(artifact(OVERSIZED_TARGET, "java.method", "target", "example.Big#target()", SOURCE));
                    out.add(artifact(OVERSIZED_CALLER, "java.method", "caller", "example.Big#caller()", SOURCE));
                    for (int i = 0; i < TESTS; i++) {
                        out.add(artifact(testId(i), "test.junit.method", "greets" + i,
                                "example.GreeterTest#greets" + i + "()", TEST_SOURCE));
                    }
                    return out;
                });
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> {
                    List<Link> links = new ArrayList<>();
                    for (int i = 0; i < TESTS; i++) {
                        for (String type : List.of("calls", "tests")) {
                            links.add(new Link(testId(i) + ":" + type + ":" + SUBJECT, testId(i), SUBJECT, type,
                                    Confidence.EXACT, "fixture " + type, Map.of(), "served-reply-518-coverage",
                                    "fixture", List.of(evidence(TEST_SOURCE))));
                        }
                    }
                    links.add(new Link(OVERSIZED_CALLER + ":calls:" + OVERSIZED_TARGET, OVERSIZED_CALLER,
                            OVERSIZED_TARGET, "calls", Confidence.EXACT, "fixture calls", Map.of(),
                            "served-reply-518-coverage", "fixture", List.of(evidence(OVERSIZED_PATH))));
                    return links;
                });
            }
        };
    }

    private static Artifact artifact(String id, String kind, String name, String qualified, String path) {
        return new Artifact(id, kind, "coverage", name, qualified, name, name, path + ":1", Map.of(),
                "served-reply-518-coverage", "fixture", List.of(evidence(path)));
    }

    private static Evidence evidence(String path) {
        return new Evidence("served-reply-518-coverage", path, 1, 1, "fixture", "fixture graph", Confidence.EXACT);
    }

    @Override
    public void close() {
        service.release();
    }
}
