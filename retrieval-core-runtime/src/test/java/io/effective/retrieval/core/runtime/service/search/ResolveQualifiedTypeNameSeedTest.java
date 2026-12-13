package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolTestFixtures;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.ResolvedSubject;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.SkipReason;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.SubjectSeedResult;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.SubjectSeedSkip;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 514 (FR-006, US4): search's subject seeding reads the shared resolver, so a query token naming a
 * class under the wrong package seeds nothing, while the right FQN in the same query still seeds its class.
 * Before 514 the wrong-package token seeded the same-simple-name class as a graph subject.
 */
class ResolveQualifiedTypeNameSeedTest {

    @TempDir
    Path projectRoot;

    private SubjectSeedResult seeds(String query) {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.acme.ledger.InvoiceService", "InvoiceService",
                        "com.acme.ledger.InvoiceService"),
                ResolveSymbolTestFixtures.javaClass("java.class:com.acme.ledger.Invoice.Line", "Line",
                        "com.acme.ledger.Invoice.Line")));
        return new SubjectSeedResolver(service::resolveSymbol).resolve(query);
    }

    @Test
    void aWrongPackageTokenIsUnresolvedAndSeedsNothing() {
        SubjectSeedResult result = seeds("com.acme.billing.InvoiceService totals");
        assertThat(result.subjects()).isEmpty();
        assertThat(result.skips()).containsExactly(
                new SubjectSeedSkip("com.acme.billing.InvoiceService", SkipReason.UNRESOLVED));
    }

    @Test
    void theRightFqnAndNestedShorthandStillSeed() {
        SubjectSeedResult result = seeds("com.acme.billing.InvoiceService com.acme.ledger.InvoiceService Invoice.Line");
        assertThat(result.subjects()).extracting(ResolvedSubject::artifactId).containsExactlyInAnyOrder(
                "java.class:com.acme.ledger.InvoiceService", "java.class:com.acme.ledger.Invoice.Line");
        assertThat(result.skips()).containsExactly(
                new SubjectSeedSkip("com.acme.billing.InvoiceService", SkipReason.UNRESOLVED));
    }
}
