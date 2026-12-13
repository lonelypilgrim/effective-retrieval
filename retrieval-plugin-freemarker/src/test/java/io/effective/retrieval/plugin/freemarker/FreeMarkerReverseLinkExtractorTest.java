package io.effective.retrieval.plugin.freemarker;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FreeMarkerReverseLinkExtractorTest {

    private final FreeMarkerReverseLinkExtractor extractor = new FreeMarkerReverseLinkExtractor();

    @Test
    void actionForwardEndingInFtlMatchingTemplateEmitsReverseLink() {
        Artifact template = template("ftl.template:WEB-INF/templates/customer.ftl",
                "WEB-INF/templates/customer.ftl");
        Artifact action = actionWithForward("struts.action:save", "/save",
                "success", "/WEB-INF/templates/customer.ftl", 5);

        List<Link> links = extractor.extract(List.of(template), List.of(action));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("template.referenced_by");
        assertThat(link.sourceId()).isEqualTo(template.id());
        assertThat(link.targetId()).isEqualTo(action.id());
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.producer()).isEqualTo("freemarker");
        assertThat(link.fields()).containsEntry("forwardPath", "/WEB-INF/templates/customer.ftl");
    }

    @Test
    void evidenceProducerIsFreemarkerNotStrutsXmlPerD11OwnerRule() {
        // D11: reverse link evidence producer is the OWNING (reverse-emitting)
        // plugin id, NOT the source plugin (struts-xml). Same source line as the
        // forward link though.
        Artifact template = template("ftl.template:done.ftl", "templates/done.ftl");
        Artifact action = actionWithForward("struts.action:save", "/save",
                "success", "/templates/done.ftl", 17);

        Link link = extractor.extract(List.of(template), List.of(action)).get(0);

        Evidence ev = link.evidence().get(0);
        assertThat(ev.producer()).isEqualTo("freemarker");
        // D11: sourcePath points at the action's struts XML (the forward declaration), NOT the template path.
        assertThat(ev.sourcePath()).isEqualTo(action.sourceLocation());
        assertThat(ev.lineStart()).isEqualTo(17); // forward's <forward> line
        assertThat(ev.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void actionWithoutForwardsFieldEmitsNoLink() {
        // Defensive: an action artifact missing the "forwards" key (e.g., emitted
        // by a non-struts-xml plugin in the future) must produce no NPE.
        Artifact template = template("ftl.template:done.ftl", "templates/done.ftl");
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("path", "/save");
        fields.put("type", "com.example.Action");
        // No "forwards" key.
        Artifact action = new Artifact("struts.action:noforwards", "struts.action", "root",
                "/save", "/save", "Struts action", "/save",
                "src/main/resources/struts.xml", fields, "struts-xml", "artifacts-1",
                List.of(new Evidence("struts-xml", "src/main/resources/struts.xml",
                        1, 1, "", "action", Confidence.EXACT)));

        List<Link> links = extractor.extract(List.of(template), List.of(action));

        assertThat(links).isEmpty();
    }

    @Test
    void forwardNotEndingInFtlIsSkipped() {
        Artifact template = template("ftl.template:t.ftl", "templates/t.ftl");
        Artifact action = actionWithForward("struts.action:save", "/save",
                "success", "/templates/done.jsp", 5);

        assertThat(extractor.extract(List.of(template), List.of(action))).isEmpty();
    }

    @Test
    void templatePathNotMatchingAnyForwardEmitsNoLink() {
        Artifact template = template("ftl.template:unused.ftl", "templates/unused.ftl");
        Artifact action = actionWithForward("struts.action:save", "/save",
                "success", "/templates/other.ftl", 5);

        assertThat(extractor.extract(List.of(template), List.of(action))).isEmpty();
    }

    @Test
    void actionWithMultipleFtlForwardsToSameTemplateEmitsOneLink() {
        // Deduplication: an action might have multiple <forward> entries pointing
        // to the same template (success + fallback). The reverse link is emitted
        // ONCE per template-to-action pair, not per forward.
        Artifact template = template("ftl.template:result.ftl", "templates/result.ftl");
        Map<String, Object> fwd1 = new LinkedHashMap<>();
        fwd1.put("name", "success");
        fwd1.put("path", "/templates/result.ftl");
        fwd1.put("line", 3);
        Map<String, Object> fwd2 = new LinkedHashMap<>();
        fwd2.put("name", "fallback");
        fwd2.put("path", "/templates/result.ftl");
        fwd2.put("line", 4);
        Artifact action = actionWithForwards("struts.action:save", "/save", List.of(fwd1, fwd2));

        List<Link> links = extractor.extract(List.of(template), List.of(action));

        assertThat(links).hasSize(1);
    }

    @Test
    void emptyInputsReturnEmptyList() {
        assertThat(extractor.extract(List.of(), List.of())).isEmpty();
    }

    private static Artifact template(String id, String location) {
        return new Artifact(id, "ftl.template", "root",
                location.substring(location.lastIndexOf('/') + 1),
                location, "Template " + location, location, location,
                Map.of(), "freemarker", "artifacts-1",
                List.of(new Evidence("freemarker", location, 1, 1, "", "template", Confidence.EXACT)));
    }

    private static Artifact actionWithForward(String id, String path, String fwdName, String fwdPath, int fwdLine) {
        Map<String, Object> forward = new LinkedHashMap<>();
        forward.put("name", fwdName);
        forward.put("path", fwdPath);
        forward.put("line", fwdLine);
        return actionWithForwards(id, path, List.of(forward));
    }

    private static Artifact actionWithForwards(String id, String path, List<Map<String, Object>> forwards) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("path", path);
        fields.put("type", "com.example.Action");
        fields.put("forwards", forwards);
        return new Artifact(id, "struts.action", "root", path, path, "Struts action", path,
                "src/main/resources/struts.xml", fields, "struts-xml", "artifacts-1",
                List.of(new Evidence("struts-xml", "src/main/resources/struts.xml",
                        4, 4, "", "action", Confidence.EXACT)));
    }
}
