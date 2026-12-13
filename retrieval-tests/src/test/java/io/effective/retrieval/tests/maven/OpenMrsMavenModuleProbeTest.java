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
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * T037 (US4, SC-008, Gate 2.5 C-1/C-2/H-1/M-2) — assume-gated additive-N probe over the REAL openmrs-core
 * reactor (SKIPPED unless {@code er.openmrs.root} exists). OpenMRS is a NESTED 13-pom reactor; the recursive
 * {@code <modules>} walk over the real corpus mints EXACTLY 13 {@code build.maven.module} + 12 aggregates +
 * 11 parent_of + 13 deduped declares_dependency. {@code openmrs-bom} has NO {@code <parent>} → 0 parent_of
 * (M-2). Counts measured against the live recursive walk (NOT the stale 9/8/8/~6). Double-walk byte-identical
 * (FR-020). Aggregate-only evidence; no corpus source copied. The authoritative collateral-drift gate is the
 * orchestrator's T046.
 */
class OpenMrsMavenModuleProbeTest {

    private static final MavenModuleArtifactExtractor ARTIFACTS = new MavenModuleArtifactExtractor();
    private static final MavenReactorReader READER = new MavenReactorReader();
    private static final MavenReactorLinkExtractor LINKS = new MavenReactorLinkExtractor();

    private static Path openmrsRoot() {
        Path root = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(root) && Files.exists(root.resolve("pom.xml")),
                "OpenMRS source not present — skipping (manual corpus probe)");
        return root;
    }

    @Test
    void nestedReactorMintsExactlyThirteenModulesAndTheExactLinkCounts() {
        Path root = openmrsRoot();
        var artifacts = ARTIFACTS.extractWithDiagnostics(root).artifacts();
        assertThat(artifacts).hasSize(13);

        Map<String, Long> byType = linkCountsByType(root);
        assertThat(byType.get("aggregates")).isEqualTo(12L);
        assertThat(byType.get("parent_of")).isEqualTo(11L);
        assertThat(byType.get("declares_dependency")).isEqualTo(13L);
    }

    @Test
    void bomHasNoParentSoZeroParentOfAndZeroDependencyEdges() {
        Path root = openmrsRoot();
        Artifact bom = ARTIFACTS.extractWithDiagnostics(root).artifacts().stream()
                .filter(a -> a.id().equals("build.maven.module:org.openmrs:openmrs-bom"))
                .findFirst().orElseThrow();
        // M-2: openmrs-bom has its own GA and NO <parent> element.
        assertThat(bom.fields().get("parentGa")).isNull();

        String bomId = bom.id();
        long bomParentOf = LINKS.extract(READER.read(root)).links().stream()
                .filter(l -> l.type().equals("parent_of"))
                .filter(l -> l.targetId().equals(bomId) || l.sourceId().equals(bomId))
                .count();
        assertThat(bomParentOf).isZero();
        long bomDeps = LINKS.extract(READER.read(root)).links().stream()
                .filter(l -> l.type().equals("declares_dependency") && l.sourceId().equals(bomId))
                .count();
        assertThat(bomDeps).isZero();
    }

    @Test
    void doubleWalkIsByteIdenticalForArtifactAndLinkIds() {
        Path root = openmrsRoot();
        var a1 = ARTIFACTS.extractWithDiagnostics(root).artifacts().stream().map(Artifact::id).sorted().toList();
        var a2 = ARTIFACTS.extractWithDiagnostics(root).artifacts().stream().map(Artifact::id).sorted().toList();
        assertThat(a2).isEqualTo(a1);
        var l1 = LINKS.extract(READER.read(root)).links().stream().map(Link::id).sorted().toList();
        var l2 = LINKS.extract(READER.read(root)).links().stream().map(Link::id).sorted().toList();
        assertThat(l2).isEqualTo(l1);
    }

    private static Map<String, Long> linkCountsByType(Path root) {
        Map<String, Long> byType = new TreeMap<>();
        for (Link link : LINKS.extract(READER.read(root)).links()) {
            byType.merge(link.type(), 1L, Long::sum);
        }
        return byType;
    }
}
