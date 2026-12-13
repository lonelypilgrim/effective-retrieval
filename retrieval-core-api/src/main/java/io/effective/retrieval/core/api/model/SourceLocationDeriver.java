package io.effective.retrieval.core.api.model;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 127: derives a {@link SourceLocation} from an {@link Artifact}'s primary evidence at index
 * time (D2). The derivation is deterministic and kind-agnostic — precision depends on what the extractor
 * actually emitted, not on a hardcoded kind list (D6).
 *
 * <p>Precedence (first match wins):
 * <ol>
 *   <li>Usable evidence path + {@code lineEnd > lineStart} → {@link RangePrecision#ARTIFACT_RANGE} /
 *       {@link CoordinateSource#PRIMARY_EVIDENCE}.</li>
 *   <li>Usable evidence path + single line ({@code lineStart} non-null AND ({@code lineEnd == null} OR
 *       {@code lineEnd == lineStart})) → {@link RangePrecision#DECLARATION_LINE} /
 *       {@link CoordinateSource#PRIMARY_EVIDENCE}.</li>
 *   <li>Usable evidence path, no usable line → {@link RangePrecision#FILE_ONLY} /
 *       {@link CoordinateSource#PRIMARY_EVIDENCE}.</li>
 *   <li>No usable evidence path; flat {@code sourceLocation} parses a {@code path:L<s>-L<e>} or
 *       {@code path:L<n>} suffix → {@link RangePrecision#DERIVED_FROM_SOURCE_LOCATION} /
 *       {@link CoordinateSource#SOURCE_LOCATION_STRING}.</li>
 *   <li>No usable evidence path; {@code sourceLocation} is a bare path (no {@code :L} suffix) →
 *       {@link RangePrecision#FILE_ONLY} / {@link CoordinateSource#SOURCE_LOCATION_STRING}.</li>
 *   <li>Nothing trustworthy → {@link RangePrecision#UNKNOWN} / {@link CoordinateSource#NONE}.</li>
 * </ol>
 *
 * <p>A "usable" evidence path is one that is non-null, non-blank, and NOT the {@code "unknown"}
 * sentinel that {@code ArtifactSearchDocument.toArtifact} inserts for reconstructed documents.
 *
 * @since 127
 */
public final class SourceLocationDeriver {

    /** Matches a {@code :L<start>-L<end>} or {@code :L<line>} suffix (e.g., {@code "path:L18-L58"}). */
    private static final Pattern LINE_RANGE_PATTERN =
            Pattern.compile("^(.*):L(\\d+)(?:-L(\\d+))?$");

    private SourceLocationDeriver() {
    }

    /**
     * Derives the structured source location from the given artifact's primary evidence.
     *
     * @param artifact the artifact whose primary evidence ({@code evidence().get(0)}) is consulted
     * @return a non-null {@link SourceLocation}; never {@code null}
     */
    public static SourceLocation derive(Artifact artifact) {
        Evidence primary = artifact.evidence().getFirst();
        String evidencePath = primary.sourcePath();
        boolean usableEvidencePath = isUsablePath(evidencePath);

        if (usableEvidencePath) {
            // Tiers 1, 2, 3: evidence path is trustworthy
            Integer lineStart = primary.lineStart();
            Integer lineEnd = primary.lineEnd();

            if (lineStart != null) {
                if (lineEnd != null && lineEnd > lineStart) {
                    // Tier 1: real range (strictly >)
                    return new SourceLocation(evidencePath, lineStart, lineEnd,
                            RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
                } else {
                    // Tier 2: single line — lineEnd == null OR lineEnd == lineStart (strictly ==)
                    int singleLine = lineStart;
                    return new SourceLocation(evidencePath, singleLine, singleLine,
                            RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
                }
            } else {
                // Tier 3: path present, no usable line
                return new SourceLocation(evidencePath, null, null,
                        RangePrecision.FILE_ONLY, CoordinateSource.PRIMARY_EVIDENCE);
            }
        }

        // Tiers 4, 5, 6: no usable evidence path → inspect the flat sourceLocation string
        return deriveFromSourceLocation(artifact.sourceLocation());
    }

    /**
     * Feature 512 (FR-001): the location a served surface shows for a full {@link Artifact}. It is the
     * primary-evidence derivation when the artifact has evidence, and the flat {@code sourceLocation}
     * string's derivation otherwise. {@code get_artifact}'s {@code location} and {@code impact}'s
     * {@code originLocation} both use it, so the two cannot drift.
     *
     * @param artifact the full artifact
     * @return a non-null {@link SourceLocation}
     */
    public static SourceLocation served(Artifact artifact) {
        return artifact.evidence().isEmpty()
                ? deriveFromSourceLocation(artifact.sourceLocation())
                : derive(artifact);
    }

    /**
     * Feature 130 (US2): derives a {@link SourceLocation} from a flat {@code sourceLocation} string
     * alone — the Tier 4/5/6 portion of {@link #derive(Artifact)}. Used by the composite tools
     * (impact/trace/flow/structure references) that carry a {@code path:L<s>-L<e>} string rather than
     * a full {@link Artifact} with evidence. The precision labels are honest about the lower-fidelity
     * source: {@link RangePrecision#DERIVED_FROM_SOURCE_LOCATION} /
     * {@link CoordinateSource#SOURCE_LOCATION_STRING} for a parsed range, {@link RangePrecision#FILE_ONLY}
     * for a bare path, and {@link RangePrecision#UNKNOWN} / {@link CoordinateSource#NONE} for nothing.
     *
     * @param sourceLocation a flat location string (may be {@code null}/blank)
     * @return a non-null {@link SourceLocation}; never {@code null}
     */
    public static SourceLocation deriveFromSourceLocation(String sourceLocation) {
        if (sourceLocation != null && !sourceLocation.isBlank()) {
            Matcher matcher = LINE_RANGE_PATTERN.matcher(sourceLocation);
            if (matcher.matches()) {
                // Tier 4: has a :L<s>-L<e> or :L<n> suffix
                String path = matcher.group(1);
                int start = Integer.parseInt(matcher.group(2));
                String endGroup = matcher.group(3);
                int end = endGroup != null ? Integer.parseInt(endGroup) : start;
                return new SourceLocation(path, start, end,
                        RangePrecision.DERIVED_FROM_SOURCE_LOCATION, CoordinateSource.SOURCE_LOCATION_STRING);
            }
            // Tier 5: bare path (no :L suffix)
            return new SourceLocation(sourceLocation, null, null,
                    RangePrecision.FILE_ONLY, CoordinateSource.SOURCE_LOCATION_STRING);
        }

        // Tier 6: nothing trustworthy
        return new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);
    }

    /**
     * A path is "usable" when it is non-null, non-blank, and NOT the {@code "unknown"} sentinel
     * that {@code ArtifactSearchDocument.toArtifact} inserts for reconstructed documents.
     */
    private static boolean isUsablePath(String path) {
        return path != null && !path.isBlank() && !"unknown".equals(path);
    }
}
