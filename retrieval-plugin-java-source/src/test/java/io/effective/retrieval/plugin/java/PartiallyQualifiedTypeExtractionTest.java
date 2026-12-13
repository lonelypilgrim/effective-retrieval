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
 * Feature 476 (TQ-002): a partially qualified type name, a member type written as {@code Outer.Inner}
 * where {@code Outer} is a simple name in scope, indexed end to end. Java resolves the first segment
 * by the ordinary scope rules (JLS §6.5.5.2) and then names a member type of it, declared or inherited
 * (JLS §8.5). ER used to treat every dotted name as fully qualified, so these calls got no link.
 */
class PartiallyQualifiedTypeExtractionTest {
    private static final String INNER = "java.method:com.acme.a.Outer.Inner#";

    @TempDir
    Path project;

    private LinkContext context;
    private List<Link> links;

    @BeforeEach
    void index() throws IOException {
        write("com/acme/a/Outer.java", """
                package com.acme.a;
                public class Outer {
                    public static void helper() {}
                    public static class Inner {
                        public Inner() {}
                        public void ping() {}
                        public static Inner make() { return null; }
                    }
                    public static class Mid {
                        public static class Deep { public void dive() {} public static void sink() {} }
                    }
                }
                """);
        write("com/acme/b/Imported.java", """
                package com.acme.b;
                import com.acme.a.Outer;
                public class Imported {
                    private Outer.Inner field;
                    void fieldCall() { field.ping(); }
                    void localCall() { Outer.Inner x = new Outer.Inner(); x.ping(); }
                    void staticCall() { Outer.Inner.make(); }
                    void param(Outer.Inner p) { p.ping(); }
                    void deep(Outer.Mid.Deep d) { d.dive(); }
                    void control() { Outer.helper(); }
                    void fqnStatic() { com.acme.a.Outer.Inner.make(); }
                    void deepStatic() { Outer.Mid.Deep d = null; d.dive(); }
                    void cast(Object o) { ((Outer.Inner) o).ping(); }
                    void deepStaticCall() { Outer.Mid.Deep.sink(); }
                }
                """);
        write("com/acme/a/SamePackage.java", """
                package com.acme.a;
                public class SamePackage {
                    void param(Outer.Inner p) { p.ping(); }
                }
                """);
        write("com/acme/b/OnDemand.java", """
                package com.acme.b;
                import com.acme.a.*;
                public class OnDemand {
                    void param(Outer.Inner p) { p.ping(); }
                }
                """);
        write("com/acme/c/Base.java", """
                package com.acme.c;
                public class Base {
                    public static class Shared { public void share() {} }
                }
                """);
        write("com/acme/c/Child.java", """
                package com.acme.c;
                public class Child extends Base {
                }
                """);
        write("com/acme/b/Inherits.java", """
                package com.acme.b;
                import com.acme.c.Child;
                public class Inherits {
                    void param(Child.Shared s) { s.share(); }
                }
                """);
        write("com/acme/b/Shadows.java", """
                package com.acme.b;
                import com.acme.a.Outer;
                public class Shadows {
                    private org.other.Box Outer;
                    void field() { Outer.Inner.make(); }
                    void typedLocal() { org.other.Box Outer = null; Outer.Inner.make(); }
                    void untypedVar() { var Outer = org.other.Box.get(); Outer.Inner.make(); }
                }
                """);
        write("com/acme/d/Fallback.java", """
                package com.acme.d;
                public class Fallback {
                    void param(Outer.Inner p) { p.ping(); }
                    void staticCall() { Outer.Inner.make(); }
                }
                """);
        write("com/acme/c/FieldBase.java", """
                package com.acme.c;
                public class FieldBase {
                    protected Object Outer;
                }
                """);
        write("com/acme/b/InheritsField.java", """
                package com.acme.b;
                import com.acme.a.Outer;
                import com.acme.c.FieldBase;
                public class InheritsField extends FieldBase {
                    void inherited() { Outer.Inner.make(); }
                }
                """);
        write("com/acme/b/Unknown.java", """
                package com.acme.b;
                import com.acme.a.Outer;
                public class Unknown {
                    void missingHolder() { Missing.Inner.make(); }
                    void missingMember() { Outer.Missing.make(); }
                    void packageQualifiedTopLevel() { com.acme.a.Outer.helper(); }
                }
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        links = new ArrayList<>(new JavaCallLinkExtractor().extract(context));
    }

    @Test
    void theControlCallThroughTheSimpleNameLinks() {
        assertThat(targetsFrom("com.acme.b.Imported#control()"))
                .as("control: Outer.helper() resolves through the single-type import today")
                .containsExactly("java.method:com.acme.a.Outer#helper()");
    }

    @Test
    void anImportedOuterTypeQualifiesItsMemberType() {
        assertThat(targetsFrom("com.acme.b.Imported#fieldCall()"))
                .as("US1-1: a field declared Outer.Inner").contains(INNER + "ping()");
        assertThat(targetsFrom("com.acme.b.Imported#param(Outer.Inner)"))
                .as("US1-1: a parameter declared Outer.Inner").contains(INNER + "ping()");
        assertThat(targetsFrom("com.acme.b.Imported#localCall()"))
                .as("US1-2: a local and a constructor written Outer.Inner")
                .contains(INNER + "ping()", "java.constructor:com.acme.a.Outer.Inner#<init>()");
        assertThat(targetsFrom("com.acme.b.Imported#staticCall()"))
                .as("US1-3: a static call on Outer.Inner").contains(INNER + "make()");
        assertThat(targetsFrom("com.acme.b.Imported#cast(Object)"))
                .as("US1-1: a cast to Outer.Inner").contains(INNER + "ping()");
    }

    @Test
    void aFullyQualifiedStaticCallOnAMemberTypeLinks() {
        assertThat(targetsFrom("com.acme.b.Imported#fqnStatic()"))
                .as("US1-3: com.acme.a.Outer.Inner.make() names the type by its FQN")
                .contains(INNER + "make()");
    }

    @Test
    void everyScopeTierResolvesTheFirstSegment() {
        assertThat(targetsFrom("com.acme.a.SamePackage#param(Outer.Inner)"))
                .as("US1-4: Outer in the same package").contains(INNER + "ping()");
        assertThat(targetsFrom("com.acme.b.OnDemand#param(Outer.Inner)"))
                .as("US1-4: Outer through an on-demand import").contains(INNER + "ping()");
        assertThat(targetsFrom("com.acme.d.Fallback#param(Outer.Inner)"))
                .as("US1-4: a unique Outer through the project-wide fallback").contains(INNER + "ping()");
        assertThat(targetsFrom("com.acme.d.Fallback#staticCall()"))
                .as("US1-4: a static call through the fallback").contains(INNER + "make()");
    }

    @Test
    void threeSegmentsResolve() {
        assertThat(targetsFrom("com.acme.b.Imported#deep(Outer.Mid.Deep)"))
                .as("US2-1: three segments").contains("java.method:com.acme.a.Outer.Mid.Deep#dive()");
        assertThat(targetsFrom("com.acme.b.Imported#deepStatic()"))
                .as("US2-1: a local declared with three segments").contains("java.method:com.acme.a.Outer.Mid.Deep#dive()");
        assertThat(targetsFrom("com.acme.b.Imported#deepStaticCall()"))
                .as("US2-1: a static call through three segments, no field on any prefix")
                .contains("java.method:com.acme.a.Outer.Mid.Deep#sink()");
    }

    @Test
    void aVariableNamedLikeTheHolderShadowsIt() {
        // JLS §6.5.2: a leading name that is a variable in scope makes Outer.Inner a field access, so the
        // call never reaches the member type Outer.Inner, whatever the variable's type (mutant 6).
        assertThat(targetsFrom("com.acme.b.Shadows#field()")).as("edge: a field named Outer")
                .doesNotContain(INNER + "make()");
        assertThat(targetsFrom("com.acme.b.Shadows#typedLocal()")).as("edge: a local named Outer")
                .doesNotContain(INNER + "make()");
        assertThat(targetsFrom("com.acme.b.Shadows#untypedVar()")).as("edge: an untyped var named Outer")
                .doesNotContain(INNER + "make()");
        assertThat(targetsFrom("com.acme.b.InheritsField#inherited()"))
                .as("edge: an inherited field named Outer, of an external type").doesNotContain(INNER + "make()");
        // Not vacuous: each shadowed make() call was still extracted and reported, not dropped.
        assertThat(diagnostics("Shadows.java")).as("the three shadowed make() calls are reported")
                .filteredOn(d -> "make()".equals(d.details().get("call"))).hasSize(3);
        assertThat(diagnostics("InheritsField.java")).as("the inherited-field make() call is reported")
                .filteredOn(d -> "make()".equals(d.details().get("call"))).hasSize(1);
    }

    @Test
    void aPackageQualifiedStaticCallOnATopLevelTypeLinks() {
        assertThat(targetsFrom("com.acme.b.Unknown#packageQualifiedTopLevel()"))
                .as("US2-2: com.acme.a.Outer.helper() names a top-level type by its FQN")
                .containsExactly("java.method:com.acme.a.Outer#helper()");
    }

    @Test
    void anUnknownDottedScopeStaysUnresolved() {
        // FR-006: only an indexed type becomes the scope's type, so the pre-476 unresolved diagnostic
        // stays (mutant 9: drop the indexed check).
        assertThat(targetsFrom("com.acme.b.Unknown#missingHolder()")).as("edge: unknown holder").isEmpty();
        assertThat(targetsFrom("com.acme.b.Unknown#missingMember()")).as("edge: missing member").isEmpty();
        assertThat(diagnostics("Unknown.java")).as("both make() calls are reported as unresolved")
                .filteredOn(d -> "make()".equals(d.details().get("call")))
                .extracting(Diagnostic::code)
                .containsExactly(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED,
                        JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED);
    }

    @Test
    void anInheritedMemberTypeIsADocumentedLimit() {
        // Java resolves Child.Shared to Base.Shared (JLS §8.5). Feature 346's rule, which 476 applies,
        // links only an assembled name that is indexed, so the inherited case stays unlinked, as it does
        // on the inheritance path.
        assertThat(targetsFrom("com.acme.b.Inherits#param(Child.Shared)"))
                .as("limit: a member type reached through a subtype").isEmpty();
    }

    private List<String> targetsFrom(String sourceSuffix) {
        return links.stream()
                .filter(link -> link.sourceId().endsWith(sourceSuffix))
                .map(Link::targetId)
                .distinct()
                .toList();
    }

    private List<Diagnostic> diagnostics(String file) {
        return context.diagnostics().stream()
                .filter(d -> d.sourceLocation() != null && d.sourceLocation().contains(file))
                .toList();
    }

    private void write(String relative, String source) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + relative, source);
    }
}
