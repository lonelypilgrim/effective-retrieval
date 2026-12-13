package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Feature 292 (T044) — classifier edge cases not covered by {@link SymbolNameFormTest}. */
class SymbolNameFormEdgeCasesTest {

    @Test
    void nullAndBlankYieldNoInterpretations() {
        assertThat(SymbolNameForm.classify(null)).isEmpty();
        assertThat(SymbolNameForm.classify("")).isEmpty();
        assertThat(SymbolNameForm.classify("   ")).isEmpty();
        assertThat(SymbolNameForm.classify("\t\n")).isEmpty();
    }

    @Test
    void trimsSurroundingWhitespaceBeforeClassification() {
        var forms = SymbolNameForm.classify("  OpenCmsServlet#doGet  ");
        assertThat(forms).hasSize(1);
        assertThat(forms.get(0).typePart()).isEqualTo("OpenCmsServlet");
        assertThat(forms.get(0).simpleName()).isEqualTo("doGet");
    }

    @Test
    void hashWithEmptyMemberPartIsMalformed() {
        assertThat(SymbolNameForm.classify("Type#")).isEmpty();
        assertThat(SymbolNameForm.classify("Type#   ")).isEmpty();
    }

    @Test
    void hashWithEmptyTypePartStillClassifiesMember() {
        var forms = SymbolNameForm.classify("#run");
        assertThat(forms).hasSize(1);
        assertThat(forms.get(0).formKind()).isEqualTo(SymbolNameForm.FormKind.MEMBER);
        assertThat(forms.get(0).typePart()).isNull();
        assertThat(forms.get(0).simpleName()).isEqualTo("run");
    }

    @Test
    void dottedTypeWithEmptyTailIsMalformed() {
        assertThat(SymbolNameForm.classify("com.example.")).isEmpty();
        assertThat(SymbolNameForm.classify("pkg.Type.")).isEmpty();
    }

    @Test
    void nestedOuterInnerIsTypeFqn() {
        var forms = SymbolNameForm.classify("com.example.Outer.Inner");
        assertThat(forms).extracting(SymbolNameForm.Interpretation::formKind)
                .containsExactly(SymbolNameForm.FormKind.TYPE);
        assertThat(forms.get(0).simpleName()).isEqualTo("Inner");
        assertThat(forms.get(0).qualifiedName()).isEqualTo("com.example.Outer.Inner");
    }

    @Test
    void nestedOuterInnerHashMethodIsMember() {
        var forms = SymbolNameForm.classify("com.example.Outer.Inner#run");
        assertThat(forms).hasSize(1);
        assertThat(forms.get(0).formKind()).isEqualTo(SymbolNameForm.FormKind.MEMBER);
        assertThat(forms.get(0).typePart()).isEqualTo("com.example.Outer.Inner");
        assertThat(forms.get(0).simpleName()).isEqualTo("run");
    }

    @Test
    void nestedOuterInnerDotMethodIsMemberWithHeadTypePart() {
        var forms = SymbolNameForm.classify("com.example.Outer.Inner.run");
        assertThat(forms).hasSize(1);
        assertThat(forms.get(0).formKind()).isEqualTo(SymbolNameForm.FormKind.MEMBER);
        assertThat(forms.get(0).typePart()).isEqualTo("com.example.Outer.Inner");
        assertThat(forms.get(0).simpleName()).isEqualTo("run");
    }

    @Test
    void constantCaseDottedFqnMayDualInterpret() {
        var forms = SymbolNameForm.classify("COM.EXAMPLE.FOO_BAR");
        assertThat(forms).extracting(SymbolNameForm.Interpretation::formKind)
                .containsExactly(SymbolNameForm.FormKind.TYPE, SymbolNameForm.FormKind.MEMBER);
        assertThat(forms.get(0).qualifiedName()).isEqualTo("COM.EXAMPLE.FOO_BAR");
        assertThat(forms.get(1).typePart()).isEqualTo("COM.EXAMPLE");
        assertThat(forms.get(1).simpleName()).isEqualTo("FOO_BAR");
    }

    @Test
    void digitStartedDottedTailYieldsTypeAndMember() {
        var forms = SymbolNameForm.classify("pkg.2Foo");
        assertThat(forms).extracting(SymbolNameForm.Interpretation::formKind)
                .containsExactly(SymbolNameForm.FormKind.TYPE, SymbolNameForm.FormKind.MEMBER);
    }

    @Test
    void genericTypeNameIsUppercaseBareType() {
        var forms = SymbolNameForm.classify("ArrayList");
        assertThat(forms).extracting(SymbolNameForm.Interpretation::formKind)
                .containsExactly(SymbolNameForm.FormKind.TYPE);
        assertThat(forms.get(0).simpleName()).isEqualTo("ArrayList");
    }

    @Test
    void typeWithGenericsInSimpleSegmentIsStillTypeWhenCapitalized() {
        var forms = SymbolNameForm.classify("pkg.Map.Entry");
        assertThat(forms.get(0).formKind()).isEqualTo(SymbolNameForm.FormKind.TYPE);
        assertThat(forms.get(0).simpleName()).isEqualTo("Entry");
    }

    @Test
    void lowercaseDottedMemberPreservesFullHeadAsTypePart() {
        var forms = SymbolNameForm.classify("org.opencms.file.CmsResource.isProperty");
        assertThat(forms).hasSize(1);
        assertThat(forms.get(0).formKind()).isEqualTo(SymbolNameForm.FormKind.MEMBER);
        assertThat(forms.get(0).typePart()).isEqualTo("org.opencms.file.CmsResource");
        assertThat(forms.get(0).simpleName()).isEqualTo("isProperty");
    }

    @Test
    void constantCaseBareAddsMemberInterpretation() {
        var forms = SymbolNameForm.classify("MAX_VALUE");
        assertThat(forms).extracting(SymbolNameForm.Interpretation::formKind)
                .containsExactly(SymbolNameForm.FormKind.TYPE, SymbolNameForm.FormKind.MEMBER);
    }

    @Test
    void singleSegmentLowercaseNeverProducesTypeAlone() {
        var forms = SymbolNameForm.classify("doGet");
        assertThat(forms).extracting(SymbolNameForm.Interpretation::formKind)
                .containsExactly(SymbolNameForm.FormKind.MEMBER);
    }

    @Test
    void singleUppercaseWithoutUnderscoreIsTypeOnly() {
        var forms = SymbolNameForm.classify("Servlet");
        assertThat(forms).extracting(SymbolNameForm.Interpretation::formKind)
                .containsExactly(SymbolNameForm.FormKind.TYPE);
    }
}
