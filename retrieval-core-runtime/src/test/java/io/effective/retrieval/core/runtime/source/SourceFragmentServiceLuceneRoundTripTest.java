package io.effective.retrieval.core.runtime.source;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FragmentDiagnosticCodes;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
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
 * Feature 149 — MANDATORY C-2 guard (T012).
 *
 * <p>Verifies that when an artifact is indexed via the REAL {@link LuceneArtifactSearch} and
 * retrieved via {@code getById}, the numeric {@code lineStart}/{@code lineEnd} from the
 * original evidence are PRESERVED through the Lucene round-trip (stored in START_LINE/END_LINE
 * fields and read back by toArtifact()), and the {@link SourceFragmentService} correctly
 * uses those preserved coordinates to return the bounded region — NOT a whole-file fallback.
 *
 * <p>Root cause that this test guards: {@code ArtifactSearchDocument.toArtifact()} was
 * reconstructing Evidence with {@code lineStart=null, lineEnd=null} (always), ignoring the
 * numeric START_LINE/END_LINE fields that Feature 127 stored alongside the document.
 * Real plugins store a BARE PATH in SOURCE_LOCATION and lines in separate START_LINE/END_LINE
 * fields; the ":L-suffix" workaround only worked for hand-crafted test data.
 *
 * <p>A whole-file fallback here IS A TEST FAILURE.
 */
class SourceFragmentServiceLuceneRoundTripTest {

    @TempDir
    Path projectRoot;

    /**
     * PRIMARY real-path test: artifact indexed with a BARE path in sourceLocation (as all real
     * plugins produce) and explicit numeric lineStart/lineEnd in evidence. After toArtifact()
     * fix, the reconstructed evidence carries the same lineStart/lineEnd, and the fragment
     * service returns the bounded region.
     *
     * <p>This test FAILS before the toArtifact fix and PASSES after.
     */
    @Test
    void realPluginArtifactWithBarePathReturnsEncodedLineRangeNotWholeFile() throws IOException {
        // Create the source file with identifiable content
        Path src = projectRoot.resolve("src/main/java/com/example/OrderService.java");
        Files.createDirectories(src.getParent());
        StringBuilder content = new StringBuilder();
        for (int i = 1; i <= 120; i++) {
            content.append("// OrderService line ").append(i).append("\n");
        }
        Files.writeString(src, content.toString());

        // REAL plugin pattern: bare path in sourceLocation, numeric lines in evidence
        int lineStart = 30;
        int lineEnd = 70;
        String sourcePath = "src/main/java/com/example/OrderService.java";
        // Real plugins set sourceLocation = bare path (NO :L suffix)
        String sourceLocation = sourcePath;

        Evidence originalEvidence = new Evidence(
                "java-source", sourcePath, lineStart, lineEnd,
                "OrderService", "extracted from source", Confidence.EXACT);
        Artifact original = new Artifact(
                "java.class:com.example.OrderService", "java.class", "core",
                "OrderService", "com.example.OrderService", "OrderService class",
                "OrderService process orders",
                sourceLocation,   // bare path — no :L suffix
                Map.of(), "java-source", "gen-roundtrip-real-1",
                List.of(originalEvidence));

        // Index through REAL LuceneArtifactSearch
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(original), "gen-roundtrip-real-1");

        // Retrieve via getById — calls ArtifactSearchDocument.toArtifact()
        Optional<Artifact> retrieved = lucene.getById("java.class:com.example.OrderService");
        assertThat(retrieved).isPresent();

        Artifact served = retrieved.get();

        // After the fix: lineStart/lineEnd MUST be preserved (read from START_LINE/END_LINE)
        assertThat(served.evidence().getFirst().lineStart())
                .as("toArtifact() must preserve lineStart from START_LINE stored field")
                .isEqualTo(lineStart);
        assertThat(served.evidence().getFirst().lineEnd())
                .as("toArtifact() must preserve lineEnd from END_LINE stored field")
                .isEqualTo(lineEnd);

        // Now feed to the fragment service — it MUST use the preserved numeric lines
        SourceFragmentService fragmentService = new SourceFragmentService();
        FragmentResult result = fragmentService.getFragment(
                projectRoot, served.id(), null, 0, Integer.MAX_VALUE, id -> retrieved);

        // THE CRITICAL ASSERTION: must return lines 30-70, NOT the whole file
        assertThat(result.diagnostics().stream()
                .filter(d -> d.code().equals(FragmentDiagnosticCodes.ARTIFACT_NOT_FOUND)
                        || d.code().equals(FragmentDiagnosticCodes.NO_LOCATION)
                        || d.code().equals(FragmentDiagnosticCodes.FILE_NOT_FOUND))
                .count())
                .as("Should have no error diagnostics")
                .isEqualTo(0);

