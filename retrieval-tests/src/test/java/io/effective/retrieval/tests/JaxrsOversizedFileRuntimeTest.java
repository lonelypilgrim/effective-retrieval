package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.JavaParseSettings;
import io.effective.retrieval.plugin.jaxrs.JaxrsApplicationArtifactExtractor;
import io.effective.retrieval.plugin.jaxrs.JaxrsEndpointArtifactExtractor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 (FR-025) — a resource file the shared parse seam refuses for SIZE must say so.
 *
 * <p><b>This test exists because the corpus measurement found the hole, not because the spec
 * predicted it.</b> On NiFi, four files over the then-default 128 KiB cap — {@code FlowResource} (211 KB),
 * {@code ConnectorResource} (193 KB), {@code ProcessGroupResource} (192 KB) and
 * {@code ControllerResource} (158 KB) — carry <b>194 of that corpus's 481 endpoints, 40.3%</b>. Every
 * one was dropped with no artifact, no link and no diagnostic, so an agent asking what NiFi's HTTP
 * surface is got 287 routes and no indication that the four biggest resource classes were missing.
 *
 * <p>A size refusal is not a parse failure and it is not an absence of routes. It is ER declining to
 * read a file that demonstrably has them, and that is a fact the graph owes the caller.
 */
class JaxrsOversizedFileRuntimeTest {

    /**
     * Padding target, expressed against the SHIPPED default rather than as a literal. Feature 379's
     * SC-008 proof found these fixtures padded to a literal 140 KiB, which silently assumed a 128 KiB
     * default: raising the default to 512 KiB made three oversized cases parse normally and fail, and
     * made the fourth ("imports ws.rs but declares no route") pass VACUOUSLY on a file under the cap.
     * The subject here is "a file over the cap", not a number.
     */
    private static final long PAST_THE_DEFAULT_CAP = JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES + 12 * 1024;

    @TempDir
    Path projectRoot;

