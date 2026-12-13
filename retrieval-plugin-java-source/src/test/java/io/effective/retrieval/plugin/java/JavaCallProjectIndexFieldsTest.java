package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CG5 (Feature 277) D1 — the additive read-only {@code fieldsByType} index over {@code java.field}
 * artifacts. {@code fieldsOf(typeFqn)} returns name → {@code FieldInfo}{fieldType, visibility, isStatic,
 * packageName} for the type's declared fields, exactly; an empty map for a type with no fields / an
 * unknown FQN. Additive only — existing index behavior is unchanged (asserted indirectly by the
 * byte-stability regression suites).
 */
class JavaCallProjectIndexFieldsTest {
    @TempDir
    Path project;

    private JavaCallProjectIndex index() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Svc.java", """
                package a;
                public class Svc { void save() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Sample.java", """
                package a;
                public class Sample {
                    public Svc pub;
                    protected Svc prot;
                    Svc pkg;
                    private Svc priv;
                    public static final Svc CONST = null;
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Empty.java", """
                package a;
                public class Empty { void m() {} }
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        return JavaCallProjectIndex.from(JavaCallLinkTestFixtures.artifacts(project, profile).artifacts());
    }

    @Test
    void fieldsOfReturnsEveryFieldWithExactFieldInfo() throws IOException {
        Map<String, JavaCallProjectIndex.FieldInfo> fields = index().fieldsOf("a.Sample");

        assertThat(fields).containsOnlyKeys("pub", "prot", "pkg", "priv", "CONST");
        assertThat(fields.get("pub"))
                .isEqualTo(new JavaCallProjectIndex.FieldInfo("Svc", "public", false, "a"));
        assertThat(fields.get("prot"))
                .isEqualTo(new JavaCallProjectIndex.FieldInfo("Svc", "protected", false, "a"));
        assertThat(fields.get("pkg"))
                .isEqualTo(new JavaCallProjectIndex.FieldInfo("Svc", "package-private", false, "a"));
        assertThat(fields.get("priv"))
                .isEqualTo(new JavaCallProjectIndex.FieldInfo("Svc", "private", false, "a"));
        assertThat(fields.get("CONST"))
                .isEqualTo(new JavaCallProjectIndex.FieldInfo("Svc", "public", true, "a"));
    }

    @Test
    void fieldsOfReturnsEmptyMapForTypeWithNoFieldsAndUnknownFqn() throws IOException {
        JavaCallProjectIndex index = index();
        assertThat(index.fieldsOf("a.Empty")).isEmpty();
        assertThat(index.fieldsOf("a.DoesNotExist")).isEmpty();
    }
}
