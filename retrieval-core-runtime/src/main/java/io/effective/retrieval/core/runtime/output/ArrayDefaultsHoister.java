package io.effective.retrieval.core.runtime.output;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Feature 130, Rule 3 — lossless hoist of shared fields out of large homogeneous arrays; rule revised by
 * feature 407 (FR-008..FR-010).
 *
 * <p>Operates on the {@code Map}/{@code List}/scalar payload trees that every tool/command builds. For
 * each {@code Map} entry {@code K} whose value is a {@code List} of {@code Map}s with
 * {@code N ≥ minArraySize} elements (default {@value #DEFAULT_MIN_ARRAY_SIZE}), a key is written once into
 * a sibling {@code KDefaults} map when
 * <ul>
 *   <li>it is present on <b>every</b> element with a non-null/non-empty value, and</li>
 *   <li>its modal (JSON-equal) value is shared by all but at most {@code floor(N / 10)} elements.</li>
 * </ul>
 * Elements carrying the modal value lose the key; <b>dissenting elements keep their own value</b>. Before
 * 407 the rule was unanimity, which one {@code PROBE} row among 99 {@code EXACT} rows defeated (measured:
 * a ≤ 1-dissenter rule caught 23% of non-unanimous stored pages, the 10% rule 94%).
 *
 * <p>Exceptions ({@link HoistPolicy#DEFAULT}):
 * <ul>
 *   <li>{@code id}, {@code name}, {@code qualifiedName} are never hoisted (row identity).</li>
 *   <li>{@code location} is never hoisted whole. Instead, when every element carries a {@code location}
 *       map, the same rule applies to its {@code coordinateSource} and {@code rangePrecision} keys only,
 *       written under {@code KDefaults.location}. {@code path}, {@code startLine}, {@code endLine} are
 *       never hoisted: every pre-407 {@code <key>Defaults} reader merges one level, so a hoisted
 *       {@code path} would vanish for all of them.</li>
 *   <li>Arrays keyed {@code artifacts} are never hoisted (the grouped search page's members are hoisted
 *       page-wide into {@code artifactDefaults} by their own projection).</li>
 *   <li>A key absent from any element blocks its own hoist; a pre-existing {@code KDefaults} sibling is
 *       never overwritten; arrays of primitives and arrays below the threshold are untouched; the same
 *       array key nested at different depths each gets its own local defaults.</li>
 * </ul>
 *
 * <p><b>Reconstruction (two levels):</b>
 * {@code row = {...KDefaults, ...row}; row.location = {...KDefaults.location, ...row.location}} (an element
 * whose {@code location} was emptied by the hoist, and then removed by Rule 1, merges from {@code {}}).
 *
 * <p>This transform returns fresh {@link LinkedHashMap}/{@link ArrayList} copies and never mutates
 * the input (payloads frequently contain immutable {@code List.of(...)} values).
 */
public final class ArrayDefaultsHoister {

    /** Default minimum homogeneous-array size to hoist (feature 130 research.md Decision 5). */
    public static final int DEFAULT_MIN_ARRAY_SIZE = 8;

    /** Suffix appended to an array key to name its hoisted-constants sibling. */
    public static final String DEFAULTS_SUFFIX = "Defaults";

    private ArrayDefaultsHoister() {
    }

    /** Hoist with {@link HoistPolicy#DEFAULT}. */
    public static Object hoist(Object payload) {
        return hoist(payload, HoistPolicy.DEFAULT);
    }

    /** Hoist with {@link HoistPolicy#DEFAULT} at an explicit threshold (≥ 1). */
    public static Object hoist(Object payload, int minArraySize) {
        return hoist(payload, HoistPolicy.DEFAULT.withMinArraySize(minArraySize));
    }

    /** Hoist with an explicit policy. */
    public static Object hoist(Object payload, HoistPolicy policy) {
        return transform(payload, Objects.requireNonNull(policy, "policy"));
    }

    @SuppressWarnings("unchecked")
    private static Object transform(Object node, HoistPolicy policy) {
        if (node instanceof Map<?, ?> map) {
            // 1. Recursively transform every child first (bottom-up).
            Map<String, Object> transformed = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                transformed.put(String.valueOf(e.getKey()), transform(e.getValue(), policy));
            }
            // 2. Hoist qualifying array children into sibling <key>Defaults blocks.
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : transformed.entrySet()) {
                String key = e.getKey();
                Object value = e.getValue();
                String defaultsKey = key + DEFAULTS_SUFFIX;
                if (value instanceof List<?> list
                        && !policy.exemptArrayKeys().contains(key)
                        && list.size() >= policy.minArraySize()
                        && allMaps(list)
                        && !transformed.containsKey(defaultsKey)
                        && !out.containsKey(defaultsKey)) {
                    List<Map<String, Object>> elements = copyElements((List<Map<String, Object>>) list);
                    Map<String, Object> defaults = hoistLevel(elements, policy, policy.neverHoisted(), null);
                    for (Map.Entry<String, Set<String>> nested : policy.nestedAllowlist().entrySet()) {
                        Map<String, Object> nestedDefaults = hoistNested(elements, nested.getKey(),
                                nested.getValue(), policy);
                        if (!nestedDefaults.isEmpty()) {
                            defaults.put(nested.getKey(), nestedDefaults);
                        }
                    }
                    if (!defaults.isEmpty()) {
                        out.put(key, new ArrayList<Object>(elements));
                        out.put(defaultsKey, defaults);
                        continue;
                    }
                }
                out.put(key, value);
            }
            return out;
        }
        if (node instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object v : list) {
                out.add(transform(v, policy));
            }
            return out;
        }
        return node;
    }

    /**
     * Applies the rule to the keys of {@code elements} (mutable copies), removing hoisted keys from every
     * element that carries the modal value. {@code allowed == null} means "every key not excluded".
     */
    private static Map<String, Object> hoistLevel(List<Map<String, Object>> elements, HoistPolicy policy,
                                                  Set<String> excluded, Set<String> allowed) {
        Map<String, Object> result = new LinkedHashMap<>();
        int maxDissenters = policy.maxDissenters(elements.size());
        for (String key : new ArrayList<>(elements.get(0).keySet())) {
            if (excluded.contains(key) || (allowed != null && !allowed.contains(key))) {
                continue;
            }
            Object modal = modalValue(elements, key, maxDissenters);
            if (modal == null) {
                continue;
            }
            if (allowed != null && (modal instanceof Map<?, ?> || modal instanceof java.util.Collection<?>)) {
                // The nested descent hoists SCALARS only (FR-009); its readers merge exactly one more level.
                continue;
            }
            for (Map<String, Object> element : elements) {
                if (Objects.equals(modal, element.get(key))) {
                    element.remove(key);
                }
            }
            result.put(key, modal);
        }
        return result;
    }

    /** The FR-009 descent: the rule over the allowlisted keys of a nested map every element carries. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> hoistNested(List<Map<String, Object>> elements, String nestedKey,
                                                   Set<String> allowed, HoistPolicy policy) {
        List<Map<String, Object>> nestedMaps = new ArrayList<>(elements.size());
        for (Map<String, Object> element : elements) {
            if (!(element.get(nestedKey) instanceof Map<?, ?> nested)) {
                return Map.of();
            }
            Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) nested);
            element.put(nestedKey, copy);
            nestedMaps.add(copy);
        }
        return hoistLevel(nestedMaps, policy, Set.of(), allowed);
    }

    /**
     * The value shared by all but at most {@code maxDissenters} elements, or {@code null} when the key is
     * absent from (or empty on) any element or no value is shared widely enough.
     */
    private static Object modalValue(List<Map<String, Object>> elements, String key, int maxDissenters) {
        List<Object> values = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        for (Map<String, Object> element : elements) {
            if (!element.containsKey(key) || isEmptyValue(element.get(key))) {
                return null;
            }
            Object v = element.get(key);
            int at = indexOfEqual(values, v);
            if (at < 0) {
                values.add(v);
                counts.add(1);
                // A modal value leaves at most maxDissenters other elements, so at most maxDissenters + 1
                // distinct values: past that, no value can qualify. Exact, and it bounds the work on a
                // key of unique values (score, rank, snippet) to O(d^2) instead of O(N^2).
                if (values.size() > maxDissenters + 1) {
                    return null;
                }
            } else {
                counts.set(at, counts.get(at) + 1);
            }
        }
        int need = elements.size() - maxDissenters;
        for (int i = 0; i < values.size(); i++) {
            if (counts.get(i) >= need) {
                return values.get(i);
            }
        }
        return null;
    }

    private static int indexOfEqual(List<Object> values, Object v) {
        for (int i = 0; i < values.size(); i++) {
            if (Objects.equals(values.get(i), v)) {
                return i;
            }
        }
        return -1;
    }

    private static List<Map<String, Object>> copyElements(List<Map<String, Object>> list) {
        List<Map<String, Object>> out = new ArrayList<>(list.size());
        for (Map<String, Object> element : list) {
            out.add(new LinkedHashMap<>(element));
        }
        return out;
    }

    private static boolean allMaps(List<?> list) {
        for (Object v : list) {
            if (!(v instanceof Map<?, ?>)) {
                return false;
            }
        }
        return true;
    }

    static boolean isEmptyValue(Object v) {
        if (v == null) {
            return true;
        }
        if (v instanceof String s) {
            return s.isEmpty();
        }
        if (v instanceof Map<?, ?> m) {
            return m.isEmpty();
        }
        if (v instanceof List<?> l) {
            return l.isEmpty();
        }
        return false;
    }
}
