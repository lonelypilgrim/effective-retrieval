package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 498 (plan D7) — the projection does exactly the enumerated delta and nothing else; each rule is
 * shown changing one input, and an input outside the rules is shown passing through untouched.
 */
class Packet498ProjectionTest {

    private static String q(String s) {
        return s.replace('\'', '"');
    }

    @Test
    void dropsRankFeatureValueAndKeepsTheNumberOnce() {
        String in = q("{'rankedResources':[{'rank':1,'rankEvidence':[{'feature':'f','value':5,'contribution':5}]}]}");
        assertThat(Packet498Projection.apply(in))
                .isEqualTo(q("{'rankedResources':[{'rank':1,'rankEvidence':[{'feature':'f','contribution':5}]}]}"));
    }

    @Test
    void dropsEmptyRecordComponentsButKeepsZeroFalseAndTheNullGeneration() {
        String in = q("{'prompt':'p','generationId':null,'intentEvidence':[],'summary':{'deterministic':'d',"
                + "'llm':null,'llmDiagnostics':[]},'rankedResources':[{'rank':1,'score':0,'role':null,"
                + "'evidenceRefs':[],'changeSurface':null}],'omitted':{'resources':0,'reason':null,'nextSteps':[],"
                + "'empty':true}}");
        assertThat(Packet498Projection.apply(in)).isEqualTo(q("{'prompt':'p','generationId':null,"
                + "'summary':{'deterministic':'d'},'rankedResources':[{'rank':1,'score':0}],"
                + "'omitted':{'resources':0,'empty':true}}"));
    }

    @Test
    void compactsMapComponentsAndDropsOnesThatCompactToNothing() {
        String in = q("{'followUpHints':[{'rank':1,'arguments':{'a':'x','b':null,'c':[]}},{'rank':2,"
                + "'arguments':{'b':null}}],'relationshipPaths':[{'pathLength':0,'confidenceMix':{},'path':"
                + "[{'sourceId':'s','evidenceRefs':[]}]}]}");
        assertThat(Packet498Projection.apply(in)).isEqualTo(q("{'followUpHints':[{'rank':1,'arguments':{'a':'x'}},"
                + "{'rank':2}],'relationshipPaths':[{'pathLength':0,'path':[{'sourceId':'s'}]}]}"));
    }

    @Test
    void theNullOnlyComponentsKeepAnEmptyValue() {
        String in = q("{'completeness':{},'evidencePacket':[{'id':'e','precision':'','snippet':''}],"
                + "'diagnostics':[{'code':'c','omittedSurfaces':0}]}");
        assertThat(Packet498Projection.apply(in)).isEqualTo(in);
    }

    @Test
    void anAlreadyProjectedPacketIsAFixedPoint() {
        String in = q("{'prompt':'p','generationId':'g','rankedResources':[{'rank':1,'whyRelated':['w'],"
                + "'rankEvidence':[{'feature':'f','contribution':1}]}],'omitted':{'resources':0}}");
        assertThat(Packet498Projection.apply(in)).isEqualTo(in);
    }
}
