package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.SearchableText;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.SequencedMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 354, across the persistence boundary.
 *
 * <p>The unit suite in {@code retrieval-core-api} proves the compact field map preserves encounter
 * order <em>in memory</em>. That is not where feature 205's contract is cashed: the flattened
 * {@code searchableText} bytes must be identical after an artifact has been written to the fact cache
 * and read back, on a machine whose {@code ImmutableCollections.SALT} differs from the one that wrote
 * it. Every case here therefore asserts a property of the <em>reloaded</em> artifact, never of the
 * one that was saved.
 *
 * <p>Feature 354 changes no persisted format — {@code CACHE_SCHEMA_VERSION} stays {@code "173.1"} —
 * so these are regression pins on a contract that must hold unchanged, not tests of new behaviour.
 * They are the reason the representation swap can be believed at corpus scale rather than only at
 * unit scale.
 */
class CompactFieldMapPersistenceOrderTest {

    /**
     * Eight keys in a deliberately non-alphabetical, non-hash-friendly order. At two or three keys a
     * hash-ordered map agrees with encounter order often enough that a broken representation would
     * pass; eight makes coincidental agreement a 1-in-40,320 event.
     */
    private static SequencedMap<String, Object> orderedFields() {
        LinkedHashMap<String, Object> fields = new LinkedHashMap<>();
        fields.put("visibility", "public");
        fields.put("annotations", "Service");
        fields.put("packageName", "com.acme.deep");
        fields.put("returnType", "java.lang.String");
        fields.put("modifiers", "final");
        fields.put("throwsTypes", "java.io.IOException");
        fields.put("beanName", "acmeService");
        fields.put("declaringType", "com.acme.deep.Foo");
        return fields;
    }

    private static Artifact artifact(String id, Map<String, Object> fields) {
        Evidence evidence =
                new Evidence("java-source", "src/Foo.java", 10, 12, "snippet", "declared", Confidence.EXACT);
        return new Artifact(id, "java.class", "root", "Foo", "com.acme.deep.Foo", "summary",
                "", "src/Foo.java", fields, "java-source", "gen-1", List.of(evidence));
    }

    private static FileFactCache.CacheContents cacheOf(List<Artifact> artifacts) {
        FileFactCache.CacheHeader header = new FileFactCache.CacheHeader(
                FileFactCache.CACHE_SCHEMA_VERSION, "1", List.of("java-source"), "sha256:abc");
        Map<String, FileFactCache.FileFactEntry> entries = new LinkedHashMap<>();
        entries.put("src/Foo.java", new FileFactCache.FileFactEntry("sha256:deadbeef",
                artifacts, List.of(), List.of("java-source"),
                artifacts.stream().map(Artifact::id).toList()));
        return new FileFactCache.CacheContents(header, entries, Map.of(), List.of());
    }

    private static List<Artifact> saveAndReload(Path workspace, List<Artifact> artifacts) {
        FileFactCache.save(workspace, cacheOf(artifacts));
        Optional<FileFactCache.CacheContents> loaded = FileFactCache.load(workspace);
        assertThat(loaded).as("the cache just written must be readable").isPresent();
        return loaded.get().entries().get("src/Foo.java").materializedArtifacts();
    }

    /**
     * FR-011: feature 354 changes no persisted format, so it must not bump the cache schema. A bump
     * is a named {@code cache_schema_mismatch} and one full rebuild — ~19–38 minutes on liferay — and
     * it would be an odd thing to discover from an operator rather than from a spec.
     */
    @Test
    void theCacheSchemaVersionIsUnchanged() {
        assertThat(FileFactCache.CACHE_SCHEMA_VERSION).isEqualTo("173.1");
    }

    @Test
    void fieldEncounterOrderSurvivesTheFactCacheRoundTrip(@TempDir Path workspace) {
        Artifact saved = artifact("java.class:com.acme.deep.Foo", orderedFields());
        List<Artifact> reloaded = saveAndReload(workspace, List.of(saved));

        assertThat(reloaded).hasSize(1);
        assertThat(reloaded.getFirst().fields().keySet()).containsExactly(
                "visibility", "annotations", "packageName", "returnType",
                "modifiers", "throwsTypes", "beanName", "declaringType");
    }

