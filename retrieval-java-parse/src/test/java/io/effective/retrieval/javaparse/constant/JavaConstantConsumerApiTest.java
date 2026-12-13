package io.effective.retrieval.javaparse.constant;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.javaparse.constant.FoldResult.Outcome;
import io.effective.retrieval.javaparse.constant.JavaConstantEvaluator.Part;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 517: the binder and evaluator API that consumers other than the annotation fold call (MyBatis binds
 * provider and annotation inputs through it: {@code string}, {@code text}, {@code bool}, {@code inputPaths},
 * {@code type}, {@code typeWithInputs}, {@code hasPotentialField}, {@code isUniqueSourceType},
 * {@code sourceDeclaration}). The MyBatis suites cover it end to end; these cases pin each rule in the module
 * that now owns it, together with the evaluator's numeric and shape rules that no annotation fixture reaches.
 */
class JavaConstantConsumerApiTest {

    private static final JavaParser PARSER = new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));

    private final Map<String, CompilationUnit> units = new LinkedHashMap<>();

    private JavaSourceBindings bindings(String... pathThenSource) {
        var bindings = new JavaSourceBindings(Set.of(), Set.of());
        for (int i = 0; i < pathThenSource.length; i += 2) {
            CompilationUnit unit = PARSER.parse(pathThenSource[i + 1]).getResult().orElseThrow();
            units.put(pathThenSource[i], unit);
            bindings.add(unit, pathThenSource[i]);
        }
        return bindings;
    }

    private static Expression expression(String source) {
        return PARSER.parseExpression(source).getResult().orElseThrow();
    }

    private static FoldResult fold(JavaSourceBindings bindings, String owner, String path, String expression) {
        return JavaConstantEvaluator.fold(bindings, expression(expression), bindings.owner(owner, path), path);
    }

    @Test
    void textKeepsWhereEachPartWasWrittenAndInputPathsLeaveOutTheDeclaringFile() {
        var bindings = bindings(
                "p/Mapper.java", "package p;\ninterface Mapper {\n  String COLS = Names.ID + \", name\";\n}",
                "p/Names.java", "package p;\nclass Names {\n  static final String ID = \"id\";\n}");
        var mapper = bindings.owner("p.Mapper", "p/Mapper.java");
        var evaluator = new JavaConstantEvaluator(bindings);

        var text = evaluator.text(expression("COLS + \" from t\""), mapper, Set.of());

        assertThat(text.value()).isEqualTo("id, name from t");
        assertThat(text.parts()).extracting(Part::value).containsExactly("id", ", name", " from t");
        assertThat(text.parts()).extracting(part -> part.origin().path())
                .containsExactly("p/Names.java", "p/Mapper.java", "p/Mapper.java");
        assertThat(text.parts().getFirst().origin().startLine()).isEqualTo(3);
        assertThat(evaluator.inputPaths("p/Mapper.java")).containsExactly("p/Names.java");
        assertThat(evaluator.string(expression("Names.ID"), mapper, Set.of())).isEqualTo("id");
    }

    @Test
    void boolFoldsOnlyABooleanConstantAndStringOnlyText() {
        var bindings = bindings("p/Flags.java",
                "package p; class Flags { static final boolean ON = true; static final String S = \"s\"; }");
        var flags = bindings.owner("p.Flags", "p/Flags.java");

        assertThat(new JavaConstantEvaluator(bindings).bool(expression("ON"), flags, Set.of())).isTrue();
        assertThat(new JavaConstantEvaluator(bindings).bool(expression("S"), flags, Set.of())).isNull();
        assertThat(new JavaConstantEvaluator(bindings).string(expression("ON"), flags, Set.of())).isNull();
        assertThat(new JavaConstantEvaluator(bindings).string(expression("Missing.S"), flags, Set.of())).isNull();
    }

    @Test
    void aMethodParameterNamedLikeTheQualifierHidesEveryTypeAndField() {
        var bindings = bindings(
                "p/Site.java", "package p; class Site {}",
                "p/Names.java", "package p; class Names { static final String ID = \"id\"; }");
        var site = bindings.owner("p.Site", "p/Site.java");

        assertThat(bindings.field(site, "Names.ID", Set.of()).declaration().declaredType()).isEqualTo("String");
        assertThat(bindings.field(site, "Names.ID", Set.of()).consultedPaths())
                .containsExactlyInAnyOrder("p/Site.java", "p/Names.java");
        assertThat(bindings.field(site, "Names.ID", Set.of()).declaration().owner().sourcePath())
                .isEqualTo("p/Names.java");
        assertThat(bindings.field(site, "Names.ID", Set.of("Names"))).isNull();
        assertThat(bindings.field(site, "Names.NONE", Set.of())).isNull();
        assertThat(bindings.type(site, "Names", Set.of()).one().name()).isEqualTo("p.Names");
        assertThat(bindings.type(site, "Names", Set.of("Names")).one()).isNull();
        assertThat(bindings.typeWithInputs(site, "Names").candidates().one().declaration().sourcePath())
                .isEqualTo("p/Names.java");
        assertThat(bindings.hasPotentialField(site, "ID")).isFalse();
        assertThat(bindings.hasPotentialField(bindings.owner("p.Names", "p/Names.java"), "ID")).isTrue();
    }

    @Test
    void aTypeDeclaredTwiceIsNotAUniqueSourceTypeAndItsOwnerIsFoundOnlyInItsFile() {
        var bindings = bindings(
                "a/p/Twice.java", "package p; public class Twice { public static class Inner {} }",
                "b/p/Twice.java", "package p; class Twice {}",
                "p/Once.java", "package p; class Once { static class Inner {} }");

        var first = bindings.owner("p.Twice", "a/p/Twice.java");
        assertThat(first).isNotNull();
        assertThat(first.isPublic()).isTrue();
        assertThat(bindings.owner("p.Twice", "b/p/Twice.java").isPublic()).isFalse();
        assertThat(bindings.isUniqueSourceType(first)).isFalse();
        assertThat(bindings.isUniqueSourceType(bindings.owner("p.Twice.Inner", "a/p/Twice.java"))).isFalse();
        assertThat(bindings.isUniqueSourceType(bindings.owner("p.Once.Inner", "p/Once.java"))).isTrue();
        assertThat(bindings.owner("p.Once", "a/p/Twice.java")).isNull();
        assertThat(bindings.declarationScope(null)).isNull();
    }

    @Test
    void aBoundTypeFindsItsOwnDeclarationInItsUnit() {
        var bindings = bindings("p/Outer.java",
                "package p; class Outer { static class Inner {} static class Inner2 {} } class Other {}");
        CompilationUnit unit = units.get("p/Outer.java");

        TypeDeclaration<?> inner = bindings.owner("p.Outer.Inner", "p/Outer.java").sourceDeclaration(unit);
        assertThat(inner.getNameAsString()).isEqualTo("Inner");
        assertThat(inner.getParentNode().map(node -> ((TypeDeclaration<?>) node).getNameAsString())).contains("Outer");
        assertThat(bindings.owner("p.Other", "p/Outer.java").sourceDeclaration(unit).getNameAsString())
                .isEqualTo("Other");
        assertThat(bindings.owner("p.Other", "p/Outer.java")
                .sourceDeclaration(PARSER.parse("package p; class Elsewhere {}").getResult().orElseThrow())).isNull();
    }

    @Test
    void anEnumAndARecordInheritTheConstantsOfTheInterfacesTheyImplement() {
        var bindings = bindings(
                "p/Names.java", "package p; interface Names { String PATH = \"/n\"; }",
                "p/Kind.java", "package p; enum Kind implements Names { A }",
                "p/Point.java", "package p; record Point(int x) implements Names {}");

        FoldResult inEnum = fold(bindings, "p.Kind", "p/Kind.java", "PATH + \"/kind\"");
        FoldResult inRecord = fold(bindings, "p.Point", "p/Point.java", "PATH + \"/point\"");

        assertThat(inEnum.text()).isEqualTo("/n/kind");
        assertThat(inEnum.crossFile()).isTrue();
        assertThat(inRecord.text()).isEqualTo("/n/point");
        assertThat(inRecord.consultedPaths()).contains("p/Names.java", "p/Point.java");
    }

    @Test
    void signedFloatingAndLongLiteralsFoldAsJavacPrintsThem() {
        var bindings = bindings("p/Site.java", "package p; class Site {}");

        assertThat(fold(bindings, "p.Site", "p/Site.java", "\"\" + -1.5f").text()).isEqualTo("-1.5");
        assertThat(fold(bindings, "p.Site", "p/Site.java", "\"\" + -2.25").text()).isEqualTo("-2.25");
        assertThat(fold(bindings, "p.Site", "p/Site.java", "\"\" + -2L").text()).isEqualTo("-2");
        assertThat(fold(bindings, "p.Site", "p/Site.java", "\"\" + -9223372036854775808L").text())
                .isEqualTo("-9223372036854775808");
        assertThat(fold(bindings, "p.Site", "p/Site.java", "\"\" + +3").text()).isEqualTo("3");
    }

    @Test
    void literalsJavacRejectsAndSignsOnTextRefuseAsUnsupported() {
        var bindings = bindings("p/Site.java", "package p; class Site { static final String S = \"s\"; }");

        FoldResult infinite = fold(bindings, "p.Site", "p/Site.java", "\"\" + 1e999");
        FoldResult infiniteFloat = fold(bindings, "p.Site", "p/Site.java", "\"\" + 1e99f");
        FoldResult tooLarge = fold(bindings, "p.Site", "p/Site.java", "\"\" + 99999999999");
        FoldResult signedText = fold(bindings, "p.Site", "p/Site.java", "-S");

        assertThat(List.of(infinite, infiniteFloat, tooLarge, signedText)).extracting(FoldResult::outcome)
                .containsOnly(Outcome.UNSUPPORTED_FORM);
        assertThat(infinite.operand()).isEqualTo("1e999");
        assertThat(signedText.operand()).isEqualTo("-S");
        assertThat(signedText.crossFile()).isFalse();
    }

    @Test
    void aNumericSumFoldsButHasNoText() {
        FoldResult sum = fold(bindings("p/Site.java", "package p; class Site {}"), "p.Site", "p/Site.java", "1 + 2");

        assertThat(sum.folded()).isTrue();
        assertThat(sum.value()).isEqualTo(3);
        assertThat(sum.text()).isNull();
    }

    @Test
    void aTypeParameterNamedLikeAQualifierHidesTheTypeOfThatName() {
        var bindings = bindings(
                "p/Site.java", "package p; class Site<Names> {}",
                "p/Names.java", "package p; class Names { static final String ID = \"id\"; }");

        FoldResult result = fold(bindings, "p.Site", "p/Site.java", "Names.ID");

        assertThat(result.folded()).isFalse();
        assertThat(result.operand()).isEqualTo("Names.ID");
    }

    @Test
    void aStaticallyImportedMemberTypeQualifiesAConstant() {
        var bindings = bindings(
                "p/Site.java", "package p; import static q.Outer.Inner; class Site {}",
                "q/Outer.java", "package q; public class Outer { public static class Inner { "
                        + "public static final String X = \"/inner\"; } }");

        FoldResult result = fold(bindings, "p.Site", "p/Site.java", "Inner.X");

        assertThat(result.text()).isEqualTo("/inner");
        assertThat(result.consultedPaths()).contains("q/Outer.java");
    }

    @Test
    void aStaticOnDemandImportOfALibraryTypeLeavesItsNamesExternal() {
        var bindings = bindings("p/Site.java", "package p; import static org.lib.Lib.*; class Site {}");

        FoldResult result = fold(bindings, "p.Site", "p/Site.java", "PATH");

        assertThat(result.outcome()).isEqualTo(Outcome.EXTERNAL);
        assertThat(result.operand()).isEqualTo("PATH");
    }

    @Test
    void aProjectTypeNamedStringMakesAStringDeclaredFieldNoConstant() {
        // JLS 6.4.1: a same-package top-level String shadows java.lang.String, so the field is not a String.
        var bindings = bindings(
                "p/Site.java", "package p; class Site { static final String S = \"s\"; }",
                "p/String.java", "package p; class String {}");

        FoldResult result = fold(bindings, "p.Site", "p/Site.java", "S");

        assertThat(result.outcome()).isEqualTo(Outcome.NOT_CONSTANT);
        assertThat(result.operand()).isEqualTo("S");
    }

    @Test
    void aMemberOfAnInvocationAndAMissingValueAreNotNames() {
        var bindings = bindings("p/Site.java", "package p; class Site {}");
        // The bound counts selectors: 64 of them (65 names) are read, 65 are not.
        String bounded = String.join(".", java.util.Collections.nCopies(65, "a"));
        String deep = String.join(".", java.util.Collections.nCopies(66, "a"));

        FoldResult invocation = fold(bindings, "p.Site", "p/Site.java", "m().X");
        FoldResult missing = JavaConstantEvaluator.fold(bindings, null, bindings.owner("p.Site", "p/Site.java"),
                "p/Site.java");

        assertThat(invocation.outcome()).isEqualTo(Outcome.UNSUPPORTED_FORM);
        assertThat(invocation.operand()).isEqualTo("m().X");
        assertThat(missing.outcome()).isEqualTo(Outcome.UNSUPPORTED_FORM);
        assertThat(missing.asWritten()).isEmpty();
        assertThat(JavaConstantEvaluator.nameFree(null)).isTrue();
        assertThat(JavaConstantEvaluator.referenceName(expression("m().X"))).isNull();
        assertThat(JavaConstantEvaluator.referenceName(expression(bounded))).isEqualTo(bounded);
        assertThat(JavaConstantEvaluator.referenceName(expression(deep))).isNull();
        assertThat(JavaConstantEvaluator.referenceName(expression("a.b.C"))).isEqualTo("a.b.C");
    }

    @Test
    void aNodeWithoutARangeIsAttributedToItsFile() {
        SourceOrigin origin = SourceOrigin.of("p/Site.java", new StringLiteralExpr("x"));

        assertThat(origin).isEqualTo(new SourceOrigin("p/Site.java", 1, 1, EvidencePrecision.FILE_LEVEL));
    }

    @Test
    void withoutATableNameFreeValuesFoldAndAnyNameRefusesTheWholeValueAsUnbound() {
        assertThat(JavaConstantTable.foldWithoutTable(expression("\"/a\" + 1"), "p/Site.java").text())
                .isEqualTo("/a1");
        FoldResult named = JavaConstantTable.foldWithoutTable(expression("\"/a\" + B"), "p/Site.java");
        assertThat(named.outcome()).isEqualTo(Outcome.UNBOUND);
        assertThat(named.operand()).isEqualTo("\"/a\" + B");
        assertThat(named.crossFile()).isTrue();
    }

    @Test
    void theDefaultFolderReadsAValueInItsNearestEnclosingType() {
        CompilationUnit unit = PARSER.parse("package p; class Outer { @interface A { String value(); }"
                + " static class Inner { @A(\"v\") void m() {} } }").getResult().orElseThrow();
        Expression value = unit.findFirst(AnnotationExpr.class).orElseThrow()
                .asSingleMemberAnnotationExpr().getMemberValue();
        List<String> seen = new ArrayList<>();
        JavaConstantTable.Folder folder = (expression, type, file) -> {
            seen.add((type == null ? "none" : type.getNameAsString()) + " " + file);
            return JavaConstantTable.foldWithoutTable(expression, file.toString());
        };

        assertThat(folder.fold(value, Path.of("p/Outer.java")).text()).isEqualTo("v");
        assertThat(folder.fold(expression("\"w\""), Path.of("p/Outer.java")).text()).isEqualTo("w");
        assertThat(seen).containsExactly("Inner p/Outer.java", "none p/Outer.java");
        assertThat(JavaConstantTable.siteScope(bindings(), expression("\"w\""), null, "p/Outer.java")).isNull();
    }
}
