package io.effective.retrieval.plugin.ofbiz.testdef;

import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginIntegrationRule;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;

/**
 * Feature 259 lane (b) — the OFBiz {@code testdef/*.xml} test-suite plugin. Parses
 * {@code <junit-test-suite class-name="X"/>} suite references and mints a {@code tests} link
 * (EXISTING type, new producer {@code ofbiz-testdef}, HEURISTIC) from a {@code test.junit.method}
 * source attributed to {@code X} to the production code under test — the SAME topology as the
 * tests-junit plugin, so {@code get_test_coverage} / {@code recommend_tests} light up with no
 * read-model change.
 *
 * <p>Discovery-gated: no testdef XML → fully inert. XXE-safe StAX. Co-owns {@code tests} with
 * tests-junit (recorded in {@code EdgeTypeRegistryQueryTest}). Emits NO {@code reads}/{@code writes}.
 */
public class OfbizTestdefRetrievalPlugin implements RetrievalPlugin {

    static final String PRODUCER = "ofbiz-testdef";

    static final String DIAG_XML_PARSE_FAILURE = "ofbiz.testdef.xml_parse_failure";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            "ofbiz-testdef",
            "0.1.1",
            List.of(),
            List.of(),
            List.of(OfbizTestdefArtifactExtractor.KIND_SUITE,
                    OfbizTestdefArtifactExtractor.KIND_TEST_METHOD),
            List.of(OfbizTestdefLinkExtractor.LINK_TYPE),
            List.of(OfbizTestdefLinkExtractor.UNRESOLVED_DIAGNOSTIC,
                    OfbizTestdefLinkExtractor.EXTERNAL_CLASS_DIAGNOSTIC,
                    OfbizTestdefLinkExtractor.RECALL_INCOMPLETE_DIAGNOSTIC,
                    DIAG_XML_PARSE_FAILURE),
            List.of(new PluginIntegrationRule("ofbiz-testdef-suite-tests-class",
                    OfbizTestdefArtifactExtractor.KIND_TEST_METHOD, "java.class",
                    OfbizTestdefLinkExtractor.LINK_TYPE, LinkExtractionScope.PROJECT_WIDE, "")),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of());

    private final OfbizTestdefArtifactExtractor artifactExtractor = new OfbizTestdefArtifactExtractor();
    private final OfbizTestdefLinkExtractor linkExtractor = new OfbizTestdefLinkExtractor();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of(artifactExtractor);
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(linkExtractor);
    }
}
