package io.effective.retrieval.index.lucene;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.TotalHits;
import org.apache.lucene.util.BytesRef;

/**
 * Feature 515 (plan D1/D2) — the piece → names map behind {@code tokenNearMisses}, built once per served
 * reader from the {@code name} keyword field's term dictionary (the distinct stored display names), and
 * the read that answers one request from it.
 *
 * <p>Only names that can ever qualify are kept: at least two constituents of length two or more
 * (FR-002(c)) and no whitespace (FR-002(d)). Pieces are {@link CamelCaseTokenExpander#constituents}, never
 * {@code split()}, which prepends the whole lowercased name. Not thread-safe on its own: the owning
 * {@link LuceneArtifactSearch} calls it under its monitor.
 */
final class TokenNearMissIndex {

    private static final int[] NONE = new int[0];

    private final IndexSearcher searcher;
    private final String[] names;
    private final Map<String, int[]> byPiece;
    private final boolean truncated;

    private TokenNearMissIndex(IndexSearcher searcher, String[] names, Map<String, int[]> byPiece,
            boolean truncated) {
        this.searcher = searcher;
        this.names = names;
        this.byPiece = byPiece;
        this.truncated = truncated;
    }

    IndexSearcher searcher() {
        return searcher;
    }

    /** Walks at most {@code maxNames} distinct names; more marks the map, and so every read, truncated. */
    static TokenNearMissIndex build(IndexSearcher searcher, int maxNames) throws IOException {
        List<String> kept = new ArrayList<>();
        Map<String, List<Integer>> ordinals = new HashMap<>();
        boolean cut = false;
        Terms terms = MultiTerms.getTerms(searcher.getIndexReader(), LuceneIndexSchema.NAME);
        if (terms != null) {
            TermsEnum it = terms.iterator();
            int visited = 0;
            for (BytesRef term = it.next(); term != null; term = it.next()) {
                if (visited++ >= maxNames) {
                    cut = true;
                    break;
                }
                String name = term.utf8ToString();
                List<String> pieces = CamelCaseTokenExpander.constituents(name);
                if (!canQualify(name, pieces)) {
                    continue;
                }
                int ordinal = kept.size();
                kept.add(name);
                for (String piece : new LinkedHashSet<>(pieces)) {
                    ordinals.computeIfAbsent(piece, unused -> new ArrayList<>()).add(ordinal);
                }
            }
        }
        Map<String, int[]> byPiece = new HashMap<>(ordinals.size() * 2);
        ordinals.forEach((piece, list) -> byPiece.put(piece, list.stream().mapToInt(Integer::intValue).toArray()));
        return new TokenNearMissIndex(searcher, kept.toArray(String[]::new), byPiece, cut);
    }

    /** FR-002(c) and (d): two pieces of length two or more, and no whitespace in the stored name. */
    private static boolean canQualify(String name, List<String> pieces) {
        if (name.chars().anyMatch(Character::isWhitespace)) {
            return false;
        }
        return pieces.stream().filter(piece -> piece.length() >= 2).distinct().limit(2).count() == 2;
    }

    /** One qualifying name with its per-name FR-003 legs (1, 2, 4). */
    private record NameRow(String name, List<String> extraTokens, boolean contiguous) {
    }

    private static final Comparator<NameRow> NAME_ORDER = Comparator
            .<NameRow>comparingInt(row -> row.extraTokens().size())
            .thenComparing(row -> !row.contiguous())
            .thenComparing(row -> row.name().toLowerCase(Locale.ROOT))
            .thenComparing(NameRow::name);

    private record Row(NameRow name, boolean member, String artifactId) {
    }

    /** FR-003, legs 1-5 in order: added pieces, contiguity, declarations first, name, artifact id. */
    private static final Comparator<Row> ROW_ORDER = Comparator
            .<Row>comparingInt(row -> row.name().extraTokens().size())
            .thenComparing(row -> !row.name().contiguous())
            .thenComparing(Row::member)
            .thenComparing(row -> row.name().name().toLowerCase(Locale.ROOT))
            .thenComparing(Row::artifactId);

