package io.effective.retrieval.core.runtime.source;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.SourceDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.search.QueryIdentifierExtractor;
import java.util.List;
import java.util.Map;

/**
 * Feature 397 (ROADMAP {@code #253}) — the query-shape front door.
 *
 * <p>When the query a caller sent to the lexical lane is a <em>composed</em> code name, the response
 * carries one advisory diagnostic naming the typed lane that owns that shape. It <strong>hints; it
 * never removes a lane</strong>: no hit is added, removed, reordered, truncated or delayed by this
 * class, and it performs no I/O — no index, no generation, no symbol resolution.
 *
 * <p><strong>One caveat, and it is not this class's to fix.</strong> The advisory's constant 501
 * served bytes can carry an MCP page across the 32,768-byte MADD delivery threshold, turning an
 * inline page into a {@code resultHandle} — one extra round trip, measured at 1 real page in 600 and
 * pinned by {@code SourceFrontDoorDeliveryBoundaryTest}. The overflow is owned by
 * {@link SourceContentSearchService#search} (the advisory rides outside the hit budget, deliberately)
 * and the residual is ROADMAP {@code #308}.
 *
 * <p><strong>Why the identifier grammar is reused and why reuse alone was not enough.</strong>
 * {@link QueryIdentifierExtractor} (features 384/391) already owns what counts as an identifier in
 * this repository, together with its stoplist and its minimum term length; restating any of that
 * here would be a second allowlist that can disagree with the first. But driving the whole gate off
 * {@code extract(query).isEmpty()} was measured and <strong>failed</strong>: on real comment prose it
 * fired on capitalised English words — {@code Abstract}, {@code Ensure}, {@code HOWEVER} — and the
 * typed lane resolved nothing for 28 of 54 (51.9 %) on one corpus and 40 of 58 (69.0 %) on a second.
 * The cause is one recogniser that feature 391 had already named: {@code TYPE_NAME} matches every
 * capitalised English word, and 391 made it run <em>last</em> so it could not flood a term budget.
 * Running last fixes the flood; it does not stop the match being admitted, and a match that is one
 * term among many in an extraction is the <em>entire decision</em> in a whole-query gate.
 *
 * <p>So one predicate is added on top of the reused grammar: <strong>composition</strong>. A Java
 * name is assembled from parts — a package and a type, a type and a member, words joined by case or
 * by an underscore. An ordinary English word is not. It is a strict narrowing, so nothing the
 * grammar already rejected can start firing. Measured on a held-out corpus that had no part in
 * designing it: 11 of 25 (44.0 %), against a threshold of 50 % registered before the run.
 *
 * <p><strong>The evaluation order is contractual.</strong> Narrowing, then code points, then the
 * alphabet, then composition, then the grammar. The code-point ceiling runs before any pattern does,
 * which is what keeps a 32 KB caller query cheap: the schema's {@code maxLength} is not enforced on
 * the dispatch path (feature 312), and feature 391 measured this exact input class at 6,330 ms
 * before its fix.
 *
 * @since 397
 */
public final class QueryShapeFrontDoor {

    /** Shorter than this and a query is not a name worth routing. Matches the reused grammar's floor. */
    static final int MIN_CODE_POINTS = 3;

    /**
     * Longer than this and a query is a paste, not a name. It is also the reason the hint's echo
     * problem cannot exist: the diagnostic carries no caller text at all, and this bound runs before
     * any pattern, so the class is linear on caller-controlled input.
     */
    static final int MAX_CODE_POINTS = 200;

    /** The constant advisory. Its bytes cannot vary with the caller's query (FR-007). */
    static final Diagnostic HINT = new Diagnostic(
            SourceDiagnosticCodes.IDENTIFIER_SHAPED_QUERY,
            DiagnosticSeverity.INFO,
            "The query is a code-shaped name, and a typed lane owns that shape: resolve_symbol maps "
                    + "a name to artifact ids with kinds, paths and evidence. These lexical hits are "
                    + "unchanged - nothing was skipped.",
            List.of(), null, List.of(),
            "Call resolve_symbol with this query as name. It answers for the project currently bound "
                    + "to the server, which is not necessarily the projectRoot scanned here.",
            "source-search", SourceDiagnosticCodes.PRODUCER, Map.of());

