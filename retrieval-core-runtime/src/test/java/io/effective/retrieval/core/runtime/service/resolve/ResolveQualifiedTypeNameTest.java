package io.effective.retrieval.core.runtime.service.resolve;

import static io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolTestFixtures.demoWidget;
import static io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolTestFixtures.javaClass;
import static io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolTestFixtures.javaConstructor;
import static io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolTestFixtures.javaMethod;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 514 (FR-001, FR-003..FR-005, SC-001): a dotted type name competes only with types whose stored
 * qualified name equals it or ends with it on a segment boundary. Before 514 the simple-name clause alone was
 * enough, so {@code com.acme.billing.InvoiceService} answered {@code unique} with the ledger class.
 */
class ResolveQualifiedTypeNameTest {

    private static final String LEDGER = "java.class:com.acme.ledger.InvoiceService";
    private static final String BILLING = "java.class:com.acme.billing.InvoiceService";
    private static final String SUBLEDGER = "java.class:com.acme.subledger.InvoiceService";
    private static final String LINE = "java.class:com.acme.ledger.Invoice.Line";
    private static final String TOTAL = "java.method:com.acme.ledger.InvoiceService#total()";

    @TempDir
    Path projectRoot;

    /** Only the ledger types exist: the class, its constructor twin, a method, and a nested type. */
    private RetrievalService ledgerOnly() {
        return ResolveSymbolTestFixtures.service(projectRoot, ledgerArtifacts());
    }

    private static List<Artifact> ledgerArtifacts() {
        return List.of(
                javaClass(LEDGER, "InvoiceService", "com.acme.ledger.InvoiceService"),
                javaConstructor("java.constructor:com.acme.ledger.InvoiceService#<init>()", "InvoiceService",
                        "com.acme.ledger.InvoiceService"),
                javaMethod(TOTAL, "total", "com.acme.ledger.InvoiceService#total()", "com.acme.ledger.InvoiceService"),
                javaClass("java.class:com.acme.ledger.Invoice", "Invoice", "com.acme.ledger.Invoice"),
                javaClass(LINE, "Line", "com.acme.ledger.Invoice.Line"));
    }

    private RetrievalService with(Artifact... extra) {
        List<Artifact> all = new ArrayList<>(ledgerArtifacts());
        all.addAll(List.of(extra));
        return ResolveSymbolTestFixtures.service(projectRoot, all);
    }

    private static ResolveSymbolOutcome resolve(RetrievalService service, String name) {
        return service.resolveSymbol(new ResolveSymbolRequest(name, null, null));
    }

    private static ResolveSymbolOutcome resolve(RetrievalService service, String name, String kind, Integer limit) {
        return service.resolveSymbol(new ResolveSymbolRequest(name, kind, limit));
    }

