package io.effective.retrieval.core.runtime.shaping;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactOrigins;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.UnmappedRegion;
import io.effective.retrieval.core.api.output.ImpactOriginsProjection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Feature 531 (T008, FR-017): the estimator charges reachedFrom per row and the origin blocks once, exactly. */
class ImpactEstimatorOriginsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void reachedFromIsChargedAtItsSerializedLength() {
        ImpactHop row = new ImpactHop("x:C", "java.method", "c", 1, "calls", null, Confidence.EXACT, null, null,
                null, null);

        int charge = ResponseEstimator.impactBytes(List.of(row.withReachedFrom(List.of("o:A", "o:B"))))
                - ResponseEstimator.impactBytes(List.of(row));

        assertThat(charge).isEqualTo(",\"reachedFrom\":[\"o:A\",\"o:B\"]".length());
    }

    @Test
    void theOriginBlocksAreChargedOnceAtTheirProjectedLength() throws Exception {
        ImpactOrigins origins = diffOrigins(List.of(range(1), range(5)), null);

        assertThat(ResponseEstimator.impactOriginsBytes(origins))
                .isEqualTo(JSON.writeValueAsString(ImpactOriginsProjection.fields(origins)).length());
    }

    @Test
    void theProjectionWritesTheBlocksInPayloadOrderOmittingNulls() throws Exception {
        ImpactOrigins origins = diffOrigins(List.of(range(1)), null);

        assertThat(JSON.writeValueAsString(ImpactOriginsProjection.fields(origins))).isEqualTo(
                "{\"originCap\":50,\"origins\":[{\"requestedId\":\"x:M\",\"status\":\"RESOLVED\","
                        + "\"resolvedId\":\"x:M\",\"location\":{\"path\":\"src/M.java\",\"startLine\":3,"
                        + "\"endLine\":9,\"rangePrecision\":\"ARTIFACT_RANGE\","
                        + "\"coordinateSource\":\"PRIMARY_EVIDENCE\"},\"seededBy\":[{\"path\":\"src/M.java\","
                        + "\"side\":\"HEAD\",\"startLine\":1,\"endLine\":1}]}],\"diff\":{\"baseCommit\":\"b1\","
                        + "\"headCommit\":\"WORKTREE\",\"changedFiles\":2,\"mappedFiles\":1,\"unmappedFiles\":1,"
                        + "\"untrackedFiles\":0,\"seedCount\":1,\"unmapped\":[{\"path\":\"img.png\","
                        + "\"reason\":\"BINARY\"}],\"unmappedTotal\":1,\"unmappedByReason\":{\"BINARY\":1}}}");
    }

    @Test
    void aCutSeededByIsChargedWithItsTotal() throws Exception {
        List<SeedRange> five = List.of(range(1), range(5), range(9), range(13), range(17));
        ImpactOrigins cut = diffOrigins(five, 6);

        String served = JSON.writeValueAsString(ImpactOriginsProjection.fields(cut));

        assertThat(served).contains("\"seededByTotal\":6");
        assertThat(ResponseEstimator.impactOriginsBytes(cut)).isEqualTo(served.length());
    }

    private static ImpactOrigins diffOrigins(List<SeedRange> seededBy, Integer total) {
        SourceLocation location = new SourceLocation("src/M.java", 3, 9, RangePrecision.ARTIFACT_RANGE,
                CoordinateSource.PRIMARY_EVIDENCE);
        ImpactOrigin origin = new ImpactOrigin("x:M", ImpactOrigin.RESOLVED, "x:M", location, null, seededBy,
                total);
        DiffSummary diff = new DiffSummary("b1", "WORKTREE", 2, 1, 1, 0, List.of(), 1,
                List.of(new UnmappedRegion("img.png", null, null, null, "BINARY", null)), 1,
                Map.of("BINARY", 1), null);
        return new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, List.of(origin), diff);
    }

    private static SeedRange range(int line) {
        return new SeedRange("src/M.java", "HEAD", line, line);
    }
}
