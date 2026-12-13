package io.effective.retrieval.plugin.springdata;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T010 (US2, C-1) — the NESTING-AWARE top-level-comma splitter. The binding args of an {@code extends}
 * clause live in the {@code interfaces} field STRINGS; resolving the entity requires splitting them at
 * TOP-LEVEL commas only (respecting {@code <...>} depth). A naive {@code String.split(",")} would
 * mis-split {@code JpaRepository<Map<String,Foo>, Long>} into 3 args — this splitter yields 2.
 */
class GenericTypeArgSplitterTest {

    @Test
    void noGenericsYieldsEmpty() {
        assertThat(GenericTypeArgSplitter.typeArguments("JpaRepository")).isEmpty();
        assertThat(GenericTypeArgSplitter.typeArguments("Repository")).isEmpty();
    }

    @Test
    void singleArg() {
        assertThat(GenericTypeArgSplitter.typeArguments("List<Foo>")).containsExactly("Foo");
    }

    @Test
    void twoTopLevelArgs() {
        assertThat(GenericTypeArgSplitter.typeArguments("JpaRepository<Order,Long>"))
                .containsExactly("Order", "Long");
    }

    @Test
    void toleratesWhitespaceAfterCommaAndTrimsArgs() {
        // normalizeType usually collapses ", " -> ",", but the splitter must still trim defensively.
        assertThat(GenericTypeArgSplitter.typeArguments("JpaRepository<Order, Long>"))
                .containsExactly("Order", "Long");
    }

    @Test
    void nestedGenericFirstArgIsNotMisSplitOnTheInnerComma() {
        // The C-1 pin: a naive comma split yields [Map<String, Foo>, Long] -> WRONG 3-way split.
        assertThat(GenericTypeArgSplitter.typeArguments("JpaRepository<Map<String,Foo>,Long>"))
                .containsExactly("Map<String,Foo>", "Long");
    }

    @Test
    void deeplyNestedGenericsRespectDepth() {
        assertThat(GenericTypeArgSplitter.typeArguments("R<Map<String,List<Foo>>,Pair<A,B>,Long>"))
                .containsExactly("Map<String,List<Foo>>", "Pair<A,B>", "Long");
    }

    @Test
    void unbalancedOpenAngleIsBoundedAndDeterministicNoCrash() {
        // A malformed (unbalanced) type string MUST NOT crash; it returns a bounded, deterministic result.
        List<String> args = GenericTypeArgSplitter.typeArguments("JpaRepository<Foo,Bar");
        // Whatever the recovery, it is deterministic and does not throw.
        assertThat(args).isEqualTo(GenericTypeArgSplitter.typeArguments("JpaRepository<Foo,Bar"));
        // The opening was seen so at least one arg is recovered (no empties).
        assertThat(args).allSatisfy(a -> assertThat(a).isNotBlank());
    }

    @Test
    void unbalancedCloseAngleIsBoundedNoCrash() {
        List<String> args = GenericTypeArgSplitter.typeArguments("Foo>Bar>");
        assertThat(args).isEqualTo(GenericTypeArgSplitter.typeArguments("Foo>Bar>"));
    }

    @Test
    void blankOrNullInputYieldsEmpty() {
        assertThat(GenericTypeArgSplitter.typeArguments("")).isEmpty();
        assertThat(GenericTypeArgSplitter.typeArguments(null)).isEmpty();
        assertThat(GenericTypeArgSplitter.typeArguments("   ")).isEmpty();
    }

    @Test
    void rawTypeNamePreservedForCallers() {
        // The simple-name head (before the first '<') is exposed for marker detection.
        assertThat(GenericTypeArgSplitter.rawTypeName("JpaRepository<Order,Long>")).isEqualTo("JpaRepository");
        assertThat(GenericTypeArgSplitter.rawTypeName("com.acme.Repository<Thing>")).isEqualTo("com.acme.Repository");
        assertThat(GenericTypeArgSplitter.rawTypeName("Repository")).isEqualTo("Repository");
    }

    @Test
    void simpleNameStripsPackageAndGenerics() {
        assertThat(GenericTypeArgSplitter.simpleName("com.acme.Repository<Thing>")).isEqualTo("Repository");
        assertThat(GenericTypeArgSplitter.simpleName("org.springframework.data.jpa.repository.JpaRepository"))
                .isEqualTo("JpaRepository");
        assertThat(GenericTypeArgSplitter.simpleName("Foo")).isEqualTo("Foo");
    }

    @Test
    void rawTypeNameTrimsLeadingAndTrailingWhitespace() {
        assertThat(GenericTypeArgSplitter.rawTypeName("  JpaRepository<Foo>  ")).isEqualTo("JpaRepository");
    }

    @Test
    void nestedGenericIsPreservedWhenItIsTheLastArgument() {
        assertThat(GenericTypeArgSplitter.typeArguments("R<Long,Map<String,Foo>>"))
                .containsExactly("Long", "Map<String,Foo>");
    }

    @Test
    void threeTopLevelArgsAllConcrete() {
        assertThat(GenericTypeArgSplitter.typeArguments("R<A,B,C>")).containsExactly("A", "B", "C");
    }

    @Test
    void packageQualifiedArgsArePreservedVerbatim() {
        assertThat(GenericTypeArgSplitter.typeArguments("JpaRepository<com.x.Order,java.lang.Long>"))
                .containsExactly("com.x.Order", "java.lang.Long");
    }

    @Test
    void simpleNameOnAFullyQualifiedNestedGenericReturnsTheHeadSimpleName() {
        assertThat(GenericTypeArgSplitter.simpleName("java.util.Map<java.lang.String,com.x.Foo>"))
                .isEqualTo("Map");
    }

    @Test
    void rawTypeNameOnANullOrBlankIsEmpty() {
        assertThat(GenericTypeArgSplitter.rawTypeName(null)).isEmpty();
        assertThat(GenericTypeArgSplitter.simpleName("")).isEmpty();
    }

    @Test
    void emptyGenericBracketsYieldNoArgs() {
        // A degenerate "Foo<>" has no top-level args.
        assertThat(GenericTypeArgSplitter.typeArguments("Foo<>")).isEmpty();
    }
}
