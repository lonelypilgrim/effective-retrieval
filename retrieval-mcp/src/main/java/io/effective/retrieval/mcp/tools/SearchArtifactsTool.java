package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.GroupBy;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.QueryGrounding;
import io.effective.retrieval.core.api.model.QueryReduction;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.SearchPageDefault;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public class SearchArtifactsTool {
    private final McpRetrievalFacade facade;
    // Feature 407 (FR-007): there are deliberately NO "last parsed" render fields here any more. The
    // volatile lastDetailLevel / lastIncludeRankExplanation stashes let call A render with call B's
    // controls whenever B's handle ran between A's handle and A's render. The registering code now
    // parses RenderControls per call and hands it to the JSON adapter by closure
    // (SearchArtifactsRegistration).

    public SearchArtifactsTool() {
        this.facade = null;
    }

    public SearchArtifactsTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "search_artifacts";
    }

    /**
     * Feature 177 (FR-001/data-model §2): one discriminating sentence. Feature 389: the single source
     * of the served description — the {@code tools/list} sentence and the {@code get_tool_docs} manual
     * both read it, so neither can drift from the other (D3). Feature 392: the ceiling clause; the
     * 220-character description gate forced the paging clause shorter ("continue with pageInfo.cursor")
     * and keeps the diagnostic code on the schema's {@code query} description rather than here.
     * Feature 446 (SCH-11): "repeat the call" because {@code tools/list} strips property descriptions, so
     * this is the only always-served carrier of the replay rule ({@code continuation.followupQuery} omits controls).
     */
    public static final String MANUAL =
            "Find typed code artifacts (classes, methods, beans, tables, endpoints) by name or kind, "
                    + "ranked with evidence; pages default to " + SearchPageDefault.ROWS
                    + " rows (repeat the call with pageInfo.cursor); queries over "
                    + QueryGuardBounds.CEILING + " code points are refused.";

    /** Amendment A1: the read model's name arm emitted the {@code search.no_exact_match} pointer. */
    public static boolean carriesNameArmPointer(AgentNavigationResponse<?> response) {
        return response.refinementHints() != null && response.refinementHints().stream()
                .anyMatch(h -> io.effective.retrieval.core.api.model.SearchDiagnosticCodes.NO_EXACT_MATCH
                        .equals(h.reason()));
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("search_artifacts",
                MANUAL,
                "mcp/tools/search_artifacts.schema.json", "mcp/tools/search_artifacts.schema.json",
                65536, "FAST", List.of(), List.of("artifact-search", "mcp-bounded-response"),
                "SUPPORTED", "");
    }

    /** Standalone live status. Use {@link #handlePage} for a search with its original status. */
    public io.effective.retrieval.core.api.model.RetrievalStatus servedStatus() {
        if (facade == null) {
            throw new IllegalStateException("SearchArtifactsTool requires a retrieval facade");
        }
        return facade.servedStatus();
    }

    public AgentNavigationResponse<RankedResult> handle(Map<String, Object> input) {
        return handlePage(input).result();
    }

    public McpRetrievalFacade.ServedSearch<AgentNavigationResponse<RankedResult>> handlePage(
            Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("SearchArtifactsTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        RetrievalControls defaults = RetrievalControls.defaults();
        // Feature 179 (US5 / FR-038): when no detailLevel arg is supplied resolve to STANDARD (the single
        // compact default, byte-identical to the legacy CONCISE effective default). Explicit
        // 'summary'/'standard'/'full' parse and override via DetailLevel.parse; an unknown non-blank VALUE
        // is rejected (no silent fall-back). 'projection'/'projection_mode' are no longer accepted.
        // Feature 176 (FR-013): canonical camelCase only; snake_case + single-string aliases removed.
        // Feature 407: the three render-time controls are parsed by the ONE RenderControls.of, so an
        // unknown detailLevel or groupBy is rejected here on every responseFormat, before the search.
        // includeRankExplanation still never flows into RetrievalControls; groupBy does (FR-001) so the
        // record a surface hands the service carries the control it was asked for (401 parity), but
        // nothing below the renderer reads it.
        RenderControls render = RenderControls.of(values);
        DetailLevel detailLevel = render.detailLevel();
        // (C3): an unrecognized raw testScope value falls back to ANY but raises search.invalid_test_scope.
        String rawTestScope = string(values, "testScope", null);
        boolean invalidTestScope = TestScope.isInvalid(rawTestScope);
        QueryFilters filters = new QueryFilters(
                stringSet(values, "kindFilter"),
                stringSet(values, "producerFilter"),
                stringSet(values, "requiredTokens"),
                stringSet(values, "prohibitedTokens"),
                TestScope.parse(rawTestScope),
                stringSet(values, "pathFilter"));
        // Feature 289 (FR-013): minConfidence is a case-insensitive Confidence enum name. An unrecognized
        // non-blank value falls back to null (no floor, recall-safe) AND raises invalidMinConfidence —
        // mirroring the invalid_test_scope fall-back-not-fail precedent. Absent/blank ⇒ null, no flag.
        String rawMinConfidence = string(values, "minConfidence", null);
        Confidence minConfidence = null;
        boolean invalidMinConfidence = false;
        if (rawMinConfidence != null) {
            try {
                minConfidence = Confidence.valueOf(rawMinConfidence.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                invalidMinConfidence = true;
            }
        }
        // Feature 289 (FR-014): phaseFilter is a JSON array or single string of MatchPhase names,
        // case-insensitive. Unrecognized tokens are DROPPED (recognized tokens still apply — "drop bad,
        // apply good") and raise invalidPhase ONCE regardless of how many tokens were unknown.
        Set<MatchPhase> phaseFilter = new LinkedHashSet<>();
        boolean invalidPhase = false;
        for (String rawPhase : stringSet(values, "phaseFilter")) {
            try {
                phaseFilter.add(MatchPhase.valueOf(rawPhase.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ex) {
                invalidPhase = true;
            }
        }
        RetrievalControls controls = new RetrievalControls(
                decimal(values, "minScore", defaults.minScore()),
                // Feature 389: the SEARCH-SURFACE page default, not the shared record default (C1/C4).
                integer(values, "maxResults", SearchPageDefault.ROWS),
                integer(values, "maxResponseSize", defaults.maxResponseSize()),
                defaults.maxHops(),
                integer(values, "maxDepth", defaults.maxDepth()),
                defaults.bm25MaxCandidates(),
                defaults.includeLowConfidence(),
                Set.of(),
                Set.of(),
                detailLevel,
                filters)
                // Feature 133: opt into BM25/fuzzy fallback (default false ⇒ negative-control suppression on).
                .withIncludeFuzzyMatches(bool(values, "includeFuzzyMatches", false))
                // Feature 280: the graph-aware retrieval appendix. Feature 314 (ROADMAP #105) made it
                // the shipped default ⇒ ON; an explicit false opts out. This comment still said
                // "default false ⇒ OFF, byte-identical" one feature after that stopped being true.
                .withGraphExpand(bool(values, "graphExpand", true))
                // Feature 293: opt into the inheritance-hop appendix (default false ⇒ OFF, byte-identical).
                .withImplExpand(bool(values, "implExpand", false))
                // Feature 295: opt into the BM25 recall floor (default false ⇒ OFF, byte-identical).
                .withRecallFloor(bool(values, "recallFloor", false))
                // Feature 296: message-bundle demoter (default true ⇒ ON; explicit false opts out).
                .withRoleDemote(bool(values, "roleDemote", true))
                .withCollapseMembers(bool(values, "collapseMembers", false))
                // Feature 319 (ROADMAP #85): subject-seeded graph expansion, default TRUE ⇒ ON;
                // explicit false opts out. It restores the subjectSeed-OFF ranking under today's
                // graphExpand-ON posture — NOT a full pre-299 stack, which would also need
                // graphExpand off.
                .withSubjectSeed(bool(values, "subjectSeed", true))
                // Feature 309: opt into member-aware subject seeding (default false ⇒ OFF, byte-identical).
                .withMemberSeed(bool(values, "memberSeed", false))
                // Feature 402 (ROADMAP #323): subject-anchor promotion. Feature 483 Stage 2 (482 FR-008,
                // computed verdict GO (N)) flips the SERVED default here: absent ⇒ ON, explicit false
                // restores the pre-flip response byte for byte. The record default stays false, so this
                // fallback and the CLI's diverge from it on purpose (ControlDefaultDivergences, "483").
                .withSubjectAnchor(bool(values, "subjectAnchor", true))
                // Feature 506 (FR-001): the opt-in doc sink; false at every defaulting layer.
                .withDocSink(bool(values, "docSink", false))
                .withBm25Tail(bool(values, "bm25Tail", false))
                // Feature 310: the GRAPH appendix placement strategy by name. No validation here —
                // an unrecognised name resolves to the default at request time (FR-018), so a typo
                // degrades the ordering instead of failing an otherwise valid retrieval, and the
                // response reports the strategy that actually ran.
                .withAppendixPlacement(string(values, "appendixPlacement", null))
                // Feature 311 (FR-018): the tie-break rule governing both bounded selections in
                // graph expansion. Unrecognised names resolve to the default at request time
                // (FR-011) and the response reports which rule actually ran, so no validation here.
                .withTieBreak(string(values, "tieBreak", null))
                // Feature 364 (ROADMAP #90) | 365 (ROADMAP #243): additive (default) | reserved.
                // Unknown resolves to the shipped default and the response names what ran. The parse
                // default stays the literal null, never AppendixWindows.DEFAULT_NAME: a default read
                // here would be a SECOND default, free to drift from the served one the way
                // graphExpand's Java default and served default did.
                .withAppendixWindow(string(values, "appendixWindow", null))
                // Feature 289: the confidence-band floor and MatchPhase exclude set (default null/empty ⇒
                // byte-identical, FR-017).
                .withMinConfidence(minConfidence)
                .withPhaseFilter(phaseFilter)
                // Feature 343 (FR-005/FR-006): the two calls-facet widens on the expansion appendix's
                // reverse `calls` hops. Default false on BOTH — filters on, widens off — and the same
                // literal default is declared in search_artifacts.schema.json, so the served default and
                // the parse default cannot drift the way graphExpand's did.
                .withIncludeMentions(bool(values, "includeMentions", false))
                .withIncludeMay(bool(values, "includeMay", false))
                // Feature 384 (FR-007): the parse default is the literal null, never the string
                // "auto". A default read here would be a SECOND default, free to drift from the
                // served one the way graphExpand's did; QueryGuardBounds.resolveMode is the single
                // resolution point, and it treats null and every unrecognised value as `auto`.
                .withQueryMode(string(values, "queryMode", null))
                .withGroupBy(render.groupBy());
        return facade.searchPage(string(values, "query"),
                null,
                string(values, "moduleFilter", null),
                controls, string(values, "cursor"), invalidTestScope, invalidMinConfidence, invalidPhase);
    }

    /**
     * Feature 091a (I1): parses a multi-value filter that may arrive as a JSON array, a single string,
     * or under a single-string ALIAS key. The primary key WINS over the alias when both are present
     * (e.g. kindFilter beats kind). A single string becomes a one-element set; blanks/dupes are dropped
     * by the QueryFilters compact constructor.
     */
    // Feature 176 (FR-013): canonical key only — the single-string snake/short aliases (kind/producer/path)
    // are removed; the canonical *Filter key still accepts either an array OR a single string.
    private static Set<String> stringSet(Map<String, Object> values, String primaryKey) {
        Object source = values.get(primaryKey);
        if (source == null) {
            return Set.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (source instanceof Iterable<?> iterable) {
            for (Object element : iterable) {
                if (element != null) {
                    String value = String.valueOf(element).trim();
                    if (!value.isEmpty()) {
                        result.add(value);
                    }
                }
            }
        } else {
            String value = String.valueOf(source).trim();
            if (!value.isEmpty()) {
                result.add(value);
            }
        }
        return result;
    }

    /**
     * Feature 083: the ONE shared search payload builder used by BOTH the MCP transport (JSON mode) and
     * the CLI JSON path, so the two surfaces are byte-identical (parity). For any non-FULL detail level
     * ({@code STANDARD}/{@code SUMMARY}) each result entry OMITS the {@code explanation}/{@code matchedFields}/
     * {@code matchedTokens} keys (key-absence, not empty values — I3) while retaining every load-bearing field
     * (id/artifactId/name/qualifiedName/rank/score/matchPhase/sourceLocation/evidenceAvailable/confidence) and the
     * response-level pageInfo/diagnostics/followupHandles/responseConfidence/continuation/refinementHints.
     * The ordered set, ranks, scores, and pageInfo counts are IDENTICAL to FULL (FR-006). STANDARD is the
     * single default and is byte-identical to the legacy CONCISE default.
     */
    public static Map<String, Object> toPayload(AgentNavigationResponse<RankedResult> response,
                                                DetailLevel detailLevel) {
        return toPayload(response, new RenderControls(detailLevel, false, GroupBy.NONE));
    }

    /**
     * Feature 093: opt-in {@code rankExplanation} overload. When {@code includeRankExplanation} is
     * {@code true}, each result row carries a single NESTED {@code rankExplanation} object —
     * {matchTier, exactIdMatch, score, confidence, matchedFields, matchedTokens, rationale} — plus,
     * on BM25-tier rows only, a {@code bm25FalsePositiveRisk} flag derived from
     * {@code response.diagnostics()} (the single source of truth, FR-002/FR-009). The object is
     * assembled purely from EXISTING deterministic {@link RankedResult} fields; v1 adds NO new
     * scoring and surfaces NO raw BM25 float (FR-001/FR-005/FR-006).
     *
     * <p>When {@code includeRankExplanation} is {@code false} the {@code rankExplanation} key is
     * ABSENT and the serialized payload (bytes + key order) is identical to the pre-093 output
     * (FR-003/FR-008). The key is appended AFTER the existing per-row keys so the order-preserving
     * {@link LinkedHashMap} keeps the default contract byte-stable; the nested object hoists
     * ATOMICALLY under {@link io.effective.retrieval.core.runtime.output.ArrayDefaultsHoister}
     * on ≥8-row homogeneous pages (FR-010).
     */
    public static Map<String, Object> toPayload(AgentNavigationResponse<RankedResult> response,
                                                DetailLevel detailLevel,
                                                boolean includeRankExplanation) {
        return toPayload(response, new RenderControls(detailLevel, includeRankExplanation, GroupBy.NONE));
    }

    /**
     * Feature 407: the ONE search payload builder; the two overloads above delegate here. MCP builds
     * {@code render} per call from the raw input (never from a field shared across calls) and the CLI
     * builds it inline from its flags.
     */
    public static Map<String, Object> toPayload(AgentNavigationResponse<RankedResult> response,
                                                RenderControls render) {
        DetailLevel detailLevel = render.detailLevel();
        boolean includeRankExplanation = render.includeRankExplanation();
        // Any non-FULL level (STANDARD default or SUMMARY) drops the presentation-only fields — this is
        // byte-identical to the legacy CONCISE trim and preserves the effective default's served bytes.
        boolean concise = detailLevel != DetailLevel.FULL;
        // FR-002/FR-009: the per-row BM25 advisory flag is the page-level advisory, never recomputed.
        boolean bm25FalsePositiveRisk =
                response.diagnostics().contains("retrieval.bm25_false_positive_risk");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generationId", response.generationId());

        List<Map<String, Object>> data = new ArrayList<>();
        for (RankedResult r : response.data()) {
            // 130 US1 (T021): the compact identity is built by the ONE shared ArtifactRefFactory —
            // it drops artifactId (==id) and the sourceLocation string (==location.path), applies
            // Rule 2a (qualifiedName omitted when == id-suffix; retained for spring.bean/db.table/
            // liquibase), omits a DEFAULTED module, and emits the structured location object. The
            // search-specific ranking fields are appended. Constants are left for the serializer
            // (Rule 3, feature 407): a key shared by all but floor(N/10) rows of a >= 8-row page goes to
            // dataDefaults (dissenting rows keep their own value), and location.coordinateSource /
            // location.rangePrecision go to dataDefaults.location; id, name, qualifiedName and the rest
            // of location are never hoisted.
            Map<String, Object> e = ArtifactRefFactory.compactRef(r);
            e.put("matchPhase", r.matchPhase().name());
            e.put("rank", r.rank());
            e.put("score", r.score());
            e.put("evidenceAvailable", r.evidenceAvailable());
            // Feature 146: relationship evidence for a CONTENT match on a structured entity. Keys are
            // emitted ONLY when present (key-absence when null — never null/empty). A homogeneous page
            // hoists them into dataDefaults via ArrayDefaultsHoister; rank stays per-result.
            if (r.contentMatch() != null) {
                e.put("contentMatchRole", r.contentMatch().role().name());
                e.put("matchedTable", r.contentMatch().matchedTable());
                if (r.contentMatch().sourceStatus() != ContentSourceStatus.UNSPECIFIED) {
                    e.put("contentSourceStatus", r.contentMatch().sourceStatus().name());
                }
            }
            if (!concise) {
                // FULL: the presentation-only fields are present; CONCISE OMITS these keys entirely.
                e.put("matchedFields", r.matchedFields());
                e.put("explanation", r.explanation());
                e.put("matchedTokens", r.matchedTokens());
            }
            // 093 (FR-001/FR-010): the opt-in NESTED trust-calibration object, appended LAST so the
            // default-off key order is byte-stable. Assembled from existing deterministic fields; no
            // new scoring, no raw float. bm25FalsePositiveRisk is emitted ONLY on BM25-tier rows
            // (key-absent on EXACT/PROBE/CONTENT/GRAPH — matching the page advisory's BM25 subset).
            if (includeRankExplanation) {
                Map<String, Object> explanation = new LinkedHashMap<>();
                explanation.put("matchTier", r.matchPhase().name());
                explanation.put("exactIdMatch", r.matchPhase() == MatchPhase.EXACT);
                explanation.put("score", r.score());
                explanation.put("confidence", r.confidence().name());
                explanation.put("matchedFields", r.matchedFields());
                explanation.put("matchedTokens", r.matchedTokens());
                explanation.put("rationale", r.explanation());
                if (r.matchPhase() == MatchPhase.BM25) {
                    explanation.put("bm25FalsePositiveRisk", bm25FalsePositiveRisk);
                }
                e.put("rankExplanation", explanation);
            }
            // Feature 297: nested member child rows when collapseMembers rolled members under a type.
            if (!r.members().isEmpty()) {
                List<Map<String, Object>> memberRows = new ArrayList<>();
                for (RankedResult child : r.members()) {
                    memberRows.add(ArtifactRefFactory.compactRef(child));
                }
                e.put("members", memberRows);
            }
            if (r.omittedMemberCount() > 0) {
                e.put("omittedMemberCount", r.omittedMemberCount());
                Map<String, Object> followup = new LinkedHashMap<>();
                followup.put("kind", "describe_artifact_structure");
                followup.put("params", Map.of("artifactId", r.artifactId()));
                e.put("memberFollowupHandle", followup);
            }
            // Feature 299 (FR-010): machine-readable subject-seed provenance — emitted ONLY on rows
            // injected by subject seeding (key-absent when null ⇒ default-off / non-seed byte-identity).
            if (r.seedSubjectId() != null) {
                e.put("seedSubjectId", r.seedSubjectId());
            }
            data.add(e);
        }
        if (render.groupBy() == GroupBy.FILE) {
            // Feature 407 (FR-003..FR-007): the same rows, one object per source file, written where
            // data sat; every other key below is built exactly as for the flat page.
            GroupedSearchPage.Projection grouped = GroupedSearchPage.project(data);
            payload.put("files", grouped.files());
            payload.put("artifactDefaults", grouped.artifactDefaults());
        } else {
            payload.put("data", data);
        }

        payload.put("summary", response.summary());
        // FR-019 (Rule 2b): omit followupHandles when it is exactly the result ids (derivable from
        // data). Domain-level, order-sensitive List.equals (critique C3/I1) — a reordered/subset/extra
        // list is kept. Emitting an empty list lets Rule 1 omit it (absent ≡ empty); reconstruction:
        // absent followupHandles ⇒ [data[].id].
        List<String> dataIds = response.data().stream().map(RankedResult::artifactId).toList();
        boolean handlesDerivable = response.followupHandles().equals(dataIds);
        payload.put("followupHandles", handlesDerivable ? List.of() : response.followupHandles());
        payload.put("truncated", response.truncated());
        payload.put("diagnostics", response.diagnostics());

        // 130 (review C2): emit the confidence band NAMES (strings), consistent with every other
        // tool's payload (ImpactTool/ExplainFlowTool/GetArtifactTool/ArtifactRefFactory) — avoids an
        // enum-vs-String asymmetry in the hoister's value-equality. Byte-identical to the prior output.
        Map<String, Object> confidence = new LinkedHashMap<>();
        confidence.put("highest", response.responseConfidence().highest() == null
                ? null : response.responseConfidence().highest().name());
        confidence.put("lowest", response.responseConfidence().lowest() == null
                ? null : response.responseConfidence().lowest().name());
        confidence.put("countsByBand", response.responseConfidence().countsByBand());
        // Feature 516 (FR-003): the rows a marked page's confidence left out (its GRAPH rows). The count is the
        // difference between the rows and what the confidence counts, so it is absent wherever the confidence
        // covers every row, and the marker is not read a second time.
        int excludedGraphRows = ResponseConfidenceCalculator.uncountedRows(response.data(),
                response.responseConfidence());
        if (excludedGraphRows >= 1) {
            confidence.put("excludedGraphRows", excludedGraphRows);
        }
        payload.put("responseConfidence", confidence);

        // FR-020 (Rule 2c): pageInfo.cursor is the ONE canonical cursor. A duplicate cursor elsewhere
        // is omitted only when it equals the canonical one, and only when the canonical exists
        // (critique C1: pageInfo can be null on degenerate paths — then keep every cursor verbatim).
        PageInfo info = response.pageInfo();
        String canonicalCursor = info == null ? null : info.cursor();

        if (response.continuation() != null) {
            Map<String, Object> cont = new LinkedHashMap<>();
            if (!isDuplicateCursor(response.continuation().cursor(), canonicalCursor)) {
                cont.put("cursor", response.continuation().cursor());
            }
            cont.put("offset", response.continuation().offset());
            cont.put("followupQuery", response.continuation().followupQuery());
            cont.put("narrowingHints", response.continuation().narrowingHints());
            cont.put("hasMore", response.continuation().hasMore());
            cont.put("diagnostics", response.continuation().diagnostics());
            // Feature 386 (FR-005): characters of echoed query text removed from followupQuery.
            // Put UNCONDITIONALLY and left null when nothing was clipped -- ResponseJson.compact()
            // strips null, so an unclipped response serializes exactly as it did before this feature.
            // A conditional put would work too; this way the key's position is fixed rather than
            // depending on whether the branch ran.
            cont.put("omittedQueryCharacters", response.continuation().omittedQueryCharacters());
            payload.put("continuation", cont);
        } else {
            payload.put("continuation", null);
        }

        List<Map<String, Object>> hints = new ArrayList<>();
        for (RefinementHint hint : response.refinementHints()) {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("reason", hint.reason());
            // FR-020 (critique C2/I3): drop ONLY a cursor key that duplicates the canonical cursor;
            // keep the hint (reason/expectedEffect are load-bearing). A multi-key patch keeps its
            // other keys; an emptied patch is dropped by Rule 1.
            Map<String, Object> patch = new LinkedHashMap<>(hint.suggestedPatch());
            if (patch.get("cursor") instanceof String pc && isDuplicateCursor(pc, canonicalCursor)) {
                patch.remove("cursor");
            }
            h.put("suggestedPatch", patch);
            h.put("expectedEffect", hint.expectedEffect());
            hints.add(h);
        }
        payload.put("refinementHints", hints);

        // I1: pageInfo.byteEstimate is the SINGLE byte number on the search payload (no responseSizeBytes).
        payload.put("pageInfo", info == null ? null : PageInfoPayload.of(info));
        // Feature 351 (FR-016): the tokenization mode of the index that SERVED this response. The
        // value is stamped onto the envelope on the shared service path, so this surface and the CLI
        // read the SAME field rather than each deriving one.
        payload.put("tokenizationMode", response.tokenizationMode());
        // Feature 369 (FR-018, branch D1): APPENDED LAST and SKIPPED ENTIRELY when the signal is
        // silent. `LinkedHashMap` records a key whether or not its value is null, so an
        // unconditional put would break byte-identity on every non-fire -- which, on the population
        // this shipped against, is every measured query. The gate is the FR-005 fire predicate
        // ALONE, already evaluated on the shared read-model path: it may not additionally depend on
        // the page having rows or on `diagnostics` being non-empty, or the signal would inherit the
        // very C-A bound this feature exists to price.
        if (response.queryGrounding() != null) {
            QueryGrounding grounding = response.queryGrounding();
            Map<String, Object> groundingPayload = new LinkedHashMap<>();
            groundingPayload.put("generationId", grounding.generationId());
            groundingPayload.put("checkedTokens", grounding.checkedTokens());
            groundingPayload.put("statement", grounding.statement());
            payload.put("queryGrounding", groundingPayload);
            // Feature 507 (FR-001/FR-002): the cross-tool absence marker. Same `if`, same predicate result as
            // queryGrounding, so the two keys cannot disagree; resolve_symbol puts the same key on NONE.
            payload.put("noExactMatch", true);
        } else if (carriesNameArmPointer(response)) {
            // Amendment A1 (FR-001b/FR-002): the name arm fired (it always emits its pointer), so the key stands
            // where queryGrounding would. Read from the response, before any truncation sheds hints.
            payload.put("noExactMatch", true);
        }
        // Feature 384 (FR-008): APPENDED LAST and SKIPPED ENTIRELY when the guard did nothing —
        // below the threshold, under `verbatim`, on a blank query, on an artifact-id fast path.
        // Same trap as 369's: LinkedHashMap records a key whether or not its value is null, so an
        // unconditional put would break byte-identity on every unguarded response, which is the
        // majority of them and the whole of SC-002.
        if (response.queryReduction() != null) {
            QueryReduction reduction = response.queryReduction();
            Map<String, Object> reductionPayload = new LinkedHashMap<>();
            reductionPayload.put("mode", reduction.mode());
            reductionPayload.put("reason", reduction.reason());
            reductionPayload.put("executedQuery", reduction.executedQuery());
            reductionPayload.put("originalLength", reduction.originalLength());
            reductionPayload.put("extractedTermCount", reduction.extractedTermCount());
            payload.put("queryReduction", reductionPayload);
        }
        // Feature 385 (FR-004): the applied bounds, APPENDED LAST and written only when a bound
        // actually fired, on the same terms as queryReduction above — `LinkedHashMap` records a key
        // whether or not its value is null, so an unconditional put would change the bytes of every
        // response this feature never touched.
        //
        // This block was MISSING from the first implementation. The record carried queryBounds, the
        // read model populated it, and a test asserted it on the record — so FR-004 read as met while
        // no agent could see a single count. Only a review that grepped the serializer found it: a
        // test that reads the same object the production code just built cannot.
        if (response.queryBounds() != null && !response.queryBounds().isEmpty()) {
            List<Map<String, Object>> bounds = new ArrayList<>();
            for (io.effective.retrieval.core.api.model.QueryBound bound : response.queryBounds()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("reason", bound.reason());
                entry.put("retained", bound.retained());
                entry.put("dropped", bound.dropped());
                if (bound.minimumMatchingNameLength() != null) {
                    entry.put("minimumMatchingNameLength", bound.minimumMatchingNameLength());
                }
                bounds.add(entry);
            }
            payload.put("queryBounds", bounds);
        }
        return payload;
    }

    /** FR-020: a cursor value duplicates the canonical only when the canonical exists and they match. */
    private static boolean isDuplicateCursor(String value, String canonicalCursor) {
        return canonicalCursor != null && value != null && value.equals(canonicalCursor);
    }

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? null : String.valueOf(value).trim();
    }

    private static String string(Map<String, Object> values, String key, String fallback) {
        String value = string(values, key);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static int integer(Map<String, Object> values, String key, int fallback) {
        Object value = values.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return value == null || String.valueOf(value).isBlank() ? fallback : Integer.parseInt(String.valueOf(value));
    }

    private static double decimal(Map<String, Object> values, String key, double fallback) {
        Object value = values.get(key);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        return value == null || String.valueOf(value).isBlank() ? fallback : Double.parseDouble(String.valueOf(value));
    }

    /** Feature 133: parse a boolean flag (JSON boolean or "true"/"false" string); blank/absent ⇒ fallback. */
    private static boolean bool(Map<String, Object> values, String key, boolean fallback) {
        Object value = values.get(key);
        if (value instanceof Boolean flag) {
            return flag;
        }
        return value == null || String.valueOf(value).isBlank()
                ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }

}
