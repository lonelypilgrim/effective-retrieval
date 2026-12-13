package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.ClusteringDiagnosticCodes;
import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.AnchorList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ClustersSummary;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.CountList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.Generation;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.RootList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ScheduledEntry;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ScheduledEntrypoints;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.TestsSummary;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.Totals;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.UncertaintySummary;
import io.effective.retrieval.mcp.tools.GetArchitectureTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T034 (US1, touch-point 5, SC-003) — the {@code get_architecture} MCP tool serializes the "Scheduled
 * Entrypoints" section field-by-field (it is NOT auto-serialized): the entries (id/kind/scheduleKind/
 * schedule/target), order, and {@code truncated}/{@code omittedCount}. The present-but-empty section
 * serializes to an empty entries list.
 */
class GetArchitectureToolScheduledEntrypointsTest {

    private static ArchitectureOverview overviewWith(ScheduledEntrypoints scheduled) {
        return new ArchitectureOverview(
                ArchitectureOverview.STATUS_OK,
                new Generation("gen-1", null, "2026-06-07T00:00:00Z"),
                new Totals(3L, 2L, 2, 1, 1, 1),
                new CountList(List.of(new KindCount("scheduling.scheduled_method", 2)), false, 0),
                new CountList(List.of(), false, 0),
                new CountList(List.of(new KindCount("role.entry", 3)), false, 0),
                new RootList(Map.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new TestsSummary(0L, 0L, null, null),
                new ClustersSummary(0, List.of(), false, 0, ArchitectureOverview.CLUSTERING_NOT_INDEXED,
                        ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION),
                new UncertaintySummary(Map.of(), List.of(), false, 0),
                ArchitectureOverview.ModuleSpine.EMPTY,
                scheduled);
    }

    @SuppressWarnings("unchecked")
    @Test
    void serializesTheScheduledEntrypointsSectionFieldByField() {
        ScheduledEntrypoints scheduled = new ScheduledEntrypoints(List.of(
                new ScheduledEntry("scheduling.quartz_job:com.acme.ReindexJob", "scheduling.quartz_job",
                        "unknown", "unknown", "com.acme.ReindexJob"),
                new ScheduledEntry("scheduling.scheduled_method:com.acme.Jobs#nightly()",
                        "scheduling.scheduled_method", "cron", "0 0 2 * * *", "com.acme.Jobs#nightly"),
                new ScheduledEntry("scheduling.scheduled_method:com.acme.Jobs#polling()",
                        "scheduling.scheduled_method", "fixedRate", "fixedRate=5000", "com.acme.Jobs#polling")),
                false, 0);

        Map<String, Object> payload = GetArchitectureTool.toPayload(overviewWith(scheduled));
        Map<String, Object> section = (Map<String, Object>) payload.get("scheduledEntrypoints");

        assertThat(section.get("truncated")).isEqualTo(false);
        assertThat(section.get("omittedCount")).isEqualTo(0);
        List<Map<String, Object>> entries = (List<Map<String, Object>>) section.get("entries");
        assertThat(entries).hasSize(3);
        assertThat(entries.get(0)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "id", "scheduling.quartz_job:com.acme.ReindexJob",
                "kind", "scheduling.quartz_job",
                "scheduleKind", "unknown",
                "schedule", "unknown",
                "target", "com.acme.ReindexJob"));
        assertThat(entries.get(1).get("schedule")).isEqualTo("0 0 2 * * *");
        assertThat(entries.get(1).get("target")).isEqualTo("com.acme.Jobs#nightly");
        assertThat(entries.get(2).get("schedule")).isEqualTo("fixedRate=5000");
    }

    @SuppressWarnings("unchecked")
    @Test
    void serializesPresentButEmptySection() {
        Map<String, Object> payload = GetArchitectureTool.toPayload(overviewWith(ScheduledEntrypoints.EMPTY));
        Map<String, Object> section = (Map<String, Object>) payload.get("scheduledEntrypoints");
        assertThat((List<?>) section.get("entries")).isEmpty();
        assertThat(section.get("truncated")).isEqualTo(false);
        assertThat(section.get("omittedCount")).isEqualTo(0);
    }
}
