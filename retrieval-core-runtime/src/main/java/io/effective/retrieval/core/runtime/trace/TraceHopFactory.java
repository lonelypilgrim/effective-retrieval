package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Feature 169 — builds an evidence-labelled {@link TraceHop} from a reached artifact and the link
 * traversed to reach it (RC-002/FR-017). The producer, reason and confidence band come from the link (its first
 * {@link Evidence} for the producer); the band is the producing link's band <em>verbatim</em> — this factory never
 * upgrades it. The location (project-root-relative path, 1-based line and end line) is the reached artifact's own:
 * its first evidence, else its {@code sourceLocation}, else the link's evidence, always path and lines from one
 * source.
 */
public final class TraceHopFactory {

    private final Function<String, Optional<Artifact>> lookup;
    private final Function<String, Optional<Artifact>> reachedLookup;

    public TraceHopFactory(Function<String, Optional<Artifact>> lookup) {
        this(lookup, lookup);
    }

    public TraceHopFactory(Function<String, Optional<Artifact>> lookup,
                           Function<String, Optional<Artifact>> reachedLookup) {
        this.lookup = lookup;
        this.reachedLookup = reachedLookup;
    }

    /** A hop reached by following {@code link} to {@code targetId}. */
    public TraceHop fromLink(String targetId, Link link) {
        Artifact artifact = lookup.apply(targetId).orElse(null);
        String kind = artifact != null ? artifact.kind() : kindOf(targetId);
        Evidence linkEvidence = firstEvidence(link.evidence());
        String producer = linkEvidence != null ? linkEvidence.producer() : link.producer();
        String reason = link.reason();
        SourceLocation location = locationFrom(linkEvidence, artifact);
        return new TraceHop(targetId, kind, link.type(), producer, location.path(), location.start(),
                location.end(), reason, link.confidence());
    }

    /**
     * Feature 249 (H-2/D5) — a SELF self-hop whose target IS {@code artifact} itself, used when an
     * entrypoint kind declares an EMPTY handler chain (SELF): the handler resolves to the entrypoint and
     * the forward {@code calls}* walk runs from it. Carries EXACT fields: {@code linkType="self"} (an
     * explicit sentinel), producer = the artifact's producer, confidence = the artifact's primary-evidence
     * confidence, and location = the artifact's primary evidence (project-root-relative path + 1-based
     * line range), falling back to the parsed {@code sourceLocation}. The four migrated entrypoint kinds
     * keep non-empty chains → {@link #fromLink} → byte-identical; this path is exercised ONLY by the new
     * {@code entrypoint.annotated} SELF kind.
     */
    public TraceHop fromArtifact(Artifact artifact) {
        Evidence artifactEvidence = firstEvidence(artifact.evidence());
        SourceLocation location = locationFrom(null, artifact);
        Confidence confidence = artifactEvidence != null ? artifactEvidence.confidence() : Confidence.INFERRED;
        return new TraceHop(artifact.id(), artifact.kind(), "self", artifact.producer(), location.path(),
                location.start(), location.end(), "self handler (entrypoint is its own handler)", confidence);
    }

    /**
     * A downstream hop reached on the forward {@code calls}* walk, built from one {@link FlowStep}. The step carries
     * the id, kind, link type, producer, reason and band of the edge it crossed. Feature 525 (FR-001, FR-002): the
     * location is the <em>reached</em> artifact's own, by {@link #fromLink}'s rule, read through
     * {@code reachedLookup}; when that misses, the step's {@code sourceLocation} (which the flow engine copied from
     * the same artifact) comes before the crossed link's evidence. Path and lines always come from one source.
     */
    public TraceHop fromFlowStep(FlowStep step) {
        Artifact reached = reachedLookup.apply(step.artifactId()).orElse(null);
        Evidence linkEvidence = firstEvidence(step.evidence());
        SourceLocation location = reached != null ? locationFrom(linkEvidence, reached) : stepLocation(step,
                linkEvidence);
        return new TraceHop(step.artifactId(), step.artifactKind(), step.linkType(), step.producer(),
                location.path(), location.start(), location.end(), step.reason(), step.confidence());
    }

    private static SourceLocation stepLocation(FlowStep step, Evidence linkEvidence) {
        String parsed = parseSourceLocation(step.sourceLocation());
        if (parsed != null) {
            return new SourceLocation(parsed, parseLine(step.sourceLocation()), null);
        }
        return locationFrom(linkEvidence, null);
    }

    private static Evidence firstEvidence(List<Evidence> evidence) {
        return evidence == null || evidence.isEmpty() ? null : evidence.get(0);
    }

    private static SourceLocation locationFrom(Evidence linkEvidence, Artifact artifact) {
        if (artifact != null) {
            Evidence artifactEvidence = firstEvidence(artifact.evidence());
            if (artifactEvidence != null && artifactEvidence.sourcePath() != null
                    && !artifactEvidence.sourcePath().isBlank()) {
                return new SourceLocation(artifactEvidence.sourcePath(), artifactEvidence.lineStart(),
                        artifactEvidence.lineEnd());
            }
            String parsed = parseSourceLocation(artifact.sourceLocation());
            if (parsed != null) {
                return new SourceLocation(parsed, parseLine(artifact.sourceLocation()), null);
            }
        }
        if (linkEvidence != null && linkEvidence.sourcePath() != null && !linkEvidence.sourcePath().isBlank()) {
            return new SourceLocation(linkEvidence.sourcePath(), linkEvidence.lineStart(),
                    linkEvidence.lineEnd());
        }
        return new SourceLocation("", null, null);
    }

    private static String parseSourceLocation(String sourceLocation) {
        if (sourceLocation == null || sourceLocation.isBlank()) {
            return null;
        }
        int marker = sourceLocation.indexOf(":L");
        return marker < 0 ? sourceLocation : sourceLocation.substring(0, marker);
    }

    private static Integer parseLine(String sourceLocation) {
        if (sourceLocation == null) {
            return null;
        }
        int marker = sourceLocation.indexOf(":L");
        if (marker < 0) {
            return null;
        }
        String tail = sourceLocation.substring(marker + 2);
        int dash = tail.indexOf('-');
        String first = dash < 0 ? tail : tail.substring(0, dash);
        try {
            int value = Integer.parseInt(first.trim());
            return value >= 1 ? value : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** The kind prefix of a {@code kind:...} artifact id (the id verbatim when it has no colon). */
    static String kindOf(String artifactId) {
        int colon = artifactId.indexOf(':');
        return colon < 0 ? artifactId : artifactId.substring(0, colon);
    }

    private record SourceLocation(String path, Integer start, Integer end) {
    }
}
