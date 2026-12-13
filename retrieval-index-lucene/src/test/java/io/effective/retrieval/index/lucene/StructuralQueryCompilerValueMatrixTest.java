package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import java.util.Set;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.WildcardQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 272 — the leaf-value compilation matrix the existing compiler suites do not pin: special
 * characters that ARE common in Java type names ({@code $}, {@code .}, generics {@code <>}, arrays
 * {@code []}, varargs {@code ...}) and that are NOT Lucene wildcard metacharacters must compile to an
 * EXACT {@code TermQuery} carrying the value verbatim; a value carrying {@code *}/{@code ?} compiles to
 * a {@code WildcardQuery} with the metachars preserved. Each row asserts the exact query class + term.
 */
class StructuralQueryCompilerValueMatrixTest {

    private static final Set<String> REGISTERED = Set.of("java.method", "java.class");

    static java.util.stream.Stream<Arguments> literalValues() {
        return java.util.stream.Stream.of(
                // a nested-class binary name carries '$' — not a metachar -> exact TermQuery
                Arguments.of("containingType", "org.acme.Outer$Inner"),
                // dotted FQN
                Arguments.of("containingType", "org.openmrs.api.PatientService"),
                // a generic type literal carries '<' and '>'
                Arguments.of("parameterTypes", "java.util.List<org.openmrs.Patient>"),
                // an array type carries '[' and ']'
                Arguments.of("parameterTypes", "java.lang.String[]"),
                // a varargs type carries '...'
                Arguments.of("parameterTypes", "java.lang.Object..."),
                // a value with a literal dot only
                Arguments.of("returnType", "void"));
    }

    @ParameterizedTest(name = "literal {0}={1} -> TermQuery verbatim")
    @MethodSource("literalValues")
    void literalSpecialCharValueCompilesToAVerbatimTermQuery(String key, String value) {
        Query query = StructuralQueryCompiler.compile(new Leaf(key, value), REGISTERED);
        assertThat(query).isInstanceOf(TermQuery.class);
        assertThat(((TermQuery) query).getTerm())
                .isEqualTo(new Term(LuceneIndexSchema.attrField(key), value));
    }

    static java.util.stream.Stream<Arguments> globValues() {
        return java.util.stream.Stream.of(
                // a generic glob carrying both '<' (literal) and '*' (metachar)
                Arguments.of("parameterTypes", "java.util.List<*>"),
                // a star prefix on a dotted package
                Arguments.of("containingType", "*.PatientService"),
                // a single-char wildcard inside an array type
                Arguments.of("parameterTypes", "java.lang.Strin?[]"));
    }

    @ParameterizedTest(name = "glob {0}={1} -> WildcardQuery verbatim")
    @MethodSource("globValues")
    void globSpecialCharValueCompilesToAVerbatimWildcardQuery(String key, String value) {
        Query query = StructuralQueryCompiler.compile(new Leaf(key, value), REGISTERED);
        assertThat(query).isInstanceOf(WildcardQuery.class);
        assertThat(((WildcardQuery) query).getTerm())
                .isEqualTo(new Term(LuceneIndexSchema.attrField(key), value));
    }

    @Test
    void aValueThatIsExactlyOneStarCompilesToAMatchAllWildcardOnTheAttrField() {
        Query query = StructuralQueryCompiler.compile(new Leaf("name", "*"), REGISTERED);
        assertThat(query).isInstanceOf(WildcardQuery.class);
        assertThat(((WildcardQuery) query).getTerm())
                .isEqualTo(new Term(LuceneIndexSchema.attrField("name"), "*"));
    }

    @Test
    void caseIsPreservedVerbatimInTheCompiledTerm() {
        // The compiler does NOT lowercase the attr value (attr.<key> is a keyword field) — a capitalized
        // value compiles to a capitalized term, so a lowercase query will not match a capitalized value.
        Query query = StructuralQueryCompiler.compile(new Leaf("name", "PatientService"), REGISTERED);
        assertThat(((TermQuery) query).getTerm().text()).isEqualTo("PatientService");
    }
}
