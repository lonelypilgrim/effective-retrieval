package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.SearchableText;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 354, the serve-path leg.
 *
 * <p>The fact cache is one of two places an artifact's fields cross a serialization boundary; the
 * graph snapshot is the other, and it is the one every {@code get_artifact} and {@code traverse}
 * answer is materialized from. Feature 342 measured {@code artifactFields} at 20.72% of live serve
 * heap, so the snapshot rebuilds these maps at scale — and it rebuilds them through
 * {@code Artifact}'s constructor, which means it goes through the compact representation.
 *
 * <p><b>The order here is feature 173's, not feature 205's, and the difference is the point.</b> The
 * snapshot serializes through a mapper configured with
 * {@code SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS} ({@code GraphSnapshotStore:39-41}, feature
 * 173 C1), so a field map lands on disk in <em>sorted-key</em> order and materializes back in that
 * order. It is <b>not</b> {@code MapOrderCanonicalizer} (feature 188): that runs at the served seam,
 * never touches the snapshot file, and would leave a {@code CompactFieldMap}'s order verbatim because
 * its {@code isOrderless} test is false for a sequenced map. Extraction-time order is a third seam
 * again: it lives in the stored {@code searchableText} that feature 205 pins, exercised by
 * {@code CompactFieldMapPersistenceOrderTest} over the fact cache.
 *
 * <p><b>This class also carries feature 354's third identity-fast-path site.</b>
 * {@code InMemoryGraphSnapshot} stores {@code a.fields()} into its {@code artifactFields} column
 * (`:136`) and hands it straight back at {@code materializeArtifact} (`:443`) — a forward through an
 * array, which the source scan in {@code ArtifactFieldsForwardingSiteTest} structurally cannot see.
 * It is the hottest of the three: it fires on every {@code get_artifact}, {@code traverse} and search
 * materialization, where the pre-354 constructor made a full {@code LinkedHashMap} copy each time.
 *
 * <p>So these cases pin the served order as <em>sorted and deterministic</em>, not as
 * encounter-preserving. A change that made the snapshot start preserving encounter order would break
 * them, and it should: it would make snapshot bytes depend on extractor iteration order again.
 * Feature 354 changes no snapshot format and none of this.
 */
class CompactFieldMapSnapshotOrderTest {

    /** Written in a deliberately non-alphabetical order, so a sorted result cannot be a coincidence. */
    private static final List<String> KEYS = List.of(
            "visibility", "annotations", "packageName", "returnType",
            "modifiers", "throwsTypes", "beanName", "declaringType");

    private static final List<String> VALUES = List.of(
            "public", "Service", "com.acme.deep", "java.lang.String",
            "final", "java.io.IOException", "acmeService", "com.acme.deep.Foo");

    /** What feature 188 canonicalizes the above to at the served seam. */
    private static final List<String> CANONICAL_KEYS = List.of(
            "annotations", "beanName", "declaringType", "modifiers",
            "packageName", "returnType", "throwsTypes", "visibility");

    private static final List<String> CANONICAL_VALUES = List.of(
            "Service", "acmeService", "com.acme.deep.Foo", "final",
            "com.acme.deep", "java.lang.String", "java.io.IOException", "public");

    private static Artifact artifact(String id) {
        LinkedHashMap<String, Object> fields = new LinkedHashMap<>();
        for (int i = 0; i < KEYS.size(); i++) {
            fields.put(KEYS.get(i), VALUES.get(i));
        }
        Evidence evidence =
                new Evidence("java-source", "src/Foo.java", 10, 12, "snippet", "declared", Confidence.EXACT);
        return new Artifact(id, "java.class", "root", "Foo", "com.acme.deep.Foo", "summary",
                "", "src/Foo.java", fields, "java-source", "gen-1", List.of(evidence));
    }

    private static Artifact saveAndLoad(Path dir, Artifact artifact) {
        InMemoryGraphSnapshot built = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-1")
                .graphGenerationId("gen-1")
                .addArtifact(artifact)
                .build();
        Path file = dir.resolve("snapshot.json");
        new GraphSnapshotStore().save(file, built);
        GraphSnapshot loaded = new GraphSnapshotStore().load(file);
        java.util.Optional<Artifact> materialized = loaded.artifact(artifact.id());
        assertThat(materialized).as("the artifact just saved must materialize").isPresent();
        return materialized.get();
    }

