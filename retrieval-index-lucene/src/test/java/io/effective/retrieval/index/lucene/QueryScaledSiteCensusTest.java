package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Feature 385 (T048, FR-002): the site roster is enforceable, not documentary.
 *
 * <p>The spec's site table came from a census of failures that <em>happened</em> in a benchmark run.
 * That census could not see a site a nearer one always reached first, and it missed two: the probe's
 * per-token wildcards (found by running the shortest measured failure) and a rewrite-time clause
 * explosion in the containing-type join (found by a 1,200-token probe). Both were real, both were
 * reachable, and neither appeared in any failure the corpus recorded.
 *
 * <p>So the roster is pinned here. A method that builds query clauses in a loop, or constructs a
 * wildcard from query text, must be on it. Adding one and not deciding whether it needs a bound will
 * fail this test rather than ship an unbounded expansion nobody looked at.
 */
class QueryScaledSiteCensusTest {

    private static final Path SOURCE = Path.of("src", "main", "java", "io", "effective",
            "retrieval", "index", "lucene", "LuceneArtifactSearch.java");

    /**
     * Every method that builds query clauses inside a loop, with what protects it.
     *
     * <p>Changing this roster is a deliberate act. Each entry answers one question: when this loop
     * runs over a caller's query, what stops it exceeding the engine's limits?
     */
    private static final Map<String, String> ROSTER = Map.ofEntries(
            Map.entry("probeUnits",
                    "BOUNDED — domain-core tokens capped at this builder's ceiling and compiled once here"),
            Map.entry("probeCandidateQuery",
                    "BOUNDED — assembles the fixed clauses and a conjunction of a PREFIX of the compiled units "
                            + "(497); the prefix "
                            + "length is the whole list until the engine refuses the filtered query, then "
                            + "the largest it accepts (388)"),
            Map.entry("contentTokenQuery",
                    "BOUNDED — assembles a prefix of the content tokens contentMatches already capped"),
            Map.entry("withNonLeadingTokenPresenceOrNull",
                    "BOUNDED — applied in FULL or the sub-search is skipped. These are required-match "
                            + "clauses: capping them widened the query, and the rows that branch emits "
                            + "claim every query token matched"),
            Map.entry("containingTypeJoin",
                    "BOUNDED — its MUST wildcard is skipped whole when it cannot be compiled; "
                            + "dropping a required clause would widen the query, which is not a bound"),
            Map.entry("buildBm25FieldQuery",
                    "BOUNDED — issued tokens capped in bm25Matches before this is called, so this "
                            + "method's field set stays exactly as 092's FR-014 guard asserts it"),
            Map.entry("multiTokenProbe",
                    "BOUNDED — probe terms that cannot be compiled are skipped and reported"),
            Map.entry("resolveSymbolCandidates",
                    "FIXED — one clause per entry of a fixed FIELD list; the query contributes one term"),
            Map.entry("resolveSymbolNearMisses",
                    "FIXED — one FuzzyQuery over the whole name. Measured safe at 100, 315, 1,000, "
                            + "4,000 and 20,000 characters: a Levenshtein automaton is linear in the "
                            + "term, unlike the *term* wildcard that carries #278's defect"),
            Map.entry("collectDottedNearMisses",
                    "FIXED — features 520 and 521: one name clause (317's whole-name FuzzyQuery, or one exact "
                            + "TermQuery on the same field) plus at most one kind term; the loop walks "
                            + "hits, never query text"),
            Map.entry("identifierTokenClause",
                    "OUT OF SCOPE — built from caller-supplied filter tokens, not query text; "
                            + "accounts for none of the 134 measured failures and is filed"),
            Map.entry("addPathFilter",
                    "OUT OF SCOPE — one RegexpQuery per caller-supplied glob, not per query token"),
            Map.entry("addOrFilter",
                    "OUT OF SCOPE — one clause per caller-supplied filter value, not per query token"),
            Map.entry("withFilters",
                    "FIXED — per call, a constant number of structured filter clauses; but that "
                            + "constant is added to the WRAPPED builder's count when the engine inlines "
                            + "the only-MUST disjunction at rewrite (388), which is why every "
                            + "ceiling-capped site it wraps is REFUSAL-CAUGHT in SEARCH_SITES below"));

    /**
     * Query-scaled sites the detector below cannot see, listed explicitly.
     *
     * <p>The detector matches a loop plus a query-constructing {@code add}. Two real sites do not
     * take that shape: {@code bm25Matches} caps its tokens before delegating, and
     * {@code multiTokenProbe} passes its wildcard through a helper. The detector is a FLOOR on what
     * must be rostered, not a ceiling — saying so here is what stops a reader treating a green census
     * as proof that no other site exists.
     */
    private static final Set<String> ROSTERED_BUT_UNDETECTABLE =
            Set.of("buildBm25FieldQuery", "multiTokenProbe");

    /** Where a wildcard may be constructed from query text without going through the guarded path. */
    private static final Set<String> WILDCARD_EXEMPT = Set.of(
            // The guarded constructor itself.
            "containsWildcardOrNull",
            // The disabled-bound branch, which exists only so a sabotage can reproduce the old
            // behaviour. It is unreachable unless a test has switched the bound off.
            "addContainsTierClauses",
            // Caller-supplied filter tokens — out of scope per the spec, and filed.
            "identifierTokenClause");

