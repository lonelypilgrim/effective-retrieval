package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 194 (US1/US3/US4 through the CLI operator surface): refusal exit/status contracts,
 * FR-005 side-effect-free refusals (exact before/after listing equality — the behavior under
 * test), the FR-009 force matrix end-to-end, the FR-012/FR-013 positional arg-hygiene matrix,
 * the FR-011 191-compat zero-artifact reachability, the US4 docs-only corpus, and the FR-010
 * marker-rich harness analogue.
 */
class IndexGuardCliTest {

    @TempDir
    Path tempDir;

    // ---------------------------------------------------------------
    // US1 — CLI exit/status contract + FR-005 side-effect-free refusals
    // ---------------------------------------------------------------

    @Test
    void nonExistentRootRefusalExitsFailureWithFailedStatusAndCreatesNothing() {
        Path missing = tempDir.resolve("no-such");
        TreeSet<String> before = listingOf(tempDir);

        Invocation invocation = invoke(wiredFacade(), "index", missing.toString());

        assertThat(invocation.exitCode()).isEqualTo(1);
        assertThat(invocation.stdout()).contains("\"freshness\":\"FAILED\"");
        assertThat(listingOf(tempDir)).isEqualTo(before);
        assertThat(Files.exists(missing)).isFalse();
    }

    @Test
    void emptyDirRefusalLeavesTheDirectoryByteForByteEmpty() throws Exception {
        Path empty = Files.createDirectories(tempDir.resolve("empty"));
        TreeSet<String> before = listingOf(tempDir);

        Invocation invocation = invoke(wiredFacade(), "index", empty.toString());

        assertThat(invocation.exitCode()).isEqualTo(1);
        assertThat(listingOf(tempDir)).isEqualTo(before);
        try (Stream<Path> entries = Files.list(empty)) {
            assertThat(entries.toList()).as("no .effective-retrieval, no lock file").isEmpty();
        }
    }

    @Test
    void suspiciousRootRefusalIsSideEffectFreeEvenUnderForce() throws Exception {
        Path equalsDir = Files.createDirectories(tempDir.resolve("a=b"));
        Files.writeString(equalsDir.resolve("f.txt"), "x");
        TreeSet<String> before = listingOf(tempDir);

        Invocation invocation = invoke(wiredFacade(), "index", equalsDir.toString(), "--force");

        assertThat(invocation.exitCode()).isEqualTo(1);
        assertThat(invocation.stdout()).contains("\"freshness\":\"FAILED\"");
        assertThat(listingOf(tempDir)).isEqualTo(before);
    }

    @Test
    void facadeRefusalsCarryTheExactCodesAndSingleErrorDiagnostic() throws Exception {
        RetrievalCliFacade facade = wiredFacade();
        Path missing = tempDir.resolve("gone");
        Path file = Files.writeString(tempDir.resolve("plain.txt"), "x");
        Path flagDir = Files.createDirectories(tempDir.resolve("--project-root"));
        Files.writeString(flagDir.resolve("f.txt"), "x");
        Path empty = Files.createDirectories(tempDir.resolve("vacant"));

        assertRefusal(facade.index(missing, false), IndexDiagnosticCodes.ROOT_NOT_FOUND);
        RetrievalStatus fileStatus = facade.index(file, false);
        assertRefusal(fileStatus, IndexDiagnosticCodes.ROOT_NOT_FOUND);
        assertThat(fileStatus.diagnostics().getFirst().message())
                .contains("(exists but is not a directory)");
        assertRefusal(facade.index(flagDir, false), IndexDiagnosticCodes.ROOT_SUSPICIOUS);
        assertRefusal(facade.index(empty, false), IndexDiagnosticCodes.ROOT_EMPTY_DIR);
        // Force never overrides not_found/suspicious (FR-009 rows 1-2).
        assertRefusal(facade.index(missing, true), IndexDiagnosticCodes.ROOT_NOT_FOUND);
        assertRefusal(facade.index(flagDir, true), IndexDiagnosticCodes.ROOT_SUSPICIOUS);
    }

    // ---------------------------------------------------------------
    // US1 — force matrix end-to-end (FR-009) + FR-011 + US4 + FR-010
    // ---------------------------------------------------------------