    TokenNearMissHits read(String simpleName, String kindHintOrNull, int returnCap, int nameCap,
            int collectorCap) throws IOException {
        List<String> written = CamelCaseTokenExpander.constituents(simpleName);
        if (written.isEmpty()) {
            return TokenNearMissHits.EMPTY;
        }
        Set<String> query = new LinkedHashSet<>(written);
        TreeSet<Integer> candidates = new TreeSet<>();
        for (String piece : query) {
            for (int ordinal : byPiece.getOrDefault(piece, NONE)) {
                candidates.add(ordinal);
            }
        }
        List<NameRow> qualifying = new ArrayList<>();
        for (int ordinal : candidates) {
            String name = names[ordinal];
            List<String> pieces = CamelCaseTokenExpander.constituents(name);
            if (!query.containsAll(pieces)) {
                continue;
            }
            Set<String> own = new HashSet<>(pieces);
            List<String> extra = query.stream().filter(piece -> !own.contains(piece)).toList();
            qualifying.add(new NameRow(name, extra, contiguous(pieces, written)));
        }
        // Legs 1, 2 and 4 only: leg 3 needs the stored containingType, which only the fetch below reads.
        // Cutting on these legs keeps the best names (FR-005); the fetch restores the full FR-003 order.
        qualifying.sort(NAME_ORDER);
        boolean cut = truncated || qualifying.size() > nameCap;
        List<NameRow> kept = qualifying.size() > nameCap ? qualifying.subList(0, nameCap) : qualifying;
        // Diff gate (Opus I1): one name at a time, in NAME_ORDER, so the document bound is spent on the best
        // names, never on the lowest doc ids (every hit of a constant-score query ties).
        // Keyed by id, first doc wins, as the 317 read does: unmerged segments can hold one artifact twice.
        Map<String, Row> rows = new LinkedHashMap<>();
        String containingField = LuceneIndexSchema.attrField("containingType");
        int budget = collectorCap;
        NameRow previous = null;
        for (NameRow name : kept) {
            // Legs 1 and 2 lead both orders, so once the page is full, a name of a worse (leg 1, leg 2) group
            // has no row that can enter it: stopping there loses nothing, and is no cut.
            if (rows.size() >= returnCap && previous != null && !sameGroup(previous, name)) {
                break;
            }
            if (budget <= 0) {
                cut = true;
                break;
            }
            BooleanQuery.Builder builder = new BooleanQuery.Builder();
            builder.add(new TermQuery(new Term(LuceneIndexSchema.NAME, name.name())), BooleanClause.Occur.MUST);
            if (kindHintOrNull != null && !kindHintOrNull.isBlank()) {
                builder.add(new TermQuery(new Term(LuceneIndexSchema.KIND, kindHintOrNull)), BooleanClause.Occur.MUST);
            }
            TopDocs docs = searcher.search(builder.build(), budget);
            budget -= docs.scoreDocs.length;
            for (ScoreDoc scoreDoc : docs.scoreDocs) {
                Document document = searcher.storedFields().document(scoreDoc.doc);
                String id = document.get(LuceneIndexSchema.ID);
                if (id == null) {
                    continue;
                }
                String containing = document.get(containingField);
                rows.putIfAbsent(id, new Row(name, containing != null && !containing.isBlank(), id));
            }
            if (docs.totalHits.value() > docs.scoreDocs.length
                    || docs.totalHits.relation() == TotalHits.Relation.GREATER_THAN_OR_EQUAL_TO) {
                cut = true;
                break;
            }
            previous = name;
        }
        List<TokenNearMissCandidate> out = rows.values().stream()
                .sorted(ROW_ORDER)
                .limit(returnCap)
                .map(row -> new TokenNearMissCandidate(row.name().name(), row.artifactId(), row.name().extraTokens()))
                .toList();
        return new TokenNearMissHits(out, cut);
    }

    /** FR-003 legs 1 and 2 tie: the same number of added pieces, and both contiguous or both not. */
    private static boolean sameGroup(NameRow left, NameRow right) {
        return left.extraTokens().size() == right.extraTokens().size() && left.contiguous() == right.contiguous();
    }

    /** FR-003 leg 2: {@code pieces} occurs as a contiguous run of {@code written}, piece by piece. */
    static boolean contiguous(List<String> pieces, List<String> written) {
        return java.util.Collections.indexOfSubList(written, pieces) >= 0;
    }
}
