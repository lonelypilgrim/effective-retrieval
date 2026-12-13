package io.effective.retrieval.plugin.markdown;

/**
 * Feature 161 — the stable producer id, artifact kinds, and link types for the Markdown plugin.
 * Centralized so the descriptor, factory, linkers, and Lucene gate all reference one source of truth
 * (the descriptor-conformance guard, SC-012, asserts declared == emitted).
 */
final class MarkdownNames {

    static final String PRODUCER = "markdown";

    static final String KIND_FILE = "doc.file";
    static final String KIND_SECTION = "doc.section";

    static final String LINK_CONTAINS = "doc.contains";
    static final String LINK_REFERENCES = "doc.references";
    static final String LINK_SUPERSEDED_BY = "doc.superseded_by";
    static final String LINK_SUPERSEDES = "doc.supersedes";

    static final String ARTIFACT_GENERATION_ID = "artifacts-1";
    static final String LINK_GENERATION_ID = "graph-1";

    private MarkdownNames() {
    }
}
