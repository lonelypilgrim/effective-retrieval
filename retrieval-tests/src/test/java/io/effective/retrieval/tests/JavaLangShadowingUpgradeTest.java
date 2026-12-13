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
 * Feature 471 (US4, FR-006, TQ-004, mutant 9): an index written before 471 may hold {@code calls} links
 * from an unimported {@code java.lang} name to a project homonym. The descriptor version bump makes its
 * next run a full rebuild, so those links are not kept.
 *
 * <p>The legacy state is the real plugin with only its descriptor version set back to the version before
 * 471 ({@link LegacyVersionPlugin}). It delegates to the current extractor, so only the version and
 * fallback-reason assertions catch a reverted bump; the last phase checks the rebuilt index equals a
 * fresh one after a one-file edit.
 */
class JavaLangShadowingUpgradeTest {

    /** The java-source descriptor version before 471. Set it to the merged predecessor's on a rebase. */
    private static final String LEGACY_VERSION = "0.1.4";

    @TempDir
    Path work;

    @Test
    void anIndexFromBefore471RebuildsOnItsNextRun() throws IOException {
        Path root = work.resolve("proj");
        fixture(root, "");
        IndexingManifest first = IncrementalOracleHarness.index(root,
                List.of(new LegacyVersionPlugin(new JavaSourceRetrievalPlugin(), LEGACY_VERSION)));
        assertThat(version(first)).isEqualTo(LEGACY_VERSION);

        IndexingManifest second = IncrementalOracleHarness.index(root, List.of(new JavaSourceRetrievalPlugin()));

        assertThat(version(second)).isNotEqualTo(LEGACY_VERSION);
        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("plugin_version_changed");

        fixture(root, "    public void more() { }\n");
        IncrementalOracleHarness.index(root, List.of(new JavaSourceRetrievalPlugin()));
        IndexCapture after = IncrementalOracleHarness.capture(root);
        Path fresh = work.resolve("fresh");
        fixture(fresh, "    public void more() { }\n");
        IncrementalOracleHarness.index(fresh, List.of(new JavaSourceRetrievalPlugin()));
        IndexCapture full = IncrementalOracleHarness.capture(fresh);
        assertThat(after.linksByKey()).isEqualTo(full.linksByKey());
        assertThat(after.artifactsById()).isEqualTo(full.artifactsById());
        assertThat(full.linksByKey().values())
                .as("the caller declares its methods, so the filter below sees its links")
                .anyMatch(link -> link.sourceId().contains("com.acme.b.Caller"));
        assertThat(full.linksByKey().values())
                .filteredOn(link -> link.sourceId().contains("com.acme.b.Caller"))
                .as("the unimported Error.of() means java.lang.Error")
                .noneMatch(link -> link.targetId().contains("com.acme.a.Error"));
    }

    private static void fixture(Path root, String extraMember) throws IOException {
        // Feature 492 (T051, R10 unrelated subject): the plugin-version rebuild is the subject, so the
        // references_type default (on since 492, which moves the profile-input hash) is pinned off.
        Files.createDirectories(root);
        Files.writeString(root.resolve("retrieval-profile.yml"), "pluginSettings:\n  java-source:\n    referencesType: off\n");
        write(root, "src/main/java/com/acme/a/Error.java",
                "package com.acme.a;\npublic class Error { public static Error of() { return null; } }\n");
        write(root, "src/main/java/com/acme/b/Caller.java", "package com.acme.b;\npublic class Caller {\n"
                + "    public void run() { Error.of(); }\n" + extraMember + "}\n");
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
