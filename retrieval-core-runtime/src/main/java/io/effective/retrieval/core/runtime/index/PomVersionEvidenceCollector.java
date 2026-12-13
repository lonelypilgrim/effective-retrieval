package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.version.VersionEvidence;
import io.effective.retrieval.core.api.version.VersionScope;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 122 (FR-005, D2): the generic, framework-agnostic POM evidence pre-pass. It is a pure mapping
 * over the dependency/property version tuples already surfaced by {@link MavenProjectRootDetector} during
 * profile resolution (off its single hardened DOM pass — this collector parses NO poms itself). Each tuple
 * becomes a generic project-scope {@code BUILD} {@link VersionEvidence}: a literal local version →
 * {@code exactVersion} + {@code EXACT}; an unresolved {@code ${prop}} → {@code inferredRange} +
 * {@code INFERRED}. It classifies NOTHING — no band, no framework hint, no axis; the plugin reads these
 * back by coordinate and decides bands.
 */
public class PomVersionEvidenceCollector {

    /**
     * Maps the supplied already-parsed pom version tuples into generic BUILD evidence. The tuples come from
     * the SAME {@link MavenProjectRootDetector#detect} pass run during profile resolution, so no pom is
     * parsed a second time here.
     */
    public List<VersionEvidence> collect(List<MavenProjectRootDetector.PomVersionTuple> pomEvidence) {
        VersionScope projectScope = new VersionScope(VersionScope.ScopeType.PROJECT, ".");
        List<VersionEvidence> evidence = new ArrayList<>();
        for (MavenProjectRootDetector.PomVersionTuple tuple : pomEvidence) {
            boolean literal = tuple.exactVersion() != null && !tuple.exactVersion().isBlank();
            Confidence confidence = literal ? Confidence.EXACT : Confidence.INFERRED;
            evidence.add(new VersionEvidence(
                    VersionEvidence.EvidenceSource.BUILD,
                    null,                     // frameworkHint: core classifies nothing
                    null,                     // axis: defaults to "runtime"
                    tuple.coordinate(),
                    literal ? tuple.exactVersion() : null,
                    literal ? null : tuple.inferredRange(),
                    tuple.coordinate(),       // marker = the generic coordinate
                    tuple.pomPath(),
                    projectScope,
                    confidence));
        }
        return List.copyOf(evidence);
    }
}
