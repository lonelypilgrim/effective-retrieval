package io.effective.retrieval.core.runtime.service;

import java.nio.file.Path;
import java.util.List;

/**
 * Feature 197 (T003, FR-009(i)) — the REAL benchmark args harvested from the 196 drift-baseline
 * TSVs ({@code docs/tests/results/openmrs-er-cbm-mcp-rerun-2026-06-11-196-drift/er-mcp-summary.tsv}
 * and {@code .../shopizer-er-mcp-run-2026-06-11-196-drift/er-mcp-summary.tsv}), used by the
 * assume-gated real-corpus parity runs.
 *
 * <p><b>Recorded absence (spec FR-009(i))</b>: shopizer has NO direct {@code explain_flow} row in
 * the 45-op suite — flow coverage there arrives only via the {@code trace_boundary_flow} row 011
 * rider (inner {@code explainFlow} with {@code allowedLinkTypes={calls}}) plus the constructed
 * fixture corpus.
 */
final class ParityArgs197 {
    private ParityArgs197() {
    }

    static final Path OPENMRS_ROOT = Path.of("/home/maks/projects/openmrs-core");
    static final Path SHOPIZER_ROOT = Path.of("/home/maks/projects/shopizer");

    /** One explain_flow row: {@code from} + maxDepth (maxResults is NOT mapped by ExplainRelatedTool). */
    record FlowArgs(String label, String from, int maxDepth) {
    }

    /** One impact row: artifactId + maxDepth + maxResults (both mapped by ImpactTool). */
    record ImpactArgs(String label, String artifactId, int maxDepth, int maxResults) {
    }

    /** One trace_boundary_flow row: entrypoint + maxDepth. */
    record TraceArgs(String label, String entrypoint, int maxDepth) {
    }

    // --- OpenMRS explain_flow rows (served via ExplainRelatedTool forward-flow special case:
    // controls = RetrievalControls.defaults() with ONLY maxDepth overridden).
    static final List<FlowArgs> OPENMRS_FLOW = List.of(
            new FlowArgs("069", "spring.bean:patientService", 5),
            new FlowArgs("070", "java.method:org.openmrs.api.context.Context#getPatientService()", 5));

    // --- OpenMRS impact rows (ImpactTool: defaults with maxResults+maxDepth overridden).
    static final List<ImpactArgs> OPENMRS_IMPACT = List.of(
            new ImpactArgs("061", "spring.bean:patientService", 3, 20),
            new ImpactArgs("062", "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)", 3, 20),
            new ImpactArgs("063", "db.table:catalog=@missing;schema=@missing;table=u:GLOBAL_PROPERTY", 3, 20),
            new ImpactArgs("064", "config.property:general.save", 2, 20),
            new ImpactArgs("075", "jpa.entity:org.openmrs.PatientIdentifier", 3, 20));

    // --- shopizer impact rows (035 = honest-empty).
    static final List<ImpactArgs> SHOPIZER_IMPACT = List.of(
            new ImpactArgs("022", "jpa.entity:com.salesmanager.core.model.catalog.product.Product", 3, 20),
            new ImpactArgs("035",
                    "springdata.repository:com.salesmanager.core.business.repositories.catalog.product"
                            + ".ProductRepository", 3, 20));

    // --- shopizer trace_boundary_flow row 011 (rider; inner explainFlow allowedLinkTypes={calls}).
    static final TraceArgs SHOPIZER_TRACE_011 = new TraceArgs("011", "/api/v1/products", 4);
}
