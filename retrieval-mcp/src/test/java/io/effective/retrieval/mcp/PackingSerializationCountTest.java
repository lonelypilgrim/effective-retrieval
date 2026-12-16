package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.output.MethodTrace;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 453 (SVC-03, FR-004): the exact number of {@code RelatedContextPacker.pack} invocations and of
 * {@code ResponseJson.toJson} serializations nested inside them for ONE warm near-floor assemble
 * ({@code maxResponseSize} 6000) on the 50-class corpus. A change to the packer's trial-and-error loop moves
 * the serialization pin and must update it deliberately. Values: {@code specs/453-packing-allocation/evidence/count-pin.txt}.
 */
@Isolated("JFR method tracing is JVM-wide; the thread filter is the attribution, isolation keeps it quiet")
class PackingSerializationCountTest {

    static final String PACK = "RelatedContextPacker::pack";
    static final String TO_JSON = "ResponseJson::toJson";
    static final List<String> FILTERS = List.of(
            "io.effective.retrieval.core.runtime.context.RelatedContextPacker::pack",
            "io.effective.retrieval.core.runtime.output.ResponseJson::toJson");
    static final String FULL = "{\"prompt\":\"change C1 m\"}";
    static final String NEAR_FLOOR = "{\"prompt\":\"change C1 m\",\"maxResponseSize\":6000}";

    @TempDir
    static Path dir;

    private static McpToolGateway gateway;

    @BeforeAll
    static void index() throws Exception {
        Path root = dir.resolve("corpus");
        ServingVerificationHarness.corpus(root, 50);
        gateway = ServingVerificationHarness.indexedGateway(root);
        for (int i = 0; i < 5; i++) {
            ServingVerificationHarness.call(gateway, "assemble_related_context", FULL);
            ServingVerificationHarness.call(gateway, "assemble_related_context", NEAR_FLOOR);
        }
    }

    @Test
    void aWarmNearFloorAssemblePacksOnceWithThePinnedSerializations() throws Exception {
        int full = bytes(ServingVerificationHarness.call(gateway, "assemble_related_context", FULL).toString());
        int trimmed = bytes(ServingVerificationHarness.call(gateway, "assemble_related_context", NEAR_FLOOR).toString());
        assertThat(full).as("precondition: the full packet exceeds the limit, so the loop runs").isGreaterThan(6000);
        assertThat(trimmed).as("precondition: the limit trims").isLessThan(full);
        MethodTrace.Result trace = MethodTrace.trace(dir, FILTERS, 1,
                () -> ServingVerificationHarness.call(gateway, "assemble_related_context", NEAR_FLOOR));
        System.out.println("PACKING-PIN full=" + full + " trimmed=" + trimmed + " pack=" + trace.count(PACK)
                + " nestedToJson=" + trace.nestedCount(PACK, TO_JSON) + " allToJson=" + trace.count(TO_JSON)
                + " rawPackEvents=" + trace.calls().stream().filter(c -> c.key().equals(PACK)).count());
        assertThat(trace.count(PACK)).as("pack invocations").isEqualTo(1);
        // Feature 498 moved this pin 35 → 26 deliberately WITHOUT touching the loop: packet rows lost their
        // null/empty keys (ROADMAP #303/#304), so fewer rows must be dropped before the packet fits 6000
        // bytes, and each dropped row is one trial serialization. 453's count-pin.txt records the pre-498
        // value; the move is evidenced in specs/498-response-economy/evidence/breakage-census.md.
        // Feature 501 moved it 26 → 34, again WITHOUT touching the loop. "change C1 m" is a modify packet seeded with
        // the class C1, so its declared dependents (references_type / extends / implements) now enter it. The full
        // packet grows 16,759 → 18,597 bytes, and eight more rows are dropped to fit 6000. With java-source's
        // packetExpansions() emptied the count is 26 again (specs/501-references-type-packet-expansion/evidence/verify.md).
        // Feature 587: the corpus is a ring of new Cn().m() calls. The previously missing directed
        // method edges add three resources and five paths. Keep the cost visible at the same 6000-byte cap.
        var packet = ServingVerificationHarness.call(gateway, "assemble_related_context", FULL);
        assertThat(packet.path("rankedResources").size()).isEqualTo(13);
        assertThat(packet.path("relationshipPaths").size()).isEqualTo(15);
        boolean recovered = false;
        for (var path : packet.path("relationshipPaths")) {
            if (path.path("sourceId").asText().equals("java.method:demo.p0.C0#m()")
                    && path.path("targetId").asText().equals("java.method:demo.p0.C1#m()")
                    && path.path("pathLength").asInt() == 1) {
                assertThat(path.path("path").get(0).path("linkType").asText()).isEqualTo("calls");
                recovered = true;
            }
        }
        assertThat(recovered).as("immediate new C1().m() proof in the untrimmed packet").isTrue();
        assertThat(trimmed).isLessThanOrEqualTo(6000);
        assertThat(trace.nestedCount(PACK, TO_JSON)).as("serializations inside pack").isEqualTo(80);
    }

    private static int bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }
}
