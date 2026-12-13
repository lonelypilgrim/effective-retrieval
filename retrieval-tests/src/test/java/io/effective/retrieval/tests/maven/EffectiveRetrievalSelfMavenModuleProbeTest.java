package io.effective.retrieval.tests.maven;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.plugin.maven.MavenModuleArtifactExtractor;
import io.effective.retrieval.plugin.maven.MavenReactorLinkExtractor;
import io.effective.retrieval.plugin.maven.MavenReactorReader;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * T039 (US1/US2, SC-010, Gate 2.5 M-1) — assume-gated rich self-reactor probe over the effective-retrieval
 * repo root (SKIPPED unless the self root pom is present). The dense self-reactor mints {@code >=27}
 * {@code build.maven.module} (26 root {@code <module>} + this plugin, possibly more via nested sub-reactors —
 * the probe MUST NOT pin an exact count); the root carries {@code reactorRoot=true}; and there is {@code >=1}
 * EXACT {@code declares_dependency} from a plugin module to a core module (spot-pinned:
 * {@code retrieval-plugin-maven -> retrieval-core-api}). Aggregate + one spot-pinned edge; no recursion at
 * build time (pure pom walk).
 */
class EffectiveRetrievalSelfMavenModuleProbeTest {

    private static final MavenModuleArtifactExtractor ARTIFACTS = new MavenModuleArtifactExtractor();
    private static final MavenReactorReader READER = new MavenReactorReader();
    private static final MavenReactorLinkExtractor LINKS = new MavenReactorLinkExtractor();

    private static Path selfRoot() {
        // retrieval-tests runs with cwd at the module dir; the repo root is its parent.
        Path current = Path.of("").toAbsolutePath().normalize();
        Path root = current.getFileName() != null && current.getFileName().toString().equals("retrieval-tests")
                ? current.getParent() : current;
        assumeTrue(root != null && Files.exists(root.resolve("pom.xml")),
                "effective-retrieval self root pom not present — skipping");
        return root;
    }

    @Test
    void selfReactorMintsADenseModuleGraphWithAtLeast27Modules() {
        Path root = selfRoot();
        var artifacts = ARTIFACTS.extractWithDiagnostics(root).artifacts();
        // M-1: >=27, NOT an exact pin (nested sub-reactors may inflate the count).
        assertThat(artifacts.size()).isGreaterThanOrEqualTo(27);
        Artifact rootModule = artifacts.stream()
                .filter(a -> Boolean.TRUE.equals(a.fields().get("reactorRoot")))
                .findFirst().orElseThrow();
        assertThat(rootModule.fields().get("reactorRoot")).isEqualTo(true);
    }

    @Test
    void aPluginModuleDeclaresAnExactDependencyOnACoreModule() {
        Path root = selfRoot();
        boolean pluginToCore = LINKS.extract(READER.read(root)).links().stream()
                .filter(l -> l.type().equals("declares_dependency"))
                .anyMatch(l -> l.sourceId().equals("build.maven.module:io.effective.retrieval:retrieval-plugin-maven")
                        && l.targetId().equals("build.maven.module:io.effective.retrieval:retrieval-core-api"));
        assertThat(pluginToCore).isTrue();
    }
}
