package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T-i, FR-011) — {@code resolveTableRoot}'s plain-NAME branch: a table NAME (or its
 * qualifiedName) is matched {@code equalsIgnoreCase} against {@code db.table} artifacts and the single
 * survivor is resolved by id; this is distinct from the {@code db.table:}-prefixed legacy-id branch that
 * routes through the {@code resolveTableReference} seam. The resolved subject is the canonical id either
 * way.
 */
class ResolveTableRootNameMatchTest {

    @TempDir
    Path projectRoot;

    @Test
    void plainNameResolvesToTheSingleSurvivorCanonicalIdByName() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.jpaOnly());
        // Case-insensitive plain NAME match: "PATIENT" -> db.table:public.patient.
        TableTraceResult result = service.traceFromTable("PATIENT", RetrievalControls.defaults(), null);
        assertThat(result.envelope().subject()).isEqualTo("db.table:public.patient");
        assertThat(result.entityRepositoryMappers()).extracting(m -> m.entity().artifactId())
                .containsExactly("jpa.entity:Patient");
    }

    @Test
    void qualifiedNameResolvesToTheSameCanonicalIdAsThePlainName() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.jpaOnly());
        TableTraceResult result = service.traceFromTable("public.patient", RetrievalControls.defaults(),
                null);
        assertThat(result.envelope().subject()).isEqualTo("db.table:public.patient");
    }

    @Test
    void dbTablePrefixedIdGoesThroughTheLegacyReferenceResolverBranch() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.tableCanonicalId());
        // A db.table:-prefixed legacy id takes the resolveTableReference branch and maps to the canonical id.
        TableTraceResult result = service.traceFromTable(TraceFixtures.ACCOUNT_LEGACY_ID,
                RetrievalControls.defaults(), null);
        assertThat(result.envelope().subject()).isEqualTo(TraceFixtures.CANONICAL_ACCOUNT_ID);
    }
}
