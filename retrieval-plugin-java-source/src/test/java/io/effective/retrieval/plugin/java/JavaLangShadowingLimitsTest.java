package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 471 (spec Edge Cases, diff r1 Opus Important 2): two shadowing scopes that Java honours but
 * ER's tiers 1–4 do not see. A unique project homonym of {@code java.lang.Error} used to be reached
 * through the project-wide fallback; the {@code java.lang} tier now stops that. These rows pin the
 * current outcome as a documented false negative, so a later fix to tiers 1–4 shows up here.
 */
class JavaLangShadowingLimitsTest {
    private static final String MEMBER_ERROR_OF = "java.method:com.acme.f.Outer.Error#of()";
    private static final String EXTERNAL = JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET + "/"
            + DiagnosticSeverity.INFO + "/external";

    @TempDir
    Path project;

    private LinkContext context;
    private List<Link> links;

    @BeforeEach
    void index() throws IOException {
        write("com/acme/f/Outer.java", """
                package com.acme.f;
                public class Outer {
                    public static class Error {
                        public static Error of() { return null; }
                    }
                    void direct() { Error.of(); }
                    void local() {
                        class Local {
                            void run() { Error.of(); }
                        }
                    }
                }
                """);
        write("com/acme/g/StaticImport.java", """
                package com.acme.g;
                import static com.acme.f.Outer.Error;
                public class StaticImport {
                    void run() { Error.of(); }
                }
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        links = List.copyOf(new JavaCallLinkExtractor().extract(context));
    }

    @Test
    void theEnclosingMemberTypeStillShadowsJavaLang() {
        assertThat(targetsFrom("com.acme.f.Outer#direct"))
                .as("control: tier 1 finds Outer.Error from Outer's own method")
                .containsExactly(MEMBER_ERROR_OF);
    }

    @Test
    void aSingleStaticImportOfAMemberTypeIsNotSeen() {
        assertThat(targetsFrom("com.acme.g.StaticImport#run"))
                .as("limit: tiers 1–4 skip static imports, so Error means java.lang.Error to ER")
                .doesNotContain(MEMBER_ERROR_OF);
        assertThat(classificationsIn("StaticImport.java"))
                .as("the call is visited, and it is labelled external (spec Edge Cases)")
                .containsExactly(EXTERNAL);
    }

    /**
     * Before feature 519 this was a limit: a local class was stored as {@code com.acme.f.Local}, its enclosing chain
     * was empty, and {@code Error} inside it meant {@code java.lang.Error}. 519 stores it under its owner
     * ({@code com.acme.f.Outer.Local}), so tier 1 sees {@code Outer.Error}, as Java does.
     */
    @Test
    void aLocalClassSeesItsOuterMemberTypes() {
        assertThat(targetsFrom("Outer.Local#run"))
                .as("tier 1 finds Outer.Error from a local class in Outer's method")
                .containsExactly(MEMBER_ERROR_OF);
        assertThat(classificationsIn("Outer.java"))
                .as("both calls in Outer.java resolve, so neither is labelled external")
                .isEmpty();
    }

    private List<String> targetsFrom(String sourcePrefix) {
        return links.stream()
                .filter(link -> link.sourceId().contains(sourcePrefix))
                .map(Link::targetId)
                .distinct()
                .toList();
    }

    private List<String> classificationsIn(String file) {
        return context.diagnostics().stream()
                .filter(d -> d.sourceLocation() != null && d.sourceLocation().endsWith(file))
                .filter(d -> "of()".equals(d.details().get("call")))
                .filter(d -> d.code().equals(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED)
                        || d.code().equals(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET))
                .map(d -> d.code() + "/" + d.severity() + "/" + d.details().get("classification"))
                .toList();
    }

    private void write(String relative, String source) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + relative, source);
    }
}
