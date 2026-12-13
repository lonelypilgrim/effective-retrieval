package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.version.ConflictState;
import io.effective.retrieval.core.api.version.FrameworkDecisionId;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.SupportLevel;
import io.effective.retrieval.core.api.version.VersionEvidence;
import io.effective.retrieval.core.api.version.VersionScope;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 122 US1 (FR-007/008/010/011): the plugin-private resolver that maps the persistence-API
 * axis signals to a file-scope {@link FrameworkSelection}. ALL javax/jakarta knowledge lives here —
 * core never names a band.
 *
 * <p>Band sources, in precedence order for a given file (FR-011):
 * <ol>
 *   <li>the resolved source-import {@code annotationType} namespace
 *       ({@code javax.*}→{@code jpa-javax}, {@code jakarta.*}→{@code jpa-jakarta});</li>
 *   <li>the persistence.xml / HBM mapping XML namespace (a second decisive source);</li>
 *   <li>supporting POM coordinate evidence from the run inventory (retained as evidence even when a
 *       file-local import already decided the band).</li>
 * </ol>
 *
 * <p>Confidence (FR-008): a source import is {@code EXACT} for the import FACT but the DERIVED band
 * is only {@code INFERRED}; a literal local dependency version is {@code EXACT}; an unresolved
 * {@code ${...}} version is {@code INFERRED}. A band is NEVER {@code EXACT} solely from an import.
 * With no decisive evidence the band is the {@code jpa-unknown} sentinel at {@code HEURISTIC}
 * (FR-010) — never a guessed decided band.
 */
public final class PersistenceApiAxisResolver {

    static final String PLUGIN_ID = "jpa-hibernate";
    static final String FRAMEWORK_ID = "jakarta-persistence";
    static final String AXIS = "persistence-api";

    static final String BAND_JAKARTA = "jpa-jakarta";
    static final String BAND_JAVAX = "jpa-javax";
    static final String BAND_UNKNOWN = "jpa-unknown";
    static final String BAND_CONFLICT = "jpa-conflict";

    static final String DIALECT_JAKARTA = "jakarta-persistence-3";
    static final String DIALECT_JAVAX = "javax-persistence-2";

    // The persistence-API namespace markers — also the coordinate substrings used to match supporting
    // POM evidence (FR-007). javax.* → jpa-javax; jakarta.* → jpa-jakarta.
    private static final String JAKARTA_NS = "jakarta.persistence";
    private static final String JAVAX_NS = "javax.persistence";

    /**
     * Resolve the file-scope decision from a resolved source-import {@code annotationType}
     * (e.g. {@code jakarta.persistence.Entity}). The import decides the band (INFERRED); supporting
     * POM coordinate evidence for the same namespace is retained at its own confidence (FR-011).
     */
    public FrameworkSelection resolveFromAnnotation(String annotationType, String relpath,
            List<VersionEvidence> pomVersionEvidence) {
        if (annotationType != null && annotationType.startsWith(JAKARTA_NS + ".")) {
            return decided(BAND_JAKARTA, DIALECT_JAKARTA, SupportLevel.CURRENT, relpath, annotationType,
                    pomVersionEvidence);
        }
        if (annotationType != null && annotationType.startsWith(JAVAX_NS + ".")) {
            return decided(BAND_JAVAX, DIALECT_JAVAX, SupportLevel.MAINTENANCE, relpath, annotationType,
                    pomVersionEvidence);
        }
        return resolveUnknown(relpath, pomVersionEvidence);
    }

    /**
     * Resolve the file-scope decision from an XML namespace string (persistence.xml / HBM). A
     * {@code jakarta.*}/{@code javax.*} namespace decides the band (INFERRED); anything else is the
     * unknown sentinel.
     */
    public FrameworkSelection resolveFromXmlNamespace(String namespace, String relpath,
            List<VersionEvidence> pomVersionEvidence) {
        if (namespace != null && namespace.contains(JAKARTA_NS)) {
            return decided(BAND_JAKARTA, DIALECT_JAKARTA, SupportLevel.CURRENT, relpath, namespace,
                    pomVersionEvidence);
        }
        if (namespace != null && namespace.contains(JAVAX_NS)) {
            return decided(BAND_JAVAX, DIALECT_JAVAX, SupportLevel.MAINTENANCE, relpath, namespace,
                    pomVersionEvidence);
        }
        return resolveUnknown(relpath, pomVersionEvidence);
    }

    /** FR-010: no decisive evidence → the {@code jpa-unknown} sentinel band at {@code HEURISTIC}. */
    public FrameworkSelection resolveUnknown(String relpath, List<VersionEvidence> pomVersionEvidence) {
        String decisionId = fileDecisionId(relpath);
        List<VersionEvidence> refs = new ArrayList<>(supportingPom(pomVersionEvidence));
        return new FrameworkSelection(decisionId, PLUGIN_ID, FRAMEWORK_ID, AXIS, fileScope(relpath),
                BAND_UNKNOWN, null, SupportLevel.UNKNOWN, Confidence.HEURISTIC, ConflictState.NONE,
                List.of(), refs);
    }

    /** The canonical file-scope decision id for this axis at {@code relpath}. */
    public String fileDecisionId(String relpath) {
        return FrameworkDecisionId.of(PLUGIN_ID, FRAMEWORK_ID, AXIS, VersionScope.ScopeType.FILE, relpath);
    }

    private FrameworkSelection decided(String band, String dialectId, SupportLevel supportLevel,
            String relpath, String marker, List<VersionEvidence> pomVersionEvidence) {
        VersionScope scope = fileScope(relpath);
        List<VersionEvidence> refs = new ArrayList<>();
        // The import/namespace FACT is EXACT; the derived band is only INFERRED (FR-008).
        refs.add(new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, band, AXIS, null, null, null,
                marker, relpath, scope, Confidence.EXACT));
        refs.addAll(supportingPom(pomVersionEvidence));
        return new FrameworkSelection(fileDecisionId(relpath), PLUGIN_ID, FRAMEWORK_ID, AXIS, scope, band,
                dialectId, supportLevel, Confidence.INFERRED, ConflictState.NONE, List.of(), refs);
    }

    /**
     * Retain ALL persistence-API project-scope POM coordinate evidence (literal exactVersion stays
     * EXACT, unresolved {@code ${...}} stays INFERRED) at its own confidence. The POM does NOT override
     * the file-local band (FR-011) — even a jakarta POM coordinate is retained as EXACT evidence behind
     * a file's javax import — but it survives in the decision record for auditability.
     */
    private List<VersionEvidence> supportingPom(List<VersionEvidence> pomVersionEvidence) {
        if (pomVersionEvidence == null || pomVersionEvidence.isEmpty()) {
            return List.of();
        }
        List<VersionEvidence> matched = new ArrayList<>();
        for (VersionEvidence evidence : pomVersionEvidence) {
            String c = evidence.coordinate();
            if (c != null && (c.contains(JAKARTA_NS) || c.contains(JAVAX_NS))) {
                matched.add(evidence);
            }
        }
        return matched;
    }

    private VersionScope fileScope(String relpath) {
        return new VersionScope(VersionScope.ScopeType.FILE, relpath);
    }
}
