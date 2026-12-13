package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.ContentMatchEvidence;
import io.effective.retrieval.core.api.model.ContentMatchRole;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.SourceLocation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SearchResultsRendererTest {

    @Test
    void markdownRendersHeaderAndConfidenceBadgeAndMatchedTokens() {
        RankedResult result = new RankedResult("java.class:Container", "java.class:Container",
                "Container", "com.example.Container", MatchPhase.BM25, 1, 0.7,
                List.of("searchableText"), "src/main/java/Container.java:L1-L5", true,
                "expansion match", Confidence.INFERRED, List.of("container", "search"));
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("g1",
                List.of(result), "1 ranked result(s)", List.of(result.artifactId()), false, 128,
                null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(result)));

        String rendered = new SearchResultsRenderer(ResponseFormat.MARKDOWN).render(response);

        assertThat(rendered).contains("# search — 1 ranked result(s)");
        assertThat(rendered).contains("## [1] 🟡 java.class:Container");
        assertThat(rendered).contains("phase=BM25 score=0.70 confidence=INFERRED");
        assertThat(rendered).contains("matchedTokens=[container, search]");
        assertThat(rendered).contains("- source: src/main/java/Container.java:L1-L5");
    }

    @Test
    void plainRendersAsciiLabelsAndOmitsEmoji() {
        RankedResult result = new RankedResult("java.class:Container", "java.class:Container",
                "Container", "com.example.Container", MatchPhase.BM25, 1, 0.4,
                List.of("searchableText"), "src/Container.java:L1", true, "fixture",
                Confidence.HEURISTIC, List.of());
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("g1",
                List.of(result), "1 ranked result(s)", List.of(result.artifactId()), false, 128,
                null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(result)));

        String rendered = new SearchResultsRenderer(ResponseFormat.PLAIN).render(response);

        assertThat(rendered).contains("[LOW]");
        assertThat(rendered).doesNotContain("🟢").doesNotContain("🟡").doesNotContain("🟠").doesNotContain("🔴");
        // Empty matchedTokens are suppressed in the output (consistent with CLI behavior).
        assertThat(rendered).doesNotContain("matchedTokens=");
    }

    @Test
    void emptyResponseEmitsNoResultsBannerAndKeepsDiagnostics() {
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("g1",
                List.of(), "0 ranked result(s)", List.of(), false, 0, null,
                List.of("search.too_many_results"),
                ResponseConfidenceCalculator.fromRankedResults(List.of()));

        String md = new SearchResultsRenderer(ResponseFormat.MARKDOWN).render(response);
        String plain = new SearchResultsRenderer(ResponseFormat.PLAIN).render(response);

        assertThat(md).contains("🔴 No results found");
        assertThat(md).contains("## Diagnostics").contains("search.too_many_results");
        assertThat(plain).contains("[NONE] No results found");
    }

    @Test
    void refinementHintsAndContinuationCursorSurface() {
        RankedResult result = new RankedResult("java.class:A", "java.class:A",
                MatchPhase.EXACT, 1, 1.0, List.of("id"), "fixture");
        RefinementHint hint = new RefinementHint(SearchDiagnosticCodes.QUERY_EXPANDED,
                Map.of("querySearched", List.of("a", "b")), "Re-issue with single term");
        ContinuationMetadata cont = new ContinuationMetadata("next-cursor", 1, "search a --cursor next-cursor",
                List.of(), true, List.of());
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("g1",
                List.of(result), "1 ranked result(s)", List.of(result.artifactId()), true, 64,
                cont, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(result)),
                List.of(hint));

        String md = new SearchResultsRenderer(ResponseFormat.MARKDOWN).render(response);

        assertThat(md).contains("(truncated)");
        assertThat(md).contains("## Refinement hints");
        assertThat(md).contains("search.query_expanded: Re-issue with single term");
        assertThat(md).contains("💡 Next: Continue with cursor=next-cursor");
    }

    // Feature 127 (T018): structured location display from SourceLocation

    @Test
    void rendererShowsFileAndLineRangeFromStructuredLocation() {
        // arrange: result with ARTIFACT_RANGE location
        SourceLocation loc = new SourceLocation("src/main/ServiceImpl.java", 128, 157,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult result = new RankedResult("java.method:com.example.ServiceImpl#save()",
                "java.method:com.example.ServiceImpl#save()",
                "save", "com.example.ServiceImpl#save()",
                MatchPhase.EXACT, 1, 1.0, List.of("name"),
                "src/main/ServiceImpl.java:L128-L157", true, "match", Confidence.EXACT, List.of(),
                "java.method", "api", ModuleSource.DECLARED, loc);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("g1",
                List.of(result), "1 result", List.of(result.artifactId()), false, 128,
                null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(result)));

        // act
        String rendered = new SearchResultsRenderer(ResponseFormat.PLAIN).render(response);

        // assert: file:startLine-endLine display from structured location
        assertThat(rendered).contains("source: src/main/ServiceImpl.java:128-157");
    }

    @Test
    void rendererShowsContentSourceStatusWhenPresent() {
        RankedResult result = new RankedResult("liquibase.changeset:generated",
                "liquibase.changeset:generated", "bob:1", "db/changelog.xml::bob:1",
                MatchPhase.CONTENT, 1, 1.0, List.of("contentToken"), "db/changelog.xml:L7", true,
                "content", Confidence.EXACT, List.of("concept_class"), "liquibase.changeset", "root",
                ModuleSource.DEFAULTED, null,
                new ContentMatchEvidence(ContentMatchRole.DEFINES, "concept_class", ContentSourceStatus.GENERATED));
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("g1",
                List.of(result), "1 result", List.of(result.artifactId()), false, 128,
                null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(result)));

        String rendered = new SearchResultsRenderer(ResponseFormat.PLAIN).render(response);

        assertThat(rendered).contains("role=DEFINES table=concept_class sourceStatus=GENERATED");
    }

    @Test
    void rendererShowsFileColonLineForDeclarationLine() {
        // arrange: DECLARATION_LINE (single line, start==end)
        SourceLocation loc = new SourceLocation("api/PatientService.java", 42, 42,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult result = new RankedResult("java.class:com.example.PatientService",
                "java.class:com.example.PatientService",
                "PatientService", "com.example.PatientService",
                MatchPhase.PROBE, 1, 0.9, List.of("name"),
                "api/PatientService.java", false, "probe", Confidence.EXACT, List.of(),
                "java.class", "api", ModuleSource.DECLARED, loc);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("g1",
                List.of(result), "1 result", List.of(result.artifactId()), false, 64,
                null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(result)));

        // act
        String rendered = new SearchResultsRenderer(ResponseFormat.PLAIN).render(response);

        // assert: file:line (single line, no range separator)
        assertThat(rendered).contains("source: api/PatientService.java:42");
    }

    @Test
    void rendererShowsPathOnlyForFileOnly() {
        // arrange: FILE_ONLY (no lines)
        SourceLocation loc = new SourceLocation("config/app.properties", null, null,
                RangePrecision.FILE_ONLY, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult result = new RankedResult("config.property:server.port",
                "config.property:server.port",
                "server.port", "server.port",
                MatchPhase.BM25, 1, 0.7, List.of("searchableText"),
                "config/app.properties", false, "bm25", Confidence.HEURISTIC, List.of(),
                "config.property", "root", ModuleSource.DEFAULTED, loc);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("g1",
                List.of(result), "1 result", List.of(result.artifactId()), false, 64,
                null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(result)));

        // act
        String rendered = new SearchResultsRenderer(ResponseFormat.PLAIN).render(response);

        // assert: just the path, no colon-line
        assertThat(rendered).contains("source: config/app.properties");
        assertThat(rendered).doesNotContain("null");
    }
}
