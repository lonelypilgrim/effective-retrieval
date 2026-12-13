package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentMatchEvidence;
import io.effective.retrieval.core.api.model.ContentMatchRole;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.TestScope;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.RegexpQuery;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.WildcardQuery;
import org.apache.lucene.store.Directory;
import org.apache.lucene.util.automaton.RegExp;

/**
 * Feature 196 (T004, FR-009 — the 181 pattern): the FROZEN test-scope parity oracle.
 *
 * <p>A faithful transcription of the PRE-196 {@code LuceneArtifactSearch} read path — most
 * importantly {@code multiTokenProbe} (:700-801), {@code containingTypeJoin} (:814-869) and
 * {@code containsAllNonLeadingTokens} (:1039-1049) plus every helper they feed
 * ({@code rank}/{@code result}/{@code candidateOrder}/{@code withFilters}/phase methods), executed
 * with the pre-change "fresh {@link DirectoryReader} per query" discipline over the SAME live
 * {@link Directory} the production instance serves (via the package-private
 * {@code currentDirectory()} test seam).
 *
 * <p>FROZEN: this class MUST NOT be updated when the production multi-word path is optimized —
 * it IS the byte-identity referee. It is validated against the UNCHANGED production path first
 * (T005, green pre-change) which proves the transcription before any optimization lands.
 *
 * <p>Deliberately reused (NOT transcribed) because they are outside the L5 change surface and
 * pure: {@link MemberQueryRanker}, {@link AffixStripper}, {@link CamelCaseTokenExpander},
 * {@link LuceneIndexSchema} constants/normalize, {@code LuceneArtifactSearch.globToLuceneRegex}
 * (static, untouched). The legacy {@code db.table:} fast path is NOT transcribed: the corpus
 * contains no legacy id query, and the oracle throws if one ever reaches it (loud, not silent).
 */
final class MultiTokenParityOracle {

    private static final Set<String> MEMBER_KINDS =
            Set.of("java.method", "java.constructor", "test.junit.method");

    /** Feature 297: expose the frozen member-kind set for parity assertions against production. */
    static Set<String> memberKindsForParity() {
        return MEMBER_KINDS;
    }

    private final Analyzer analyzer = new StandardAnalyzer();
    private final SearchSettings settings;

    MultiTokenParityOracle() {
        this(SearchSettings.DEFAULT);
    }

    MultiTokenParityOracle(SearchSettings settings) {
        this.settings = settings;
    }

