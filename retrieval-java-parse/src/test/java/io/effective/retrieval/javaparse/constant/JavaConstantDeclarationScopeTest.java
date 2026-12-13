package io.effective.retrieval.javaparse.constant;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.sun.source.util.JavacTask;
import io.effective.retrieval.javaparse.constant.FoldResult.Outcome;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 517 (SC-002, JLS 6.3): an annotation written on a type's own declaration lies outside the type's
 * body, so javac reads it in the scope enclosing the type: the compilation unit for a top-level type, the
 * enclosing type for a nested one. None of the type's own or inherited members is in scope there and none of
 * its private members is accessible. javac is the oracle: each probe file holds one {@code @A} site; javac
 * either rejects the file or stores a value, and the folder's site scope must refuse, or fold to that value.
 *
 * <p>The JDK probes check that a JDK supertype ({@code java.io.Serializable}, imported or written
 * package-qualified) no longer turns an own constant into a library unknown in the shared table's mode, while a JDK supertype that does declare the name
 * ({@code ObjectStreamConstants.STREAM_MAGIC}) still refuses as external.
 */
class JavaConstantDeclarationScopeTest {

    private static final JavaParser PARSER = new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));

    private static final Map<String, String> PROBES = new LinkedHashMap<>();

    static {
        PROBES.put("Own", "@A(C) class Own { static final String C = \"x\"; }");
        PROBES.put("Inh", "interface Names { String N = \"n\"; }\n@A(N) class Inh implements Names { }");
        PROBES.put("Priv", "@A(Priv.C) class Priv { private static final String C = \"x\"; }");
        PROBES.put("Qual", "@A(Qual.C) class Qual { static final String C = \"q\"; }");
        PROBES.put("Member", "class Outer { static class Lib { static class Member { static final String X = \"lib\"; } } }\n"
                + "@A(Member.X) class Member extends Outer.Lib { static final String X = \"own\"; }");
        PROBES.put("Nest", "class Nest { static final String O = \"o\";\n"
                + "    @A(O) static class In { static final String O = \"inner\"; } }");
        PROBES.put("Body", "class Body { static final String B = \"b\"; @A(B) void m() { } }");
        PROBES.put("User", "import java.io.Serializable;\n@A(User.TABLE) class User implements Serializable {\n"
                + "    public static final String TABLE = \"SyncopeUser\"; }");
        PROBES.put("Fq", "@A(Fq.TABLE) class Fq implements java.io.Serializable {\n"
                + "    public static final String TABLE = \"fq\"; }");
        PROBES.put("Consts", "import java.io.ObjectStreamConstants;\n"
                + "@A(Consts.NAME) class Consts implements ObjectStreamConstants {\n"
                + "    static final String NAME = \"n\" + STREAM_MAGIC; }");
    }

    /** What the folder must answer for each probe: the folded text, or the refusal. */
    private static final Map<String, Object> EXPECTED = Map.of(
            "Own", Outcome.UNBOUND, "Inh", Outcome.UNBOUND, "Priv", Outcome.UNBOUND,
            "Qual", "q", "Member", "own", "Nest", "o", "Body", "b", "User", "SyncopeUser",
            "Fq", "fq", "Consts", Outcome.EXTERNAL);

    private static final Map<String, CompilationUnit> UNITS = new LinkedHashMap<>();
    private static final Map<String, Object> JAVAC = new LinkedHashMap<>();
    private static final Set<String> REJECTED = new TreeSet<>();

    private static String path(String probe) {
        return "p/" + probe + ".java";
    }

    @BeforeAll
    static void compileEveryProbe() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("p/A.java", "package p;\npublic @interface A { String value(); }\n");
        PROBES.forEach((probe, body) -> sources.put(path(probe), "package p;\n" + body + "\n"));
        List<JavaFileObject> files = new ArrayList<>();
        sources.forEach((path, source) -> files.add(new SimpleJavaFileObject(URI.create("string:///" + path),
                JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        }));
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        JavacTask task = (JavacTask) ToolProvider.getSystemJavaCompiler()
                .getTask(null, null, diagnostics, List.of("-proc:none"), null, files);
        try {
            task.analyze();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        diagnostics.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .forEach(d -> REJECTED.add(d.getSource().getName().replaceAll(".*/p/(\\w+)\\.java", "$1")));
        // With errors in some files analyze() returns nothing; the compiling types are still attributed.
        PROBES.keySet().forEach(probe -> {
            TypeElement type = task.getElements().getTypeElement("p." + probe);
            if (type != null && !REJECTED.contains(probe)) {
                collect(type);
            }
        });
        sources.forEach((path, source) -> UNITS.put(path, PARSER.parse(source).getResult().orElseThrow()));
    }

    private static void collect(Element element) {
        for (AnnotationMirror mirror : element.getAnnotationMirrors()) {
            if (mirror.getAnnotationType().toString().equals("p.A")) {
                Element top = element;
                while (top.getEnclosingElement().getKind() != ElementKind.PACKAGE) {
                    top = top.getEnclosingElement();
                }
                String probe = ((TypeElement) top).getSimpleName().toString();
                mirror.getElementValues().values().forEach(value -> JAVAC.put(probe, value.getValue()));
            }
        }
        element.getEnclosedElements().forEach(JavaConstantDeclarationScopeTest::collect);
    }

    private static FoldResult fold(String probe, boolean sharedTable) {
        var bindings = new JavaSourceBindings(Set.of(), Set.of(), sharedTable);
        UNITS.forEach((path, unit) -> bindings.add(unit, path));
        var site = UNITS.get(path(probe)).findFirst(SingleMemberAnnotationExpr.class,
                a -> a.getNameAsString().equals("A")).orElseThrow();
        var declaringType = JavaConstantTable.declaringType(site.getMemberValue());
        return JavaConstantEvaluator.fold(bindings, site.getMemberValue(),
                JavaConstantTable.siteScope(bindings, site.getMemberValue(), declaringType, path(probe)), path(probe));
    }

    static List<String> probes() {
        return List.copyOf(PROBES.keySet());
    }

    @Test
    void javacRejectsExactlyTheFormsThatNeedTheTypesOwnScope() {
        assertThat(REJECTED).containsExactly("Inh", "Own", "Priv");
        assertThat(JAVAC).as("every compiling probe stored a value").containsOnlyKeys(
                "Qual", "Member", "Nest", "Body", "User", "Fq", "Consts");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("probes")
    void theSiteScopeFoldsWhatJavacStoresAndRefusesWhatJavacRejects(String probe) {
        FoldResult result = fold(probe, true);
        Object expected = EXPECTED.get(probe);
        if (expected instanceof String text) {
            assertThat(result.text()).as(result.outcome() + " " + result.operand()).isEqualTo(text);
            assertThat(JAVAC.get(probe)).as("javac stores the same value").isEqualTo(text);
        } else {
            assertThat(result.outcome()).isEqualTo(expected);
            assertThat(result.folded()).isFalse();
        }
    }

    @Test
    void aJdkSupertypeThatDeclaresTheNameStillRefusesWhereJavacFolds() {
        assertThat(JAVAC.get("Consts")).isEqualTo("n" + java.io.ObjectStreamConstants.STREAM_MAGIC);
        assertThat(fold("Consts", true).operand()).isEqualTo("Consts.NAME");
    }

    @Test
    void withoutTheSharedTablesModeAJdkSupertypeStaysAnUnknown() {
        // MyBatis's own binder (FR-010) keeps the pre-517 answer: no JDK proof.
        FoldResult result = fold("User", false);
        assertThat(result.outcome()).isEqualTo(Outcome.EXTERNAL);
        assertThat(result.operand()).isEqualTo("User.TABLE");
        assertThat(fold("Fq", false).folded()).as("nor is a package-qualified JDK name resolved").isFalse();
    }

    @Test
    void onlyAnAnnotationOnTheDeclarationItselfLeavesTheBody() {
        var unit = UNITS.get(path("Body"));
        var method = unit.findFirst(SingleMemberAnnotationExpr.class).orElseThrow();
        assertThat(JavaConstantTable.onDeclaration(method.getMemberValue(),
                JavaConstantTable.declaringType(method.getMemberValue()))).isFalse();
        var qual = UNITS.get(path("Qual")).findFirst(SingleMemberAnnotationExpr.class).orElseThrow();
        assertThat(JavaConstantTable.onDeclaration(qual.getMemberValue(),
                JavaConstantTable.declaringType(qual.getMemberValue()))).isTrue();
    }
}
