package io.effective.retrieval.core.runtime.recommendtests;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T015 (US1, TQ item 8, FR-018) — identical snapshot ⇒ BYTE-EQUAL serialized result regardless of
 * link/artifact insertion order.
 */
class RecommendTestsReadModelDeterminismTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String M = "java.method:org.x.Svc#save(P)";
    private static final String M2 = "java.method:org.x.Svc#load(K)";
    private static final String CLS = "java.class:org.x.Svc";

    private static RecommendTestsFixtures.Builder seed() {
        RecommendTestsFixtures.Builder b = RecommendTestsFixtures.builder()
                .method(M, "save").method(M2, "load").clazz(CLS, "Svc")
                .link(CLS, M, "declares", Confidence.EXACT)
                .link(CLS, M2, "declares", Confidence.EXACT);
        // 6 covering tests across the two methods + 3 radius callers.
        for (int i = 0; i < 6; i++) {
            String sib = "java.method:org.x.T" + i + "#t";
            String test = "test.junit.method:org.x.T" + i + "#t";
            b.method(sib, "t").testMethod(test, "t", "api/src/test/java/org/x/T" + i + ".java")
                    .link(sib, i % 2 == 0 ? M : M2, "calls", Confidence.INFERRED)
                    .link(test, sib, "same_method_as", Confidence.EXACT);
        }
        return b;
    }

    private byte[] serialize(long seed) throws Exception {
        var g = seed == 0 ? seed().build() : seed().buildShuffled(seed);
        RecommendTestsResult r = model.recommend(g, List.of(M, M2), true, 50);
        return JSON.writeValueAsBytes(r);
    }

    @Test
    void byteEqualAcrossInsertionOrders() throws Exception {
        byte[] base = serialize(0);
        for (long seed : new long[] {1, 7, 42, 9001}) {
            assertThat(serialize(seed)).as("seed " + seed).isEqualTo(base);
        }
    }
}
