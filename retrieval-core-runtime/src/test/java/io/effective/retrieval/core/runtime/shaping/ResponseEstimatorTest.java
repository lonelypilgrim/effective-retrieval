package io.effective.retrieval.core.runtime.shaping;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.source.SourceHit;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 083/127 (T004 / FR-007, SC-004): {@link ResponseEstimator} is the deterministic core-runtime
 * STRUCTURAL byte/token sizer — NOT the wire byte length. Every assertion below is against the EXACT
 * documented formula value (never {@code > 0}). Token = {@code ceil(bytes / 4)} with DIVISOR=4.
 *
 * <p>Formulas (feature 127 updated):
 * <ul>
 *   <li>search (FULL): {@code 2 + Σ(artifactId+name+qualifiedName+sourceLocation+matchPhase+explanation
 *       +kind+module+moduleSource+location.path+location.rangePrecision+location.coordinateSource) + 96·n}</li>
 *   <li>search (CONCISE): same as FULL minus explanation per entry.</li>
 *   <li>impact: {@code 2 + Σ(artifactId+artifactKind+name+linkType+sourceLocation) + 96·n}</li>
 *   <li>source: {@code 2 + Σ(path+snippet) + 32·n}</li>
 *   <li>coverage: {@code 2 + Σ(targetId+targetKind+targetName+evidence+confidence) + 32·n}</li>
 * </ul>
 */
class ResponseEstimatorTest {

