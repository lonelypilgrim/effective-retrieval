package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AggregateEvidence;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 499 (FR-009, T014): an index written before 499 holds each {@code external.java.type} record
 * ONCE, under its owning file's cache entry, with evidence from every referencing file. Reloading that
 * entry beside a 499 contribution would mix the two shapes, so the descriptor version bump (0.1.6 ->
 * 0.1.7) makes the next run a full rebuild, after which an edit equals a fresh index.
 *
 * <p>The legacy state is the real plugin, version set back to 0.1.6, declaring no aggregate kind, with
 * each extractor's whole output folded to master's shape: every contribution of one boundary id becomes
 * one record whose evidence is {@link AggregateEvidence#sortAndCap} of the union. The test first proves
 * the cache really holds that shape, so it cannot pass against a wrapper that changed nothing.
 */
class ExternalBoundaryUpgradeTest {

    /** The java-source descriptor version before 499. Set it to the merged predecessor's on a rebase. */
    private static final String LEGACY_VERSION = "0.1.6";
    private static final String KIND = "external.java.type";
    private static final String BOUNDARY = KIND + ":org.vendor.api.Ext";

    @TempDir
    Path work;

    /** Master's once-per-run shape: one record per boundary id, at its first contribution's position. */
    static List<Artifact> foldedOncePerRun(List<Artifact> artifacts) {
        Map<String, List<Artifact>> byId = new LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            if (KIND.equals(artifact.kind())) {
                byId.computeIfAbsent(artifact.id(), ignored -> new ArrayList<>()).add(artifact);
            }
        }
        List<Artifact> out = new ArrayList<>(artifacts.size());
        for (Artifact artifact : artifacts) {
            List<Artifact> group = byId.remove(artifact.id());
            if (!KIND.equals(artifact.kind())) {
                out.add(artifact);
            } else if (group != null) {
                List<Evidence> union = group.stream().flatMap(c -> c.evidence().stream()).toList();
                out.add(new Artifact(artifact.id(), artifact.kind(), artifact.module(), artifact.name(),
                        artifact.qualifiedName(), artifact.summary(), artifact.searchableText(),
                        artifact.sourceLocation(), artifact.fields(), artifact.producer(), artifact.generationId(),
                        AggregateEvidence.sortAndCap(union)));
            }
        }
        return out;
    }

    @Test
    void anIndexFromBefore499RebuildsOnItsNextRunAndThenEditsEqualAFreshIndex() throws IOException {
        Path root = work.resolve("proj");
        fixture(root, "");
        IndexingManifest first = IncrementalOracleHarness.index(root, List.of(LegacyVersionPlugin.withArtifactLists(
                new JavaSourceRetrievalPlugin(), LEGACY_VERSION, ExternalBoundaryUpgradeTest::foldedOncePerRun)));
        assertThat(version(first)).isEqualTo(LEGACY_VERSION);

        // The cache really holds master's shape: ONE entry carries the record, spanning several files.
        List<Map.Entry<String, FileFactCache.FileFactEntry>> carriers = FileFactCache
                .load(IndexingCoordinator.workspacePath(root)).orElseThrow().entries().entrySet().stream()
                .filter(e -> e.getValue().materializedArtifacts().stream().anyMatch(a -> BOUNDARY.equals(a.id())))
                .toList();
        assertThat(carriers).singleElement().satisfies(entry -> {
            assertThat(entry.getKey()).endsWith("Alpha.java");
            Artifact cached = entry.getValue().materializedArtifacts().stream()
                    .filter(a -> BOUNDARY.equals(a.id())).findFirst().orElseThrow();
            assertThat(cached.evidence().stream().map(Evidence::sourcePath).distinct()).hasSizeGreaterThan(1);
        });

        IndexingManifest second = IncrementalOracleHarness.index(root, List.of(new JavaSourceRetrievalPlugin()));
        assertThat(version(second)).isNotEqualTo(LEGACY_VERSION);
        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("plugin_version_changed");

        // A non-owning edit: under a reloaded legacy entry this is master's case (c) duplicate.
        fixture(root, "  public void more() {}\n");
        IndexingManifest third = IncrementalOracleHarness.index(root, List.of(new JavaSourceRetrievalPlugin()));
        assertThat(IncrementalOracleHarness.runType(third)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        IncrementalOracleHarness.IndexCapture after = IncrementalOracleHarness.capture(root);

        Path fresh = work.resolve("fresh");
        fixture(fresh, "  public void more() {}\n");
        IncrementalOracleHarness.index(fresh, List.of(new JavaSourceRetrievalPlugin()));
        IncrementalOracleHarness.IndexCapture full = IncrementalOracleHarness.capture(fresh);
        assertThat(after.artifactsById()).isEqualTo(full.artifactsById());
        assertThat(after.linksByKey()).isEqualTo(full.linksByKey());
        assertThat(after.artifactsById().get(BOUNDARY).duplicateOccurrenceCount()).isNull();
    }

    private static String version(IndexingManifest manifest) {
        return manifest.pluginStatuses().stream().filter(s -> s.pluginId().equals("java-source"))
                .map(PluginStatus::version).findFirst().orElseThrow();
    }

    private static void fixture(Path root, String betaExtra) throws IOException {
        // As in 476's upgrade test: the plugin-version rebuild is the subject, so the references_type
        // default (on since 492, which moves the profile-input hash) is pinned off.
        Files.createDirectories(root);
        Files.writeString(root.resolve("retrieval-profile.yml"), "pluginSettings:\n  java-source:\n    referencesType: off\n");
        write(root, "src/main/java/com/acme/Alpha.java", holder("Alpha", ""));
        write(root, "src/main/java/com/acme/Beta.java", holder("Beta", betaExtra));
        write(root, "src/main/java/com/acme/Gamma.java", holder("Gamma", ""));
    }

    private static String holder(String name, String extra) {
        return "package com.acme;\nimport org.vendor.api.Ext;\npublic class " + name + " {\n"
                + "  private Ext held;\n" + extra + "}\n";
    }

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
