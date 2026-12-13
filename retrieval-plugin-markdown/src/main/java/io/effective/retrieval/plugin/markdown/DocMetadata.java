package io.effective.retrieval.plugin.markdown;

import java.util.List;

/**
 * Feature 161 — the {@link DocClassifier} output for one file. {@code kindLiteral}/{@code statusLiteral}
 * preserve the verbatim string (so an unknown frontmatter {@code type:videoguide} surfaces as-is on the
 * served artifact), while {@code kind}/{@code status} are the parsed enums used for {@link DocTrust}
 * derivation. {@code trust = DocTrust.derive(kind, status)}.
 *
 * @param kind parsed kind (unknown literal → {@link DocKind#UNKNOWN})
 * @param kindLiteral the verbatim docKind string written to the artifact
 * @param status parsed status (unknown literal → {@link DocStatus#ACTIVE} for derivation)
 * @param statusLiteral the verbatim docStatus string written to the artifact
 * @param trust the derived trust label
 * @param supersededByTargetPath nullable frontmatter {@code superseded_by} relative path
 * @param docDate nullable frontmatter {@code date} verbatim
 * @param docTags frontmatter {@code tags} (possibly empty)
 * @param excluded true when an {@code exclude:true} rule matched (pre-parse skip)
 */
record DocMetadata(DocKind kind, String kindLiteral, DocStatus status, String statusLiteral,
        DocTrust trust, String supersededByTargetPath, String docDate, List<String> docTags,
        boolean excluded) {

    static DocMetadata excludedMarker() {
        return new DocMetadata(DocKind.UNKNOWN, DocKind.UNKNOWN.value(), DocStatus.ACTIVE,
                DocStatus.ACTIVE.value(), DocTrust.INFORMATIONAL, null, null, List.of(), true);
    }
}
