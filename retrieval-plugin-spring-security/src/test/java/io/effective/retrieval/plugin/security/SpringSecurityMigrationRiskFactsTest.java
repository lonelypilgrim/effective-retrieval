package io.effective.retrieval.plugin.security;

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

class SpringSecurityMigrationRiskFactsTest {

    private static final String RULE_KEY = "spring-security.rule.security-rule";

    @TempDir
    Path projectRoot;

    @Test
    void securityRuleCarriesSecurityRuleRiskAndLink() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans:beans xmlns:beans="http://www.springframework.org/schema/beans"
                        xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/ignored/**" access="hasRole('IGNORED')"/>
                    <http>
                        <intercept-url pattern="/admin/**" access="hasRole('ADMIN')"/>
                    </http>
                </beans:beans>
                """);

        ExtractionContext extractionContext = extractionContext();
        List<Artifact> artifacts = new SpringSecurityRetrievalPlugin().artifactExtractors().getFirst()
                .extract(projectRoot, extractionContext);

        Artifact rule = only(artifacts, SpringSecurityRetrievalPlugin.RULE_KIND);
        Artifact risk = only(artifacts, MigrationRiskFields.KIND);
        assertThat(risk.id()).isEqualTo(ArtifactIds.migrationRisk(
                MigrationRiskFields.CATEGORY_SECURITY_RULE, rule.id(), RULE_KEY));
        assertThat(risk.fields())
                .containsEntry(MigrationRiskFields.CATEGORY, MigrationRiskFields.CATEGORY_SECURITY_RULE)
                .containsEntry(MigrationRiskFields.SEVERITY, MigrationRiskFields.SEVERITY_MEDIUM)
                .containsEntry(MigrationRiskFields.SOURCE_ARTIFACT_ID, rule.id())
                .containsEntry(MigrationRiskFields.RULE_KEY, RULE_KEY);
        assertThat((String) risk.fields().get(MigrationRiskFields.TITLE)).contains("Spring Security");
        assertThat(risk.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("spring-security");
            assertThat(evidence.sourcePath()).isEqualTo(rule.sourceLocation());
            assertThat(evidence.lineStart()).isEqualTo(rule.evidence().getFirst().lineStart());
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        });

        List<Link> links = new SpringSecurityRetrievalPlugin().linkExtractors().getFirst()
                .extract(linkContext(artifacts));

        assertThat(links).filteredOn(link -> MigrationRiskFields.HAS_RISK.equals(link.type()))
                .singleElement()
                .satisfies(link -> {
                    assertThat(link.id()).isEqualTo(MigrationRiskFields.hasRiskLinkId(rule.id(), risk.id()));
                    assertThat(link.sourceId()).isEqualTo(rule.id());
                    assertThat(link.targetId()).isEqualTo(risk.id());
                    assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
                    assertThat(link.producer()).isEqualTo("spring-security");
                });
    }

    @Test
    void lowLevelExtractorKeepsRuleContractWhilePluginSkipsRiskForInvalidRules()
            throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans:beans xmlns:beans="http://www.springframework.org/schema/beans"
                        xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/misplaced/**" access="hasRole('IGNORED')"/>
                    <http>
                        <intercept-url pattern="/missing-access/**"/>
                        <intercept-url access="hasRole('NO_PATTERN')"/>
                    </http>
                </beans:beans>
                """);

        List<Artifact> directArtifacts = new SpringSecurityRuleExtractor()
                .extract(projectRoot, null, diagnostic -> { });
        List<Artifact> pluginArtifacts = new SpringSecurityRetrievalPlugin().artifactExtractors().getFirst()
                .extract(projectRoot, extractionContext());

        assertThat(directArtifacts).isEmpty();
        assertThat(pluginArtifacts).isEmpty();
        assertThat(new SpringSecurityRetrievalPlugin().linkExtractors().getFirst()
                .extract(linkContext(pluginArtifacts))).isEmpty();
    }

    private ExtractionContext extractionContext() {
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "artifacts-1");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new ExtractionContext(profile, lookup);
    }

    private LinkContext linkContext(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "graph-1");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    private static Artifact only(List<Artifact> artifacts, String kind) {
        List<Artifact> matches = artifacts.stream().filter(artifact -> kind.equals(artifact.kind())).toList();
        assertThat(matches).hasSize(1);
        return matches.getFirst();
    }

    private void writeSecurityXml(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
