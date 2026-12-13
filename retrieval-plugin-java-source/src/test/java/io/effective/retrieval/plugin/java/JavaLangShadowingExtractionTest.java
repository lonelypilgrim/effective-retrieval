package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 471 (TQ-002): the US1 and US2 fixtures indexed end to end. A unique project
 * {@code com.acme.a.Error} is a homonym of {@code java.lang.Error}; callers outside {@code com.acme.a}
 * that use {@code Error} without an import mean the JDK type and must get no {@code calls} link into it.
 * Static calls on {@code java.lang} types are reported as external dependencies, not as unresolved
 * project-local receivers. RED at {@code 16d9edeae} ({@code measurements/red-before-fix.md}).
 */
class JavaLangShadowingExtractionTest {
    private static final String PROJECT_ERROR = "com.acme.a.Error";

    @TempDir
    Path project;

    private LinkContext context;
    private List<Link> links;

    @BeforeEach
    void index() throws IOException {
        write("com/acme/a/Error.java", """
                package com.acme.a;
                public class Error {
                    public Error(String message) {}
                    public static Error of() { return null; }
                    public String getMessage() { return ""; }
                }
                """);
        write("com/acme/a/SamePackage.java", """
                package com.acme.a;
                public class SamePackage {
                    void run() { Error e = new Error("x"); e.getMessage(); Error.of(); }
                }
                """);
        write("com/acme/b/Imported.java", """
                package com.acme.b;
                import com.acme.a.Error;
                public class Imported {
                    void run() { Error.of(); }
                }
                """);
        write("com/acme/b/OnDemand.java", """
                package com.acme.b;
                import com.acme.a.*;
                public class OnDemand {
                    void run() { Error.of(); }
                }
                """);
        write("com/acme/b/Unimported.java", """
                package com.acme.b;
                public class Unimported {
                    void construct() { new Error("boom"); }
                    void statik() { Error.of(); }
                    void local(Error e) { e.getMessage(); }
                }
                """);
        write("com/acme/c/Base.java", """
                package com.acme.c;
                public class Base {
                    protected Error err;
                }
                """);
        write("com/acme/b/Sub.java", """
                package com.acme.b;
                public class Sub extends com.acme.c.Base {
                    void inherited() { err.getMessage(); }
                }
                """);
        write("com/acme/b/Statics.java", """
                package com.acme.b;
                public class Statics {
                    void parse() { Integer.parseInt("1"); }
                    void print(Object x) { System.out.println(x); }
                    void printf() { System.err.printf("%s", "x"); }
                    void thread() { Thread.currentThread().getName(); }
                    void missing() { Missing.go(); }
                }
                """);
        write("com/acme/b/Integer.java", """
                package com.acme.b;
                public class Integer {
                    public static int parseInt(String s) { return 0; }
                }
                """);
        write("com/acme/d/Shadowed.java", """
                package com.acme.d;
                public class Shadowed {
                    void parse() { com.acme.b.Integer.parseInt("1"); }
                }
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        links = new ArrayList<>(new JavaCallLinkExtractor().extract(context));
    }

    @Test
    void anUnimportedJavaLangNameNeverLinksToAProjectHomonym() {
        assertThat(targetsOfProjectError("com.acme.b.Unimported"))
                .as("US1-1: new Error(..), Error.of() and e.getMessage() mean java.lang.Error")
                .isEmpty();
        assertThat(targetsOfProjectError("com.acme.b.Sub"))
                .as("US1-6: the inherited field `Error err` is java.lang.Error in its declaring file")
                .isEmpty();
    }

    @Test
    void aScopeThatNamesTheHomonymKeepsItsLinks() {
        assertThat(targetsOfProjectError("com.acme.a.SamePackage"))
                .as("US1-2: the same package shadows java.lang")
                .contains("java.method:com.acme.a.Error#of()", "java.method:com.acme.a.Error#getMessage()");
        assertThat(targetsOfProjectError("com.acme.b.Imported"))
                .as("US1-3: a single-type import shadows java.lang")
                .containsExactly("java.method:com.acme.a.Error#of()");
        assertThat(targetsOfProjectError("com.acme.b.OnDemand"))
                .as("US1-3: an explicit on-demand import shadows java.lang")
                .containsExactly("java.method:com.acme.a.Error#of()");
    }

    @Test
    void staticCallsOnJavaLangTypesAreExternal() {
        assertThat(diagnosticsIn("Statics.java", "parseInt(.)"))
                .as("US2-3: the same-package Integer is a project type and resolves")
                .isEmpty();
        assertThat(classificationIn("Statics.java", "println(.)"))
                .as("US2-2: System.out").containsExactly(external());
        assertThat(classificationIn("Statics.java", "printf(..)"))
                .as("US2-2: System.err").containsExactly(external());
        assertThat(classificationIn("Statics.java", "getName()"))
                .as("US2-2: a chained call on Thread").containsExactly(external());
        assertThat(classificationIn("Statics.java", "currentThread()"))
                .as("US2-1: a bare Thread receiver").containsExactly(external());
        assertThat(classificationIn("Statics.java", "go()"))
                .as("US2-4: an unknown name stays unresolved")
                .containsExactly(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED + "/WARN/project-local");
        assertThat(classificationIn("Unimported.java", "of()"))
                .as("US2-1 and RC-002 b: a formerly linked Error.of() is now an external dependency")
                .containsExactly(external());
    }

    @Test
    void aStaticCallOnAnUnshadowedJavaLangTypeIsExternal() throws IOException {
        // US2-1 needs a caller package without its own Integer; com.acme.d qualifies the project type.
        assertThat(links).extracting(Link::targetId)
                .as("a qualified call still links to the project Integer")
                .contains("java.method:com.acme.b.Integer#parseInt(String)");
        write("com/acme/e/Parse.java", """
                package com.acme.e;
                public class Parse {
                    void parse() { Integer.parseInt("1"); }
                }
                """);
        index();
        assertThat(classificationIn("Parse.java", "parseInt(.)"))
                .as("US2-1: Integer.parseInt with a project Integer elsewhere is external")
                .containsExactly(external());
        assertThat(links).filteredOn(link -> link.sourceId().contains("com.acme.e.Parse"))
                .as("and it does not link to the homonym in com.acme.b").isEmpty();
    }

    private List<String> targetsOfProjectError(String callerType) {
        return links.stream()
                .filter(link -> link.sourceId().contains(callerType + "#"))
                .map(Link::targetId)
                .filter(target -> target.contains(PROJECT_ERROR + "#") || target.endsWith(PROJECT_ERROR))
                .distinct()
                .toList();
    }

    private List<Diagnostic> diagnosticsIn(String file, String call) {
        return context.diagnostics().stream()
                .filter(d -> d.sourceLocation() != null && d.sourceLocation().endsWith(file))
                .filter(d -> call.equals(d.details().get("call")))
                .filter(d -> d.code().equals(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED)
                        || d.code().equals(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET))
                .toList();
    }

    private List<String> classificationIn(String file, String call) {
        return diagnosticsIn(file, call).stream()
                .map(d -> d.code() + "/" + d.severity() + "/" + d.details().get("classification"))
                .toList();
    }

    private static String external() {
        return JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET + "/" + DiagnosticSeverity.INFO + "/external";
    }

    private void write(String relative, String source) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + relative, source);
    }
}
