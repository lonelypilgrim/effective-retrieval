package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 149 — T027: failing tests for the {@code get-fragment} CLI command.
 *
 * <p>Verifies:
 * <ul>
 *   <li>{@code get-fragment --format json} emits strict single-document JSON to stdout.</li>
 *   <li>StubFacade answers {@code getCodeFragment}.</li>
 *   <li>Missing required argument produces exit code 2.</li>
 *   <li>Payload contains all FR-007 fields.</li>
 * </ul>
 */
class GetFragmentCliTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path projectRoot;

    // -----------------------------------------------------------------------
    // Strict JSON output
    // -----------------------------------------------------------------------

    @Test
    void getFragmentJsonFormatEmitsExactlyOneJsonDocument() throws Exception {
        String src = prepareSourceFile("public class Foo {}\n");
        Artifact artifact = makeArtifact("java.class:Foo", "src/Foo.java", 1, 1);
        StubCliService service = new StubCliService(artifact, projectRoot);
        RetrievalCliFacade facade = new RetrievalCliFacade(service);

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "get-fragment", "java.class:Foo",
                "--project-root", projectRoot.toString(),
                "--format", "json");

        assertThat(inv.exitCode()).as("stderr: %s", inv.stderr()).isZero();
        String stdout = inv.stdout();
        assertThat(stdout).isNotBlank();
        // (a) parses as exactly one JSON document
        JsonNode tree = MAPPER.readTree(stdout);
        assertThat(tree).isNotNull();
        // (b) no non-whitespace before the opening brace
        assertThat(stdout.stripLeading()).startsWith("{");
        // (c) no trailing content except optional newline
        String trimmed = stdout.stripTrailing();
        assertThat(trimmed).endsWith("}");
    }

    @Test
    void getFragmentJsonPayloadContainsRequiredFields() throws Exception {
        prepareSourceFile("public class Foo { void foo() {} }\n");
        Artifact artifact = makeArtifact("java.class:Foo", "src/Foo.java", 1, 1);
        StubCliService service = new StubCliService(artifact, projectRoot);
        RetrievalCliFacade facade = new RetrievalCliFacade(service);

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "get-fragment", "java.class:Foo",
                "--project-root", projectRoot.toString(),
                "--format", "json");

        assertThat(inv.exitCode()).as("stderr: %s", inv.stderr()).isZero();
        JsonNode payload = MAPPER.readTree(inv.stdout());

        // FR-007 required fields
        assertThat(payload.has("artifactId")).isTrue();
        assertThat(payload.has("generationId")).isTrue();
        assertThat(payload.has("path")).isTrue();
        assertThat(payload.has("lineStart")).isTrue();
        assertThat(payload.has("lineEnd")).isTrue();
        assertThat(payload.has("evidenceIndex")).isTrue();
        assertThat(payload.has("content")).isTrue();
        assertThat(payload.has("truncated")).isTrue();
        assertThat(payload.has("note")).isTrue();
        // diagnostics may be omitted when empty (ResponseJson Rule 1 omits empty arrays);
        // when present it must be an array
        if (payload.has("diagnostics")) {
            assertThat(payload.get("diagnostics").isArray()).isTrue();
        }
    }

    @Test
    void getFragmentMissingArtifactIdReturnsExitCode2() {
        CliTestFixture.Invocation inv = CliTestFixture.run(
                CliTestFixture.facade(), "get-fragment");

        assertThat(inv.exitCode()).isEqualTo(2);
        assertThat(inv.stderr()).contains("Missing required argument");
    }

    // -----------------------------------------------------------------------
    // StubFacade answers getCodeFragment
    // -----------------------------------------------------------------------

    @Test
    void stubFacadeAnswersGetCodeFragment() throws IOException {
        // CliTestFixture.StubFacade should have a getCodeFragment override
        // This test verifies that StubFacade.getCodeFragment returns a valid FragmentResult.
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        FragmentResult result = facade.getCodeFragment(
                projectRoot, "java.class:com.example.OrderService", null, 0);

        assertThat(result).isNotNull();
        // Stub returns a deterministic result (not null content or diagnostics)
        // The stub's answer must be a valid FragmentResult: either content != null or diagnostics with error code.
        // At minimum it should have an artifactId and not throw.
        assertThat(result.artifactId()).isEqualTo("java.class:com.example.OrderService");
    }

    // -----------------------------------------------------------------------
    // contextLines option
    // -----------------------------------------------------------------------

    @Test
    void getFragmentContextLinesOptionParsedCorrectly() throws Exception {
        prepareSourceFile("line1\nline2\nline3\nline4\nline5\n");
        Artifact artifact = makeArtifact("java.class:Foo", "src/Foo.java", 3, 3);
        ContextCapturingService service = new ContextCapturingService(artifact, projectRoot);
        RetrievalCliFacade facade = new RetrievalCliFacade(service);

        CliTestFixture.run(facade,
                "get-fragment", "java.class:Foo",
                "--project-root", projectRoot.toString(),
                "--context-lines", "2",
                "--format", "json");

        assertThat(service.capturedContextLines).isEqualTo(2);
    }

    // -----------------------------------------------------------------------
    // evidenceIndex option
    // -----------------------------------------------------------------------

    @Test
    void getFragmentEvidenceIndexOptionParsedCorrectly() throws Exception {
        prepareSourceFile("public class Foo {}\n");
        Artifact artifact = makeArtifact("java.class:Foo", "src/Foo.java", 1, 1);
        EvidenceIndexCapturingService service = new EvidenceIndexCapturingService(artifact, projectRoot);
        RetrievalCliFacade facade = new RetrievalCliFacade(service);

        CliTestFixture.run(facade,
                "get-fragment", "java.class:Foo",
                "--project-root", projectRoot.toString(),
                "--evidence-index", "0",
                "--format", "json");

        assertThat(service.capturedEvidenceIndex).isEqualTo(0);
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private String prepareSourceFile(String content) throws IOException {
        Path src = projectRoot.resolve("src/Foo.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, content);
        return src.toString();
    }

    private static Artifact makeArtifact(String id, String path, int start, int end) {
        return new Artifact(
                id, "java.class", "root",
                id.substring(id.lastIndexOf(':') + 1),
                id.substring(id.lastIndexOf(':') + 1),
                "test artifact", "text",
                path + ":L" + start + "-L" + end,
                Map.of(), "java-source", "gen-cli-test",
                List.of(new Evidence("java-source", path,
                        start, end, null, "decl", Confidence.EXACT)));
    }

    /**
     * Service that calls the real getCodeFragment against the injected projectRoot.
     */
    private static class StubCliService extends RetrievalService {
        private final Artifact artifact;
        private final Path root;

        StubCliService(Artifact artifact, Path root) {
            this.artifact = artifact;
            this.root = root;
            if (artifact != null) {
                addArtifacts(List.of(artifact));
            }
        }

        @Override
        public RetrievalStatus status() {
            return new RetrievalStatus("gen-cli-test", "gen-cli-test", "FRESH", List.of());
        }

        @Override
        public Optional<Artifact> getArtifact(String artifactId) {
            if (artifact != null && artifact.id().equals(artifactId)) {
                return Optional.of(artifact);
            }
            return Optional.empty();
        }

        @Override
        public FragmentResult getCodeFragment(Path projectRoot, String artifactId,
                Integer evidenceIndex, int contextLines, int maxResponseSize) {
            return super.getCodeFragment(root, artifactId, evidenceIndex, contextLines, maxResponseSize);
        }
    }

    private static class ContextCapturingService extends StubCliService {
        int capturedContextLines = -1;

        ContextCapturingService(Artifact artifact, Path root) {
            super(artifact, root);
        }

        @Override
        public FragmentResult getCodeFragment(Path projectRoot, String artifactId,
                Integer evidenceIndex, int contextLines, int maxResponseSize) {
            this.capturedContextLines = contextLines;
            return super.getCodeFragment(projectRoot, artifactId, evidenceIndex, contextLines, maxResponseSize);
        }
    }

    private static class EvidenceIndexCapturingService extends StubCliService {
        Integer capturedEvidenceIndex = null;

        EvidenceIndexCapturingService(Artifact artifact, Path root) {
            super(artifact, root);
        }

        @Override
        public FragmentResult getCodeFragment(Path projectRoot, String artifactId,
                Integer evidenceIndex, int contextLines, int maxResponseSize) {
            this.capturedEvidenceIndex = evidenceIndex;
            return super.getCodeFragment(projectRoot, artifactId, evidenceIndex, contextLines, maxResponseSize);
        }
    }
}
