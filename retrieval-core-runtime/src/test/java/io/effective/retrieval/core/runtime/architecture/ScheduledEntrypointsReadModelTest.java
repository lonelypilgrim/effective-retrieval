package io.effective.retrieval.core.runtime.architecture;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ScheduledEntry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T026 (US1, FR-011/FR-012, SC-003, TQ-005 item 15) — the read model populates the "Scheduled Entrypoints"
 * section generically from the {@code scheduling.*} kind STRINGS: ordered kind asc then id asc, each entry
 * with the rendered schedule + target; capped at 25 with {@code truncated}/{@code omittedCount}; present-but-
 * empty on a zero-scheduling snapshot; the same artifacts also ride the role-fed entrypoints anchor list.
 */
class ScheduledEntrypointsReadModelTest {

    private final ArchitectureReadModel model = new ArchitectureReadModel();
    private static final List<Evidence> EV =
            List.of(new Evidence("scheduling", "src/X.java", 1, 1, "", "x", Confidence.EXACT));

    private static Artifact scheduledMethod(String fqcnSig, String scheduleKind, String cron, String fixedRate,
            String targetType, String targetMethod) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("scheduleKind", scheduleKind);
        fields.put("cronExpression", cron);
        fields.put("fixedRate", fixedRate);
        fields.put("fixedDelay", "");
        fields.put("targetType", targetType);
        fields.put("targetMethod", targetMethod);
        fields.put(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);
        String id = "scheduling.scheduled_method:" + fqcnSig;
        return new Artifact(id, "scheduling.scheduled_method", "root", fqcnSig, fqcnSig, fqcnSig, fqcnSig,
                "src/X.java", Map.copyOf(fields), "scheduling", "gen-1", EV);
    }

    private static Artifact quartzJob(String fqcn) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("jobClass", fqcn);
        fields.put("executeMethod", "execute");
        fields.put("scheduleKind", "unknown");
        fields.put(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);
        String id = "scheduling.quartz_job:" + fqcn;
        return new Artifact(id, "scheduling.quartz_job", "root", fqcn, fqcn, fqcn, fqcn, "src/X.java",
                Map.copyOf(fields), "scheduling", "gen-1", EV);
    }

    private GraphSnapshot snapshot(List<Artifact> artifacts) {
        return new GraphSnapshotStore().build("gen-1", "gen-1", artifacts, List.of());
    }

    private ArchitectureOverview overview(List<Artifact> artifacts) {
        return model.overview(snapshot(artifacts),
                ArchitectureFixtures.manifest(artifacts.size(), Map.of(), Map.of()), null);
    }

    @Test
    void listsScheduledAndQuartzEntriesOrderedKindThenId() {
        List<Artifact> artifacts = new ArrayList<>(List.of(
                scheduledMethod("com.acme.Jobs#nightly()", "cron", "0 0 2 * * *", "", "com.acme.Jobs", "nightly"),
                scheduledMethod("com.acme.Jobs#polling()", "fixedRate", "", "5000", "com.acme.Jobs", "polling"),
                quartzJob("com.acme.ReindexJob")));

        ArchitectureOverview.ScheduledEntrypoints section = overview(artifacts).scheduledEntrypoints();
        assertThat(section.truncated()).isFalse();
        assertThat(section.omittedCount()).isZero();
        // kind asc (quartz_job < scheduled_method), then id asc within scheduled_method.
        assertThat(section.entries()).extracting(ScheduledEntry::id).containsExactly(
                "scheduling.quartz_job:com.acme.ReindexJob",
                "scheduling.scheduled_method:com.acme.Jobs#nightly()",
                "scheduling.scheduled_method:com.acme.Jobs#polling()");

        ScheduledEntry quartz = section.entries().get(0);
        assertThat(quartz.kind()).isEqualTo("scheduling.quartz_job");
        assertThat(quartz.scheduleKind()).isEqualTo("unknown");
        assertThat(quartz.schedule()).isEqualTo("unknown");
        assertThat(quartz.target()).isEqualTo("com.acme.ReindexJob");

        ScheduledEntry nightly = section.entries().get(1);
        assertThat(nightly.scheduleKind()).isEqualTo("cron");
        assertThat(nightly.schedule()).isEqualTo("0 0 2 * * *");
        assertThat(nightly.target()).isEqualTo("com.acme.Jobs#nightly");

        ScheduledEntry polling = section.entries().get(2);
        assertThat(polling.schedule()).isEqualTo("fixedRate=5000");

        // The same artifacts also ride the role-fed entrypoints anchor list (FR-012).
        assertThat(overview(artifacts).entrypoints().anchors()).extracting(
                ArchitectureOverview.ArchitectureAnchor::id).contains(
                "scheduling.quartz_job:com.acme.ReindexJob",
                "scheduling.scheduled_method:com.acme.Jobs#nightly()");
    }

    @Test
    void capsAt25WithTruncatedAndOmittedCount() {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            String name = String.format("com.acme.Jobs#m%02d()", i);
            artifacts.add(scheduledMethod(name, "cron", "0 0 " + i + " * * *", "", "com.acme.Jobs", "m" + i));
        }
        ArchitectureOverview.ScheduledEntrypoints section = overview(artifacts).scheduledEntrypoints();
        assertThat(section.entries()).hasSize(25);
        assertThat(section.truncated()).isTrue();
        assertThat(section.omittedCount()).isEqualTo(5);
        // The kept 25 are the DETERMINISTIC prefix (kind asc, id asc): all 30 share kind
        // scheduling.scheduled_method, so id asc keeps m00..m24 and drops m25..m29 (the omitted tail).
        assertThat(section.entries()).extracting(ScheduledEntry::id).containsExactly(
                java.util.stream.IntStream.range(0, 25)
                        .mapToObj(i -> String.format("scheduling.scheduled_method:com.acme.Jobs#m%02d()", i))
                        .toArray(String[]::new));
        assertThat(section.entries()).extracting(ScheduledEntry::id).doesNotContain(
                "scheduling.scheduled_method:com.acme.Jobs#m29()");
    }

    @Test
    void zeroSchedulingSnapshotYieldsEmptySection() {
        List<Artifact> artifacts = List.of(new Artifact("java.class:com.acme.Plain", "java.class", "root",
                "Plain", "com.acme.Plain", "Plain", "Plain", "src/Plain.java", Map.of(), "java-source", "gen-1",
                EV));
        ArchitectureOverview.ScheduledEntrypoints section = overview(artifacts).scheduledEntrypoints();
        assertThat(section).isEqualTo(ArchitectureOverview.ScheduledEntrypoints.EMPTY);
        assertThat(section.entries()).isEmpty();
        assertThat(section.truncated()).isFalse();
        assertThat(section.omittedCount()).isZero();
    }
}
