package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Feature 292 (T006, FR-018, SC-006) — getById exact-first injectivity. */
class LuceneGetByIdInjectivityTest {

    private LuceneArtifactSearch lucene;

    @BeforeEach
    void setUp() {
        lucene = new LuceneArtifactSearch();
        lucene.index(List.of(
                type("java.class:com.example.Foo", "Foo"),
                type("java.class:com.example.foo", "foo")), "gen-1");
    }

    @Test
    void exactCaseIdsRoundTripToTheirOwnArtifact() {
        assertThat(lucene.getById("java.class:com.example.Foo").map(Artifact::name))
                .contains("Foo");
        assertThat(lucene.getById("java.class:com.example.foo").map(Artifact::name))
                .contains("foo");
    }

    @Test
    void wrongCaseFallsBackToNormalizedLookup() {
        Optional<Artifact> hit = lucene.getById("java.class:COM.example.FOO");
        assertThat(hit).isPresent();
    }

    @Test
    void rejectsNullBlankAndUnknownIds() {
        assertThat(lucene.getById(null)).isEmpty();
        assertThat(lucene.getById("")).isEmpty();
        assertThat(lucene.getById("   ")).isEmpty();
        assertThat(lucene.getById("java.class:missing.Type")).isEmpty();
        assertThat(new LuceneArtifactSearch().getById("java.class:com.example.Foo")).isEmpty();
    }

    @Test
    void getByIdTrimsSurroundingWhitespace() {
        assertThat(lucene.getById("  java.class:com.example.Foo  ").map(Artifact::name))
                .contains("Foo");
    }

    private static Artifact type(String id, String name) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, "java.class", "root", name, id.substring(id.indexOf(':') + 1),
                "s", "t", "F.java:L1", Map.of(), "p", "gen-1", List.of(evidence));
    }
}