    @Test
    void everyLoopThatBuildsQueryClausesIsOnTheRoster() throws IOException {
        Map<String, Integer> found = clauseBuildingLoops();

        Set<String> expected = new LinkedHashSet<>(ROSTER.keySet());
        expected.removeAll(ROSTERED_BUT_UNDETECTABLE);

        assertThat(found.keySet())
                .as("a method building query clauses in a loop must be on the roster with a note "
                        + "saying what bounds it; if this fails, decide — do not extend the roster to "
                        + "make it green")
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(ROSTER.keySet())
                .as("the undetectable sites must stay on the roster; removing one would make this "
                        + "census quietly narrower")
                .containsAll(ROSTERED_BUT_UNDETECTABLE);
    }

    @Test
    void everyWildcardBuiltFromQueryTextGoesThroughTheGuardedConstructor() throws IOException {
        Set<String> sites = methodsContaining("new WildcardQuery(");

        assertThat(sites)
                .as("a wildcard built outside the guarded constructor can refuse to compile and throw; "
                        + "that is ROADMAP #278's defect, and it was reintroduced once during this "
                        + "feature by a per-token loop the failure census could not see")
                .containsExactlyInAnyOrderElementsOf(WILDCARD_EXEMPT);
    }

    @Test
    void theRosterIsNotVacuous() throws IOException {
        // A census that finds nothing agrees with any roster. These two assertions are what make the
        // tests above statements about the source rather than about an empty set.
        assertThat(clauseBuildingLoops()).hasSizeGreaterThanOrEqualTo(8);
        assertThat(methodsContaining("new WildcardQuery(")).hasSizeGreaterThanOrEqualTo(3);
        assertThat(ROSTER.values()).allSatisfy(note ->
                assertThat(note).matches("^(BOUNDED|FIXED|OUT OF SCOPE) —.*"));
    }

    // ------------------------------------------------------------------ Feature 388 (FR-008a, C15)

    /**
     * Every method that calls the engine's search, with what happens when the engine refuses the
     * query at REWRITE — the moment 385's per-builder census could not see.
     *
     * <p>Feature 385 rostered every loop that builds clauses; this rosters every SEARCH. The two
     * censuses answer different questions: the first, "what stops this builder exceeding the ceiling";
     * this one, "what happens when the engine, having accepted every builder, refuses their
     * combination". A method that both applies {@link LuceneArtifactSearch#withFilters} and searches
     * directly is the shape of ROADMAP #291's defect, and is legal only for a FIXED site.
     */
    private static final Map<String, String> SEARCH_SITES = Map.ofEntries(
            Map.entry("getById", "FIXED — one term clause per lookup; cannot grow with the query"),
            Map.entry("literalTexts", "FIXED — one TermInSetQuery on the exact ID field and no structured "
                    + "filters (472). Its size is the candidate page the policy is filtering, not query text, "
                    + "and a term set is not a BooleanQuery: it does not count against the clause limit "
                    + "(LuceneArtifactSearchSearchableTextsTest resolves 1,500 ids in one call)"),
            Map.entry("exactMatches", "FIXED — one term clause plus the structured filters"),
            Map.entry("findByLegacyId", "FIXED — one term clause plus the internal db.table filters"),
            Map.entry("resolveSymbolCandidates", "FIXED — one clause per entry of a fixed FIELD list"),
            Map.entry("resolveSymbolNearMisses", "FIXED — one FuzzyQuery over the whole name"),
            Map.entry("collectDottedNearMisses", "FIXED — features 520 and 521: one FuzzyQuery or one TermQuery over the "
                    + "whole name, plus at most one kind term"),
            Map.entry("structuralSearch", "OUT OF SCOPE — a caller-supplied structural predicate, not query text; no withFilters"),
            Map.entry("storedDocuments", "FIXED — MatchAllDocsQuery"),
            Map.entry("multiTokenProbe", "SKIP-ON-REFUSAL — through searchOrNull (385)"),
            Map.entry("containingTypeJoin", "SKIP-ON-REFUSAL — through searchOrNull (385)"),
            Map.entry("probeMatches", "REFUSAL-CAUGHT — through searchWithinCeiling; re-caps the domain-core prefix"),
            Map.entry("contentMatches", "REFUSAL-CAUGHT — through searchWithinCeiling; re-caps the content-token prefix"),
            Map.entry("bm25Matches", "REFUSAL-CAUGHT — through searchWithinCeiling; re-caps the issued-token prefix. "
                    + "480's literal nomination and boosted re-search go through searchOrNull (skip on refusal)"),
            Map.entry("searchOrNull", "CATCH SITE — the skip"),
            Map.entry("searchWithinCeiling", "CATCH SITE — the re-cap"));

    /** The sites whose builders 385 caps at the ceiling: they MUST NOT search directly. */
    private static final Set<String> REFUSAL_CAUGHT = Set.of("probeMatches", "contentMatches", "bm25Matches");

