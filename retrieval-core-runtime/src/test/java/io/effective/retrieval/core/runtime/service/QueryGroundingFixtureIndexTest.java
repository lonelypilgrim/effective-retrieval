package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.index.lucene.ArtifactSearchIndexFixture;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Feature 369 — a FIXTURE index writer, gated on {@code q369.buildFixtureIndex} and inert in every
 * ordinary run. It exists so the two deciding q369 classes can be exercised end to end before a real
 * corpus index is built: the Phase-3 gate has to show that the oracle goes red on a sabotaged
 * evaluator and that the emitter writes a complete channel, and both need a real Lucene directory
 * with a generation stamp.
 *
 * <p>It decides nothing and is never part of the deciding run, whose index is the SERVED one.
 */
@EnabledIfSystemProperty(named = "q369.buildFixtureIndex", matches = ".+")
class QueryGroundingFixtureIndexTest {

    @Test
    void writeAFixtureIndexOfTheHandBuiltVocabulary() throws IOException {
        Path directory = Path.of(System.getProperty("q369.buildFixtureIndex"));
        String generation = System.getProperty("q369.fixtureGeneration", "gen-369-fixture");
        List<Artifact> vocabulary = QueryGroundingFixtures.vocabulary();

        ArtifactSearchIndexFixture.write(directory, generation, vocabulary);

        assertThat(directory.toFile().list()).isNotEmpty();
    }
}
