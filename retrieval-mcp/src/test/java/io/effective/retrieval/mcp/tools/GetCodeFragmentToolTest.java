package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FragmentDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import io.effective.retrieval.mcp.McpRetrievalFacade;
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
 * Feature 149 — T026: failing test for {@link GetCodeFragmentTool}.
 *
 * <p>Verifies: name, descriptor fields (maxResponseSize=262144, schemaRef, documentationRefs),
 * handle() success payload fields (FR-007), and handle() for each error code.
 */
class GetCodeFragmentToolTest {

    @TempDir
    Path projectRoot;

    // -----------------------------------------------------------------------
    // Descriptor contract
    // -----------------------------------------------------------------------

    @Test
    void toolNameIsGetCodeFragment() {
        GetCodeFragmentTool tool = new GetCodeFragmentTool();
        assertThat(tool.name()).isEqualTo("get_code_fragment");
    }

    @Test
    void descriptorMaxResponseSizeIs262144() {
        GetCodeFragmentTool tool = new GetCodeFragmentTool();
        assertThat(tool.descriptor().maxResponseSize()).isEqualTo(262_144);
    }

    @Test
    void descriptorInputSchemaRefIsCorrect() {
        GetCodeFragmentTool tool = new GetCodeFragmentTool();
        assertThat(tool.descriptor().inputSchemaRef())
                .isEqualTo("mcp/tools/get_code_fragment.schema.json");
    }

    @Test
    void descriptorOutputSchemaRefIsCorrect() {
        GetCodeFragmentTool tool = new GetCodeFragmentTool();
        assertThat(tool.descriptor().outputSchemaRef())
                .isEqualTo("mcp/tools/get_code_fragment.schema.json");
    }

    @Test
    void descriptorDocumentationRefsContainArtifactSearchAndMcpBoundedResponse() {
        GetCodeFragmentTool tool = new GetCodeFragmentTool();
        assertThat(tool.descriptor().documentationRefs())
                .contains("artifact-search", "mcp-bounded-response");
    }

    // -----------------------------------------------------------------------
    // handle() success — FR-007 payload fields
    // -----------------------------------------------------------------------

