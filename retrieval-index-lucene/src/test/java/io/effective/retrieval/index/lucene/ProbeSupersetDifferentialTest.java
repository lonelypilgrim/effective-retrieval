package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntFunction;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.junit.jupiter.api.Test;

/**
 * Feature 497 (US2, TQ-002, FR-003/FR-004) — the conjunction against feature 090's per-token shape.
 *
 * <p>Both candidate queries are built from the SAME {@link LuceneArtifactSearch.ProbeUnits}, so the only
 * difference is the clause structure. Over three corpora and generated queries, each run with and without
 * a structured filter, the new candidate set must be a subset of the old one, and the probe's predicate
 * must accept exactly the same rows from both. The queries are composed from each corpus's own name
 * constituents and domain cores: uniformly random strings would almost never satisfy {@code containsAll}
 * and the comparison would pass by never reaching the 0.95 tier, so the test also asserts that tier is
 * reached and that the new set is strictly smaller somewhere.
 *
 * <p>The predicate here is a copy of {@code probeMatches}'s three tiers over production's
 * {@link AffixStripper} and {@link CamelCaseTokenExpander}. A copy suffices for this claim: the same
 * function runs over both sets. End-to-end identity against the frozen pre-change pipeline
 * ({@link MultiTokenParityOracle}) is asserted on every unfiltered and kind-filtered query as well.
 */
class ProbeSupersetDifferentialTest {

    private static final long SEED = 497L;
    private static final int QUERIES_PER_CORPUS = 80;

    private static final List<String> DOMAIN = List.of("order", "customer", "organization", "unit", "patient",
            "visit", "invoice", "line", "item", "account", "user", "role", "report", "chart", "route", "camel",
            "exchange", "message", "endpoint", "component");
    private static final List<String> PREFIXES = List.of("abstract", "base", "default", "generic", "simple",
            "ibatis", "jpa", "hibernate");
    private static final List<String> SUFFIXES = List.of("impl", "dao", "repository", "service", "controller",
            "manager", "factory", "helper", "dto", "support");
    private static final List<String> OOV = List.of("zzqx", "nebula", "quark", "plinth");
    private static final List<String> PROSE = List.of("find the order service that loads customers",
            "why does the patient visit report fail", "route exchange message to endpoint",
            "invoice line item totals are wrong", "user role account manager");

    record Row(String id, double score, List<String> fields, String explanation, List<String> tokens) {
    }

    record Corpus(String label, List<Artifact> artifacts, List<String> kinds, List<String> modules) {
        List<String> names() {
            return artifacts.stream().map(Artifact::name).toList();
        }
    }

    // ------------------------------------------------------------------ corpora