    List<RankedResult> searchCandidates(
            Directory directory,
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls
    ) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        if (!hasIndex(directory)) {
            return List.of();
        }
        RetrievalControls effective = controls == null ? RetrievalControls.defaults() : controls;
        QueryFilters filters = mergeKindFilter(kindFilter, effective.queryFilters());
        String normalizedQuery = LuceneIndexSchema.normalize(query);
        Set<String> kindSet = filters.kindFilter();
        if (isLegacyDatabaseTableId(query) && (kindSet.isEmpty() || kindSet.contains("db.table"))) {
            throw new UnsupportedOperationException(
                    "Parity oracle: the corpus must not contain legacy db.table queries (" + query + ")");
        }
        try (DirectoryReader reader = DirectoryReader.open(directory)) {
            IndexSearcher searcher = new IndexSearcher(reader);
            double derankingFactor = settings.testDerankingFactor();
            List<String> queryDomainCore = AffixStripper.domainCore(query,
                    settings.affixPrefixes(), settings.affixSuffixes());
            List<SearchPhaseResult> candidates = new ArrayList<>();
            candidates.addAll(exactMatches(searcher, normalizedQuery, filters, moduleFilter, derankingFactor));
            candidates.addAll(probeMatches(searcher, normalizedQuery, filters, moduleFilter, derankingFactor,
                    queryDomainCore, settings.affixPrefixes(), settings.affixSuffixes()));
            candidates.addAll(contentMatches(searcher, normalizedQuery, filters, moduleFilter, derankingFactor));
            List<String> queryTokens = whitespaceTokens(normalizedQuery);
            if (queryTokens.size() >= 2) {
                List<String> leadingTokenSplits = caseAwareLeadingSplits(query);
                List<SearchPhaseResult> multiToken = multiTokenProbe(searcher, queryTokens, leadingTokenSplits,
                        filters, moduleFilter, derankingFactor);
                if (!multiToken.isEmpty()) {
                    candidates.addAll(multiToken);
                    return rank(candidates, effective);
                }
            }
            candidates.addAll(bm25Matches(searcher, query, filters, moduleFilter, effective.bm25MaxCandidates(),
                    derankingFactor, settings.fieldWeights()));
            return rank(candidates, effective);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to search Lucene artifact index", ex);
        }
    }

    // ------------------------------------------------------------------ phases (frozen copies)

    private List<SearchPhaseResult> exactMatches(
            IndexSearcher searcher,
            String normalizedQuery,
            QueryFilters filters,
            String moduleFilter,
            double derankingFactor
    ) throws IOException {
        Query query = withFilters(new TermQuery(new Term(LuceneIndexSchema.ID_NORMALIZED, normalizedQuery)),
                filters, moduleFilter);
        TopDocs docs = searcher.search(query, 1);
        List<SearchPhaseResult> matches = new ArrayList<>();
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            matches.add(result(document, MatchPhase.EXACT, 1.0, List.of("id"), "Exact artifact ID match",
                    derankingFactor, List.of(normalizedQuery)));
        }
        return matches;
    }

    private List<SearchPhaseResult> probeMatches(
            IndexSearcher searcher,
            String normalizedQuery,
            QueryFilters filters,
            String moduleFilter,
            double derankingFactor,
            List<String> queryDomainCore,
            List<String> affixPrefixes,
            List<String> affixSuffixes
    ) throws IOException {
        List<SearchPhaseResult> exact = new ArrayList<>();
        List<SearchPhaseResult> partial = new ArrayList<>();
        TopDocs docs = searcher.search(
                withFilters(probeCandidateQuery(normalizedQuery, queryDomainCore), filters, moduleFilter),
                Math.max(1, searcher.getIndexReader().numDocs()));
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            String name = document.get(LuceneIndexSchema.NAME_NORMALIZED);
            String qualifiedName = document.get(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED);
            boolean exactName = name.equals(normalizedQuery);
            boolean exactQualifiedName = qualifiedName.equals(normalizedQuery);
            if (exactName || exactQualifiedName) {
                exact.add(result(document, MatchPhase.PROBE, 1.0,
                        matchedFields(exactName, exactQualifiedName), "Deterministic identifier probe matched",
                        derankingFactor, List.of(normalizedQuery)));
            } else if (isDomainCoreMatch(queryDomainCore, document.get(LuceneIndexSchema.NAME),
                    affixPrefixes, affixSuffixes)) {
                partial.add(result(document, MatchPhase.PROBE, 0.95,
                        List.of("name"), "Affix-stripped domain-core probe match",
                        derankingFactor, List.copyOf(queryDomainCore)));
            } else if (!normalizedQuery.isBlank()
                    && (name.contains(normalizedQuery) || qualifiedName.contains(normalizedQuery))) {
                partial.add(result(document, MatchPhase.PROBE, 0.85,
                        matchedFields(name.contains(normalizedQuery), qualifiedName.contains(normalizedQuery)),
                        "Partial deterministic identifier probe matched", derankingFactor,
                        List.of(normalizedQuery)));
            }
        }
        exact.sort(candidateOrder());
        partial.sort(candidateOrder());
        exact.addAll(partial);
        return exact;
    }

    private Query probeCandidateQuery(String normalizedQuery, List<String> queryDomainCore) {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        String escapedQuery = escapeWildcard(normalizedQuery);
        builder.add(new TermQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED, normalizedQuery)),
                BooleanClause.Occur.SHOULD);
        builder.add(new TermQuery(new Term(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED, normalizedQuery)),
                BooleanClause.Occur.SHOULD);
        builder.add(new WildcardQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED,
                "*" + escapedQuery + "*")), BooleanClause.Occur.SHOULD);
        builder.add(new WildcardQuery(new Term(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED,
                "*" + escapedQuery + "*")), BooleanClause.Occur.SHOULD);
        Set<String> domainCoreTerms = new LinkedHashSet<>(queryDomainCore);
        for (String token : domainCoreTerms) {
            if (token == null || token.isEmpty()) {
                continue;
            }
            builder.add(new WildcardQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED,
                    "*" + escapeWildcard(token) + "*")), BooleanClause.Occur.SHOULD);
        }
        return builder.build();
    }

    private boolean isDomainCoreMatch(List<String> queryDomainCore, String artifactName,
            List<String> affixPrefixes, List<String> affixSuffixes) {
        if (queryDomainCore.isEmpty()) {
            return false;
        }
        List<String> constituents = CamelCaseTokenExpander.constituents(artifactName);
        List<String> core = AffixStripper.domainCore(artifactName, affixPrefixes, affixSuffixes);
        if (core.equals(constituents)) {
            return false;
        }
        return core.containsAll(queryDomainCore);
    }

    private List<SearchPhaseResult> multiTokenProbe(
            IndexSearcher searcher,
            List<String> queryTokens,
            List<String> leadingTokenSplits,
            QueryFilters filters,
            String moduleFilter,
            double derankingFactor
    ) throws IOException {
        String leadingToken = queryTokens.get(0);
        String memberToken = queryTokens.get(queryTokens.size() - 1);
        Set<String> nonLeadingTokens = new LinkedHashSet<>(queryTokens.subList(1, queryTokens.size()));
        List<SearchPhaseResult> exact = new ArrayList<>();
        List<SearchPhaseResult> partial = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();
        List<String> queryMatchedTokens = new ArrayList<>(queryTokens);

        Query exactQuery = withFilters(
                new TermQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED, leadingToken)),
                filters, moduleFilter);
        TopDocs exactDocs = searcher.search(exactQuery, Math.max(1, searcher.getIndexReader().numDocs()));
        for (ScoreDoc scoreDoc : exactDocs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            if (!containsAllNonLeadingTokens(document, nonLeadingTokens)) {
                continue;
            }
            if (seenIds.add(document.get(LuceneIndexSchema.ID))) {
                exact.add(result(document, MatchPhase.PROBE, 1.0,
                        List.of("nameNormalized", "searchableText"),
                        "Multi-token structural probe exact-name match", derankingFactor,
                        queryMatchedTokens));
            }
        }

        List<String> leadingProbeTerms = new ArrayList<>();
        leadingProbeTerms.add(leadingToken);
        for (String split : leadingTokenSplits) {
            if (split.length() >= 2 && !split.equals(leadingToken) && !leadingProbeTerms.contains(split)) {
                leadingProbeTerms.add(split);
            }
        }
        for (String probeTerm : leadingProbeTerms) {
            Query containsQuery = withFilters(
                    new WildcardQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED,
                            "*" + escapeWildcard(probeTerm) + "*")),
                    filters, moduleFilter);
            TopDocs containsDocs = searcher.search(containsQuery, Math.max(1, searcher.getIndexReader().numDocs()));
            for (ScoreDoc scoreDoc : containsDocs.scoreDocs) {
                Document document = searcher.storedFields().document(scoreDoc.doc);
                String nameNormalized = document.get(LuceneIndexSchema.NAME_NORMALIZED);
                if (nameNormalized.equals(leadingToken)) {
                    continue;
                }
                if (!containsAllNonLeadingTokens(document, nonLeadingTokens)) {
                    continue;
                }
                if (seenIds.add(document.get(LuceneIndexSchema.ID))) {
                    List<String> matchedTokens = new ArrayList<>(queryMatchedTokens);
                    if (!probeTerm.equals(leadingToken) && !matchedTokens.contains(probeTerm)) {
                        matchedTokens.add(probeTerm);
                    }
                    MemberQueryRanker.MemberCandidate candidate = MemberQueryRanker.MemberCandidate.from(
                            document.get(LuceneIndexSchema.ID),
                            document.get(LuceneIndexSchema.ID_NORMALIZED),
                            nameNormalized,
                            document.get(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED),
                            document.get(LuceneIndexSchema.SOURCE_LOCATION));
                    MemberQueryRanker.MemberRankScore ladder = MemberQueryRanker.score(
                            new MemberQueryRanker.MemberQuery(leadingToken, memberToken), candidate);
                    partial.add(result(document, MatchPhase.PROBE, ladder.score(),
                            List.of("nameNormalized", "searchableText"),
                            ladder.explanation(), derankingFactor, matchedTokens));
                }
            }
        }

        Set<String> intermediateTokens =
                new LinkedHashSet<>(queryTokens.subList(1, queryTokens.size() - 1));
        containingTypeJoin(searcher, leadingToken, memberToken, intermediateTokens, filters,
                moduleFilter, derankingFactor, queryMatchedTokens, seenIds, partial);

        exact.sort(candidateOrder());
        partial.sort(candidateOrder());
        exact.addAll(partial);
        return exact;
    }

    private void containingTypeJoin(
            IndexSearcher searcher,
            String leadingToken,
            String memberToken,
            Set<String> intermediateTokens,
            QueryFilters filters,
            String moduleFilter,
            double derankingFactor,
            List<String> queryMatchedTokens,
            Set<String> seenIds,
            List<SearchPhaseResult> partial
    ) throws IOException {
        if (leadingToken.isBlank() || memberToken.isBlank()) {
            return;
        }
        BooleanQuery.Builder memberKindOr = new BooleanQuery.Builder();
        for (String kind : MEMBER_KINDS) {
            memberKindOr.add(new TermQuery(new Term(LuceneIndexSchema.KIND, kind)),
                    BooleanClause.Occur.SHOULD);
        }
        BooleanQuery.Builder base = new BooleanQuery.Builder();
        base.add(new WildcardQuery(new Term(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED,
                "*" + escapeWildcard(leadingToken) + "*")), BooleanClause.Occur.MUST);
        base.add(memberKindOr.build(), BooleanClause.Occur.FILTER);
        Query joinQuery = withFilters(base.build(), filters, moduleFilter);
        TopDocs docs = searcher.search(joinQuery, Math.max(1, searcher.getIndexReader().numDocs()));
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            String id = document.get(LuceneIndexSchema.ID);
            if (seenIds.contains(id)) {
                continue;
            }
            MemberQueryRanker.MemberCandidate candidate = MemberQueryRanker.MemberCandidate.from(
                    id,
                    document.get(LuceneIndexSchema.ID_NORMALIZED),
                    document.get(LuceneIndexSchema.NAME_NORMALIZED),
                    document.get(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED),
                    document.get(LuceneIndexSchema.SOURCE_LOCATION));
            MemberQueryRanker.MemberRankScore ladder = MemberQueryRanker.score(
                    new MemberQueryRanker.MemberQuery(leadingToken, memberToken), candidate);
            if (!isAcceptedJoinTier(ladder)) {
                continue;
            }
            if (!containsAllNonLeadingTokens(document, intermediateTokens)) {
                continue;
            }
            if (seenIds.add(id)) {
                List<String> matchedTokens = new ArrayList<>(queryMatchedTokens);
                partial.add(result(document, MatchPhase.PROBE, ladder.score(),
                        List.of("nameNormalized", "searchableText"),
                        ladder.explanation(), derankingFactor, matchedTokens));
            }
        }
    }

    private static boolean isAcceptedJoinTier(MemberQueryRanker.MemberRankScore ladder) {
        boolean typeOk = ladder.typeTier() == MemberQueryRanker.TypeTier.EXACT
                || ladder.typeTier() == MemberQueryRanker.TypeTier.PREFIX
                || ladder.typeTier() == MemberQueryRanker.TypeTier.CONTAINS;
        boolean memberOk = ladder.memberTier() == MemberQueryRanker.MemberTier.EXACT
                || ladder.memberTier() == MemberQueryRanker.MemberTier.PREFIX
                || ladder.memberTier() == MemberQueryRanker.MemberTier.CONTAINS;
        return typeOk && memberOk;
    }

    private List<SearchPhaseResult> contentMatches(
            IndexSearcher searcher,
            String normalizedQuery,
            QueryFilters filters,
            String moduleFilter,
            double derankingFactor
    ) throws IOException {
        Set<String> queryTokens = new LinkedHashSet<>(whitespaceTokens(normalizedQuery));
        if (queryTokens.isEmpty()) {
            return List.of();
        }
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (String token : queryTokens) {
            builder.add(new TermQuery(new Term(LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED, token)),
                    BooleanClause.Occur.SHOULD);
        }
        TopDocs docs = searcher.search(withFilters(builder.build(), filters, moduleFilter),
                Math.max(1, searcher.getIndexReader().numDocs()));
        List<SearchPhaseResult> matches = new ArrayList<>();
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            List<String> matchedValues = new ArrayList<>();
            for (String value : document.getValues(LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED)) {
                if (queryTokens.contains(value)) {
                    matchedValues.add(value);
                }
            }
            if (matchedValues.isEmpty()) {
                continue;
            }
            matchedValues.sort(Comparator.naturalOrder());
            Set<String> definingTokens = new HashSet<>(
                    List.of(document.getValues(LuceneIndexSchema.DEFINING_CONTENT_TOKEN_NORMALIZED)));
            ContentSourceStatus sourceStatus = contentSourceStatus(document.get(LuceneIndexSchema.CONTENT_SOURCE_STATUS));
            ContentMatchEvidence contentMatch = classifyContentMatch(matchedValues, definingTokens, sourceStatus);
            matches.add(result(document, MatchPhase.CONTENT, 1.0, List.of("contentToken"),
                    "Deterministic structured-content token match", derankingFactor,
                    List.copyOf(matchedValues)).withContentMatch(contentMatch));
        }
        matches.sort(candidateOrder());
        return matches;
    }

    private static ContentMatchEvidence classifyContentMatch(
            List<String> matchedValues,
            Set<String> definingTokens,
            ContentSourceStatus sourceStatus
    ) {
        for (String value : matchedValues) {
            if (definingTokens.contains(value)) {
                return new ContentMatchEvidence(ContentMatchRole.DEFINES, value, sourceStatus);
            }
        }
        return new ContentMatchEvidence(ContentMatchRole.REFERENCES, matchedValues.get(0), sourceStatus);
    }

    private List<SearchPhaseResult> bm25Matches(
            IndexSearcher searcher,
            String query,
            QueryFilters filters,
            String moduleFilter,
            int maxCandidates,
            double derankingFactor,
            SearchSettings.FieldWeights weights
    ) throws IOException {
        List<String> analyzerTokens = tokens(query);
        if (analyzerTokens.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> issuedTokens = new LinkedHashSet<>(analyzerTokens);
        for (String expanded : CamelCaseTokenExpander.expandQuery(query)) {
            if (expanded.length() >= 2) {
                issuedTokens.add(expanded);
            }
        }
        List<String> matchedTokens = List.copyOf(issuedTokens);
        BooleanQuery text = buildBm25FieldQuery(matchedTokens, weights);
        TopDocs docs = searcher.search(withFilters(text, filters, moduleFilter), maxCandidates);
        float maxScore = 0.0f;
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            maxScore = Math.max(maxScore, scoreDoc.score);
        }
        List<SearchPhaseResult> matches = new ArrayList<>();
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            double normalized = maxScore <= 0.0f ? 0.0 : scoreDoc.score / maxScore;
            matches.add(result(document, MatchPhase.BM25, normalized, List.of("searchableText"),
                    "Query-local BM25 text match", derankingFactor, matchedTokens));
        }
        return matches;
    }

    private static BooleanQuery buildBm25FieldQuery(List<String> issuedTokens, SearchSettings.FieldWeights weights) {
        BooleanQuery.Builder text = new BooleanQuery.Builder();
        for (String token : issuedTokens) {
            addWeightedClause(text, LuceneIndexSchema.HEADING_TEXT, token, weights.heading());
            addWeightedClause(text, LuceneIndexSchema.BODY_TEXT, token, weights.body());
            addWeightedClause(text, LuceneIndexSchema.CODE_REFS_TEXT, token, weights.codeRefs());
        }
        return text.build();
    }

    private static void addWeightedClause(BooleanQuery.Builder builder, String field, String token, double weight) {
        builder.add(new BoostQuery(new TermQuery(new Term(field, token)), (float) weight),
                BooleanClause.Occur.SHOULD);
    }

    private boolean containsAllNonLeadingTokens(Document document, Set<String> tokens) throws IOException {
        if (tokens.isEmpty()) {
            return true;
        }
        String searchableText = document.get(LuceneIndexSchema.SEARCHABLE_TEXT);
        if (searchableText == null || searchableText.isEmpty()) {
            return false;
        }
        Set<String> presentTokens = new LinkedHashSet<>(tokens(searchableText));
        return presentTokens.containsAll(tokens);
    }

    // ------------------------------------------------------------------ helpers (frozen copies)

    private static List<String> caseAwareLeadingSplits(String originalQuery) {
        if (originalQuery == null || originalQuery.isBlank()) {
            return List.of();
        }
        String first = originalQuery.trim().split("\\s+")[0];
        return CamelCaseTokenExpander.split(first);
    }

    private static String escapeWildcard(String token) {
        StringBuilder builder = new StringBuilder(token.length());
        for (int index = 0; index < token.length(); index++) {
            char ch = token.charAt(index);
            if (ch == '*' || ch == '?' || ch == '\\') {
                builder.append('\\');
            }
            builder.append(ch);
        }
        return builder.toString();
    }

    private static List<String> whitespaceTokens(String normalizedQuery) {
        if (normalizedQuery == null || normalizedQuery.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        for (String token : normalizedQuery.trim().split("\\s+")) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private List<RankedResult> rank(List<SearchPhaseResult> candidates, RetrievalControls controls) {
        Map<String, SearchPhaseResult> collapsed = new LinkedHashMap<>();
        candidates.stream().sorted(candidateOrder()).forEach(candidate -> collapsed.putIfAbsent(candidate.artifactId(), candidate));
        List<SearchPhaseResult> sorted = collapsed.values().stream()
                .filter(candidate -> candidate.normalizedScore() >= controls.minScore())
                .sorted(candidateOrder())
                .toList();
        List<RankedResult> ranked = new ArrayList<>();
        for (int index = 0; index < sorted.size(); index++) {
            SearchPhaseResult candidate = sorted.get(index);
            ranked.add(new RankedResult(candidate.artifactId(), candidate.artifactId(), candidate.name(),
                    candidate.qualifiedName(), candidate.phase(), index + 1, candidate.normalizedScore(),
                    candidate.matchedFields(), candidate.sourceLocation(), candidate.evidenceAvailable(),
                    candidate.explanation(), candidate.confidence(), candidate.matchedTokens(),
                    candidate.kind(), candidate.module(), candidate.moduleSource(), candidate.location(),
                    candidate.contentMatch()));
        }
        return ranked;
    }

    private SearchPhaseResult result(
            Document document,
            MatchPhase phase,
            double score,
            List<String> matchedFields,
            String explanation,
            double derankingFactor,
            List<String> matchedTokens
    ) {
        String sourceLocation = document.get(LuceneIndexSchema.SOURCE_LOCATION);
        double finalScore = applyDeranking(score, document, derankingFactor);
        String kind = document.get(LuceneIndexSchema.KIND);
        String module = document.get(LuceneIndexSchema.MODULE);
        ModuleSource moduleSource = "root".equals(module) ? ModuleSource.DEFAULTED : ModuleSource.DECLARED;
        SourceLocation location = readLocation(document);
        return new SearchPhaseResult(
                document.get(LuceneIndexSchema.ID),
                document.get(LuceneIndexSchema.NAME),
                document.get(LuceneIndexSchema.QUALIFIED_NAME),
                phase,
                Math.max(0.0, Math.min(1.0, finalScore)),
                matchedFields,
                sourceLocation,
                sourceLocation != null && !sourceLocation.isBlank(),
                explanation,
                confidence(document.get(LuceneIndexSchema.CONFIDENCE)),
                matchedTokens,
                kind,
                module,
                moduleSource,
                location,
                null,
                null);
    }

    private static SourceLocation readLocation(Document document) {
        String rawPrecision = document.get(LuceneIndexSchema.RANGE_PRECISION);
        String rawSource = document.get(LuceneIndexSchema.COORDINATE_SOURCE);
        if (rawPrecision == null || rawPrecision.isBlank()
                || rawSource == null || rawSource.isBlank()) {
            return new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);
        }
        RangePrecision precision;
        CoordinateSource coordinateSource;
        try {
            precision = RangePrecision.valueOf(rawPrecision);
            coordinateSource = CoordinateSource.valueOf(rawSource);
        } catch (IllegalArgumentException ex) {
            return new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);
        }
        String path = document.get(LuceneIndexSchema.PATH_RELATIVE);
        if (path != null && path.isBlank()) {
            path = null;
        }
        String rawStart = document.get(LuceneIndexSchema.START_LINE);
        String rawEnd = document.get(LuceneIndexSchema.END_LINE);
        Integer startLine = parseLineNumber(rawStart);
        Integer endLine = parseLineNumber(rawEnd);
        try {
            return new SourceLocation(path, startLine, endLine, precision, coordinateSource);
        } catch (IllegalArgumentException ex) {
            return new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);
        }
    }

    private static Integer parseLineNumber(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static double applyDeranking(double rawScore, Document document, double factor) {
        String testScope = document.get(LuceneIndexSchema.TEST_SCOPE);
        if (testScope == null || !testScope.equals("true")) {
            return rawScore;
        }
        return rawScore * factor;
    }

    private static QueryFilters mergeKindFilter(String positionalKindFilter, QueryFilters filters) {
        QueryFilters base = filters == null ? QueryFilters.empty() : filters;
        if (positionalKindFilter == null || positionalKindFilter.isBlank()) {
            return base;
        }
        LinkedHashSet<String> kinds = new LinkedHashSet<>(base.kindFilter());
        kinds.add(positionalKindFilter.trim());
        return new QueryFilters(kinds, base.producerFilter(), base.requiredTokens(),
                base.prohibitedTokens(), base.testScope(), base.pathFilter());
    }

    private Query withFilters(Query query, QueryFilters filters, String moduleFilter) {
        QueryFilters effective = filters == null ? QueryFilters.empty() : filters;
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        builder.add(query, BooleanClause.Occur.MUST);
        addOrFilter(builder, LuceneIndexSchema.KIND, effective.kindFilter());
        addOrFilter(builder, LuceneIndexSchema.PRODUCER, effective.producerFilter());
        for (String token : effective.requiredTokens()) {
            Query clause = identifierTokenClause(token);
            if (clause != null) {
                builder.add(clause, BooleanClause.Occur.FILTER);
            }
        }
        for (String token : effective.prohibitedTokens()) {
            Query clause = identifierTokenClause(token);
            if (clause != null) {
                builder.add(clause, BooleanClause.Occur.MUST_NOT);
            }
        }
        if (effective.testScope() == TestScope.PROD) {
            builder.add(new TermQuery(new Term(LuceneIndexSchema.TEST_SCOPE, "false")), BooleanClause.Occur.FILTER);
        } else if (effective.testScope() == TestScope.TEST) {
            builder.add(new TermQuery(new Term(LuceneIndexSchema.TEST_SCOPE, "true")), BooleanClause.Occur.FILTER);
        }
        if (moduleFilter != null && !moduleFilter.isBlank()) {
            builder.add(new TermQuery(new Term(LuceneIndexSchema.MODULE, moduleFilter)), BooleanClause.Occur.FILTER);
        }
        addPathFilter(builder, effective.pathFilter());
        return builder.build();
    }

    private static void addPathFilter(BooleanQuery.Builder builder, Set<String> pathFilter) {
        if (pathFilter == null || pathFilter.isEmpty()) {
            return;
        }
        BooleanQuery.Builder or = new BooleanQuery.Builder();
        for (String glob : pathFilter) {
            // Reuses the production static translator — it is OUTSIDE the L5 change surface.
            String regex = LuceneArtifactSearch.globToLuceneRegex(glob);
            or.add(new RegexpQuery(new Term(LuceneIndexSchema.SOURCE_LOCATION, regex), RegExp.NONE),
                    BooleanClause.Occur.SHOULD);
        }
        builder.add(or.build(), BooleanClause.Occur.FILTER);
    }

    private static void addOrFilter(BooleanQuery.Builder builder, String field, Set<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        BooleanQuery.Builder or = new BooleanQuery.Builder();
        for (String value : values) {
            or.add(new TermQuery(new Term(field, value)), BooleanClause.Occur.SHOULD);
        }
        builder.add(or.build(), BooleanClause.Occur.FILTER);
    }

    private Query identifierTokenClause(String rawToken) {
        List<String> analyzerTerms;
        try {
            analyzerTerms = tokens(rawToken);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to analyze filter token", ex);
        }
        if (analyzerTerms.isEmpty()) {
            return null;
        }
        BooleanQuery.Builder nested = new BooleanQuery.Builder();
        BooleanQuery.Builder textAnd = new BooleanQuery.Builder();
        for (String term : analyzerTerms) {
            textAnd.add(new TermQuery(new Term(LuceneIndexSchema.SEARCHABLE_TEXT, term)),
                    BooleanClause.Occur.MUST);
        }
        nested.add(textAnd.build(), BooleanClause.Occur.SHOULD);
        String wildcard = "*" + escapeWildcard(LuceneIndexSchema.normalize(rawToken)) + "*";
        nested.add(new WildcardQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED, wildcard)),
                BooleanClause.Occur.SHOULD);
        nested.add(new WildcardQuery(new Term(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED, wildcard)),
                BooleanClause.Occur.SHOULD);
        return nested.build();
    }

    private List<String> matchedFields(boolean name, boolean qualifiedName) {
        List<String> fields = new ArrayList<>();
        if (name) {
            fields.add("name");
        }
        if (qualifiedName) {
            fields.add("qualifiedName");
        }
        return fields;
    }

    private List<String> tokens(String query) throws IOException {
        List<String> tokens = new ArrayList<>();
        try (TokenStream stream = analyzer.tokenStream(LuceneIndexSchema.SEARCHABLE_TEXT, new StringReader(query))) {
            CharTermAttribute term = stream.addAttribute(CharTermAttribute.class);
            stream.reset();
            while (stream.incrementToken()) {
                tokens.add(term.toString());
            }
            stream.end();
        }
        return tokens;
    }

    private boolean hasIndex(Directory directory) {
        try {
            return DirectoryReader.indexExists(directory);
        } catch (IOException ex) {
            return false;
        }
    }

    private Confidence confidence(String value) {
        if (value == null || value.isBlank()) {
            return Confidence.HEURISTIC;
        }
        try {
            return Confidence.valueOf(value);
        } catch (IllegalArgumentException ex) {
            return Confidence.HEURISTIC;
        }
    }

    private Comparator<SearchPhaseResult> candidateOrder() {
        return Comparator
                .comparingInt((SearchPhaseResult candidate) -> phaseOrder(candidate.phase()))
                .thenComparing(SearchPhaseResult::normalizedScore, Comparator.reverseOrder())
                .thenComparingInt(candidate -> fieldOrder(candidate.matchedFields()))
                .thenComparingInt(candidate -> roleOrder(candidate.contentMatch()))
                .thenComparingInt(candidate -> sourceStatusOrder(candidate.contentMatch()))
                .thenComparing(SearchPhaseResult::artifactId);
    }

    private int roleOrder(ContentMatchEvidence contentMatch) {
        return contentMatch != null && contentMatch.role() == ContentMatchRole.REFERENCES ? 1 : 0;
    }

    private int sourceStatusOrder(ContentMatchEvidence contentMatch) {
        if (contentMatch == null) {
            return 0;
        }
        return switch (contentMatch.sourceStatus()) {
            case PRIMARY -> 0;
            case UNSPECIFIED -> 1;
            case GENERATED -> 2;
        };
    }

    private static ContentSourceStatus contentSourceStatus(String value) {
        if (value == null || value.isBlank()) {
            return ContentSourceStatus.UNSPECIFIED;
        }
        try {
            return ContentSourceStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return ContentSourceStatus.UNSPECIFIED;
        }
    }

    private int phaseOrder(MatchPhase phase) {
        return switch (phase) {
            case EXACT -> 0;
            case PROBE -> 1;
            case CONTENT -> 2;
            case BM25 -> 3;
            case GRAPH -> 4;
        };
    }

    private int fieldOrder(List<String> fields) {
        if (fields.contains("id")) {
            return 0;
        }
        if (fields.contains("name")) {
            return 1;
        }
        if (fields.contains("qualifiedName")) {
            return 2;
        }
        if (fields.contains("contentToken")) {
            return 3;
        }
        return 4;
    }

    private boolean isLegacyDatabaseTableId(String value) {
        String normalized = value == null ? "" : value.trim();
        return normalized.startsWith("db.table:") && !normalized.startsWith("db.table:catalog=");
    }
}
