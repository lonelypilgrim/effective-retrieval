package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.review.Candidate;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Feature 212 (RC1a, research D10): the production {@link ReviewTargetSearch} adapter over
 * {@link LuceneArtifactSearch}. Translates a name/path query into a bounded Lucene search and maps each
 * {@link RankedResult} to a {@link Candidate}, preserving
 * Lucene's relevance order.
 *
 * <p>The resolver ({@link TargetResolver}) owns exact-vs-inexact classification and the deterministic
 * tiebreak; this adapter only supplies ranked candidates carrying the {@code qualifiedName} and
 * {@code sourcePath} the resolver needs to classify. It does NOT have a dedicated unit test (covered via
 * the tool integration test) — it is correct-by-construction over the verified {@code search}/{@code
 * getById} signatures.
 */
public final class LuceneReviewTargetSearch implements ReviewTargetSearch {

    private final LuceneArtifactSearch artifactSearch;

    public LuceneReviewTargetSearch(LuceneArtifactSearch artifactSearch) {
        this.artifactSearch = Objects.requireNonNull(artifactSearch, "artifactSearch");
    }

    @Override
    public List<Candidate> byName(String name, int cap) {
        return searchToCandidates(name, cap);
    }

    @Override
    public List<Candidate> byPath(String path, int cap) {
        // Path search rides the same Lucene query; the PATH_RELATIVE field is folded into the searchable
        // text, so a path query returns artifacts whose source path matches. The resolver classifies
        // exact-vs-suffix by comparing sourcePath to the query verbatim.
        return searchToCandidates(path, cap);
    }

    private List<Candidate> searchToCandidates(
            String query, int cap) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        RetrievalControls controls = RetrievalControls.defaults();
        List<RankedResult> results = artifactSearch.search(query, null, null, controls);
        List<Candidate> out = new ArrayList<>();
        for (RankedResult r : results) {
            if (out.size() >= cap) {
                break;
            }
            out.add(toCandidate(r));
        }
        return List.copyOf(out);
    }

    private static Candidate toCandidate(RankedResult r) {
        String sourceLocation = r.sourceLocation();
        String sourcePath = SourceLocations.sourcePath(sourceLocation);
        Integer line = SourceLocations.startLine(sourceLocation);
        return new Candidate(
                r.artifactId(), nullToEmpty(r.kind()), r.qualifiedName(), sourcePath, line);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
