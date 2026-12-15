package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MultiOriginImpactCursorTest {
    private static final String MISMATCH = "impact.cursor_origin_mismatch";
    private static final String INVALID = "impact.invalid_cursor";
    private static final List<String> IDS = List.of(A, B);
    @TempDir Path root;
    private RetrievalService service;

    @BeforeEach void setUp() {
        service = create(root);
    }

    private static RetrievalService create(Path path) {
        return indexed(path, List.of(
                link("java.method:r.P#p()", A, "calls"),
                link("java.method:r.Q#q()", B, "calls"),
                link("java.method:r.R#r()", C1, "calls"),
                link("java.method:r.S#s()", C1, "calls"),
                link("java.method:r.U#u()", C2, "calls")));
    }

    private static RetrievalControls controls(int depth, int limit, Set<String> types) {
        return new RetrievalControls(0.25, limit, 65_536, 8, depth, 200, true, types, Set.of());
    }

    private static RetrievalControls page(int depth) {
        return controls(depth, 2, Set.of());
    }

    private ImpactResult read(RetrievalControls controls, String token) {
        return read(IDS, controls, token);
    }

    private ImpactResult read(List<String> ids, RetrievalControls controls, String token) {
        return service.impact(new ImpactQuery(null, ids, null, false, controls, token));
    }

    private static String cursor(ImpactResult result) {
        String token = result.continuation().cursor();
        assertThat(result.pageInfo().cursor()).isEqualTo(token);
        assertThat(result.continuation().followupQuery()).endsWith(" --cursor " + token);
        return token;
    }

    private void restart(List<String> ids, RetrievalControls controls, String token, String code) {
        var first = read(ids, controls, null);
        var restarted = read(ids, controls, token);
        assertThat(restarted.diagnostics()).extracting(Diagnostic::code)
                .containsOnlyOnce(code).doesNotContain(code.equals(INVALID) ? MISMATCH : INVALID);
        assertThat(restarted.impacted()).isEqualTo(first.impacted());
        assertThat(restarted.pageInfo()).isEqualTo(first.pageInfo());
        assertThat(restarted.origins()).isEqualTo(first.origins());
        assertThat(restarted.continuation()).isEqualTo(first.continuation());
        if (first.continuation() != null && MISMATCH.equals(code)) {
            assertThat(cursor(restarted)).isNotEqualTo(token);
        }
    }

    @Test void sixRowsAtOneHopBecomeTenAtDepthThree() {
        var one = read(page(1), null);
        var three = read(page(3), null);
        assertThat(one.pageInfo().total()).isEqualTo(6);
        assertThat(three.pageInfo().total()).isEqualTo(10);
        assertThat(one.impacted()).isEqualTo(three.impacted());
        restart(IDS, page(3), cursor(one), MISMATCH);
        assertThat(cursor(one)).isNotEqualTo(cursor(three));
    }

    @Test void changedIdentityPrecedesTheNewOffsetLimitEvenOnAnEmptyResult() {
        var late = read(page(3).withMaxResults(8), null);
        assertThat(late.continuation().offset()).isEqualTo(8);
        restart(IDS, page(1), cursor(late), MISMATCH);
        restart(List.of(L), page(3), cursor(late), MISMATCH);
    }

    @Test void everyTraversalOptionContributesEvenIfTheFirstRowsHappenToMatch() {
        RetrievalControls baseline = page(3);
        String token = cursor(read(baseline, null));
        for (var changed : List.of(baseline.withIncludeImportOnly(true), baseline.withIncludeMay(true),
                baseline.withIncludeLexical(true), baseline.withIncludeMentions(true),
                controls(3, 2, Set.of("calls")), controls(3, 2, Set.of("unknown")))) {
            restart(IDS, changed, token, MISMATCH);
        }
        restart(List.of(A, L), baseline, token, MISMATCH);
    }

    @Test void traceLimitAndOrderingVocabularyAreCapturedForEveryRequest() {
        var baseline = page(3);
        String token = cursor(read(baseline, null));
        service.withTraceNodeBudget(128);
        restart(IDS, baseline, token, MISMATCH);
        String smaller = cursor(read(baseline, null));
        service.withDeclaredArtifactKinds(Set.of("java.method"));
        restart(IDS, baseline, smaller, MISMATCH);
    }

    @Test void twoProjectsWithTheSameIdsAndGenerationAreDistinct() {
        var first = read(page(3), null);
        service = create(root.resolve("same-data"));
        var other = read(page(3), null);
        assertThat(other.impacted()).isEqualTo(first.impacted());
        restart(IDS, page(3), cursor(first), MISMATCH);
        assertThat(new String(Base64.getDecoder().decode(cursor(other)), StandardCharsets.US_ASCII))
                .doesNotContain("same-data", "generation-1", A, B);
    }

    @Test void unchangedTraversalReconstructsEveryRowAndWitnessThroughTerminalPage() {
        var all = read(page(3).withMaxResults(100), null);
        assertThat(all.impacted()).hasSize(10);
        var collected = new ArrayList<ImpactHop>();
        String token = null;
        int pages = 0;
        do {
            var part = read(List.of(B, A, A), page(3).withMaxResults(pages == 0 ? 1 : 3), token);
            assertThat(part.diagnostics()).extracting(Diagnostic::code).doesNotContain(MISMATCH, INVALID);
            assertThat(part.impacted()).isNotEmpty();
            collected.addAll(part.impacted());
            assertThat(part.pageInfo().omittedCount()).isEqualTo(10 - collected.size());
            token = part.continuation() == null ? null : cursor(part);
            if (token != null) assertThat(part.continuation().offset()).isEqualTo(collected.size());
            assertThat(++pages).isLessThanOrEqualTo(4);
        } while (token != null);
        assertThat(pages).isEqualTo(4);
        assertThat(collected).isEqualTo(all.impacted());
        assertThat(collected).extracting(ImpactHop::artifactId).doesNotHaveDuplicates();
        assertThat(collected).filteredOn(h -> h.artifactId().equals(C2)).singleElement()
                .satisfies(h -> {
                    assertThat(h.reachedFrom()).containsExactly(A, B);
                    assertThat(h.hopDistance()).isOne();
                    assertThat(h.sourceLocation()).contains("C2.java");
                });
    }

    @Test void largestPageLimitResumesWithoutOverflow() {
        var first = read(page(3), null);
        var all = read(page(3).withMaxResults(100), null);
        var last = read(page(3).withMaxResults(Integer.MAX_VALUE), cursor(first));

        assertThat(first.impacted()).hasSize(2);
        assertThat(last.impacted()).hasSize(8).isEqualTo(all.impacted().subList(2, 10));
        assertThat(last.origins()).isEqualTo(first.origins());
        assertThat(last.pageInfo().omittedCount()).isZero();
        assertThat(last.pageInfo().hasMore()).isFalse();
        assertThat(last.continuation()).isNull();
        assertThat(last.diagnostics()).extracting(Diagnostic::code).doesNotContain(MISMATCH, INVALID);
    }

    @Test void originOrderDefaultsAndExtraUnresolvedOriginPreserveTraversal() {
        var initial = RetrievalControls.defaults().withMaxResults(2);
        String token = cursor(read(initial, null));
        var page = read(initial, token);
        var equivalent = read(List.of(B, "missing:x", A, B), initial, token);
        assertThat(equivalent.impacted()).isEqualTo(page.impacted());
        assertThat(cursor(equivalent)).isEqualTo(cursor(page));
        assertThat(equivalent.diagnostics()).extracting(Diagnostic::code).doesNotContain(MISMATCH, INVALID);
        assertThat(equivalent.origins().entries()).hasSize(3);
        assertThat(equivalent.origins().entries()).anyMatch(o -> "NOT_FOUND".equals(o.status()));
    }

    @Test void onlyAnEntirelyBlankCursorMayBypassTheMultiTokenGrammar() {
        var first = read(page(3), null);
        String token = cursor(first);
        for (String malformed : List.of(" " + token, token + "\n", " ".repeat(128) + token)) {
            restart(IDS, page(3), malformed, INVALID);
        }
        assertThat(read(page(3), " \t")).isEqualTo(first);
        assertThat(new ImpactQuery(A, page(3), " Mg== ").cursor()).isEqualTo("Mg==");
    }

    @Test void oldSingleAndMultiTokensNeverResumeAnotherMode() {
        for (String text : List.of("2", "o1|0123456789abcdef|2")) {
            String token = Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
            restart(IDS, page(3), token, MISMATCH);
        }
        var base = service.impact(new ImpactQuery(A, page(3), null));
        for (var token : List.of("bzF8MDEyMzQ1Njc4OWFiY2RlZnwy", cursor(read(page(3), null)))) {
            var single = service.impact(new ImpactQuery(A, page(3), token));
            assertThat(single.diagnostics()).extracting(Diagnostic::code).contains(MISMATCH);
            assertThat(single.impacted()).isEqualTo(base.impacted());
        }
    }
}
