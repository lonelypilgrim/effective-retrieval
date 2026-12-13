package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 468 (US5, FR-007, mutant 9): an index written by the java-source plugin at {@code 0.1.1} — before
 * import-aware resolution — rebuilds on the next run and gains the import-decided link it lacked.
 *
 * <p>The legacy state is the real plugin with only its descriptor version set back to {@code 0.1.1} and
 * its link extractor dropping the {@code calls} link an old jar could not produce (the receiver's simple
 * name was ambiguous before 468). Reverting the version bump turns run 2 into a NOOP that keeps the stale
 * index, which this test rejects.
 */
class ImportAwareResolutionUpgradeTest {

    private static final String LEGACY_VERSION = "0.1.1";
    private static final String CALLER = "java.method:c.ImportsA#m()";
    private static final String TARGET = "java.constructor:a.Cache#<init>()";

    @TempDir
    Path work;

    @Test
    void anIndexFromTheLegacyVersionRebuildsAndGainsTheImportDecidedLink() throws IOException {
        Path root = fixture(work.resolve("proj"));
        IndexingManifest first = IncrementalOracleHarness.index(root, List.of(new LegacyVersionPlugin(
                new JavaSourceRetrievalPlugin(), LEGACY_VERSION,
                l -> l.sourceId().equals(CALLER) && "calls".equals(l.type()))));
        assertThat(version(first)).isEqualTo(LEGACY_VERSION);
        assertThat(callsFrom(IncrementalOracleHarness.capture(root), CALLER)).isEmpty();

        IndexingManifest second = IncrementalOracleHarness.index(root, List.of(new JavaSourceRetrievalPlugin()));

        assertThat(version(second)).isNotEqualTo(LEGACY_VERSION);
        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(second.generationId()).isNotEqualTo(first.generationId());
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("plugin_version_changed");
        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(callsFrom(after, CALLER)).containsExactly(TARGET);

        Path fresh = fixture(work.resolve("fresh"));
        IncrementalOracleHarness.index(fresh, List.of(new JavaSourceRetrievalPlugin()));
        IndexCapture full = IncrementalOracleHarness.capture(fresh);
        assertThat(after.linksByKey()).isEqualTo(full.linksByKey());
        assertThat(after.artifactsById()).isEqualTo(full.artifactsById());
    }

    private static Path fixture(Path root) throws IOException {
        // Feature 492 (T051, R10 unrelated subject): the plugin-version rebuild is the subject, so the
        // references_type default (on since 492, which moves the profile-input hash) is pinned off.
        write(root, "retrieval-profile.yml", "pluginSettings:\n  java-source:\n    referencesType: off\n");
        write(root, "src/main/java/a/Cache.java", "package a;\npublic class Cache { public Cache() { } }\n");
        write(root, "src/main/java/b/Cache.java", "package b;\npublic class Cache { public Cache() { } }\n");
        write(root, "src/main/java/c/ImportsA.java", """
                package c;
                import a.Cache;
                public class ImportsA { public void m() { new Cache(); } }
                """);
        return root;
    }

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static List<String> callsFrom(IndexCapture capture, String sourceId) {
        return capture.linksByKey().values().stream()
                .filter(l -> l.sourceId().equals(sourceId) && l.key().contains("|calls|"))
                .map(l -> l.targetId())
                .sorted()
                .toList();
    }

    private static String version(IndexingManifest manifest) {
        return manifest.pluginStatuses().stream()
                .filter(s -> s.pluginId().equals("java-source"))
                .map(PluginStatus::version)
                .findFirst()
                .orElse("<absent>");
    }
}
