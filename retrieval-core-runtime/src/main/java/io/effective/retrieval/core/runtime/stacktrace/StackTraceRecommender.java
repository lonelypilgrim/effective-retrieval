package io.effective.retrieval.core.runtime.stacktrace;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Feature 193 — the pinned recommendation total order (FR-025): (outer) status priority
 * {@code exact} &gt; {@code ambiguous_overload} &gt; {@code class_only}; (middle) section priority
 * deepest {@code Caused by:} cause first → shallower → primary, chains of concatenated depth-0
 * sections walked in document order, {@code Suppressed:} sections searched LAST in document order;
 * (inner) frame position topmost (nearest the throw site) first. The first resolved frame found in
 * this order wins; {@code unmapped} frames are never eligible.
 *
 * <p>Spec-critique I2: an all-library deepest cause contributes no eligible frame, so the walk
 * proceeds to shallower causes and yields the project WRAPPING frame — the actual edit point.
 */
public final class StackTraceRecommender {

    private static final String FIX_CONTEXT_TOOL = "assemble_fix_context";

    private StackTraceRecommender() {
    }

    /** Computes the recommendation; {@code resolutions} is index-aligned with the parsed frames. */
    public static Recommendation recommend(ParsedTrace trace, List<FrameResolution> resolutions) {
        List<ParsedTrace.ExceptionSection> walk = sectionWalkOrder(trace.sections());
        for (String status : List.of(FrameResolution.STATUS_EXACT,
                FrameResolution.STATUS_AMBIGUOUS_OVERLOAD, FrameResolution.STATUS_CLASS_ONLY)) {
            for (ParsedTrace.ExceptionSection section : walk) {
                for (int frameIndex : section.frameIndexes()) {
                    FrameResolution resolution = resolutions.get(frameIndex);
                    if (status.equals(resolution.status())) {
                        return winner(section, frameIndex, resolution);
                    }
                }
            }
        }
        return new Recommendation(Recommendation.STATUS_NO_PROJECT_FRAME, null, null, null, null,
                null, null, null,
                "No project-owned frame resolved at any ladder rung; see unmappedSummary for the "
                        + "per-reason breakdown (the trace may belong to a different corpus or be "
                        + "entirely JDK/library frames).",
                null);
    }

    /**
     * Middle-order section walk: per FR-025, non-suppressed sections grouped into chains by their
     * depth-0 root (document order across chains — Q1 concatenated traces), deepest cause first
     * within a chain; ALL suppressed sections appended last in document order.
     */
    static List<ParsedTrace.ExceptionSection> sectionWalkOrder(List<ParsedTrace.ExceptionSection> sections) {
        List<ParsedTrace.ExceptionSection> nonSuppressed = new ArrayList<>();
        List<ParsedTrace.ExceptionSection> suppressed = new ArrayList<>();
        for (ParsedTrace.ExceptionSection section : sections) {
            (section.suppressed() ? suppressed : nonSuppressed).add(section);
        }
        // Chain root = walk parentSection up to the depth-0 ancestor (suppressed parents included
        // in the walk-up so a cause hanging off a suppressed block still keys to one root).
        List<ParsedTrace.ExceptionSection> ordered = new ArrayList<>(nonSuppressed);
        ordered.sort(Comparator
                .comparingInt((ParsedTrace.ExceptionSection s) -> rootIndex(sections, s))
                .thenComparing(Comparator.comparingInt(ParsedTrace.ExceptionSection::depth).reversed())
                .thenComparingInt(ParsedTrace.ExceptionSection::index));
        ordered.addAll(suppressed);
        return ordered;
    }

    private static int rootIndex(List<ParsedTrace.ExceptionSection> sections,
                                 ParsedTrace.ExceptionSection section) {
        ParsedTrace.ExceptionSection current = section;
        while (current.parentSection() != null) {
            current = sections.get(current.parentSection());
        }
        return current.index();
    }

    private static Recommendation winner(ParsedTrace.ExceptionSection section, int frameIndex,
                                         FrameResolution resolution) {
        String where = sectionLabel(section);
        if (FrameResolution.STATUS_AMBIGUOUS_OVERLOAD.equals(resolution.status())) {
            return new Recommendation(Recommendation.STATUS_AMBIGUOUS, frameIndex, section.index(),
                    null, null, null, resolution.confidence(), resolution.candidates(),
                    "Topmost project frame of " + where + " matches "
                            + resolution.candidates().size() + " overloads and the line evidence "
                            + "cannot single one out; choose a candidate and call "
                            + FIX_CONTEXT_TOOL + " with its artifactId.",
                    null);
        }
        String statusNote = FrameResolution.STATUS_CLASS_ONLY.equals(resolution.status())
                ? " (class-level starting point - no member artifact matched)"
                : "";
        return new Recommendation(Recommendation.STATUS_RESOLVED, frameIndex, section.index(),
                resolution.artifactId(), resolution.qualifiedName(), resolution.evidence(),
                resolution.confidence(), null,
                "Topmost " + resolution.status() + "-resolved project frame of " + where
                        + statusNote + ".",
                new Recommendation.SuggestedCall(FIX_CONTEXT_TOOL, resolution.artifactId()));
    }

    private static String sectionLabel(ParsedTrace.ExceptionSection section) {
        if (section.suppressed()) {
            return "suppressed section " + section.index();
        }
        if (section.depth() == 0) {
            return "the primary exception (section " + section.index() + ")";
        }
        return "the deepest eligible cause (section " + section.index()
                + ", depth " + section.depth() + ")";
    }
}
