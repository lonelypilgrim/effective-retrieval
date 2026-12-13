package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 531 (FR-001, D9): how the MCP {@code impact} arguments become one {@link ImpactQuery}. Exactly one origin
 * mode is accepted; every other combination is carried as {@code modeConflict} so the read model refuses it before
 * any git work, and a malformed list is carried as one blank entry so the read model refuses it with its own code.
 */
class ImpactToolQueryParsingTest {

    private static final String A = "java.method:com.acme.A#a()";
    private static final String B = "java.method:com.acme.B#b()";
    private static final RetrievalControls CONTROLS = RetrievalControls.defaults();

    @Test
    void artifactIdAloneIsTodaysSingleOriginQueryWithItsCursorAndControls() {
        ImpactQuery query = parse(args("artifactId", " " + A + " ", "cursor", "MTA=", "seedsFromDiff", false));

        assertThat(query.singleOrigin()).isTrue();
        assertThat(query.artifactId()).isEqualTo(A);
        assertThat(query.artifactIds()).isNull();
        assertThat(query.diffSeeds()).isNull();
        assertThat(query.modeConflict()).isFalse();
        assertThat(query.cursor()).isEqualTo("MTA=");
        assertThat(query.controls()).isSameAs(CONTROLS);
    }

    @Test
    void anExplicitNullArtifactIdsIsAnAbsentModeNotASecondOne() {
        ImpactQuery query = parse(args("artifactId", A, "artifactIds", null, "seedsFromDiff", null));

        assertThat(query.singleOrigin()).isTrue();
        assertThat(query.artifactId()).isEqualTo(A);
    }

    @Test
    void anArtifactIdsArrayIsTheListModeInTheGivenOrderWithDuplicatesKept() {
        ImpactQuery query = parse(args("artifactIds", List.of(B, A, B), "cursor", "  "));

        assertThat(query.singleOrigin()).isFalse();
        assertThat(query.artifactId()).isNull();
        assertThat(query.artifactIds()).containsExactly(B, A, B);
        assertThat(query.diffSeeds()).isNull();
        assertThat(query.modeConflict()).isFalse();
        assertThat(query.cursor()).isNull();
        assertThat(query.controls()).isSameAs(CONTROLS);
    }

    @Test
    void anEmptyArtifactIdsArrayIsGivenAndEmptyNotOmitted() {
        ImpactQuery query = parse(args("artifactIds", List.of()));

        assertThat(query.artifactIds()).isEmpty();
        assertThat(query.modeConflict()).isFalse();
        assertThat(query.singleOrigin()).isFalse();
    }

    @Test
    void everyNonArrayOrNonStringIdListBecomesOneBlankEntry() {
        List<Object> malformed = List.of(A + "," + B, List.of(A, 7), Map.of("id", A), 42, java.util.Arrays.asList(A,
                null));

        for (Object value : malformed) {
            ImpactQuery query = parse(args("artifactIds", value));

            assertThat(query.artifactIds()).as(String.valueOf(value)).containsExactly("");
            assertThat(query.modeConflict()).as(String.valueOf(value)).isFalse();
            assertThat(query.artifactId()).isNull();
        }
    }

    @Test
    void seedsFromDiffAcceptsABooleanOrABooleanStringAndCarriesOmittedRefsAsNull() {
        for (Object flag : List.of(Boolean.TRUE, "true", "TRUE")) {
            ImpactQuery query = parse(args("seedsFromDiff", flag));

            assertThat(query.diffSeeds()).as(String.valueOf(flag)).isEqualTo(new DiffSeedRequest(null, null, null));
            assertThat(query.modeConflict()).as(String.valueOf(flag)).isFalse();
            assertThat(query.artifactIds()).isNull();
            assertThat(query.artifactId()).isNull();
        }
    }

    @Test
    void aNonTrueSeedsFromDiffIsNoModeAtAll() {
        for (Object flag : List.of(Boolean.FALSE, "yes", "1", "false")) {
            ImpactQuery query = parse(args("seedsFromDiff", flag));

            assertThat(query.modeConflict()).as(String.valueOf(flag)).isTrue();
            assertThat(query.diffSeeds()).as(String.valueOf(flag)).isNull();
        }
    }

    @Test
    void theDiffModeCarriesBaseHeadAndPathsAsGivenIncludingAPresentBlankRef() {
        ImpactQuery full = parse(args("seedsFromDiff", true, "baseRef", "main", "headRef", "feature/x",
                "diffPaths", List.of("src/main", "docs")));
        ImpactQuery blank = parse(args("seedsFromDiff", true, "baseRef", "", "headRef", null));

        assertThat(full.diffSeeds()).isEqualTo(new DiffSeedRequest("main", "feature/x", List.of("src/main", "docs")));
        assertThat(full.modeConflict()).isFalse();
        // FR-011: a present-but-blank ref is kept so the read model refuses it; null stays "omitted".
        assertThat(blank.diffSeeds()).isEqualTo(new DiffSeedRequest("", null, null));
        assertThat(blank.modeConflict()).isFalse();
    }