    @Test
    void forcedEmptyDirIndexesFreshWithTheTwoPinnedWarnsFirst() throws Exception {
        Path empty = Files.createDirectories(tempDir.resolve("forced-empty"));

        RetrievalStatus status = wiredFacade().index(empty, true);

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.diagnostics().size()).isGreaterThanOrEqualTo(2);
        Diagnostic first = status.diagnostics().get(0);
        Diagnostic second = status.diagnostics().get(1);
        assertThat(first.code()).isEqualTo(IndexDiagnosticCodes.ROOT_EMPTY_DIR);
        assertThat(first.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(second.code()).isEqualTo(IndexDiagnosticCodes.ROOT_NO_PROJECT_MARKERS);
        assertThat(second.severity()).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void unmatchedFileDirIndexesFreshWithZeroArtifactsWithoutForce() throws Exception {
        // FR-011: the 191 "loaded-but-empty" state stays production-reachable WITHOUT force.
        Path root = Files.createDirectories(tempDir.resolve("binary-only"));
        Files.writeString(root.resolve("data.bin"), "not a doc");

        RetrievalStatus status = wiredFacade().index(root, false);

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.validationSummary().artifactCount()).isZero();
        assertThat(status.diagnostics().getFirst().code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_NO_PROJECT_MARKERS);
    }

    @Test
    void docsOnlyCorpusIndexesFreshWithArtifactsAndExactlyOneGuardWarn() throws Exception {
        // US4: a markdown-only documentation tree is a supported corpus — WARN, never refuse.
        Path docs = Files.createDirectories(tempDir.resolve("docs-only"));
        Files.writeString(docs.resolve("guide.md"), "# guide\n\nbody\n");

        RetrievalStatus status = wiredFacade().index(docs, false);

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.validationSummary().artifactCount()).isEqualTo(1);
        List<Diagnostic> guardDiagnostics = status.diagnostics().stream()
                .filter(d -> d.code().startsWith("index.root_"))
                .toList();
        assertThat(guardDiagnostics).hasSize(1);
        Diagnostic warn = guardDiagnostics.getFirst();
        assertThat(warn.code()).isEqualTo(IndexDiagnosticCodes.ROOT_NO_PROJECT_MARKERS);
        assertThat(warn.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(warn.message()).isEqualTo(
                "Project root '" + docs.toAbsolutePath().normalize() + "' has no build file, VCS marker, "
                        + "or recognized source layout. Indexing proceeds (documentation-only corpora are "
                        + "supported).");
    }

