package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 495 (T013; US3-1, FR-004): a manifest the store returns -- shared across requests once memoized -- is
 * unmodifiable at EVERY depth, including the untyped values nested inside {@code Diagnostic.details} at top level
 * and inside a plugin status, and freezing changes neither the nested order nor the nested nulls.
 */
class ManifestMemoImmutabilityTest {

    @TempDir
    Path root;

    @TempDir
    Path work;

    @Test
    void everyCollectionReachableFromALoadedManifestRejectsMutation() throws Exception {
        Path file = work.resolve("rich.json");
        Files.write(file, ManifestMemoFixtures.rich(ManifestMemoFixtures.indexed(root)));

        IndexingManifest manifest = new IndexingManifestStore().load(file).orElseThrow();
        Walk walk = new Walk();
        walk.visit(manifest, "manifest", 0);

        assertThat(walk.collections).as("collections reached").isGreaterThan(20);
        assertThat(walk.deepestDetailsCollection).as("a details value nested at depth >= 2 was reached")
                .isGreaterThanOrEqualTo(2);
        assertThat(walk.mutable).as("mutable collections reached").isEmpty();
    }

    @Test
    void freezingKeepsNestedOrderAndNestedNullsExactly() throws Exception {
        Path file = work.resolve("rich.json");
        Files.write(file, ManifestMemoFixtures.rich(ManifestMemoFixtures.indexed(root)));

        IndexingManifest loaded = new IndexingManifestStore().load(file).orElseThrow();
        IndexingManifest reference = ManifestReference.load(file).orElseThrow();
        Map<String, Object> details = nested(loaded.diagnostics(), "fixture.nested_top").details();
        Map<String, Object> plugin = nested(loaded.pluginStatuses().get(0).diagnostics(), "fixture.nested_plugin").details();

        assertThat(loaded).isEqualTo(reference);
        @SuppressWarnings("unchecked")
        Map<String, Object> alpha = (Map<String, Object>) details.get("alpha");
        assertThat(new ArrayList<>(alpha.keySet())).as("insertion order, not sorted").containsExactly("m", "k");
        @SuppressWarnings("unchecked")
        Map<String, Object> k = (Map<String, Object>) alpha.get("k");
        assertThat(new ArrayList<>(k.keySet())).containsExactly("z", "a");
        assertThat(new ArrayList<Object>((List<?>) alpha.get("m"))).containsExactly(null, "x");
        @SuppressWarnings("unchecked")
        Map<String, Object> deep = (Map<String, Object>) ((List<?>) ((Map<?, ?>) ((List<?>) details.get("zeta")).get(0))
                .get("inner")).get(2);
        assertThat(deep).containsEntry("deep", null).hasSize(1);
        assertThat(plugin).isEqualTo(details);
        assertThat(details.get("big")).isEqualTo(new java.math.BigInteger("12345678901234567890"));
        assertThat(details.get("f")).isEqualTo(1.5);
        assertThat(details.get("n")).isEqualTo(7);
    }

    private static Diagnostic nested(List<Diagnostic> diagnostics, String code) {
        return diagnostics.stream().filter(d -> d.code().equals(code)).findFirst().orElseThrow();
    }

    /** A reflective walk over records and collections; every collection reached is probed for mutation. */
    private static final class Walk {
        final Map<Object, Boolean> seen = new IdentityHashMap<>();
        final List<String> mutable = new ArrayList<>();
        int collections;
        int deepestDetailsCollection;

        void visit(Object value, String path, int detailsDepth) throws Exception {
            if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean
                    || value instanceof Enum<?> || seen.put(value, Boolean.TRUE) != null) {
                return;
            }
            // Children first, probe last: a probe that SUCCEEDS (the red case) clears the collection, which would
            // otherwise hide everything nested below it from the walk.
            if (value instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> e : List.copyOf(map.entrySet())) {
                    visit(e.getValue(), path + "." + e.getKey(), next(path, detailsDepth));
                }
                probe(map, path, detailsDepth);
            } else if (value instanceof Collection<?> collection) {
                int i = 0;
                for (Object element : new ArrayList<>(collection)) {
                    visit(element, path + "[" + i++ + "]", next(path, detailsDepth));
                }
                probe(collection, path, detailsDepth);
            } else if (value.getClass().isRecord()) {
                for (RecordComponent c : value.getClass().getRecordComponents()) {
                    Object child = c.getAccessor().invoke(value);
                    visit(child, path + "." + c.getName(), c.getName().equals("details") ? 0 : -1);
                }
            } else if (value.getClass().getName().startsWith("io.effective.")) {
                throw new AssertionError("non-record domain value at " + path + ": " + value.getClass());
            }
        }

        /** Depth inside a details map: 0 is details itself, -1 is outside any details. */
        private static int next(String path, int detailsDepth) {
            return detailsDepth < 0 ? -1 : detailsDepth + 1;
        }

        private void probe(Map<?, ?> map, String path, int detailsDepth) {
            collections++;
            track(detailsDepth);
            @SuppressWarnings("unchecked")
            Map<Object, Object> raw = (Map<Object, Object>) map;
            check(path + " put", () -> raw.put("probe495", "v"));
            check(path + " clear", raw::clear);
            if (!map.isEmpty()) {
                Object anyKey = map.keySet().iterator().next();
                check(path + " remove", () -> raw.remove(anyKey));
            }
        }

        private void probe(Collection<?> collection, String path, int detailsDepth) {
            collections++;
            track(detailsDepth);
            @SuppressWarnings("unchecked")
            Collection<Object> raw = (Collection<Object>) collection;
            check(path + " add", () -> raw.add("probe495"));
            check(path + " clear", raw::clear);
            if (!collection.isEmpty()) {
                Object any = collection.iterator().next();
                check(path + " remove", () -> raw.remove(any));
            }
            if (collection instanceof Set<?>) {
                return;
            }
        }

        private void track(int detailsDepth) {
            deepestDetailsCollection = Math.max(deepestDetailsCollection, detailsDepth);
        }

        private void check(String what, Runnable mutation) {
            try {
                mutation.run();
                mutable.add(what);
            } catch (UnsupportedOperationException expected) {
                // unmodifiable, as required
            }
        }
    }

    @Test
    void theProbeItselfDetectsAMutableCollection() throws Exception {
        // Guards the guard: the walk must report a plain ArrayList nested in a record as mutable.
        record Holder(List<Object> values) {
        }
        Walk walk = new Walk();
        walk.visit(new Holder(new ArrayList<>(List.of(1))), "holder", -1);
        assertThat(walk.mutable).isNotEmpty();
        assertThatThrownBy(() -> List.copyOf(List.of(1)).add(2)).isInstanceOf(UnsupportedOperationException.class);
    }
}