    @Test
    void everyMethodThatSearchesTheEngineIsOnTheSearchSiteRoster() throws IOException {
        Set<String> searching = methodsContaining("searcher.search(");
        searching.addAll(methodsContaining("searchOrNull(searcher"));
        searching.addAll(methodsContaining("searchWithinCeiling(searcher"));

        assertThat(searching)
                .as("a method that searches must say what happens when the engine refuses the query; "
                        + "if this fails, decide — do not extend the roster to make it green")
                .containsExactlyInAnyOrderElementsOf(SEARCH_SITES.keySet());
        assertThat(SEARCH_SITES.values()).allSatisfy(note ->
                assertThat(note).matches("^(FIXED|OUT OF SCOPE|SKIP-ON-REFUSAL|REFUSAL-CAUGHT|CATCH SITE) —.*"));
    }

    @Test
    void noCeilingCappedBuilderIsSearchedDirectly() throws IOException {
        // The defect's shape: a builder capped at the ceiling, wrapped in the parent's filters, searched
        // directly — refused at rewrite with nothing to catch it. Each of the three sites goes through
        // the helper, so none of them may call the engine itself.
        Set<String> direct = methodsContaining("searcher.search(");
        assertThat(direct).doesNotContainAnyElementsOf(REFUSAL_CAUGHT);
        for (String site : REFUSAL_CAUGHT) {
            assertThat(methodsContaining("searchWithinCeiling(searcher")).contains(site);
        }
        // And a method that applies the filters AND searches directly is legal only as a FIXED site.
        Set<String> filtersAndDirect = methodsContaining("withFilters(");
        filtersAndDirect.retainAll(direct);
        assertThat(filtersAndDirect).allSatisfy(method ->
                assertThat(SEARCH_SITES.get(method)).as("%s applies filters and searches directly", method)
                        .startsWith("FIXED"));
    }

    @Test
    void theSearchSiteRosterIsNotVacuous() throws IOException {
        assertThat(methodsContaining("searcher.search(")).hasSizeGreaterThanOrEqualTo(9);
        assertThat(SEARCH_SITES).hasSizeGreaterThanOrEqualTo(14);
    }

    /** Methods containing both a loop and a clause construction — the shape a query-scaled site takes. */
    private static Map<String, Integer> clauseBuildingLoops() throws IOException {
        Map<String, Integer> loops = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> method : methods().entrySet()) {
            boolean hasLoop = method.getValue().stream().anyMatch(l -> l.contains("for ("));
            // Two shapes, because a site can be written either way and the roster must see both.
            // A first version matched only `.add(new SomethingQuery(` — inline construction — and was
            // therefore blind to the more natural form, `Query q = ...; builder.add(q, SHOULD);`,
            // which is how this class's own wildcard loops are written. It also flagged `rank`, which
            // assembles result rows; a detector that reports row assembly as query construction
            // teaches a reader to ignore it.
            long adds = method.getValue().stream()
                    .filter(l -> l.matches(".*\\.add\\(new \\w*Query\\(.*")
                            || l.matches(".*\\.add\\(\\w*([Qq]uery|[Ww]ildcard|[Cc]lause)\\w*,.*"))
                    .count();
            if (hasLoop && adds > 0) {
                loops.put(method.getKey(), (int) adds);
            }
        }
        return loops;
    }

    private static Set<String> methodsContaining(String needle) throws IOException {
        Set<String> names = new LinkedHashSet<>();
        methods().forEach((name, body) -> {
            // Code lines only: a javadoc that NAMES a search call is not a search call, and the
            // 388 search-site roster would otherwise have to list a method for its comments.
            if (body.stream().filter(l -> !l.trim().startsWith("*") && !l.trim().startsWith("//"))
                    .anyMatch(l -> l.contains(needle))) {
                names.add(name);
            }
        });
        return names;
    }

    /**
     * A crude method splitter: every line at four-space indentation that declares a method starts a
     * new body. Crude is adequate — this census asks which METHOD a line sits in, not what the line
     * means, and a parser would be a second implementation of the thing under test.
     *
     * <p>The modifier is optional (388): a package-private member has none, and the first version of
     * this pattern attributed such a member's body to the method declared above it — which put a
     * search call into a method that makes none.
     */
    private static Map<String, List<String>> methods() throws IOException {
        Path file = Files.exists(SOURCE) ? SOURCE
                : Path.of("retrieval-index-lucene").resolve(SOURCE);
        Pattern declaration = Pattern.compile(
                "^    (?:(?:public |private |protected |static |final |synchronized )+)?"
                        + "[\\w.<>\\[\\]?][\\w.<>\\[\\], ?]* (\\w+)\\(");
        Map<String, List<String>> methods = new LinkedHashMap<>();
        String current = "<class>";
        methods.put(current, new java.util.ArrayList<>());
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            Matcher matcher = declaration.matcher(line);
            if (matcher.find()) {
                current = matcher.group(1);
                methods.computeIfAbsent(current, k -> new java.util.ArrayList<>());
            }
            methods.get(current).add(line);
        }
        return methods;
    }
}