    private QueryShapeFrontDoor() {
    }

    /**
     * The two whole-query predicates this class adds — shape and composition — with the reused
     * grammar deliberately NOT consulted.
     *
     * <p>Separate from {@link #fires} so a test can assert <em>where</em> a query is rejected rather
     * than only that it is: {@code Test_} and {@code Ab_} pass here and are rejected by the grammar
     * alone, which is what makes them witnesses that the reuse is load-bearing.
     */
    static boolean shapeAndComposition(String query) {
        if (query == null) {
            return false;
        }
        int codePoints = query.codePointCount(0, query.length());
        if (codePoints < MIN_CODE_POINTS || codePoints > MAX_CODE_POINTS) {
            return false;
        }
        if (!isNameAlphabet(query)) {
            return false;
        }
        return isComposed(query);
    }

    /** True iff this request's query should carry the advisory. Reads nothing but the request. */
    public static boolean fires(SourceSearchRequest request) {
        if (request == null || request.hasNarrowing() || request.isEmptyQuery()) {
            // A caller who narrowed by path, glob or extension has made a deliberate lexical
            // decision; a blank query is owned by the source.empty_query path.
            return false;
        }
        String query = request.query();
        return shapeAndComposition(query) && !QueryIdentifierExtractor.extract(query).isEmpty();
    }

    /** The advisory for this request, or nothing. Never null, never more than one element. */
    public static List<Diagnostic> hintFor(SourceSearchRequest request) {
        return fires(request) ? List.of(HINT) : List.of();
    }

    /**
     * Every character is a name character, and the separators are interior. Rejects a paste, a path,
     * a glob, a regex and a sentence in one pass.
     *
     * <p>Iterates by CODE POINT, not by {@code char}. A {@code char}-wise scan would reject every
     * astral-plane letter, because each half of a surrogate pair fails
     * {@link Character#isLetterOrDigit(char)} — and that would make this predicate stricter than the
     * {@code \p{L}} the reused grammar matches on, for no stated reason.
     */
    private static boolean isNameAlphabet(String query) {
        if (query.startsWith(".") || query.endsWith(".")
                || query.startsWith("#") || query.endsWith("#")
                || query.contains("..")) {
            return false;
        }
        for (int i = 0; i < query.length(); ) {
            int codePoint = query.codePointAt(i);
            boolean nameChar = Character.isLetterOrDigit(codePoint)
                    || codePoint == '_' || codePoint == '$' || codePoint == '.' || codePoint == '#';
            if (!nameChar) {
                return false;
            }
            i += Character.charCount(codePoint);
        }
        return true;
    }

    /**
     * An internal composition boundary: a separator, a camel hump, or an acronym run followed by a
     * lowercase letter. The first-position exclusion on the third form is the whole point — it is
     * what separates {@code HTTPServer} from {@code Abstract}.
     *
     * <p>By code point, for the same reason as {@link #isNameAlphabet}: a surrogate is neither
     * uppercase nor lowercase, so a {@code char}-wise scan would silently miss a transition between
     * two astral letters.
     */
    private static boolean isComposed(String query) {
        boolean first = true;
        for (int i = 0; i < query.length(); ) {
            int codePoint = query.codePointAt(i);
            int width = Character.charCount(codePoint);
            if (codePoint == '_' || codePoint == '.' || codePoint == '#' || codePoint == '$') {
                return true;
            }
            int nextIndex = i + width;
            if (nextIndex < query.length()) {
                int next = query.codePointAt(nextIndex);
                if (Character.isLowerCase(codePoint) && Character.isUpperCase(next)) {
                    return true;
                }
                if (!first && Character.isUpperCase(codePoint) && Character.isLowerCase(next)) {
                    return true;
                }
            }
            first = false;
            i = nextIndex;
        }
        return false;
    }
}