    /**
     * The property feature 205 actually owns: the token string a reloaded artifact flattens to is
     * byte-identical to the one the original flattened to. A representation that lost order would
     * still reload every field — it would just emit them in a different order, and BM25 text would
     * silently differ between a fresh index and an incremental one.
     */
    @Test
    void flattenedSearchableTextIsByteIdenticalAfterReload(@TempDir Path workspace) {
        Artifact saved = artifact("java.class:com.acme.deep.Foo", orderedFields());
        String before = SearchableText.flatten(saved.id(), saved.kind(), saved.name(),
                saved.qualifiedName(), saved.fields());

        Artifact reloaded = saveAndReload(workspace, List.of(saved)).getFirst();
        String after = SearchableText.flatten(reloaded.id(), reloaded.kind(), reloaded.name(),
                reloaded.qualifiedName(), reloaded.fields());

        assertThat(after).isEqualTo(before);
        assertThat(after).contains("public Service com.acme.deep java.lang.String final "
                + "java.io.IOException acmeService com.acme.deep.Foo");
    }

    /**
     * A reloaded artifact's fields must still be a {@code SequencedMap}: both
     * {@code Artifact.copyFields} and {@code SearchableText.orderedValues} branch on that test, so a
     * map that reloads as a hash-salted {@code MapN} loses order at the next copy even though this
     * particular reload happened to come back in the right order.
     */
    @Test
    void reloadedFieldsAreStillSequenced(@TempDir Path workspace) {
        Artifact reloaded =
                saveAndReload(workspace, List.of(artifact("java.class:com.acme.deep.Foo", orderedFields())))
                        .getFirst();
        assertThat(reloaded.fields()).isInstanceOf(SequencedMap.class);
    }

    /** A reloaded artifact must be {@code equals} to the one that was saved, fields included. */
    @Test
    void aReloadedArtifactEqualsTheSavedOne(@TempDir Path workspace) {
        Artifact saved = artifact("java.class:com.acme.deep.Foo", orderedFields());
        Artifact reloaded = saveAndReload(workspace, List.of(saved)).getFirst();
        assertThat(reloaded).isEqualTo(saved);
        assertThat(reloaded.hashCode()).isEqualTo(saved.hashCode());
        assertThat(reloaded.fields()).isEqualTo(saved.fields());
    }

    /**
     * Order preservation must not be a property of one lucky key set. Two hundred randomly generated
     * field maps, each of a random size across the range the corpus actually exhibits (the measured
     * mean is 7.03 entries), each round-tripped and checked key-for-key.
     *
     * <p>The seed is fixed so a failure is reproducible; the point is breadth of shape, not
     * nondeterminism.
     */
    @Test
    void twoHundredRandomFieldMapsAllSurviveTheRoundTrip(@TempDir Path workspace) {
        Random random = new Random(354_20260827L);
        List<Artifact> saved = new ArrayList<>();
        List<List<String>> expectedOrders = new ArrayList<>();

        for (int i = 0; i < 200; i++) {
            int size = 1 + random.nextInt(16);
            LinkedHashMap<String, Object> fields = new LinkedHashMap<>();
            List<String> keyPool = new ArrayList<>();
            for (int k = 0; k < size; k++) {
                keyPool.add("k" + random.nextInt(1_000_000) + "_" + k);
            }
            for (String key : keyPool) {
                fields.put(key, "v" + random.nextInt(1_000_000));
            }
            expectedOrders.add(List.copyOf(fields.keySet()));
            saved.add(artifact("java.class:com.acme.deep.Foo" + i, fields));
        }

        List<Artifact> reloaded = saveAndReload(workspace, saved);

        assertThat(reloaded).hasSize(200);
        for (int i = 0; i < 200; i++) {
            assertThat(reloaded.get(i).fields().keySet())
                    .as("artifact %d field order", i)
                    .containsExactlyElementsOf(expectedOrders.get(i));
            assertThat(reloaded.get(i).fields()).isEqualTo(saved.get(i).fields());
        }
    }