        // Must not be a whole-file fallback — a whole-file fallback returns line 1
        assertThat(result.lineStart())
                .as("MUST return line " + lineStart + " (not whole-file fallback starting at 1)")
                .isEqualTo(lineStart);
        assertThat(result.lineEnd())
                .as("MUST return line " + lineEnd + " (not whole-file ending at 120)")
                .isEqualTo(lineEnd);

        // Content must contain lines 30-70 specifically
        assertThat(result.content()).contains("// OrderService line 30");
        assertThat(result.content()).contains("// OrderService line 70");
        // And must NOT contain lines outside the range
        assertThat(result.content()).doesNotContain("// OrderService line 1");
        assertThat(result.content()).doesNotContain("// OrderService line 120");

        assertThat(result.note()).isNotBlank();
        assertThat(result.truncated()).isFalse();
    }

    /**
     * Secondary test: artifact with a single-line method declaration (lineStart == lineEnd).
     * Real-path variant: bare path in sourceLocation, numeric single-line in evidence.
     */
    @Test
    void realPluginSingleLineArtifactWithBarePathReturnsSingleLine() throws IOException {
        Path src = projectRoot.resolve("src/main/java/com/example/UserService.java");
        Files.createDirectories(src.getParent());
        StringBuilder content = new StringBuilder();
        for (int i = 1; i <= 60; i++) {
            content.append("// UserService line ").append(i).append("\n");
        }
        Files.writeString(src, content.toString());

        String sourcePath = "src/main/java/com/example/UserService.java";
        // Real plugins: bare path, no :L suffix
        Evidence ev = new Evidence(
                "java-source", sourcePath, 25, 25,
                "findUser", "method declaration", Confidence.EXACT);
        Artifact original = new Artifact(
                "java.method:com.example.UserService#findUser", "java.method", "core",
                "findUser", "com.example.UserService#findUser",
                "find user by id", "findUser user",
                sourcePath,  // bare path
                Map.of(), "java-source", "gen-single-real-1",
                List.of(ev));

        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(original), "gen-single-real-1");
        Optional<Artifact> retrieved = lucene.getById("java.method:com.example.UserService#findUser");
        assertThat(retrieved).isPresent();

        // Verify lineStart/lineEnd preserved
        assertThat(retrieved.get().evidence().getFirst().lineStart()).isEqualTo(25);
        assertThat(retrieved.get().evidence().getFirst().lineEnd()).isEqualTo(25);

        SourceFragmentService fragmentService = new SourceFragmentService();
        FragmentResult result = fragmentService.getFragment(
                projectRoot, retrieved.get().id(), null, 0, Integer.MAX_VALUE, id -> retrieved);

        assertThat(result.lineStart()).isEqualTo(25);
        assertThat(result.lineEnd()).isEqualTo(25);
        assertThat(result.content()).isEqualTo("// UserService line 25");
    }

    /**
     * Path-only artifact (no lines in evidence): toArtifact() yields null lines, and the
     * fragment service correctly falls back to whole-file (this is the CORRECT fallback for
     * a FILE_ONLY artifact — config.property, db.table without line info, etc.).
     */
    @Test
    void pathOnlyArtifactWithNullLinesFallsBackToWholeFile() throws IOException {
        Path src = projectRoot.resolve("config/application.properties");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "server.port=8080\nspring.datasource.url=jdbc:h2:mem:test\n");

        String sourcePath = "config/application.properties";
        Evidence ev = new Evidence(
                "config-source", sourcePath, null, null,
                "server.port", "extracted", Confidence.HEURISTIC);
        Artifact original = new Artifact(
                "config.property:server.port", "config.property", "root",
                "server.port", "server.port", "server port config", "server port",
                sourcePath,
                Map.of(), "config-source", "gen-props-1",
                List.of(ev));

        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(original), "gen-props-1");
        Optional<Artifact> retrieved = lucene.getById("config.property:server.port");
        assertThat(retrieved).isPresent();

        // For path-only, lineStart/lineEnd remain null (no START_LINE/END_LINE stored)
        assertThat(retrieved.get().evidence().getFirst().lineStart()).isNull();
        assertThat(retrieved.get().evidence().getFirst().lineEnd()).isNull();

        SourceFragmentService fragmentService = new SourceFragmentService();
        FragmentResult result = fragmentService.getFragment(
                projectRoot, retrieved.get().id(), null, 0, Integer.MAX_VALUE, id -> retrieved);

        // Whole-file is correct for path-only artifacts
        assertThat(result.lineStart()).isEqualTo(1);
        assertThat(result.content()).contains("server.port=8080");
        assertThat(result.content()).contains("spring.datasource.url=jdbc:h2:mem:test");
    }
}
