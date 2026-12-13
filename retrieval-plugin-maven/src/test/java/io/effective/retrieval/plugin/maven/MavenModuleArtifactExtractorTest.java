package io.effective.retrieval.plugin.maven;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * T015 (US1, SC-001/002/FR-003/004/005/G5/G8) — the module artifact extractor mints exactly one
 * {@code build.maven.module} per reactor module iff a root pom exists (D-1), with EXACT GA-derived ids
 * (own-GA via F1 {@code <parent>} fallback, NEVER {@code :null:}), all fields, pom-decl evidence, and EXACT
 * confidence; a pom-less project mints ZERO; an unresolvable own-GA emits {@code maven.module_ga_unresolved}
 * and NO artifact.
 */
class MavenModuleArtifactExtractorTest {

    private final MavenModuleArtifactExtractor extractor = new MavenModuleArtifactExtractor();

    private static Path fixture(String name) {
        return Path.of("src/test/resources", name);
    }

    @Test
    void reactor3MintsExactlyThreeModulesWithExactIdsAndFields() {
        MavenModuleArtifactExtractor.Result result = extractor.extractWithDiagnostics(fixture("reactor3"));
        Map<String, Artifact> byId = result.artifacts().stream()
                .collect(Collectors.toMap(Artifact::id, a -> a));

        assertThat(byId.keySet()).containsExactlyInAnyOrder(
                "build.maven.module:org.example:example",
                "build.maven.module:org.example:example-api",
                "build.maven.module:org.example:example-web");

        Artifact root = byId.get("build.maven.module:org.example:example");
        assertThat(root.kind()).isEqualTo("build.maven.module");
        assertThat(root.fields().get("groupId")).isEqualTo("org.example");
        assertThat(root.fields().get("artifactId")).isEqualTo("example");
        assertThat(root.fields().get("version")).isEqualTo("1.0");
        assertThat(root.fields().get("packaging")).isEqualTo("pom");
        assertThat(root.fields().get("modulePath")).isEqualTo("root");
        assertThat(root.fields().get("reactorRoot")).isEqualTo(true);
        assertThat(root.fields().get("versionLiteral")).isEqualTo(true);
        assertThat(root.fields().get("parentGa")).isNull();
        assertThat(root.module()).isEqualTo("root");
        // Evidence: pom sourcePath + EXACT confidence.
        assertThat(root.evidence()).hasSize(1);
        Evidence evidence = root.evidence().get(0);
        assertThat(evidence.producer()).isEqualTo("maven");
        assertThat(evidence.sourcePath()).isEqualTo("pom.xml");
        assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(evidence.lineStart()).isNotNull();

        Artifact api = byId.get("build.maven.module:org.example:example-api");
        assertThat(api.fields().get("packaging")).isEqualTo("jar"); // default
        assertThat(api.fields().get("reactorRoot")).isEqualTo(false);
        assertThat(api.fields().get("modulePath")).isEqualTo("api");

        // F1: web resolved via parent fallback, NEVER :null:.
        Artifact web = byId.get("build.maven.module:org.example:example-web");
        assertThat(web.fields().get("groupId")).isEqualTo("org.example");
        assertThat(web.fields().get("version")).isEqualTo("1.0");
        assertThat(web.fields().get("versionLiteral")).isEqualTo(false); // inherited
        assertThat(web.fields().get("parentGa")).isEqualTo("org.example:example");
        assertThat(web.module()).isEqualTo("web");
    }

    @Test
    void versionPropertyMarksVersionLiteralFalse() {
        MavenModuleArtifactExtractor.Result result = extractor.extractWithDiagnostics(fixture("versionprop"));
        Artifact rootArtifact = result.artifacts().stream()
                .filter(a -> a.id().equals("build.maven.module:org.vp:vp-root")).findFirst().orElseThrow();
        assertThat(rootArtifact.fields().get("version")).isEqualTo("${revision}");
        assertThat(rootArtifact.fields().get("versionLiteral")).isEqualTo(false);
        assertThat(codes(result.diagnostics())).contains("maven.version_property");
    }

    @Test
    void singleModuleMintsOneRootModule() {
        MavenModuleArtifactExtractor.Result result = extractor.extractWithDiagnostics(fixture("singlemodule"));
        assertThat(result.artifacts()).hasSize(1);
        Artifact only = result.artifacts().get(0);
        assertThat(only.id()).isEqualTo("build.maven.module:org.solo:solo");
        assertThat(only.fields().get("reactorRoot")).isEqualTo(true);
        assertThat(only.fields().get("modulePath")).isEqualTo("root");
    }

    @Test
    void pomlessProjectMintsZeroArtifacts() {
        MavenModuleArtifactExtractor.Result result = extractor.extractWithDiagnostics(fixture("pomless"));
        assertThat(result.artifacts()).isEmpty();
    }

    @Test
    void unresolvableOwnGaEmitsDiagnosticAndNoArtifact() {
        MavenModuleArtifactExtractor.Result result = extractor.extractWithDiagnostics(fixture("noga"));
        // The root mints; the 'bad' child (no artifactId, no parent) does NOT.
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("build.maven.module:org.noga:noga-root");
        assertThat(codes(result.diagnostics())).contains("maven.module_ga_unresolved");
        // NEVER a null/empty id segment.
        assertThat(result.artifacts()).allSatisfy(a -> assertThat(a.id()).doesNotContain(":null:").doesNotContain("::"));
    }

    @Test
    void determinismIdenticalAcrossTwoExtractions() {
        List<String> first = extractor.extractWithDiagnostics(fixture("reactor3")).artifacts().stream()
                .map(Artifact::id).toList();
        List<String> second = extractor.extractWithDiagnostics(fixture("reactor3")).artifacts().stream()
                .map(Artifact::id).toList();
        assertThat(second).isEqualTo(first);
    }

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }
}
