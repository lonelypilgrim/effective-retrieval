package io.effective.retrieval.plugin.properties;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T021/SC-003) — the properties descriptor declares exactly {@code config.property.key}
 * (SINGLE, GLOB, EXACT confidence) — the zero-core-change extensibility proof. Feature 282 (G1) adds
 * {@code config.property.value} to the same declaration. Feature 290 (T005/AC-008) adds
 * {@code config.property.role}, last.
 */
class PropertiesStructuralAttributesDeclarationTest {

    @Test
    void declaresConfigPropertyKeyValueAndRole() {
        List<StructuralAttribute> declared =
                new PropertiesRetrievalPlugin().descriptor().structuralAttributes();
        assertThat(declared).containsExactly(
                new StructuralAttribute("config.property", "key",
                        Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT),
                new StructuralAttribute("config.property", "value",
                        Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT),
                new StructuralAttribute("config.property", "role",
                        Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT));
    }
}
