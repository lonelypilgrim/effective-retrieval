package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 511 (FR-004, pre-impl gate r1): an index written by entrypoint-xml 0.2.0, whose class-only routes
 * carry no handler value in their summary or text, is rebuilt by the next run without {@code --force}: the
 * manifest's plugin version differs, so the run is a {@code plugin_version_changed} fallback. The legacy
 * state is {@link LegacyVersionPlugin} at 0.2.0 with the merge-base text restored on class-only artifacts.
 * entrypoint-xml is not per-file safe, so an unchanged tree is always rebuilt, and it declares no file type
 * domain, so an incremental run re-extracts it too ({@code index.unsafe_plugin_reextracted}). The text
 * therefore refreshes on every run today, with or without the bump (final diff gate Opus r1). The bump is the
 * convention and a guard should entrypoint-xml ever gain a type domain or skip: this test pins that the
 * version mismatch is what rebuilds (reverting the bump makes run 2 an incremental re-index), and
 * {@link #withoutTheBumpTheIncrementalRunReExtractsAnyway} pins why the text refreshes without it.
 */
class XmlHandlerSearchTextUpgradeTest {

    private static final String LEGACY_VERSION = "0.2.0";
    private static final String PREFIX = "XML-config entrypoint ";

    @TempDir
    Path work;

    @Test
    void anIndexFrom510IsRebuiltAndItsClassOnlyRoutesBecomeFindable() throws Exception {
        Path root = work.resolve("proj");
        XmlHandlerSearchTextRuntimeTest.writeFixture(root);

        IndexingManifest first = IncrementalOracleHarness.index(root, legacyPlugins());
        assertThat(version(first)).isEqualTo(LEGACY_VERSION);
        assertThat(summaries(root))
                .as("the legacy index really holds the merge base's summary for the class-only routes")
                .containsEntry(XmlHandlerSearchTextRuntimeTest.BROWSE, PREFIX + "browseCatalog")
                .containsEntry(XmlHandlerSearchTextRuntimeTest.DISPATCH, PREFIX + "dispatchShipment");
        assertThat(found(root, legacyPlugins(), "OrderEvents")).doesNotContain(XmlHandlerSearchTextRuntimeTest.BROWSE);

        // entrypoint-xml is not PER_FILE_SAFE, so an UNCHANGED tree always takes a full rebuild
        // (unchanged_tree_cross_file_producer) whatever the version. A one-file Java edit is the incremental
        // path, which only the version mismatch turns into a rebuild.
        editJava(root);
        IndexingManifest second = IncrementalOracleHarness.index(root, livePlugins());

        assertThat(version(second)).isEqualTo(new EntrypointXmlRetrievalPlugin().descriptor().version())
                .isNotEqualTo(LEGACY_VERSION);
        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("plugin_version_changed");
        assertThat(summaries(root))
                .containsEntry(XmlHandlerSearchTextRuntimeTest.BROWSE,
                        PREFIX + "browseCatalog → com.acme.order.OrderEvents")
                .containsEntry(XmlHandlerSearchTextRuntimeTest.DISPATCH, PREFIX + "dispatchShipment → orderHandler");
        assertThat(found(root, livePlugins(), "OrderEvents"))
                .contains(XmlHandlerSearchTextRuntimeTest.BROWSE);

        Path fresh = work.resolve("fresh");
        XmlHandlerSearchTextRuntimeTest.writeFixture(fresh);
        editJava(fresh);
        IncrementalOracleHarness.index(fresh, livePlugins());
        IndexCapture upgraded = IncrementalOracleHarness.capture(root);
        IndexCapture full = IncrementalOracleHarness.capture(fresh);
        assertThat(upgraded.artifactsById()).isEqualTo(full.artifactsById());
        assertThat(upgraded.linksByKey()).isEqualTo(full.linksByKey());
        assertThat(summaries(root)).isEqualTo(summaries(fresh));

        // Run 3, the same one-file edit pattern with the live plugin on both sides: incremental, no rebuild.
        XmlHandlerSearchTextRuntimeTest.write(root, ORDER_EVENTS, javaSource("second"));
        IndexingManifest third = IncrementalOracleHarness.index(root, livePlugins());
        assertThat(IncrementalOracleHarness.runType(third)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(summaries(root)).isEqualTo(summaries(fresh));
    }

    @Test
    void withoutTheBumpTheIncrementalRunReExtractsAnyway() throws Exception {
        // The legacy text under the LIVE version: no version mismatch, so run 2 is incremental. entrypoint-xml
        // has no type domain, so it is re-extracted anyway and the route becomes findable without a rebuild.
        Path root = work.resolve("same-version");
        XmlHandlerSearchTextRuntimeTest.writeFixture(root);
        String live = new EntrypointXmlRetrievalPlugin().descriptor().version();
        IncrementalOracleHarness.index(root, List.of(new JavaSourceRetrievalPlugin(),
                new LegacyVersionPlugin(new EntrypointXmlRetrievalPlugin(), live, link -> false,
                        XmlHandlerSearchTextUpgradeTest::legacy)));
        assertThat(summaries(root)).containsEntry(XmlHandlerSearchTextRuntimeTest.BROWSE, PREFIX + "browseCatalog");

        editJava(root);
        IndexingManifest second = IncrementalOracleHarness.index(root, livePlugins());

        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(second.diagnostics())
                .filteredOn(d -> d.code().equals(IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTED))
                .anySatisfy(d -> assertThat(d.details()).containsEntry("pluginId", "entrypoint-xml"));
        assertThat(summaries(root)).containsEntry(XmlHandlerSearchTextRuntimeTest.BROWSE,
                PREFIX + "browseCatalog → com.acme.order.OrderEvents");
        assertThat(found(root, livePlugins(), "OrderEvents")).contains(XmlHandlerSearchTextRuntimeTest.BROWSE);
    }

    private static final String ORDER_EVENTS = "src/main/java/com/acme/order/OrderEvents.java";

    private static void editJava(Path root) throws Exception {
        XmlHandlerSearchTextRuntimeTest.write(root, ORDER_EVENTS, javaSource("first"));
    }

    /** OrderEvents with one extra comment: the same artifacts, new bytes. */
    private static String javaSource(String edit) {
        return "package com.acme.order;\n"
                + "// edit " + edit + "\n"
                + "public class OrderEvents {\n"
                + "  public String submit(String id) { return id; }\n"
                + "}\n";
    }

    /**
     * No spring-beans: it is a cross-file producer, so with it an unchanged tree always takes a full rebuild
     * ({@code unchanged_tree_cross_file_producer}) and a reverted bump would rebuild anyway. Without it, a
     * one-file Java edit is incremental unless the version differs (run 3 is incremental).
     */
    private static List<RetrievalPlugin> livePlugins() {
        return List.of(new JavaSourceRetrievalPlugin(), new EntrypointXmlRetrievalPlugin());
    }

    private static List<RetrievalPlugin> legacyPlugins() {
        return List.of(new JavaSourceRetrievalPlugin(),
                new LegacyVersionPlugin(new EntrypointXmlRetrievalPlugin(), LEGACY_VERSION, link -> false,
                        XmlHandlerSearchTextUpgradeTest::legacy));
    }

    /** What entrypoint-xml 0.2.0 stored for a class-only artifact: no handler value in summary or text. */
    @SuppressWarnings("unchecked")
    private static Artifact legacy(Artifact a) {
        if (!a.producer().equals("entrypoint-xml") || !a.fields().containsKey("handlerType")
                || a.fields().containsKey("handlerMethod")) {
            return a;
        }
        Object service = a.fields().get("serviceName");
        Object urls = a.fields().get("urlPatterns");
        String summary = PREFIX + a.name() + (service == null ? "" : " invokes service " + service);
        String text = String.join(" ", a.id(), a.name(), urls == null ? "" : String.join(" ", (List<String>) urls),
                "", "", service == null ? "" : service.toString());
        return new Artifact(a.id(), a.kind(), a.module(), a.name(), a.qualifiedName(), summary, text,
                a.sourceLocation(), a.fields(), a.producer(), a.generationId(), a.evidence());
    }

    /**
     * Every stored entrypoint-xml artifact's summary. The snapshot does not keep searchableText (054 FR-004),
     * so the text is observed through search ({@link #found}), not here.
     */
    private static Map<String, String> summaries(Path root) {
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        Map<String, String> out = new TreeMap<>();
        StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter(a -> a.producer().equals("entrypoint-xml"))
                .forEach(a -> out.put(a.id(), a.summary()));
        return out;
    }

    private static List<String> found(Path root, List<RetrievalPlugin> plugins, String query) {
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(plugins).create(root);
        service.loadStoredIndex(root);
        return service.searchArtifacts(query, null, null, RetrievalControls.defaults()).stream()
                .map(RankedResult::artifactId).toList();
    }

    private static String version(IndexingManifest manifest) {
        return manifest.pluginStatuses().stream()
                .filter(s -> s.pluginId().equals("entrypoint-xml"))
                .map(PluginStatus::version)
                .findFirst()
                .orElse("<absent>");
    }
}