    @Test
    void materializedFieldsAreCanonicalizedToKeyOrder(@TempDir Path dir) {
        Artifact materialized = saveAndLoad(dir, artifact("java.class:com.acme.deep.Foo"));
        assertThat(materialized.fields().keySet()).containsExactlyElementsOf(CANONICAL_KEYS);
        assertThat(materialized.fields().values()).containsExactlyElementsOf(CANONICAL_VALUES);
        assertThat(materialized.fields()).isEqualTo(artifact("java.class:com.acme.deep.Foo").fields());
    }

    /**
     * Feature 354's third identity-fast-path site, asserted behaviourally because no source scan can
     * see it: the snapshot holds one field map per artifact and {@code materializeArtifact} forwards
     * it into every {@code Artifact} it builds. Two materializations of the same handle must therefore
     * share the map instance — before this feature each one allocated a fresh {@code LinkedHashMap}
     * copy, on every {@code get_artifact} / {@code traverse} / search answer.
     */
    @Test
    void materializationSharesTheSnapshotsFieldMapInstance(@TempDir Path dir) {
        InMemoryGraphSnapshot built = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-1")
                .graphGenerationId("gen-1")
                .addArtifact(artifact("java.class:com.acme.deep.Foo"))
                .build();

        Artifact first = built.artifact("java.class:com.acme.deep.Foo").orElseThrow();
        Artifact second = built.artifact("java.class:com.acme.deep.Foo").orElseThrow();

        // Without this the case would be vacuous: if the snapshot cached materialized artifacts,
        // the maps would be identical for a reason that has nothing to do with this feature.
        assertThat(first)
                .as("artifact(id) materializes on every call — InMemoryGraphSnapshot:273-281 holds "
                        + "columns, not Artifact objects")
                .isNotSameAs(second);
        assertThat(first.fields())
                .as("the snapshot column forwards its stored map into every materialization, so the "
                        + "compact representation's identity fast-path must return it unchanged — "
                        + "before feature 354 each of these was a fresh LinkedHashMap copy")
                .isSameAs(second.fields());
        assertThat(first.fields().keySet()).containsExactlyElementsOf(KEYS);
    }

    @Test
    void materializedFieldsAreStillSequenced(@TempDir Path dir) {
        Artifact materialized = saveAndLoad(dir, artifact("java.class:com.acme.deep.Foo"));
        assertThat(materialized.fields())
                .as("both Artifact.copyFields and SearchableText.orderedValues branch on this test, "
                        + "so a materialized map that is not sequenced loses order at the next copy")
                .isInstanceOf(SequencedMap.class);
    }

    /**
     * A materialized artifact flattens to the canonical order, deterministically. It is NOT the
     * extract-time order — the snapshot drops {@code searchableText} (feature 054) precisely because
     * it cannot reproduce it, which is why the indexed text is written from the extract-time map and
     * never from a materialized one.
     */
    @Test
    void aMaterializedArtifactFlattensToTheCanonicalOrder(@TempDir Path dir) {
        Artifact materialized = saveAndLoad(dir, artifact("java.class:com.acme.deep.Foo"));
        assertThat(SearchableText.flatten(materialized.id(), materialized.kind(), materialized.name(),
                materialized.qualifiedName(), materialized.fields()))
                .isEqualTo("java.class:com.acme.deep.Foo java.class Foo com.acme.deep.Foo "
                        + "Service acmeService com.acme.deep.Foo final com.acme.deep "
                        + "java.lang.String java.io.IOException public");
    }

    /**
     * The materialized map must be immutable. A caller holding a materialized artifact writing into
     * its fields would corrupt the shared snapshot for every other reader in the process.
     */
    @Test
    void materializedFieldsRejectMutation(@TempDir Path dir) {
        Map<String, Object> fields = saveAndLoad(dir, artifact("java.class:com.acme.deep.Foo")).fields();
        assertThat(fields).isNotEmpty();
        try {
            fields.put("injected", "value");
            throw new AssertionError("materialized fields accepted a put");
        } catch (UnsupportedOperationException expected) {
            // the contract
        }
    }
}
