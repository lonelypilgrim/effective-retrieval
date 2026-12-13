package io.effective.retrieval.plugin.struts;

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

class StrutsMigrationRiskFactsTest {

    private static final String RULE_KEY = "struts.action.legacy-framework";

    @TempDir
    Path projectRoot;

    @Test
    void actionArtifactCarriesLegacyFrameworkRiskAndLink() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <global-exceptions>
                        <action path="/ignored" type="com.example.IgnoredAction"/>
                    </global-exceptions>
                    <action-mappings>
                        <action path="/customers" type="com.example.CustomerAction"/>
                        <action path="/missing-type"/>
                    </action-mappings>
                </struts-config>
                """);

        ExtractionContext extractionContext = extractionContext();
        List<Artifact> artifacts = new StrutsXmlRetrievalPlugin().artifactExtractors().getFirst()
                .extract(projectRoot, extractionContext);

        Artifact action = only(artifacts, StrutsXmlRetrievalPlugin.ACTION_KIND);
        Artifact risk = only(artifacts, MigrationRiskFields.KIND);
        assertThat(risk.id()).isEqualTo(ArtifactIds.migrationRisk(
                MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK, action.id(), RULE_KEY));
        assertThat(risk.fields())
                .containsEntry(MigrationRiskFields.CATEGORY, MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK)
                .containsEntry(MigrationRiskFields.SEVERITY, MigrationRiskFields.SEVERITY_MEDIUM)
                .containsEntry(MigrationRiskFields.SOURCE_ARTIFACT_ID, action.id())
                .containsEntry(MigrationRiskFields.RULE_KEY, RULE_KEY);
        assertThat((String) risk.fields().get(MigrationRiskFields.TITLE)).contains("Struts");
        assertThat((String) risk.fields().get(MigrationRiskFields.DETAIL)).contains("change");
        assertThat(risk.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("struts-xml");
            assertThat(evidence.sourcePath()).isEqualTo(action.sourceLocation());
            assertThat(evidence.lineStart()).isEqualTo(action.evidence().getFirst().lineStart());
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        });

        List<Link> links = new StrutsXmlRetrievalPlugin().linkExtractors().getFirst()
                .extract(linkContext(artifacts));

        assertThat(links).filteredOn(link -> MigrationRiskFields.HAS_RISK.equals(link.type()))
                .singleElement()
                .satisfies(link -> {
                    assertThat(link.id()).isEqualTo(MigrationRiskFields.hasRiskLinkId(action.id(), risk.id()));
                    assertThat(link.sourceId()).isEqualTo(action.id());
                    assertThat(link.targetId()).isEqualTo(risk.id());
                    assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
                    assertThat(link.producer()).isEqualTo("struts-xml");
                });
    }

    @Test
    void lowLevelExtractorKeepsActionContractWhilePluginSkipsRiskForInvalidActions()
            throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <global-exceptions>
                        <action path="/misplaced" type="com.example.MisplacedAction"/>
                    </global-exceptions>
                    <action-mappings>
                        <action path="/missing-type"/>
                        <action type="com.example.MissingPathAction"/>
                    </action-mappings>
                </struts-config>
                """);

        List<Artifact> directArtifacts = new StrutsActionExtractor()
                .extract(projectRoot, null, diagnostic -> { });
        List<Artifact> pluginArtifacts = new StrutsXmlRetrievalPlugin().artifactExtractors().getFirst()
                .extract(projectRoot, extractionContext());

        assertThat(directArtifacts).isEmpty();
        assertThat(pluginArtifacts).isEmpty();
        assertThat(new StrutsXmlRetrievalPlugin().linkExtractors().getFirst()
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

    private void writeStrutsConfig(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
