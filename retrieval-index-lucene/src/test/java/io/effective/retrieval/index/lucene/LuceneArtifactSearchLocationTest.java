package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 127 (T008): {@link LuceneArtifactSearch} populates {@link RankedResult#location()},
 * {@link RankedResult#kind()}, {@link RankedResult#module()}, and
 * {@link RankedResult#moduleSource()} from the stored Lucene document — NO source-file reads at
 * search time (C4). Exact assertions on all fields.
 */
class LuceneArtifactSearchLocationTest {

    // ====== ARTIFACT_RANGE result ======

    @Test
    void searchResultCarriesExactLocationForArtifactRangeArtifact() {
        // arrange: index a range artifact
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Evidence ev = new Evidence("prod", "src/main/PatientServiceImpl.java", 128, 157,
                "snippet", "reason", Confidence.EXACT);
        Artifact artifact = new Artifact("java.method:com.example.PatientServiceImpl#save()",
                "java.method", "api",
                "save", "com.example.PatientServiceImpl#save()", "summary",
                "PatientServiceImpl save patient",
                "src/main/PatientServiceImpl.java", Map.of(), "prod", "gen-1", List.of(ev));
        search.index(List.of(artifact), "gen-1");

        // act: search — no source-file read occurs at search time
        List<RankedResult> results = search.search("save", null, null, LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        // assert: one result with exact location
        assertThat(results).hasSize(1);
        RankedResult result = results.getFirst();
        SourceLocation loc = result.location();
        assertThat(loc).isNotNull();
        assertThat(loc.path()).isEqualTo("src/main/PatientServiceImpl.java");
        assertThat(loc.startLine()).isEqualTo(128);
        assertThat(loc.endLine()).isEqualTo(157);
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.ARTIFACT_RANGE);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
    }

    @Test
    void searchResultCarriesKindModuleModuleSourceForDeclaredModule() {
        // arrange
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Evidence ev = new Evidence("prod", "src/main/PatientServiceImpl.java", 128, 157,
                "snippet", "reason", Confidence.EXACT);
        Artifact artifact = new Artifact("java.method:com.example.PatientServiceImpl#save()",
                "java.method", "api",
                "save", "com.example.PatientServiceImpl#save()", "summary",
                "PatientServiceImpl save patient",
                "src/main/PatientServiceImpl.java", Map.of(), "prod", "gen-1", List.of(ev));
        search.index(List.of(artifact), "gen-1");

        // act
        List<RankedResult> results = search.search("save", null, null, LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        // assert: kind, module, moduleSource exact
        assertThat(results).hasSize(1);
        RankedResult result = results.getFirst();
        assertThat(result.kind()).isEqualTo("java.method");
        assertThat(result.module()).isEqualTo("api");
        assertThat(result.moduleSource()).isEqualTo(ModuleSource.DECLARED);
    }

    // ====== FILE_ONLY result ======

    @Test
    void searchResultCarriesFileOnlyLocationForNoLineArtifact() {
        // arrange: index a FILE_ONLY artifact (evidence has path but no lines)
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Evidence ev = new Evidence("prod", "config/application.properties", null, null,
                "snippet", "reason", Confidence.HEURISTIC);
        Artifact artifact = new Artifact("config.property:server.port", "config.property", "root",
                "server.port", "server.port", "summary",
                "server port configuration",
                "config/application.properties", Map.of(), "prod", "gen-1", List.of(ev));
        search.index(List.of(artifact), "gen-1");

        // act
        List<RankedResult> results = search.search("server", null, null, LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        // assert: FILE_ONLY, no line bounds
        assertThat(results).hasSize(1);
        RankedResult result = results.getFirst();
        SourceLocation loc = result.location();
        assertThat(loc).isNotNull();
        assertThat(loc.path()).isEqualTo("config/application.properties");
        assertThat(loc.startLine()).isNull();
        assertThat(loc.endLine()).isNull();
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.FILE_ONLY);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
    }

    @Test
    void searchResultHasModuleSourceDefaultedForRootModule() {
        // arrange: artifact with defaulted module (root)
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Evidence ev = new Evidence("prod", "config/application.properties", null, null,
                "snippet", "reason", Confidence.HEURISTIC);
        Artifact artifact = new Artifact("config.property:server.port", "config.property", "root",
                "server.port", "server.port", "summary",
                "server port configuration",
                "config/application.properties", Map.of(), "prod", "gen-1", List.of(ev));
        search.index(List.of(artifact), "gen-1");

        // act
        List<RankedResult> results = search.search("server", null, null, LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        // assert: module="root" → DEFAULTED
        assertThat(results).hasSize(1);
        RankedResult result = results.getFirst();
        assertThat(result.module()).isEqualTo("root");
        assertThat(result.moduleSource()).isEqualTo(ModuleSource.DEFAULTED);
        assertThat(result.kind()).isEqualTo("config.property");
    }

    // ====== mixed fixture: both kinds in same index ======

    @Test
    void multiKindFixtureReturnsCorrectLocationPerResult() {
        // arrange: one ARTIFACT_RANGE + one FILE_ONLY in same index
        LuceneArtifactSearch search = new LuceneArtifactSearch();

        Evidence rangeEv = new Evidence("prod", "src/ServiceImpl.java", 10, 50,
                "snippet", "reason", Confidence.EXACT);
        Artifact rangeArtifact = new Artifact("java.method:com.example.ServiceImpl#process()",
                "java.method", "core",
                "process", "com.example.ServiceImpl#process()", "summary",
                "ServiceImpl process entity method",
                "src/ServiceImpl.java", Map.of(), "prod", "gen-1", List.of(rangeEv));

        Evidence fileEv = new Evidence("prod", "src/ServiceImpl.java", null, null,
                "snippet", "reason", Confidence.HEURISTIC);
        Artifact fileArtifact = new Artifact("java.class:com.example.ServiceImpl",
                "java.class", "core",
                "ServiceImpl", "com.example.ServiceImpl", "summary",
                "ServiceImpl entity class",
                "src/ServiceImpl.java", Map.of(), "prod", "gen-1", List.of(fileEv));

        search.index(List.of(rangeArtifact, fileArtifact), "gen-1");

        // act: search returns both
        List<RankedResult> results = search.search("ServiceImpl", null, null,
                LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        assertThat(results).hasSizeGreaterThanOrEqualTo(2);

        // find each result by kind
        RankedResult rangeResult = results.stream()
                .filter(r -> "java.method".equals(r.kind()))
                .findFirst().orElseThrow();
        RankedResult fileResult = results.stream()
                .filter(r -> "java.class".equals(r.kind()))
                .findFirst().orElseThrow();

        // rangeResult: ARTIFACT_RANGE
        assertThat(rangeResult.location().rangePrecision()).isEqualTo(RangePrecision.ARTIFACT_RANGE);
        assertThat(rangeResult.location().startLine()).isEqualTo(10);
        assertThat(rangeResult.location().endLine()).isEqualTo(50);

        // fileResult: FILE_ONLY
        assertThat(fileResult.location().rangePrecision()).isEqualTo(RangePrecision.FILE_ONLY);
        assertThat(fileResult.location().startLine()).isNull();
        assertThat(fileResult.location().endLine()).isNull();
    }

    // ====== location is always present (C1) ======

    @Test
    void locationIsAlwaysPresentOnEveryResult() {
        // arrange: mixed multi-artifact fixture
        LuceneArtifactSearch search = new LuceneArtifactSearch();

        Evidence ev1 = new Evidence("prod", "src/A.java", 1, 5, "s", "r", Confidence.EXACT);
        Artifact a1 = new Artifact("java.class:com.example.A", "java.class", "api",
                "A", "com.example.A", "summary", "class A entity",
                "src/A.java", Map.of(), "prod", "gen-1", List.of(ev1));

        Evidence ev2 = new Evidence("prod", "src/B.java", null, null, "s", "r", Confidence.HEURISTIC);
        Artifact a2 = new Artifact("java.class:com.example.B", "java.class", "root",
                "B", "com.example.B", "summary", "class B entity",
                "src/B.java", Map.of(), "prod", "gen-1", List.of(ev2));

        search.index(List.of(a1, a2), "gen-1");

        // act
        List<RankedResult> results = search.search("class", null, null, LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        // assert: location is non-null on all results
        assertThat(results).isNotEmpty();
        for (RankedResult result : results) {
            assertThat(result.location())
                    .as("location must be present on result " + result.artifactId())
                    .isNotNull();
            assertThat(result.kind())
                    .as("kind must be present on result " + result.artifactId())
                    .isNotBlank();
        }
    }
}
