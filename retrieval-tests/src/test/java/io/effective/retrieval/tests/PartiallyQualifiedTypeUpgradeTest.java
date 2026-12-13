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
 * Feature 476 (US4, FR-006, TQ-004): an index written before 476 lacks the {@code calls} links that a
 * partially qualified member type ({@code Outer.Inner}) now resolves. The descriptor version bump makes
 * its next run a full rebuild, so the links appear without {@code --force}.
 *
 * <p>The legacy state is the real plugin with only its descriptor version set back to the version before
 * 476 ({@link LegacyVersionPlugin}), as in 469 and 471.
 */
class PartiallyQualifiedTypeUpgradeTest {

    /** The java-source descriptor version before 476. Set it to the merged predecessor's on a rebase. */
    private static final String LEGACY_VERSION = "0.1.5";

    @TempDir
    Path work;

    @Test
    void anIndexFromBefore476RebuildsOnItsNextRun() throws IOException {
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
                .filteredOn(link -> link.sourceId().contains("com.acme.b.Caller"))
                .as("Outer.Inner.make() links to the member type")
                .anyMatch(link -> link.targetId().equals("java.method:com.acme.a.Outer.Inner#make()"));
    }

    private static void fixture(Path root, String extraMember) throws IOException {
        // Feature 492 (T051, R10 unrelated subject): the plugin-version rebuild is the subject, so the
        // references_type default (on since 492, which moves the profile-input hash) is pinned off.
        Files.createDirectories(root);
        Files.writeString(root.resolve("retrieval-profile.yml"), "pluginSettings:\n  java-source:\n    referencesType: off\n");
        write(root, "src/main/java/com/acme/a/Outer.java", "package com.acme.a;\npublic class Outer {\n"
                + "    public static class Inner { public static Inner make() { return null; } }\n}\n");
        write(root, "src/main/java/com/acme/b/Caller.java", "package com.acme.b;\nimport com.acme.a.Outer;\n"
                + "public class Caller {\n    public void run() { Outer.Inner.make(); }\n" + extraMember + "}\n");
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
