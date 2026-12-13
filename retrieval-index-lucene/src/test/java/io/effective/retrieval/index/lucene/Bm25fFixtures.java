package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 092: shared builders for BM25F doc fixtures + a thin search helper. A {@code doc.section}
 * is built with an arbitrary NAME (so heading-vs-name divergence can be controlled — the heading-as-name
 * case resolves at PROBE, not BM25, and is deliberately avoided in the precision probes).
 */
final class Bm25fFixtures {

    static final RetrievalControls CONTROLS = LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;

    private Bm25fFixtures() {
    }

    /**
     * A {@code doc.section} fixture. {@code name} is set independently of {@code heading} so a query can
     * be made to fall through to BM25 (it must NOT equal a name, or PROBE resolves it). {@code body} is
     * exactly the string flattened into searchableText.
     */
    static Artifact docSection(String id, String name, String heading, String headingPath,
            List<String> codeRefs, String body) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "guide");
        fields.put("docStatus", "active");
        fields.put("docTrust", "VERIFIED");
        fields.put("docBody", body);
        fields.put("contentTruncated", false);
        fields.put("lineApproximate", false);
        fields.put("heading", heading);
        fields.put("headingPath", headingPath);
        fields.put("sectionId", "#" + id);
        fields.put("codeRefs", codeRefs);
        fields.put("supersededBy", "");
        fields.put("docDate", "");
        fields.put("docTags", List.of());
        fields.put("trustAdvisory", "");
        Evidence e = new Evidence("markdown", "docs/" + id + ".md", 1, 1, "", "r", Confidence.EXACT);
        return new Artifact("doc.section:" + id, "doc.section", "root", name, "docs/" + id + ".md#sec",
                "summary", body, "docs/" + id + ".md", Map.copyOf(fields), "markdown", "g", List.of(e));
    }

    static LuceneArtifactSearch indexOf(Artifact... artifacts) {
        // Feature 351 (FR-025): pin `legacy` EXPLICITLY rather than inheriting the default. This
        // suite's invariant is "scores/rows do not drift", and a deliberate default flip to
        // identifier-aware would drift them for a reason that is not a regression. Inheriting the
        // default would turn that into a red build about the wrong thing; pinning keeps this
        // oracle measuring what it was written to measure.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        search.index(List.of(artifacts));
        return search;
    }

    static List<RankedResult> search(LuceneArtifactSearch s, String query) {
        return s.search(query, null, null, CONTROLS);
    }

    static RankedResult byId(List<RankedResult> results, String id) {
        return results.stream().filter(r -> r.artifactId().equals(id)).findFirst().orElseThrow();
    }

    static int rankOf(List<RankedResult> results, String id) {
        return byId(results, id).rank();
    }
}
