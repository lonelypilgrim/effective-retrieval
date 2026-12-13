package io.effective.retrieval.core.api.model.structural;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T034) — {@link StructuralSearchRequest} defaults + bounds validation mirror the
 * published JSON schema.
 */
class StructuralSearchRequestTest {

    private static final Leaf MATCH = new Leaf("kind", "java.method");

    @Test
    void singleArgConstructorAppliesSchemaDefaults() {
        StructuralSearchRequest request = new StructuralSearchRequest(MATCH);
        assertThat(request.maxResults()).isEqualTo(50);
        assertThat(request.maxResponseSize()).isEqualTo(32768);
        assertThat(request.cursor()).isNull();
        assertThat(request.detailLevel()).isEqualTo(DetailLevel.STANDARD);
        assertThat(request.responseFormat()).isEqualTo("json");
    }

    @Test
    void nullMatchIsRejected() {
        assertThatThrownBy(() -> new StructuralSearchRequest(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void maxResultsBelowOneIsRejected() {
        assertThatThrownBy(() -> new StructuralSearchRequest(MATCH, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void maxResponseSizeBelowMinimumIsRejected() {
        assertThatThrownBy(() -> new StructuralSearchRequest(MATCH, 10, 512, null, DetailLevel.STANDARD, "json"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1024");
    }

    @Test
    void blankCursorAndResponseFormatAreNormalized() {
        StructuralSearchRequest request = new StructuralSearchRequest(MATCH, 10, 4096, "   ", null, "  ");
        assertThat(request.cursor()).isNull();
        assertThat(request.responseFormat()).isEqualTo("json");
        assertThat(request.detailLevel()).isEqualTo(DetailLevel.STANDARD);
    }

    @Test
    void cursorConvenienceConstructorTrimsAndKeepsValue() {
        StructuralSearchRequest request = new StructuralSearchRequest(MATCH, 5, "  abc  ");
        assertThat(request.cursor()).isEqualTo("abc");
        assertThat(request.maxResults()).isEqualTo(5);
    }
}
