package io.effective.retrieval.core.runtime.claims;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolTestFixtures;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 514 (FR-002): check_facts' nested-type path and resolve_symbol's TYPE branch read a dotted type name
 * through the one shared predicate, so over the same artifacts they name the same types. Before 514
 * resolve_symbol also accepted a same-simple-name class from another package, so the two surfaces disagreed on
 * a wrong-package name: check_facts found nothing, resolve_symbol answered {@code unique}.
 */
class QualifiedTypeNameCheckFactsParityTest {

    private static final List<Artifact> ARTIFACTS = List.of(
            ResolveSymbolTestFixtures.javaClass("java.class:com.acme.ledger.InvoiceService", "InvoiceService",
                    "com.acme.ledger.InvoiceService"),
            ResolveSymbolTestFixtures.javaClass("java.class:com.acme.subledger.InvoiceService", "InvoiceService",
                    "com.acme.subledger.InvoiceService"),
            ResolveSymbolTestFixtures.javaClass("java.class:com.acme.ledger.Invoice", "Invoice",
                    "com.acme.ledger.Invoice"),
            ResolveSymbolTestFixtures.javaClass("java.class:com.acme.ledger.Invoice.Line", "Line",
                    "com.acme.ledger.Invoice.Line"),
            ResolveSymbolTestFixtures.javaClass("java.class:com.acme.billing.Statement.Line", "Line",
                    "com.acme.billing.Statement.Line"),
            ResolveSymbolTestFixtures.javaConstructor("java.constructor:com.acme.ledger.InvoiceService#<init>()",
                    "InvoiceService", "com.acme.ledger.InvoiceService"));

    @TempDir
    Path projectRoot;

    @ParameterizedTest
    @ValueSource(strings = {
            "com.acme.billing.InvoiceService", "com.acme.ledger.InvoiceService", "ledger.InvoiceService",
            "subledger.InvoiceService", "acme.InvoiceService", "Invoice.Line", "Statement.Line", "Receipt.Line",
            "com.acme.billing.Invoice.Line", "COM.ACME.LEDGER.InvoiceService", "billing.Statement.Line"})
    void bothSurfacesNameTheSameTypesForADottedName(String name) {
        GraphSnapshot snapshot = ClaimFixtures.graph(ARTIFACTS, List.of());
        List<String> checkFacts = new ClaimSubjectResolver(snapshot).resolveDottedTypeSuffix(name);

        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, ARTIFACTS);
        ResolveSymbolOutcome outcome = service.resolveSymbol(new ResolveSymbolRequest(name, null, 50));
        TreeSet<String> resolved = new TreeSet<>();
        switch (outcome.variant()) {
            case UNIQUE -> resolved.add(outcome.unique().artifactId());
            case CANDIDATES -> outcome.candidates().stream().map(ResolvedRef::artifactId).forEach(resolved::add);
            case NONE -> { }
        }
        assertThat(resolved).containsExactlyElementsOf(checkFacts);
    }

    @ParameterizedTest
    @ValueSource(strings = {"com.acme.billing.InvoiceService", "acme.InvoiceService", "Receipt.Line"})
    void aNameNoTypeHoldsIsAbsentOnBothSurfaces(String name) {
        GraphSnapshot snapshot = ClaimFixtures.graph(ARTIFACTS, List.of());
        assertThat(new ClaimSubjectResolver(snapshot).resolveDottedTypeSuffix(name)).isEmpty();
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, ARTIFACTS);
        assertThat(service.resolveSymbol(new ResolveSymbolRequest(name, null, null)).variant())
                .isEqualTo(ResolveSymbolOutcome.Variant.NONE);
    }
}
