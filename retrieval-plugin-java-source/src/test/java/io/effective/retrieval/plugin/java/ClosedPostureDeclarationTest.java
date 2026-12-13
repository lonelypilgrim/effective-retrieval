package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T033 / FR-018) — the production posture declarations on the java-source descriptor.
 *
 * <p><strong>Why this half is descriptor-level.</strong> This module depends on
 * {@code retrieval-core-api} and nothing else, which is the plugin-first boundary (Principle I) — so
 * the {@code EdgeTypeRegistry} read-through cannot be asserted here without a plugin taking a
 * dependency on core-runtime to satisfy a test. The end-to-end half lives in the contract module
 * ({@code JavaSourcePostureRegistryTest}); this half pins what the plugin itself declares.
 *
 * <p><strong>The spec's premise was refuted here, and this suite is where that is recorded.</strong>
 * Feature 321 planned to declare {@code declares}, {@code extends} and {@code implements} all CLOSED.
 * <strong>None of the three survived contact with the extractors</strong> — {@code declares} lasted
 * longest and fell to the final review's nested-type case. So this producer ships with NO relation
 * claiming completeness, which is the measured answer rather than a compromise.
 *
 * <p>For {@code extends} and {@code implements}: {@link TypeResolver} deliberately
 * declines to resolve an ambiguous simple-named supertype — and
 * {@link JavaInheritanceLinkExtractor} therefore mints no edge — even when the supertype IS a project
 * artifact in the index. The plugin's own shipped test
 * {@code JavaInheritanceLinkExtractorEdgeTest.ambiguousSimpleNameTakesHonestyPathNoGuess} exercises
 * exactly that: two project {@code Base} classes, {@code Sub extends Base}, ZERO extends edges.
 *
 * <p>That is the right behaviour for edge minting — never guess — and it is disqualifying for a
 * completeness claim. A CLOSED posture on {@code extends} would convert "the resolver declined to
 * guess" into "this program has no such inheritance", which is the exact false-confidence this whole
 * feature exists to prevent. So the deviation is not a compromise; declaring CLOSED there would have
 * been the bug.
 */
class ClosedPostureDeclarationTest {

    private static final PluginDescriptor DESCRIPTOR = new JavaSourceRetrievalPlugin().descriptor();

    private static Map<String, EdgeTypeDeclaration> byName() {
        return DESCRIPTOR.edgeTypeDeclarations().stream()
                .collect(Collectors.toMap(EdgeTypeDeclaration::name, Function.identity()));
    }

    @Test
    void noRelationJavaSourceOwnsClaimsCompleteness() {
        // The spec planned CLOSED for declares, extends and implements. All three were refuted by the
        // shipped extractors -- declares last, by the final review. That is the measured answer for
        // this producer today, and it is the safe direction: a posture that is wrongly OPEN costs a
        // caller nothing but caution, while one that is wrongly CLOSED emits false statements about
        // the program.
        for (EdgeTypeDeclaration d : DESCRIPTOR.edgeTypeDeclarations()) {
            assertThat(d.negativeClaimPosture())
                    .describedAs("%s must NOT claim completeness", d.name())
                    .isEqualTo(NegativeClaimPosture.OPEN);
        }
    }

    @Test
    void declaresIsOpenBecauseANestedTypeNeverGetsADeclaresEdge() {
        // The final review caught this by execution. JavaDeclaresLinkExtractor mints only for
        // MEMBER_KINDS (:36-38), which excludes all five TYPE_KINDS, and JavaDeclarationArtifactFactory
        // gives a nested type baseFields (no containingType) rather than baseMemberFields. So
        // `Outer -declares-> Inner` can never exist, while BOTH artifacts are indexed. Confirmed on
        // the real corpus: java.class:org.openmrs.FormField.DefaultComparator has ZERO incoming
        // declares. Under CLOSED that answered "absence means absence" -- a false closed-world
        // statement about a construct in essentially every Java codebase.
        assertThat(byName().get(JavaDeclaresLinkExtractor.LINK_TYPE).negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.OPEN);
        assertThat(DESCRIPTOR.linkTypes())
                .describedAs("the day outer->nested declares edges are minted, revisit this posture")
                .contains(JavaDeclaresLinkExtractor.LINK_TYPE);
    }

