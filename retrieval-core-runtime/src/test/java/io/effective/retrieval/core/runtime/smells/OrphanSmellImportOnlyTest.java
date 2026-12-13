package io.effective.retrieval.core.runtime.smells;

import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.LONE;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.C;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.U;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.V;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.W;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 490 (T032, L3): {@code detect_smells}' orphan check does not count an import-only inbound link, so a type
 * referenced only by an unused import is an orphan. L4 (the untested-impact pre-gate) only skips a walk whose
 * W1/W2 BFS would cross no counted link either, so it changes no count; its call is pinned by
 * {@code DefaultWalkPolicyCallSitesTest}.
 */
class OrphanSmellImportOnlyTest {

    @Test
    void aTypeReferencedOnlyByAnUnusedImportIsAnOrphan() {
        var result = new GraphSmellService().detectSmells(ImportOnlyWalkFixture.snapshot(), "CURRENT",
                new DetectSmellsRequest(null, Set.of(GraphSmellService.KIND_ORPHAN), 50, null, null));

        // The orphan smell reads inbound links only: Lone (inbound = one unused import) is an orphan, T (inbound
        // = a field reference) is not.
        assertThat(result.findings()).flatExtracting(SmellFinding::subjects).containsExactlyInAnyOrder(U, V, C, W, LONE);
    }
}
