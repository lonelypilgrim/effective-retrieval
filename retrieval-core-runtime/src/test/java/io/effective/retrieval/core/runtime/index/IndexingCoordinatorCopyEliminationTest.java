package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 task T023 (FR-010).
 *
 * <p>Verifies that {@link RoleAssignmentService.Result} produces immutable
 * list instances via {@code List.copyOf} — which is the precondition that
 * makes T027's defensive-copy removal in {@code IndexingCoordinator.java}
 * lines 179-180 safe.
 *
 * <p>Background: T027 removed the legacy
 * {@code artifacts = new ArrayList<>(roleAssignment.artifacts())} wrap
 * because {@code RoleAssignmentService.Result}'s compact constructor
 * already applies {@code List.copyOf} (line 311). This test pins that
 * invariant — if a future change makes Result's lists mutable, the
 * IndexingCoordinator must re-introduce a defensive copy.
 *
 * <p>Identity-load-bearing assertions: when the input list to the Result
 * constructor is already an immutable {@code List} (the common case
 * because the inputs come from {@code .stream().toList()} inside
 * {@code RoleAssignmentService.assign}), {@code List.copyOf} returns the
 * same instance. The test verifies this end-to-end identity preservation.
 */
class IndexingCoordinatorCopyEliminationTest {

    @Test
    void resultProducesImmutableArtifactsAndLinks() {
        List<Artifact> artifacts = List.of(artifact("java.class:A"));
        List<Link> links = List.of();

        RoleAssignmentService.Result result = new RoleAssignmentService.Result(
                artifacts, links, List.of(), Map.of());

        // Mutating the result's lists must throw — proves they're immutable
        // and IndexingCoordinator's removal of the defensive ArrayList wrap
        // is safe.
        Artifact extra = artifact("java.class:Extra");
        Link extraLink = link("java.class:A", "java.class:Extra", "calls");
        assertThat(result.artifacts()).isUnmodifiable();
        assertThat(result.links()).isUnmodifiable();
    }

    @Test
    void resultPreservesIdentityWhenInputIsAlreadyImmutable() {
        // When the input to Result is already an immutable List (e.g.,
        // from .stream().toList() inside RoleAssignmentService.assign),
        // List.copyOf returns the same instance. This is the identity
        // chain that makes IndexingCoordinator's
        // `artifacts = roleAssignment.artifacts()` correct without a
        // defensive ArrayList wrap.
        List<Artifact> immutableArtifacts = List.of(artifact("java.class:A"), artifact("java.class:B"));
        List<Link> immutableLinks = List.of();

        RoleAssignmentService.Result result = new RoleAssignmentService.Result(
                immutableArtifacts, immutableLinks, List.of(), Map.of());

        // Same Java object — List.copyOf identity preservation guarantees this.
        assertThat(result.artifacts()).isSameAs(immutableArtifacts);
        assertThat(result.links()).isSameAs(immutableLinks);
    }

    private static Artifact artifact(String id) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "module", id, id, "summary " + id,
                "search " + id, "src/" + id + ".java", Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/" + id + ".java", 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static Link link(String sourceId, String targetId, String type) {
        return new Link(sourceId + ":" + type + ":" + targetId, sourceId, targetId, type,
                Confidence.EXACT, "test link", Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/link.xml", 4, 4, "", "fixture", Confidence.EXACT)));
    }
}