    /**
     * Feature 463 replaced the "not promoted" half of the old three-branch contract: an order-less
     * map IS promoted to a sequenced one at construction, but in key-sorted order, so feature 205's
     * flatten bytes for it are exactly what they were when {@code orderedValues} sorted it at flatten.
     */
    @Test
    void nonSequencedFieldsArePromotedInSortedOrderAndFlattenAsBefore() {
        Artifact saved = artifact("java.class:com.acme.deep.Foo", new java.util.HashMap<>(orderedFields()));
        assertThat(saved.fields()).isInstanceOf(SequencedMap.class);
        assertThat(List.copyOf(saved.fields().keySet())).isSorted();
        assertThat(SearchableText.flatten(saved.id(), saved.kind(), saved.name(),
                saved.qualifiedName(), saved.fields()))
                .as("an order-less map emits its values sorted by key")
                .isEqualTo("java.class:com.acme.deep.Foo java.class Foo com.acme.deep.Foo "
                        + "Service acmeService com.acme.deep.Foo final com.acme.deep "
                        + "java.lang.String java.io.IOException public");
    }

    @Test
    void nestedOrderLessMapsAreSortedAndSequencedMapsKeepEncounterOrder() {
        LinkedHashMap<String, Object> sequenced = new LinkedHashMap<>();
        sequenced.put("zeta", "1");
        sequenced.put("alpha", "2");
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("rows", List.of(Map.of("b", "2", "a", "1", "c", "3"), sequenced));
        fields.put("byKey", Map.of(2, "two", 10, "ten", 1, "one"));
        Artifact a = artifact("java.class:com.acme.deep.Foo", fields);
        List<?> rows = (List<?>) a.fields().get("rows");
        assertThat(rows.get(0)).isInstanceOf(SequencedMap.class);
        assertThat(List.<Object>copyOf(((Map<?, ?>) rows.get(0)).keySet())).containsExactly("a", "b", "c");
        assertThat(List.<Object>copyOf(((Map<?, ?>) rows.get(1)).keySet())).containsExactly("zeta", "alpha");
        assertThat(List.<Object>copyOf(((Map<?, ?>) a.fields().get("byKey")).keySet()))
                .as("non-String keys order by String.valueOf, the key orderedValues uses")
                .containsExactly(1, 10, 2);
        assertThat(a.fields()).isEqualTo(fields);
        assertThat(rows).isUnmodifiable();
    }

    @Test
    void aSingleKeyMapIsCopiedWhenAnOrderLessMapIsNestedInsideIt() {
        Map<String, Object> outer = Map.of("outer", Map.of("b", "2", "a", "1", "c", "3"));
        Artifact a = artifact("java.class:com.acme.deep.Foo", Map.of("wrap", outer));
        Map<?, ?> normalisedOuter = (Map<?, ?>) a.fields().get("wrap");
        assertThat(normalisedOuter).isNotSameAs(outer).isEqualTo(outer);
        assertThat(List.<Object>copyOf(((Map<?, ?>) normalisedOuter.get("outer")).keySet()))
                .containsExactly("a", "b", "c");
    }

    @Test
    void deepNestingIsNormalisedAndSurvivesTheRoundTrip(@TempDir Path workspace) {
        Object deep = Map.of("l1", List.of(Map.of("l2", List.of(Map.of("z", "1", "a", "2", "m", "3",
                "q", "4", "b", "5", "y", "6", "c", "7", "x", "8")), "k", "v")));
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("deep", deep);
        fields.put("after", List.of("tail", Map.of("d", "4", "c", "3", "b", "2", "a", "1")));
        Artifact saved = artifact("java.class:com.acme.deep.Foo", fields);
        Map<?, ?> l2 = (Map<?, ?>) ((List<?>) ((Map<?, ?>) ((List<?>) ((Map<?, ?>) saved.fields().get("deep"))
                .get("l1")).get(0)).get("l2")).get(0);
        assertThat(List.<Object>copyOf(l2.keySet())).isSorted();
        List<?> after = (List<?>) saved.fields().get("after");
        assertThat(after.get(0)).isEqualTo("tail");
        assertThat(List.<Object>copyOf(((Map<?, ?>) after.get(1)).keySet())).containsExactly("a", "b", "c", "d");
        String before = SearchableText.flatten(saved.id(), saved.kind(), saved.name(), saved.qualifiedName(),
                saved.fields());
        Artifact reloaded = saveAndReload(workspace, List.of(saved)).getFirst();
        assertThat(SearchableText.flatten(reloaded.id(), reloaded.kind(), reloaded.name(),
                reloaded.qualifiedName(), reloaded.fields())).isEqualTo(before);
        assertThat(reloaded.fields()).isEqualTo(saved.fields());
    }

