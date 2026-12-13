package io.effective.retrieval.core.api.model;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 149: contract test for the closed {@code fragment.*} diagnostic-code namespace.
 */
class FragmentDiagnosticCodesTest {

    @Test
    void constantsUseClosedFragmentNamespaceWithExactStableStrings() {
        assertThat(FragmentDiagnosticCodes.ARTIFACT_NOT_FOUND)
                .isEqualTo("fragment.artifact_not_found");
        assertThat(FragmentDiagnosticCodes.EVIDENCE_INDEX_OUT_OF_RANGE)
                .isEqualTo("fragment.evidence_index_out_of_range");
        assertThat(FragmentDiagnosticCodes.NO_LOCATION)
                .isEqualTo("fragment.no_location");
        assertThat(FragmentDiagnosticCodes.FILE_NOT_FOUND)
                .isEqualTo("fragment.file_not_found");
        assertThat(FragmentDiagnosticCodes.UNREADABLE)
                .isEqualTo("fragment.unreadable");
        assertThat(FragmentDiagnosticCodes.UNSAFE_PATH)
                .isEqualTo("fragment.unsafe_path");
        assertThat(FragmentDiagnosticCodes.RANGE_OUT_OF_BOUNDS)
                .isEqualTo("fragment.range_out_of_bounds");
    }

    @Test
    void allListContainsExactlySevenCodesInOrder() {
        List<String> all = FragmentDiagnosticCodes.all();
        assertThat(all).containsExactly(
                "fragment.artifact_not_found",
                "fragment.evidence_index_out_of_range",
                "fragment.no_location",
                "fragment.file_not_found",
                "fragment.unreadable",
                "fragment.unsafe_path",
                "fragment.range_out_of_bounds"
        );
        assertThat(all).hasSize(7);
    }

    @Test
    void allCodesAreValidNamespacedNames() {
        for (String code : FragmentDiagnosticCodes.all()) {
            assertThat(NamespacedName.requireValid(code, "code")).isEqualTo(code);
            assertThat(code).startsWith("fragment.");
        }
    }

    @Test
    void producerIsPresent() {
        assertThat(FragmentDiagnosticCodes.PRODUCER).isNotBlank();
    }

    @Test
    void classIsNonInstantiable() throws Exception {
        Constructor<?>[] ctors = FragmentDiagnosticCodes.class.getDeclaredConstructors();
        assertThat(ctors).hasSize(1);
        assertThat(Modifier.isPrivate(ctors[0].getModifiers())).isTrue();
        ctors[0].setAccessible(true);
        assertThatThrownBy(() -> ctors[0].newInstance())
                .hasCauseInstanceOf(UnsupportedOperationException.class)
                .isInstanceOf(java.lang.reflect.InvocationTargetException.class);
    }
}
