package io.effective.retrieval.core.api.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

public final class SearchCursorCodec {
    private static final String SEPARATOR = "\t";
    /**
     * The fingerprint token of an APPLIED subject-anchor promotion. Feature 481 named the ordering
     * ({@code subjectAnchor=below-leading}) so the 402 head-insertion cursors mismatch. Feature 483 anchors
     * only types the query names, and the read model appends {@code :<digest>} of the exact executed query
     * and the anchored ids ({@link #subjectAnchorDigest}), so every 481 applied cursor mismatches too.
     */
    static final String SUBJECT_ANCHOR_TOKEN = "subjectAnchor=named-below-leading";

    /** Feature 506 (FR-008): the doc-sink token, appended last; it names the ordering, not just the control. */
    static final String DOC_SINK_TOKEN = "docSink=below-code";
    /** Feature 508 (FR-005): present only when the BM25 tail added at least one row. */
    static final String BM25_TAIL_TOKEN = "bm25Tail=appended";

    private SearchCursorCodec() {
    }

    public static String encode(SearchCursor cursor) {
        String body = String.join(SEPARATOR,
                String.valueOf(cursor.version()),
                cursor.generationId(),
                cursor.parameterFingerprint(),
                String.valueOf(cursor.offset()));
        String payload = body + SEPARATOR + checksum(body);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    public static Optional<SearchCursor> decode(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return Optional.empty();
        }
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(encoded);
            String payload = new String(bytes, StandardCharsets.UTF_8);
            String[] parts = payload.split(SEPARATOR, -1);
            if (parts.length != 5) {
                return Optional.empty();
            }
            String body = String.join(SEPARATOR, parts[0], parts[1], parts[2], parts[3]);
            if (!checksum(body).equals(parts[4])) {
                return Optional.empty();
            }
            return Optional.of(new SearchCursor(
                    Integer.parseInt(parts[0]),
                    parts[1],
                    parts[2],
                    Integer.parseInt(parts[3])));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public static String fingerprint(String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
        return fingerprint(query, kindFilter, moduleFilter, controls, null);
    }

    /**
     * Feature 483 (FR-007, plan D3): the fingerprint with the applied subject anchor's digest. The digest
     * rides only with the anchor token, so it is ignored when {@code controls.subjectAnchor()} is false and
     * off and not-applied fingerprints are byte-identical to the four-argument overload's.
     */
    public static String fingerprint(String query, String kindFilter, String moduleFilter, RetrievalControls controls,
            String subjectAnchorDigest) {
        RetrievalControls effective = controls == null ? RetrievalControls.defaults() : controls;
        // Feature 091a (C2): the normalized structured filters are folded in so a cursor minted under
        // one filter-set replayed under a different filter-set trips CURSOR_PARAMETER_MISMATCH instead
        // of silently indexing an offset into a differently-filtered list. The component is
        // order-independent, so reordering the same set values does NOT change the fingerprint.
        //
        // Feature 131: the fingerprint covers ONLY the inputs that define the ordered candidate list the
        // cursor offset indexes into — query/kind/module, minScore, bm25MaxCandidates, and the structured
        // QueryFilters. The PAGE-WINDOW controls maxResults (page size) and maxResponseSize (per-call byte
        // budget) are intentionally EXCLUDED: they only bound the downstream slice of the unchanged ordered
        // list (RetrievalService applies subList(offset, offset+maxResults) then a byte-trim AFTER ranking),
        // so a client paginating with a different page size or response budget must still advance the cursor
        // rather than trip a false CURSOR_PARAMETER_MISMATCH and reset to page 1.
        //
        // Feature 133: includeFuzzyMatches IS result-set-defining (it decides whether BM25-only
        // low-support rows are suppressed or returned), so it is folded in alongside the other
        // candidate-list-defining inputs — a cursor minted under fuzzy/opt-in mode must NOT replay
        // under the default suppression mode (and vice versa); it trips CURSOR_PARAMETER_MISMATCH.
        //
        // Feature 280: graphExpand IS result-set-defining (it decides whether the GRAPH appendix is appended
        // to — and paginated through — the ordered list the cursor offset indexes into), so it is folded in.
        // BACKWARD-COMPAT RULE (FR-015/D9): the default-OFF value MUST serialize BYTE-IDENTICALLY to today's
        // omitting request, so NO legacy/OFF cursor changes. We therefore append a discriminator ONLY when
        // graphExpand=true: graphExpand=false reproduces the pre-feature byte stream exactly; only =true
        // adds the "\tgraphExpand" suffix and diverges. A cursor minted with the appendix ON must NOT replay
        // under the default OFF mode (and vice-versa) — it trips CURSOR_PARAMETER_MISMATCH.
        QueryFilters filters = effective.queryFilters() == null ? QueryFilters.empty() : effective.queryFilters();
        String payload = String.join(SEPARATOR,
                normalize(query),
                normalize(kindFilter),
                normalize(moduleFilter),
                Double.toString(effective.minScore()),
                Integer.toString(effective.bm25MaxCandidates()),
                filters.fingerprintComponent(),
                Boolean.toString(effective.includeFuzzyMatches()));
        if (effective.graphExpand()) {
            payload = payload + SEPARATOR + "graphExpand";
        }
        // Feature 293 (FR-015): implExpand folds in with the same backward-compat rule as graphExpand —
        // append a discriminator ONLY when implExpand=true so default-OFF serializes byte-identically.
        if (effective.implExpand()) {
            payload = payload + SEPARATOR + "implExpand";
        }
        // Feature 289 (FR-012): minConfidence and phaseFilter are result-set-defining (they remove rows
        // from the ordered list the cursor offset indexes into), so they are folded in AFTER the
        // graphExpand suffix. BACKWARD-COMPAT RULE (mirrors graphExpand): the default (minConfidence==null
        // AND phaseFilter empty) MUST serialize BYTE-IDENTICALLY to today's fingerprint — NO discriminator
        // appended — so no legacy cursor changes. A cursor minted under one minConfidence/phaseFilter set
        // replayed under a different one trips CURSOR_PARAMETER_MISMATCH.
        if (effective.minConfidence() != null) {
            payload = payload + SEPARATOR + "minConfidence=" + effective.minConfidence().name();
        }
        if (!effective.phaseFilter().isEmpty()) {
            payload = payload + SEPARATOR + "phaseFilter=" + sortedPhaseNames(effective.phaseFilter());
        }
        // Feature 299 (FR-002/FR-002a/D4): subjectSeed folds in with the same backward-compat rule as
        // graphExpand — append a discriminator ONLY when subjectSeed=true so the default-OFF value
        // serializes byte-identically. The caller (RetrievalService) passes a POST-RESOLUTION effective
        // control: when the control is on yet no subject actually seeded (no distinctive subject, or
        // expansion disabled), it passes withSubjectSeed(false) so the cursor equals the control-off
        // cursor (no-effect suppression). Resolution is deterministic on a fixed snapshot, so page N and
        // N+1 compute the same effective state (no false CURSOR_PARAMETER_MISMATCH).
        if (effective.subjectSeed()) {
            payload = payload + SEPARATOR + "subjectSeed";
        }
        // Feature 309 (FR-015): memberSeed follows the SAME no-effect-suppression rule. Member seeding
        // changes result composition, so a cursor minted with it on must not be replayed against a page
        // computed without it; but a request where it had NO effect must mint the control-off cursor, or
        // every inert request would page differently for no reason. The caller passes a POST-EXPANSION
        // effective control (withMemberSeed(false) unless >= 1 member-derived row survived every filter).
        if (effective.memberSeed()) {
            payload = payload + SEPARATOR + "memberSeed";
        }
        // Feature 402 (FR-011/FR-012): subjectAnchor follows the SAME no-effect-suppression rule. Promotion
        // reorders the lexical block a cursor offset indexes into, so a cursor minted with it applied must
        // not replay against a page computed without it; but a request where it changed NOTHING in the
        // served order (not applied — any of the six closed reasons) must mint the control-off cursor. The
        // caller passes a POST-FILTER effective control: withSubjectAnchor(false) unless the post-filter
        // non-appendix id sequence differs from the un-promoted one. The decision is a function of the full
        // ordered list, never of the page, so page N and N+1 compute the same token.
        //
        // Feature 481 (FR-009): the token names the ORDERING, not just the control. Builds before 481 put
        // the anchor rows at the head and minted the bare token `subjectAnchor`; this build puts them below
        // the leading row. An earlier applied cursor replayed here would index an order nobody serves any
        // more (some rows twice, others never), so its fingerprint must not match: it takes the ordinary
        // CURSOR_PARAMETER_MISMATCH restart. Off and not-applied payloads carry no token and are unchanged.
        //
        // Feature 483 (FR-007): the query above is lower-cased, but which types the query names is decided
        // case-sensitively, and case also moves the lexical block (identifier splitting, the probe, the
        // resolver's shape gate). So two applied case twins would share a fingerprint and page each other's
        // order. The digest of the EXACT executed query and the anchored ids separates them.
        if (effective.subjectAnchor()) {
            payload = payload + SEPARATOR + SUBJECT_ANCHOR_TOKEN
                    + (subjectAnchorDigest == null ? "" : ":" + subjectAnchorDigest);
        }
        // Feature 310 (FR-007): the GRAPH appendix PLACEMENT folds in under the same no-effect rule.
        // Placement reorders the list a cursor offset indexes into, so replaying an offset minted
        // under one ordering against a page computed under another silently duplicates some rows and
        // skips others — with no diagnostic, because the offset itself stays valid. That is strictly
        // worse than a CURSOR_PARAMETER_MISMATCH, which is why this discriminator exists.
        //
        // The caller passes a POST-PLACEMENT effective control: `appendixPlacement` is null unless the
        // served order actually diverged from what the default strategy would have produced, so every
        // no-effect request (expansion off, snapshot stale, empty appendix, or |L| <= effectiveOffset)
        // mints the control-off cursor byte-identically. Null ⇒ no discriminator ⇒ pre-310 payload.
        //
        // The token carries the effective OFFSET and BUDGET, not just the strategy name, because those
        // are functions of maxResults — and maxResults is deliberately EXCLUDED from this fingerprint
        // (a client may legitimately change page size mid-pagination). Without them, paging at a
        // different maxResults would silently change the ordered list while the fingerprint agreed.
        if (effective.appendixPlacement() != null && !effective.appendixPlacement().isBlank()) {
            payload = payload + SEPARATOR + "appendixPlacement=" + effective.appendixPlacement();
        }
        // Feature 311 (FR-019): the TIE-BREAK folds in under the same no-effect rule, and for the
        // same reason as placement one stage later — two rules over one candidate set produce two
        // different ordered lists, so replaying an offset minted under one against a page computed
        // under the other duplicates some rows and skips others, silently, because the offset stays
        // arithmetically valid.
        //
        // The caller passes a POST-EXPANSION effective control carrying the RESOLVED rule name, not
        // the requested one. That distinction is load-bearing: under FR-011 an unrecognised name runs
        // as the default, so fingerprinting the request would mint a different cursor for two pages
        // that were ordered identically — and, worse, the same cursor for two that were not.
        // `tieBreak` is null unless the rule could have influenced the served order (expansion off,
        // unusable snapshot, or an empty appendix all leave it null), so every no-effect request mints
        // the pre-311 payload byte-identically.
        if (effective.tieBreak() != null && !effective.tieBreak().isBlank()) {
            payload = payload + SEPARATOR + "tieBreak=" + effective.tieBreak();
        }
        // Feature 364 (FR-008): the appendix WINDOW folds in under the same no-effect rule, and for a
        // reason the other two do not have. Placement and tie-break change the ORDER a cursor offset
        // indexes into; the window changes how many rows each page CONSUMES. Replaying an offset
        // minted under `additive` against a page cut by `reserved` (or the reverse) advances by a
        // different stride, so the client silently re-reads some rows and never sees others while the
        // offset stays arithmetically valid — the same failure mode, reached by a different route.
        //
        // The caller passes a POST-CUT effective control: `appendixWindow` is null unless the window
        // actually extended the page — i.e. unless the additive extension was non-empty. That
        // suppression is what lets FR-008 and FR-009 hold together at all: FR-009 requires a no-effect
        // request to mint the pre-feature token byte-identically, so a window that changed nothing
        // must not appear here. It also means the cross-posture rejection is meaningful exactly where
        // the tokens differ, and vacuous (correctly) where both postures served the same page.
        if (effective.appendixWindow() != null && !effective.appendixWindow().isBlank()) {
            payload = payload + SEPARATOR + "appendixWindow=" + effective.appendixWindow();
        }
        // Feature 343 (PG-2): the two calls-facet widens are RESULT-SET-DEFINING whenever the GRAPH
        // appendix exists — they decide which reverse `calls` hops enter the appendix the cursor offset
        // indexes into. Omitting them here is not a cosmetic gap: page 1 could be served under the
        // default filters and page 2 under the widened posture (or vice versa) with the offset staying
        // arithmetically valid, so the client silently gets a page composed from a different ordered list
        // and NOTHING fails. That is strictly worse than a CURSOR_PARAMETER_MISMATCH, which is what these
        // discriminators produce instead.
        //
        // BACKWARD-COMPAT RULE (the same one graphExpand/implExpand/subjectSeed follow): the default-OFF
        // value MUST serialize BYTE-IDENTICALLY to today's payload, so a discriminator is appended ONLY
        // when the widen is true. No legacy cursor changes.
        if (effective.includeMentions()) {
            payload = payload + SEPARATOR + "includeMentions";
        }
        if (effective.includeMay()) {
            payload = payload + SEPARATOR + "includeMay";
        }
        // Feature 371 (ROADMAP #192): tier-driven expansion is RESULT-SET-DEFINING for the same reason
        // graphExpand is — it decides which link types the appendix walk follows, so two pages served
        // under different values index into different ordered lists.
        //
        // Same BACKWARD-COMPAT RULE as every discriminator above it, and it is the ONLY place this
        // feature can break byte-identity: there is no appliedControls echo block anywhere in the
        // response envelope, so a new control reaches the wire through this fingerprint and nowhere
        // else. Appended ONLY when true, so every legacy cursor is unchanged.
        if (effective.semanticGroupExpand()) {
            payload = payload + SEPARATOR + "semanticGroupExpand";
        }
        // Feature 506 (FR-008): the doc sink reorders the list a cursor offset indexes into, so an applied
        // sink must not replay against a page computed without it. The read model passes docSink=true only
        // when the sink moved a row; off and not-applied payloads carry no token and are unchanged. Appended
        // last, after every earlier discriminator, as 310/311/343/364/371 appended theirs.
        if (effective.docSink()) {
            payload = payload + SEPARATOR + DOC_SINK_TOKEN;
        }
        // Feature 508 (FR-005): an applied BM25 tail lengthens the list a cursor offset indexes into, so it
        // must not replay against a page computed without it. The read model passes bm25Tail=true only when
        // the tail added a row; off and not-applied payloads are unchanged. Appended after docSink's token.
        if (effective.bm25Tail()) {
            payload = payload + SEPARATOR + BM25_TAIL_TOKEN;
        }
        // Feature 407 (FR-007): groupBy is deliberately ABSENT. It is an output projection — the same
        // rows in the same rank order, nested by file — so it does not define the ordered candidate
        // list, and a cursor minted on a flat page must resume the same list on a grouped one.
        return sha256Hex(payload);
    }

    /**
     * Feature 483 (FR-007, plan D3): the first 16 hex characters of the SHA-256 of the executed query
     * exactly as given (case and white space kept), a blank line, and the anchored artifact ids sorted and
     * joined with line feeds. Order-independent in the ids, so page N and page N+1 agree.
     */
    public static String subjectAnchorDigest(String executedQuery, java.util.Collection<String> anchoredIds) {
        java.util.List<String> sorted = new java.util.ArrayList<>(anchoredIds == null ? java.util.List.of()
                : anchoredIds);
        java.util.Collections.sort(sorted);
        return sha256Hex((executedQuery == null ? "" : executedQuery) + "\n\n" + String.join("\n", sorted))
                .substring(0, 16);
    }

    /**
     * Feature 289 (FR-012): a deterministic, order-independent join of MatchPhase names — a
     * {@code phaseFilter} set reordered (e.g. {BM25,GRAPH} vs {GRAPH,BM25}) MUST fold to the SAME
     * fingerprint component.
     */
    private static String sortedPhaseNames(java.util.Set<MatchPhase> phaseFilter) {
        return phaseFilter.stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(","));
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase();
    }

    private static String checksum(String body) {
        return sha256Hex("search-cursor-v1" + SEPARATOR + body).substring(0, 16);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
