package io.effective.retrieval.core.runtime.coverage;

import static io.effective.retrieval.core.runtime.coverage.CoverageWalkTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;

class CoverageBoundaryTest {
    private static final int CAP = 262144;

    private static void refuses(TestCoverageView v, String reason) {
        assertThat(v.status()).isEqualTo("test_coverage." + reason);
        assertThat(v.entries()).isEmpty();
        assertThat(v.indexed()).isFalse();
        assertThat(v.truncated()).isFalse();
        assertThat(v.omittedCount()).isZero();
        assertThat(v.followupHandle()).isNull();
        assertThat(v.pageInfo()).isNull();
        assertThat(v.coverageSummary()).isNull();
        assertThat(v.testReferences()).isNull();
        assertThat(v.packingEvidence()).isNull();
        assertThat(v.diagnostics()).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo(v.status());
            assertThat(d.message()).containsIgnoringCase("restart");
        });
        assertThat(BYTES.applyAsInt(v)).isLessThan(4096);
    }

    @Test
    void arbitraryPositionAndMalformedTokenNeverReturnPageOne() {
        var g = graph(250);
        String valid = read(g, METHOD, null).pageInfo().cursor();
        assertThat(valid).startsWith("cv1.100.").doesNotContain(PROJECT, METHOD, CoverageFixtures.GEN);
        for (String bad : List.of("", " ", "1", METHOD + "@after=" + id(99), "\n" + valid,
                valid + " ", valid + "=", valid.toUpperCase(java.util.Locale.ROOT),
                valid.replace("cv1.", "cv2."), valid.replace(".100.", ".0."),
                valid.replace(".100.", ".-1."), valid.replace(".100.", ".0100."),
                valid.replace(".100.", ".999999999999."), "a".repeat(129))) {
            var answer = read(g, METHOD, bad);
            refuses(answer, "invalid_cursor");
            if (bad.length() > 10) assertThat(answer.toString()).doesNotContain(bad);
        }
        for (String tampered : List.of(valid.replace(".100.", ".101."),
                valid.substring(0, valid.length()-1) + (valid.endsWith("a") ? "b" : "a"))) {
            refuses(read(g, METHOD, tampered), "stale_cursor");
        }
    }

    @Test
    void sameCountAndBoundaryStillRejectChangesBeyondTheFirstPage() {
        var g = graph(201);
        String token = read(g, METHOD, null).pageInfo().cursor();
        var b = CoverageFixtures.builder().add(METHOD, "java.method", "run");
        for (int i = 0; i < 201; i++) {
            b.add(id(i), TEST, i == 198 ? "renamed" : "case" + i).calls(id(i), METHOD, Confidence.INFERRED);
        }
        var changed = b.buildNoUnboundedScan();
        assertThat(read(changed, METHOD, null).entries()).isEqualTo(read(g, METHOD, null).entries());
        refuses(read(changed, METHOD, token), "stale_cursor");
        refuses(read(g, OWNER, token), "stale_cursor");
        refuses(page(g, METHOD, "/isolated/b", token, BYTES), "stale_cursor");
        refuses(read(graph(3), METHOD, token), "stale_cursor");
        refuses(read(g, "java.method:gone", token), "stale_cursor");
        refuses(read(null, METHOD, token), "stale_cursor");
        var fresh = read(graph(201), METHOD, token);
        assertThat(fresh.entries()).hasSize(100);
        assertThat(fresh.entries().getFirst().targetId()).isEqualTo(id(100));
    }

    @Test
    void absentBindingAllowsSinglePageOnly() {
        assertThat(page(graph(1), METHOD, null, null, BYTES).entries()).hasSize(1);
        assertThat(page(graph(100), METHOD, null, null, BYTES).entries()).hasSize(100);
        refuses(page(graph(101), METHOD, null, null, BYTES), "unverified_index");
        var g = graph(101);
        String token = read(g, METHOD, null).pageInfo().cursor();
        refuses(page(g, METHOD, null, token, BYTES), "stale_cursor");
        assertThat(read(null, METHOD, null).status()).isEqualTo("test_coverage.not_indexed");
    }

    @Test
    void laterImpossibleRowNeverStrandsAnIssuedCursor() {
        for (int blocked : List.of(0, 100, 219)) {
            var g = graph(277);
            var evaluations = new AtomicInteger();
            ToIntFunction<TestCoverageView> size = v -> {
                evaluations.incrementAndGet();
                return v.entries().stream().anyMatch(e -> e.targetId().equals(id(blocked))) ? CAP + 1 : 10;
            };
            refuses(page(g, METHOD, PROJECT, null, size), "page_too_large");
            assertThat(evaluations.get()).isBetween(1, 204);
        }
        refuses(page(graph(0), METHOD, PROJECT, null, v -> CAP + 1), "page_too_large");
        refuses(page(graph(1), METHOD, PROJECT, null, v -> -1), "page_too_large");
    }

    @Test
    void byteTrimCountsMandatoryFieldsAndNeverSkipsTheBoundary() {
        GraphSnapshot g = graph(116);
        ToIntFunction<TestCoverageView> measured = v -> {
            assertThat(v.pageInfo()).isNotNull();
            assertThat(v.coverageSummary().total()).isEqualTo(116);
            if (v.pageInfo().hasMore()) {
                assertThat(v.pageInfo().cursor()).isNotBlank();
                assertThat(v.followupHandle()).isNotNull();
                assertThat(v.packingEvidence()).isNotNull();
            }
            return CAP - 49 + v.entries().size();
        };
        var a = page(g, METHOD, PROJECT, null, measured);
        assertThat(a.pageInfo().returned()).isEqualTo(49);
        assertThat(a.pageInfo().omittedCount()).isEqualTo(67);
        assertThat(a.packingEvidence().byteTrimmed()).isEqualTo(51);
        var b = page(g, METHOD, PROJECT, a.pageInfo().cursor(), measured);
        assertThat(b.pageInfo().returned()).isEqualTo(49);
        assertThat(b.pageInfo().omittedCount()).isEqualTo(18);
        assertThat(b.entries().getFirst().targetId()).isEqualTo(id(49));
        assertThat(b.entries().getLast().targetId()).isEqualTo(id(97));
        assertThat(b.packingEvidence().byteTrimmed()).isEqualTo(18);
        var c = page(g, METHOD, PROJECT, b.pageInfo().cursor(), measured);
        assertThat(c.entries().getFirst().targetId()).isEqualTo(id(98));
        assertThat(c.entries()).hasSize(18);
        assertThat(c.pageInfo().hasMore()).isFalse();
        assertThat(c.pageInfo().cursor()).isNull();
        assertThat(c.pageInfo().omittedCount()).isZero();
    }

    @Test
    void escapedMultibyteNamesRespectUtf8AndPreserveAllEntries() {
        var b = CoverageFixtures.builder().add(METHOD, "java.method", "run");
        String prefix = "文\n\\\"".repeat(380);
        for (int i = 0; i < 103; i++) {
            b.add(id(i), TEST, prefix + i).calls(id(i), METHOD, Confidence.EXACT);
        }
        var g = b.buildNoUnboundedScan();
        var names = new ArrayList<String>();
        String token = null;
        do {
            var view = read(g, METHOD, token);
            assertThat(view.indexed()).isTrue();
            assertThat(BYTES.applyAsInt(view)).isLessThanOrEqualTo(CAP);
            assertThat(view.entries()).isNotEmpty();
            for (var row : view.entries()) {
                assertThat(row.targetName()).isEqualTo(prefix + names.size());
                names.add(row.targetName());
            }
            token = view.pageInfo().cursor();
            if (view.truncated()) {
                assertThat(view.entries()).hasSizeLessThan(100);
                assertThat(view.packingEvidence().byteTrimmed()).isPositive();
            }
        } while (token != null && names.size() <= 103);
        assertThat(names).hasSize(103);
        assertThat(token).isNull();
    }

    @Test
    void sharedModelKeepsRecallStateAndCurrentOffsetLocalToEachRead() throws Exception {
        var signal = new Diagnostic("plugin.recall_incomplete", DiagnosticSeverity.WARN, "fixture",
                List.of(), null, List.of(), null, CoverageFixtures.GEN, "test");
        var empty = graph(0);
        var populated = graph(101);
        var token = read(populated, METHOD, null).pageInfo().cursor();
        try (var executor = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 24; i++) {
                boolean caveat = (i % 2) == 0;
                futures.add(executor.submit(() -> {
                    var v = MODEL.page(empty, METHOD, caveat ? List.of(signal) : List.of(),
                            IndexStateSignal.UNKNOWN, PROJECT, new CoveragePageRequest(null, BYTES));
                    assertThat(v.diagnostics().stream().anyMatch(d ->
                            d.code().equals("test_coverage.recall_lower_bound"))).isEqualTo(caveat);
                    var entries = read(populated, METHOD, caveat ? token : null).entries();
                    assertThat(entries.getFirst().targetId()).isEqualTo(id(caveat ? 100 : 0));
                }));
            }
            for (var future : futures) future.get();
        }
    }
}
