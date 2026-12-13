package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 498 (T003) — the ONE-TIME capture of every {@code PacketPromptNoOpTest} identity golden's
 * pre-498 bytes, so the hash chain survives the wire change: stored bytes → sha256 equals the historical
 * hash (395's {@code head-goldens.tsv}, or 396's moved hash) → projection(stored) equals today's bytes.
 *
 * <p>Runs only with {@code -Dpre498.capture=true}, and refuses to write a file whose hash is not the
 * historical one — so it can only ever have run on a tree that still served the pre-498 wire. After
 * 498 that capture would refuse, which is the point.
 */
class Pre498PacketPromptCaptureTest {

    static final Path STORE = Path.of("src/test/resources/498/pre498-packet-prompt");

    @TempDir
    Path work;

    @Test
    void captureThePre498IdentityGoldens() throws IOException {
        assumeTrue(Boolean.getBoolean("pre498.capture"), "capture switch off");
        List<String> written = new ArrayList<>();
        int i = 0;
        for (PacketPromptNoOpTest.Golden g : PacketPromptNoOpTest.goldens()) {
            if (!"identity".equals(g.kind())) {
                continue;
            }
            Path root = work.resolve("c-" + (i++));
            Files.createDirectories(root);
            String json = PacketPromptGoldens.serialize(PacketPromptNoOpTest.casesByName().get(g.name()), root);
            assertThat(PacketPromptGoldens.sha256(json))
                    .as("`%s` must hash to its historical value before it may be stored", g.name())
                    .isEqualTo(PacketPromptNoOpTest.historicalSha256(g));
            Files.writeString(STORE.resolve(g.name() + ".json"), json, StandardCharsets.UTF_8);
            written.add(g.name());
        }
        assertThat(written).hasSizeGreaterThanOrEqualTo(10);
    }
}
