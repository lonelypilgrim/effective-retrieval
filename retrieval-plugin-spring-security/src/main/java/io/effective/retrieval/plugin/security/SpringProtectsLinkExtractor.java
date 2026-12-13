package io.effective.retrieval.plugin.security;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Emits {@code security.protects} links from {@code security.rule} artifacts
 * to matching {@code struts.action} artifacts. Per D10 (confidence INFERRED
 * on both Link and Evidence) and D11 (evidence at rule's intercept-url line;
 * producer = "spring-security" since spring-security owns the source artifact).
 */
final class SpringProtectsLinkExtractor {

    private static final String PRODUCER = "spring-security";
    private static final String GENERATION_ID = "graph-1";
    static final String LINK_TYPE = "security.protects";
    /**
     * The line emitted when the rule artifact located none. Kept at the pre-338 value so no served
     * span moves; the FILE_LEVEL member on that branch is what discloses that it is a placeholder.
     */
    private static final int PLACEHOLDER_LINE = 1;

    List<Link> extract(List<Artifact> rules, List<Artifact> actions) {
        if (rules.isEmpty() || actions.isEmpty()) {
            return List.of();
        }
        List<Link> links = new ArrayList<>();
        for (Artifact rule : rules) {
            Object pattern = rule.fields().get("pattern");
            if (!(pattern instanceof String patternStr) || patternStr.isBlank()) {
                continue;
            }
            AntPathMatcher matcher;
            try {
                matcher = new AntPathMatcher(patternStr);
            } catch (RuntimeException ex) {
                // Malformed Ant pattern → skip silently; the rule artifact itself
                // is still valid, just unmatched. A real diagnostic would be helpful
                // but is out of 049's MVP scope (would need a Diagnostic sink).
                continue;
            }
            Integer ruleLine = locatedEvidenceLine(rule);
            for (Artifact action : actions) {
                Object path = action.fields().get("path");
                if (!(path instanceof String pathStr) || pathStr.isBlank()) {
                    continue;
                }
                // Normalize Struts 2.x action names ("workspace") to a leading-slash
                // form so they match Ant patterns like "/workspace/**".
                String normalized = pathStr.startsWith("/") ? pathStr : "/" + pathStr;
                if (!matcher.matches(normalized) && !matcher.matches(pathStr)) {
                    continue;
                }
                String reason = "Spring Security pattern " + patternStr
                        + " matches action path " + pathStr;
                // Feature 338: two constructions, selected by whether the RULE artifact actually located
                // a line. When it did, that line is the rule's own <intercept-url> start tag — a
                // single-line element that fully bounds the matched rule, so EXACT_LINE. When it did
                // not, the 1 below is the pre-338 placeholder for a position nobody ever found; it is
                // emitted unchanged (no served span moves) but must not be dressed up as a located line.
                Evidence evidence;
                if (ruleLine != null) {
                    evidence = new Evidence(PRODUCER, rule.sourceLocation(),
                            ruleLine, ruleLine, "", reason,
                            Confidence.INFERRED, EvidencePrecision.EXACT_LINE);
                } else {
                    evidence = new Evidence(PRODUCER, rule.sourceLocation(),
                            PLACEHOLDER_LINE, PLACEHOLDER_LINE, "", reason,
                            Confidence.INFERRED, EvidencePrecision.FILE_LEVEL);
                }
                String linkId = rule.id() + ":" + LINK_TYPE + ":" + action.id();
                links.add(new Link(linkId, rule.id(), action.id(), LINK_TYPE,
                        Confidence.INFERRED,
                        "Rule " + patternStr + " protects action " + pathStr,
                        Map.of("rulePattern", patternStr, "actionPath", pathStr),
                        PRODUCER, GENERATION_ID, List.of(evidence)));
            }
        }
        return links;
    }

    /**
     * Feature 338: returns the line the source artifact actually located, or {@code null} when it
     * located none. The previous shape buried a hardcoded {@code 1} here, which made "the parser found
     * line 1" and "nobody ever found a line" arrive at the call site as the same {@code int}. The
     * caller needs to tell them apart to state an honest precision, so the fallback is surfaced rather
     * than substituted; the caller still emits {@link #PLACEHOLDER_LINE} for the unlocated case.
     */
    private static Integer locatedEvidenceLine(Artifact artifact) {
        if (artifact.evidence() == null || artifact.evidence().isEmpty()) {
            return null;
        }
        return artifact.evidence().get(0).lineStart();
    }
}
