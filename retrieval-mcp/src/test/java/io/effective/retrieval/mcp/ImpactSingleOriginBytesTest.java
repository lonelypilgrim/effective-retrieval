package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.render.ImpactRenderer;
import io.effective.retrieval.mcp.render.ResponseFormat;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 531 (FR-002, T004): single-origin {@code impact} replies are byte-identical to base. The literals were
 * captured from master {@code f9761647c} before any 531 refactor: a method origin, a type roll-up and an honest zero,
 * each as the served JSON text and as markdown and plain renderings.
 */
class ImpactSingleOriginBytesTest {

    @TempDir
    Path projectRoot;

    @ParameterizedTest
    @ValueSource(strings = {ImpactOriginsGraphFixture.A, ImpactOriginsGraphFixture.T, ImpactOriginsGraphFixture.L})
    void aSingleOriginReplyKeepsItsBaseBytesInEveryFormat(String origin) throws Exception {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        MaddSeamTestSupport served = new MaddSeamTestSupport();
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));
        served.register("impact", 65_536, in -> ImpactTool.toPayload(tool.handle(in), null));

        String json = served.callText("impact", Map.of("artifactId", origin));
        ImpactResult result = service.impact(new ImpactQuery(origin, RetrievalControls.defaults(), null));
        String markdown = new ImpactRenderer(ResponseFormat.MARKDOWN).render(result);
        String plain = new ImpactRenderer(ResponseFormat.PLAIN).render(result);

        if (System.getenv("ER531_CAPTURE") != null) {
            System.out.println("PIN|" + origin + "|json|" + json);
            System.out.println("PIN|" + origin + "|markdown|" + markdown.replace("\n", "\\n"));
            System.out.println("PIN|" + origin + "|plain|" + plain.replace("\n", "\\n"));
        }
        assertThat(json).isEqualTo(PINS.get(origin + "|json"));
        assertThat(markdown).isEqualTo(PINS.get(origin + "|markdown"));
        assertThat(plain).isEqualTo(PINS.get(origin + "|plain"));
    }

    private static final Map<String, String> PINS = Map.ofEntries(
            Map.entry("java.class:p.T|json",
                    "{\"originArtifactId\":\"java.class:p.T\",\"originLocation\":{\"path\":\"src/p/T.java\",\"startLine\""
                    + ":3,\"endLine\":9,\"rangePrecision\":\"ARTIFACT_RANGE\",\"coordinateSource\":\"PRIMARY_EVIDENCE\"},\""
                    + "impacted\":[{\"id\":\"java.method:q.C1#c()\",\"name\":\"c\",\"kind\":\"java.method\",\"location\":{\""
                    + "path\":\"src/q/C1.java\",\"startLine\":3,\"endLine\":9,\"rangePrecision\":\"DERIVED_FROM_SOURCE_LOCA"
                    + "TION\",\"coordinateSource\":\"SOURCE_LOCATION_STRING\"},\"confidence\":\"EXACT\",\"hopDistance\":1,\""
                    + "linkType\":\"calls\",\"viaMember\":\"java.method:p.T#a()\"},{\"id\":\"java.method:q.C2#c()\",\"name\""
                    + ":\"c\",\"kind\":\"java.method\",\"location\":{\"path\":\"src/q/C2.java\",\"startLine\":3,\"endLine\""
                    + ":9,\"rangePrecision\":\"DERIVED_FROM_SOURCE_LOCATION\",\"coordinateSource\":\"SOURCE_LOCATION_STRING"
                    + "\"},\"confidence\":\"EXACT\",\"hopDistance\":1,\"linkType\":\"calls\",\"viaMember\":\"java.method:p."
                    + "T#a()\"},{\"id\":\"java.method:q.Z#z()\",\"name\":\"z\",\"kind\":\"java.method\",\"location\":{\"pat"
                    + "h\":\"src/q/Z.java\",\"startLine\":3,\"endLine\":9,\"rangePrecision\":\"DERIVED_FROM_SOURCE_LOCATION"
                    + "\",\"coordinateSource\":\"SOURCE_LOCATION_STRING\"},\"confidence\":\"EXACT\",\"hopDistance\":1,\"lin"
                    + "kType\":\"calls\",\"viaMember\":\"java.method:p.T#b()\"},{\"id\":\"java.method:q.D#d()\",\"name\":\""
                    + "d\",\"kind\":\"java.method\",\"location\":{\"path\":\"src/q/D.java\",\"startLine\":3,\"endLine\":9,\""
                    + "rangePrecision\":\"DERIVED_FROM_SOURCE_LOCATION\",\"coordinateSource\":\"SOURCE_LOCATION_STRING\"},\""
                    + "confidence\":\"EXACT\",\"hopDistance\":2,\"linkType\":\"calls\",\"viaMember\":\"java.method:p.T#a()\""
                    + "}],\"freshnessState\":\"CURRENT\",\"diagnostics\":[{\"code\":\"impact.member_rollup\",\"severity\":\""
                    + "INFO\",\"message\":\"java.class:p.T impact includes its 2 declared members (2 of them credited with "
                    + "a row).\",\"affectedArtifactIds\":[\"java.class:p.T\"],\"generationId\":\"generation-1\",\"producer\""
                    + ":\"core-runtime\",\"details\":{\"contributingMembers\":2,\"members\":2}}],\"responseConfidence\":{\""
                    + "highest\":\"EXACT\",\"lowest\":\"EXACT\",\"countsByBand\":{\"EXACT\":4}},\"pageInfo\":{\"total\":4,\""
                    + "returned\":4,\"hasMore\":false,\"omittedCount\":0,\"byteEstimate\":742,\"tokenEstimate\":186},\"unce"
                    + "rtainty\":{\"clean\":true,\"heuristicLinkCount\":0,\"inferredLinkCount\":0,\"reasonSummary\":[\"call"
                    + "s\"],\"truncated\":false,\"omittedCount\":0},\"impactedKindHistogram\":[{\"kind\":\"java.method\",\""
                    + "count\":4}]}"),
            Map.entry("java.class:p.T|markdown",
                    "# impact — origin=java.class:p.T — 4 hop(s) — freshness=CURRENT\n\norigin location: src/p/T.java:3-9"
                    + "\n\n## Kind breakdown\n- java.method: 4\n\n## 🟢 java.method:q.C1#c() (d=1)\n- kind: java.method\n- n"
                    + "ame: c\n- via: [calls]\n- via member: java.method:p.T#a()\n- confidence: EXACT\n- source: src/q/C1.j"
                    + "ava:L3-L9\n\n## 🟢 java.method:q.C2#c() (d=1)\n- kind: java.method\n- name: c\n- via: [calls]\n- via "
                    + "member: java.method:p.T#a()\n- confidence: EXACT\n- source: src/q/C2.java:L3-L9\n\n## 🟢 java.method:"
                    + "q.Z#z() (d=1)\n- kind: java.method\n- name: z\n- via: [calls]\n- via member: java.method:p.T#b()\n- "
                    + "confidence: EXACT\n- source: src/q/Z.java:L3-L9\n\n## 🟢 java.method:q.D#d() (d=2)\n- kind: java.meth"
                    + "od\n- name: d\n- via: [calls]\n- via member: java.method:p.T#a()\n- confidence: EXACT\n- source: src"
                    + "/q/D.java:L3-L9\n\n## Diagnostics\n- impact.member_rollup: java.class:p.T impact includes its 2 decl"
                    + "ared members (2 of them credited with a row).\n\n"),
            Map.entry("java.class:p.T|plain",
                    "# impact — origin=java.class:p.T — 4 hop(s) — freshness=CURRENT\n\norigin location: src/p/T.java:3-9"
                    + "\n\n## Kind breakdown\n- java.method: 4\n\n## [HIGH] java.method:q.C1#c() (d=1)\n- kind: java.method"
                    + "\n- name: c\n- via: [calls]\n- via member: java.method:p.T#a()\n- confidence: EXACT\n- source: src/q"
                    + "/C1.java:L3-L9\n\n## [HIGH] java.method:q.C2#c() (d=1)\n- kind: java.method\n- name: c\n- via: [call"
                    + "s]\n- via member: java.method:p.T#a()\n- confidence: EXACT\n- source: src/q/C2.java:L3-L9\n\n## [HIG"
                    + "H] java.method:q.Z#z() (d=1)\n- kind: java.method\n- name: z\n- via: [calls]\n- via member: java.met"
                    + "hod:p.T#b()\n- confidence: EXACT\n- source: src/q/Z.java:L3-L9\n\n## [HIGH] java.method:q.D#d() (d=2"
                    + ")\n- kind: java.method\n- name: d\n- via: [calls]\n- via member: java.method:p.T#a()\n- confidence: "
                    + "EXACT\n- source: src/q/D.java:L3-L9\n\n## Diagnostics\n- impact.member_rollup: java.class:p.T impact"
                    + " includes its 2 declared members (2 of them credited with a row).\n\n"),
            Map.entry("java.method:p.T#a()|json",
                    "{\"originArtifactId\":\"java.method:p.T#a()\",\"originLocation\":{\"path\":\"src/p/T.java\",\"startL"
                    + "ine\":3,\"endLine\":9,\"rangePrecision\":\"ARTIFACT_RANGE\",\"coordinateSource\":\"PRIMARY_EVIDENCE\""
                    + "},\"impacted\":[{\"id\":\"java.class:p.T\",\"name\":\"T\",\"kind\":\"java.class\",\"location\":{\"pa"
                    + "th\":\"src/p/T.java\",\"startLine\":3,\"endLine\":9,\"rangePrecision\":\"DERIVED_FROM_SOURCE_LOCATIO"
                    + "N\",\"coordinateSource\":\"SOURCE_LOCATION_STRING\"},\"confidence\":\"EXACT\",\"hopDistance\":1,\"li"
                    + "nkType\":\"declares\"},{\"id\":\"java.method:q.C1#c()\",\"name\":\"c\",\"kind\":\"java.method\",\"lo"
                    + "cation\":{\"path\":\"src/q/C1.java\",\"startLine\":3,\"endLine\":9,\"rangePrecision\":\"DERIVED_FROM"
                    + "_SOURCE_LOCATION\",\"coordinateSource\":\"SOURCE_LOCATION_STRING\"},\"confidence\":\"EXACT\",\"hopDi"
                    + "stance\":1,\"linkType\":\"calls\"},{\"id\":\"java.method:q.C2#c()\",\"name\":\"c\",\"kind\":\"java.m"
                    + "ethod\",\"location\":{\"path\":\"src/q/C2.java\",\"startLine\":3,\"endLine\":9,\"rangePrecision\":\""
                    + "DERIVED_FROM_SOURCE_LOCATION\",\"coordinateSource\":\"SOURCE_LOCATION_STRING\"},\"confidence\":\"EXA"
                    + "CT\",\"hopDistance\":1,\"linkType\":\"calls\"},{\"id\":\"java.method:q.D#d()\",\"name\":\"d\",\"kind"
                    + "\":\"java.method\",\"location\":{\"path\":\"src/q/D.java\",\"startLine\":3,\"endLine\":9,\"rangePrec"
                    + "ision\":\"DERIVED_FROM_SOURCE_LOCATION\",\"coordinateSource\":\"SOURCE_LOCATION_STRING\"},\"confiden"
                    + "ce\":\"EXACT\",\"hopDistance\":2,\"linkType\":\"calls\"}],\"freshnessState\":\"CURRENT\",\"responseC"
                    + "onfidence\":{\"highest\":\"EXACT\",\"lowest\":\"EXACT\",\"countsByBand\":{\"EXACT\":4}},\"pageInfo\""
                    + ":{\"total\":4,\"returned\":4,\"hasMore\":false,\"omittedCount\":0,\"byteEstimate\":603,\"tokenEstima"
                    + "te\":151},\"uncertainty\":{\"clean\":true,\"heuristicLinkCount\":0,\"inferredLinkCount\":0,\"reasonS"
                    + "ummary\":[\"calls\",\"declares\"],\"truncated\":false,\"omittedCount\":0},\"impactedKindHistogram\":"
                    + "[{\"kind\":\"java.method\",\"count\":3},{\"kind\":\"java.class\",\"count\":1}]}"),
            Map.entry("java.method:p.T#a()|markdown",
                    "# impact — origin=java.method:p.T#a() — 4 hop(s) — freshness=CURRENT\n\norigin location: src/p/T.jav"
                    + "a:3-9\n\n## Kind breakdown\n- java.method: 3\n- java.class: 1\n\n## 🟢 java.class:p.T (d=1)\n- kind: "
                    + "java.class\n- name: T\n- via: [declares]\n- confidence: EXACT\n- source: src/p/T.java:L3-L9\n\n## 🟢 "
                    + "java.method:q.C1#c() (d=1)\n- kind: java.method\n- name: c\n- via: [calls]\n- confidence: EXACT\n- s"
                    + "ource: src/q/C1.java:L3-L9\n\n## 🟢 java.method:q.C2#c() (d=1)\n- kind: java.method\n- name: c\n- via"
                    + ": [calls]\n- confidence: EXACT\n- source: src/q/C2.java:L3-L9\n\n## 🟢 java.method:q.D#d() (d=2)\n- k"
                    + "ind: java.method\n- name: d\n- via: [calls]\n- confidence: EXACT\n- source: src/q/D.java:L3-L9\n\n"),
            Map.entry("java.method:p.T#a()|plain",
                    "# impact — origin=java.method:p.T#a() — 4 hop(s) — freshness=CURRENT\n\norigin location: src/p/T.jav"
                    + "a:3-9\n\n## Kind breakdown\n- java.method: 3\n- java.class: 1\n\n## [HIGH] java.class:p.T (d=1)\n- k"
                    + "ind: java.class\n- name: T\n- via: [declares]\n- confidence: EXACT\n- source: src/p/T.java:L3-L9\n\n"
                    + "## [HIGH] java.method:q.C1#c() (d=1)\n- kind: java.method\n- name: c\n- via: [calls]\n- confidence: "
                    + "EXACT\n- source: src/q/C1.java:L3-L9\n\n## [HIGH] java.method:q.C2#c() (d=1)\n- kind: java.method\n-"
                    + " name: c\n- via: [calls]\n- confidence: EXACT\n- source: src/q/C2.java:L3-L9\n\n## [HIGH] java.metho"
                    + "d:q.D#d() (d=2)\n- kind: java.method\n- name: d\n- via: [calls]\n- confidence: EXACT\n- source: src/"
                    + "q/D.java:L3-L9\n\n"),
            Map.entry("java.method:q.L#l()|json",
                    "{\"originArtifactId\":\"java.method:q.L#l()\",\"originLocation\":{\"path\":\"src/q/L.java\",\"startL"
                    + "ine\":3,\"endLine\":9,\"rangePrecision\":\"ARTIFACT_RANGE\",\"coordinateSource\":\"PRIMARY_EVIDENCE\""
                    + "},\"completeness\":{\"state\":\"empty\"},\"freshnessState\":\"CURRENT\",\"diagnostics\":[{\"code\":\""
                    + "impact.no_dependents\",\"severity\":\"INFO\",\"message\":\"java.method:q.L#l() has no recorded depen"
                    + "dents.\",\"affectedArtifactIds\":[\"java.method:q.L#l()\"],\"recommendedAction\":\"Use the indexed r"
                    + "etrieval path or rebuild the index.\",\"generationId\":\"generation-1\",\"producer\":\"core-runtime\""
                    + "}],\"pageInfo\":{\"total\":0,\"returned\":0,\"hasMore\":false,\"omittedCount\":0,\"byteEstimate\":2,"
                    + "\"tokenEstimate\":1},\"uncertainty\":{\"clean\":true,\"heuristicLinkCount\":0,\"inferredLinkCount\":"
                    + "0,\"truncated\":false,\"omittedCount\":0}}"),
            Map.entry("java.method:q.L#l()|markdown",
                    "# impact — origin=java.method:q.L#l() — 0 hop(s) — freshness=CURRENT\n\norigin location: src/q/L.jav"
                    + "a:3-9\n\n🔴 No impacted artifacts found.\n\n## Diagnostics\n- impact.no_dependents: java.method:q.L#l"
                    + "() has no recorded dependents.\n\n"),
            Map.entry("java.method:q.L#l()|plain",
                    "# impact — origin=java.method:q.L#l() — 0 hop(s) — freshness=CURRENT\n\norigin location: src/q/L.jav"
                    + "a:3-9\n\n[NONE] No impacted artifacts found.\n\n## Diagnostics\n- impact.no_dependents: java.method:"
                    + "q.L#l() has no recorded dependents.\n\n"));
}
