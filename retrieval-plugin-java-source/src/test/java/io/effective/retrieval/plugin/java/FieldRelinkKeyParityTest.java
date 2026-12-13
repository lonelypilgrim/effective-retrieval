package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 469 (FR-005, TQ-003): the {@code field:}/{@code fvis:} keys a caller records byte-match the keys
 * the derive side mints from the field artifacts it read, so a count change on the derive side reaches
 * the caller. Every key is minted from a real extracted artifact.
 */
class FieldRelinkKeyParityTest {

    @TempDir
    Path project;

    private void source(String rel, String body) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + rel, body);
    }

    private record Run(Map<String, Artifact> artifacts, Map<String, Set<String>> keysByFile) {
    }

    private Run run() {
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        Map<String, Artifact> byId = new LinkedHashMap<>();
        extraction.artifacts().forEach(a -> byId.put(a.id(), a));
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        new JavaCallLinkExtractor().extract(context);
        return new Run(byId, context.consultedResolutionKeysByFile());
    }

    @Test
    void capturedFieldKeysEqualTheKeysEachFieldArtifactDerives() throws IOException {
        source("a/Alpha.java", "package a;\npublic class Alpha { public void ping() { } }\n");
        source("a/Base.java", """
                package a;
                public class Base {
                    protected Alpha prot;
                    public Alpha pub;
                    Alpha pkg;
                    private Alpha priv;
                    public static class Inner { public Alpha nested; }
                }
                """);
        source("a/Consts.java", "package a;\npublic interface Consts { Alpha konst = new Alpha(); }\n");
        source("b/Sub.java", """
                package b;
                public class Sub extends a.Base implements a.Consts {
                    private final a.Base.Inner inner = new a.Base.Inner();
                    public void run() {
                        prot.ping(); pub.ping(); pkg.ping(); priv.ping(); konst.ping(); inner.nested.ping();
                    }
                }
                """);

        Run run = run();
        Set<String> captured = run.keysByFile().get("src/main/java/b/Sub.java");

        for (String id : List.of("java.field:a.Base#prot", "java.field:a.Base#pub", "java.field:a.Base#pkg",
                "java.field:a.Base#priv", "java.field:a.Consts#konst", "java.field:a.Base.Inner#nested")) {
            Artifact field = run.artifacts().get(id);
            assertThat(field).as(id).isNotNull();
            String presence = JavaResolutionKeys.fieldPresence(field);
            String visibility = JavaResolutionKeys.fieldVisibility(field);
            assertThat(JavaResolutionKeys.keysAffectedBy(field)).as(id).contains(presence, visibility);
            assertThat(captured).as("captured by Sub for %s", id).contains(presence, visibility);
        }
    }

    @Test
    void theKeyFormatsAreFixed() throws IOException {
        source("a/Alpha.java", "package a;\npublic class Alpha { }\n");
        source("a/Base.java", "package a;\npublic class Base { protected Alpha target; Alpha bare; }\n");

        Map<String, Artifact> artifacts = run().artifacts();
        Artifact target = artifacts.get("java.field:a.Base#target");

        assertThat(JavaResolutionKeys.fieldPresence(target)).isEqualTo("field:a.Base#target");
        assertThat(JavaResolutionKeys.fieldPresence("a.Base", "target")).isEqualTo("field:a.Base#target");
        assertThat(JavaResolutionKeys.fieldVisibility(target)).isEqualTo("fvis:a.Base#target=protected");
        assertThat(JavaResolutionKeys.fieldVisibility("a.Base", "target", "protected"))
                .isEqualTo("fvis:a.Base#target=protected");
        // A field's visibility key changes with its visibility, and only then.
        Artifact bare = artifacts.get("java.field:a.Base#bare");
        assertThat(JavaResolutionKeys.fieldVisibility(bare)).startsWith("fvis:a.Base#bare=")
                .isNotEqualTo(JavaResolutionKeys.fieldVisibility("a.Base", "bare", "protected"));
    }

    @Test
    void aMissingVisibilityMintsTheEmptyValueTheIndexReads() {
        Artifact field = JavaCallLinkTestFixtures.artifact("java.field:a.Base#x", "java.field", "x", "a.Base#x",
                Map.of(JavaArtifactFields.FIELD_TYPE, "Alpha"));

        assertThat(JavaResolutionKeys.fieldVisibility(field)).isEqualTo("fvis:a.Base#x=");
        assertThat(JavaCallProjectIndex.from(List.of(field)).fieldsOf("a.Base").get("x").visibility()).isEmpty();
    }
}