    @Test
    void inheritanceIsOpenBecauseTheResolverDropsInIndexSupertypes() {
        // The reason, stated where a future editor tempted to "finish" FR-018 will read it. The
        // behaviour itself is pinned by JavaInheritanceLinkExtractorEdgeTest
        // .ambiguousSimpleNameTakesHonestyPathNoGuess -- two project Base classes, Sub extends Base,
        // zero extends edges. Both endpoints indexed, relation real, no edge.
        Map<String, EdgeTypeDeclaration> byName = byName();
        assertThat(byName.get(JavaInheritanceLinkExtractor.EXTENDS).negativeClaimPosture())
                .describedAs("CLOSED here would read 'the resolver declined to guess' as 'the program "
                        + "does not do this'")
                .isEqualTo(NegativeClaimPosture.OPEN);
        assertThat(byName.get(JavaInheritanceLinkExtractor.IMPLEMENTS).negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.OPEN);
    }

    /**
     * Feature 348 (FR-013). The size check below would catch a MISSING declaration; this one states
     * what the new type's posture actually is, which the size check cannot. OPEN because absence of
     * an {@code exits_repository} edge means the extractor found no qualifying declared type in the
     * seven positions it reads, never that the type reaches nothing outside the repository. A local
     * variable alone puts a whole reference class out of range.
     */
    @Test
    void theExternalBoundaryEdgeTypeIsDeclaredOpen() {
        assertThat(byName().get(JavaExternalBoundaryFields.EXITS_REPOSITORY))
                .describedAs("exits_repository must be in the EXPLICIT declaration list, not only "
                        + "in linkTypes() - the derivation is all-or-nothing")
                .isNotNull();
        assertThat(byName().get(JavaExternalBoundaryFields.EXITS_REPOSITORY).negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.OPEN);
    }

    @Test
    void declaringExplicitlyCoversEveryDeclaredLinkType() {
        // The hazard this test exists for: PluginDescriptor.edgeTypeDeclarations() derives bare-name
        // declarations from linkTypes() ONLY while the explicit list is empty. Declaring one type
        // switches derivation OFF for ALL of them -- so a partial list would silently delete five
        // link types from the vocabulary, and every posture assertion above would still pass.
        assertThat(DESCRIPTOR.edgeTypeDeclarations())
                .describedAs("one declaration per declared link type, no more and no fewer")
                .hasSameSizeAs(DESCRIPTOR.linkTypes());
        assertThat(DESCRIPTOR.edgeTypeDeclarations().stream().map(EdgeTypeDeclaration::name).toList())
                .containsExactlyInAnyOrderElementsOf(DESCRIPTOR.linkTypes());
    }

    @Test
    void declaringExplicitlyPreservesTheV1FreezeAndAddsOnlyAPosture() {
        // Feature 178 froze the v1 vocabulary at {name, "", "varies", 1}: core hardcodes no framework
        // metadata and every declared type derives that shape. Two independent mechanisms enforce it,
        // and I broke BOTH by specializing description/confidenceClass here before reading them:
        //
        //   1. EdgeTypeRegistryQueryTest asserts the frozen shape for EVERY type in the registry.
        //   2. EdgeTypeRegistry.Accumulator.merge CONFLICT-CHECKS description/confidenceClass/version
        //      across co-declarers -- so specializing has_risk (also declared by properties,
        //      spring-security and struts-xml) threw out of RetrievalRuntimeFactory's constructor and
        //      took down the whole production runtime.
        //
        // Feature 321 therefore adds a POSTURE and nothing else. Posture is MERGED (OPEN-wins) rather
        // than conflict-checked, which is precisely what makes it the one field a plugin may add here
        // without breaking the freeze or speaking for another plugin's extractor.
        for (EdgeTypeDeclaration d : DESCRIPTOR.edgeTypeDeclarations()) {
            assertThat(d.description()).describedAs("v1 description for %s", d.name()).isEmpty();
            assertThat(d.confidenceClass())
                    .describedAs("v1 confidence-class for %s", d.name()).isEqualTo("varies");
            assertThat(d.version()).describedAs("v1 version for %s", d.name()).isEqualTo(1);
        }
    }

    @Test
    void noDeclarationAccidentallyOptsIntoDanglingReporting() {
        // reportWhenDropped is feature 268's orthogonal opt-in. Adding posture to these declarations
        // must not have flipped it: they were false by derivation before, and they stay false.
        assertThat(DESCRIPTOR.edgeTypeDeclarations())
                .allSatisfy(d -> assertThat(d.reportWhenDropped())
                        .describedAs("%s", d.name()).isFalse());
    }
}
