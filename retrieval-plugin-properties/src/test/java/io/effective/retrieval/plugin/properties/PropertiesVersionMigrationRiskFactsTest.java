package io.effective.retrieval.plugin.properties;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PropertiesVersionMigrationRiskFactsTest {

    private static final String RULE_KEY = "properties.legacy-java-version";

    @Test
    void allowlistedLegacyJavaVersionsCarryBoundedVersionConstraintRisks(@TempDir Path project)
            throws IOException {
        write(project, "src/main/resources/build.properties", """
                # comments are ignored
                java.version=1.8.0_202
                maven.compiler.release=11
                maven.compiler.source=17
                maven.compiler.target=${java.target}
                project.java.version=1.6
                maven.compiler.release=eight
                java.version=1.7.0_80
                """);

        List<Artifact> artifacts = new PropertiesRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, context(project));

        List<Artifact> risks = artifacts.stream()
                .filter(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .toList();
        String javaVersionId = ArtifactIds.configProperty("java.version");
        String releaseId = ArtifactIds.configProperty("maven.compiler.release");
        assertThat(risks).extracting(artifact -> artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .containsExactlyInAnyOrder(javaVersionId, releaseId);
        assertThat(risks).extracting(artifact -> artifact.fields().get(MigrationRiskFields.SEVERITY))
                .containsExactlyInAnyOrder(MigrationRiskFields.SEVERITY_MEDIUM, MigrationRiskFields.SEVERITY_LOW);
        assertThat(risks).allSatisfy(risk -> {
            assertThat(risk.fields())
                    .containsEntry(MigrationRiskFields.CATEGORY, MigrationRiskFields.CATEGORY_VERSION_CONSTRAINT);
            assertThat(risk.fields()).containsEntry(MigrationRiskFields.RULE_KEY, RULE_KEY);
            assertThat((String) risk.fields().get(MigrationRiskFields.TITLE)).contains("Java");
            assertThat(risk.searchableText()).doesNotContain("1.8.0_202", "1.7.0_80");
        });
        assertThat(risks).extracting(Artifact::id)
                .containsExactlyInAnyOrder(
                        ArtifactIds.migrationRisk(MigrationRiskFields.CATEGORY_VERSION_CONSTRAINT,
                                javaVersionId, RULE_KEY),
                        ArtifactIds.migrationRisk(MigrationRiskFields.CATEGORY_VERSION_CONSTRAINT,
                                releaseId, RULE_KEY));

        List<Link> links = new PropertiesRetrievalPlugin().linkExtractors().stream()
                .flatMap(extractor -> extractor.extract(linkContext(project, artifacts)).stream())
                .toList();

        assertThat(links).filteredOn(link -> MigrationRiskFields.HAS_RISK.equals(link.type()))
                .hasSize(2)
                .allSatisfy(link -> {
                    assertThat(link.sourceId()).isIn(javaVersionId, releaseId);
                    assertThat(link.targetId()).startsWith(MigrationRiskFields.KIND + ":");
                    assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
                    assertThat(link.producer()).isEqualTo("properties");
                });
    }

    @Test
    void modernInvalidUnresolvedBlankCommentedAndNonAllowlistedValuesAreRiskFree(@TempDir Path project)
            throws IOException {
        write(project, "src/main/resources/no-risk.properties", """
                # java.version=1.8
                java.version=17
                maven.compiler.source=21.0.1
                maven.compiler.target=${java.target}
                maven.compiler.release=eight
                project.java.version=1.6
                empty.java.version=
                """);

        List<Artifact> artifacts = new PropertiesRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, context(project));
        List<Artifact> risks = artifacts.stream()
                .filter(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .toList();
        List<Link> riskLinks = new PropertiesRetrievalPlugin().linkExtractors().stream()
                .flatMap(extractor -> extractor.extract(linkContext(project, artifacts)).stream())
                .filter(link -> MigrationRiskFields.HAS_RISK.equals(link.type()))
                .toList();

        assertThat(risks).isEmpty();
        assertThat(riskLinks).isEmpty();
        assertThat(artifacts).extracting(Artifact::id)
                .contains(
                        ArtifactIds.configProperty("java.version"),
                        ArtifactIds.configProperty("maven.compiler.source"),
                        ArtifactIds.configProperty("maven.compiler.target"),
                        ArtifactIds.configProperty("maven.compiler.release"),
                        ArtifactIds.configProperty("project.java.version"),
                        ArtifactIds.configProperty("empty.java.version"));
    }

    @Test
    void riskDetailKeepsOnlyNormalizedMajorVersionNotRawPropertyValue(@TempDir Path project)
            throws IOException {
        write(project, "src/main/resources/build.properties", """
                maven.compiler.source = 1.8.0_202
                """);

        List<Artifact> artifacts = new PropertiesRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, context(project));
        Artifact risk = artifacts.stream()
                .filter(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .findFirst()
                .orElseThrow();

        assertThat(risk.fields().get(MigrationRiskFields.DETAIL).toString())
                .contains("majorVersion=8")
                .doesNotContain("1.8.0_202");
        assertThat(risk.searchableText()).contains("major 8").doesNotContain("1.8.0_202");
        assertThat(risk.evidence().getFirst().snippet()).isEqualTo("maven.compiler.source");
    }

    private static ExtractionContext context(Path project) {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new ExtractionContext(profile, lookup);
    }

    private static LinkContext linkContext(Path project, List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "graph-1");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    private static void write(Path project, String relative, String content) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
