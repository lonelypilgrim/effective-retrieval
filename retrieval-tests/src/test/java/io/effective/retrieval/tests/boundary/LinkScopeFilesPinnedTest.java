package io.effective.retrieval.tests.boundary;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.plugin.java.JavaLinkTypeContribution;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 490 (T036, FR-012): the allowlist consumers stay unchanged because nothing they read names the new link
 * type. The two link-scope baselines (ranking and clustering) are pinned byte for byte at their merge-base
 * content, and java-source's tier map holds exactly its three pre-490 entries, so {@code references_type} carries
 * no ranking tier. A future change to any of them must be a deliberate edit to this test.
 */
class LinkScopeFilesPinnedTest {

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        while (here != null && !(Files.exists(here.resolve("pom.xml"))
                && Files.exists(here.resolve("retrieval-core-runtime")))) {
            here = here.getParent();
        }
        return here;
    }

    private static String sha256(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    @Test
    void theLinkScopeBaselinesAreByteIdentical() throws Exception {
        Path root = repoRoot();
        assertThat(sha256(root.resolve("retrieval-core-runtime/src/main/resources/link-scope-baseline-ranking.json")))
                .isEqualTo("cdce2cc8a4f60ce6de392a6161ca4f8f3c19bc951b7bf04d1e7d0b38d968586a");
        assertThat(sha256(root.resolve("retrieval-cluster-core/src/main/resources/link-scope-baseline-clustering.json")))
                .isEqualTo("bb64c703958f463f9364cdd0e5de5b5c7747d70fd500cb46d25286636a091727");
    }

    @Test
    void theJavaTierMapHasNoEntryForTheNewLink() {
        assertThat(new JavaLinkTypeContribution().linkTypeTiers()).isEqualTo(Map.of(
                "calls", LinkTypeTier.STRUCTURAL_MEDIUM,
                "declares", LinkTypeTier.STRUCTURAL_MEDIUM,
                "has_risk", LinkTypeTier.WEAK));
    }
}
