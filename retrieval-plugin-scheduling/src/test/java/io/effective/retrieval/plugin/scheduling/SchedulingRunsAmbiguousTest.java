package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T047 (US3, TQ-005 item 10, SC-004) — ambiguity deterministic-pick over {@code scheduled-ambiguous/}: the
 * {@code @Scheduled run()} entrypoint's {@code (FQCN,"run")} name lookup matches BOTH overloads
 * ({@code run()} and {@code run(String)}), so the link resolves EXACT to the lexicographically-smallest
 * candidate id (== {@code get(0)} of the id-sorted candidate list) and emits exactly ONE
 * {@code scheduling.target_ambiguous} (WARN) carrying {@code resolutionStrategy}/{@code candidateCount}/
 * {@code pickedMethodId}/{@code rejectedMethodIds}.
 */
class SchedulingRunsAmbiguousTest {

    private List<Artifact> indexAll() {
        Path root = SchedulingFixtures.root("scheduled-ambiguous");
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.addAll(new JavaSourceArtifactExtractor().extract(root));
        artifacts.addAll(new ScheduledMethodArtifactExtractor().extract(root));
        return artifacts;
    }

    @Test
    void ambiguousTargetPicksLexicographicallySmallestWithWarn() {
        List<Artifact> artifacts = indexAll();

        // The id-sorted candidate methods for (com.acme.Ambiguous, "run").
        List<String> candidates = artifacts.stream()
                .filter(a -> a.kind().equals("java.method"))
                .filter(a -> a.qualifiedName().startsWith("com.acme.Ambiguous#run("))
                .map(Artifact::id)
                .sorted(Comparator.naturalOrder())
                .toList();
        assertThat(candidates).hasSize(2);
        String smallest = candidates.get(0);

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new SchedulingLinkExtractor().extract(artifacts, diagnostics::add);

        Link runs = links.stream()
                .filter(l -> l.sourceId().equals("scheduling.scheduled_method:com.acme.Ambiguous#run()"))
                .findFirst().orElseThrow();
        assertThat(runs.confidence().name()).isEqualTo("EXACT");
        assertThat(runs.targetId()).isEqualTo(smallest);

        List<Diagnostic> ambiguous = diagnostics.stream()
                .filter(d -> d.code().equals("scheduling.target_ambiguous"))
                .toList();
        assertThat(ambiguous).hasSize(1);
        Diagnostic warn = ambiguous.get(0);
        assertThat(warn.severity().name()).isEqualTo("WARN");
        assertThat(warn.details())
                .containsEntry("resolutionStrategy", "lexicographically-smallest-id")
                .containsEntry("candidateCount", 2)
                .containsEntry("pickedMethodId", smallest);
        assertThat(warn.details().get("rejectedMethodIds")).isEqualTo(candidates.subList(1, 2));
    }
}
