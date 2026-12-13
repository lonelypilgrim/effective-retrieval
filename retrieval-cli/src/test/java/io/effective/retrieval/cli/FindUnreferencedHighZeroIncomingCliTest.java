package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 255 (US3 #2, FR-011) — the {@code high_zero_incoming_fraction} caveat renders on the CLI
 * {@code find-unreferenced} surface with NO command-path change (inherits via the shared
 * {@code FindUnreferencedTool.toPayload}). The CLI's stable machine-readable surface is the DEFAULT JSON
 * format, which routes diagnostics through the same {@code diagnosticsPayload} the MCP tool uses and so
 * carries {@code severity}; the explicit {@code severity == WARN} assertion is made on that JSON surface
 * (plan-gate Important: the CLI plain-text render intentionally omits severity, so the severity contract
 * is pinned on the JSON surface where it is genuinely exposed — no undeclared production change).
 */
class FindUnreferencedHighZeroIncomingCliTest {

    private static final String GEN = "art-gen-1";
    private static final List<Evidence> EVIDENCE =
            List.of(new Evidence("test", "Fixture.java", 1, 1, "snippet", "fixture", Confidence.EXACT));

    /** A facade double returning the canned high-zero result (no index needed). */
    private static final class CannedFacade extends RetrievalCliFacade {
        private final FindUnreferencedResult canned;

        CannedFacade(FindUnreferencedResult canned) {
            super(new RetrievalService());
            this.canned = canned;
        }

        @Override
        public FindUnreferencedResult findUnreferenced(FindUnreferencedRequest request) {
            return canned;
        }
    }

    private static GraphSnapshot highZeroFixture() {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        String caller = "java.method:com.example.Caller#run()";
        artifacts.add(artifact(caller, "java.method", "Caller"));
        for (int i = 0; i < 100; i++) {
            String id = String.format("java.class:com.example.C%04d", i);
            artifacts.add(artifact(id, "java.class", "C" + i));
            if (i >= 77) {
                links.add(link(caller, id, "calls"));
            }
        }
        return new GraphSnapshotStore().build(GEN, "graph-gen-1", artifacts, links);
    }

    private static Artifact artifact(String id, String kind, String name) {
        return new Artifact(id, kind, "root", name, name + ".qualified", name, name,
                "src/" + name + ".java", Map.of(), "test", GEN, EVIDENCE);
    }

    private static Link link(String src, String dst, String type) {
        return new Link(type + ":" + src + "->" + dst, src, dst, type, Confidence.INFERRED,
                "fixture-link", Map.of(), "test", GEN, EVIDENCE);
    }

    private static FindUnreferencedResult highZeroResult() {
        return new FindUnreferencedReadModel().find(highZeroFixture(),
                new FindUnreferencedRequest("no_incoming", null, "java.class", null, null, null, null,
                        null),
                null, List.<String>of(), "FRESH", EntrypointKindRegistry.empty());
    }

    private static String invoke(String... args) {
        CannedFacade facade = new CannedFacade(highZeroResult());
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        assertThat(exit).as("stderr=%s", stderr.toString(StandardCharsets.UTF_8)).isZero();
        return stdout.toString(StandardCharsets.UTF_8);
    }

    @Test
    void cliJsonSurfaceRendersTheCaveatCodeSeverityWarnAndPercentage() {
        String json = invoke("find-unreferenced", "--mode", "no_incoming", "--kind", "java.class");

        assertThat(json)
                .contains("\"code\":\"find_unreferenced.high_zero_incoming_fraction\"")
                .contains("\"severity\":\"WARN\"")
                .contains("(77.0%)")
                .contains("77 of 100 eligible java.class artifacts");
    }

    @Test
    void cliPlainSurfaceRendersTheCaveatCodeAndMessageWithPercentage() {
        String plain = invoke("find-unreferenced", "--mode", "no_incoming", "--kind", "java.class",
                "--format", "plain");

        assertThat(plain)
                .contains("diagnostic: find_unreferenced.high_zero_incoming_fraction - "
                        + "77 of 100 eligible java.class artifacts (77.0%)");
    }
}
