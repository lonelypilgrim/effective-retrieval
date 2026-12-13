package io.effective.retrieval.core.runtime.source;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FragmentDiagnosticCodes;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.SourceLocationDeriver;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Feature 149: the orchestrating service for the {@code get_code_fragment} MCP tool and CLI
 * {@code get-fragment} command.
 *
 * <h3>Algorithm (per plan.md Phase 2 + spec FR-003a)</h3>
 * <ol>
 *   <li>Look up the artifact via the injected {@code lookup}; absent → {@code fragment.artifact_not_found}.</li>
 *   <li>Clamp {@code contextLines} with the fragment-specific clamp (C-3): negative→0, 0..10 pass, {@code >10}→10.</li>
 *   <li>Select evidence (default=0; {@code evidenceIndex} present → bounds-check → pick entry).</li>
 *   <li>Resolve {@code (path, lineStart, lineEnd)} per FR-003a (the served-artifact span rule):
 *     <ul>
 *       <li>a) evidence has explicit numeric {@code lineStart} → use verbatim;</li>
 *       <li>b) ELSE feed the evidence {@code sourcePath} through
 *           {@link SourceLocationDeriver#deriveFromSourceLocation} to split a {@code :Ls-Le} suffix;</li>
 *       <li>c) ELSE fall back to the artifact {@code sourceLocation} via the same deriver;</li>
 *       <li>d) if location is still UNKNOWN/NONE → {@code fragment.no_location}.</li>
 *     </ul>
 *   </li>
 *   <li>Realpath-containment check (escape → {@code fragment.unsafe_path}).</li>
 *   <li>{@link SourceSlicer#read} → map {@code ReadOutcome.Missing}→{@code file_not_found},
 *       {@code Binary}→{@code unreadable}.</li>
 *   <li>Range present → {@link SourceSlicer#sliceRange} (UNBOUNDED); past-EOF clamp → {@code range_out_of_bounds} WARN.
 *       No range → whole-file fallback.</li>
 *   <li>Apply 262144 response byte budget; wrap into {@link FragmentResult} with provenance {@code note}.</li>
 * </ol>
 *
 * @since 149
 */
public class SourceFragmentService {

    /** Per-file read cap: 2 MiB (same as search_source). */
    private static final int PER_FILE_BYTE_CAP = SourceSearchRequest.PER_FILE_BYTE_CAP;

    /** Default max-line-length (same as search_source). */
    private static final int DEFAULT_MAX_LINE_LENGTH = SourceSearchRequest.DEFAULT_MAX_LINE_LENGTH;

    /**
     * Always-present provenance note on success (D-2: no mtime/hash stored, so drift cannot be
     * detected; honest note only).
     */
    static final String PROVENANCE_NOTE =
            "Content reflects the current working tree and may differ from the indexed generation.";

    /**
     * Resolves and returns the source fragment for the given artifact ID.
     *
     * @param projectRoot     bound project root; source paths are resolved relative to this
     * @param artifactId      the artifact ID to look up
     * @param evidenceIndex   0-based evidence index (null = primary = 0)
     * @param contextLines    extra lines before/after the range (clamped: negative→0, 0..10 pass, >10→10)
     * @param maxResponseSize maximum response byte budget (transport-layer concern; supplied by the caller)
     * @param lookup          function to resolve an artifact by ID (may return empty)
     * @return a {@link FragmentResult} (never null); on error {@code content} is null, diagnostics carry ERROR
     */
    public FragmentResult getFragment(
            Path projectRoot,
            String artifactId,
            Integer evidenceIndex,
            int contextLines,
            int maxResponseSize,
            Function<String, Optional<Artifact>> lookup
    ) {
        List<Diagnostic> diagnostics = new ArrayList<>();

        // (1) Look up artifact
        Optional<Artifact> maybeArtifact = lookup.apply(artifactId);
        if (maybeArtifact.isEmpty()) {
            return error(artifactId, null, FragmentDiagnosticCodes.ARTIFACT_NOT_FOUND,
                    "No artifact found with id: " + artifactId,
                    "Run search_artifacts to find the correct ID, or reindex the project.",
                    DiagnosticSeverity.ERROR);
        }
        Artifact artifact = maybeArtifact.get();

        // (1a) An artifact that claims NO source location of its own has no fragment. Its evidence
        // may still name real files — that is where it was REFERENCED, not where it lives — and
        // serving those bytes would present another declaration's source as this artifact's own.
        //
        // Generic, and it has to be: core names no kind here. The rule is a property of the artifact
        // model (`sourceLocation` is where the artifact IS), and it is inert for everything shipped
        // today — five indexed corpora, 273,000 artifacts, ZERO with a blank source location.
        // Feature 348's external boundary records are the first kind to have one, and the check was
        // added because a test on that kind returned the referencing file's whole body.
        if (artifact.sourceLocation() == null || artifact.sourceLocation().isBlank()) {
            return error(artifactId, artifact.generationId(),
                    FragmentDiagnosticCodes.NO_LOCATION,
                    "Artifact " + artifactId + " declares no source location of its own; its "
                            + "evidence records where it is referenced, not where it is declared.",
                    "Read the referencing sites through the artifact's evidence instead.",
                    DiagnosticSeverity.ERROR);
        }

        // (2) Clamp contextLines (fragment-specific: negative→0)
        int clampedContext = SourceSlicer.clampFragmentContext(contextLines);

        // (3) Evidence selection
        int selectedIndex;
        Evidence selectedEvidence;
        if (evidenceIndex == null) {
            selectedIndex = 0;
            selectedEvidence = artifact.evidence().getFirst();
        } else {
            if (evidenceIndex < 0 || evidenceIndex >= artifact.evidence().size()) {
                return error(artifactId, artifact.generationId(),
                        FragmentDiagnosticCodes.EVIDENCE_INDEX_OUT_OF_RANGE,
                        "evidenceIndex " + evidenceIndex + " is out of range [0, "
                                + (artifact.evidence().size() - 1) + "]",
                        "Pass evidenceIndex in [0, " + (artifact.evidence().size() - 1)
                                + "] or omit to use the primary evidence.",
                        DiagnosticSeverity.ERROR);
            }
            selectedIndex = evidenceIndex;
            selectedEvidence = artifact.evidence().get(evidenceIndex);
        }

        // (4) FR-003a: resolve (path, lineStart, lineEnd) — the served-artifact span rule
        // Strategy: if evidence has explicit numeric lineStart → use verbatim.
        // ELSE: parse the evidence sourcePath via deriveFromSourceLocation (splits :Ls-Le suffix).
        // ELSE: fall back to artifact.sourceLocation().
        ResolvedSpan span = resolveSpan(selectedEvidence, artifact, selectedIndex);
        if (span.locationUnknown()) {
            return error(artifactId, artifact.generationId(),
                    FragmentDiagnosticCodes.NO_LOCATION,
                    "No usable source path could be derived from the selected evidence.",
                    "Check the artifact's source location or select a different evidenceIndex.",
                    DiagnosticSeverity.ERROR);
        }

        // (5) Realpath-containment check (escape → fragment.unsafe_path)
        Path absoluteFile = projectRoot.resolve(span.path());
        try {
            Path realRoot = projectRoot.toRealPath();
            Path realFile = absoluteFile.toRealPath();
            if (!realFile.startsWith(realRoot)) {
                return error(artifactId, artifact.generationId(),
                        FragmentDiagnosticCodes.UNSAFE_PATH,
                        "The resolved file path escapes the project root.",
                        "The artifact's source path is outside the project root; this may indicate"
                                + " a corrupted index. Reindex the project.",
                        DiagnosticSeverity.ERROR);
            }
        } catch (IOException ex) {
            // File missing or broken symlink — treat as file-not-found
            return error(artifactId, artifact.generationId(),
                    FragmentDiagnosticCodes.FILE_NOT_FOUND,
                    "Source file cannot be resolved: " + span.path(),
                    "The source file may have been moved or deleted. Reindex the project.",
                    DiagnosticSeverity.ERROR);
        }

        // (6) Read via SourceSlicer
        SourceSlicer.ReadOutcome outcome = SourceSlicer.read(absoluteFile, PER_FILE_BYTE_CAP);
        return switch (outcome) {
            case SourceSlicer.ReadOutcome.Missing m ->
                    error(artifactId, artifact.generationId(),
                            FragmentDiagnosticCodes.FILE_NOT_FOUND,
                            "Source file not found: " + span.path(),
                            "The source file may have been deleted or moved since indexing. Reindex the project.",
                            DiagnosticSeverity.ERROR);
            case SourceSlicer.ReadOutcome.Binary b ->
                    error(artifactId, artifact.generationId(),
                            FragmentDiagnosticCodes.UNREADABLE,
                            "Source file is binary (not UTF-8 text): " + span.path(),
                            "The file may not be a text source file. Check the artifact's kind.",
                            DiagnosticSeverity.ERROR);
            case SourceSlicer.ReadOutcome.Ok ok ->
                    sliceAndWrap(ok.bytes(), span, clampedContext, artifactId, artifact,
                            selectedIndex, span.path(), diagnostics, maxResponseSize);
        };
    }

    // -----------------------------------------------------------------------
    // Slice and wrap
    // -----------------------------------------------------------------------

    private FragmentResult sliceAndWrap(
            byte[] bytes, ResolvedSpan span, int contextLines,
            String artifactId, Artifact artifact, int selectedIndex,
            String relPath, List<Diagnostic> diagnostics, int maxResponseSize
    ) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        String[] lines = text.split("\n", -1);
        int fileLineCount = lines.length;

        SourceSlicer.SliceResult slice;
        if (span.hasLines()) {
            int reqStart = span.lineStart();
            int reqEnd = span.lineEnd();

            // Clamp past-EOF to file end and add WARN diagnostic
            if (reqStart > fileLineCount) {
                diagnostics.add(warnDiagnostic(artifactId,
                        FragmentDiagnosticCodes.RANGE_OUT_OF_BOUNDS,
                        "Line range [" + reqStart + ", " + reqEnd + "] is past EOF (file has "
                                + fileLineCount + " lines); clamped to file end.",
                        "The file may have changed since indexing. Reindex the project."));
                // Return empty clamped slice (the requested range is entirely past EOF)
                slice = SourceSlicer.sliceRange(lines, fileLineCount, fileLineCount, 0, DEFAULT_MAX_LINE_LENGTH);
            } else {
                int clampedEnd = Math.min(reqEnd, fileLineCount);
                if (clampedEnd < reqEnd) {
                    diagnostics.add(warnDiagnostic(artifactId,
                            FragmentDiagnosticCodes.RANGE_OUT_OF_BOUNDS,
                            "Line range end " + reqEnd + " is past EOF (" + fileLineCount
                                    + " lines); clamped.",
                            "The file may have shrunk since indexing. Reindex the project."));
                }
                slice = SourceSlicer.sliceRange(lines, reqStart, clampedEnd, contextLines, DEFAULT_MAX_LINE_LENGTH);
            }
        } else {
            // No line range → whole-file fallback (sliceRange is UNBOUNDED)
            slice = SourceSlicer.sliceRange(lines, 1, fileLineCount, 0, DEFAULT_MAX_LINE_LENGTH);
        }

        // Apply response byte budget (ONCE at the envelope, not inside sliceRange — C-1)
        String content = slice.content();
        boolean truncated = slice.truncated();
        int returnedLineEnd = slice.lineEnd();
        if (maxResponseSize > 0 && content.length() > maxResponseSize) {
            content = content.substring(0, maxResponseSize);
            truncated = true;
            // Budget truncation cuts at a char boundary, so the returned lineEnd must reflect what was
            // ACTUALLY returned (the "echo the actual span" contract), not the pre-truncation window end.
            returnedLineEnd = slice.lineStart() + (int) content.chars().filter(c -> c == '\n').count();
        }

        return new FragmentResult(
                artifactId,
                artifact.generationId(),
                relPath,
                slice.lineStart(),
                returnedLineEnd,
                selectedIndex,
                content,
                truncated,
                PROVENANCE_NOTE,
                List.copyOf(diagnostics));
    }

    // -----------------------------------------------------------------------
    // FR-003a: span resolution (the served-artifact algorithm)
    // -----------------------------------------------------------------------

    /**
     * Resolves the effective {@code (path, lineStart, lineEnd)} from the selected evidence entry.
     *
     * <p>Priority:
     * <ol>
     *   <li>Evidence has explicit numeric {@code lineStart} → use verbatim (path from evidence).</li>
     *   <li>Parse the evidence {@code sourcePath} via {@link SourceLocationDeriver#deriveFromSourceLocation}
     *       to split a {@code :Ls-Le} suffix (the Lucene-served case).</li>
     *   <li>Fall back to {@code artifact.sourceLocation()} via the same deriver.</li>
     *   <li>UNKNOWN/NONE → {@link ResolvedSpan#noLocation()} = true.</li>
     * </ol>
     */
    private ResolvedSpan resolveSpan(Evidence evidence, Artifact artifact, int selectedIndex) {
        // (a) Check for explicit numeric lineStart — use verbatim
        if (evidence.lineStart() != null) {
            String path = evidence.sourcePath();
            if (isUsablePath(path)) {
                int start = evidence.lineStart();
                int end = evidence.lineEnd() != null ? evidence.lineEnd() : start;
                return ResolvedSpan.withLines(path, start, end);
            }
        }

        // (b) Parse the evidence sourcePath via deriveFromSourceLocation (the :Ls-Le split)
        String evidencePath = evidence.sourcePath();
        if (evidencePath != null && !evidencePath.isBlank()) {
            SourceLocation loc = SourceLocationDeriver.deriveFromSourceLocation(evidencePath);
            if (loc.rangePrecision() == RangePrecision.DERIVED_FROM_SOURCE_LOCATION
                    && loc.startLine() != null) {
                return ResolvedSpan.withLines(loc.path(), loc.startLine(), loc.endLine());
            }
            if (loc.rangePrecision() == RangePrecision.FILE_ONLY && isUsablePath(loc.path())) {
                return ResolvedSpan.pathOnly(loc.path());
            }
        }

        // (c) Fall back to artifact.sourceLocation()
        String sourceLocation = artifact.sourceLocation();
        if (sourceLocation != null && !sourceLocation.isBlank()) {
            SourceLocation loc = SourceLocationDeriver.deriveFromSourceLocation(sourceLocation);
            if (loc.rangePrecision() == RangePrecision.DERIVED_FROM_SOURCE_LOCATION
                    && loc.startLine() != null) {
                return ResolvedSpan.withLines(loc.path(), loc.startLine(), loc.endLine());
            }
            if (loc.rangePrecision() == RangePrecision.FILE_ONLY && isUsablePath(loc.path())) {
                return ResolvedSpan.pathOnly(loc.path());
            }
        }

        // Default resolution for evidence with a usable path (Tier 3 FILE_ONLY via derive)
        if (selectedIndex == 0) {
            // Use the full derive() for the primary evidence (picks best tier)
            try {
                SourceLocation loc = SourceLocationDeriver.derive(artifact);
                if (loc.rangePrecision() != RangePrecision.UNKNOWN
                        && isUsablePath(loc.path())) {
                    if (loc.startLine() != null) {
                        return ResolvedSpan.withLines(loc.path(), loc.startLine(), loc.endLine());
                    }
                    return ResolvedSpan.pathOnly(loc.path());
                }
            } catch (Exception ex) {
                // fall through to NO_LOCATION
            }
        }

        return ResolvedSpan.unknown();
    }

    private static boolean isUsablePath(String path) {
        return path != null && !path.isBlank() && !"unknown".equals(path);
    }

    // -----------------------------------------------------------------------
    // Internal span value object
    // -----------------------------------------------------------------------

    private record ResolvedSpan(String path, Integer lineStart, Integer lineEnd, boolean locationUnknown) {
        static ResolvedSpan withLines(String path, int start, int end) {
            return new ResolvedSpan(path, start, end, false);
        }

        static ResolvedSpan pathOnly(String path) {
            return new ResolvedSpan(path, null, null, false);
        }

        static ResolvedSpan unknown() {
            return new ResolvedSpan(null, null, null, true);
        }

        boolean hasLines() {
            return lineStart != null && lineEnd != null;
        }
    }

    // -----------------------------------------------------------------------
    // Error / warn helpers
    // -----------------------------------------------------------------------

    private static FragmentResult error(
            String artifactId, String generationId,
            String code, String message, String hint, DiagnosticSeverity severity
    ) {
        // generationId in Diagnostic is the contextual generation ID; use the artifact's or the producer name
        String diagGenId = generationId != null ? generationId : FragmentDiagnosticCodes.PRODUCER;
        Diagnostic diag = new Diagnostic(
                code, severity, message,
                List.of(), null, List.of(), hint,
                diagGenId, FragmentDiagnosticCodes.PRODUCER, Map.of());
        return new FragmentResult(artifactId, generationId, null, null, null, null,
                null, false, null, List.of(diag));
    }

    private static Diagnostic warnDiagnostic(
            String artifactId, String code, String message, String hint
    ) {
        return new Diagnostic(
                code, DiagnosticSeverity.WARN, message,
                List.of(artifactId), null, List.of(), hint,
                FragmentDiagnosticCodes.PRODUCER, FragmentDiagnosticCodes.PRODUCER, Map.of());
    }
}
