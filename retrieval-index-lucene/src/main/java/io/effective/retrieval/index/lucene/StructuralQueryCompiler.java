package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.structural.KindGlobs;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate;
import java.util.List;
import java.util.Set;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.WildcardQuery;

/**
 * Feature 272 — compiles a structural predicate into a Lucene {@link Query}, keeping Lucene types
 * confined to this module (the predicate tree itself lives in core-api). Increment 1 implements ONLY
 * leaf compilation; {@code And}/{@code Or} composition + kind-glob disjunction land in Increment 2,
 * which will extend this compiler at the seam left by {@link #compileLeaf(String, String)}.
 *
 * <p>Leaf rules (E7):
 * <ul>
 *   <li>{@code Leaf("kind", k)} -> {@code TermQuery(KIND, k)} (a kind-glob disjunction is Increment 2);</li>
 *   <li>{@code Leaf(attr, glob)} -> {@code WildcardQuery(attr.<attr>, glob)} when the value carries a
 *       {@code *}/{@code ?} metacharacter, else a faster exact {@code TermQuery(attr.<attr>, value)}.</li>
 * </ul>
 *
 * The {@code attr.<attr>} field name comes from the NORMATIVE {@link LuceneIndexSchema#attrField(String)}
 * helper — the same rule the indexer uses, so the queried field and the indexed field can never drift.
 */
final class StructuralQueryCompiler {

    /** The reserved leaf key that names the artifact kind. */
    static final String KIND_KEY = "kind";

    private StructuralQueryCompiler() {
    }

    /**
     * Increment 2 — compile a full {@link StructuralPredicate} tree into a Lucene {@link Query}:
     * <ul>
     *   <li>{@code And} -> {@link BooleanQuery} with {@code MUST} clauses;</li>
     *   <li>{@code Or} -> {@link BooleanQuery} with {@code SHOULD} clauses + {@code minimumNumberShouldMatch(1)};</li>
     *   <li>{@code Leaf("kind", glob)} -> a {@code TermQuery} for a literal/single-kind glob, else the
     *       {@code SHOULD} disjunction of the registered kinds matching the glob (the kind universe is the
     *       passed registered-kind set — the SAME universe the validator uses, via {@link KindGlobs});</li>
     *   <li>{@code Leaf(attr, glob)} -> {@code WildcardQuery}/{@code TermQuery} per {@link #compileLeaf}.</li>
     * </ul>
     * A {@code kind} glob that matches NO registered kind compiles to a {@link MatchNoDocsQuery} (an
     * honest zero — the validator independently rejects an unsatisfiable conjunctive intersection, but a
     * single non-matching kind glob inside an OR disjunct is well-formed and simply matches nothing).
     */
    static Query compile(StructuralPredicate predicate, Set<String> registeredKinds) {
        if (predicate == null) {
            throw new IllegalArgumentException("predicate must not be null");
        }
        Set<String> kinds = registeredKinds == null ? Set.of() : registeredKinds;
        return switch (predicate) {
            case StructuralPredicate.And and -> composite(and.clauses(), kinds, BooleanClause.Occur.MUST, false);
            case StructuralPredicate.Or or -> composite(or.clauses(), kinds, BooleanClause.Occur.SHOULD, true);
            case StructuralPredicate.Leaf leaf -> compileLeafNode(leaf.key(), leaf.glob(), kinds);
        };
    }

    private static Query composite(List<StructuralPredicate> clauses, Set<String> kinds,
            BooleanClause.Occur occur, boolean minShouldOne) {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (StructuralPredicate clause : clauses) {
            builder.add(compile(clause, kinds), occur);
        }
        if (minShouldOne) {
            builder.setMinimumNumberShouldMatch(1);
        }
        return builder.build();
    }

    /** Leaf compilation that knows about the registered-kind universe (kind-glob disjunction). */
    private static Query compileLeafNode(String key, String value, Set<String> registeredKinds) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("structural leaf key must be non-blank");
        }
        String safeValue = value == null ? "" : value;
        if (KIND_KEY.equals(key)) {
            if (!KindGlobs.hasMetacharacter(safeValue)) {
                return new TermQuery(new Term(LuceneIndexSchema.KIND, safeValue));
            }
            List<String> matched = KindGlobs.expand(safeValue, registeredKinds).stream().sorted().toList();
            if (matched.isEmpty()) {
                return new MatchNoDocsQuery("kind glob '" + safeValue + "' matches no registered kind");
            }
            if (matched.size() == 1) {
                return new TermQuery(new Term(LuceneIndexSchema.KIND, matched.get(0)));
            }
            BooleanQuery.Builder builder = new BooleanQuery.Builder();
            for (String kind : matched) {
                builder.add(new TermQuery(new Term(LuceneIndexSchema.KIND, kind)), BooleanClause.Occur.SHOULD);
            }
            builder.setMinimumNumberShouldMatch(1);
            return builder.build();
        }
        return compileLeaf(key, safeValue);
    }

    /**
     * Increment 1 leaf compilation. {@code key} is the reserved {@code kind} OR a declared attribute key;
     * {@code value} is the literal/glob to match.
     */
    static Query compileLeaf(String key, String value) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("structural leaf key must be non-blank");
        }
        String safeValue = value == null ? "" : value;
        if (KIND_KEY.equals(key)) {
            // Increment 1: exact kind term. A kind glob (disjunction over registered kinds) is Increment 2.
            return new TermQuery(new Term(LuceneIndexSchema.KIND, safeValue));
        }
        String field = LuceneIndexSchema.attrField(key);
        if (hasGlobMetacharacter(safeValue)) {
            return new WildcardQuery(new Term(field, safeValue));
        }
        return new TermQuery(new Term(field, safeValue));
    }

    private static boolean hasGlobMetacharacter(String value) {
        return value.indexOf('*') >= 0 || value.indexOf('?') >= 0;
    }
}
