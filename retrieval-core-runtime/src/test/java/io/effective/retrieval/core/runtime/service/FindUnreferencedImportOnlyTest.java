package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.A;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.C;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.LONE;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.T;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.TYPE;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.U;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.USE;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.V;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.W;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T032, L1, L2): a type referenced only by an unused import stays reported as unreferenced; an
 * explicit {@code linkType} filter counts every link of that type; {@code orphan} ignores import-only links in both
 * directions.
 */
class FindUnreferencedImportOnlyTest {

    @TempDir
    Path projectRoot;

    private List<String> ids(String mode, String linkType) {
        FindUnreferencedResult result = ImportOnlyWalkFixture.service(projectRoot).findUnreferenced(
                new FindUnreferencedRequest(mode, linkType, null, null, null, "500", null, null));
        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        return result.entries().stream().map(FindUnreferencedResult.Entry::artifactId).toList();
    }

    @Test
    void noIncomingIgnoresAnUnusedImportUnlessTheLinkTypeIsNamed() {
        // T's only counted inbound link is U's field reference; V's unused import is not walked, Lone's only
        // inbound link is W's unused import.
        assertThat(ids("no_incoming", null)).containsExactlyInAnyOrder(U, V, C, W, LONE);
        // Naming the link type counts every references_type link, import-only ones included: T and Lone drop out.
        assertThat(ids("no_incoming", TYPE)).containsExactlyInAnyOrder(A, U, V, C, USE, W);
    }

    @Test
    void orphanIgnoresImportOnlyLinksInBothDirections() {
        // V, W and Lone have no counted link either way; U references T, C declares use().
        assertThat(ids("orphan", null)).containsExactlyInAnyOrder(LONE, W, V);
    }
}
