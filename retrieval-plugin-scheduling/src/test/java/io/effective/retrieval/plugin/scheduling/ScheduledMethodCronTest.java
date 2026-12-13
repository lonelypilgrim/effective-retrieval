package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T018 (US1, TQ-005 item 1, SC-001) — a literal {@code @Scheduled(cron=...)} method → one
 * {@code scheduling.scheduled_method} artifact with the exact cron field, empty rate fields, empty
 * {@code schedules}, EXACT schedule confidence, the target type/method, {@code role.entry}, and evidence
 * (producer {@code scheduling}, project-relative path, 1-based line).
 */
class ScheduledMethodCronTest {

    private List<Artifact> extract() {
        return new ScheduledMethodArtifactExtractor().extract(SchedulingFixtures.root("scheduled-spring"));
    }

    private Artifact byId(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void cronMethodHasExactFieldsRoleEvidenceAndSelfTarget() {
        List<Artifact> artifacts = extract();

        List<Artifact> nightly = artifacts.stream()
                .filter(a -> a.id().equals("scheduling.scheduled_method:com.acme.Jobs#nightly()"))
                .toList();
        assertThat(nightly).hasSize(1);
        Artifact artifact = nightly.get(0);

        assertThat(artifact.kind()).isEqualTo("scheduling.scheduled_method");
        assertThat(artifact.fields())
                .containsEntry("scheduleKind", "cron")
                .containsEntry("cronExpression", "0 0 2 * * *")
                .containsEntry("fixedRate", "")
                .containsEntry("fixedDelay", "")
                .containsEntry("initialDelay", "")
                .containsEntry("schedules", List.of())
                .containsEntry("scheduleConfidence", "EXACT")
                .containsEntry("targetType", "com.acme.Jobs")
                .containsEntry("targetMethod", "nightly")
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);

        assertThat(artifact.evidence()).hasSize(1);
        Evidence evidence = artifact.evidence().get(0);
        assertThat(evidence.producer()).isEqualTo("scheduling");
        assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/Jobs.java");
        assertThat(evidence.lineStart()).isEqualTo(7);
    }
}
