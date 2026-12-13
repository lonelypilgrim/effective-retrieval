package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 256 — the packaged distribution loads the ofbiz-entity plugin via ServiceLoader and indexes
 * a golden entitymodel corpus end-to-end. The corpus is written INLINE into the {@code @TempDir}
 * project root (mirroring {@link StrutsXmlDistributionRuntimeTest}), NOT copied from a cross-module
 * test-resource.
 */
class OfbizEntityDistributionRuntimeTest {
    @Test
    void distributionRuntimeDiscoversAndRunsOfbizEntityPlugin(@TempDir Path project) throws IOException {
        writeEntityModel(project, """
                <?xml version="1.0" encoding="UTF-8"?>
                <entitymodel>
                    <entity entity-name="Party">
                        <field name="partyId" type="id"/>
                    </entity>
                    <view-entity entity-name="OrderHeaderAndItems"/>
                </entitymodel>
                """);
        RetrievalPlugin plugin = ofbizPlugin();
        ExtractionContext context = extractionContext(project);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, context);

        assertThat(plugin.descriptor().id()).isEqualTo("ofbiz-entity");
        assertThat(plugin.descriptor().artifactKinds()).containsExactly("db.table");
        assertThat(plugin.descriptor().linkTypes()).containsExactly("reads", "writes");
        assertThat(plugin.descriptor().diagnostics()).containsExactly(
                "ofbiz.entity.reduced_precision",
                "ofbiz.entity.unresolved_entity_name",
                "ofbiz.entity.entity_not_modeled",
                "ofbiz.entity.view_entity_skipped",
                "ofbiz.entity.entity_name_conflict",
                "ofbiz.entity.xml_parse_failure");

        // The physical entity mints PARTY; the view mints nothing.
        List<Artifact> tables = artifacts.stream().filter(a -> "db.table".equals(a.kind())).toList();
        assertThat(tables).extracting(Artifact::id)
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=u:PARTY");
    }

    private RetrievalPlugin ofbizPlugin() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> plugin.descriptor().id().equals("ofbiz-entity"))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "ofbiz-entity plugin not found on distribution runtime classpath"));
    }

    private ExtractionContext extractionContext(Path project) {
        return new ExtractionContext(profile(project), query -> {
            throw new AssertionError("Artifact lookup was not expected");
        });
    }

    private ProjectProfile profile(Path project) {
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), Map.of(), "test");
    }

    private void writeEntityModel(Path project, String xml) throws IOException {
        Path target = project.resolve("entitydef/entitymodel.xml");
        Files.createDirectories(target.getParent());
        Files.writeString(target, xml);
    }
}
