package io.effective.retrieval.core.runtime.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 396 — captures the PRE-396 bytes of the one identity golden this feature moves, so
 * {@link PacketChangeSurfaceGoldenDeltaTest} can state the delta as an enumerated leaf diff rather
 * than as a handful of weak shape assertions.
 *
 * <p>Disabled unless {@code -Dpacket396.goldenCapture=<path>}: its one job is to run on a scratch git
 * worktree at the merge base. The diff gate found the first version of the delta test asserting
 * {@code rankedResources.size() >= 3} and {@code prompt.isNotEmpty()}, which stays green if a score, a
 * summary, a path or an evidence record moves — an enumeration that cannot fail is not an enumeration.
 */
class PacketChangeSurfaceGoldenCaptureTest {

    @Test
    @EnabledIfSystemProperty(named = "packet396.goldenCapture", matches = ".+")
    void writeThePreChangeGolden(@TempDir Path work) throws Exception {
        PacketPromptGoldens.Case theCase = PacketPromptGoldens.cases().stream()
                .filter(c -> "explicit-intent-modify".equals(c.name())).findFirst().orElseThrow();
        Path root = work.resolve("golden");
        Files.createDirectories(root);
        Files.writeString(Path.of(System.getProperty("packet396.goldenCapture")),
                PacketPromptGoldens.serialize(theCase, root), StandardCharsets.UTF_8);
    }
}
