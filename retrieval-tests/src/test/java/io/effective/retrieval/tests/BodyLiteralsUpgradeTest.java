package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 470 (T040, FR-008): an index written before 470 stores no {@code bodyStringLiterals}. With no
 * file changed, its next run must still rebuild (the version moved), and the result must equal a fresh
 * index. Reverting the bump turns run 2 into a NOOP that keeps the field missing, which this rejects.
 *
 * <p>The legacy state is the real plugin with its descriptor version set back to 469's and the 470 keys
 * stripped from every artifact, as the 469 jar stored them.
 */
class BodyLiteralsUpgradeTest {

    /** The java-source descriptor version before 470 (469's). */
    private static final String LEGACY_VERSION = "0.1.3";
    private static final String METHOD = "java.method:com.acme.Hdr#write()";

    @TempDir
    Path work;

    @Test
    void anIndexFromBefore470RebuildsWithNoFileChangeAndGainsTheBodyLiterals() throws IOException {
        Path root = work.resolve("proj");
        fixture(root);
        IndexingManifest first = IncrementalOracleHarness.index(root, List.of(
                new LegacyVersionPlugin(new JavaSourceRetrievalPlugin(), LEGACY_VERSION, link -> false,
                        BodyLiteralsUpgradeTest::as469Stored)));
        assertThat(version(first)).isEqualTo(LEGACY_VERSION);
        assertThat(IncrementalOracleHarness.capture(root).artifactsById().get(METHOD).fields())
                .doesNotContainKey("bodyStringLiterals");

        IndexingManifest second = IncrementalOracleHarness.index(root, List.of(new JavaSourceRetrievalPlugin()));

        // 470 moved java-source to 0.1.4; a later feature may move it further (471: 0.1.5).
        assertThat(version(second)).isEqualTo(new JavaSourceRetrievalPlugin().descriptor().version())
                .isNotEqualTo(LEGACY_VERSION);
        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("plugin_version_changed");
        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(after.artifactsById().get(METHOD).fields())
                .containsEntry("bodyStringLiterals", List.of("Content-Disposition", "attachment"));

        Path fresh = work.resolve("fresh");
        fixture(fresh);
        IncrementalOracleHarness.index(fresh, List.of(new JavaSourceRetrievalPlugin()));
        IndexCapture full = IncrementalOracleHarness.capture(fresh);
        assertThat(after.artifactsById()).isEqualTo(full.artifactsById());
        assertThat(after.linksByKey()).isEqualTo(full.linksByKey());
    }

    private static Artifact as469Stored(Artifact artifact) {
        Map<String, Object> fields = new LinkedHashMap<>(artifact.fields());
        fields.remove("bodyStringLiterals");
        fields.remove("bodyStringLiteralsTruncated");
        fields.remove("valueTruncated");
        return new Artifact(artifact.id(), artifact.kind(), artifact.module(), artifact.name(),
                artifact.qualifiedName(), artifact.summary(), artifact.searchableText(), artifact.sourceLocation(),
                fields, artifact.producer(), artifact.generationId(), artifact.evidence());
    }

    private static void fixture(Path root) throws IOException {
        // Feature 492 (T051, R10 unrelated subject): the plugin-version rebuild is the subject, so the
        // references_type default (on since 492, which moves the profile-input hash) is pinned off.
        Files.createDirectories(root);
        Files.writeString(root.resolve("retrieval-profile.yml"), "pluginSettings:\n  java-source:\n    referencesType: off\n");
        Path file = root.resolve("src/main/java/com/acme/Hdr.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                package com.acme;
                public class Hdr {
                    public void write() { System.setProperty("Content-Disposition", "attachment"); }
                }
                """);
    }

    private static String version(IndexingManifest manifest) {
        return manifest.pluginStatuses().stream()
                .filter(s -> s.pluginId().equals("java-source"))
                .map(PluginStatus::version)
                .findFirst()
                .orElse("<absent>");
    }
}