    @Test
    void markerRichRootIndexesWithZeroGuardDiagnostics() throws Exception {
        // FR-010 in-process analogue of the OpenMRS/shopizer drift gate: a marker-rich non-empty
        // root passes the guard with ZERO new diagnostics.
        Path root = Files.createDirectories(tempDir.resolve("marker-rich"));
        Files.writeString(root.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>g</groupId>"
                        + "<artifactId>a</artifactId><version>1</version></project>");
        Files.writeString(root.resolve("notes.md"), "# notes");

        RetrievalStatus status = wiredFacade().index(root, false);

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.diagnostics())
                .extracting(Diagnostic::code)
                .noneMatch(code -> code.startsWith("index.root_"));
    }

    // ---------------------------------------------------------------
    // MCP+CLI parity on the guard (enumeration item 7) — this module
    // depends on retrieval-mcp, so the cross-surface probe lives here.
    // ---------------------------------------------------------------

    @Test
    void sameRootYieldsTheSameRefusalCodeAndMessageOnBothSurfaces() throws Exception {
        Path empty = Files.createDirectories(tempDir.resolve("parity-empty"));
        Path missing = tempDir.resolve("parity-missing");
        Path flagDir = Files.createDirectories(tempDir.resolve("--parity"));
        Files.writeString(flagDir.resolve("f.txt"), "x");

        io.effective.retrieval.mcp.McpRetrievalFacade mcp =
                io.effective.retrieval.mcp.McpRetrievalFacade.withRuntimeFactory(
                        RetrievalRuntimeFactory.withPlugins(List.of(new DocsFixturePlugin())));
        RetrievalCliFacade cli = wiredFacade();

        for (Path root : new Path[] {empty, missing, flagDir}) {
            RetrievalStatus mcpStatus = mcp.indexProject(root, false, 300);
            RetrievalStatus cliStatus = cli.index(root, false);
            assertThat(mcpStatus.freshness()).isEqualTo("FAILED");
            assertThat(cliStatus.freshness()).isEqualTo("FAILED");
            assertThat(mcpStatus.diagnostics().getFirst().code())
                    .as("parity on %s", root)
                    .isEqualTo(cliStatus.diagnostics().getFirst().code());
            assertThat(mcpStatus.diagnostics().getFirst().message())
                    .isEqualTo(cliStatus.diagnostics().getFirst().message());
        }
    }

    // ---------------------------------------------------------------
    // US3 — FR-012 flag-like positional hint (all spellings) + FR-013
    // ---------------------------------------------------------------

    private static final String FR012_HINT =
            "Invalid project root '--project-root': looks like a flag. The project root is positional — "
                    + "usage: er index <project-root> [--force] | er switch-project <project-root>. "
                    + "Did you mean: er index <path>? (These commands do not accept --project-root.)";

    @Test
    void flagLikePositionalGetsThePinnedHintAcrossAllSpellingsWithNoFacadeWork() {
        String[][] spellings = {
                {"index", "--project-root"},
                {"index", "reindex", "--project-root"},
                {"index", "bind", "--project-root"},
                {"switch-project", "--project-root"},
                // PQ-1: the FR-012 check precedes the --force parse.
                {"index", "--project-root", "--force"},
        };
        for (String[] argv : spellings) {
            CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();
            Invocation invocation = invoke(facade, argv);
            assertThat(invocation.exitCode()).as(String.join(" ", argv)).isEqualTo(2);
            assertThat(invocation.stderr().strip()).as(String.join(" ", argv)).isEqualTo(FR012_HINT);
            assertThat(invocation.stdout()).isEmpty();
            assertThat(facade.indexCalls).isZero();
        }
        // SC-001 incident 1: the junk directory is never created.
        assertThat(Files.exists(Path.of("--project-root"))).isFalse();
    }

    @Test
    void equalsFormPositionalGetsTheHintOnSwitchProject() {
        Invocation invocation = invoke(CliEntrypointFixture.facade(),
                "switch-project", "--project-root=/srv/proj");
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr())
                .contains("Invalid project root '--project-root=/srv/proj': looks like a flag.");
    }

    @Test
    void emptyArgsKeepTheMissingRequiredArgumentMessageVerbatim() {
        // FR-013: the existing pins are preserved byte-for-byte.
        for (String command : new String[] {"index", "switch-project"}) {
            Invocation invocation = invoke(CliEntrypointFixture.facade(), command);
            assertThat(invocation.exitCode()).isEqualTo(2);
            assertThat(invocation.stderr().strip()).isEqualTo("Missing required argument: project-root");
        }
    }

    @Test
    void usageNamesThePositionalRootContract() {
        // FR-018: the usage text states the root is positional for index/switch-project.
        Invocation invocation = invoke(CliEntrypointFixture.facade());
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).contains(
                "index <project-root> [--force] | switch-project <project-root> — the project root is "
                        + "positional; these commands do not accept --project-root.");
    }

    // ---------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------

    private static void assertRefusal(RetrievalStatus status, String expectedCode) {
        assertThat(status.freshness()).isEqualTo("FAILED");
        assertThat(status.diagnostics()).hasSize(1);
        Diagnostic diagnostic = status.diagnostics().getFirst();
        assertThat(diagnostic.code()).isEqualTo(expectedCode);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.ERROR);
    }

    /** Recursive relative listing of {@code root} — the FR-005 before/after equality probe. */
    private static TreeSet<String> listingOf(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            TreeSet<String> listing = new TreeSet<>();
            walk.forEach(p -> listing.add(root.relativize(p).toString()));
            return listing;
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static RetrievalCliFacade wiredFacade() {
        return RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new DocsFixturePlugin())));
    }

    private static Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }

    /**
     * A docs-corpus stand-in: extracts ONE artifact per {@code *.md} file directly under the root
     * (and nothing for any other file) — so the docs-only fixture yields artifacts and the FR-011
     * unmatched-file fixture yields the 191 zero-artifact FRESH state.
     */
    private static final class DocsFixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("docs-fixture", "0.1.0", List.of(), List.of(),
                    List.of("doc.page"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                try (Stream<Path> entries = Files.list(root)) {
                    return entries
                            .filter(p -> p.getFileName().toString().endsWith(".md"))
                            .map(p -> {
                                String name = p.getFileName().toString();
                                return new Artifact("doc.page:" + name, "doc.page", "docs", name,
                                        name, name, name, name + ":L1-L1", Map.of(), "docs-fixture",
                                        "fixture-generation", List.of(new Evidence("docs-fixture",
                                        name, 1, 1, "# doc", "fixture", Confidence.EXACT)));
                            })
                            .toList();
                } catch (java.io.IOException ex) {
                    throw new java.io.UncheckedIOException(ex);
                }
            });
        }
    }
}
