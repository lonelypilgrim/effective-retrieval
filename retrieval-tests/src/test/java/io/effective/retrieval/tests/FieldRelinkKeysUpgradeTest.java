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
 * Feature 469 (US5, FR-008, mutant 10): an index written before 469 stores no {@code field:}/{@code fvis:}
 * keys, so its next incremental run could keep a stale link. The descriptor version bump makes that run a
 * full rebuild instead.
 *
 * <p>The legacy state is the real plugin with only its descriptor version set back to the version before
 * 469. Reverting the bump turns run 2 into a NOOP, which this test rejects.
 */
class FieldRelinkKeysUpgradeTest {

    /** The java-source descriptor version before 469. Set it to the merged predecessor's on a rebase. */
    private static final String LEGACY_VERSION = "0.1.2";

    @TempDir
    Path work;

    @Test
    void anIndexFromBefore469RebuildsAndThenRelinksAFieldEditOnTheBoundedPath() throws IOException {
        Path root = work.resolve("proj");
        fixture(root, "protected");
        IndexingManifest first = IncrementalOracleHarness.index(root, List.of(new LegacyVersionPlugin(new JavaSourceRetrievalPlugin(), LEGACY_VERSION)));
        assertThat(version(first)).isEqualTo(LEGACY_VERSION);

        IndexingManifest second = IncrementalOracleHarness.index(root, List.of(new JavaSourceRetrievalPlugin()));

        assertThat(version(second)).isNotEqualTo(LEGACY_VERSION);
        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("plugin_version_changed");

        // A visibility-only edit of Base now re-links Sub on the bounded path. LegacyVersionPlugin
        // delegates to the current extractor, so run 1 already stored the 469 keys. This phase checks that
        // those keys work; it does not check that the rebuild wrote them. Only the version and
        // fallback-reason assertions above catch a reverted bump (mutant 10).
        fixture(root, "private");
        IndexingManifest third = IncrementalOracleHarness.index(root, List.of(new JavaSourceRetrievalPlugin()));
        assertThat(IncrementalOracleHarness.runType(third)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        IndexCapture after = IncrementalOracleHarness.capture(root);
        Path fresh = work.resolve("fresh");
        fixture(fresh, "private");
        IncrementalOracleHarness.index(fresh, List.of(new JavaSourceRetrievalPlugin()));
        IndexCapture full = IncrementalOracleHarness.capture(fresh);
        assertThat(after.linksByKey()).isEqualTo(full.linksByKey());
        assertThat(after.artifactsById()).isEqualTo(full.artifactsById());
    }

    private static void fixture(Path root, String visibility) throws IOException {
        // Feature 492 (T051, R10 unrelated subject): the plugin-version rebuild is the subject, so the
        // references_type default (on since 492, which moves the profile-input hash) is pinned off.
        Files.createDirectories(root);
        Files.writeString(root.resolve("retrieval-profile.yml"), "pluginSettings:\n  java-source:\n    referencesType: off\n");
        write(root, "src/main/java/a/Alpha.java", "package a;\npublic class Alpha { public void ping() { } }\n");
        write(root, "src/main/java/a/Base.java", "package a;\npublic class Base { " + visibility + " Alpha target; }\n");
        write(root, "src/main/java/b/Sub.java", """
                package b;
                public class Sub extends a.Base {
                    public void run() { target.ping(); }
                }
                """);
    }

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static String version(IndexingManifest manifest) {
        return manifest.pluginStatuses().stream()
                .filter(s -> s.pluginId().equals("java-source"))
                .map(PluginStatus::version)
                .findFirst()
                .orElse("<absent>");
    }
}
