package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class McpResponseTruncator {
    private static final String TRUNCATION_CODE = "retrieval.response_truncated";

    private final McpResponseSizer sizer;

    public McpResponseTruncator() {
        this(new McpResponseSizer());
    }

    McpResponseTruncator(McpResponseSizer sizer) {
        this.sizer = Objects.requireNonNull(sizer, "sizer");
    }

    public static Map<String,Object> coverageRefusal() {
        return Map.of("status", "test_coverage.delivery_refused", "subjectId", "unavailable",
                "notes", Map.of("callEvidenceCount", 0, "namingOnlyCount", 0,
                        "interfaceAmbiguityCount", 0, "droppedRedundantNaming", 0),
                "message", "Read the same handle with full delivery without include or maxResponseSize, "
                        + "or restart with a narrower subject.");
    }

    public Object enforce(PluginToolDescriptor descriptor, Object result) {
        return enforce(descriptor, result, null);
    }

    public Object enforce(PluginToolDescriptor descriptor, Object result, Map<String, Object> arguments) {
        Objects.requireNonNull(descriptor, "descriptor");
        if ("explain_related".equals(descriptor.name()) && result instanceof Map<?, ?> page) {
            if (page instanceof RenderedProof proof) {
                return new ProofResponseBounder(sizer, descriptor.maxResponseSize()).rendered(proof);
            }
            if (ProofResponseBounder.target(page)) {
                return new ProofResponseBounder(sizer, descriptor.maxResponseSize()).bound(page);
            }
        }
        if (result instanceof McpBoundedToolResponse response) {
            return response;
        }
        McpResponseSizer.SizeEstimate original = sizer.estimate(result, descriptor.maxResponseSize());
        if (!original.exceededLimit() && original.bytes() <= descriptor.maxResponseSize()) {
            return result;
        }
        if ("get_test_coverage".equals(descriptor.name())) return coverageRefusal();
        // Re-estimate without limit to get the real original size for metadata
        McpResponseSizer.SizeEstimate fullOriginal = original.exceededLimit()
                ? sizer.estimate(result)
                : original;
        if ("detect_smells".equals(descriptor.name()) && result instanceof Map<?, ?> page) {
            return new SmellResponseBounder(sizer, descriptor, fullOriginal.bytes()).bound(page, arguments);
        }
        if ("query_graph".equals(descriptor.name()) && !original.serializationFallback() && result instanceof Map<?, ?> page) {
            return new GraphQueryResponseBounder(sizer, descriptor, fullOriginal.bytes()).bound(page);
        }
        if ("check_facts".equals(descriptor.name()) && !original.serializationFallback()
                && !fullOriginal.serializationFallback() && result instanceof Map<?, ?> page) {
            return new FactResponseBounder(sizer, descriptor, fullOriginal.bytes()).bound(page);
        }
        if ("find_unreferenced".equals(descriptor.name()) && !original.serializationFallback()
                && !fullOriginal.serializationFallback() && result instanceof Map<?, ?> page) {
            return new UnreferencedResponseBounder(sizer, descriptor, fullOriginal.bytes()).bound(page);
        }
        if (result instanceof Collection<?> collection && !original.serializationFallback()) {
            return truncateCollection(descriptor, collection, fullOriginal);
        }
        // Feature 387 (ROADMAP #280): a map carrying a collection under `data` is a ROW-CARRYING page
        // (search_artifacts, structural_search). It is trimmed by rows and served page-shaped, never
        // by shedding envelope keys. The trigger is the shape, not the tool name. Feature 407: a
        // groupBy=file page carries its rows as files[].artifacts and is the same kind of page.
        if (result instanceof Map<?, ?> map && !original.serializationFallback()
                && RowCarrier.of(map).isPresent()) {
            return truncateRowCarryingMap(descriptor, map, fullOriginal);
        }
        if (result instanceof Map<?, ?> map && !original.serializationFallback()) {
            return truncateMap(descriptor, map, fullOriginal);
        }
        return truncateScalar(descriptor, String.valueOf(result), fullOriginal);
    }

    private McpBoundedToolResponse truncateCollection(
            PluginToolDescriptor descriptor,
            Collection<?> collection,
            McpResponseSizer.SizeEstimate original
    ) {
        List<?> values = new ArrayList<>(collection);
        int keep = maxFittingCollectionItems(descriptor, values, original);
        List<?> preview = List.copyOf(values.subList(0, keep));
        String reason = keep == 0 && !values.isEmpty() ? "first_item_too_large" : "response_too_large";
        return response(descriptor, preview, original, reason, values.size() - keep,
                original.serializationFallback());
    }

    /**
     * Binary search for the maximum number of items from {@code values} that fit within the
     * descriptor's maxResponseSize when wrapped in a McpBoundedToolResponse.
     */
    private int maxFittingCollectionItems(
            PluginToolDescriptor descriptor,
            List<?> values,
            McpResponseSizer.SizeEstimate original
    ) {
        if (values.isEmpty()) {
            return 0;
        }
        // Check if all items fit
        String fullReason = "response_too_large";
        McpBoundedToolResponse fullAttempt = response(descriptor, List.copyOf(values), original,
                fullReason, 0, original.serializationFallback());
        if (fits(descriptor, fullAttempt)) {
            return values.size();
        }
        // Binary search: find the largest keep ∈ [0, values.size()] that fits
        int lo = 0;
        int hi = values.size();
        while (lo < hi) {
            int mid = lo + (hi - lo + 1) / 2;
            List<?> preview = List.copyOf(values.subList(0, mid));
            String reason = mid == 0 && !values.isEmpty() ? "first_item_too_large" : "response_too_large";
            McpBoundedToolResponse candidate = response(descriptor, preview, original, reason,
                    values.size() - mid, original.serializationFallback());
            if (fits(descriptor, candidate)) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    // ------------------------------------------------------------------ 387: row-carrying pages

    static final String REASON_RESPONSE_TOO_LARGE = "response_too_large";
    static final String REASON_FIRST_ITEM_TOO_LARGE = "first_item_too_large";
    static final String REASON_ENVELOPE_TOO_LARGE = "envelope_too_large";

    /**
     * Feature 394 (ROADMAP #295): a page never loses EVERY row to an advisory hint.
     *
     * <p>{@code refinementHints} is a suggestion. It carries no rows, no identity and nothing the
     * caller asked for, and it is sized as part of the reserved envelope — so a hint large enough to
     * fill the tool's byte bound on its own discards every row on the page. Measured at the
     * pre-feature head on the shape {@code search_artifacts} actually emits: five rows that serialize
     * to 1,369 bytes, 2.1% of the 65,536-byte bound, served as a 638-byte survivor set with nothing
     * in it; and, one branch earlier, a 65,410-byte page that is almost entirely the hint and still
     * carries zero rows.
     *
     * <p>So: bound the page as feature 387 does. If that serves a row, or there is no sheddable hint,
     * that is the answer. Otherwise bound a copy without the hints and serve THAT — but only if it
     * recovers a row, because trading a field for nothing is the shape of defect this exists to
     * remove.
     *
     * <p>Three things this deliberately does NOT do.
     * <ul>
     *   <li><b>It is keyed on the OUTCOME, not on {@code truncation.reason}.</b> Total row loss has
     *       two reasons: {@code first_item_too_large} opens the zero-row window 127 to 1,544 bytes of
     *       hint BEFORE {@code envelope_too_large} does, depending on the page shape. A fix
     *       conditioned on the reason the ROADMAP row named would leave that window open. "Zero rows"
     *       means {@code data} absent OR empty — absent is the survivor set, which has no
     *       {@code data} key at all, and a check written as {@code get("data")).isEmpty()} would both
     *       miss that branch and throw on it.</li>
     *   <li><b>It does not maximise rows.</b> A page already serving SOME rows keeps its hint even
     *       where shedding would serve more (measured worst case: 1 of 5 rows beside a 64 KB hint).
     *       Widening the rule moves the served bytes of pages that work correctly today, on a path
     *       whose measured incidence over the 7,483-query reference population is zero. The limit is
     *       published rather than tested around.</li>
     *   <li><b>It does not touch the {@code envelope_too_large} branch</b> (feature 390 FR-007,
     *       feature 387 FR-005) — only whether that branch is REACHED.</li>
     * </ul>
     *
     * <p>This supersedes exactly one shipped expectation: feature 387's rule "the envelope is packed
     * before the rows" is now "the envelope MINUS the one sheddable advisory field is packed before
     * the rows". That is recorded at
     * {@code McpResponseTruncatorRowCarryingTest.firstItemTooLargeWhenTheRowFitsAloneButNotBesideTheReservedEnvelope},
     * which is re-fixtured onto a key the shed cannot remove so packing priority stays under test.
     */
    private Object truncateRowCarryingMap(
            PluginToolDescriptor descriptor,
            Map<?, ?> page,
            McpResponseSizer.SizeEstimate original
    ) {
        Object served = boundRowCarryingPage(descriptor, page, original);
        if (servesARow(served) || !hasSheddableHints(page)) {
            return served;
        }
        Object retried = boundRowCarryingPage(descriptor, shedHints(page), original);
        return servesARow(retried) ? retried : served;
    }

    /** Feature 394: the gateway's second code, beside {@link #TRUNCATION_CODE}. Not a search diagnostic. */
    static final String HINTS_SHED_CODE = "retrieval.refinement_hints_shed";

    private static final String REFINEMENT_HINTS = "refinementHints";

    // The gateway does NOT reserve its diagnostic namespace: a producer that writes HINTS_SHED_CODE
    // into its own `diagnostics` has it passed through on a page the gateway never shed. No ER
    // producer does, both schemas type `diagnostics` as a free array of strings with no enum, and
    // filtering here would mean the gateway silently editing a producer's own report. Stated rather
    // than guarded (fresh-Opus final review, optional).

    /**
     * At least one row served, counted by the page's {@link RowCarrier} — {@code data} rows, or the
     * members of {@code files[]} on a grouped page (feature 407: a grouped page always has a non-empty
     * {@code files} list once any member survives, so counting files would be the same answer only by
     * accident). The carrier is absent for the {@code envelope_too_large} survivor set, which carries
     * neither key — the branch the retry most needs to see, so it is checked by ABSENCE.
     */
    private static boolean servesARow(Object served) {
        return served instanceof Map<?, ?> map
                && RowCarrier.of(map).map(carrier -> carrier.size() > 0).orElse(false);
    }

    /**
     * A hint list worth shedding. An absent key, an empty list and a value that is not a collection at
     * all (a producer bug) all answer {@code false}: shedding the first two recovers nothing, and the
     * third is not this method's to repair. None of them throws.
     *
     * <p>It also answers {@code false} when the page's {@code diagnostics} is present but is not a
     * collection. That looks unrelated and is not: {@code shedHints} appends the disclosure to that
     * list, and a non-collection value would be copied through unchanged while {@code putIfAbsent}
     * no-ops on the key that is already there — so the hints would be removed with NO record, which is
     * precisely the state FR-004 forbids and US2 exists to prevent. Found by the fresh-Opus final
     * review; reproduced at {@code diagnostics = "retrieval.ok"} (5 rows recovered, no shed code, no
     * truncation code). Not shedding is the right answer rather than shedding louder: the gateway
     * cannot repair a malformed {@code diagnostics}, and a page served as it is today is honest.
     */
    private static boolean hasSheddableHints(Map<?, ?> page) {
        return page.get(REFINEMENT_HINTS) instanceof Collection<?> hints
                && !hints.isEmpty()
                && canDiscloseTheShed(page);
    }

    /** The disclosure lands on {@code diagnostics}; absent or null is fine ({@code putIfAbsent} creates it). */
    private static boolean canDiscloseTheShed(Map<?, ?> page) {
        Object diagnostics = page.get("diagnostics");
        return diagnostics == null || diagnostics instanceof Collection<?>;
    }

    /**
     * The page in its own key order without {@code refinementHints}, with {@link #HINTS_SHED_CODE}
     * already on {@code diagnostics}.
     *
     * <p>The code is written here rather than onto the finished page ON PURPOSE: the sizer measures
     * the FINAL served object, so a disclosure appended after the row count was chosen is bytes the
     * search never accounted for, and on a tight page it can push the result past the bound or make
     * {@code truncation.returnedSize} disagree with the wire. Measured: the 100-row shape recovers 72
     * rows at 65,094 of 65,536 bytes with the code present — a 442-byte margin.
     *
     * <p>The wire order that follows — the producer's codes, then this one, then
     * {@code retrieval.response_truncated} — is a consequence of where each is written, not a second
     * decision: {@link #withTruncationCode} appends inside the builder, after this.
     */
    private static Map<String, Object> shedHints(Map<?, ?> page) {
        Map<String, Object> shed = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : page.entrySet()) {
            String key = String.valueOf(entry.getKey());
            if (REFINEMENT_HINTS.equals(key)) {
                continue;
            }
            if ("diagnostics".equals(key) && entry.getValue() instanceof Collection<?> codes) {
                List<Object> withShed = new ArrayList<>(codes);
                withShed.add(HINTS_SHED_CODE);
                shed.put(key, withShed);
                continue;
            }
            shed.put(key, entry.getValue());
        }
        // A producer that wrote no diagnostics still gets the disclosure, in the position the served
        // builder's own putIfAbsent would have used.
        shed.putIfAbsent("diagnostics", new ArrayList<>(List.of(HINTS_SHED_CODE)));
        return shed;
    }

    /**
     * Feature 387 (FR-001..FR-008): serve a row-carrying page in place. The reserved envelope (every
     * page key with {@code data} empty, plus {@code truncation} and {@code followUpHints}) is sized
     * first; if it fits, the largest K in [1, N] whose complete served map fits is found by binary
     * search and served with reason {@code response_too_large}; if no K ≥ 1 fits, the reserved
     * envelope itself is served with {@code first_item_too_large}; if even the reserved envelope
     * does not fit, the FR-005 minimal survivor set is served with {@code envelope_too_large}.
     * "Fits" is the same predicate every other branch uses, applied to the FINAL served object — the
     * sizer measures {@code ResponseJson.compact(...)}, i.e. the bytes the wire will carry.
     *
     * <p>Feature 394 renamed this from {@code truncateRowCarryingMap} and changed nothing inside it:
     * every decision here — the reserved-envelope sizing, the K = 1 gate, the binary search, the
     * pageInfo reconciliation, the continuation withholding, the survivor set — is exactly as 387
     * shipped it. What 394 added is a caller that may run it twice.
     *
     * <p>Feature 407 changed two things: the rows are a {@link RowCarrier} (flat {@code data} or grouped
     * {@code files}); and a grouped page runs {@link #largestFittingGroupedK} after the binary search,
     * because its served size is not monotone in K. The flat path is unchanged (ROADMAP #326 tracks its own case).
     */
    private Object boundRowCarryingPage(
            PluginToolDescriptor descriptor,
            Map<?, ?> page,
            McpResponseSizer.SizeEstimate original
    ) {
        RowCarrier rows = RowCarrier.of(page).orElseThrow();
        int n = rows.size();
        Map<String, Object> reserved = servedPage(descriptor, page, rows, 0, original, REASON_FIRST_ITEM_TOO_LARGE);
        if (!fits(descriptor, reserved)) {
            // The K = 0 object carries the longer zero-row hint, so it can exceed a bound the K = 1
            // object (shorter hint + one small row) still fits. FR-006: a page whose first row fits
            // is never answered with zero rows — check K = 1 before declaring the envelope too large.
            if (n == 0 || !fits(descriptor, servedPage(descriptor, page, rows, 1, original, REASON_RESPONSE_TOO_LARGE))) {
                return envelopeTooLarge(descriptor, page, n, original);
            }
        }
        int lo = 0;
        int hi = n;
        while (lo < hi) {
            int mid = lo + (hi - lo + 1) / 2;
            Map<String, Object> candidate = servedPage(descriptor, page, rows, mid, original, REASON_RESPONSE_TOO_LARGE);
            if (fits(descriptor, candidate)) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        if (rows instanceof RowCarrier.GroupedRows grouped) {
            lo = largestFittingGroupedK(descriptor, page, grouped, lo, original);
        }
        if (lo == 0) {
            return reserved;
        }
        return servedPage(descriptor, page, rows, lo, original, REASON_RESPONSE_TOO_LARGE);
    }

    /**
     * Feature 407 (diff gate, Codex r1 I1 / r2): the largest K whose grouped page fits, given that the 387
     * binary search found {@code lo}. That search assumes served size grows with K. On a grouped page it
     * does not: once 8 file headers survive, the compactor hoists their shared keys into
     * {@code filesDefaults} and the page SHRINKS. The size is monotone inside each segment between
     * consecutive {@link RowCarrier.GroupedRows#fileEntryPoints file entry points}, so the scan probes one K
     * per segment, from the top down, and binary-searches only the first segment whose start fits. A K
     * whose bytes floor — its members priced one by one, plus each kept file's irreducible header bytes —
     * exceeds the bound cannot fit: that ceiling bounds the scan without sizing whole pages. The flat path keeps the 387 search unchanged (FR-011; ROADMAP #326).
     */
    private int largestFittingGroupedK(PluginToolDescriptor descriptor, Map<?, ?> page,
                                       RowCarrier.GroupedRows grouped, int lo,
                                       McpResponseSizer.SizeEstimate original) {
        int n = grouped.size();
        int ceiling = groupedCeiling(grouped, descriptor.maxResponseSize());
        List<Integer> entries = grouped.fileEntryPoints();
        for (int j = entries.size() - 1; j >= 0; j--) {
            int start = Math.max(entries.get(j), lo + 1);
            int end = Math.min(j + 1 < entries.size() ? entries.get(j + 1) - 1 : n, ceiling);
            if (start > end) {
                continue;
            }
            if (!fits(descriptor, servedPage(descriptor, page, grouped, start, original, REASON_RESPONSE_TOO_LARGE))) {
                continue;
            }
            int a = start;
            int b = end;
            while (a < b) {
                int mid = a + (b - a + 1) / 2;
                if (fits(descriptor, servedPage(descriptor, page, grouped, mid, original, REASON_RESPONSE_TOO_LARGE))) {
                    a = mid;
                } else {
                    b = mid - 1;
                }
            }
            return a;
        }
        return lo;
    }

    /** {@code {"artifacts":[]}}: bytes every kept file entry serves. */
    private static final int FILE_FLOOR_BYTES = 16;

    /**
     * The largest K whose bytes floor fits {@code bound}: no K-member grouped page can serve fewer bytes,
     * so no K above it fits. Each term is something the served page must contain:
     * <ul>
     *   <li>a member's standalone bytes (compaction is context-free for a member), plus the comma before it
     *       unless it opens its file;</li>
     *   <li>for each file a member opens, {@code {"artifacts":[]}}, the comma before it unless it is the first
     *       file, and every header entry the hoist can never remove ({@link
     *       RowCarrier.GroupedRows#uniqueHeaderStrings}) — {@code "k":"v"} and the comma after it.</li>
     * </ul>
     * Package-private so a test can pin the invariant directly (Opus r4 I1): {@code groupedCeiling ≥} the
     * brute-force largest fitting K on every page.
     */
    int groupedCeiling(RowCarrier.GroupedRows grouped, int bound) {
        int ceiling = 0;
        long floorBytes = 0;
        Map<Map<?, ?>, Map<String, String>> unique = grouped.uniqueHeaderStrings();
        for (RowCarrier.GroupedRows.RankedMember ranked : grouped.membersByRank()) {
            floorBytes += sizer.estimateUtf8Bytes(ranked.member(), bound);
            if (!ranked.opensFile()) {
                floorBytes += 1;
            } else {
                floorBytes += FILE_FLOOR_BYTES + (ceiling == 0 ? 0 : 1);
                Map<String, String> entries = unique.get(ranked.file());
                if (!entries.isEmpty()) {
                    // {"k1":"v1",...,"kn":"vn"} is 2 + Σe + (n - 1) bytes; the file needs Σe + n of them
                    // (each entry plus the comma after it), i.e. the estimate minus 1 — not minus 2 plus n,
                    // which counts the map's inner commas twice (Opus r4 I1).
                    floorBytes += sizer.estimateUtf8Bytes(entries, bound) - 1;
                }
            }
            if (floorBytes > bound) {
                break;
            }
            ceiling++;
        }
        return ceiling;
    }

    /**
     * The ONE builder every sizing decision uses (research D3): the page copied in its own key order
     * with {@code data} = the first {@code keep} rows, {@code truncated} forced true, the paging
     * envelope reconciled, the gateway code appended to {@code diagnostics}, and {@code truncation}
     * + {@code followUpHints} appended last. {@code returnedSize} is settled by the same two-pass
     * fix-point the wrapper branches use, so the record describes the object it sits in.
     */
    Map<String, Object> servedPage(
            PluginToolDescriptor descriptor,
            Map<?, ?> page,
            List<?> rows,
            int keep,
            McpResponseSizer.SizeEstimate original,
            String reason
    ) {
        return servedPage(descriptor, page, new RowCarrier.DataRows(rows), keep, original, reason);
    }

    Map<String, Object> servedPage(
            PluginToolDescriptor descriptor,
            Map<?, ?> page,
            RowCarrier rows,
            int keep,
            McpResponseSizer.SizeEstimate original,
            String reason
    ) {
        // Package-private so the K = 1 gate above can be pinned from the same package without a
        // production seam that guesses byte windows (McpResponseTruncatorRowCarryingTest).
        int dropped = rows.size() - keep;
        Map<String, Object> firstPass = servedPageWithReturnedSize(descriptor, page, rows, keep, original, reason, dropped, 0);
        int returnedSize = sizer.estimateUtf8Bytes(firstPass, descriptor.maxResponseSize());
        Map<String, Object> secondPass = servedPageWithReturnedSize(descriptor, page, rows, keep, original, reason, dropped, returnedSize);
        int finalSize = sizer.estimateUtf8Bytes(secondPass, descriptor.maxResponseSize());
        if (finalSize == returnedSize) {
            return secondPass;
        }
        return servedPageWithReturnedSize(descriptor, page, rows, keep, original, reason, dropped, finalSize);
    }

    private Map<String, Object> servedPageWithReturnedSize(
            PluginToolDescriptor descriptor,
            Map<?, ?> page,
            RowCarrier rows,
            int keep,
            McpResponseSizer.SizeEstimate original,
            String reason,
            int dropped,
            int returnedSize
    ) {
        Map<String, Object> served = new LinkedHashMap<>();
        Map<String, Object> kept = rows.keepFirst(keep);
        for (Map.Entry<?, ?> entry : page.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            if (kept.containsKey(key)) {
                // The carrier's own keys (data; or files + artifactDefaults), in the page's position.
                // A null is a key the K-row page does not carry (artifactDefaults, filesDefaults at K = 0).
                if (kept.get(key) != null) {
                    served.put(key, kept.get(key));
                }
                continue;
            }
            switch (key) {
                case "truncated" -> served.put(key, Boolean.TRUE);
                case "diagnostics" -> served.put(key, withTruncationCode(value));
                // FR-002 / D6: the paging envelope describes what was SERVED.
                case "pageInfo" -> served.put(key, reconcilePageInfo(value, keep, dropped));
                // FR-007 / D7: a cursor positioned after row N would skip rows the caller never saw;
                // the gateway cannot mint one at row K, so the continuation is withheld (null ⇒
                // absent on the wire) and the single follow-up is the hint below.
                case "continuation" -> served.put(key, dropped > 0 ? null : value);
                // traverse's self-measured size is a fixed point over the payload that embeds it; on
                // a bounded page that payload is THIS one, so it must equal the served size the
                // truncation record reports (found by the final-review confirmation pass).
                case "responseSizeBytes" -> served.put(key, returnedSize);
                default -> served.put(key, value);
            }
        }
        // A producer that omits either key still gets a truthful bounded page: the flag is the
        // caller's first signal (FR-003, contract rule 3) and the code is its second.
        served.putIfAbsent("truncated", Boolean.TRUE);
        served.putIfAbsent("diagnostics", List.of(TRUNCATION_CODE));
        served.put("truncation", truncationMetadata(descriptor, original, returnedSize, reason, dropped));
        served.put("followUpHints", List.of(followUpHint(descriptor.name(), keep, reason, dropped)));
        return rows instanceof ImpactRows impact
                ? impact.reconcile(served, keep, truncationMetadata(descriptor, original, returnedSize, reason, dropped))
                : served;
    }

    /** A copy of {@code pageInfo} with {@code returned = K}, {@code hasMore = true} when rows were withheld, and no cursor. */
    private static Object reconcilePageInfo(Object pageInfo, int keep, int dropped) {
        if (!(pageInfo instanceof Map<?, ?> info)) {
            return pageInfo;
        }
        // Keep the input's ORDER SEMANTICS: an order-less map (HashMap) stays canonicalizable (a
        // sorted TreeMap), an insertion-ordered one stays insertion-ordered — so the 188 pass-0
        // canonicalization is neither defeated nor re-applied to a deliberate order.
        Map<Object, Object> reconciled = info instanceof LinkedHashMap<?, ?>
                ? new LinkedHashMap<>()
                : new java.util.TreeMap<>(java.util.Comparator.comparing(String::valueOf));
        for (Map.Entry<?, ?> entry : info.entrySet()) {
            String key = String.valueOf(entry.getKey());
            switch (key) {
                case "returned" -> reconciled.put(entry.getKey(), keep);
                case "hasMore" -> reconciled.put(entry.getKey(), dropped > 0 ? Boolean.TRUE : entry.getValue());
                case "cursor" -> reconciled.put(entry.getKey(), dropped > 0 ? null : entry.getValue());
                default -> reconciled.put(entry.getKey(), entry.getValue());
            }
        }
        return reconciled;
    }

    /**
     * FR-008 / D5: the follow-up for a bounded page. K ≥ 1 proposes the page size that fit. K = 0
     * proposes {@code maxResults: 1} with {@code detailLevel: standard} and names the state — the
     * gateway cannot see the request, so it offers both recoveries rather than choosing one.
     */
    private McpFollowUpHint followUpHint(String toolName, int keep, String reason, int dropped) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        if (keep >= 1 && dropped == 0) {
            // Feature 394: a page whose rows all survived because the advisory hints were shed. Before
            // 394 this state was ARITHMETICALLY UNREACHABLE on a row-carrying page -- the bounding pass
            // is entered only when the page already exceeded the bound, and servedPage(K = N) is that
            // page plus `truncation` and `followUpHints`, so it is strictly larger and K = N never fit.
            // The stock ADJUST_BOUNDS sentence therefore never had to be true here, and it is not: it
            // tells the caller to "page through the rest" when there is no rest, so an agent that
            // follows it re-issues the same query and gets the same page, deterministically, on this
            // feature's own success path. Found by the fresh-Opus final review.
            parameters.put("max_results", keep);
            parameters.put("maxResults", keep);
            return new McpFollowUpHint("ADJUST_BOUNDS", toolName, parameters,
                    "The response exceeded its declared bound and advisory content was removed to fit; all "
                            + keep + " row(s) were served and none were withheld. No retry is needed to see"
                            + " the rows.",
                    "fh_mcp_response_truncated");
        }
        if (keep >= 1) {
            parameters.put("max_results", keep);
            parameters.put("maxResults", keep);
            return new McpFollowUpHint("ADJUST_BOUNDS", toolName, parameters,
                    "The page exceeded its declared bound; " + keep + " row(s) fit. Retry with maxResults="
                            + keep + " or narrower filters to page through the rest.",
                    "fh_mcp_response_truncated");
        }
        parameters.put("max_results", 1);
        parameters.put("maxResults", 1);
        parameters.put("detailLevel", "standard");
        String text = REASON_ENVELOPE_TOO_LARGE.equals(reason)
                ? "envelope_too_large: the response envelope alone exceeds the declared bound before any row"
                        + " could be placed. Narrow the filters or raise maxResponseSize."
                : "first_item_too_large: the first row alone exceeds what the declared bound leaves after the"
                        + " envelope. Lower the detail level (detailLevel=standard) or narrow the filters.";
        return new McpFollowUpHint("ADJUST_BOUNDS", toolName, parameters, text, "fh_mcp_response_truncated");
    }

    /**
     * FR-005 {@code envelope_too_large}: the reserved envelope alone does not fit, so the served
     * object is the minimal survivor set {@code [truncated, generationId, truncation, diagnostics,
     * followUpHints]} in that order, built fresh (not the page with keys shed, not the 012
     * wrapper). If even that exceeds the bound, {@code followUpHints} and then {@code diagnostics}
     * are shed from the tail; {@code truncated}, {@code generationId} and {@code truncation} are
     * never shed, so the freshness field and the reason survive every state (RC-004).
     */
    private Map<String, Object> envelopeTooLarge(
            PluginToolDescriptor descriptor,
            Map<?, ?> page,
            int n,
            McpResponseSizer.SizeEstimate original
    ) {
        for (int keepTail = 2; keepTail >= 0; keepTail--) {
            Map<String, Object> candidate = survivorSet(descriptor, page, n, original, keepTail);
            if (keepTail == 0 || fits(descriptor, candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("unreachable: keepTail loop always returns at 0");
    }

    /** {@code keepTail}: 2 = diagnostics + hints, 1 = diagnostics only, 0 = the three never-shed keys. */
    private Map<String, Object> survivorSet(
            PluginToolDescriptor descriptor,
            Map<?, ?> page,
            int n,
            McpResponseSizer.SizeEstimate original,
            int keepTail
    ) {
        Map<String, Object> firstPass = survivorSetWithReturnedSize(descriptor, page, n, original, keepTail, 0);
        int returnedSize = sizer.estimateUtf8Bytes(firstPass, descriptor.maxResponseSize());
        Map<String, Object> secondPass = survivorSetWithReturnedSize(descriptor, page, n, original, keepTail, returnedSize);
        int finalSize = sizer.estimateUtf8Bytes(secondPass, descriptor.maxResponseSize());
        if (finalSize == returnedSize) {
            return secondPass;
        }
        return survivorSetWithReturnedSize(descriptor, page, n, original, keepTail, finalSize);
    }

    private Map<String, Object> survivorSetWithReturnedSize(
            PluginToolDescriptor descriptor,
            Map<?, ?> page,
            int n,
            McpResponseSizer.SizeEstimate original,
            int keepTail,
            int returnedSize
    ) {
        if (RowCarrier.of(page).orElse(null) instanceof ImpactRows impact) {
            return impact.minimal(truncationMetadata(descriptor, original, returnedSize, REASON_ENVELOPE_TOO_LARGE, n), keepTail >= 2);
        }
        Map<String, Object> survivors = new LinkedHashMap<>();
        survivors.put("truncated", Boolean.TRUE);
        if (page.containsKey("generationId")) {
            survivors.put("generationId", page.get("generationId"));
        }
        survivors.put("truncation", truncationMetadata(descriptor, original, returnedSize, REASON_ENVELOPE_TOO_LARGE, n));
        if (keepTail >= 1) {
            Object diagnostics = page.containsKey("diagnostics") ? page.get("diagnostics") : List.of();
            survivors.put("diagnostics", withTruncationCode(diagnostics));
        }
        if (keepTail >= 2) {
            survivors.put("followUpHints", List.of(followUpHint(descriptor.name(), 0, REASON_ENVELOPE_TOO_LARGE, n)));
        }
        return survivors;
    }

    private static Object withTruncationCode(Object diagnostics) {
        if (diagnostics instanceof Collection<?> codes) {
            List<Object> out = new ArrayList<>(codes);
            out.add(TRUNCATION_CODE);
            return out;
        }
        return diagnostics;
    }

    private static McpTruncationMetadata truncationMetadata(
            PluginToolDescriptor descriptor,
            McpResponseSizer.SizeEstimate original,
            int returnedSize,
            String reason,
            int droppedResults
    ) {
        return new McpTruncationMetadata(
                descriptor.maxResponseSize(),
                original.bytes(),
                returnedSize,
                McpResponseSizer.SIZE_UNIT,
                reason,
                droppedResults);
    }

    private McpBoundedToolResponse truncateMap(
            PluginToolDescriptor descriptor,
            Map<?, ?> map,
            McpResponseSizer.SizeEstimate original
    ) {
        List<Map.Entry<?, ?>> entries = new ArrayList<>(map.entrySet());
        int keep = maxFittingMapEntries(descriptor, entries, original);
        Map<Object, Object> preview = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : entries.subList(0, keep)) {
            preview.put(entry.getKey(), entry.getValue());
        }
        String reason = keep == 0 && !entries.isEmpty() ? "first_item_too_large" : "response_too_large";
        return response(descriptor, preview, original, reason, entries.size() - keep,
                original.serializationFallback());
    }

    /**
     * Binary search for the maximum number of map entries that fit within the descriptor's
     * maxResponseSize when wrapped in a McpBoundedToolResponse.
     */
    private int maxFittingMapEntries(
            PluginToolDescriptor descriptor,
            List<Map.Entry<?, ?>> entries,
            McpResponseSizer.SizeEstimate original
    ) {
        if (entries.isEmpty()) {
            return 0;
        }
        // Check if all entries fit
        Map<Object, Object> fullMap = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : entries) {
            fullMap.put(entry.getKey(), entry.getValue());
        }
        McpBoundedToolResponse fullAttempt = response(descriptor, fullMap, original,
                "response_too_large", 0, original.serializationFallback());
        if (fits(descriptor, fullAttempt)) {
            return entries.size();
        }
        int lo = 0;
        int hi = entries.size();
        while (lo < hi) {
            int mid = lo + (hi - lo + 1) / 2;
            Map<Object, Object> preview = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : entries.subList(0, mid)) {
                preview.put(entry.getKey(), entry.getValue());
            }
            String reason = mid == 0 && !entries.isEmpty() ? "first_item_too_large" : "response_too_large";
            McpBoundedToolResponse candidate = response(descriptor, preview, original, reason,
                    entries.size() - mid, original.serializationFallback());
            if (fits(descriptor, candidate)) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    private McpBoundedToolResponse truncateScalar(
            PluginToolDescriptor descriptor,
            String value,
            McpResponseSizer.SizeEstimate original
    ) {
        int totalCodePoints = value.codePointCount(0, value.length());
        // Binary search: find max codePoints that fit
        int lo = 0;
        int hi = totalCodePoints;
        while (lo < hi) {
            int mid = lo + (hi - lo + 1) / 2;
            String preview = value.substring(0, value.offsetByCodePoints(0, mid));
            McpBoundedToolResponse candidate = response(descriptor, preview, original,
                    "response_too_large", 1, original.serializationFallback());
            if (fits(descriptor, candidate)) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        if (lo == 0) {
            return response(descriptor, "", original, "first_item_too_large", 1,
                    original.serializationFallback());
        }
        String preview = value.substring(0, value.offsetByCodePoints(0, lo));
        return response(descriptor, preview, original, "response_too_large", 1,
                original.serializationFallback());
    }

    private boolean fits(PluginToolDescriptor descriptor, McpBoundedToolResponse response) {
        return fits(descriptor, (Object) response);
    }

    /** The one "fits" predicate (research D3): the sizer's estimate of the FINAL served object. */
    private boolean fits(PluginToolDescriptor descriptor, Object served) {
        return sizer.estimateUtf8Bytes(served, descriptor.maxResponseSize()) <= descriptor.maxResponseSize();
    }

    private McpBoundedToolResponse response(
            PluginToolDescriptor descriptor,
            Object preview,
            McpResponseSizer.SizeEstimate original,
            String reason,
            int droppedResults,
            boolean serializationFallback
    ) {
        McpBoundedToolResponse firstPass = responseWithReturnedSize(descriptor, preview, original,
                reason, droppedResults, serializationFallback, 0);
        int returnedSize = sizer.estimateUtf8Bytes(firstPass, descriptor.maxResponseSize());
        McpBoundedToolResponse secondPass = responseWithReturnedSize(descriptor, preview, original,
                reason, droppedResults, serializationFallback, returnedSize);
        int finalSize = sizer.estimateUtf8Bytes(secondPass, descriptor.maxResponseSize());
        if (finalSize == returnedSize) {
            return secondPass;
        }
        return responseWithReturnedSize(descriptor, preview, original, reason, droppedResults,
                serializationFallback, finalSize);
    }

    private McpBoundedToolResponse responseWithReturnedSize(
            PluginToolDescriptor descriptor,
            Object preview,
            McpResponseSizer.SizeEstimate original,
            String reason,
            int droppedResults,
            boolean serializationFallback,
            int returnedSize
    ) {
        McpTruncationMetadata truncation = new McpTruncationMetadata(
                descriptor.maxResponseSize(),
                original.bytes(),
                returnedSize,
                McpResponseSizer.SIZE_UNIT,
                reason,
                droppedResults);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("component", "mcp.gateway");
        details.put("maxResponseSize", descriptor.maxResponseSize());
        details.put("measuredOriginalSize", original.bytes());
        details.put("returnedSize", returnedSize);
        details.put("sizeUnit", McpResponseSizer.SIZE_UNIT);
        details.put("reason", reason);
        details.put("droppedResults", droppedResults);
        if (serializationFallback) {
            details.put("serializationFallback", true);
        }
        String message = "first_item_too_large".equals(reason)
                ? "MCP tool response exceeded its declared bound; the first item could not fit."
                : "MCP tool response exceeded its declared bound and was returned as a bounded preview.";
        McpGatewayDiagnostic diagnostic = new McpGatewayDiagnostic(TRUNCATION_CODE, "WARN", message,
                descriptor.name(), "Retry with fewer results or narrower filters before requesting more detail.",
                details);
        return McpBoundedToolResponse.truncated(preview, summary(descriptor.name(), droppedResults), truncation,
                List.of(diagnostic), List.of(followUpHint(descriptor.name())));
    }

    private String summary(String toolName, int droppedResults) {
        return "MCP tool " + toolName + " response was truncated; " + droppedResults
                + " result item(s) were omitted.";
    }

    private McpFollowUpHint followUpHint(String toolName) {
        return new McpFollowUpHint("ADJUST_BOUNDS", toolName, Map.of("max_results", 1, "maxResults", 1),
                "Retry with fewer results or narrower filters before requesting more detail.",
                "fh_mcp_response_truncated");
    }

    private String dropLastCodePoint(String value) {
        int end = value.offsetByCodePoints(0, value.codePointCount(0, value.length()) - 1);
        return value.substring(0, end);
    }
}
