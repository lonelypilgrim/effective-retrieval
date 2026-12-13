package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.plugin.struts.StrutsXmlRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 504 (T018, TQ-008): an index written before 504 holds start-tag-only evidence at the start
 * tag's last line. The descriptor version bump makes its next run a full rebuild that replaces it.
 *
 * <p>The legacy state is real legacy evidence, not just a legacy version: {@link LegacyVersionPlugin}
 * reports the merge base's struts-xml version and rewrites each {@code struts.action} artifact's
 * evidence to what the merge base stored ({@code [tag end, tag end] EXACT_LINE}). The test asserts that
 * state is persisted before upgrading. struts-xml alone keeps the decision on the version check: it is
 * {@code PER_FILE_SAFE}, and a cross-file producer would force a rebuild for another reason.
 */
class XmlStartTagLinesUpgradeTest {

    /** struts-xml's descriptor version at the merge base db7f2a7f6. */
    private static final String LEGACY_VERSION = "0.1.0";

    private static final String STR = XmlStartTagLinesFixture.STRUTS;

    @TempDir
    Path work;

    @Test
    void anIndexFromBefore504IsRebuiltWithTheCorrectedStartLine() throws Exception {
        Path root = work.resolve("proj");
        XmlStartTagLinesFixture.writeStruts(root);

        IndexingManifest first = IncrementalOracleHarness.index(root, List.of(new LegacyVersionPlugin(
                new StrutsXmlRetrievalPlugin(), LEGACY_VERSION, link -> false, XmlStartTagLinesUpgradeTest::legacy)));
        assertThat(version(first)).isEqualTo(LEGACY_VERSION);
        assertThat(storedActions(root))
                .as("the legacy index really holds the merge base's evidence")
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "A struts.action:" + STR + ":5", "struts-xml " + STR + " [5,5] EXACT_LINE",
                        "A struts.action:" + STR + ":9", "struts-xml " + STR + " [9,9] EXACT_LINE"));

        IndexingManifest second = IncrementalOracleHarness.index(root, List.of(new StrutsXmlRetrievalPlugin()));

        assertThat(version(second)).isNotEqualTo(LEGACY_VERSION);
        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("plugin_version_changed");
        assertThat(storedActions(root))
                .as("the rebuild replaced the legacy evidence; the ids did not move")
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "A struts.action:" + STR + ":5", "struts-xml " + STR + " [3,5] EXACT_RANGE",
                        "A struts.action:" + STR + ":9", "struts-xml " + STR + " [9,9] EXACT_LINE"));

        IndexCapture upgraded = IncrementalOracleHarness.capture(root);
        Path fresh = work.resolve("fresh");
        XmlStartTagLinesFixture.writeStruts(fresh);
        IncrementalOracleHarness.index(fresh, List.of(new StrutsXmlRetrievalPlugin()));
        IndexCapture full = IncrementalOracleHarness.capture(fresh);
        assertThat(upgraded.artifactsById()).isEqualTo(full.artifactsById());
        assertThat(upgraded.linksByKey()).isEqualTo(full.linksByKey());
        assertThat(XmlStartTagLinesFixtureIndexTest.xmlEvidence(load(root)))
                .as("precision too, which the capture's evidence strings omit")
                .isEqualTo(XmlStartTagLinesFixtureIndexTest.xmlEvidence(load(fresh)));
    }

    /** What the merge base stored for a start-tag-only record: one line, the start tag's last. */
    private static Artifact legacy(Artifact artifact) {
        if (!artifact.kind().equals("struts.action")) {
            return artifact;
        }
        List<Evidence> evidence = artifact.evidence().stream()
                .map(e -> new Evidence(e.producer(), e.sourcePath(), e.lineEnd(), e.lineEnd(), e.snippet(),
                        e.reason(), e.confidence(), EvidencePrecision.EXACT_LINE))
                .toList();
        return new Artifact(artifact.id(), artifact.kind(), artifact.module(), artifact.name(),
                artifact.qualifiedName(), artifact.summary(), artifact.searchableText(), artifact.sourceLocation(),
                artifact.fields(), artifact.producer(), artifact.generationId(), evidence);
    }

    private static Map<String, String> storedActions(Path root) {
        Map<String, String> records = new java.util.TreeMap<>(XmlStartTagLinesFixtureIndexTest.xmlEvidence(load(root)));
        records.keySet().removeIf(key -> !key.startsWith("A struts.action:"));
        return records;
    }

    private static io.effective.retrieval.core.api.model.GraphSnapshot load(Path root) {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    private static String version(IndexingManifest manifest) {
        return manifest.pluginStatuses().stream()
                .filter(s -> s.pluginId().equals("struts-xml"))
                .map(PluginStatus::version)
                .findFirst()
                .orElse("<absent>");
    }
}
