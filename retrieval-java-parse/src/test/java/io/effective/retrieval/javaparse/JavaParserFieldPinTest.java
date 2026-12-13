package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 486 (TQ-011, research R10): pins the JavaParser 3.28.2 fields compaction depends on.
 *
 * <p>{@link AstCompaction} writes only {@code Node}'s three list fields, which are non-final; that is
 * what keeps it clear of JEP 500's final-field restrictions (FR-003). {@code NodeList}'s lists are
 * {@code private final} and stay untouched (FR-002). A JavaParser upgrade that changes either side
 * fails here, so the scope is revisited on purpose rather than by accident. This test pins the
 * dependency as it is, so it is green on creation; T027's sabotage shows it can go red.
 */
class JavaParserFieldPinTest {

    @ParameterizedTest
    @ValueSource(strings = {"childNodes", "orphanComments", "observers"})
    void nodeListFieldsArePrivateNonFinalArrayLists(String name) throws NoSuchFieldException {
        Field field = Node.class.getDeclaredField(name);

        assertThat(field.getType()).isEqualTo(ArrayList.class);
        assertThat(Modifier.isPrivate(field.getModifiers())).isTrue();
        assertThat(Modifier.isFinal(field.getModifiers())).as("final would need JEP 500 mutation").isFalse();
        assertThat(Modifier.isStatic(field.getModifiers())).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"innerList", "observers"})
    void nodeListInternalsArePrivateFinalAndOutOfScope(String name) throws NoSuchFieldException {
        Field field = NodeList.class.getDeclaredField(name);

        assertThat(field.getType()).isEqualTo(List.class);
        assertThat(Modifier.isPrivate(field.getModifiers())).isTrue();
        assertThat(Modifier.isFinal(field.getModifiers())).isTrue();
    }
}
