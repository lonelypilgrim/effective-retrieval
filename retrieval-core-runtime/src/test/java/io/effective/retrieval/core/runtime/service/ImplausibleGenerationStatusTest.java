package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ChainDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

/**
 * Feature 337 (T012/T013/T014) — the serving-path join: an implausible persisted histogram becomes
 * {@code freshness == "PARTIAL"} plus {@code index.implausible_histogram} on {@code status()}.
 *
 * <p><strong>What the fixture deliberately does and does not do.</strong> These cells save a manifest
 * and never build a Lucene index, so the control generation reports {@code STALE} rather than
 * {@code FRESH}. That is fine and is in fact the sharper discriminator: the implausible case must reach
 * {@code PARTIAL} and carry the new diagnostic, while the healthy case must NOT, whatever its other
 * freshness state. Indexing a thousand real methods to reach {@code FRESH} would test the indexer, not
 * the join, and would take minutes to prove a map lookup.
 */
class ImplausibleGenerationStatusTest {

    private static final String IMPLAUSIBLE = IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM;

    private static RetrievalService serviceFor(Path project) {
        return RetrievalRuntimeFactory.withPlugins(List.of(new RulePlugin())).create(project);
    }

    private static void saveManifest(Path project, Map<String, Integer> kinds, Map<String, Integer> links) {
        int artifacts = kinds.values().stream().mapToInt(Integer::intValue).sum();
        int linkCount = links.values().stream().mapToInt(Integer::intValue).sum();
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(project),
                new IndexingManifest("gen-337", artifacts, kinds, List.of(), List.of(), List.of(),
                        "2026-08-14T00:00:00Z", Map.of(), Map.of(), linkCount, links, List.of(), 0L));
    }

    private static Diagnostic find(RetrievalStatus status, String code) {
        return status.diagnostics().stream()
                .filter(d -> code.equals(d.code()))
                .findFirst()
                .orElse(null);
    }

    @Test
    void implausibleHistogramReportsPartialWithTheDiagnostic(@TempDir Path project) {
        saveManifest(project, Map.of("java.method", 47_312), Map.of("declares", 119_176));

        RetrievalStatus status = serviceFor(project).status();

        assertThat(status.freshness()).isEqualTo("PARTIAL");
        Diagnostic diagnostic = find(status, IMPLAUSIBLE);
        assertThat(diagnostic).isNotNull();
        assertThat(diagnostic.details())
                .containsEntry(IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_KIND, "java.method")
                .containsEntry(IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_KIND_COUNT, 47_312)
                .containsEntry(IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_LINK_TYPE, "calls")
                .containsEntry(IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_LINK_COUNT, 0);
        // The verdict must present itself as a heuristic, never as proof the graph is broken.
        assertThat(diagnostic.recommendedAction()).contains("heuristic");
    }

    @Test
    void aHealthyHistogramIsNotPartialFromThisCause(@TempDir Path project) {
        // SC-004 first half, at the join rather than in the registry unit.
        saveManifest(project, Map.of("java.method", 47_312), Map.of("calls", 1));

        RetrievalStatus status = serviceFor(project).status();

        assertThat(find(status, IMPLAUSIBLE)).isNull();
        assertThat(status.freshness()).isNotEqualTo("PARTIAL");
    }

    @Test
    void aCleanVerdictAssertsNoCompleteness(@TempDir Path project) {
        // T014 / US3 AS3. The absence of the diagnostic means "no recorded gap". Nothing in the
        // response may state or imply that the graph IS complete — the distinction this whole feature
        // exists to preserve, and the one a later "helpful" summary line would quietly destroy.
        saveManifest(project, Map.of("java.method", 47_312), Map.of("calls", 5000));

        RetrievalStatus status = serviceFor(project).status();

        assertThat(find(status, IMPLAUSIBLE)).isNull();
        assertThat(status.diagnostics())
                .extracting(Diagnostic::message)
                .noneMatch(m -> m != null && (m.contains("complete") || m.contains("no gaps")));
        assertThat(status.diagnostics())
                .extracting(Diagnostic::recommendedAction)
                .noneMatch(a -> a != null && a.contains("graph is complete"));
    }

    @Test
    void driftAndImplausibilityBothReportedNeitherMasksTheOther(@TempDir Path project) {
        // SC-009. The implausibility verdict is evaluated BEFORE the drift block's early return, so a
        // generation that is both drifted and implausible carries BOTH codes. Asserted rather than
        // argued from block order, because a later refactor that moves the drift return earlier would
        // silently drop the implausibility reason and every other cell would still pass.
        saveManifest(project, Map.of("java.method", 47_312), Map.of("declares", 119_176));
        RetrievalService service = serviceFor(project);
        service.recordDriftForTest("snapshot-gen-other");

        RetrievalStatus status = service.status();

        assertThat(status.freshness()).isEqualTo("PARTIAL");
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .contains(IMPLAUSIBLE, ChainDiagnosticCodes.GENERATION_DRIFT);
    }

    @Test
    void driftAloneDoesNotProduceTheImplausibilityDiagnostic(@TempDir Path project) {
        // The other half of SC-009: the two PARTIAL causes must stay distinguishable by code. A drifted
        // but structurally healthy generation must not acquire an implausibility claim it has not earned.
        saveManifest(project, Map.of("java.method", 47_312), Map.of("calls", 5000));
        RetrievalService service = serviceFor(project);
        service.recordDriftForTest("snapshot-gen-other");

        RetrievalStatus status = service.status();

        assertThat(status.freshness()).isEqualTo("PARTIAL");
        assertThat(find(status, IMPLAUSIBLE)).isNull();
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .contains(ChainDiagnosticCodes.GENERATION_DRIFT);
    }

    /** Declares the same rule the Java source plugin does, without dragging that module in. */
    private record RulePlugin() implements RetrievalPlugin {

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("rule-stub", "1.0.0", List.of(), List.of(),
                    List.of("java.method"), List.of("calls"), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<StructuralPlausibilityRule> structuralPlausibilityRules() {
            return List.of(new StructuralPlausibilityRule("java.method", 1000, "calls"));
        }
    }
}
