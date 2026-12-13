package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 498 US2 (FR-003) — a map-typed packet component is compacted with Rule 1/Rule 3/pass 0 exactly
 * as a top-level tool payload is, and a component that compacts to nothing costs no key.
 *
 * <p>Exercised through {@link FollowUpHint#arguments()} and {@link RankedResource#changeSurface()}, the
 * two production carriers; the serializer is never called directly, so a test cannot pass on a
 * serializer the records do not use.
 */
class CompactValueSerializerTest {

    private static FollowUpHint hint(Map<String, Object> args) {
        return new FollowUpHint(1, "impact", args, "reason", "value");
    }

    private static RankedResource withSurface(Object surface) {
        return new RankedResource(1, "a:b", "java.method", "b", "a.b", "m", "p", 1, "primary", null,
                List.of("why"), null, List.of(), List.of(), surface);
    }

    @Test
    void aRawEmptyMapIsOmitted() {
        assertThat(PacketWire.tree(hint(Map.of()))).doesNotContainKey("arguments");
        assertThat(PacketWire.tree(withSurface(Map.of()))).doesNotContainKey("changeSurface");
    }

    @Test
    void aMapThatCompactsToNothingIsOmitted() {
        Map<String, Object> hollow = new LinkedHashMap<>();
        hollow.put("a", null);
        hollow.put("b", "");
        hollow.put("c", List.of());
        hollow.put("d", Map.of());
        assertThat(PacketWire.tree(hint(hollow))).doesNotContainKey("arguments");
        assertThat(PacketWire.tree(withSurface(hollow))).doesNotContainKey("changeSurface");
    }

    @Test
    void aPopulatedMapKeepsItsKeyAndLosesOnlyItsEmptyEntries() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("artifactId", "a:b");
        args.put("note", null);
        args.put("tags", List.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> wire = (Map<String, Object>) PacketWire.tree(hint(args)).get("arguments");
        assertThat(wire).containsExactly(Map.entry("artifactId", "a:b"));
    }

    @Test
    void zeroAndFalseInsideAMapAreKept() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("depth", 0);
        args.put("limit", 0L);
        args.put("includeTests", false);
        @SuppressWarnings("unchecked")
        Map<String, Object> wire = (Map<String, Object>) PacketWire.tree(hint(args)).get("arguments");
        assertThat(wire).containsEntry("depth", 0).containsEntry("limit", 0).containsEntry("includeTests", false);
        Map<String, Object> surface = new LinkedHashMap<>();
        surface.put("omittedCount", 0);
        surface.put("truncated", false);
        @SuppressWarnings("unchecked")
        Map<String, Object> s = (Map<String, Object>) PacketWire.tree(withSurface(surface)).get("changeSurface");
        assertThat(s).containsEntry("omittedCount", 0).containsEntry("truncated", false);
    }

    @Test
    void anOrderlessMapComesOutSortedLikeATopLevelPayload() {
        Map<String, Object> unordered = new HashMap<>();
        for (String k : List.of("zeta", "alpha", "mid", "beta")) {
            unordered.put(k, k);
        }
        String json = PacketWire.json(withSurface(unordered));
        assertThat(json).contains("\"changeSurface\":{\"alpha\":\"alpha\",\"beta\":\"beta\",\"mid\":\"mid\","
                + "\"zeta\":\"zeta\"}");
    }

    @Test
    void anArrayOfEightOrMoreMapsInsideTheSurfaceIsHoistedAsAToolPayloadIs() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "r" + i);
            row.put("confidence", "EXACT");
            rows.add(row);
        }
        Map<String, Object> surface = new LinkedHashMap<>();
        surface.put("sites", rows);
        String embedded = PacketWire.json(withSurface(surface));
        String standalone = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(surface);
        assertThat(embedded).contains("\"changeSurface\":" + standalone + "}");
        assertThat(standalone).contains("sitesDefaults");
    }
}
