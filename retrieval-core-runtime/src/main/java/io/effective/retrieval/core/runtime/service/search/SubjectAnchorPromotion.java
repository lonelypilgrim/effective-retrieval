package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchCursorCodec;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.ResolvedSubject;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.Resolution;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.SubjectSeedResult;
import io.effective.retrieval.core.runtime.shaping.EnvelopeEchoBounds;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Feature 402 (ROADMAP #323) — subject-anchor promotion, the step that carries what
 * {@link SubjectSeedResolver} resolved into the lexical block.
 *
 * <p>On the pinned Bench4BL slice the resolver finds the class a bug report names on 83% of pages, and the
 * lexical block never hears about it: BM25F scores a token that names an artifact like any body token, so
 * in 128 of 536 named bugs an unrelated member row sits at rank 1 above the named class. This step moves
 * the lexical rows of the resolved subjects <b>directly below the leading row</b> of the block —
 * <b>positionally</b>: relative order kept on both sides, ranks re-numbered, scores and every other field
 * untouched, no change to the scorer's field set or phase order, and the graph appendix seeded from the
 * <b>un-promoted</b> block (the caller hands the reranker {@link Outcome#unpromoted()} and the placement
 * {@link Outcome#promoted()}).
 *
 * <p><b>Feature 481: below the leading row, not at the head.</b> 402 put the anchor rows first. Feature 419
 * held that: on reports that do not name the fixed file, the promoted class took rank 1 from a correct
 * file. The leading row is the first row the request's removal passes keep, so the first lexical row a
 * caller is served is the one control-off serves. The served lexical order is {@code R} with its anchor
 * rows moved directly behind {@code R}'s first row, where {@code R} is the block without the rows the
 * appendix promotion took and the rows the removal passes drop ({@link #arrange}).
 *
 * <p>Two guards bound the harm side (an INDIRECT bug names classes that are, by definition, not the fixed
 * files): the resolver's own distinctiveness contract (UNIQUE or ≤ 5 candidates) is the only admissible
 * anchor source — a whole-token name match that did not resolve is not an anchor — and the step applies
 * only when the anchor rows span at most {@link #ANCHOR_FILE_CAP} distinct source files.
 *
 * <p><b>Feature 483: only types the query names.</b> Feature 482's full run lost INDIRECT bugs where the
 * anchor came from a member the resolver matched to a report word, or from a type the report never names.
 * The anchors are now the rows of <em>named type subjects</em> only ({@link NamedSubjects}): a subject of a
 * type kind whose simple name the executed query contains as a whole identifier, with exact case. When the
 * resolver returned subjects and none qualifies, the step declines with {@code unnamed_subject}, decided on
 * the resolver's output and the query alone, before any row is read. Every later rung, the file cap
 * included, sees only the named anchors. The resolver is untouched, so {@code subjectSeed} is too.
 *
 * <p>Stateless. Every decision a reader of the response needs (the diagnostic code, the hint payload, the
 * cursor token) lives on {@link Served} so the read model's wiring stays small and each is unit-testable.
 */
public final class SubjectAnchorPromotion {

    /** FR-005: promote only when the anchor rows span at most this many distinct source files (inclusive). */
    public static final int ANCHOR_FILE_CAP = 3;

    /**
     * The fixed JSON bytes of one compact {@code promoted} entry beyond its two string bodies and two rank
     * digit strings, counted exactly: {@code {"artifactId":"} (15) + {@code ","resolution":"} (16) +
     * {@code ","fromRank":} (13) + {@code ,"toRank":} (10) + {@code }} (1) + the {@code ,} that separates it
     * from its neighbour (1). The separator is charged to every entry, so the sum over-counts a list by one
     * byte — the safe direction. The first version allowed a flat 48 and under-counted a 200-byte id by
     * nine bytes (found by the Codex reviewer of the diff gate).
     */
    static final int MOVED_FRAMING_BYTES = 56;

    private SubjectAnchorPromotion() {
    }

    /** FR-011: the closed, ORDERED reason set — the ladder is evaluated top to bottom, first true wins. */
    public enum Reason {
        SUBJECT_SEED_OFF(SearchDiagnosticCodes.SUBJECT_ANCHOR_REASON_SUBJECT_SEED_OFF),
        NO_SUBJECT(SearchDiagnosticCodes.SUBJECT_ANCHOR_REASON_NO_SUBJECT),
        UNNAMED_SUBJECT(SearchDiagnosticCodes.SUBJECT_ANCHOR_REASON_UNNAMED_SUBJECT),
        NO_ANCHOR_ROW(SearchDiagnosticCodes.SUBJECT_ANCHOR_REASON_NO_ANCHOR_ROW),
        ANCHOR_CAP_EXCEEDED(SearchDiagnosticCodes.SUBJECT_ANCHOR_REASON_ANCHOR_CAP_EXCEEDED),
        ALREADY_LEADING(SearchDiagnosticCodes.SUBJECT_ANCHOR_REASON_ALREADY_LEADING),
        NO_SERVED_CHANGE(SearchDiagnosticCodes.SUBJECT_ANCHOR_REASON_NO_SERVED_CHANGE);

        private final String code;

        Reason(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /** An anchor row: a lexical row whose artifact id is one of the request's resolved subjects. */
    public record Anchor(String artifactId, Resolution resolution, int originalIndex, String path) {
    }

    /** One promoted row whose served position changed; ranks are positions in the two post-filter projections. */
    public record Moved(String artifactId, Resolution resolution, int fromRank, int toRank) {
    }

    /**
     * The step's result. {@code promoted} is the lexical block after the step — the SAME list object as
     * {@code unpromoted} when nothing moved, a re-ranked copy when rows did. {@code stepReason} is null
     * exactly when rows moved at the step; the served outcome then decides whether the move survived the
     * removal passes. {@code keep} is the request's removal predicate, kept so {@link #withoutArtifacts}
     * can re-derive the arrangement. {@code unnamedSubjects} (feature 483) is how many of the resolver's
     * subjects are not named type subjects; it is fixed by the request and never changes with the rows.
     */
    public record Outcome(
            List<RankedResult> promoted,
            List<RankedResult> unpromoted,
            List<Anchor> anchors,
            int anchoredFileCount,
            Reason stepReason,
            Predicate<RankedResult> keep,
            int unnamedSubjects
    ) {
        public Outcome {
            promoted = Objects.requireNonNull(promoted, "promoted");
            unpromoted = Objects.requireNonNull(unpromoted, "unpromoted");
            anchors = List.copyOf(anchors == null ? List.of() : anchors);
            keep = Objects.requireNonNull(keep, "keep");
        }

        /** True when rows moved at the step (the served outcome may still find the move moot). */
        public boolean movedAtStep() {
            return stepReason == null;
        }

        /**
         * Feature 473 (plan D4): the same outcome without {@code artifactIds}. They are the lexical copies
         * of rows the graph appendix promoted. The comparison reference must lose them too, or
         * {@link #servedOutcome} would compare unlike lists and report a move the step never made.
         *
         * <p>Feature 481: the arrangement is RE-DERIVED over what remains, not stripped. Stripping commutes
         * with a head insertion, but not with a leading-row rule: if the appendix took the leading row, the
         * stripped list would start with an anchor row, where control-off starts with the next row. When
         * nothing moved at the step the outcome keeps its reason and the {@code promoted == unpromoted}
         * identity: a block whose anchor rows are already in place stays so when rows are removed.
         */
        public Outcome withoutArtifacts(Set<String> artifactIds) {
            if (artifactIds == null || artifactIds.isEmpty()) {
                return this;
            }
            List<RankedResult> remaining = stripped(unpromoted, artifactIds);
            if (stepReason != null) {
                return new Outcome(remaining, remaining, anchors, anchoredFileCount, stepReason, keep,
                        unnamedSubjects);
            }
            return arranged(remaining, anchors, anchoredFileCount, keep, unnamedSubjects);
        }

        /**
         * Feature 481 (diff gate r2): the same outcome with the move taken back — the un-promoted block,
         * reported as {@code no_served_change}. The read model calls this when the appendix promotion it
         * computed under the MOVED block's protected window took the rows between the leading row and the
         * anchors, which makes the lexical order look unmoved while the response differs from control-off
         * (the window, and so the appendix, came from the move). Serving the withdrawn outcome and
         * recomputing the appendix under the un-promoted window gives control-off's response exactly, which
         * is what {@code no_served_change} and the control-off cursor promise.
         */
        public Outcome withdrawn() {
            return new Outcome(unpromoted, unpromoted, anchors, anchoredFileCount, Reason.NO_SERVED_CHANGE, keep,
                    unnamedSubjects);
        }

        private static List<RankedResult> stripped(List<RankedResult> rows, Set<String> artifactIds) {
            List<RankedResult> kept = new ArrayList<>(rows.size());
            for (RankedResult row : rows) {
                if (!artifactIds.contains(row.artifactId())) {
                    kept.add(row.withRank(kept.size() + 1));
                }
            }
            return kept;
        }

        /**
         * FR-011 / D1a: decide "applied" on the SERVED order. {@code servedLexicalProjection} is the
         * non-appendix projection of the served list after the removal passes, in served order;
         * {@code keep} is the same per-row predicate those passes applied. Because both passes preserve
         * relative order, the un-promoted block under {@code keep} is exactly what control-off would have
         * served, and "applied" is simply whether the two id sequences differ.
         */
        public Served servedOutcome(List<RankedResult> servedLexicalProjection, Predicate<RankedResult> keep) {
            Objects.requireNonNull(servedLexicalProjection, "servedLexicalProjection");
            Objects.requireNonNull(keep, "keep");
            if (stepReason != null) {
                return new Served(false, stepReason, List.of(), anchoredFileCount, Map.of(), unnamedSubjects,
                        List.of());
            }
            List<String> served = ids(servedLexicalProjection);
            List<String> controlOff = new ArrayList<>();
            for (RankedResult row : unpromoted) {
                if (keep.test(row)) {
                    controlOff.add(row.artifactId());
                }
            }
            if (served.equals(controlOff)) {
                return new Served(false, Reason.NO_SERVED_CHANGE, List.of(), anchoredFileCount, Map.of(),
                        unnamedSubjects, List.of());
            }
            Map<String, Anchor> byId = new LinkedHashMap<>();
            for (Anchor anchor : anchors) {
                byId.put(anchor.artifactId(), anchor);
            }
            List<Moved> moved = new ArrayList<>();
            // Every served anchor's resolution, moved or not and before the echo budget trims `promoted`:
            // `promoted` alone cannot say "all anchors UNIQUE" (Codex reviewer, diff gate).
            Map<String, Integer> servedResolutions = new LinkedHashMap<>();
            for (Resolution r : Resolution.values()) {
                servedResolutions.put(r.name(), 0);
            }
            for (int to = 0; to < served.size(); to++) {
                Anchor anchor = byId.get(served.get(to));
                if (anchor == null) {
                    continue;
                }
                servedResolutions.merge(anchor.resolution().name(), 1, Integer::sum);
                int from = controlOff.indexOf(anchor.artifactId());
                if (from >= 0 && from != to) {
                    moved.add(new Moved(anchor.artifactId(), anchor.resolution(), from + 1, to + 1));
                }
            }
            List<String> anchoredIds = new ArrayList<>(byId.keySet());
            java.util.Collections.sort(anchoredIds);
            return new Served(true, null, List.copyOf(moved), anchoredFileCount, servedResolutions,
                    unnamedSubjects, anchoredIds);
        }
    }

    /**
     * What the response says about the step, decided on the served order. Carries the diagnostic code,
     * the hint payload, the hint message and the cursor decision so the read model only wires them.
     * {@code anchoredIds} (feature 483) are the step's anchors, sorted, on an applied outcome and empty
     * otherwise: with the executed query they make the cursor's anchor digest ({@link #cursorAnchorDigest}).
     */
    public record Served(boolean applied, Reason reason, List<Moved> moved, int anchoredFileCount,
            Map<String, Integer> servedResolutions, int unnamedSubjects, List<String> anchoredIds) {
        public Served {
            moved = List.copyOf(moved == null ? List.of() : moved);
            anchoredIds = List.copyOf(anchoredIds == null ? List.of() : anchoredIds);
            servedResolutions = servedResolutions == null ? Map.of()
                    : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(servedResolutions));
            if (applied == (reason != null)) {
                throw new IllegalArgumentException("applied xor reason: applied=" + applied + " reason=" + reason);
            }
        }

        /** FR-013: exactly one of the two codes, decided on the served order. */
        public String diagnosticCode() {
            return applied ? SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED
                    : SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED;
        }

        /**
         * FR-014: the hint's structured payload. {@code queryRef} is the shared bounded query reference every
         * query-carrying hint embeds (feature 390); {@code promoted} is fitted to {@code budget} with the
         * same cumulative rule the subject-seed skip list uses, and {@code promotedOmitted} says how many
         * entries the budget dropped.
         */
        public Map<String, Object> hintPayload(Map<String, Object> queryRef, int budget) {
            Map<String, Object> data = new LinkedHashMap<>(queryRef == null ? Map.of() : queryRef);
            if (applied) {
                List<Moved> fitted = EnvelopeEchoBounds.fitEntries(moved, SubjectAnchorPromotion::movedWireCost, budget);
                List<Map<String, Object>> entries = new ArrayList<>(fitted.size());
                for (Moved m : fitted) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("artifactId", m.artifactId());
                    entry.put("resolution", m.resolution().name());
                    entry.put("fromRank", m.fromRank());
                    entry.put("toRank", m.toRank());
                    entries.add(entry);
                }
                data.put("promoted", entries);
                if (fitted.size() < moved.size()) {
                    data.put("promotedOmitted", moved.size() - fitted.size());
                }
                data.put("anchoredFileCount", anchoredFileCount);
                data.put("servedResolutions", servedResolutions);
                // Feature 483 (FR-006): additive, after every 481 field.
                data.put("unnamedSubjects", unnamedSubjects);
            } else {
                data.put("reason", reason.code());
                if (reason == Reason.ANCHOR_CAP_EXCEEDED) {
                    data.put("anchoredFileCount", anchoredFileCount);
                    data.put("cap", ANCHOR_FILE_CAP);
                }
                if (reason == Reason.UNNAMED_SUBJECT) {
                    data.put("unnamedSubjects", unnamedSubjects);
                }
            }
            return data;
        }

        /** The hint's human-readable message; names the rank frame so a reader does not mistake it for the served rank. */
        public String message() {
            if (applied) {
                return "Subject-anchor promotion moved " + moved.size() + " resolved subject row(s) directly "
                        + "below the leading row of the lexical block; ranks are lexical-block positions after "
                        + "filters, before appendix placement.";
            }
            if (reason == Reason.ANCHOR_CAP_EXCEEDED) {
                return "Subject-anchor promotion did not apply: " + reason.code() + " (" + anchoredFileCount
                        + " anchored files, cap " + ANCHOR_FILE_CAP + ").";
            }
            if (reason == Reason.UNNAMED_SUBJECT) {
                return "Subject-anchor promotion did not apply: " + reason.code() + " (" + unnamedSubjects
                        + " resolved subject(s), none a type named in the query).";
            }
            return "Subject-anchor promotion did not apply: " + reason.code() + ".";
        }

        /**
         * FR-012 / D2a: the cursor decision, CHAINED onto the controls the read model has already adjusted
         * for the other no-effect rules — never re-derived from the request's controls, which would drop
         * those adjustments. Returns the input itself when applied.
         */
        public RetrievalControls cursorControls(RetrievalControls chained) {
            Objects.requireNonNull(chained, "chained");
            return applied ? chained : chained.withSubjectAnchor(false);
        }

        /**
         * Feature 483 (FR-007, plan D3): the digest an applied cursor's anchor token carries, over the exact
         * {@code executedQuery} and {@link #anchoredIds}; null when not applied, so off and not-applied
         * fingerprints keep their pre-483 bytes.
         */
        public String cursorAnchorDigest(String executedQuery) {
            return applied ? SearchCursorCodec.subjectAnchorDigest(executedQuery, anchoredIds) : null;
        }
    }

    private static final Predicate<RankedResult> EVERY_ROW = row -> true;

    /**
     * FR-004..FR-007, feature 481 FR-001/FR-002: the step. {@code lexical} is the final lexical block
     * (post-suppression, pre-appendix); {@code subjects} is the resolver's result for this request (may be
     * null); {@code subjectSeedOn} is the request's subjectSeed control; {@code executedQuery} is the query
     * the resolver was given, the one the named rule reads (feature 483); {@code keep} is the predicate the
     * request's removal passes apply after the step. Never returns null; when nothing moves,
     * {@code promoted} is the input list itself.
     *
     * <p>The ladder up to {@code anchor_cap_exceeded} and {@code already_leading} are decided on the
     * unfiltered block, as under 402. A move the removal passes make moot at the step is
     * {@code no_served_change}.
     */
    public static Outcome apply(List<RankedResult> lexical, SubjectSeedResult subjects, boolean subjectSeedOn,
            String executedQuery, Predicate<RankedResult> keep) {
        Objects.requireNonNull(keep, "keep");
        List<RankedResult> block = lexical == null ? List.of() : lexical;
        if (!subjectSeedOn) {
            return new Outcome(block, block, List.of(), 0, Reason.SUBJECT_SEED_OFF, keep, 0);
        }
        if (subjects == null || !subjects.hasSubjects()) {
            return new Outcome(block, block, List.of(), 0, Reason.NO_SUBJECT, keep, 0);
        }
        // Feature 483 (FR-003, FR-004): only named type subjects anchor, decided before any row is read.
        List<ResolvedSubject> named = NamedSubjects.named(subjects.subjects(), executedQuery);
        int unnamed = subjects.subjects().size() - named.size();
        if (named.isEmpty()) {
            return new Outcome(block, block, List.of(), 0, Reason.UNNAMED_SUBJECT, keep, unnamed);
        }
        Map<String, ResolvedSubject> byId = new LinkedHashMap<>();
        for (ResolvedSubject subject : named) {
            byId.putIfAbsent(subject.artifactId(), subject);
        }
        List<Anchor> anchors = new ArrayList<>();
        for (int i = 0; i < block.size(); i++) {
            RankedResult row = block.get(i);
            ResolvedSubject subject = byId.get(row.artifactId());
            if (subject != null) {
                anchors.add(new Anchor(row.artifactId(), subject.resolution(), i, pathOf(row)));
            }
        }
        if (anchors.isEmpty()) {
            return new Outcome(block, block, List.of(), 0, Reason.NO_ANCHOR_ROW, keep, unnamed);
        }
        int files = anchoredFileCount(anchors);
        if (files > ANCHOR_FILE_CAP) {
            return new Outcome(block, block, anchors, files, Reason.ANCHOR_CAP_EXCEEDED, keep, unnamed);
        }
        if (arrange(block, anchorIds(anchors), EVERY_ROW) == block) {
            return new Outcome(block, block, anchors, files, Reason.ALREADY_LEADING, keep, unnamed);
        }
        return arranged(block, anchors, files, keep, unnamed);
    }

    /**
     * The outcome of arranging {@code block} under {@code keep}: rows moved, or {@code no_served_change}
     * when the surviving rows come out in the order they went in.
     */
    private static Outcome arranged(List<RankedResult> block, List<Anchor> anchors, int files,
            Predicate<RankedResult> keep, int unnamed) {
        List<RankedResult> arranged = arrange(block, anchorIds(anchors), keep);
        if (arranged == block || survivors(arranged, keep).equals(survivors(block, keep))) {
            return new Outcome(block, block, anchors, files, Reason.NO_SERVED_CHANGE, keep, unnamed);
        }
        List<RankedResult> reRanked = new ArrayList<>(arranged.size());
        for (int i = 0; i < arranged.size(); i++) {
            reRanked.add(arranged.get(i).withRank(i + 1));
        }
        return new Outcome(List.copyOf(reRanked), block, anchors, files, null, keep, unnamed);
    }

    /**
     * Feature 481 (FR-001, FR-002): the arrangement. The leading row is the first row {@code keep} accepts.
     * Rows ahead of it stay where they are (the removal passes drop them). Behind it come the anchor rows
     * that followed it, in order, then every other row that followed it, in order. Returns {@code block}
     * itself when no row survives or when the id order would not change.
     */
    static List<RankedResult> arrange(List<RankedResult> block, Set<String> anchorIds,
            Predicate<RankedResult> keep) {
        int leading = -1;
        for (int i = 0; i < block.size(); i++) {
            if (keep.test(block.get(i))) {
                leading = i;
                break;
            }
        }
        if (leading < 0) {
            return block;
        }
        List<RankedResult> arranged = new ArrayList<>(block.size());
        arranged.addAll(block.subList(0, leading + 1));
        for (RankedResult row : block.subList(leading + 1, block.size())) {
            if (anchorIds.contains(row.artifactId())) {
                arranged.add(row);
            }
        }
        for (RankedResult row : block.subList(leading + 1, block.size())) {
            if (!anchorIds.contains(row.artifactId())) {
                arranged.add(row);
            }
        }
        return ids(arranged).equals(ids(block)) ? block : arranged;
    }

    private static Set<String> anchorIds(List<Anchor> anchors) {
        Set<String> anchorIds = new LinkedHashSet<>();
        for (Anchor anchor : anchors) {
            anchorIds.add(anchor.artifactId());
        }
        return anchorIds;
    }

    private static List<String> survivors(List<RankedResult> rows, Predicate<RankedResult> keep) {
        List<String> ids = new ArrayList<>(rows.size());
        for (RankedResult row : rows) {
            if (keep.test(row)) {
                ids.add(row.artifactId());
            }
        }
        return ids;
    }

    /**
     * FR-005: a file is the row's stored project-root-relative path — {@code location().path()} when the
     * row carries a structured location, else the legacy {@code sourceLocation} string — compared byte for
     * byte with no normalisation. A row with neither counts as its own file: the conservative reading, it
     * can only make the cap fire sooner.
     */
    static int anchoredFileCount(List<Anchor> anchors) {
        Set<String> paths = new LinkedHashSet<>();
        int pathless = 0;
        for (Anchor anchor : anchors) {
            if (anchor.path() == null) {
                pathless++;
            } else {
                paths.add(anchor.path());
            }
        }
        return paths.size() + pathless;
    }

    static String pathOf(RankedResult row) {
        if (row.location() != null && row.location().path() != null && !row.location().path().isBlank()) {
            return row.location().path();
        }
        if (row.sourceLocation() != null && !row.sourceLocation().isBlank()) {
            return row.sourceLocation();
        }
        return null;
    }

    /** Wire cost of one {@code promoted} entry: both string bodies, both rank digit strings, and the fixed framing. */
    static int movedWireCost(Moved moved) {
        return EnvelopeEchoBounds.wireBytes(moved.artifactId())
                + EnvelopeEchoBounds.wireBytes(moved.resolution().name())
                + Integer.toString(moved.fromRank()).length() + Integer.toString(moved.toRank()).length()
                + MOVED_FRAMING_BYTES;
    }

    private static List<String> ids(List<RankedResult> rows) {
        List<String> ids = new ArrayList<>(rows.size());
        for (RankedResult row : rows) {
            ids.add(row.artifactId());
        }
        return ids;
    }
}
