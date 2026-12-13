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

class FreeMarkerJsLinkExtractorTest {

    private final FreeMarkerJsLinkExtractor extractor = new FreeMarkerJsLinkExtractor();

    @Test
    void templateScriptRefMatchingJsFileEmitsLoadsJsLink() {
        Artifact template = templateWithScriptRef("ftl.template:page.ftl", "templates/page.ftl",
                "/js/app.js", 12);
        Artifact jsFile = jsFile("js.file:src/main/webapp/js/app.js",
                "src/main/webapp/js/app.js");

        List<Link> links = extractor.extract(List.of(template), List.of(jsFile));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("template.loads_js");
        assertThat(link.sourceId()).isEqualTo(template.id());
        assertThat(link.targetId()).isEqualTo(jsFile.id());
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.producer()).isEqualTo("freemarker");
        assertThat(link.fields()).containsEntry("scriptSrc", "/js/app.js");
    }

    @Test
    void evidenceCarriesTemplateLineProducerFreemarkerPerD11() {
        Artifact template = templateWithScriptRef("ftl.template:page.ftl", "templates/page.ftl",
                "/js/app.js", 17);
        Artifact jsFile = jsFile("js.file:js/app.js", "js/app.js");

        Link link = extractor.extract(List.of(template), List.of(jsFile)).get(0);

        Evidence ev = link.evidence().get(0);
        assertThat(ev.producer()).isEqualTo("freemarker");
        assertThat(ev.sourcePath()).isEqualTo(template.sourceLocation());
        assertThat(ev.lineStart()).isEqualTo(17);
        assertThat(ev.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void externalUrlScriptRefIsSkipped() {
        Artifact template = templateWithScriptRef("ftl.template:page.ftl", "templates/page.ftl",
                "https://cdn.example.com/jquery.min.js", 5);
        Artifact jsFile = jsFile("js.file:jquery.min.js", "static/jquery.min.js");

        assertThat(extractor.extract(List.of(template), List.of(jsFile))).isEmpty();
    }

    @Test
    void protocolRelativeUrlSkipped() {
        Artifact template = templateWithScriptRef("ftl.template:page.ftl", "templates/page.ftl",
                "//cdn.example.com/app.js", 5);
        Artifact jsFile = jsFile("js.file:app.js", "static/app.js");

        assertThat(extractor.extract(List.of(template), List.of(jsFile))).isEmpty();
    }

    @Test
    void templatePathNotMatchingAnyJsFileEmitsNoLink() {
        Artifact template = templateWithScriptRef("ftl.template:page.ftl", "templates/page.ftl",
                "/js/missing.js", 5);
        Artifact otherJs = jsFile("js.file:other.js", "static/other.js");

        assertThat(extractor.extract(List.of(template), List.of(otherJs))).isEmpty();
    }

    @Test
    void templateWithoutScriptRefsFieldEmitsNoLink() {
        Map<String, Object> fields = new LinkedHashMap<>();
        // No "scriptRefs" key.
        Artifact template = new Artifact("ftl.template:bare.ftl", "ftl.template", "root",
                "bare.ftl", "templates/bare.ftl", "Template", "bare.ftl",
                "templates/bare.ftl", fields, "freemarker", "artifacts-1",
                List.of(new Evidence("freemarker", "templates/bare.ftl", 1, 1, "", "t", Confidence.EXACT)));
        Artifact jsFile = jsFile("js.file:app.js", "static/app.js");

        assertThat(extractor.extract(List.of(template), List.of(jsFile))).isEmpty();
    }

    @Test
    void emptyInputsReturnEmptyList() {
        assertThat(extractor.extract(List.of(), List.of())).isEmpty();
    }

    // ---- 057 US1 (A): generic FreeMarker interpolation matching ----

    @Test
    void interpolatedScriptSrcStripsPrefixAndLinksPreservingContract() {
        Artifact template = templateWithScriptRef("ftl.template:page.ftl", "templates/page.ftl",
                "${ctxPath}/js/app.js", 12);
        Artifact jsFile = jsFile("js.file:src/main/webapp/js/app.js", "src/main/webapp/js/app.js");

        List<Link> links = extractor.extract(List.of(template), List.of(jsFile));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        // Unchanged template.loads_js contract — regression guard (FR-003).
        assertThat(link.type()).isEqualTo("template.loads_js");
        assertThat(link.sourceId()).isEqualTo(template.id());
        assertThat(link.targetId()).isEqualTo(jsFile.id());
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.producer()).isEqualTo("freemarker");
        assertThat(link.fields()).containsEntry("scriptSrc", "${ctxPath}/js/app.js");
        assertThat(link.evidence().get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.evidence().get(0).lineStart()).isEqualTo(12);
    }

    @Test
    void multiSegmentInterpolationFullyStripped() {
        Artifact template = templateWithScriptRef("ftl.template:p.ftl", "templates/p.ftl",
                "${ctx}/${module}/js/app.js", 3);
        Artifact jsFile = jsFile("js.file:src/main/webapp/js/app.js", "src/main/webapp/js/app.js");

        // ${ctx}/${module}/js/app.js -> js/app.js, matched by suffix.
        assertThat(extractor.extract(List.of(template), List.of(jsFile))).hasSize(1);
    }

    @Test
    void freemarkerDirectiveAndNumericFormsStripped() {
        Artifact t1 = templateWithScriptRef("ftl.template:a.ftl", "templates/a.ftl",
                "#{base}/js/x.js", 4);
        Artifact js1 = jsFile("js.file:web/js/x.js", "web/js/x.js");

        assertThat(extractor.extract(List.of(t1), List.of(js1))).hasSize(1);
    }

    @Test
    void innerSlashInsideExpressionNotSplit() {
        Artifact t = templateWithScriptRef("ftl.template:b.ftl", "templates/b.ftl",
                "${fn(\"a/b\")}/js/app.js", 7);
        Artifact js = jsFile("js.file:web/js/app.js", "web/js/app.js");

        List<Link> links = extractor.extract(List.of(t), List.of(js));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("js.file:web/js/app.js");
    }

    @Test
    void pathInsideExpressionStripsToEmptyAndEmitsNoLink() {
        Artifact t = templateWithScriptRef("ftl.template:c.ftl", "templates/c.ftl",
                "<@spring.url '/js/x.js'/>", 9);
        Artifact js = jsFile("js.file:web/js/x.js", "web/js/x.js");

        assertThat(extractor.extract(List.of(t), List.of(js))).isEmpty();
    }

    @Test
    void operatorSuppliedInterpolationPrefixStripped() {
        Artifact t = templateWithScriptRef("ftl.template:d.ftl", "templates/d.ftl",
                "@@CTX@@/js/app.js", 2);
        Artifact js = jsFile("js.file:web/js/app.js", "web/js/app.js");

        // Built-ins don't match @@...@@, so no link without the operator pattern.
        assertThat(extractor.extract(List.of(t), List.of(js))).isEmpty();
        // With the operator-supplied prefix pattern, the prefix is stripped and it matches.
        assertThat(extractor.extract(List.of(t), List.of(js), List.of("^@@.*?@@"))).hasSize(1);
    }

    private static Artifact templateWithScriptRef(String id, String location, String scriptSrc, int line) {
        Map<String, Object> scriptRef = new LinkedHashMap<>();
        scriptRef.put("src", scriptSrc);
        scriptRef.put("line", line);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("scriptRefs", List.of(scriptRef));
        return new Artifact(id, "ftl.template", "root",
                location.substring(location.lastIndexOf('/') + 1),
                location, "Template", location, location, fields, "freemarker", "artifacts-1",
                List.of(new Evidence("freemarker", location, 1, 1, "", "template", Confidence.EXACT)));
    }

    private static Artifact jsFile(String id, String location) {
        return new Artifact(id, "js.file", "root",
                location.substring(location.lastIndexOf('/') + 1),
                location, "JS file", location, location, Map.of(), "javascript", "artifacts-1",
                List.of(new Evidence("javascript", location, 1, 1, "", "js", Confidence.EXACT)));
    }
}