    @Test
    void handleSuccessPayloadContainsRequiredFields() throws IOException {
        // Create source file
        Path src = projectRoot.resolve("src/Foo.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "// line 1\n// line 2\n// line 3\n");

        Artifact artifact = makeArtifact("java.class:Foo", "src/Foo.java", 1, 3);
        McpRetrievalFacade facade = makeFacade(artifact, projectRoot);
        GetCodeFragmentTool tool = new GetCodeFragmentTool(facade);

        Map<String, Object> input = Map.of(
                "artifactId", "java.class:Foo",
                "projectRoot", projectRoot.toString());
        Map<String, Object> payload = tool.handle(input);

        // FR-007 required fields
        assertThat(payload).containsKey("artifactId");
        assertThat(payload).containsKey("generationId");
        assertThat(payload).containsKey("path");
        assertThat(payload).containsKey("lineStart");
        assertThat(payload).containsKey("lineEnd");
        assertThat(payload).containsKey("evidenceIndex");
        assertThat(payload).containsKey("content");
        assertThat(payload).containsKey("truncated");
        assertThat(payload).containsKey("note");
        assertThat(payload).containsKey("diagnostics");
        assertThat(payload.get("content")).isNotNull();
        assertThat(payload.get("note")).isNotNull();
    }

    @Test
    void handleSuccessContentNotNull() throws IOException {
        Path src = projectRoot.resolve("src/Foo.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "public class Foo {}\n");

        Artifact artifact = makeArtifact("java.class:Foo", "src/Foo.java", 1, 1);
        McpRetrievalFacade facade = makeFacade(artifact, projectRoot);
        GetCodeFragmentTool tool = new GetCodeFragmentTool(facade);

        Map<String, Object> input = Map.of(
                "artifactId", "java.class:Foo",
                "projectRoot", projectRoot.toString());
        Map<String, Object> payload = tool.handle(input);

        assertThat(payload.get("content")).isNotNull();
        assertThat(payload.get("content").toString()).contains("public class Foo");
    }

    // -----------------------------------------------------------------------
    // handle() error codes — each fragment.* code maps to payload with null content
    // -----------------------------------------------------------------------

    @Test
    void handleArtifactNotFoundReturnsErrorCode() {
        McpRetrievalFacade facade = makeEmptyFacade(projectRoot);
        GetCodeFragmentTool tool = new GetCodeFragmentTool(facade);

        Map<String, Object> input = Map.of(
                "artifactId", "java.class:DoesNotExist",
                "projectRoot", projectRoot.toString());
        Map<String, Object> payload = tool.handle(input);

        assertThat(payload.get("content")).isNull();
        assertThatDiagnosticCode(payload, FragmentDiagnosticCodes.ARTIFACT_NOT_FOUND);
    }

    @Test
    void handleEvidenceIndexOutOfRangeReturnsErrorCode() throws IOException {
        Path src = projectRoot.resolve("src/Foo.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "public class Foo {}\n");

        Artifact artifact = makeArtifact("java.class:Foo", "src/Foo.java", 1, 1);
        McpRetrievalFacade facade = makeFacade(artifact, projectRoot);
        GetCodeFragmentTool tool = new GetCodeFragmentTool(facade);

        Map<String, Object> input = Map.of(
                "artifactId", "java.class:Foo",
                "evidenceIndex", 99,   // out of range
                "projectRoot", projectRoot.toString());
        Map<String, Object> payload = tool.handle(input);

        assertThat(payload.get("content")).isNull();
        assertThatDiagnosticCode(payload, FragmentDiagnosticCodes.EVIDENCE_INDEX_OUT_OF_RANGE);
    }

    @Test
    void handleFileNotFoundReturnsErrorCode() {
        // Artifact referencing a non-existent file
        Artifact artifact = new Artifact(
                "java.class:Ghost", "java.class", "root",
                "Ghost", "Ghost", "Ghost", "Ghost",
                "src/Ghost.java",
                Map.of(), "java-source", "gen-ghost",
                List.of(new Evidence("java-source", "src/Ghost.java",
                        1, 1, null, "decl", Confidence.EXACT)));

        McpRetrievalFacade facade = makeFacadeWithArtifact(artifact, projectRoot);
        GetCodeFragmentTool tool = new GetCodeFragmentTool(facade);

        Map<String, Object> input = Map.of(
                "artifactId", "java.class:Ghost",
                "projectRoot", projectRoot.toString());
        Map<String, Object> payload = tool.handle(input);

        assertThat(payload.get("content")).isNull();
        assertThatDiagnosticCode(payload, FragmentDiagnosticCodes.FILE_NOT_FOUND);
    }

    @Test
    void handleUnsafePathReturnsErrorCode() throws IOException {
        // Create a file outside project root and use relative escape path
        Path outsideFile = Files.createTempFile("outside", ".java");
        outsideFile.toFile().deleteOnExit();
        Files.writeString(outsideFile, "outside content\n");

        // Artifact with path escaping the root
        Artifact artifact = new Artifact(
                "java.class:Escape", "java.class", "root",
                "Escape", "Escape", "Escape", "Escape",
                "../" + outsideFile.getFileName(),
                Map.of(), "java-source", "gen-escape",
                List.of(new Evidence("java-source", "../" + outsideFile.getFileName(),
                        1, 1, null, "decl", Confidence.EXACT)));

        McpRetrievalFacade facade = makeFacadeWithArtifact(artifact, projectRoot);
        GetCodeFragmentTool tool = new GetCodeFragmentTool(facade);

        Map<String, Object> input = Map.of(
                "artifactId", "java.class:Escape",
                "projectRoot", projectRoot.toString());
        Map<String, Object> payload = tool.handle(input);

        assertThat(payload.get("content")).isNull();
        assertThatDiagnosticCode(payload, FragmentDiagnosticCodes.UNSAFE_PATH);
    }

    @Test
    void handleUnreadableFileSetsUnreadableCode() throws IOException {
        Path src = projectRoot.resolve("src/binary.java");
        Files.createDirectories(src.getParent());
        // Write a NUL byte to make it binary
        Files.write(src, new byte[]{0x00, 0x01, 0x02});

        Artifact artifact = new Artifact(
                "java.class:Binary", "java.class", "root",
                "Binary", "Binary", "Binary", "Binary",
                "src/binary.java",
                Map.of(), "java-source", "gen-binary",
                List.of(new Evidence("java-source", "src/binary.java",
                        1, 1, null, "decl", Confidence.EXACT)));

        McpRetrievalFacade facade = makeFacadeWithArtifact(artifact, projectRoot);
        GetCodeFragmentTool tool = new GetCodeFragmentTool(facade);

        Map<String, Object> input = Map.of(
                "artifactId", "java.class:Binary",
                "projectRoot", projectRoot.toString());
        Map<String, Object> payload = tool.handle(input);

        assertThat(payload.get("content")).isNull();
        assertThatDiagnosticCode(payload, FragmentDiagnosticCodes.UNREADABLE);
    }

    // -----------------------------------------------------------------------
    // toPayload contract
    // -----------------------------------------------------------------------

    @Test
    void toPayloadMapsFragmentResultFields() throws IOException {
        Path src = projectRoot.resolve("src/Foo.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "public class Foo {}\n");

        Artifact artifact = makeArtifact("java.class:Foo", "src/Foo.java", 1, 1);
        McpRetrievalFacade facade = makeFacade(artifact, projectRoot);
        GetCodeFragmentTool tool = new GetCodeFragmentTool(facade);

        Map<String, Object> input = Map.of(
                "artifactId", "java.class:Foo",
                "projectRoot", projectRoot.toString());
        FragmentResult result = facade.getCodeFragment(
                "java.class:Foo", null, 0, projectRoot);

        Map<String, Object> payload = GetCodeFragmentTool.toPayload(result);

        assertThat(payload.get("artifactId")).isEqualTo("java.class:Foo");
        assertThat(payload.get("generationId")).isEqualTo("gen-test");
        assertThat(payload.get("path")).isEqualTo("src/Foo.java");
        assertThat(payload.get("content")).isNotNull();
        assertThat(payload.get("truncated")).isNotNull();
        assertThat(payload.get("note")).isNotNull();
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static Artifact makeArtifact(String id, String path, int start, int end) {
        return new Artifact(
                id, "java.class", "root",
                id.substring(id.lastIndexOf(':') + 1),
                id.substring(id.lastIndexOf(':') + 1),
                "test artifact", "text",
                path + ":L" + start + "-L" + end,
                Map.of(), "java-source", "gen-test",
                List.of(new Evidence("java-source", path,
                        start, end, null, "decl", Confidence.EXACT)));
    }

    private static McpRetrievalFacade makeFacade(Artifact artifact, Path projectRoot) {
        return makeFacadeWithArtifact(artifact, projectRoot);
    }

    private static McpRetrievalFacade makeFacadeWithArtifact(Artifact artifact, Path root) {
        RetrievalService service = new FragmentCapturingService(artifact, root);
        return new McpRetrievalFacade(service);
    }

    private static McpRetrievalFacade makeEmptyFacade(Path root) {
        RetrievalService service = new FragmentCapturingService(null, root);
        return new McpRetrievalFacade(service);
    }

    @SuppressWarnings("unchecked")
    private static void assertThatDiagnosticCode(Map<String, Object> payload, String expectedCode) {
        List<?> diagnostics = (List<?>) payload.get("diagnostics");
        assertThat(diagnostics).isNotNull().isNotEmpty();
        boolean found = diagnostics.stream()
                .filter(d -> d instanceof Map)
                .map(d -> (Map<String, Object>) d)
                .anyMatch(d -> expectedCode.equals(d.get("code")));
        assertThat(found).as("Expected diagnostic code %s in %s", expectedCode, diagnostics).isTrue();
    }

    /**
     * A {@link RetrievalService} subclass that holds a real project root for fragment resolution.
     * Overrides {@code getCodeFragment} to use the bound root instead of {@code this.projectRoot}.
     */
    private static class FragmentCapturingService extends RetrievalService {
        private final Artifact artifact;
        private final Path root;

        FragmentCapturingService(Artifact artifact, Path root) {
            super();
            this.artifact = artifact;
            this.root = root;
            if (artifact != null) {
                addArtifacts(List.of(artifact));
            }
        }

        @Override
        public RetrievalStatus status() {
            // Return a live generation so error paths hit the right branches
            return new RetrievalStatus("gen-test", "gen-test", "FRESH", List.of());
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
            // Use the injected root, not the service's projectRoot
            return super.getCodeFragment(root, artifactId, evidenceIndex, contextLines, maxResponseSize);
        }
    }
}