    @Test
    void anOrderLessTopLevelMapWithANullKeyIsStillRejected() {
        java.util.HashMap<String, Object> nullKey = new java.util.HashMap<>();
        nullKey.put(null, "1");
        nullKey.put("a", "2");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> artifact("java.class:com.acme.deep.Foo", nullKey))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("artifact field has a null key or value");
    }

    @Test
    void normalisationIsCopyOnChange() {
        List<Object> untouched = List.of("x", Map.of("only", "one"), new LinkedHashMap<>(Map.of("k", "v")));
        Map<String, Object> single = Map.of("solo", "1");
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("list", untouched);
        fields.put("single", single);
        Artifact a = artifact("java.class:com.acme.deep.Foo", fields);
        assertThat(a.fields().get("list")).isSameAs(untouched);
        assertThat(a.fields().get("single")).isSameAs(single);
    }

    /**
     * Two keys is the smallest order-less shape, and the one a hash order most often gets right by
     * accident. {@code "zz"} hashes to bucket 0 and {@code "a"} to bucket 1, so this HashMap
     * iterates unsorted; the precondition is asserted so a JDK change cannot make the case vacuous.
     */
    @Test
    void aTwoKeyOrderLessMapIsSortedAtTheTopLevelAndNested() {
        java.util.HashMap<String, Object> twoKeys = new java.util.HashMap<>();
        twoKeys.put("a", "1");
        twoKeys.put("zz", "2");
        assertThat(List.<Object>copyOf(twoKeys.keySet())).containsExactly("zz", "a");
        Artifact top = artifact("java.class:com.acme.deep.Foo", twoKeys);
        assertThat(List.<Object>copyOf(top.fields().keySet())).containsExactly("a", "zz");
        Artifact nested = artifact("java.class:com.acme.deep.Foo", Map.of("nested", twoKeys));
        Map<?, ?> normalised = (Map<?, ?>) nested.fields().get("nested");
        assertThat(List.<Object>copyOf(normalised.keySet())).containsExactly("a", "zz");
    }

    /**
     * Normalisation is linear in nesting depth. Forty sequenced levels above one order-less map would
     * take 2^40 calls if each level normalised its child twice, once to detect a change and again to
     * build the copy. The timeout runs the test in its own thread, because a same-thread timeout cannot stop CPU-bound work and would wait for it to finish.
     */
    @Test
    @org.junit.jupiter.api.Timeout(value = 10, threadMode = org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD)
    void deepSequencedNestingIsNormalisedInLinearTime() {
        Object value = Map.of("b", "2", "a", "1");
        for (int depth = 0; depth < 40; depth++) {
            LinkedHashMap<String, Object> level = new LinkedHashMap<>();
            level.put("next", value);
            value = level;
        }
        Artifact a = artifact("java.class:com.acme.deep.Foo", Map.of("root", value));
        Object cursor = a.fields().get("root");
        for (int depth = 0; depth < 40; depth++) {
            cursor = ((Map<?, ?>) cursor).get("next");
        }
        assertThat(List.<Object>copyOf(((Map<?, ?>) cursor).keySet())).containsExactly("a", "b");
    }

    /**
     * {@code String.valueOf} renders Integer {@code 1} and String {@code "1"} alike. Their order is
     * decided by the key's class, never by the salted iteration order of the map they came from.
     */
    @Test
    void keysThatRenderAlikeAreOrderedByTheirClass() {
        // Integer 1 and "1" share HashMap bucket 1, so each map iterates in insertion order: one map
        // presents them in each order, and both preconditions are asserted.
        java.util.HashMap<Object, Object> stringFirst = new java.util.HashMap<>();
        stringFirst.put("1", "string");
        stringFirst.put(1, "integer");
        java.util.HashMap<Object, Object> integerFirst = new java.util.HashMap<>();
        integerFirst.put(1, "integer");
        integerFirst.put("1", "string");
        assertThat(List.copyOf(stringFirst.keySet())).containsExactly("1", 1);
        assertThat(List.copyOf(integerFirst.keySet())).containsExactly(1, "1");
        for (Map<Object, Object> nested : List.of(stringFirst, integerFirst)) {
            Artifact a = artifact("java.class:com.acme.deep.Foo", Map.of("nested", nested));
            Map<?, ?> normalised = (Map<?, ?>) a.fields().get("nested");
            assertThat(List.<Object>copyOf(normalised.keySet())).containsExactly(1, "1");
        }
    }

    /**
     * The lazily copied top level: a sequenced map is copied because a nested value changed, and the
     * copy, not the caller's map, reaches CompactFieldMap. Its null value must still be refused.
     */
    @Test
    void aTopLevelNullValueIsRejectedWhenTheSequencedTopLevelIsCopied() {
        LinkedHashMap<String, Object> fields = new LinkedHashMap<>();
        fields.put("nested", Map.of("b", "2", "a", "1"));
        fields.put("missing", null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> artifact("java.class:com.acme.deep.Foo", fields))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("artifact field has a null key or value: missing");
    }

    /** A normalised copy is the artifact's own value, so a caller must not be able to change it. */
    @Test
    void normalisedNestedCopiesAreUnmodifiable() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("map", Map.of("b", "2", "a", "1"));
        fields.put("list", List.of(Map.of("d", "4", "c", "3")));
        LinkedHashMap<String, Object> sequenced = new LinkedHashMap<>();
        sequenced.put("inner", Map.of("f", "6", "e", "5"));
        fields.put("sequenced", sequenced);
        Artifact a = artifact("java.class:com.acme.deep.Foo", fields);
        @SuppressWarnings("unchecked")
        Map<Object, Object> sequencedCopy = (Map<Object, Object>) a.fields().get("sequenced");
        assertThat(sequencedCopy).isNotSameAs(sequenced);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sequencedCopy.put("z", "9"))
                .isInstanceOf(UnsupportedOperationException.class);
        @SuppressWarnings("unchecked")
        Map<Object, Object> map = (Map<Object, Object>) a.fields().get("map");
        @SuppressWarnings("unchecked")
        List<Object> list = (List<Object>) a.fields().get("list");
        @SuppressWarnings("unchecked")
        Map<Object, Object> inList = (Map<Object, Object>) list.get(0);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> map.put("z", "9"))
                .isInstanceOf(UnsupportedOperationException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> list.add("z"))
                .isInstanceOf(UnsupportedOperationException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> inList.put("z", "9"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    /** A list that needs a copy keeps its null elements, in place, when an earlier element is copied. */
    @Test
    void aCopiedListKeepsItsNullElements() {
        List<Object> withNull = java.util.Arrays.asList("first", null, Map.of("b", "2", "a", "1"), null);
        Artifact a = artifact("java.class:com.acme.deep.Foo", Map.of("list", withNull));
        List<?> normalised = (List<?>) a.fields().get("list");
        assertThat(normalised).isNotSameAs(withNull).hasSize(4);
        assertThat(normalised.get(0)).isEqualTo("first");
        assertThat(normalised.get(1)).isNull();
        assertThat(List.<Object>copyOf(((Map<?, ?>) normalised.get(2)).keySet())).containsExactly("a", "b");
        assertThat(normalised.get(3)).isNull();
    }

    @Test
    void nestedOrderLessMapsStillAcceptNullValuesAndTopLevelStillRejectsThem() {
        java.util.HashMap<String, Object> nested = new java.util.HashMap<>();
        nested.put("b", null);
        nested.put("a", "1");
        Artifact a = artifact("java.class:com.acme.deep.Foo", Map.of("nested", nested));
        Map<?, ?> normalised = (Map<?, ?>) a.fields().get("nested");
        assertThat(List.<Object>copyOf(normalised.keySet())).containsExactly("a", "b");
        assertThat(normalised.get("b")).isNull();
        java.util.HashMap<String, Object> topLevelNull = new java.util.HashMap<>();
        topLevelNull.put("a", "1");
        topLevelNull.put("b", null);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> artifact("java.class:com.acme.deep.Foo", topLevelNull))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("artifact field has a null key or value");
    }

    /**
     * The live single-entry shape, round-tripped. Every non-sequenced field map this repository
     * actually constructs is a one-key {@code Map.of("testClass", fqn)} / {@code Map.of("type", …)}
     * (`JUnitTestArtifactExtractor`, `StrutsActionArtifactExtractor`,
     * `TemplateArtifactExtractor`, `OfbizTestdefArtifactExtractor`), and a one-key map has only one
     * order — so for everything the tree builds today the round trip is byte-stable.
     */
    @Test
    void aSingleEntryNonSequencedFieldMapIsByteStableAcrossTheRoundTrip(@TempDir Path workspace) {
        Artifact saved = artifact("java.class:com.acme.deep.Foo", Map.of("testClass", "com.acme.FooTest"));
        String before = SearchableText.flatten(saved.id(), saved.kind(), saved.name(),
                saved.qualifiedName(), saved.fields());

        Artifact reloaded = saveAndReload(workspace, List.of(saved)).getFirst();
        String after = SearchableText.flatten(reloaded.id(), reloaded.kind(), reloaded.name(),
                reloaded.qualifiedName(), reloaded.fields());

        assertThat(after).isEqualTo(before);
    }

    /**
     * Feature 463 (ROADMAP #216): the asymmetry feature 354 characterized here is repaired. A
     * multi-entry order-less field map used to flatten SORTED on a fresh extraction and in the cache's
     * hash-salted JSON order after a reload (the reload hands back a sequenced {@code LinkedHashMap}).
     * {@code Artifact} now installs the sorted order at construction, so the cache writes it and the
     * reload keeps it.
     */
    @Test
    void multiEntryNonSequencedFieldsKeepTheirFlattenOrderAcrossTheRoundTrip(@TempDir Path workspace) {
        Artifact saved = artifact("java.class:com.acme.deep.Foo", new java.util.HashMap<>(orderedFields()));
        String before = SearchableText.flatten(saved.id(), saved.kind(), saved.name(),
                saved.qualifiedName(), saved.fields());

        Artifact reloaded = saveAndReload(workspace, List.of(saved)).getFirst();
        String after = SearchableText.flatten(reloaded.id(), reloaded.kind(), reloaded.name(),
                reloaded.qualifiedName(), reloaded.fields());

        assertThat(after).isEqualTo(before);
        assertThat(reloaded.fields()).isEqualTo(saved.fields());
        assertThat(List.copyOf(reloaded.fields().keySet())).isEqualTo(List.copyOf(saved.fields().keySet()));
    }

    /**
     * Feature 463: the live shape. Every {@code jpa.entity} carries {@code columns[]} and
     * {@code relationships[]} whose elements are multi-key {@code Map.of} maps (481 on OpenMRS, 1,966
     * on Fineract), and nested maps were never copied, so they stayed hash-salted. Before 463 the
     * OpenMRS full-versus-incremental flatten differed on 82 of 107 entities.
     */
    @Test
    void nestedMultiEntryNonSequencedMapsKeepTheirFlattenOrderAcrossTheRoundTrip(@TempDir Path workspace) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("table", "patient");
        fields.put("columns", List.of(
                Map.of("field", "patientId", "column", "patient_id", "type", "Integer", "nullable", "false",
                        "id", "true", "length", "11", "unique", "true", "insertable", "yes"),
                Map.of("field", "allergyStatus", "column", "allergy_status", "type", "String",
                        "nullable", "true", "id", "false", "length", "50", "unique", "no", "insertable", "yes")));
        fields.put("byRole", Map.of("owner", Map.of("z", "1", "a", "2", "m", "3", "q", "4", "b", "5",
                "y", "6", "c", "7", "x", "8"), "inverse", "none"));
        Artifact saved = artifact("java.class:com.acme.deep.Foo", fields);
        String before = SearchableText.flatten(saved.id(), saved.kind(), saved.name(),
                saved.qualifiedName(), saved.fields());

        Artifact reloaded = saveAndReload(workspace, List.of(saved)).getFirst();
        String after = SearchableText.flatten(reloaded.id(), reloaded.kind(), reloaded.name(),
                reloaded.qualifiedName(), reloaded.fields());

        assertThat(after).isEqualTo(before);
        assertThat(reloaded.fields()).isEqualTo(saved.fields());
    }
}
