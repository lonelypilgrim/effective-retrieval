package io.effective.retrieval.tests.maven;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.plugin.maven.MavenModuleArtifactExtractor;
import io.effective.retrieval.plugin.maven.MavenReactorLinkExtractor;
import io.effective.retrieval.plugin.maven.MavenReactorReader;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * T038 (US4, SC-009) — assume-gated additive-ZERO-GRAPH probe over the REAL single-module FanHub backend
 * (SKIPPED unless {@code er.fanhub.root} exists). FanHub has a root {@code pom.xml} with an EXTERNAL
 * {@code spring-boot-starter-parent} and NO {@code <modules>}, so:
 *
 * <ul>
 *   <li>by D-1 it mints exactly ONE {@code build.maven.module} (the reactor root) — NOT zero (a project WITH
 *       a pom mints; this is the honest D-1 behavior and refines SC-009's "0 artifacts" wording, which
 *       described the additive-ZERO module GRAPH, not the root node — recorded in ANALYSIS.md);</li>
 *   <li>ZERO {@code build.maven.*} LINKS (no {@code <modules>} aggregation, no reactor-internal parent/dep);</li>
 *   <li>the external {@code spring-boot-starter-parent} → {@code maven.parent_unresolved}, NO {@code parent_of}.</li>
 * </ul>
 *
 * Aggregate-only evidence; no corpus source copied.
 */
class FanHubMavenModuleProbeTest {

    private static final MavenModuleArtifactExtractor ARTIFACTS = new MavenModuleArtifactExtractor();
    private static final MavenReactorReader READER = new MavenReactorReader();
    private static final MavenReactorLinkExtractor LINKS = new MavenReactorLinkExtractor();

    private static Path fanhubRoot() {
        Path root = Path.of(System.getProperty("er.fanhub.root", "/home/maks/projects/FanHub/java/backend"));
        assumeTrue(Files.isDirectory(root) && Files.exists(root.resolve("pom.xml")),
                "FanHub source not present — skipping (manual corpus probe)");
        return root;
    }

    @Test
    void singleModuleMintsOneRootModuleAndZeroLinks() {
        Path root = fanhubRoot();
        var artifacts = ARTIFACTS.extractWithDiagnostics(root).artifacts();
        // D-1: a project WITH a pom mints exactly one reactor-root module (additive-zero module GRAPH).
        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.get(0).fields().get("reactorRoot")).isEqualTo(true);
        // ZERO reactor-internal links.
        assertThat(LINKS.extract(READER.read(root)).links()).isEmpty();
    }

    @Test
    void externalParentYieldsParentUnresolvedAndNoParentOf() {
        Path root = fanhubRoot();
        MavenReactorLinkExtractor.Result result = LINKS.extract(READER.read(root));
        assertThat(result.links().stream().filter(l -> l.type().equals("parent_of"))).isEmpty();
        assertThat(result.diagnostics().stream().map(Diagnostic::code))
                .contains("maven.parent_unresolved");
    }
}