    private static List<String> codes(ResolveSymbolOutcome outcome) {
        return outcome.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static void assertUnique(ResolveSymbolOutcome outcome, String id) {
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(outcome.unique().artifactId()).isEqualTo(id);
    }

    private static void assertNoMatch(ResolveSymbolOutcome outcome) {
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(codes(outcome)).containsExactly(ResolveDiagnosticCodes.NO_MATCH);
    }

    // ===== US1: a wrong-package FQN is absent =====

    @Test
    void aWrongPackageFqnIsNoMatchWithTheRealClassAsANearMiss() {
        ResolveSymbolOutcome outcome = resolve(ledgerOnly(), "com.acme.billing.InvoiceService");
        assertNoMatch(outcome);
        assertThat(outcome.unique()).isNull();
        assertThat(outcome.candidates()).isEmpty();
        // 317's lookup on the simple name: same name, distance 0, and the id spells the real package.
        assertThat(outcome.nearMisses()).contains(new NearMissCandidate("InvoiceService", 0, LEDGER));
        assertThat(outcome.nearMisses()).allSatisfy(n -> assertThat(n.distance()).isZero());
    }

    @Test
    void theUndottedNameStillResolvesUnique() {
        assertUnique(resolve(ledgerOnly(), "InvoiceService"), LEDGER);
    }

    @Test
    void aWrongPackageNestedTypeIsNoMatch() {
        assertNoMatch(resolve(ledgerOnly(), "com.acme.billing.Invoice.Line"));
        assertNoMatch(resolve(ledgerOnly(), "Receipt.Line"));
    }

    // ===== US2: exact and shorthand forms keep resolving =====

    @Test
    void theExactFqnResolvesUnique() {
        assertUnique(resolve(ledgerOnly(), "com.acme.ledger.InvoiceService"), LEDGER);
    }

    @Test
    void aPartlyQualifiedNameResolvesUnique() {
        assertUnique(resolve(ledgerOnly(), "ledger.InvoiceService"), LEDGER);
        assertUnique(resolve(ledgerOnly(), "acme.ledger.InvoiceService"), LEDGER);
    }

    @Test
    void nestedShorthandResolvesUnique() {
        assertUnique(resolve(ledgerOnly(), "Invoice.Line"), LINE);
        assertUnique(resolve(ledgerOnly(), "ledger.Invoice.Line"), LINE);
        assertUnique(resolve(ledgerOnly(), "com.acme.ledger.Invoice.Line"), LINE);
    }

    @Test
    void aCaseVariantOfTheExactFqnStillResolves() {
        // The QUALIFIED_NAME_NORMALIZED clause is case-insensitive, so this matched before 514 and must still.
        assertUnique(resolve(ledgerOnly(), "com.acme.Ledger.InvoiceService"), LEDGER);
    }

    @Test
    void theSurvivorKeepsItsOwnQualifiedNameAndMatchStrengthInMatchedAttributes() {
        ResolveSymbolOutcome outcome = resolve(ledgerOnly(), "com.acme.ledger.InvoiceService");
        assertThat(outcome.unique().matchedAttributes()).containsExactly(
                new MatchedAttribute("name", List.of("InvoiceService"), false),
                new MatchedAttribute("qualifiedName", List.of("com.acme.ledger.InvoiceService"), false));
        assertThat(outcome.unique().rank()).isEqualTo(1);
    }

    // ===== US3: the exact FQN wins over a same-named class =====

    @Test
    void twoSameNamedClassesTheExactFqnIsUnique() {
        RetrievalService service = with(javaClass(BILLING, "InvoiceService", "com.acme.billing.InvoiceService"));
        assertUnique(resolve(service, "com.acme.billing.InvoiceService"), BILLING);
        assertUnique(resolve(service, "com.acme.ledger.InvoiceService"), LEDGER);
    }

    @Test
    void twoSameNamedClassesTheUndottedNameIsStillCandidates() {
        RetrievalService service = with(javaClass(BILLING, "InvoiceService", "com.acme.billing.InvoiceService"));
        ResolveSymbolOutcome outcome = resolve(service, "InvoiceService");
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(ResolvedRef::artifactId).containsExactly(BILLING, LEDGER);
    }

    @Test
    void aSuffixMatchesOnAWholeSegmentNeverInsideOne() {
        RetrievalService service = with(javaClass(SUBLEDGER, "InvoiceService", "com.acme.subledger.InvoiceService"));
        assertUnique(resolve(service, "ledger.InvoiceService"), LEDGER);
        assertUnique(resolve(service, "subledger.InvoiceService"), SUBLEDGER);
    }

    @Test
    void twoSuffixSurvivorsAreHonestCandidatesInTheShippedOrder() {
        // `billing.InvoiceService` is held by two packages: both compete, ordered by qualified name (both are
        // SIMPLE_NAME strength: neither equals the written name).
        RetrievalService service = with(
                javaClass(BILLING, "InvoiceService", "com.acme.billing.InvoiceService"),
                javaClass("java.class:org.other.billing.InvoiceService", "InvoiceService",
                        "org.other.billing.InvoiceService"));
        ResolveSymbolOutcome outcome = resolve(service, "billing.InvoiceService");
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(ResolvedRef::artifactId)
                .containsExactly(BILLING, "java.class:org.other.billing.InvoiceService");
        assertThat(outcome.candidates()).extracting(ResolvedRef::rank).containsExactly(1, 2);
    }

    @Test
    void anExactSurvivorOrdersBeforeASuffixSurvivorUnderALimit() {
        // `billing.InvoiceService` is the exact qualified name of one type and a suffix of another.
        RetrievalService service = with(
                javaClass(BILLING, "InvoiceService", "com.acme.billing.InvoiceService"),
                javaClass("java.class:billing.InvoiceService", "InvoiceService", "billing.InvoiceService"));
        ResolveSymbolOutcome outcome = resolve(service, "billing.InvoiceService", null, 1);
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(ResolvedRef::artifactId)
                .containsExactly("java.class:billing.InvoiceService");
        assertThat(outcome.omittedCount()).isEqualTo(1);
    }

    // ===== edge cases =====

    @Test
    void aCandidateWithNoStoredQualifiedNameDoesNotCompeteForADottedName() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                javaClass("java.class:loose.Widget", "Widget", ""),
                javaClass("java.class:nullqn.Widget", "Widget", null)));
        assertNoMatch(resolve(service, "com.acme.Widget"));
        // The undotted name has no qualified name to confirm, so both still compete.
        assertThat(resolve(service, "Widget").candidates()).hasSize(2);
    }

    @Test
    void aKindHintNarrowsTheSurvivorsAndTheRuleStillApplies() {
        RetrievalService service = with(javaClass(BILLING, "InvoiceService", "com.acme.billing.InvoiceService"));
        assertUnique(resolve(service, "com.acme.billing.InvoiceService", "java.class", null), BILLING);
        assertNoMatch(resolve(ledgerOnly(), "com.acme.billing.InvoiceService", "java.class", null));
    }

    @Test
    void theMemberFormsAlreadyCheckTheOwnerAndStillDo() {
        RetrievalService service = ledgerOnly();
        assertNoMatch(resolve(service, "com.acme.billing.InvoiceService#total"));
        assertNoMatch(resolve(service, "com.acme.billing.InvoiceService.total"));
        assertUnique(resolve(service, "com.acme.ledger.InvoiceService#total"), TOTAL);
        assertUnique(resolve(service, "ledger.InvoiceService.total"), TOTAL);
        assertUnique(resolve(service, "InvoiceService#total"), TOTAL);
    }

    @Test
    void aConstantCaseDottedNameKeepsItsMemberInterpretationInTheUnion() {
        // COM.ACME.LIMITS.MAX_SIZE reads as a TYPE (qualified COM.ACME.LIMITS.MAX_SIZE) and as a MEMBER
        // MAX_SIZE of COM.ACME.LIMITS. Only the TYPE reading is filtered; the member still resolves.
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                javaMethod("java.method:COM.ACME.LIMITS#MAX_SIZE", "MAX_SIZE", "COM.ACME.LIMITS#MAX_SIZE",
                        "COM.ACME.LIMITS"),
                javaClass("java.class:com.other.MAX_SIZE", "MAX_SIZE", "com.other.MAX_SIZE")));
        assertUnique(resolve(service, "COM.ACME.LIMITS.MAX_SIZE"), "java.method:COM.ACME.LIMITS#MAX_SIZE");
        assertUnique(resolve(service, "com.other.MAX_SIZE"), "java.class:com.other.MAX_SIZE");
    }

    @Test
    void anUnknownKindIsStillIgnoredWithItsAdvisory() {
        ResolveSymbolOutcome outcome = resolve(ledgerOnly(), "com.acme.billing.InvoiceService", "nope.kind", null);
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(codes(outcome)).containsExactly(ResolveDiagnosticCodes.INVALID_KIND, ResolveDiagnosticCodes.NO_MATCH);
    }

    /**
     * Opus diff review r1: the rule is plugin-agnostic. A non-member artifact of any kind (here a demo kind
     * standing in for a dotted {@code schema.table} name) competes for a dotted name only on its qualified name.
     */
    @Test
    void aNonJavaKindIsHeldToTheSameQualifiedNameRule() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                demoWidget("demo.widget:SALES.ORDERS", "ORDERS", "SALES.ORDERS")));
        assertUnique(resolve(service, "sales.ORDERS"), "demo.widget:SALES.ORDERS");
        assertNoMatch(resolve(service, "other.ORDERS"));
        assertUnique(resolve(service, "ORDERS"), "demo.widget:SALES.ORDERS");
    }
}
