package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T030, research R4, FR-010): an enum constant is an implicitly static field, so the derive side mints
 * {@code field:<enum>#<name>} from a {@code java.enum_constant} artifact, and that key byte-matches the probe a static
 * on-demand import of the enum records for the identifier. Without the arm, adding {@code HIGH} to {@code Level}
 * would not re-link a file that already reads {@code HIGH} through {@code import static p.Level.*}.
 */
class EnumConstantRelinkKeyTest {

    @Test
    void anEnumConstantDerivesTheFieldPresenceKeyTheStaticImportProbes(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "p/Level.java", "package p;\n\npublic enum Level {\n    LOW, HIGH\n}\n",
                "u/User.java", "package u;\n\nimport static p.Level.*;\n\npublic class User {\n"
                        + "    Object m() {\n        return HIGH;\n    }\n}\n");

        Artifact high = result.artifacts().stream().filter(a -> a.kind().equals("java.enum_constant")
                && a.name().equals("HIGH")).findFirst().orElseThrow();
        String key = JavaResolutionKeys.fieldPresence("p.Level", "HIGH");

        assertThat(key).isEqualTo("field:p.Level#HIGH");
        assertThat(JavaResolutionKeys.keysAffectedBy(high)).containsExactly(key);
        assertThat(result.keys("u/User.java")).contains(key);
    }
}
