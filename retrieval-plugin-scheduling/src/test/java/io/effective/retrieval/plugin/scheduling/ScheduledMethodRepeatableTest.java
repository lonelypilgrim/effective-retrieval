package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T020 (US1, FR-005, TQ-005 item 6) — a repeatable {@code @Schedules}/multi-{@code @Scheduled} method →
 * ONE artifact whose primary fields hold the FIRST source-order schedule and whose {@code schedules} list
 * carries the rest; a 9-stacked method caps {@code schedules} at EXACTLY 8; exactly ONE self
 * {@code scheduling.runs} link per artifact.
 */
class ScheduledMethodRepeatableTest {

    private List<Artifact> extract() {
        return new ScheduledMethodArtifactExtractor().extract(SchedulingFixtures.root("scheduled-repeatable"));
    }

    private Artifact byId(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> schedules(Artifact artifact) {
        return (List<Map<String, Object>>) artifact.fields().get("schedules");
    }

    @Test
    void schedulesContainerYieldsOneArtifactWithPrimaryFirstAndRestInSchedules() {
        List<Artifact> artifacts = extract();

        List<Artifact> container = artifacts.stream()
                .filter(a -> a.id().equals("scheduling.scheduled_method:com.acme.MultiJob#container()"))
                .toList();
        assertThat(container).hasSize(1);
        Artifact artifact = container.get(0);

        // Primary = the FIRST schedule in source order (the cron).
        assertThat(artifact.fields()).containsEntry("scheduleKind", "cron")
                .containsEntry("cronExpression", "0 0 1 * * *");
        // The remaining one schedule rides the bounded schedules list.
        List<Map<String, Object>> rest = schedules(artifact);
        assertThat(rest).hasSize(1);
        assertThat(rest.get(0)).containsEntry("scheduleKind", "fixedRate")
                .containsEntry("fixedRate", "7000");
    }

    @Test
    void nineStackedScheduledCapsSchedulesAtEight() {
        Artifact stacked = byId(extract(), "scheduling.scheduled_method:com.acme.MultiJob#stacked()");
        // Primary holds the 1st; the additional schedules list is capped at EXACTLY 8 (the next 8 of 9).
        assertThat(stacked.fields()).containsEntry("fixedRate", "1");
        List<Map<String, Object>> rest = schedules(stacked);
        assertThat(rest).hasSize(8);
        assertThat(rest.get(0)).containsEntry("fixedRate", "2");
        assertThat(rest.get(7)).containsEntry("fixedRate", "9");
    }

    @Test
    void repeatableMethodHasExactlyOneSelfRunsLink() {
        List<Artifact> artifacts = new ArrayList<>(extract());
        // Mint a real-shaped java.method target so the self link resolves EXACT.
        artifacts.add(javaMethod("com.acme.MultiJob#container()"));
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new SchedulingLinkExtractor().extract(artifacts, diagnostics::add);

        List<Link> runs = links.stream()
                .filter(l -> l.sourceId().equals("scheduling.scheduled_method:com.acme.MultiJob#container()"))
                .toList();
        assertThat(runs).hasSize(1);
        assertThat(runs.get(0).targetId()).isEqualTo("java.method:com.acme.MultiJob#container()");
    }

    private static Artifact javaMethod(String fqcnSig) {
        return new Artifact("java.method:" + fqcnSig, "java.method", "root", fqcnSig, fqcnSig, fqcnSig,
                fqcnSig, "com/acme/MultiJob.java", Map.of(), "java-source", "gen-1",
                List.of(new io.effective.retrieval.core.api.model.Evidence("java-source",
                        "com/acme/MultiJob.java", 1, 1, "", "x",
                        io.effective.retrieval.core.api.model.Confidence.EXACT)));
    }
}