    private static String camel(List<String> words) {
        StringBuilder b = new StringBuilder();
        for (String w : words) {
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return b.toString();
    }

    private static <T> T pick(Random rnd, List<T> from) {
        return from.get(rnd.nextInt(from.size()));
    }

    private static List<String> typeWords(Random rnd) {
        List<String> words = new ArrayList<>();
        if (rnd.nextInt(3) == 0) {
            words.add(pick(rnd, PREFIXES));
        }
        int core = 1 + rnd.nextInt(3);
        for (int i = 0; i < core; i++) {
            words.add(pick(rnd, DOMAIN));
        }
        int suffixes = rnd.nextInt(3) == 0 ? 2 : (rnd.nextBoolean() ? 1 : 0);
        for (int i = 0; i < suffixes; i++) {
            words.add(pick(rnd, SUFFIXES));
        }
        return words;
    }

    private static Artifact type(String kind, String module, String name, String qualifier) {
        return artifact(kind + ":" + qualifier + "." + name, kind, module, name, qualifier + "." + name,
                "text for " + name, module + "/src/main/java/" + name + ".java");
    }

    private static Corpus javaTypes() {
        Random rnd = new Random(SEED);
        Map<String, Artifact> byName = new LinkedHashMap<>();
        while (byName.size() < 150) {
            String name = camel(typeWords(rnd));
            byName.putIfAbsent(name, type("java.class", "core", name, "com.example"));
        }
        return new Corpus("java-types", List.copyOf(byName.values()), List.of("java.class"), List.of("core"));
    }

    private static Corpus mixedShapes() {
        Random rnd = new Random(SEED + 1);
        List<Function<List<String>, String>> renders = List.of(
                w -> String.join("_", w),
                w -> String.join("-", w),
                w -> String.join("_", w).toUpperCase(Locale.ROOT),
                w -> camel(w) + (1 + rnd.nextInt(9)),
                w -> "HTTP" + camel(w),
                w -> camel(w.subList(0, 1)) + "$" + camel(w.subList(Math.min(1, w.size() - 1), w.size())),
                w -> "X509" + camel(w),
                w -> w.get(0) + camel(w.subList(1, w.size())) + "V2",
                w -> camel(w).toUpperCase(Locale.ROOT));
        Map<String, Artifact> byName = new LinkedHashMap<>();
        while (byName.size() < 150) {
            List<String> words = typeWords(rnd);
            String name = pick(rnd, renders).apply(words);
            byName.putIfAbsent(name, type("java.class", "shapes", name, "org.shapes"));
        }
        return new Corpus("mixed-shapes", List.copyOf(byName.values()), List.of("java.class"), List.of("shapes"));
    }

    private static Corpus multiModule() {
        Random rnd = new Random(SEED + 2);
        List<String> modules = List.of("api", "impl", "web");
        List<String> kinds = List.of("java.class", "java.method", "java.field");
        Map<String, Artifact> byId = new LinkedHashMap<>();
        while (byId.size() < 180) {
            String module = pick(rnd, modules);
            String kind = pick(rnd, kinds);
            List<String> words = typeWords(rnd);
            String name = switch (kind) {
                case "java.method" -> pick(rnd, List.of("find", "load", "save", "route")) + camel(words);
                case "java.field" -> words.get(0) + camel(words.subList(1, words.size())) + "Ref";
                default -> camel(words);
            };
            Artifact a = type(kind, module, name, "net." + module);
            byId.putIfAbsent(a.id(), a);
        }
        return new Corpus("multi-module", List.copyOf(byId.values()), kinds, modules);
    }

    // ------------------------------------------------------------------ queries

    private static String render(Random rnd, List<String> words) {
        return switch (rnd.nextInt(7)) {
            case 0 -> camel(words);
            case 1 -> words.get(0) + camel(words.subList(1, words.size()));
            case 2 -> String.join("_", words);
            case 3 -> String.join("-", words);
            case 4 -> String.join(" ", words);
            case 5 -> String.join("_", words).toUpperCase(Locale.ROOT);
            default -> String.join(".", words);
        };
    }

    private static List<String> queries(Corpus corpus, SearchSettings settings) {
        Random rnd = new Random(SEED + corpus.label().hashCode());
        List<String> names = corpus.names();
        List<String> vocabulary = new ArrayList<>(new LinkedHashSet<>(names.stream()
                .flatMap(n -> CamelCaseTokenExpander.constituents(n).stream()).toList()));
        Set<String> out = new LinkedHashSet<>();
        while (out.size() < QUERIES_PER_CORPUS) {
            String name = pick(rnd, names);
            List<String> core = AffixStripper.domainCore(name, settings.affixPrefixes(), settings.affixSuffixes());
            List<String> words = new ArrayList<>();
            int shape = rnd.nextInt(10);
            if (shape < 3) {
                // A prefix of a real name's core, often with an affix word, so the 0.95 tier is reached.
                words.addAll(core.subList(0, 1 + rnd.nextInt(core.size())));
                if (rnd.nextBoolean()) {
                    words.add(pick(rnd, SUFFIXES));
                }
                if (rnd.nextInt(4) == 0) {
                    words.add(0, pick(rnd, PREFIXES));
                }
            } else if (shape < 5) {
                int n = 1 + rnd.nextInt(6);
                for (int i = 0; i < n; i++) {
                    words.add(pick(rnd, vocabulary));
                }
            } else if (shape < 6) {
                words.add(pick(rnd, vocabulary));
                words.add(pick(rnd, OOV));
                if (rnd.nextBoolean()) {
                    words.add(pick(rnd, vocabulary));
                }
            } else if (shape < 8) {
                out.add(rnd.nextBoolean() ? name : name.toLowerCase(Locale.ROOT));
                continue;
            } else if (shape < 9) {
                out.add(pick(rnd, PROSE));
                continue;
            } else {
                String lower = name.toLowerCase(Locale.ROOT);
                int from = rnd.nextInt(Math.max(1, lower.length() - 3));
                out.add(lower.substring(from, Math.min(lower.length(), from + 3 + rnd.nextInt(8))));
                continue;
            }
            out.add(render(rnd, words));
        }
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------ the two shapes

    /** Feature 090's shape: every unit a flat SHOULD clause. The reference, kept only here. */
    private static Query flatReference(LuceneArtifactSearch.ProbeUnits units, int k) {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (Query fixed : units.fixed()) {
            builder.add(fixed, BooleanClause.Occur.SHOULD);
        }
        for (Query wildcard : units.domainCore().subList(0, k)) {
            builder.add(wildcard, BooleanClause.Occur.SHOULD);
        }
        return builder.build();
    }

    private static Query filtered(Query candidate, List<Query> parentClauses) {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        builder.add(candidate, BooleanClause.Occur.MUST);
        for (Query clause : parentClauses) {
            builder.add(clause, BooleanClause.Occur.FILTER);
        }
        return builder.build();
    }

    private static List<Document> documents(IndexSearcher searcher, Query query) throws IOException {
        List<Document> docs = new ArrayList<>();
        for (ScoreDoc hit : searcher.search(query, Math.max(1, searcher.getIndexReader().numDocs())).scoreDocs) {
            docs.add(searcher.storedFields().document(hit.doc));
        }
        return docs;
    }

    // ------------------------------------------------------------------ the predicate (copy of probeMatches)

    private static List<String> fields(boolean name, boolean qualified) {
        List<String> fields = new ArrayList<>();
        if (name) {
            fields.add("name");
        }
        if (qualified) {
            fields.add("qualifiedName");
        }
        return fields;
    }

    private static boolean domainCoreMatch(List<String> queryCore, String artifactName, SearchSettings settings) {
        if (queryCore.isEmpty()) {
            return false;
        }
        List<String> constituents = CamelCaseTokenExpander.constituents(artifactName);
        List<String> core = AffixStripper.domainCore(artifactName, settings.affixPrefixes(), settings.affixSuffixes());
        return !core.equals(constituents) && core.containsAll(queryCore);
    }

    private static Row accept(Document document, String nq, List<String> queryCore, SearchSettings settings) {
        String id = document.get(LuceneIndexSchema.ID);
        String name = document.get(LuceneIndexSchema.NAME_NORMALIZED);
        String qualified = document.get(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED);
        if (name.equals(nq) || qualified.equals(nq)) {
            return new Row(id, 1.0, fields(name.equals(nq), qualified.equals(nq)),
                    "Deterministic identifier probe matched", List.of(nq));
        }
        if (domainCoreMatch(queryCore, document.get(LuceneIndexSchema.NAME), settings)) {
            return new Row(id, 0.95, List.of("name"), "Affix-stripped domain-core probe match", List.copyOf(queryCore));
        }
        if (!nq.isBlank() && (name.contains(nq) || qualified.contains(nq))) {
            return new Row(id, 0.85, fields(name.contains(nq), qualified.contains(nq)),
                    "Partial deterministic identifier probe matched", List.of(nq));
        }
        return null;
    }

    private static List<Row> accepted(List<Document> docs, String nq, List<String> core, SearchSettings settings) {
        return docs.stream().map(d -> accept(d, nq, core, settings)).filter(Objects::nonNull)
                .sorted(Comparator.comparingDouble(Row::score).reversed().thenComparing(Row::id))
                .toList();
    }

    // ------------------------------------------------------------------ T007

    @Test
    void theConjunctionAcceptsExactlyTheSameRowsFromAStrictlySmallerCandidateSet() throws IOException {
        int pairs = 0;
        int strictlySmaller = 0;
        int domainCoreAcceptances = 0;
        int multiConjunctAcceptances = 0;
        int oldLoads = 0;
        int newLoads = 0;
        for (Corpus corpus : List.of(javaTypes(), mixedShapes(), multiModule())) {
            LuceneArtifactSearch search = new LuceneArtifactSearch();
            search.index(corpus.artifacts(), "generation-497");
            SearchSettings settings = search.currentSettingsForTest();
            List<List<Query>> filterVariants = new ArrayList<>();
            filterVariants.add(List.of());
            filterVariants.add(List.of(new TermQuery(new Term(LuceneIndexSchema.KIND, corpus.kinds().get(0)))));
            filterVariants.add(List.of(new TermQuery(new Term(LuceneIndexSchema.MODULE,
                    corpus.modules().get(corpus.modules().size() - 1)))));
            try (DirectoryReader reader = DirectoryReader.open(search.currentDirectory())) {
                IndexSearcher searcher = new IndexSearcher(reader);
                for (String query : queries(corpus, settings)) {
                    String nq = LuceneIndexSchema.normalize(query);
                    List<String> core = AffixStripper.domainCore(query, settings.affixPrefixes(),
                            settings.affixSuffixes());
                    LuceneArtifactSearch.ProbeUnits units = search.probeUnits(nq, core);
                    int k = units.domainCore().size();
                    for (List<Query> parent : filterVariants) {
                        List<Document> before = documents(searcher, filtered(flatReference(units, k), parent));
                        List<Document> after = documents(searcher,
                                filtered(LuceneArtifactSearch.probeCandidateQuery(units, k), parent));
                        Set<String> beforeIds = ids(before);
                        Set<String> afterIds = ids(after);
                        String label = corpus.label() + " | " + query + " | " + parent;
                        assertThat(beforeIds).as("new candidates are a subset of the old: %s", label)
                                .containsAll(afterIds);
                        List<Row> rows = accepted(after, nq, core, settings);
                        assertThat(rows).as("accepted rows: %s", label)
                                .isEqualTo(accepted(before, nq, core, settings));
                        pairs++;
                        oldLoads += before.size();
                        newLoads += after.size();
                        if (afterIds.size() < beforeIds.size()) {
                            strictlySmaller++;
                        }
                        int accepted095 = (int) rows.stream().filter(r -> r.score() == 0.95).count();
                        domainCoreAcceptances += accepted095;
                        if (k >= 2) {
                            // At k = 1 the conjunction and the disjunction coincide; only k >= 2 tests it.
                            multiConjunctAcceptances += accepted095;
                        }
                    }
                }
            } finally {
                search.close();
            }
        }
        System.out.printf("497 differential: pairs=%d strictlySmaller=%d domainCoreAcceptances=%d "
                + "multiConjunct=%d loads old=%d new=%d%n", pairs, strictlySmaller, domainCoreAcceptances,
                multiConjunctAcceptances, oldLoads, newLoads);
        assertThat(pairs).isGreaterThanOrEqualTo(3 * QUERIES_PER_CORPUS * 3);
        assertThat(strictlySmaller).as("the conjunction must actually narrow somewhere").isPositive();
        assertThat(domainCoreAcceptances).as("the 0.95 tier must be reached, or the check is vacuous")
                .isPositive();
        assertThat(multiConjunctAcceptances).as("and reached through a conjunction of two or more wildcards")
                .isPositive();
    }

    /**
     * The probe's served rows, rank aside. The whole response is not compared: the frozen oracle
     * predates later BM25 changes and differs there at master's shape too (checked at T007), which
     * says nothing about this probe.
     */
    private static List<String> probeRows(List<RankedResult> rows) {
        return rows.stream().filter(r -> r.matchPhase() == MatchPhase.PROBE)
                .map(r -> r.id() + "|" + r.score() + "|" + r.matchedFields() + "|" + r.explanation() + "|"
                        + r.matchedTokens())
                .toList();
    }

    @Test
    void everyUnfilteredAndKindFilteredQueryServesTheProbeRowsTheFrozenPreChangePipelineDoes() {
        int compared = 0;
        int withProbeRows = 0;
        for (Corpus corpus : List.of(javaTypes(), mixedShapes(), multiModule())) {
            LuceneArtifactSearch search = new LuceneArtifactSearch();
            search.index(corpus.artifacts(), "generation-497");
            MultiTokenParityOracle oracle = new MultiTokenParityOracle(search.currentSettingsForTest());
            try {
                for (String query : queries(corpus, search.currentSettingsForTest())) {
                    for (String kind : new String[] {null, corpus.kinds().get(corpus.kinds().size() - 1)}) {
                        List<String> served = probeRows(search.searchCandidates(query, kind, null, DEFAULT_CONTROLS));
                        assertThat(served).as("%s | %s | kind=%s", corpus.label(), query, kind)
                                .containsExactlyElementsOf(probeRows(oracle.searchCandidates(
                                        search.currentDirectory(), query, kind, null, DEFAULT_CONTROLS)));
                        compared++;
                        withProbeRows += served.isEmpty() ? 0 : 1;
                    }
                }
            } finally {
                search.close();
            }
        }
        assertThat(compared).isEqualTo(3 * QUERIES_PER_CORPUS * 2);
        assertThat(withProbeRows).as("most queries must reach the probe, or this compares empty lists")
                .isGreaterThan(compared / 2);
    }

    private static Set<String> ids(List<Document> docs) {
        Set<String> ids = new LinkedHashSet<>();
        for (Document d : docs) {
            ids.add(d.get(LuceneIndexSchema.ID));
        }
        return ids;
    }

    // ------------------------------------------------------------------ T008 bounds (FR-004 as amended)

    private static List<QueryBound> bounds(Function<LuceneArtifactSearch.ProbeUnits, IntFunction<Query>> shape,
            int parentClauses) throws IOException {
        LuceneArtifactSearch search = LatentCapFixture.indexed();
        try (DirectoryReader reader = DirectoryReader.open(search.currentDirectory())) {
            String query = LatentCapFixture.distinctWords(LatentCapFixture.TOKENS);
            SearchSettings settings = search.currentSettingsForTest();
            List<String> core = AffixStripper.domainCore(query, settings.affixPrefixes(), settings.affixSuffixes());
            LuceneArtifactSearch.ProbeUnits units = search.probeUnits(LuceneIndexSchema.normalize(query), core);
            List<Query> parent = new ArrayList<>();
            List<String> fields = List.of(LuceneIndexSchema.TEST_SCOPE, LuceneIndexSchema.KIND,
                    LuceneIndexSchema.MODULE, LuceneIndexSchema.PRODUCER);
            for (int i = 0; i < parentClauses; i++) {
                parent.add(new TermQuery(new Term(fields.get(i), "v" + i)));
            }
            IntFunction<Query> build = shape.apply(units);
            search.searchWithinCeiling(new IndexSearcher(reader), Math.max(1, reader.numDocs()),
                    units.domainCore().size(), k -> filtered(build.apply(k), parent),
                    SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED);
            return search.recordedBoundsForTest();
        } finally {
            search.close();
        }
    }

    @Test
    void theConstructionRecordIsTheSameAndTheReCapKeepsOneMoreUnitUnderEveryParentCount() throws IOException {
        int ceiling = QueryShapeBounds.clauseCeiling();
        int cap = ceiling - 4;
        QueryBound construction = QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED,
                cap, LatentCapFixture.TOKENS - cap);
        for (int p = 0; p <= 4; p++) {
            List<QueryBound> old = bounds(u -> k -> flatReference(u, k), p);
            List<QueryBound> now = bounds(u -> k -> LuceneArtifactSearch.probeCandidateQuery(u, k), p);

            assertThat(old.get(0)).as("p=%d old construction", p).isEqualTo(construction);
            assertThat(now.get(0)).as("p=%d new construction", p).isEqualTo(construction);
            int oldRetained = Math.min(cap, ceiling - 4 - p);
            int newRetained = Math.min(cap, ceiling + 1 - 4 - p);
            assertThat(old.subList(1, old.size())).as("p=%d flat re-cap", p).isEqualTo(reCap(oldRetained, cap));
            assertThat(now.subList(1, now.size())).as("p=%d conjunction re-cap", p).isEqualTo(reCap(newRetained, cap));
        }
    }

    private static List<QueryBound> reCap(int retained, int cap) {
        return retained >= cap ? List.of() : List.of(QueryBound.capped(
                SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED, retained, cap - retained));
    }
}
