package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 127 (T011 / US2): every {@link RankedResult} from a Lucene search carries an exact
 * {@code kind}, {@code module}, and {@code moduleSource}. Declared modules → {@code DECLARED};
 * defaulted {@code "root"} → {@code DEFAULTED}. Exact enum assertions.
 */
class RankedResultModuleSourceTest {

    @Test
    void declaredModuleArtifactHasModuleSourceDeclared() {
        // arrange: artifact with explicitly declared module "api"
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Evidence ev = new Evidence("prod", "api/PatientService.java", 10, 50,
                "snippet", "reason", Confidence.EXACT);
        Artifact artifact = new Artifact("java.class:com.example.PatientService", "java.class", "api",
                "PatientService", "com.example.PatientService", "summary",
                "PatientService class api declared module",
                "api/PatientService.java", Map.of(), "prod", "gen-1", List.of(ev));
        search.index(List.of(artifact), "gen-1");

        // act
        List<RankedResult> results = search.search("PatientService", null, null,
                LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        // assert: module="api" → DECLARED
        assertThat(results).hasSize(1);
        RankedResult result = results.getFirst();
        assertThat(result.module()).isEqualTo("api");
        assertThat(result.moduleSource()).isEqualTo(ModuleSource.DECLARED);
        assertThat(result.kind()).isEqualTo("java.class");
    }

    @Test
    void defaultedRootModuleArtifactHasModuleSourceDefaulted() {
        // arrange: artifact with no module — defaults to "root"
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Evidence ev = new Evidence("prod", "config/app.properties", null, null,
                "snippet", "reason", Confidence.HEURISTIC);
        Artifact artifact = new Artifact("config.property:server.port", "config.property", null,
                "server.port", "server.port", "summary",
                "server port configuration defaulted root",
                "config/app.properties", Map.of(), "prod", "gen-1", List.of(ev));
        search.index(List.of(artifact), "gen-1");

        // act
        List<RankedResult> results = search.search("server", null, null,
                LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        // assert: module="root" (defaulted from null) → DEFAULTED
        assertThat(results).hasSize(1);
        RankedResult result = results.getFirst();
        assertThat(result.module()).isEqualTo("root");
        assertThat(result.moduleSource()).isEqualTo(ModuleSource.DEFAULTED);
        assertThat(result.kind()).isEqualTo("config.property");
    }

    @Test
    void kindIsPresentAndExactOnEveryResult() {
        // arrange: multiple kinds in same index
        LuceneArtifactSearch search = new LuceneArtifactSearch();

        Evidence ev1 = new Evidence("prod", "src/A.java", 1, 5, "s", "r", Confidence.EXACT);
        Artifact a1 = new Artifact("java.method:com.example.A#run()", "java.method", "core",
                "run", "com.example.A#run()", "summary", "A run method core",
                "src/A.java", Map.of(), "prod", "gen-1", List.of(ev1));

        Evidence ev2 = new Evidence("prod", "src/B.java", null, null, "s", "r", Confidence.HEURISTIC);
        Artifact a2 = new Artifact("java.class:com.example.B", "java.class", "core",
                "B", "com.example.B", "summary", "B class core",
                "src/B.java", Map.of(), "prod", "gen-1", List.of(ev2));

        search.index(List.of(a1, a2), "gen-1");

        // act
        List<RankedResult> results = search.search("core", null, null,
                LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        // assert: kind present and exact on every result
        assertThat(results).isNotEmpty();
        for (RankedResult result : results) {
            assertThat(result.kind())
                    .as("kind must be present on result " + result.artifactId())
                    .isNotBlank();
        }

        // verify individual kinds
        RankedResult methodResult = results.stream()
                .filter(r -> "java.method:com.example.A#run()".equals(r.artifactId()))
                .findFirst().orElse(null);
        if (methodResult != null) {
            assertThat(methodResult.kind()).isEqualTo("java.method");
        }

        RankedResult classResult = results.stream()
                .filter(r -> "java.class:com.example.B".equals(r.artifactId()))
                .findFirst().orElse(null);
        if (classResult != null) {
            assertThat(classResult.kind()).isEqualTo("java.class");
        }
    }

    @Test
    void explicitRootModuleIsAlsoDefaulted() {
        // arrange: artifact with explicit "root" module (edge case — should also be DEFAULTED)
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Evidence ev = new Evidence("prod", "src/X.java", 1, 10, "s", "r", Confidence.EXACT);
        Artifact artifact = new Artifact("java.class:com.example.X", "java.class", "root",
                "X", "com.example.X", "summary", "X class explicit root module",
                "src/X.java", Map.of(), "prod", "gen-1", List.of(ev));
        search.index(List.of(artifact), "gen-1");

        // act
        List<RankedResult> results = search.search("X", null, null,
                LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        // assert: explicit "root" → DEFAULTED (D3: indistinguishable from defaulted)
        assertThat(results).isNotEmpty();
        RankedResult result = results.stream()
                .filter(r -> "java.class:com.example.X".equals(r.artifactId()))
                .findFirst().orElseThrow();
        assertThat(result.module()).isEqualTo("root");
        assertThat(result.moduleSource()).isEqualTo(ModuleSource.DEFAULTED);
    }
}