    @Test
    void aMalformedDiffPathsValueBecomesOneBlankPath() {
        for (Object paths : List.of("src", List.of("src", 3), Map.of("p", "src"))) {
            ImpactQuery query = parse(args("seedsFromDiff", true, "diffPaths", paths));

            assertThat(query.diffSeeds().diffPaths()).as(String.valueOf(paths)).containsExactly("");
            assertThat(query.modeConflict()).isFalse();
        }
    }

    @Test
    void noOriginModeIsAConflictCarryingNothing() {
        ImpactQuery query = parse(args("cursor", "MTA="));

        assertThat(query.modeConflict()).isTrue();
        assertThat(query.artifactId()).isNull();
        assertThat(query.artifactIds()).isNull();
        assertThat(query.diffSeeds()).isNull();
        assertThat(query.singleOrigin()).isFalse();
        assertThat(query.cursor()).isEqualTo("MTA=");
    }

    @Test
    void twoOrThreeModesAreAConflictThatStillCarriesEveryGivenMode() {
        ImpactQuery idAndIds = parse(args("artifactId", A, "artifactIds", List.of(B)));
        ImpactQuery idsAndDiff = parse(args("artifactIds", List.of(B), "seedsFromDiff", true, "baseRef", "main"));
        ImpactQuery all = parse(args("artifactId", A, "artifactIds", List.of(B), "seedsFromDiff", "true"));

        assertThat(idAndIds.modeConflict()).isTrue();
        assertThat(idAndIds.artifactId()).isEqualTo(A);
        assertThat(idAndIds.artifactIds()).containsExactly(B);
        assertThat(idAndIds.diffSeeds()).isNull();
        assertThat(idsAndDiff.modeConflict()).isTrue();
        assertThat(idsAndDiff.artifactIds()).containsExactly(B);
        assertThat(idsAndDiff.diffSeeds()).isEqualTo(new DiffSeedRequest("main", null, null));
        assertThat(all.modeConflict()).isTrue();
        assertThat(all.artifactId()).isEqualTo(A);
        assertThat(all.artifactIds()).containsExactly(B);
        assertThat(all.diffSeeds()).isEqualTo(new DiffSeedRequest(null, null, null));
    }

    @Test
    void aDiffArgumentWithoutSeedsFromDiffIsAConflictInEveryOtherMode() {
        List<Map<String, Object>> conflicts = List.of(
                args("artifactId", A, "baseRef", "main"),
                args("artifactId", A, "headRef", "HEAD"),
                args("artifactId", A, "diffPaths", List.of("src")),
                args("artifactIds", List.of(A), "baseRef", "main"),
                args("artifactIds", List.of(A), "seedsFromDiff", false, "diffPaths", List.of("src")),
                args("baseRef", "main"));

        for (Map<String, Object> values : conflicts) {
            ImpactQuery query = parse(values);

            assertThat(query.modeConflict()).as(values.toString()).isTrue();
            // Without seedsFromDiff no diff request is built, so no git work can follow.
            assertThat(query.diffSeeds()).as(values.toString()).isNull();
            assertThat(query.singleOrigin()).as(values.toString()).isFalse();
        }
    }

    @Test
    void handleThreadsTheCallersControlsIntoAMultiOriginQuery() {
        CapturingService service = new CapturingService();
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));

        tool.handle(args("artifactIds", List.of(A, B), "maxResults", 3, "maxDepth", "2", "maxResponseSize", 4_096,
                "includeMay", "true", "includeMentions", true, "includeImportOnly", false, "cursor", "bzE="));

        ImpactQuery query = service.lastQuery;
        assertThat(query.artifactIds()).containsExactly(A, B);
        assertThat(query.modeConflict()).isFalse();
        assertThat(query.cursor()).isEqualTo("bzE=");
        assertThat(query.controls().maxResults()).isEqualTo(3);
        assertThat(query.controls().maxDepth()).isEqualTo(2);
        assertThat(query.controls().maxResponseSize()).isEqualTo(4_096);
        assertThat(query.controls().includeMay()).isTrue();
        assertThat(query.controls().includeMentions()).isTrue();
        assertThat(query.controls().includeImportOnly()).isFalse();
        assertThat(query.controls().includeLexical()).isFalse();
    }

    private static ImpactQuery parse(Map<String, Object> values) {
        return ImpactTool.query(values, CONTROLS);
    }

    /** Key/value pairs into a map that, unlike {@link Map#of}, may hold a null value. */
    private static Map<String, Object> args(Object... pairs) {
        Map<String, Object> values = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            values.put((String) pairs[i], pairs[i + 1]);
        }
        return values;
    }

    private static final class CapturingService extends RetrievalService {
        private ImpactQuery lastQuery;

        @Override
        public ImpactResult impact(ImpactQuery query) {
            lastQuery = query;
            return new ImpactResult(A, List.of(), GenerationFreshnessState.CURRENT, null, List.of());
        }
    }
}
