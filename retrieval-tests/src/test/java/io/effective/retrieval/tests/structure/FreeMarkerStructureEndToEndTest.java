package io.effective.retrieval.tests.structure;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 073 — end-to-end proof that FTL metadata IS retrievable via {@code describe_artifact_structure}
 * (refuting the May-31 report's "FTL metadata not extracted" claim, which tested {@code search}). An FTL
 * file is indexed through the REAL ServiceLoader plugin set + {@link IndexingCoordinator}, then
 * {@link ArtifactStructureService#describe} returns the rich {@link io.effective.retrieval.plugin.freemarker.FreeMarkerStructureProvider}
 * sections (NOT the generic fallback) — including the new Feature 073 "Imports" section.
 */
class FreeMarkerStructureEndToEndTest {

    @TempDir
    Path projectRoot;

    private final ArtifactStructureService structure =
            new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());

    @Test
    void ftlTemplateMetadataIsSurfacedThroughDescribeIncludingImports() throws IOException {
        write("webapp/WEB-INF/templates/detailByEvent.ftl", String.join("\n",
                "<#import \"/lib/common.ftl\" as c>",
                "<#include \"header.ftl\">",
                "<#macro renderRow row></#macro>",
                "<form action=\"/save\" method=\"POST\">${event.id}</form>",
                "<@security.authorize access=\"hasRole('ADMIN')\">",
                "<script src=\"/js/app.js\"></script>"));

        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        new IndexingCoordinator(new LuceneArtifactSearch(), graphStore, new IndexingManifestStore(), plugins)
                .index(projectRoot);
        GraphSnapshot snapshot = graphStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        String ftlId = "ftl.template:webapp/WEB-INF/templates/detailByEvent.ftl";
        assertThat(snapshot.artifact(ftlId)).as("ftl.template indexed").isPresent();

        ArtifactStructure result = structure.describe(snapshot, StructureRequest.of(ftlId), List.of());

        // Rich provider sections, NOT the generic fallback.
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("artifact_structure.generic_fallback");
        assertThat(result.sections()).extracting(StructureSection::name)
                .contains("formActions", "includes", "imports", "macros", "modelVars",
                        "securityExpressions", "scriptRefs");
        // The new Imports section carries the imported library path.
        StructureSection imports = section(result, "imports");
        assertThat(imports.title()).isEqualTo("Imports");
        assertThat(imports.items()).extracting(StructureSectionItem::label).containsExactly("/lib/common.ftl");
        // Includes stays distinct from imports.
        assertThat(section(result, "includes").items()).extracting(StructureSectionItem::label)
                .containsExactly("header.ftl");
    }

    private static StructureSection section(ArtifactStructure result, String name) {
        return result.sections().stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
