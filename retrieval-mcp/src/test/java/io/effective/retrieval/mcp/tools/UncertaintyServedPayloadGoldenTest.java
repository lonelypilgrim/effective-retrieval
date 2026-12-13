package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.structure.ArtifactIdentity;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import io.effective.retrieval.core.runtime.structure.UncertaintyViewMapper;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 167 (I-4, 167 remediation) — TRUE byte/string-equality goldens over the SERVED {@code impact} and
 * {@code describe_artifact_structure} payloads (the wire form an agent actually sees, produced by the SAME
 * {@link ImpactTool#toPayload}/{@link DescribeArtifactStructureTool#toPayload} encoder the server dispatches),
 * round-tripped against checked-in golden FILES. This complements the fix-context served golden
 * ({@link FixContextServedPayloadByteIdentityGoldenTest}) so all three change-safety surfaces have a committed
 * served-payload golden (the 149 lesson: gate read-path features on a REAL served artifact, not inline
 * {@code .contains}). Regenerate with {@code -Der.regen.golden}.
 */
class UncertaintyServedPayloadGoldenTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String IMPACT_GOLDEN = "/uncertainty/served-impact-uncertainty-golden.json";
    private static final String DESCRIBE_GOLDEN = "/uncertainty/served-describe-uncertainty-golden.json";

    @Test
    void servedImpactPayloadIsByteIdenticalToTheCheckedInGolden() throws Exception {
        List<ImpactHop> hops = List.of(
                new ImpactHop("java.method:H1", "java.method", "h1", 1, "calls", null, Confidence.HEURISTIC),
                new ImpactHop("java.method:E1", "java.method", "e1", 1, "calls", null, Confidence.EXACT),
                new ImpactHop("java.template:V", "java.template", "v", 2, "renders", null, Confidence.INFERRED));
        UncertaintyBlock block = new UncertaintyReadModel().composeImpactSubset(hops);
        ImpactResult result = new ImpactResult("java.method:Origin#m()", hops,
                GenerationFreshnessState.CURRENT, null, List.of())
                .withUncertainty(UncertaintyViewMapper.toView(block));

        assertServedMatchesGolden(ImpactTool.toPayload(result), IMPACT_GOLDEN);
    }

    @Test
    void servedDescribePayloadIsByteIdenticalToTheCheckedInGolden() throws Exception {
        // A resolved describe structure carrying a full (non-clean) uncertainty view, attached the SAME way the
        // describe surface attaches it. Feature 230: the SERVED describe payload is now detailLevel-governed and
        // STANDARD (the default) COLLAPSES uncertainty; this golden deliberately pins the detailLevel=full
        // ENUMERATED served shape (still a real served shape) — the collapsed default is guarded by the new
        // UncertaintyCollapseTest + DescribeArtifactStructureContractTest. byReason is additive on the view.
        ArtifactIdentity identity = new ArtifactIdentity("java.method:com.acme.Svc#m()", "java.method", "root",
                "m", "com.acme.Svc#m()", "a method", null, "stub-plugin");
        UncertaintyView view = new UncertaintyView(false, 2, 1,
                List.of(new UncertaintyView.Link("java.method:com.acme.H#h()", "java.method:com.acme.Svc#m()",
                        "calls/declaring-class-fallback")),
                List.of(new UncertaintyView.UnpinnedCall("java.method:com.acme.Svc#m()", "java.class:com.acme.Base",
                        "member unpinned among 3 declaring-class candidates", 3)),
                0, List.of(), false, 0, null,
                "heuristic links present — consider validate_refactoring",
                List.of(new UncertaintyView.ReasonCount("calls/declaring-class-fallback", 1),
                        new UncertaintyView.ReasonCount(
                                "member unpinned among 3 declaring-class candidates", 1)));
        ArtifactStructure structure = new ArtifactStructure("gen-uncertainty", identity, List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), Confidence.EXACT)
                .withUncertainty(view);

        assertServedMatchesGolden(DescribeArtifactStructureTool.toPayload(
                structure, io.effective.retrieval.core.api.model.DetailLevel.FULL), DESCRIBE_GOLDEN);
    }

    private void assertServedMatchesGolden(Map<String, Object> payload, String goldenResource) throws Exception {
        String served = MAPPER.writeValueAsString(payload);
        if (Boolean.getBoolean("er.regen.golden")) {
            System.out.println("REGEN " + goldenResource + " >>>" + served + "<<<");
            return;
        }
        String golden = readGolden(goldenResource).strip();
        assertThat(served).isEqualTo(golden);
        assertThat(served.getBytes(StandardCharsets.UTF_8))
                .isEqualTo(golden.getBytes(StandardCharsets.UTF_8));
    }

    private String readGolden(String resource) throws Exception {
        try (InputStream in = getClass().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing golden resource " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
