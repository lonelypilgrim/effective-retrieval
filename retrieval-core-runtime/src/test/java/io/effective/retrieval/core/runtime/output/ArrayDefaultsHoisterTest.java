package io.effective.retrieval.core.runtime.output;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 130 T004 — lossless hoist of constant fields from large homogeneous arrays.
 * Edge matrix covers the T017 review-gate cases.
 */
class ArrayDefaultsHoisterTest {

    private static Map<String, Object> record(String kind, String id, int rank) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind);
        m.put("id", id);
        m.put("rank", rank);
        return m;
    }

    private static List<Object> records(int n, String kind) {
        List<Object> list = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            list.add(record(kind, "java.method:T#m" + i + "()", i));
        }
        return list;
    }

    @Test
    @SuppressWarnings("unchecked")
    void hoistsConstantKeyWhenArrayAtOrAboveThreshold() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", records(8, "java.method"));

        Map<String, Object> out = (Map<String, Object>) ArrayDefaultsHoister.hoist(payload);

        assertThat(out).containsKey("dataDefaults");
        assertThat((Map<String, Object>) out.get("dataDefaults")).containsExactly(Map.entry("kind", "java.method"));
        List<Map<String, Object>> data = (List<Map<String, Object>>) out.get("data");
        assertThat(data).hasSize(8);
        assertThat(data).allSatisfy(r -> assertThat(r).doesNotContainKey("kind"));
        // non-constant keys (id, rank) remain on each record
        assertThat(data.get(0)).containsKeys("id", "rank");
    }

    @Test
    @SuppressWarnings("unchecked")
    void doesNotHoistBelowThreshold() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", records(7, "java.method"));

        Map<String, Object> out = (Map<String, Object>) ArrayDefaultsHoister.hoist(payload);

        assertThat(out).doesNotContainKey("dataDefaults");
        List<Map<String, Object>> data = (List<Map<String, Object>>) out.get("data");
        assertThat(data).allSatisfy(r -> assertThat(r).containsEntry("kind", "java.method"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void doesNotHoistKeyAbsentFromAnyElement() {
        List<Object> list = records(8, "java.method");
        ((Map<String, Object>) list.get(3)).remove("kind"); // partial presence
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", list);

        Map<String, Object> out = (Map<String, Object>) ArrayDefaultsHoister.hoist(payload);

        assertThat(out).doesNotContainKey("dataDefaults");
    }

    @Test
    @SuppressWarnings("unchecked")
    void doesNotHoistKeyWithDifferingValues() {
        List<Object> mixed = records(8, "java.method");
        ((Map<String, Object>) mixed.get(2)).put("kind", "spring.bean"); // mixed-kind
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", mixed);

        Map<String, Object> out = (Map<String, Object>) ArrayDefaultsHoister.hoist(payload);

        assertThat(out).doesNotContainKey("dataDefaults");
        List<Map<String, Object>> data = (List<Map<String, Object>>) out.get("data");
        assertThat(data).allSatisfy(r -> assertThat(r).containsKey("kind"));
    }

    @Test
    void leavesArrayOfPrimitivesUntouched() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tokens", List.of("a", "b", "c", "d", "e", "f", "g", "h"));

        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) ArrayDefaultsHoister.hoist(payload);

        assertThat(out).doesNotContainKey("tokensDefaults");
        assertThat(out.get("tokens")).isEqualTo(List.of("a", "b", "c", "d", "e", "f", "g", "h"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void doesNotOverwriteExistingDefaultsSibling() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", records(8, "java.method"));
        payload.put("dataDefaults", Map.of("preExisting", true));

        Map<String, Object> out = (Map<String, Object>) ArrayDefaultsHoister.hoist(payload);

        assertThat((Map<String, Object>) out.get("dataDefaults")).containsEntry("preExisting", true);
        // hoist was skipped → records keep their kind
        List<Map<String, Object>> data = (List<Map<String, Object>>) out.get("data");
        assertThat(data).allSatisfy(r -> assertThat(r).containsKey("kind"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sameKeyNameNestedAtTwoDepthsEachGetsOwnDefaults() {
        Map<String, Object> outer = new LinkedHashMap<>();
        outer.put("neighbors", records(8, "outer.kind"));
        Map<String, Object> parent = new LinkedHashMap<>();
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("neighbors", records(8, "inner.kind"));
        parent.put("section", section);
        parent.put("callers", outer);

        Map<String, Object> out = (Map<String, Object>) ArrayDefaultsHoister.hoist(parent);

        Map<String, Object> callers = (Map<String, Object>) out.get("callers");
        Map<String, Object> innerSection = (Map<String, Object>) out.get("section");
        assertThat((Map<String, Object>) callers.get("neighborsDefaults")).containsEntry("kind", "outer.kind");
        assertThat((Map<String, Object>) innerSection.get("neighborsDefaults")).containsEntry("kind", "inner.kind");
    }

    @Test
    @SuppressWarnings("unchecked")
    void mergeBackReproducesOriginal() {
        List<Object> original = records(10, "java.method");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", new ArrayList<>(original));

        Map<String, Object> out = (Map<String, Object>) ArrayDefaultsHoister.hoist(payload);
        Map<String, Object> defaults = (Map<String, Object>) out.get("dataDefaults");
        List<Map<String, Object>> stripped = (List<Map<String, Object>>) out.get("data");

        List<Map<String, Object>> reconstructed = new ArrayList<>();
        for (Map<String, Object> r : stripped) {
            Map<String, Object> merged = new LinkedHashMap<>(defaults);
            merged.putAll(r);
            reconstructed.add(merged);
        }
        assertThat(reconstructed).isEqualTo(original);
    }

    @Test
    void doesNotMutateInput() {
        List<Object> data = records(8, "java.method");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", data);

        ArrayDefaultsHoister.hoist(payload);

        assertThat(payload).containsOnlyKeys("data");
        assertThat(data).hasSize(8);
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) data.get(0);
        assertThat(first).containsEntry("kind", "java.method");
    }
}
