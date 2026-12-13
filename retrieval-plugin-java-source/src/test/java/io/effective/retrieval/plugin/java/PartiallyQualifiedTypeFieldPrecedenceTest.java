package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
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
 * Feature 476 (FR-006, diff r1): a holder field named like a member type wins (JLS §6.5.2). When a type
 * prefix of a dotted call scope has a visible field named by the next segment, the rest is a field
 * access whatever the field's type, so the call never links to the member type of that name. Its own
 * index: each blocked call is reported, and the per-run diagnostic sample (10 per code) would otherwise
 * be shared with {@link PartiallyQualifiedTypeExtractionTest}.
 */
class PartiallyQualifiedTypeFieldPrecedenceTest {
    @TempDir
    Path project;

    private LinkContext context;
    private List<Link> links;

    @BeforeEach
    void index() throws IOException {
        write("com/acme/a/Outer.java", """
                package com.acme.a;
                public class Outer {
                    public static int Prim;
                    public static class Prim { public static void go() {} }
                    public static String Str;
                    public static class Str { public static void go() {} }
                    public static Unknowable Unk;
                    public static class Unk { public static void go() {} }
                    public static class Pair {
                        public static Unknowable Left;
                        public static class Left { public static void go() {} }
                    }
                }
                """);
        write("com/acme/e/SuperHolder.java", """
                package com.acme.e;
                public class SuperHolder {
                    public static int Pub;
                    private static int Priv;
                }
                """);
        write("com/acme/e/SubHolder.java", """
                package com.acme.e;
                public class SubHolder extends SuperHolder {
                    public static class Pub { public static void go() {} }
                    public static class Priv { public static void go() {} }
                }
                """);
        write("com/acme/b/FieldFirst.java", """
                package com.acme.b;
                import com.acme.a.Outer;
                import com.acme.e.SubHolder;
                public class FieldFirst {
                    void primitive() { Outer.Prim.go(); }
                    void string() { Outer.Str.go(); }
                    void unresolvedType() { Outer.Unk.go(); }
                    void deeper() { Outer.Pair.Left.go(); }
                    void packageQualified() { com.acme.a.Outer.Prim.go(); }
                    void inheritedPublic() { SubHolder.Pub.go(); }
                    void inheritedPrivate() { SubHolder.Priv.go(); }
                }
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        links = new ArrayList<>(new JavaCallLinkExtractor().extract(context));
    }

    @Test
    void aFieldNamedLikeTheMemberTypeWins() {
        // Whatever the field's type (mutant 11), and at every prefix (mutant 12).
        assertThat(targetsFrom("com.acme.b.FieldFirst#primitive()")).as("edge: an int field named Prim")
                .doesNotContain("java.method:com.acme.a.Outer.Prim#go()");
        assertThat(targetsFrom("com.acme.b.FieldFirst#string()")).as("edge: a String field named Str")
                .doesNotContain("java.method:com.acme.a.Outer.Str#go()");
        assertThat(targetsFrom("com.acme.b.FieldFirst#unresolvedType()"))
                .as("edge: a field of an unresolvable type named Unk")
                .doesNotContain("java.method:com.acme.a.Outer.Unk#go()");
        assertThat(targetsFrom("com.acme.b.FieldFirst#deeper()")).as("edge: a field at the second prefix")
                .doesNotContain("java.method:com.acme.a.Outer.Pair.Left#go()");
        assertThat(targetsFrom("com.acme.b.FieldFirst#packageQualified()"))
                .as("edge: a field on a prefix after the package segments")
                .doesNotContain("java.method:com.acme.a.Outer.Prim#go()");
        assertThat(targetsFrom("com.acme.b.FieldFirst#inheritedPublic()"))
                .as("edge: a public field inherited from the holder's supertype")
                .doesNotContain("java.method:com.acme.e.SubHolder.Pub#go()");
    }

    @Test
    void aPrivateSupertypeFieldDoesNotBlockTheMemberType() {
        // A private field is not inherited (JLS §8.3), so SubHolder.Priv names the member type.
        assertThat(targetsFrom("com.acme.b.FieldFirst#inheritedPrivate()"))
                .as("control: a private supertype field does not block the member type")
                .containsExactly("java.method:com.acme.e.SubHolder.Priv#go()");
    }

    @Test
    void theBlockedCallsAreStillReported() {
        // Not vacuous: each of the six blocked go() calls was extracted and reported, not dropped.
        assertThat(context.diagnostics().stream()
                .filter(d -> d.sourceLocation() != null && d.sourceLocation().contains("FieldFirst.java"))
                .filter(d -> "go()".equals(d.details().get("call")))
                .map(Diagnostic::code))
                .as("the six blocked go() calls are reported").hasSize(6);
    }

    private List<String> targetsFrom(String sourceSuffix) {
        return links.stream()
                .filter(link -> link.sourceId().endsWith(sourceSuffix))
                .map(Link::targetId)
                .distinct()
                .toList();
    }

    private void write(String relative, String source) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + relative, source);
    }
}
