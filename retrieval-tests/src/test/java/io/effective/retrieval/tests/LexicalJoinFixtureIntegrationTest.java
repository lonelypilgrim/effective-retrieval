package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.lexicaljoin.LexicalLinkTypes;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 287 (AC-020, Principle IV cross-plugin integration) — indexes a tiny multi-plugin fixture
 * project (java-source + properties) end-to-end and asserts the GENERATED graph carries EXACTLY one
 * {@code lexical.resolves_config_key} link and EXACTLY one {@code lexical.binds_class} link — proving
 * capture (java-source {@code distinctiveStringLiterals}) -&gt; emission (lexical-join extractors) -&gt;
 * wiring (ServiceLoader registration) end-to-end, not just in-memory extractor units. Also confirms
 * default retrieval excludes them while {@code includeLexical=true} surfaces them.
 */
class LexicalJoinFixtureIntegrationTest {

    @TempDir
    Path projectRoot;

    private void writeAndIndex() throws Exception {
        // Join #1 source: a distinctive CONSTANT_CASE literal in a method body.
        write("src/main/java/com/acme/Dao.java",
                "package com.acme;\n"
                        + "public class Dao {\n"
                        + "  void lookup() {\n"
                        + "    String key = \"C_RESOURCES_READBYID\";\n"
                        + "  }\n"
                        + "}\n");
        // Join #1 target (key equals the literal) + Join #2 source (value is a target-class FQN).
        write("src/main/resources/db.properties",
                "C_RESOURCES_READBYID=SELECT * FROM cms_resources WHERE id=?\n"
                        + "db.vfs.driver=com.acme.CmsStorageVfsDriver\n");
        // Join #2 target.
        write("src/main/java/com/acme/CmsStorageVfsDriver.java",
                "package com.acme;\npublic class CmsStorageVfsDriver { }\n");

        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void generatedGraphCarriesExactlyOneLinkOfEachLexicalType() throws Exception {
        writeAndIndex();
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        List<Link> resolvesConfigKeyLinks = new ArrayList<>();
        List<Link> bindsClassLinks = new ArrayList<>();
        for (Link link : snapshot.linksUnboundedScan()) {
            if (LexicalLinkTypes.RESOLVES_CONFIG_KEY.equals(link.type())) {
                resolvesConfigKeyLinks.add(link);
            } else if (LexicalLinkTypes.BINDS_CLASS.equals(link.type())) {
                bindsClassLinks.add(link);
            }
        }

        assertThat(resolvesConfigKeyLinks).hasSize(1);
        assertThat(resolvesConfigKeyLinks.get(0).sourceId()).isEqualTo("java.method:com.acme.Dao#lookup()");
        assertThat(resolvesConfigKeyLinks.get(0).targetId())
                .isEqualTo("config.property:C_RESOURCES_READBYID");

        assertThat(bindsClassLinks).hasSize(1);
        assertThat(bindsClassLinks.get(0).sourceId()).isEqualTo("config.property:db.vfs.driver");
        assertThat(bindsClassLinks.get(0).targetId()).isEqualTo("java.class:com.acme.CmsStorageVfsDriver");
    }

    @Test
    void defaultRetrievalExcludesLexicalLinksAndIncludeLexicalSurfacesThem() throws Exception {
        writeAndIndex();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.index(projectRoot); // binds the facade's active project (writeAndIndex used a raw coordinator)

        RetrievalControls defaultControls = RetrievalControls.defaults();
        ImpactResult defaultResult = cli.impact(
                new ImpactQuery("config.property:C_RESOURCES_READBYID", defaultControls, null));
        assertThat(defaultResult.impacted()).extracting(ImpactHop::artifactId)
                .doesNotContain("java.method:com.acme.Dao#lookup()");

        ImpactResult lexicalResult = cli.impact(new ImpactQuery("config.property:C_RESOURCES_READBYID",
                defaultControls.withIncludeLexical(true), null));
        assertThat(lexicalResult.impacted()).extracting(ImpactHop::artifactId)
                .contains("java.method:com.acme.Dao#lookup()");
    }
}