    @Test
    void searchBytesEqualsTheExactStructuralFormula() {
        // 127 review I2: use MULTI-DIGIT line numbers (128/157) so the startLine/endLine digit
        // contribution is non-trivial — a formula that omits them would fail this assertion.
        SourceLocation loc = new SourceLocation("src/Foo.java", 128, 157,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult r = new RankedResult("id-1", "art-1", "Name", "q.Name", MatchPhase.EXACT, 1, 1.0,
                List.of("name"), "src/Foo.java:L128-L157", true, "matched on name", Confidence.EXACT, List.of("tok"),
                "java.class", "api", ModuleSource.DECLARED, loc);
        // Feature 127 formula: 2 + (art-1=5 + Name=4 + q.Name=6 + "src/Foo.java:L128-L157"=22 + EXACT=5
        //   + "matched on name"=15 + "java.class"=10 + "api"=3 + "DECLARED"=8
        //   + "src/Foo.java"=12 + "ARTIFACT_RANGE"=14 + "PRIMARY_EVIDENCE"=16 + "128"=3 + "157"=3) + 96
        int expected = 2 + ("art-1".length() + "Name".length() + "q.Name".length()
                + "src/Foo.java:L128-L157".length() + "EXACT".length() + "matched on name".length()
                + "java.class".length() + "api".length() + "DECLARED".length()
                + "src/Foo.java".length() + "ARTIFACT_RANGE".length() + "PRIMARY_EVIDENCE".length()
                + "128".length() + "157".length()) + 96;
        assertThat(expected).isEqualTo(224);
        assertThat(ResponseEstimator.searchBytes(List.of(r))).isEqualTo(224);
    }

    @Test
    void searchBytesEmptyIsTheTwoByteEnvelopeBase() {
        assertThat(ResponseEstimator.searchBytes(List.of())).isEqualTo(2);
    }

    @Test
    void conciseSearchBytesIsStrictlyLessThanFullBecauseExplanationIsDropped() {
        SourceLocation loc = new SourceLocation("src/Foo.java", 1, 2,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult r = new RankedResult("id-1", "art-1", "Name", "q.Name", MatchPhase.EXACT, 1, 1.0,
                List.of("name"), "src/Foo.java:L1-L2", true, "a long human readable explanation prose",
                Confidence.EXACT, List.of("tok"),
                "java.class", "api", ModuleSource.DECLARED, loc);
        int full = ResponseEstimator.searchBytes(List.of(r));
        int concise = ResponseEstimator.conciseSearchBytes(List.of(r));
        // concise omits the explanation length from the per-entry sum.
        assertThat(concise).isEqualTo(full - "a long human readable explanation prose".length());
        assertThat(concise).isLessThan(full);
    }

    @Test
    void searchBytesWithNullLocationUsesUnknownNoneFallback() {
        // In-memory results (null location/kind/module) — check the formula applies correctly
        RankedResult r = new RankedResult("id-2", "art-2", "Name2", "q.Name2", MatchPhase.PROBE, 1, 0.9,
                List.of("name"), "src/Bar.java", false, "probe match", Confidence.HEURISTIC);
        // null location → UNKNOWN(7) + NONE(4) = 11; null kind/module/moduleSource = 0
        int expected = 2 + ("art-2".length() + "Name2".length() + "q.Name2".length()
                + "src/Bar.java".length() + "PROBE".length() + "probe match".length()
                + 0 + 0 + 0  // kind=null, module=null, moduleSource=null
                + "UNKNOWN".length() + "NONE".length()) + 96;
        assertThat(ResponseEstimator.searchBytes(List.of(r))).isEqualTo(expected);
    }

    @Test
    void searchBytesWithFileOnlyLocationHasNoLineContribution() {
        // FILE_ONLY: path present, no line lengths — formula includes path + "FILE_ONLY" + "PRIMARY_EVIDENCE"
        SourceLocation loc = new SourceLocation("config/app.properties", null, null,
                RangePrecision.FILE_ONLY, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult r = new RankedResult("id-3", "art-3", "Name3", "", MatchPhase.PROBE, 1, 0.8,
                List.of(), "config/app.properties", false, "", Confidence.HEURISTIC, List.of(),
                "config.property", "root", ModuleSource.DEFAULTED, loc);
        int expected = 2 + ("art-3".length() + "Name3".length() + "".length()
                + "config/app.properties".length() + "PROBE".length() + "".length()
                + "config.property".length() + "root".length() + "DEFAULTED".length()
                + "config/app.properties".length() + "FILE_ONLY".length() + "PRIMARY_EVIDENCE".length()) + 96;
        assertThat(ResponseEstimator.searchBytes(List.of(r))).isEqualTo(expected);
    }

    @Test
    void impactBytesEqualsTheExactStructuralFormula() {
        ImpactHop hop = new ImpactHop("art-9", "java.class", "Widget", 1, "calls", "src/W.java:L3", Confidence.EXACT);
        // 2 + (art-9=5 + java.class=10 + Widget=6 + calls=5 + src/W.java:L3=13) + 96 = 2 + 39 + 96 = 137
        int expected = 2 + ("art-9".length() + "java.class".length() + "Widget".length()
                + "calls".length() + "src/W.java:L3".length()) + 96;
        assertThat(expected).isEqualTo(137);
        assertThat(ResponseEstimator.impactBytes(List.of(hop))).isEqualTo(137);
    }

    @Test
    void impactBytesTreatsNullSourceLocationAsZeroLength() {
        ImpactHop hop = new ImpactHop("art-9", "unknown", "art-9", 1, "calls", null, Confidence.HEURISTIC);
        int expected = 2 + ("art-9".length() + "unknown".length() + "art-9".length() + "calls".length() + 0) + 96;
        assertThat(ResponseEstimator.impactBytes(List.of(hop))).isEqualTo(expected);
    }

    @Test
    void sourceBytesEqualsTheExactStructuralFormula() {
        SourceHit hit = new SourceHit("src/main/Foo.java", 12, 3, "  return foo();");
        // 2 + ("src/main/Foo.java"=17 + "  return foo();"=15) + 32 = 2 + 32 + 32 = 66
        int expected = 2 + ("src/main/Foo.java".length() + "  return foo();".length()) + 32;
        assertThat(expected).isEqualTo(66);
        assertThat(ResponseEstimator.sourceBytes(List.of(hit))).isEqualTo(66);
    }

    @Test
    void coverageBytesEqualsTheExactStructuralFormula() {
        CoverageEntry entry = new CoverageEntry("java.method:Foo#bar()", "java.method", "bar",
                "call-evidence", "EXACT", false);
        int expected = 2 + ("java.method:Foo#bar()".length() + "java.method".length() + "bar".length()
                + "call-evidence".length() + "EXACT".length()) + 32;
        assertThat(ResponseEstimator.coverageBytes(List.of(entry))).isEqualTo(expected);
    }

    @Test
    void tokensIsCeilOfBytesOverFour() {
        assertThat(ResponseEstimator.tokens(0)).isEqualTo(0);
        assertThat(ResponseEstimator.tokens(1)).isEqualTo(1);
        assertThat(ResponseEstimator.tokens(4)).isEqualTo(1);
        assertThat(ResponseEstimator.tokens(5)).isEqualTo(2);
        assertThat(ResponseEstimator.tokens(8)).isEqualTo(2);
        assertThat(ResponseEstimator.tokens(151)).isEqualTo(38); // ceil(151/4)=38
    }

    @Test
    void multipleItemsSumDeterministically() {
        RankedResult a = RankedResult.exact("id-a", "art-a", 1);
        RankedResult b = RankedResult.exact("id-b", "art-b", 2);
        int single = ResponseEstimator.searchBytes(List.of(a));
        int pair = ResponseEstimator.searchBytes(List.of(a, b));
        // each item contributes a fixed structural amount; the pair total minus base equals 2× per-item delta
        assertThat(pair - 2).isEqualTo((single - 2) * 2);
    }
}
