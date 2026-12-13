package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.structural.StructuralPredicate;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Or;
import java.util.List;
import java.util.Set;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.WildcardQuery;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T028, US1) — the full-tree compiler: {@code And} -> {@code MUST}; {@code Or} ->
 * {@code SHOULD} min-1; {@code kind}-glob -> disjunction of matching registered kinds; attr leaf ->
 * {@code WildcardQuery}/{@code TermQuery}. Exact query structure (clause occurs + terms), not just
 * non-null.
 */
class StructuralQueryCompilerTest {

    private static final Set<String> REGISTERED = Set.of(
            "java.class", "java.interface", "java.enum", "java.method", "java.constructor", "config.property");

    @Test
    void andCompilesToBooleanMustClauses() {
        Query q = StructuralQueryCompiler.compile(
                new And(List.of(new Leaf("kind", "java.method"), new Leaf("containingType", "org.openmrs.api.PatientService"))),
                REGISTERED);
        assertThat(q).isInstanceOf(BooleanQuery.class);
        BooleanQuery bq = (BooleanQuery) q;
        assertThat(bq.clauses()).allMatch(c -> c.occur() == BooleanClause.Occur.MUST);
        assertThat(bq.clauses()).hasSize(2);
        assertThat(bq.clauses().get(0).query()).isEqualTo(new TermQuery(new Term(LuceneIndexSchema.KIND, "java.method")));
        assertThat(bq.clauses().get(1).query())
                .isEqualTo(new TermQuery(new Term(LuceneIndexSchema.attrField("containingType"), "org.openmrs.api.PatientService")));
    }

    @Test
    void orCompilesToBooleanShouldClausesWithMinimumOne() {
        Query q = StructuralQueryCompiler.compile(
                new Or(List.of(new Leaf("kind", "java.class"), new Leaf("kind", "java.method"))),
                REGISTERED);
        assertThat(q).isInstanceOf(BooleanQuery.class);
        BooleanQuery bq = (BooleanQuery) q;
        assertThat(bq.clauses()).allMatch(c -> c.occur() == BooleanClause.Occur.SHOULD);
        assertThat(bq.getMinimumNumberShouldMatch()).isEqualTo(1);
    }

    @Test
    void attrGlobLeafCompilesToWildcardQuery() {
        Query q = StructuralQueryCompiler.compile(new Leaf("name", "*Service"), REGISTERED);
        assertThat(q).isInstanceOf(WildcardQuery.class);
        assertThat(((WildcardQuery) q).getTerm()).isEqualTo(new Term(LuceneIndexSchema.attrField("name"), "*Service"));
    }

    @Test
    void attrLiteralLeafCompilesToTermQuery() {
        Query q = StructuralQueryCompiler.compile(new Leaf("visibility", "public"), REGISTERED);
        assertThat(q).isInstanceOf(TermQuery.class);
        assertThat(((TermQuery) q).getTerm()).isEqualTo(new Term(LuceneIndexSchema.attrField("visibility"), "public"));
    }

    @Test
    void kindLiteralLeafCompilesToSingleKindTerm() {
        Query q = StructuralQueryCompiler.compile(new Leaf("kind", "java.method"), REGISTERED);
        assertThat(q).isInstanceOf(TermQuery.class);
        assertThat(((TermQuery) q).getTerm()).isEqualTo(new Term(LuceneIndexSchema.KIND, "java.method"));
    }

    @Test
    void kindGlobLeafCompilesToDisjunctionOfMatchingRegisteredKinds() {
        // java.* matches java.class/interface/enum/method/constructor (5), NOT config.property.
        Query q = StructuralQueryCompiler.compile(new Leaf("kind", "java.*"), REGISTERED);
        assertThat(q).isInstanceOf(BooleanQuery.class);
        BooleanQuery bq = (BooleanQuery) q;
        assertThat(bq.clauses()).allMatch(c -> c.occur() == BooleanClause.Occur.SHOULD);
        assertThat(bq.getMinimumNumberShouldMatch()).isEqualTo(1);
        assertThat(bq.clauses().stream().map(c -> ((TermQuery) c.query()).getTerm().text()).sorted().toList())
                .containsExactly("java.class", "java.constructor", "java.enum", "java.interface", "java.method");
    }

    @Test
    void kindGlobMatchingExactlyOneKindCompilesToASingleTerm() {
        // A glob that resolves to exactly one registered kind collapses to a plain TermQuery.
        Query q = StructuralQueryCompiler.compile(new Leaf("kind", "java.con*"), REGISTERED);
        assertThat(q).isInstanceOf(TermQuery.class);
        assertThat(((TermQuery) q).getTerm()).isEqualTo(new Term(LuceneIndexSchema.KIND, "java.constructor"));
    }

    @Test
    void kindGlobMatchingNoRegisteredKindCompilesToMatchNoDocs() {
        Query q = StructuralQueryCompiler.compile(new Leaf("kind", "ruby.*"), REGISTERED);
        assertThat(q).isInstanceOf(org.apache.lucene.search.MatchNoDocsQuery.class);
    }

    @Test
    void questionMarkValueOnAnAttributeLeafCompilesToWildcard() {
        Query q = StructuralQueryCompiler.compile(new Leaf("name", "Pa?ient"), REGISTERED);
        assertThat(q).isInstanceOf(WildcardQuery.class);
        assertThat(((WildcardQuery) q).getTerm()).isEqualTo(new Term(LuceneIndexSchema.attrField("name"), "Pa?ient"));
    }

    @Test
    void crossKindOrExampleCompilesToTwoMustBranchesUnderAShould() {
        // The design §5 example shape.
        Query q = StructuralQueryCompiler.compile(
                new Or(List.of(
                        new And(List.of(new Leaf("kind", "java.class"), new Leaf("name", "*Service"))),
                        new And(List.of(new Leaf("kind", "java.method"),
                                new Leaf("containingType", "org.openmrs.api.*"),
                                new Leaf("parameterTypes", "org.openmrs.Patient"))))),
                REGISTERED);
        assertThat(q).isInstanceOf(BooleanQuery.class);
        BooleanQuery outer = (BooleanQuery) q;
        assertThat(outer.clauses()).hasSize(2);
        assertThat(outer.clauses()).allMatch(c -> c.occur() == BooleanClause.Occur.SHOULD);
        assertThat(outer.getMinimumNumberShouldMatch()).isEqualTo(1);
        BooleanQuery branch0 = (BooleanQuery) outer.clauses().get(0).query();
        assertThat(branch0.clauses()).allMatch(c -> c.occur() == BooleanClause.Occur.MUST);
        assertThat(branch0.clauses()).hasSize(2);
        BooleanQuery branch1 = (BooleanQuery) outer.clauses().get(1).query();
        assertThat(branch1.clauses()).hasSize(3);
    }
}
