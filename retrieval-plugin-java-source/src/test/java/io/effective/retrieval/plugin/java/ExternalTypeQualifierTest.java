package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 348 (ROADMAP #185) — the qualification predicate, one case per arm and one per refusal.
 *
 * <p>Every case asserts BOTH the outcome token and the derived fully-qualified name (or its absence).
 * Asserting only the token would let a rule mint the right verdict with the wrong name, which is
 * exactly the defect the spec gate found in the ordered predicate: {@code Map.Entry} under a star
 * import produced a "mint" whose id — {@code external.java.type:Map.Entry} — was not a
 * fully-qualified name at all.
 */
class ExternalTypeQualifierTest {

    /** A scope built from explicit imports and an explicit set of in-tree names. */
    private static ExternalTypeQualifier.Scope scope(List<String> normalImports,
            List<String> wildcardImports, Set<String> ignoredInScope, Set<String> ignoredProjectFqns) {
        return scope(normalImports, wildcardImports, Set.of());
    }

    /**
     * The whole scope. Two import lists and the type variables in view — no question about what is
     * in the project, because the qualifier no longer asks one. That is what makes a boundary
     * record's existence a function of ONE compilation unit rather than of a global absence.
     */
    private static ExternalTypeQualifier.Scope scope(List<String> normalImports,
            List<String> wildcardImports, Set<String> typeVariables) {
        return new ExternalTypeQualifier.Scope() {
            @Override public List<String> normalImports() {
                return normalImports;
            }
            @Override public List<String> wildcardImports() {
                return wildcardImports;
            }
            @Override public boolean isTypeVariable(String simpleName) {
                return typeVariables.contains(simpleName);
            }
        };
    }

    private static ExternalTypeQualifier.Scope empty() {
        return scope(List.of(), List.of(), Set.of());
    }

    // ---- the three minting arms ------------------------------------------------------------------

    @Test
    void aDottedNameWhoseFirstSegmentIsLowerCaseAndOutOfScopeIsItsOwnCanonicalName() {
        ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify("p.q.Ext", empty());

        assertThat(outcome.token()).isEqualTo(JavaExternalBoundaryFields.CANONICAL_NAME);
        assertThat(outcome.fullyQualifiedName()).isEqualTo("p.q.Ext");
        assertThat(outcome.mints()).isTrue();
    }

    @Test
    void aMemberReferenceThroughASingleTypeImportAppendsTheRemainingSegments() {
        ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify("Outer.Inner",
                scope(List.of("com.vendor.Outer"), List.of(), Set.of()));

        assertThat(outcome.token()).isEqualTo(JavaExternalBoundaryFields.FIRST_SEGMENT_IMPORT);
        assertThat(outcome.fullyQualifiedName()).isEqualTo("com.vendor.Outer.Inner");
    }

    @Test
    void aSimpleNameWithASingleTypeImportIsThatImport() {
        ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify("AccountUserApi",
                scope(List.of("org.killbill.billing.account.api.AccountUserApi"), List.of(),
                        Set.of(), Set.of()));

        assertThat(outcome.token()).isEqualTo(JavaExternalBoundaryFields.SINGLE_TYPE_IMPORT);
        assertThat(outcome.fullyQualifiedName())
                .isEqualTo("org.killbill.billing.account.api.AccountUserApi");
    }

    @Test
    void genericArgumentsAreErasedBeforeQualifyingSoTheBoundaryIsTheRawType() {
        ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify("Ext<Foo, Bar<Baz>>",
                scope(List.of("p.q.Ext"), List.of(), Set.of()));

        assertThat(outcome.token()).isEqualTo(JavaExternalBoundaryFields.SINGLE_TYPE_IMPORT);
        assertThat(outcome.fullyQualifiedName()).isEqualTo("p.q.Ext");
    }

    @Test
    void aTypeAnnotationOnTheWrittenNameDoesNotChangeTheAnswer() {
        ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify("@NonNull Ext",
                scope(List.of("p.q.Ext"), List.of(), Set.of()));

        assertThat(outcome.token()).isEqualTo(JavaExternalBoundaryFields.SINGLE_TYPE_IMPORT);
        assertThat(outcome.fullyQualifiedName()).isEqualTo("p.q.Ext");
    }

    // ---- the five refusals ------------------------------------------------------------------------

    @Test
    void aDerivedNameInTheReservedPlatformNamespaceMintsNothing() {
        ExternalTypeQualifier.Outcome viaImport = ExternalTypeQualifier.qualify("Serializable",
                scope(List.of("java.io.Serializable"), List.of(), Set.of()));
        ExternalTypeQualifier.Outcome viaCanonical =
                ExternalTypeQualifier.qualify("java.io.IOException", empty());

        assertThat(viaImport.token()).isEqualTo(JavaExternalBoundaryFields.RESERVED_JAVA_NAMESPACE);
        assertThat(viaImport.mints()).isFalse();
        assertThat(viaImport.fullyQualifiedName()).isNull();
        assertThat(viaCanonical.token()).isEqualTo(JavaExternalBoundaryFields.RESERVED_JAVA_NAMESPACE);
        assertThat(viaCanonical.fullyQualifiedName()).isNull();
    }

    @Test
    void theReservedTestRunsOnTheDerivedNameNotTheWrittenOne() {
        // `Map` is written, `java.util.Map.Entry` is derived. A test against the written name would
        // see no `java` segment at all and would mint `external.java.type:Map.Entry`.
        ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify("Map.Entry",
                scope(List.of("java.util.Map"), List.of(), Set.of()));

        assertThat(outcome.token()).isEqualTo(JavaExternalBoundaryFields.RESERVED_JAVA_NAMESPACE);
        assertThat(outcome.fullyQualifiedName()).isNull();
    }

    /**
     * The qualifier does not know what is in the tree, so a name whose first segment happens to name
     * a project type still qualifies here. It is removed once, over the whole union, by the
     * platform's shadowing rule — see {@code ExternalBoundaryRecordTest} for the end of that story.
     * Asserting it here would be asserting a fact this predicate is deliberately blind to.
     */
    @Test
    void aNameThatHappensToBeInTreeStillQualifiesBecauseThisPredicateCannotKnow() {
        ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify("Outer.Inner",
                scope(List.of("p.q.Outer"), List.of(), Set.of()));

        assertThat(outcome.token()).isEqualTo(JavaExternalBoundaryFields.FIRST_SEGMENT_IMPORT);
        assertThat(outcome.fullyQualifiedName()).isEqualTo("p.q.Outer.Inner");
    }

    @Test
    void aNameReachableOnlyThroughAnOnDemandImportIsRefusedAsSuch() {
        ExternalTypeQualifier.Outcome simple = ExternalTypeQualifier.qualify("Ext",
                scope(List.of(), List.of("p.q.*"), Set.of()));

        assertThat(simple.token()).isEqualTo(JavaExternalBoundaryFields.ON_DEMAND_IMPORT_ONLY);
        assertThat(simple.fullyQualifiedName()).isNull();
    }

    @Test
    void aDottedNameUnderAStarImportIsRefusedBecauseItsFirstSegmentMayBeAType() {
        // The spec gate's Critical: without the lower-case condition on arm (b) this minted the id
        // `external.java.type:Ext.Inner`, which is not a fully-qualified name.
        ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify("Ext.Inner",
                scope(List.of(), List.of("p.q.*"), Set.of()));

        assertThat(outcome.token()).isEqualTo(JavaExternalBoundaryFields.ON_DEMAND_IMPORT_ONLY);
        assertThat(outcome.fullyQualifiedName()).isNull();
    }

    @Test
    void aDottedNameWithAnUpperCaseFirstSegmentAndNoImportsIsUndecidable() {
        // `Thread` comes from the implicitly-imported platform package; nothing in the compilation
        // unit says so, and the index cannot enumerate it.
        ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify("Thread.State", empty());

        assertThat(outcome.token()).isEqualTo(JavaExternalBoundaryFields.BARE_NAME_UNDECIDABLE);
        assertThat(outcome.fullyQualifiedName()).isNull();
    }

    @Test
    void aBareSimpleNameWithNoImportAtAllIsUndecidable() {
        ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify("Ext", empty());

        assertThat(outcome.token()).isEqualTo(JavaExternalBoundaryFields.BARE_NAME_UNDECIDABLE);
        assertThat(outcome.fullyQualifiedName()).isNull();
    }

    @Test
    void primitivesArraysVarVoidAndBlanksAreNotTypeReferencesAtAll() {
        ExternalTypeQualifier.Scope imported = scope(List.of("p.q.Ext"), List.of(), Set.of());

        assertThat(ExternalTypeQualifier.qualify("int", empty()).token())
                .isEqualTo(JavaExternalBoundaryFields.NOT_A_TYPE_REFERENCE);
        assertThat(ExternalTypeQualifier.qualify("void", empty()).token())
                .isEqualTo(JavaExternalBoundaryFields.NOT_A_TYPE_REFERENCE);
        assertThat(ExternalTypeQualifier.qualify("var", empty()).token())
                .isEqualTo(JavaExternalBoundaryFields.NOT_A_TYPE_REFERENCE);
        assertThat(ExternalTypeQualifier.qualify("   ", empty()).token())
                .isEqualTo(JavaExternalBoundaryFields.NOT_A_TYPE_REFERENCE);
        // An array of an imported external type: the element type is real, but an array declaration
        // is outside v1, and it must be LABELLED rather than falling through the arms unlabelled.
        assertThat(ExternalTypeQualifier.qualify("Ext[]", imported).token())
                .isEqualTo(JavaExternalBoundaryFields.NOT_A_TYPE_REFERENCE);
        assertThat(ExternalTypeQualifier.qualify("Ext...", imported).token())
                .isEqualTo(JavaExternalBoundaryFields.NOT_A_TYPE_REFERENCE);
    }

    // ---- the ordering itself ----------------------------------------------------------------------

    @Test
    void anImportedFirstSegmentBeatsTheCanonicalReadingOfTheSameWrittenName() {
        // `com.vendor.Outer.Inner` vs `Outer.Inner`: an import on the first segment (arm (a)) must
        // win over arm (b)'s lower-case test, and arm (b) must not fire on an upper-case first
        // segment even when no import exists.
        ExternalTypeQualifier.Outcome imported = ExternalTypeQualifier.qualify("Outer.Inner",
                scope(List.of("com.vendor.Outer"), List.of(), Set.of()));
        ExternalTypeQualifier.Outcome notImported =
                ExternalTypeQualifier.qualify("Outer.Inner", empty());

        assertThat(imported.fullyQualifiedName()).isEqualTo("com.vendor.Outer.Inner");
        assertThat(notImported.mints()).isFalse();
    }

    @Test
    void everyOutcomeTokenReturnedIsAMemberOfTheClosedVocabulary() {
        List<ExternalTypeQualifier.Outcome> observed = List.of(
                ExternalTypeQualifier.qualify("p.q.Ext", empty()),
                ExternalTypeQualifier.qualify("Outer.Inner",
                        scope(List.of("com.vendor.Outer"), List.of(), Set.of())),
                ExternalTypeQualifier.qualify("Ext",
                        scope(List.of("p.q.Ext"), List.of(), Set.of())),
                ExternalTypeQualifier.qualify("java.io.IOException", empty()),
                ExternalTypeQualifier.qualify("Outer", scope(List.of(), List.of(), Set.of())),
                ExternalTypeQualifier.qualify("Ext", scope(List.of(), List.of("p.*"), Set.of())),
                ExternalTypeQualifier.qualify("int", empty()));

        assertThat(observed).extracting(ExternalTypeQualifier.Outcome::token)
                .describedAs("every token this predicate can return, and every one it must cover")
                .containsExactlyInAnyOrderElementsOf(JavaExternalBoundaryFields.QUALIFIER_OUTCOMES);
    }

    @Test
    void aTypeVariableIsNotATypeReferenceEvenWhenAnImportSharesItsName() {
        // A type parameter shadows a type of the same name (JLS 6.4.1). Without the type-variable
        // arm this mints `external.java.type:com.vendor.Entry` and attributes a use of `Box`'s own
        // `<Entry>` to it — a boundary record for an import the position never named.
        ExternalTypeQualifier.Scope shadowed =
                scope(List.of("com.vendor.Entry"), List.of(), Set.of("Entry"));

        assertThat(ExternalTypeQualifier.qualify("Entry", shadowed).token())
                .isEqualTo(JavaExternalBoundaryFields.NOT_A_TYPE_REFERENCE);
        assertThat(ExternalTypeQualifier.qualify("T",
                scope(List.of(), List.of(), Set.of("T"))).token())
                .isEqualTo(JavaExternalBoundaryFields.NOT_A_TYPE_REFERENCE);
        // The positive control: the same import with no type variable in scope still mints.
        assertThat(ExternalTypeQualifier.qualify("Entry",
                scope(List.of("com.vendor.Entry"), List.of(), Set.of())).fullyQualifiedName())
                .isEqualTo("com.vendor.Entry");
    }

    /**
     * {@code import static p.Q.*;} imports static MEMBERS. It cannot bring a type into scope under a
     * simple name, so blaming it for an unresolvable type name puts the wrong token in the payload —
     * the name is undecidable and nothing in the compilation unit explains it.
     */
    @Test
    void aStaticOnDemandImportDoesNotMakeANameOnDemandUndecidable() {
        ExternalTypeQualifier.Scope staticOnly =
                scope(List.of(), List.of("static p.Q.*"), Set.of());
        ExternalTypeQualifier.Scope typeOnDemand = scope(List.of(), List.of("p.q.*"), Set.of());

        assertThat(ExternalTypeQualifier.qualify("Ext", staticOnly).token())
                .isEqualTo(JavaExternalBoundaryFields.BARE_NAME_UNDECIDABLE);
        assertThat(ExternalTypeQualifier.qualify("Ext", typeOnDemand).token())
                .describedAs("the positive control: a TYPE-import-on-demand does explain it")
                .isEqualTo(JavaExternalBoundaryFields.ON_DEMAND_IMPORT_ONLY);
        // Both forms present: the type-import-on-demand is the one that decides.
        assertThat(ExternalTypeQualifier.qualify("Ext",
                scope(List.of(), List.of("static p.Q.*", "p.q.*"), Set.of())).token())
                .isEqualTo(JavaExternalBoundaryFields.ON_DEMAND_IMPORT_ONLY);
    }

    @Test
    void theQualifierNeverReturnsTheUnionsOwnVerdict() {
        // `shadowed-by-in-tree-declaration` is the union rule's answer, not this predicate's. It is
        // in the closed vocabulary and must never come out of here, or the two would be claiming the
        // same authority.
        assertThat(JavaExternalBoundaryFields.OUTCOMES)
                .contains(JavaExternalBoundaryFields.SHADOWED_BY_IN_TREE_DECLARATION);
        assertThat(JavaExternalBoundaryFields.QUALIFIER_OUTCOMES)
                .doesNotContain(JavaExternalBoundaryFields.SHADOWED_BY_IN_TREE_DECLARATION);
        assertThat(ExternalTypeQualifier.qualify("Ext",
                scope(List.of("p.q.Ext"), List.of(), Set.of())).token())
                .isIn(JavaExternalBoundaryFields.QUALIFIER_OUTCOMES);
    }
}
