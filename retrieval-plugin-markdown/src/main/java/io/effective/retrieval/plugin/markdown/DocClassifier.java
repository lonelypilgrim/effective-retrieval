package io.effective.retrieval.plugin.markdown;

import java.util.List;
import java.util.Map;

/**
 * Feature 161 (FR-012/FR-016) — the PURE 3-layer documentation classifier. No filesystem reads: the
 * caller supplies the already-parsed frontmatter map and (for the ADR status scan) the body text.
 * First-match-wins PER DIMENSION across the strict layer order: (1) profile {@code docs.rules};
 * (2) YAML frontmatter; (3) built-in path auto-detection.
 */
final class DocClassifier {

    private DocClassifier() {
    }

    /**
     * Classify one file.
     *
     * @param relativePath project-root-relative, forward-slash path
     * @param frontmatter the parsed frontmatter map ({@code type}/{@code status}/{@code superseded_by}/
     *     {@code date}/{@code tags}); empty when none / malformed
     * @param body the parsed Markdown body (used only for the ADR {@code ## Status} scan); may be empty
     * @param rules the ordered profile rules
     * @param defaultKind config {@code defaultDocKind}
     * @param defaultStatus config {@code defaultDocStatus}
     */
    static DocMetadata classify(String relativePath, Map<String, String> frontmatter, String body,
            List<DocRule> rules, DocKind defaultKind, DocStatus defaultStatus) {
        Map<String, String> fm = frontmatter == null ? Map.of() : frontmatter;

        // ---- Layer 1: profile rules (first match wins) ----
        DocKind ruleKind = null;
        DocStatus ruleStatus = null;
        boolean ruleStatusFromFrontmatter = false;
        DocStatus ruleStatusDefault = null;
        for (DocRule rule : rules == null ? List.<DocRule>of() : rules) {
            if (rule.matches(relativePath)) {
                if (rule.exclude()) {
                    return DocMetadata.excludedMarker();
                }
                ruleKind = rule.kind();
                ruleStatus = rule.status();
                ruleStatusFromFrontmatter = rule.docStatusFromFrontmatter();
                ruleStatusDefault = rule.docStatusDefault();
                break; // first matching rule only
            }
        }

        // ---- docKind: rule → frontmatter → path → default ----
        String kindLiteral;
        DocKind kind;
        if (ruleKind != null) {
            kind = ruleKind;
            kindLiteral = ruleKind.value();
        } else if (fm.get("type") != null && !fm.get("type").isBlank()) {
            kindLiteral = fm.get("type").trim();
            kind = DocKind.fromString(kindLiteral);
        } else {
            DocKind detected = BuiltinDocRules.detectKind(relativePath);
            if (detected != DocKind.UNKNOWN) {
                kind = detected;
                kindLiteral = detected.value();
            } else {
                kind = defaultKind;
                kindLiteral = defaultKind.value();
            }
        }

        // ---- docStatus: rule → frontmatter → ADR scan → default ----
        String statusLiteral;
        DocStatus status;
        if (ruleStatusFromFrontmatter) {
            String fmStatus = fm.get("status");
            if (fmStatus != null && !fmStatus.isBlank()) {
                statusLiteral = fmStatus.trim();
                status = DocStatus.fromString(statusLiteral);
            } else if (ruleStatusDefault != null) {
                status = ruleStatusDefault;
                statusLiteral = ruleStatusDefault.value();
            } else {
                status = defaultStatus;
                statusLiteral = defaultStatus.value();
            }
        } else if (ruleStatus != null) {
            status = ruleStatus;
            statusLiteral = ruleStatus.value();
        } else if (fm.get("status") != null && !fm.get("status").isBlank()) {
            statusLiteral = fm.get("status").trim();
            status = DocStatus.fromString(statusLiteral);
        } else {
            // No rule/frontmatter status. For an ADR, scan the body for a ## Status heading.
            DocStatus scanned = (kind == DocKind.ADR) ? BuiltinDocRules.scanAdrStatus(body) : null;
            if (scanned != null) {
                status = scanned;
                statusLiteral = scanned.value();
            } else {
                status = defaultStatus;
                statusLiteral = defaultStatus.value();
            }
        }

        // ---- supersession / date / tags from frontmatter ----
        String supersededBy = fm.get("superseded_by");
        if (supersededBy != null && supersededBy.isBlank()) {
            supersededBy = null;
        }
        // Frontmatter supersession sets status=superseded (overrides any non-rule status decision).
        if (supersededBy != null) {
            status = DocStatus.SUPERSEDED;
            statusLiteral = DocStatus.SUPERSEDED.value();
        }
        String docDate = fm.get("date");
        if (docDate != null && docDate.isBlank()) {
            docDate = null;
        }
        List<String> tags = parseTags(fm.get("tags"));

        DocTrust trust = DocTrust.derive(kind, status);
        return new DocMetadata(kind, kindLiteral, status, statusLiteral, trust,
                supersededBy == null ? null : supersededBy.trim().replace('\\', '/'),
                docDate == null ? null : docDate.trim(), tags, false);
    }

    private static List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        // flexmark yields list frontmatter joined; accept comma- or bracket-delimited forms defensively.
        String cleaned = raw.trim();
        if (cleaned.startsWith("[") && cleaned.endsWith("]")) {
            cleaned = cleaned.substring(1, cleaned.length() - 1);
        }
        List<String> tags = new java.util.ArrayList<>();
        for (String part : cleaned.split(",")) {
            String tag = part.trim();
            if (tag.startsWith("\"") && tag.endsWith("\"") && tag.length() >= 2) {
                tag = tag.substring(1, tag.length() - 1).trim();
            }
            if (!tag.isEmpty() && !tags.contains(tag)) {
                tags.add(tag);
            }
        }
        return tags;
    }
}