    private ProjectProfile profile() {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "gen-1");
    }

    /** A syntactically valid resource whose body is padded past the shipped parse cap. */
    private void writeOversizedResource() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/java/com/acme"));
        StringBuilder padding = new StringBuilder();
        while (padding.length() < PAST_THE_DEFAULT_CAP) {
            padding.append("    // padding to push this file past java-parse.parseMaxFileBytes\n");
        }
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/HugeResource.java"), """
                package com.acme;
                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                @Path("/huge")
                public class HugeResource {
                %s    @GET
                    public String list() { return "[]"; }
                }
                """.formatted(padding));
    }

    @Test
    @DisplayName("FR-025 — an oversized resource file mints nothing and emits jaxrs.file.too_large")
    void anOversizedResourceFileMintsNothingAndSaysSo() throws IOException {
        writeOversizedResource();
        assertThat(Files.size(projectRoot.resolve("src/main/java/com/acme/HugeResource.java")))
                .isGreaterThanOrEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);

        // Driven through the ENDPOINT extractor alone, deliberately. Collecting from both
        // extractors made this guard VACUOUS: the application extractor emits the same code, so the
        // assertion stayed green with the endpoint emission deleted entirely. A sabotage found that;
        // nothing else would have.
        ExtractionContext context = new ExtractionContext(profile(), query -> null);
        List<Artifact> artifacts =
                new ArrayList<>(new JaxrsEndpointArtifactExtractor().extract(projectRoot, context));
        List<Diagnostic> diagnostics = new ArrayList<>(context.diagnostics());

        assertThat(artifacts).isEmpty();
        assertThat(diagnostics).extracting(Diagnostic::code).contains("jaxrs.file.too_large");
        Diagnostic refusal = diagnostics.stream()
                .filter(d -> d.code().equals("jaxrs.file.too_large")).findFirst().orElseThrow();
        assertThat(refusal.message()).startsWith("Resource file");
        assertThat(refusal.details()).containsEntry("file", "src/main/java/com/acme/HugeResource.java");
        assertThat((Long) refusal.details().get("sizeBytes")).isGreaterThanOrEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
    }

    @Test
    @DisplayName("a file UNDER the cap mints normally and emits no size refusal")
    void aFileUnderTheCapMintsNormallyAndEmitsNoSizeRefusal() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/java/com/acme"));
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/SmallResource.java"), """
                package com.acme;
                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                @Path("/small")
                public class SmallResource {
                    @GET public String list() { return "[]"; }
                }
                """);

        ExtractionContext context = new ExtractionContext(profile(), query -> null);
        List<Artifact> artifacts =
                new ArrayList<>(new JaxrsEndpointArtifactExtractor().extract(projectRoot, context));
        List<Diagnostic> diagnostics = new ArrayList<>(context.diagnostics());

        // Without this, the test above would pass on an implementation that emitted the refusal for
        // every file.
        assertThat(artifacts).hasSize(1);
        assertThat(diagnostics).extracting(Diagnostic::code).doesNotContain("jaxrs.file.too_large");
    }

    @Test
    @DisplayName("FR-025a / FR-022 — an oversized resource written FULLY-QUALIFIED is still reported")
    void anOversizedResourceWrittenFullyQualifiedIsStillReported() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/java/com/acme"));
        StringBuilder padding = new StringBuilder();
        while (padding.length() < PAST_THE_DEFAULT_CAP) {
            padding.append("    // padding past java-parse.parseMaxFileBytes\n");
        }
        // No import, no simple names: this file contains no "@Path" substring anywhere.
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/QualifiedHuge.java"), """
                package com.acme;
                @jakarta.ws.rs.Path("/huge")
                public class QualifiedHuge {
                %s    @jakarta.ws.rs.GET
                    public String list() { return "[]"; }
                }
                """.formatted(padding));
        assertThat(projectRoot.resolve("src/main/java/com/acme/QualifiedHuge.java"))
                .content().doesNotContain("@Path");

        ExtractionContext context = new ExtractionContext(profile(), query -> null);
        new JaxrsEndpointArtifactExtractor().extract(projectRoot, context);

        // The narrowing needle was spelled "@Path" and dropped this file silently — reintroducing,
        // inside the very diagnostic that exists to end silent loss, the exact failure mode FR-022
        // forbids of the parse gate. Both needles are bare identifiers now.
        assertThat(context.diagnostics()).extracting(Diagnostic::code)
                .contains("jaxrs.file.too_large");
        assertThat(context.diagnostics().stream()
                .filter(d -> d.code().equals("jaxrs.file.too_large")).findFirst().orElseThrow()
                .details()).containsEntry("file", "src/main/java/com/acme/QualifiedHuge.java");
    }

    @Test
    @DisplayName("FR-025a — an oversized file that imports ws.rs but declares NO route is not reported")
    void anOversizedFileThatImportsWsRsButDeclaresNoRouteIsNotReported() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/java/com/acme"));
        StringBuilder padding = new StringBuilder();
        while (padding.length() < PAST_THE_DEFAULT_CAP) {
            padding.append("    // padding past java-parse.parseMaxFileBytes\n");
        }
        // Imports the JAX-RS API and uses the word "Path" all over — but declares no resource. This
        // is the real shape: liferay-portal has 21 such files and pulsar 5, on PathSegment,
        // getPath() and tlsCertificateFilePath.
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/PathHelpers.java"), """
                package com.acme;
                import jakarta.ws.rs.core.PathSegment;
                public class PathHelpers {
                %s    public String getPath() { return "/x"; }
                    public PathSegment firstSegment() { return null; }
                }
                """.formatted(padding));

        ExtractionContext context = new ExtractionContext(profile(), query -> null);
        new JaxrsEndpointArtifactExtractor().extract(projectRoot, context);

        // A bare `Path` needle reports this file. Corpus-wide that turned 7 real refusals into 33,
        // and a diagnostic that cries wolf trains the reader to ignore the channel — which would
        // defeat FR-025 as thoroughly as the silent loss it replaced.
        assertThat(context.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("jaxrs.file.too_large");
    }

    @Test
    @DisplayName("an oversized file with NO JAX-RS marker at all is not reported")
    void anOversizedFileWithNoJaxrsMarkerIsNotReported() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/java/com/acme"));
        StringBuilder padding = new StringBuilder();
        while (padding.length() < PAST_THE_DEFAULT_CAP) {
            padding.append("    // padding, and this file mentions a Path and a GET in prose only\n");
        }
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/Unrelated.java"), """
                package com.acme;
                public class Unrelated {
                %s    public String get() { return "[]"; }
                }
                """.formatted(padding));

        ExtractionContext context = new ExtractionContext(profile(), query -> null);
        new JaxrsEndpointArtifactExtractor().extract(projectRoot, context);

        // Anti-vacuity for the two tests above, and the reason the narrowing exists at all: the parse
        // needles are broad bare identifiers, so without `ws.rs` this fires for 15 NiFi files where
        // only 4 carry routes. A diagnostic that cries wolf trains the reader to ignore the channel.
        assertThat(context.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("jaxrs.file.too_large");
    }

    @Test
    @DisplayName("FR-025 — the APPLICATION extractor reports its own oversized file, symmetrically")
    void theApplicationExtractorReportsItsOwnOversizedFile() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/java/com/acme"));
        StringBuilder padding = new StringBuilder();
        while (padding.length() < PAST_THE_DEFAULT_CAP) {
            padding.append("// padding past java-parse.parseMaxFileBytes\n");
        }
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/HugeApp.java"), """
                package com.acme;
                import jakarta.ws.rs.ApplicationPath;
                @ApplicationPath("/api")
                public class HugeApp {
                %s}
                """.formatted(padding));

        ExtractionContext context = new ExtractionContext(profile(), query -> null);
        List<Artifact> artifacts = new ArrayList<>(
                new JaxrsApplicationArtifactExtractor().extract(projectRoot, context));

        // Folding a SIZE refusal into the same silent `continue` as a parse failure is the asymmetry
        // that let 194 NiFi endpoints vanish; an oversized @ApplicationPath file would have gone the
        // same way, and the endpoint extractor's refusal cannot cover it because that one requires an
        // @Path needle this file does not have.
        assertThat(artifacts).isEmpty();
        assertThat(context.diagnostics()).extracting(Diagnostic::code)
                .contains("jaxrs.file.too_large");
        assertThat(context.diagnostics().stream()
                .filter(d -> d.code().equals("jaxrs.file.too_large")).findFirst().orElseThrow()
                .message()).startsWith("Application file");
    }
}
