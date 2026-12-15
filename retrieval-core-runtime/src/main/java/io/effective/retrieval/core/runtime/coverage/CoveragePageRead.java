package io.effective.retrieval.core.runtime.coverage;

/** The binding captured by the same read as the rows. An absent identity forces direct delivery. */
public record CoveragePageRead(TestCoverageView view, String generation, String epoch) {
    static CoveragePageRead direct(TestCoverageView result) {
        return new CoveragePageRead(result, null, null);
    }
}
