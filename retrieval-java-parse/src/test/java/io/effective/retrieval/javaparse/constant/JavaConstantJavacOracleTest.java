package io.effective.retrieval.javaparse.constant;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.sun.source.util.JavacTask;
import io.effective.retrieval.javaparse.constant.FoldResult.Outcome;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 517 (FR-002, constitution evidence rules): javac is the oracle for the shared evaluator. Every case
 * expression is compiled by the JDK's own compiler as the initializer of a {@code static final} field, and
 * javac's constant value ({@link VariableElement#getConstantValue()}) is set against the evaluator's fold of
 * the same expression written at the same site:
 * <ul>
 *   <li>whatever the evaluator folds, javac folds to an equal value of the same class (JLS 15.18 string
 *       conversion, 5.6 numeric promotion, overflow, signed literals, escapes, text blocks);</li>
 *   <li>whatever javac does not treat as a constant, the evaluator refuses;</li>
 *   <li>the evaluator may refuse a form javac folds (it supports a subset of JLS 15.29), and exactly the
 *       listed forms are such refusals, so a widened or narrowed subset shows up here.</li>
 * </ul>
 */
class JavaConstantJavacOracleTest {

    private static final JavaParser PARSER = new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));
    private static final String SITE = "p/Site.java";
    private static final String K = """
            package p;
            public interface K {
                String A = "/a";
                boolean T = true;
                int N = 7;
                Integer BOXED = 1;
            }
            """;
    private static final String M = """
            package p;
            public class M {
                public static String S = "s";
                public static final String NUL = null;
                public static final String CALL = String.valueOf(1);
                public static final String BLANK;
                static {
                    BLANK = "b";
                }
            }
            """;

    /** One case: the field type javac compiles it under, the expression, and the evaluator's expected result. */
    record Case(String type, String expression, Object folds, Outcome refuses) {
        static Case folds(String type, String expression, Object value) {
            return new Case(type, expression, value, null);
        }

        static Case refuses(String type, String expression, Outcome outcome) {
            return new Case(type, expression, null, outcome);
        }

        @Override
        public String toString() {
            return type + " " + expression;
        }
    }

    private static final List<Case> CASES = List.of(
            Case.folds("String", "\"/a\" + \"/b\"", "/a/b"),
            Case.folds("String", "\"v\" + 1", "v1"),
            Case.folds("String", "\"v\" + 'c'", "vc"),
            Case.folds("String", "\"v\" + true", "vtrue"),
            Case.folds("String", "1 + 2 + \"x\"", "3x"),
            Case.folds("String", "\"x\" + 1 + 2", "x12"),
            Case.folds("String", "'a' + 'b' + \"c\"", "195c"),
            Case.folds("String", "\"\" + ('a' + 'b')", "195"),
            Case.folds("String", "\"\" + 1.5f", "1.5"),
            Case.folds("String", "\"\" + 0.1f", "0.1"),
            Case.folds("String", "\"\" + 1e10", "1.0E10"),
            Case.folds("String", "\"\" + 1L", "1"),
            Case.folds("String", "\"\" + 0x10 + 010 + 0b11", "1683"),
            Case.folds("String", "\"\" + 1_000", "1000"),
            Case.folds("String", "\"\" + -2147483648", "-2147483648"),
            Case.folds("String", "\"\" + -9223372036854775808L", "-9223372036854775808"),
            Case.folds("String", "\"\" + -0.0", "-0.0"),
            Case.folds("String", "\"\" + 3.0f + 1", "3.01"),
            Case.folds("String", "\"\" + (1 + 2) + (3 + 4)", "37"),
            Case.folds("String", "\"\\t\" + \"\\u0041\"", "\tA"),
            Case.folds("String", "\"\"\"\n        a\n        \"\"\" + \"b\"", "a\nb"),
            Case.folds("String", "K.A + K.T", "/atrue"),
            Case.folds("boolean", "K.T", true),
            Case.folds("int", "2147483647 + 1", Integer.MIN_VALUE),
            Case.folds("long", "9223372036854775807L + 1", Long.MIN_VALUE),
            Case.folds("long", "1 + 2L", 3L),
            Case.folds("float", "1 + 2.5f", 3.5f),
            Case.folds("double", "0.1 + 0.2", 0.1 + 0.2),
            Case.folds("double", "1.0f + 1.0", 2.0),
            Case.folds("float", "3.4028235e38f + 3.4028235e38f", Float.POSITIVE_INFINITY),
            Case.folds("int", "-'a'", -97),
            Case.folds("int", "+'a'", 97),
            Case.folds("char", "'a'", 'a'),
            Case.folds("double", "0x1p3", 8.0),
            // Not constants to javac either: the evaluator must refuse.
            Case.refuses("String", "String.valueOf(1)", Outcome.UNSUPPORTED_FORM),
            Case.refuses("String", "\"a\" + null", Outcome.UNSUPPORTED_FORM),
            Case.refuses("String", "\"a\" + M.S", Outcome.NOT_CONSTANT),
            Case.refuses("String", "\"a\" + M.NUL", Outcome.NOT_CONSTANT),
            Case.refuses("String", "\"a\" + M.CALL", Outcome.NOT_CONSTANT),
            Case.refuses("String", "\"a\" + M.BLANK", Outcome.NOT_CONSTANT),
            Case.refuses("String", "\"a\" + K.BOXED", Outcome.NOT_CONSTANT),
            // Constants to javac outside the supported subset: refused, never guessed.
            Case.refuses("int", "1 - 2", Outcome.UNSUPPORTED_FORM),
            Case.refuses("String", "true ? \"a\" : \"b\"", Outcome.UNSUPPORTED_FORM),
            Case.refuses("String", "(String) \"a\"", Outcome.UNSUPPORTED_FORM),
            Case.refuses("String", "\"\" + (char) 65", Outcome.UNSUPPORTED_FORM),
            Case.refuses("boolean", "!K.T", Outcome.UNSUPPORTED_FORM),
            Case.refuses("String", "\"\" + K.N", Outcome.NOT_CONSTANT));

    /** The refusals javac folds: the evaluator's supported subset stops exactly here. */
    private static final Set<String> SUBSET_REFUSALS = Set.of("1 - 2", "true ? \"a\" : \"b\"", "(String) \"a\"",
            "\"\" + (char) 65", "!K.T", "\"\" + K.N");

    private static Map<String, Object> javacConstants;
    private static JavaSourceBindings bindings;

    @BeforeAll
    static void compileEveryCase() {
        StringBuilder site = new StringBuilder("package p;\nclass Site {\n");
        IntStream.range(0, CASES.size()).forEach(i -> site.append("    static final ").append(CASES.get(i).type())
                .append(" V").append(i).append(" = ").append(CASES.get(i).expression()).append(";\n"));
        site.append("}\n");
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put(SITE, site.toString());
        sources.put("p/K.java", K);
        sources.put("p/M.java", M);
        javacConstants = javacConstants(sources);
        bindings = new JavaSourceBindings(Set.of(), Set.of());
        sources.forEach((path, source) -> bindings.add(PARSER.parse(source).getResult().orElseThrow(), path));
    }

    private static Map<String, Object> javacConstants(Map<String, String> sources) {
        List<JavaFileObject> units = new ArrayList<>();
        sources.forEach((path, source) -> units.add(new SimpleJavaFileObject(URI.create("string:///" + path),
                JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        }));
        StringWriter errors = new StringWriter();
        var compiler = ToolProvider.getSystemJavaCompiler();
        JavacTask task = (JavacTask) compiler.getTask(errors, null, null, List.of("-proc:none"), null, units);
        try {
            task.analyze();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        assertThat(errors.toString()).as("javac compiles every case").isEmpty();
        TypeElement type = task.getElements().getTypeElement("p.Site");
        Map<String, Object> constants = new LinkedHashMap<>();
        type.getEnclosedElements().stream().filter(e -> e.getKind() == ElementKind.FIELD)
                .map(VariableElement.class::cast)
                .forEach(field -> constants.put(field.getSimpleName().toString(), field.getConstantValue()));
        return constants;
    }

    static Stream<Arguments> cases() {
        return IntStream.range(0, CASES.size()).mapToObj(i -> Arguments.of(i, CASES.get(i)));
    }

    private static FoldResult fold(String expression) {
        return JavaConstantEvaluator.fold(bindings, PARSER.parseExpression(expression).getResult().orElseThrow(),
                bindings.owner("p.Site", SITE), SITE);
    }

    @ParameterizedTest(name = "{1}")
    @MethodSource("cases")
    void theEvaluatorNeverDisagreesWithJavac(int index, Case c) {
        FoldResult result = fold(c.expression());
        Object javac = javacConstants.get("V" + index);
        if (c.refuses() == null) {
            assertThat(result.outcome()).as(result.operand()).isEqualTo(Outcome.FOLDED);
            assertThat(result.value()).isEqualTo(c.folds()).isInstanceOf(c.folds().getClass());
            assertThat(javac).as("javac folds it to the same value of the same class").isEqualTo(result.value())
                    .isInstanceOf(result.value().getClass());
        } else {
            assertThat(result.outcome()).isEqualTo(c.refuses());
            assertThat(result.value()).isNull();
            assertThat(javac == null).as("javac treats it as a constant exactly when it is a listed subset refusal")
                    .isEqualTo(!SUBSET_REFUSALS.contains(c.expression()));
        }
    }

    @Test
    void theSubsetRefusalsAreExactlyTheCasesJavacFoldsAndTheEvaluatorRefuses() {
        Set<String> observed = new TreeSet<>();
        for (int i = 0; i < CASES.size(); i++) {
            if (javacConstants.get("V" + i) != null && !fold(CASES.get(i).expression()).folded()) {
                observed.add(CASES.get(i).expression());
            }
        }
        assertThat(observed).containsExactlyInAnyOrderElementsOf(SUBSET_REFUSALS);
        assertThat(CASES.stream().filter(c -> c.refuses() != null && !SUBSET_REFUSALS.contains(c.expression())))
                .as("non-constant controls are present").hasSize(7);
    }
}
