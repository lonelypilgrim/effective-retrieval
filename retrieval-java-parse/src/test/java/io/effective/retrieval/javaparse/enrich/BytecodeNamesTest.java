package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Feature 242 (FR-003, D5b): canonical FQN normalization for bytecode↔source name comparison. */
class BytecodeNamesTest {

    @Test
    void mapsPackageSeparator() {
        assertThat(BytecodeNames.canonicalFqn("com/ex/Outer")).isEqualTo("com.ex.Outer");
    }

    @Test
    void mapsNestedClassSeparator() {
        assertThat(BytecodeNames.canonicalFqn("com/ex/Outer$Inner")).isEqualTo("com.ex.Outer.Inner");
    }

    @Test
    void leavesAlreadyCanonicalSourceFqnUnchanged() {
        assertThat(BytecodeNames.canonicalFqn("com.ex.Outer.Inner")).isEqualTo("com.ex.Outer.Inner");
    }

    @Test
    void returnsNullForNull() {
        assertThat(BytecodeNames.canonicalFqn(null)).isNull();
    }

    @Test
    void mapsCombinedPackageAndNestedSeparators() {
        assertThat(BytecodeNames.canonicalFqn("com/ex/Outer$Inner$Deep"))
                .isEqualTo("com.ex.Outer.Inner.Deep");
    }

    @Test
    void leavesSimpleNameUnchanged() {
        assertThat(BytecodeNames.canonicalFqn("String")).isEqualTo("String");
    }

    // Feature 246 (Phase 3b, R2): lambda$<enc>$<counter> → enclosing source-member name.

    @Test
    void lambdaEnclosingNameStripsPrefixAndCounter() {
        assertThat(BytecodeNames.lambdaEnclosingName("lambda$process$0")).isEqualTo("process");
    }

    @Test
    void lambdaEnclosingNameMapsNewToConstructor() {
        assertThat(BytecodeNames.lambdaEnclosingName("lambda$new$2")).isEqualTo("<init>");
    }

    @Test
    void lambdaEnclosingNameReturnsNullForStaticInitializer() {
        assertThat(BytecodeNames.lambdaEnclosingName("lambda$static$0")).isNull();
    }

    @Test
    void lambdaEnclosingNameReturnsNullWhenNoCounter() {
        // No trailing $<digits> counter → not a javac lambda method name.
        assertThat(BytecodeNames.lambdaEnclosingName("lambda$process")).isNull();
    }

    @Test
    void lambdaEnclosingNameReturnsNullWhenNoEnclosingSegment() {
        assertThat(BytecodeNames.lambdaEnclosingName("lambda$0")).isNull();
    }

    @Test
    void lambdaEnclosingNameReturnsNullForNonLambdaName() {
        assertThat(BytecodeNames.lambdaEnclosingName("process")).isNull();
        assertThat(BytecodeNames.lambdaEnclosingName(null)).isNull();
    }

    @Test
    void lambdaEnclosingNameReturnsNullWhenTrailingSegmentNotNumeric() {
        // A user method literally named "lambda$foo" (no numeric counter) must not be misparsed.
        assertThat(BytecodeNames.lambdaEnclosingName("lambda$foo$bar")).isNull();
    }
}
