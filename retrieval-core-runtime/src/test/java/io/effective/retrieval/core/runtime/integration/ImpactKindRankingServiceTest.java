package io.effective.retrieval.core.runtime.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 229 US2/US3 (T013–T016, T018) — the kind-aware default ranking:
 * hop distance PRIMARY, kindPriority SECONDARY (tier 0 code < tier 1 unknown < tier 2 known non-code),
 * artifactId TERTIARY. Each assertion is an EXACT ordered impacted list.
 *
 * <p>The AC2 fixtures use {@code config.property} (NOT {@code spring.bean}) on purpose: {@code 'c' < 'j'},
 * so under the OLD {@code (hopDistance, artifactId)} comparator the config artifact sorted FIRST — proving
 * the new code-first order is driven by the kind tier, not by artifactId.
 */
class ImpactKindRankingServiceTest {

    @TempDir
    Path projectRoot;

    @Test
    void codeKindPrecedesConfigKindAtTheSameHop() {
        // AC2a: a java.method and a config.property both at hop 1. config.property id ('c') < method id ('j'),
        // so OLD order put config first. New order: tier 0 (code) before tier 2 (config).
        RetrievalService service = ImpactKindFixture.origin()
                .caller("config.property:fixture.cfg", "config.property")
                .caller("java.method:fixture.Method", "java.method")
                .index(projectRoot);

        ImpactResult result = service.impact(ImpactKindFixture.ORIGIN_ID);

        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(
                "java.method:fixture.Method",
                "config.property:fixture.cfg");
    }

    @Test
    void closerConfigKindPrecedesFartherCodeKind() {
        // AC2b: config.property at hop 1, java.method at hop 2 → hop distance PRIMARY wins.
        RetrievalService service = ImpactKindFixture.origin()
                .caller("config.property:fixture.cfg", "config.property")
                .dependsOn("java.method:fixture.Method", "java.method", "config.property:fixture.cfg")
                .index(projectRoot);

        ImpactResult result = service.impact(ImpactKindFixture.ORIGIN_ID);

        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(
                "config.property:fixture.cfg",
                "java.method:fixture.Method");
        assertThat(result.impacted()).extracting(ImpactHop::hopDistance).containsExactly(1, 2);
    }

    @Test
    void sameHopSameTierIsBrokenByArtifactIdAscending() {
        // AC2 tertiary: two java.method (both tier 0) at hop 1 → ordered by artifactId ASC.
        RetrievalService service = ImpactKindFixture.origin()
                .caller("java.method:fixture.Zeta", "java.method")
                .caller("java.method:fixture.Alpha", "java.method")
                .index(projectRoot);

        ImpactResult result = service.impact(ImpactKindFixture.ORIGIN_ID);

        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(
                "java.method:fixture.Alpha",
                "java.method:fixture.Zeta");
    }

    @Test
    void unknownKindRanksBetweenCodeAndKnownNonCode() {
        // AC6/US3: at the SAME hop — java.method (tier 0), synthetic.unknown (tier 1, NOT declared),
        // config.property (tier 2, declared). Order: code, unknown, non-code.
        RetrievalService service = ImpactKindFixture.origin()
                .caller("java.method:fixture.Method", "java.method")
                .caller("synthetic.unknown:fixture.Mystery", "synthetic.unknown")
                .caller("config.property:fixture.cfg", "config.property")
                // declaredKinds deliberately EXCLUDES synthetic.unknown so it falls to tier 1.
                .index(projectRoot, java.util.Set.of("java.class", "java.method", "config.property"));

        ImpactResult result = service.impact(ImpactKindFixture.ORIGIN_ID);

        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(
                "java.method:fixture.Method",
                "synthetic.unknown:fixture.Mystery",
                "config.property:fixture.cfg");
    }

    @Test
    void repeatedQueryProducesIdenticalOrderAndHistogram() {
        // AC3 determinism — incl. >=3 equal-count kinds to prove kind-ASC tiebreak (no HashMap leak).
        ImpactKindFixture fixture = ImpactKindFixture.origin()
                .caller("config.property:fixture.cfgA", "config.property")
                .caller("config.property:fixture.cfgB", "config.property")
                .caller("db.table:fixture.t1", "db.table")
                .caller("db.table:fixture.t2", "db.table")
                .caller("spring.bean:fixture.beanA", "spring.bean")
                .caller("spring.bean:fixture.beanB", "spring.bean");
        RetrievalService service = fixture.index(projectRoot);

        ImpactResult first = service.impact(ImpactKindFixture.ORIGIN_ID);
        ImpactResult second = service.impact(ImpactKindFixture.ORIGIN_ID);

        assertThat(second.impacted()).extracting(ImpactHop::artifactId)
                .isEqualTo(first.impacted().stream().map(ImpactHop::artifactId).toList());
        // 3 kinds each count 2 → kind ASC: config.property, db.table, spring.bean.
        assertThat(first.impactedKindHistogram()).isEqualTo(second.impactedKindHistogram());
        assertThat(first.impactedKindHistogram()).extracting(io.effective.retrieval.core.api.model.KindCount::kind)
                .containsExactly("config.property", "db.table", "spring.bean");
    }
}
