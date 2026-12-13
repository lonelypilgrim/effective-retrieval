package io.effective.retrieval.javaparse.constant;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.StaticJavaParser;
import io.effective.retrieval.javaparse.constant.FoldResult.Outcome;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Feature 517 plan Tests #1: the shared evaluator's fold API, one rule per case. Each case folds an
 * annotation value expression written in a named owner type of a small source set.
 */
class JavaConstantEvaluatorTest {

    private static final JavaParser PARSER = new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));

    private static FoldResult fold(Map<String, String> sources, String ownerName, String sitePath, String expression) {
        var bindings = new JavaSourceBindings(Set.of(), Set.of());
        sources.forEach((path, source) -> bindings.add(PARSER.parse(source).getResult().orElseThrow(), path));
        var owner = bindings.owner(ownerName, sitePath);
        assertThat(owner).as("owner %s in %s", ownerName, sitePath).isNotNull();
        return JavaConstantEvaluator.fold(bindings, PARSER.parseExpression(expression).getResult().orElseThrow(), owner,
                sitePath);
    }

    private static Map<String, String> files(String... pathThenSource) {
        Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < pathThenSource.length; i += 2) {
            files.put(pathThenSource[i], pathThenSource[i + 1]);
        }
        return files;
    }

    private static final String SITE = "p/Site.java";

    private static FoldResult inSite(String siteBody, String expression, String... others) {
        String[] all = new String[others.length + 2];
        all[0] = SITE;
        all[1] = "package p;\n" + siteBody;
        System.arraycopy(others, 0, all, 2, others.length);
        return fold(files(all), "p.Site", SITE, expression);
    }

    @Test
    void literalsConcatenationParenthesesAndSignFoldWithoutLookups() {
        FoldResult result = inSite("class Site {}", "\"/a\" + (\"/b\" + -1) + 'c' + true");
        assertThat(result.outcome()).isEqualTo(Outcome.FOLDED);
        assertThat(result.text()).isEqualTo("/a/b-1ctrue");
        assertThat(result.consultedPaths()).containsExactly(SITE);
        assertThat(result.crossFile()).isFalse();
        assertThat(JavaConstantEvaluator.nameFree(StaticJavaParser.parseExpression("\"/a\" + (\"b\")"))).isTrue();
        assertThat(JavaConstantEvaluator.nameFree(StaticJavaParser.parseExpression("\"/a\" + B"))).isFalse();
    }

    @Test
    void textBlockFolds() {
        assertThat(inSite("class Site {}", "\"\"\"\n  /tb\"\"\"").text()).isEqualTo("/tb");
    }

    @Test
    void sameTypeConstantFoldsAndIsNotCrossFileEvenWithOtherFilesIndexed() {
        FoldResult result = inSite("class Site { static final String X = \"/x\"; }", "X + \"/y\"",
                "p/Other.java", "package p; class Other { static final String X = \"/other\"; }");
        assertThat(result.text()).isEqualTo("/x/y");
        assertThat(result.consultedPaths()).containsExactly(SITE);
        assertThat(result.crossFile()).isFalse();
    }

    @Test
    void enclosingTypeConstantFolds() {
        var sources = files(SITE, "package p; class Site { static final String X = \"/x\"; static class Inner {} }");
        assertThat(fold(sources, "p.Site.Inner", SITE, "X").text()).isEqualTo("/x");
    }

    @Test
    void inheritedConstantFromAnotherFileFoldsAndIsCrossFile() {
        FoldResult result = inSite("class Site extends Base {}", "X",
                "p/Base.java", "package p; class Base { static final String X = \"/base\"; }");
        assertThat(result.text()).isEqualTo("/base");
        assertThat(result.consultedPaths()).contains(SITE, "p/Base.java");
        assertThat(result.crossFile()).isTrue();
    }

    @Test
    void singleStaticImportFolds() {
        FoldResult result = fold(files(SITE, "package p; import static q.Paths.ROOT; class Site {}",
                "q/Paths.java", "package q; public class Paths { public static final String ROOT = \"/root\"; }"),
                "p.Site", SITE, "ROOT");
        assertThat(result.text()).isEqualTo("/root");
        assertThat(result.crossFile()).isTrue();
    }

    @Test
    void onDemandStaticImportFolds() {
        FoldResult result = fold(files(SITE, "package p; import static q.Paths.*; class Site {}",
                "q/Paths.java", "package q; public class Paths { public static final String ROOT = \"/root\"; }"),
                "p.Site", SITE, "ROOT");
        assertThat(result.text()).isEqualTo("/root");
    }

    @Test
    void crossPackageQualifiedNameFolds() {
        FoldResult result = fold(files(SITE, "package p; import q.Tables; class Site {}",
                "q/Tables.java", "package q; public interface Tables { String USER = \"SyncopeUser\"; }"),
                "p.Site", SITE, "Tables.USER");
        assertThat(result.text()).isEqualTo("SyncopeUser");
        assertThat(result.consultedPaths()).contains("q/Tables.java");
    }

    @Test
    void unboundNameRefusesNamesTheOperandAndIsCrossFileWithOnlyTheOwnFileConsulted() {
        FoldResult result = inSite("class Site {}", "Missing.PATH + \"/x\"");
        assertThat(result.outcome()).isEqualTo(Outcome.UNBOUND);
        assertThat(result.operand()).isEqualTo("Missing.PATH");
        assertThat(result.asWritten()).isEqualTo("Missing.PATH + \"/x\"");
        assertThat(result.value()).isNull();
        assertThat(result.consultedPaths()).containsExactly(SITE);
        assertThat(result.crossFile()).isTrue();
    }

    @Test
    void libraryConstantIsExternalAndNotCrossFile() {
        FoldResult result = inSite("import javax.ws.rs.core.MediaType; class Site {}", "MediaType.APPLICATION_JSON");
        assertThat(result.outcome()).isEqualTo(Outcome.EXTERNAL);
        assertThat(result.operand()).isEqualTo("MediaType.APPLICATION_JSON");
        assertThat(result.crossFile()).isFalse();
    }

    @Test
    void anOwnConstantUnderALibrarySupertypeRefusesAsExternalNotAsNonConstant() {
        // A library supertype may declare a member type named String (JLS 6.4.1), so the field's type is not
        // provably java.lang.String from source; the refusal names the library, not the field's constancy.
        FoldResult result = inSite("import javax.ws.rs.core.Application; class Site extends Application {"
                + " static final String ROOT = \"/kb\"; }", "ROOT");
        assertThat(result.outcome()).isEqualTo(Outcome.EXTERNAL);
        assertThat(result.operand()).isEqualTo("ROOT");
        FoldResult projectParent = inSite("class Site extends Base { static final String ROOT = \"/kb\"; }", "ROOT",
                "p/Base.java", "package p; class Base {}");
        assertThat(projectParent.text()).isEqualTo("/kb");
    }

    @Test
    void libraryConstantThroughStaticImportIsExternal() {
        FoldResult result = inSite("import static javax.ws.rs.core.MediaType.APPLICATION_JSON; class Site {}",
                "APPLICATION_JSON");
        assertThat(result.outcome()).isEqualTo(Outcome.EXTERNAL);
        assertThat(result.crossFile()).isFalse();
    }

    @Test
    void nonConstantFieldsRefuseAsNotConstant() {
        String site = "class Site { static String MUTABLE = \"/m\"; static final int NUMBER = 1; String instance = \"/i\"; }";
        assertThat(inSite(site, "MUTABLE").outcome()).isEqualTo(Outcome.NOT_CONSTANT);
        assertThat(inSite(site, "NUMBER").outcome()).isEqualTo(Outcome.NOT_CONSTANT);
        assertThat(inSite(site, "instance").outcome()).isEqualTo(Outcome.NOT_CONSTANT);
        FoldResult call = inSite("class Site { static final String C = compute(); static String compute() { return \"\"; } }", "C");
        assertThat(call.outcome()).isEqualTo(Outcome.NOT_CONSTANT);
        assertThat(call.operand()).isEqualTo("C");
    }

    @Test
    void methodCallAtTheSiteIsAnUnsupportedForm() {
        FoldResult result = inSite("class Site {}", "\"/a\" + String.valueOf(1)");
        assertThat(result.outcome()).isEqualTo(Outcome.UNSUPPORTED_FORM);
        assertThat(result.operand()).isEqualTo("String.valueOf(1)");
    }

    @Test
    void cycleRefusesNamingTheSiteOperand() {
        // Qualified, so neither reference is an illegal forward one (JLS 8.3.3): the cycle is all that is left.
        FoldResult result = inSite("class Site { static final String A = Site.B; static final String B = Site.A; }", "A");
        assertThat(result.outcome()).isEqualTo(Outcome.CYCLE);
        assertThat(result.operand()).isEqualTo("A");
    }

    @Test
    void illegalForwardReferenceRefuses() {
        FoldResult result = inSite("class Site { static final String A = B; static final String B = \"/b\"; }", "A");
        assertThat(result.outcome()).isEqualTo(Outcome.FORWARD_REFERENCE);
        assertThat(result.operand()).isEqualTo("A");
    }

    @Test
    void referenceChainBeyondTheBoundRefusesNamingTheBound() {
        // Declared last-to-first so no reference is a forward one; C0 reaches C19 through 19 references.
        String reversed = IntStream.iterate(19, i -> i >= 0, i -> i - 1).mapToObj(i -> "static final String C" + i
                + " = " + (i == 19 ? "\"/end\"" : "C" + (i + 1)) + ";").collect(Collectors.joining(" "));
        FoldResult result = inSite("class Site { " + reversed + " }", "C0");
        assertThat(result.outcome()).isEqualTo(Outcome.LIMIT);
        assertThat(result.operand()).isEqualTo("references");
        assertThat(result.crossFile()).as("a bound reached with names may hide a lookup: a dependence").isTrue();
    }

    @Test
    void firstUnfoldableOperandIsTakenLeftToRight() {
        assertThat(inSite("class Site {}", "Missing.A + String.valueOf(1)").operand()).isEqualTo("Missing.A");
        assertThat(inSite("class Site {}", "String.valueOf(1) + Missing.A").operand()).isEqualTo("String.valueOf(1)");
        assertThat(inSite("class Site {}", "String.valueOf(1) + Missing.A").crossFile())
                .as("the right operand's unbound name is still a dependence").isTrue();
    }

    @Test
    void ambiguousOnDemandImportsNeverPick() {
        FoldResult result = fold(files(SITE, "package p; import static q.A.*; import static r.B.*; class Site {}",
                "q/A.java", "package q; public class A { public static final String X = \"/a\"; }",
                "r/B.java", "package r; public class B { public static final String X = \"/b\"; }"),
                "p.Site", SITE, "X");
        assertThat(result.folded()).isFalse();
        assertThat(result.outcome()).isEqualTo(Outcome.AMBIGUOUS);
        assertThat(result.operand()).isEqualTo("X");
        assertThat(result.crossFile()).isTrue();
    }

    @Test
    void consultedPathsKeepAMissOnTheWayToAHit() {
        // Inner's supertype Base (another file) is searched, and misses, before the enclosing Site supplies X.
        var sources = files(SITE, "package p; class Site { static final String X = \"/x\"; static class Inner extends Base {} }",
                "p/Base.java", "package p; class Base { }");
        FoldResult result = fold(sources, "p.Site.Inner", SITE, "X");
        assertThat(result.text()).isEqualTo("/x");
        assertThat(result.consultedPaths()).contains("p/Base.java");
        assertThat(result.crossFile()).isTrue();
    }

    @Test
    void consultedPathsKeepTheFilesSearchedByAMiss() {
        FoldResult result = inSite("class Site extends Base {}", "NOPE", "p/Base.java", "package p; class Base { }");
        assertThat(result.outcome()).isEqualTo(Outcome.UNBOUND);
        assertThat(result.consultedPaths()).contains(SITE, "p/Base.java");
    }

    @Test
    void numericValueIsRefusedWhereTextIsRequired() {
        FoldResult result = inSite("class Site {}", "1 + 2").requireText();
        assertThat(result.outcome()).isEqualTo(Outcome.UNSUPPORTED_FORM);
        assertThat(result.operand()).isEqualTo("1 + 2");
    }

    @Test
    void anOwnerlessSiteRefusesANameAsUnbound() {
        var bindings = new JavaSourceBindings(Set.of(), Set.of());
        FoldResult named = JavaConstantEvaluator.fold(bindings, StaticJavaParser.parseExpression("A.B"), null, SITE);
        assertThat(named.outcome()).isEqualTo(Outcome.UNBOUND);
        assertThat(named.crossFile()).isTrue();
        FoldResult literal = JavaConstantEvaluator.fold(bindings, StaticJavaParser.parseExpression("\"/l\""), null, SITE);
        assertThat(literal.text()).isEqualTo("/l");
        assertThat(literal.crossFile()).isFalse();
    }

    @Test
    void nestingBeyondTheDepthBoundRefusesNamingTheBound() {
        String nested = "(".repeat(70) + "\"/a\"" + ")".repeat(70);
        FoldResult result = inSite("class Site {}", nested);
        assertThat(result.outcome()).isEqualTo(Outcome.LIMIT);
        assertThat(result.operand()).isEqualTo("depth");
        assertThat(inSite("class Site {}", "(".repeat(60) + "\"/a\"" + ")".repeat(60)).text())
                .as("just inside the bound still folds").isEqualTo("/a");
    }

    @Test
    void textBeyondTheBoundRefusesNamingTheBoundWhetherWrittenOrConcatenated() {
        String half = "x".repeat(JavaConstantEvaluator.TEXT_LIMIT / 2 + 1);
        FoldResult concatenated = inSite("class Site { static final String H = \"" + half + "\"; }", "H + H");
        assertThat(concatenated.outcome()).isEqualTo(Outcome.LIMIT);
        assertThat(concatenated.operand()).isEqualTo("text");
        FoldResult written = inSite("class Site {}", "\"" + "y".repeat(JavaConstantEvaluator.TEXT_LIMIT + 1) + "\"");
        assertThat(written.outcome()).isEqualTo(Outcome.LIMIT);
        assertThat(written.operand()).isEqualTo("text");
        assertThat(written.crossFile()).as("a name-free value hides no lookup").isFalse();
        assertThat(concatenated.crossFile()).isTrue();
        assertThat(inSite("class Site { static final String H = \"" + half + "\"; }", "H").text()).hasSize(half.length());
    }

    @Test
    void aDoublingChainExhaustsTheStepBudgetInsteadOfGrowingWithoutBound() {
        // D0 = D1 + D1, ..., D9 = "x": 1,024 leaves within ten references, past the per-fold step budget.
        String reversed = IntStream.iterate(9, i -> i >= 0, i -> i - 1).mapToObj(i -> "static final String D" + i
                + " = " + (i == 9 ? "\"x\"" : "D" + (i + 1) + " + D" + (i + 1)) + ";").collect(Collectors.joining(" "));
        FoldResult result = inSite("class Site { " + reversed + " }", "D0");
        assertThat(result.outcome()).isEqualTo(Outcome.LIMIT);
        assertThat(result.operand()).isEqualTo("steps");
        assertThat(inSite("class Site { " + reversed + " }", "D4").text()).as("a smaller chain fits the budget")
                .isEqualTo("x".repeat(32));
    }

    @Test
    void eachFoldedPartKeepsTheFileAndLineItWasWrittenOn() {
        var bindings = new JavaSourceBindings(Set.of(), Set.of());
        bindings.add(PARSER.parse("package p;\nclass Site {\n}\n").getResult().orElseThrow(), SITE);
        bindings.add(PARSER.parse("package p;\npublic interface Names {\n\n    String ROOT = \"/api\";\n}\n")
                .getResult().orElseThrow(), "p/Names.java");
        var text = new JavaConstantEvaluator(bindings).text(PARSER.parseExpression("Names.ROOT + \"/x\"").getResult()
                .orElseThrow(), bindings.owner("p.Site", SITE), Set.of());
        assertThat(text.value()).isEqualTo("/api/x");
        assertThat(text.parts()).extracting(JavaConstantEvaluator.Part::value).containsExactly("/api", "/x");
        assertThat(text.parts().get(0).origin()).extracting(SourceOrigin::path, SourceOrigin::startLine)
                .containsExactly("p/Names.java", 4);
        assertThat(text.parts().get(1).origin().path()).as("the site's own literal").isEqualTo(SITE);
    }

    @Test
    void requireTextPassesTextAndRefusalsThroughUnchanged() {
        FoldResult text = inSite("class Site {}", "\"/a\"");
        assertThat(text.requireText()).isSameAs(text);
        FoldResult refusal = inSite("class Site {}", "Missing.A");
        assertThat(refusal.requireText()).isSameAs(refusal);
        FoldResult bool = inSite("class Site { static final boolean B = true; }", "B");
        assertThat(bool.value()).isEqualTo(true);
        assertThat(bool.requireText().outcome()).isEqualTo(Outcome.UNSUPPORTED_FORM);
        assertThat(bool.requireText().operand()).isEqualTo("B");
        assertThat(Outcome.FORWARD_REFERENCE.reason()).isEqualTo("forward_reference");
    }
}
