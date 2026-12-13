package io.effective.retrieval.core.runtime.context;

import static io.effective.retrieval.core.runtime.context.Packet501Fixture.BASE;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.CLIENT_GO;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.IMPL1_AREA;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.MODE;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.MODE_VALUES;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.SHAPE;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.SHAPE_AREA;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.WIDE;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Feature 501 (TQ-004): every packet this feature must not move, pinned from master's code before any production
 * edit.
 *
 * <p>The goldens were captured with {@code -Drelated501.capture=true} on merge base {@code 46ae40890}, under the
 * only policy master has (no declaration). {@link #policies()} grows a declared policy once the mechanism exists,
 * and every case except {@code modify} x type seed must then still equal master's bytes: an {@code understand}
 * packet and a method-seeded {@code modify} packet carry no type dependents by construction (FR-005, v4).
 */
public class RelatedContextGraph501IdentityTest {

    /** Where capture mode writes; reads go through the classpath so the test-jar carries the goldens too. */
    private static final Path GOLDEN = Path.of("src/test/resources/501/master-packets.json");
    private static final String GOLDEN_RESOURCE = "/501/master-packets.json";
    private static final String BASELINE_RESOURCE = "/link-scope-baseline-ranking.json";
    private static final String BASELINE_KEY = "_baselineSha256";
    private static final List<String> TYPE_SEEDS = List.of(SHAPE, BASE, MODE, WIDE);
    private static final List<String> METHOD_SEEDS = List.of(SHAPE_AREA, IMPL1_AREA, MODE_VALUES, CLIENT_GO);
    private static final List<Integer> SIZES = List.of(32768, 4096);

    /** The policies the goldens are asserted under: master had only the first. */
    static Map<String, RelatedExpansionPolicy> policies() {
        Map<String, RelatedExpansionPolicy> policies = new LinkedHashMap<>();
        policies.put("none", new RelatedExpansionPolicy());
        // T006: java-source's three declarations (research R8).
        policies.put("declared", RelatedExpansionPolicy501Test.declaredPolicy());
        return policies;
    }

    /** A case is invariant under declarations unless it is a modify packet seeded with a type. */
    private static boolean invariantUnderDeclarations(String name) {
        return !name.startsWith("modify|type|");
    }

    private static Map<String, String> render(RelatedExpansionPolicy policy) {
        GraphSnapshot snapshot = Packet501Fixture.snapshot();
        Map<String, String> cases = new TreeMap<>();
        for (int size : SIZES) {
            for (String seed : TYPE_SEEDS) {
                cases.put("understand|type|" + seed + "|" + size, packet(snapshot, policy, RelatedIntent.UNDERSTAND, seed, size));
                cases.put("modify|type|" + seed + "|" + size, packet(snapshot, policy, RelatedIntent.MODIFY, seed, size));
            }
            for (String seed : METHOD_SEEDS) {
                cases.put("understand|method|" + seed + "|" + size, packet(snapshot, policy, RelatedIntent.UNDERSTAND, seed, size));
                cases.put("modify|method|" + seed + "|" + size, packet(snapshot, policy, RelatedIntent.MODIFY, seed, size));
            }
        }
        return cases;
    }

    private static String packet(GraphSnapshot snapshot, RelatedExpansionPolicy policy, RelatedIntent intent,
                                 String seed, int size) {
        return ResponseJson.toJson(Packet501Fixture.assemble(snapshot, policy,
                Packet501Fixture.request(intent, seed, size)));
    }

    @Test
    void everyPinnedPacketEqualsMastersBytesUnderEveryPolicy() throws Exception {
        Map<String, String> master = render(new RelatedExpansionPolicy());
        if (Boolean.getBoolean("related501.capture")) {
            Map<String, String> golden = new TreeMap<>(master);
            golden.put(BASELINE_KEY, baselineSha());
            Files.createDirectories(GOLDEN.getParent());
            Files.writeString(GOLDEN, ResponseJson.mapper().writerWithDefaultPrettyPrinter()
                    .writeValueAsString(golden) + "\n", StandardCharsets.UTF_8);
        }
        Map<String, String> golden = golden();
        assertThat(golden).hasSize(2 * 2 * (TYPE_SEEDS.size() + METHOD_SEEDS.size()));
        assertThat(master).as("policy none").containsExactlyEntriesOf(golden);

        for (Map.Entry<String, RelatedExpansionPolicy> policy : policies().entrySet()) {
            assertInvariantPacketsEqualMaster(policy.getKey(), policy.getValue());
        }
    }

    /**
     * Every packet a declaration must not move, under {@code policy}, equals master's bytes. Public so the
     * real-classpath test in {@code retrieval-tests} can run it with the factory's own policy (T012).
     */
    public static void assertInvariantPacketsEqualMaster(String label, RelatedExpansionPolicy policy)
            throws Exception {
        Map<String, String> expected = golden();
        Map<String, String> current = render(policy);
        expected.keySet().removeIf(name -> !invariantUnderDeclarations(name));
        current.keySet().removeIf(name -> !invariantUnderDeclarations(name));
        assertThat(current).as("policy " + label).hasSize(2 * 2 * METHOD_SEEDS.size() + 2 * TYPE_SEEDS.size())
                .containsExactlyEntriesOf(expected);
    }

    private static Map<String, String> golden() throws Exception {
        try (InputStream in = RelatedContextGraph501IdentityTest.class.getResourceAsStream(GOLDEN_RESOURCE)) {
            assertThat(in).as(GOLDEN_RESOURCE).isNotNull();
            TreeMap<String, String> golden = ResponseJson.mapper().readValue(
                    new String(in.readAllBytes(), StandardCharsets.UTF_8),
                    new TypeReference<TreeMap<String, String>>() { });
            assertThat(golden.remove(BASELINE_KEY)).as("frozen baseline bytes (FR-002)").isEqualTo(baselineSha());
            return golden;
        }
    }

    static String baselineSha() throws Exception {
        try (InputStream in = RelatedExpansionPolicy.class.getResourceAsStream(BASELINE_RESOURCE)) {
            assertThat(in).as(BASELINE_RESOURCE).isNotNull();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes()));
        }
    }
}
