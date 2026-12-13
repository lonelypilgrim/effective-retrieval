package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Feature 292 (T003, FR-002) — name-form classifier cases. */
class SymbolNameFormTest {

    @Test
    void hashFormIsMemberWithTypeAndMemberParts() {
        var forms = SymbolNameForm.classify("OpenCmsServlet#doGet");
        assertThat(forms).hasSize(1);
        assertThat(forms.get(0).formKind()).isEqualTo(SymbolNameForm.FormKind.MEMBER);
        assertThat(forms.get(0).typePart()).isEqualTo("OpenCmsServlet");
        assertThat(forms.get(0).simpleName()).isEqualTo("doGet");
    }

    @Test
    void capitalizedDottedTailIsTypeFqn() {
        var forms = SymbolNameForm.classify("pkg.CmsSqlManager");
        assertThat(forms).hasSize(1);
        assertThat(forms.get(0).formKind()).isEqualTo(SymbolNameForm.FormKind.TYPE);
        assertThat(forms.get(0).simpleName()).isEqualTo("CmsSqlManager");
        assertThat(forms.get(0).qualifiedName()).isEqualTo("pkg.CmsSqlManager");
    }

    @Test
    void lowercaseDottedTailIsMember() {
        var forms = SymbolNameForm.classify("OpenCmsServlet.doGet");
        assertThat(forms).hasSize(1);
        assertThat(forms.get(0).formKind()).isEqualTo(SymbolNameForm.FormKind.MEMBER);
        assertThat(forms.get(0).typePart()).isEqualTo("OpenCmsServlet");
        assertThat(forms.get(0).simpleName()).isEqualTo("doGet");
    }

    @Test
    void uppercaseBareIsType() {
        var forms = SymbolNameForm.classify("CmsSqlManager");
        assertThat(forms).extracting(SymbolNameForm.Interpretation::formKind)
                .containsExactly(SymbolNameForm.FormKind.TYPE);
        assertThat(forms.get(0).simpleName()).isEqualTo("CmsSqlManager");
    }

    @Test
    void lowercaseBareIsMember() {
        var forms = SymbolNameForm.classify("save");
        assertThat(forms).extracting(SymbolNameForm.Interpretation::formKind)
                .containsExactly(SymbolNameForm.FormKind.MEMBER);
        assertThat(forms.get(0).simpleName()).isEqualTo("save");
        assertThat(forms.get(0).typePart()).isNull();
    }

    @Test
    void constantCaseUndottedYieldsDualInterpretation() {
        var forms = SymbolNameForm.classify("SAVE_DATA");
        assertThat(forms).extracting(SymbolNameForm.Interpretation::formKind)
                .containsExactly(SymbolNameForm.FormKind.TYPE, SymbolNameForm.FormKind.MEMBER);
    }
}
