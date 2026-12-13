package io.effective.retrieval.plugin.javadoc;

/**
 * Feature 160 (FR-007, research R5) — the minimal, plugin-owned doc-trust vocabulary written as
 * generic string artifact-{@code fields} keys (NO new core enum/class). The three constant values
 * ({@code docKind=javadoc}, {@code docStatus=active}, {@code docTrust=AUTHORITATIVE}) are a forward
 * vocabulary contract: feature 161 (Markdown) and a future PDF plugin reuse the SAME keys, and
 * 161's {@code DocTrust.derive(kind,status)} MUST accept these exact strings. 160/161 MUST NOT
 * rename them.
 */
final class DocTrustFields {

    /** Generic doc-block marker key (Lucene Block 1 is gated on its PRESENCE, any value). */
    static final String DOC_KIND = "docKind";
    static final String DOC_STATUS = "docStatus";
    static final String DOC_TRUST = "docTrust";

    static final String DOC_KIND_VALUE = "javadoc";
    static final String DOC_STATUS_VALUE = "active";
    static final String DOC_TRUST_VALUE = "AUTHORITATIVE";

    private DocTrustFields() {
    }
}
