package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Feature 396 — the producer of {@code measurement/pre-change-capture.json}, the oracle contract C9
 * asserts against.
 *
 * <p>It is disabled unless {@code -Dpacket396.capture=<path>} is given, because its ONE job is to be
 * run on a scratch git worktree at the merge base — a tree where this feature's production change does
 * not exist. An in-tree golden regenerated from this branch would be a record of what the change does;
 * identity is a claim about a tree that no longer exists, and SC-004 exists to enforce that distinction.
 *
 * <p>Procedure (also in {@code measurement/capture.md}):
 * <pre>
 *   git worktree add --detach &lt;scratch&gt; a68d7e899
 *   cp .../PacketChangeSurfaceFixture.java .../PacketChangeSurfaceCaptureTest.java &lt;scratch&gt;/...
 *   cd &lt;scratch&gt; &amp;&amp; ./mvnw -o -pl retrieval-core-runtime -Djacoco.skip=true \
 *       -Dtest=PacketChangeSurfaceCaptureTest -Dpacket396.capture=/tmp/pre-change-capture.json test
 * </pre>
 */
class PacketChangeSurfaceCaptureTest {

    @Test
    @EnabledIfSystemProperty(named = "packet396.capture", matches = ".+")
    void writeTheMergeBaseCapture() throws Exception {
        Map<String, Object> capture = new LinkedHashMap<>();
        for (String arm : PacketChangeSurfaceFixture.IDENTITY_ARMS) {
            PacketChangeSurfaceFixture.CountingFixContextPort port =
                    new PacketChangeSurfaceFixture.CountingFixContextPort();
            RelatedContextResponse packet = PacketChangeSurfaceFixture.identityArm(arm, port);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("json", ResponseJson.toJson(packet));
            entry.put("portCalls", port.callCount());
            capture.put(arm, entry);
        }
        Path out = Path.of(System.getProperty("packet396.capture"));
        Files.writeString(out, ResponseJson.toJson(capture), StandardCharsets.UTF_8);
    }
}
