package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 347: a null field value must be rejected whatever {@code Map} an extractor hands over.
 *
 * <p>Construction used to funnel every field map through {@link Map#copyOf}, which rejects null keys
 * and values. This feature added a sequenced branch so that {@code SearchableText}'s deferred flatten
 * could keep insertion order — and that branch was a plain {@code LinkedHashMap} copy, which does
 * not reject anything. The same field content therefore passed or failed depending on which map
 * implementation the producer happened to use, and every map from
 * {@code JavaDeclarationArtifactFactory} is a {@code LinkedHashMap}. A
 * {@code fields.put(k, optional.orElse(null))} that had always failed loudly at construction would
 * have carried a null into the snapshot instead.
 *
 * <p>Both branches are asserted here precisely because the defect was a DIVERGENCE between them:
 * testing either one alone reproduces the hole.
 */
class ArtifactFieldNullParityTest {

    private static Artifact withFields(Map<String, Object> fields) {
        return new Artifact("java.class:app.Foo", "java.class", "root", "Foo", "app.Foo", "a class",
                "app.Foo", "src/main/java/app/Foo.java", fields, "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/main/java/app/Foo.java", 1, 2, null, "class",
                        Confidence.EXACT, EvidencePrecision.EXACT_RANGE)));
    }

    @Test
    void aNullFieldValueIsRejectedOnTheORDEREDBranch() {
        Map<String, Object> sequenced = new LinkedHashMap<>();
        sequenced.put("present", "value");
        sequenced.put("absent", null);

        assertThatThrownBy(() -> withFields(sequenced))
                .as("a LinkedHashMap takes the sequenced branch, which bypassed Map.copyOf's check")
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("absent");
    }

    @Test
    void aNullFieldValueIsRejectedOnTheUNORDEREDBranch() {
        Map<String, Object> hashed = new HashMap<>();
        hashed.put("present", "value");
        hashed.put("absent", null);

        assertThatThrownBy(() -> withFields(hashed))
                .as("the pre-existing Map.copyOf path — the behaviour the ordered branch must match")
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void aFullyPopulatedOrderedMapStillConstructs() {
        Map<String, Object> sequenced = new LinkedHashMap<>();
        sequenced.put("b", "second");
        sequenced.put("a", "first");

        // The vacuity guard: without this, a change that rejected EVERY ordered map would satisfy
        // both assertions above.
        assertThatCode(() -> withFields(sequenced)).doesNotThrowAnyException();
        org.assertj.core.api.Assertions.assertThat(withFields(sequenced).fields().keySet())
                .as("and insertion order survives, which is why the branch exists at all")
                .containsExactly("b", "a");
    }
}
