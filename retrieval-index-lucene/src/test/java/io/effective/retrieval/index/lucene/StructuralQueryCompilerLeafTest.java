package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.lucene.index.Term;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.WildcardQuery;
import org.junit.jupiter.api.Test;

/** Feature 272 (T018) — leaf-level {@link StructuralQueryCompiler} compilation rules and guards. */
class StructuralQueryCompilerLeafTest {

    @Test
    void attributeLeafWithQuestionMarkCompilesToWildcard() {
        Query query = StructuralQueryCompiler.compileLeaf("visibility", "p?blic");
        assertThat(query).isInstanceOf(WildcardQuery.class);
        assertThat(((WildcardQuery) query).getTerm())
                .isEqualTo(new Term(LuceneIndexSchema.attrField("visibility"), "p?blic"));
    }

    @Test
    void kindLeafUsesTheKindFieldNotAnAttrField() {
        Query query = StructuralQueryCompiler.compileLeaf("kind", "config.property");
        assertThat(query).isInstanceOf(TermQuery.class);
        assertThat(((TermQuery) query).getTerm().field()).isEqualTo(LuceneIndexSchema.KIND);
    }

    @Test
    void nullValueCompilesToAnEmptyTermNotNull() {
        Query query = StructuralQueryCompiler.compileLeaf("name", null);
        assertThat(query).isInstanceOf(TermQuery.class);
        assertThat(((TermQuery) query).getTerm())
                .isEqualTo(new Term(LuceneIndexSchema.attrField("name"), ""));
    }

    @Test
    void blankKeyIsRejected() {
        assertThatThrownBy(() -> StructuralQueryCompiler.compileLeaf("  ", "x"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("key");
    }

    @Test
    void attrFieldAndIsAttrFieldAgreeOnTheReservedPrefix() {
        assertThat(LuceneIndexSchema.attrField("name")).isEqualTo("attr.name");
        assertThat(LuceneIndexSchema.isAttrField("attr.name")).isTrue();
        assertThat(LuceneIndexSchema.isAttrField("name")).isFalse();
        assertThat(LuceneIndexSchema.isAttrField(null)).isFalse();
    }

    @Test
    void attrFieldRejectsBlankKey() {
        assertThatThrownBy(() -> LuceneIndexSchema.attrField(""))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
