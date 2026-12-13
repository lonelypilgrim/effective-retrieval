package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.A;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.B;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.Z;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.KindCount;
import io.effective.retrieval.core.api.model.Link;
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

/** Feature 531 (T007, TQ-007): page controls apply once, to the merged list; the cursor binds the origin set. */
class MultiOriginImpactPagingTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void index() {
        List<Link> extra = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            extra.add(ImpactOriginsGraphFixture.link("java.method:r.N" + i + "#n()", A, "calls"));
            extra.add(ImpactOriginsGraphFixture.link("java.method:r.M" + i + "#m()", B, "calls"));
        }
        extra.add(ImpactOriginsGraphFixture.link("java.method:s.H#h()", B, "calls", Confidence.HEURISTIC));
        service = ImpactOriginsGraphFixture.indexed(projectRoot, extra);
    }

    @Test
    void aMergedPageIsASliceOfTheFullUnionNotAUnionOfPages() {
        List<ImpactHop> full = service.impact(query(List.of(A, B), 200, null)).impacted();

        ImpactResult page = service.impact(query(List.of(A, B), 4, null));

        assertThat(full).hasSize(18);
        assertThat(page.impacted()).containsExactlyElementsOf(full.subList(0, 4));
        assertThat(page.pageInfo().total()).isEqualTo(18);
    }

    @Test
    void pagingToTheEndHasNoGapsOrDuplicates() {
        List<ImpactHop> full = service.impact(query(List.of(A, B), 200, null)).impacted();
        List<ImpactHop> collected = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            ImpactResult page = service.impact(query(List.of(A, B), 5, cursor));
            collected.addAll(page.impacted());
            cursor = page.continuation() == null ? null : page.continuation().cursor();
            pages++;
        } while (cursor != null && pages < 10);

        assertThat(pages).isEqualTo(4);
        assertThat(collected).containsExactlyElementsOf(full);
    }

    @Test
    void theHistogramAndUncertaintyCoverTheFullMergedList() {
        ImpactResult page = service.impact(query(List.of(A, B), 4, null));

        assertThat(page.impactedKindHistogram()).extracting(KindCount::count)
                .satisfies(counts -> assertThat(counts.stream().mapToInt(Integer::intValue).sum()).isEqualTo(18));
        assertThat(page.impacted()).extracting(ImpactHop::artifactId).doesNotContain("java.method:s.H#h()");
        assertThat(page.uncertainty().clean()).isFalse();
        assertThat(page.uncertainty().heuristicLinkCount()).isEqualTo(1);
    }

    @Test
    void aCursorFromAnotherOriginSetIsAMismatchAndServesPageOne() {
        String cursor = service.impact(query(List.of(A, B), 4, null)).continuation().cursor();

        ImpactResult replay = service.impact(query(List.of(A, Z), 4, cursor));

        assertThat(replay.diagnostics()).extracting(Diagnostic::code).contains("impact.cursor_origin_mismatch");
        assertThat(replay.impacted()).containsExactlyElementsOf(
                service.impact(query(List.of(A, Z), 4, null)).impacted());
    }

    @Test
    void aSingleOriginCursorGivenToAMultiRequestIsAMismatch() {
        String single = Base64.getEncoder().encodeToString("4".getBytes(StandardCharsets.UTF_8));

        ImpactResult result = service.impact(query(List.of(A, B), 4, single));

        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("impact.cursor_origin_mismatch");
        assertThat(result.continuation().offset()).isEqualTo(4);
    }

    @Test
    void aMultiOriginCursorGivenToASingleRequestIsAMismatch() {
        String multi = service.impact(query(List.of(A, B), 4, null)).continuation().cursor();

        ImpactResult result = service.impact(new ImpactQuery(A, controls(4), multi));

        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("impact.cursor_origin_mismatch");
        assertThat(result.continuation().offset()).isEqualTo(4);
    }

    @Test
    void aMalformedCursorKeepsTheInvalidCursorCode() {
        ImpactResult result = service.impact(query(List.of(A, B), 4, "%%not-base64%%"));

        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("impact.invalid_cursor")
                .doesNotContain("impact.cursor_origin_mismatch");
    }

    @Test
    void theMultiCursorIsVersionedAndCarriesTheOriginFingerprint() {
        String cursor = service.impact(query(List.of(A, B), 4, null)).continuation().cursor();

        String decoded = new String(Base64.getDecoder().decode(cursor), StandardCharsets.UTF_8);

        assertThat(decoded).matches("o1\\|[0-9a-f]{16}\\|4");
    }

    private static ImpactQuery query(List<String> ids, int maxResults, String cursor) {
        return new ImpactQuery(null, ids, null, false, controls(maxResults), cursor);
    }

    private static RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.25, maxResults, 65_536, 8, 8, 200, true, Set.of(), Set.of());
    }
}
