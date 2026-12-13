package io.effective.retrieval.plugin.js;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JavaScriptEndpointLinkExtractorTest {

    private final JavaScriptEndpointLinkExtractor extractor = new JavaScriptEndpointLinkExtractor();

    @Test
    void ajaxUrlMatchingStrutsActionEmitsInferredLinkWithEvidence() {
        Artifact js = jsFile("web/js/api.js", List.of(ajax("/EditProduct", 5)));
        Artifact action = strutsAction("struts.action:/EditProduct", "/EditProduct");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(js), List.of(js, action), null, sink::add);

        assertThat(links).hasSize(1);
        Link l = links.get(0);
        assertThat(l.type()).isEqualTo("js.calls_endpoint");
        assertThat(l.sourceId()).isEqualTo("js.file:web/js/api.js");
        assertThat(l.targetId()).isEqualTo("struts.action:/EditProduct");
        assertThat(l.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(l.producer()).isEqualTo("javascript");
        assertThat(l.fields()).containsEntry("url", "/EditProduct").containsEntry("endpointPath", "/EditProduct");
        Evidence ev = l.evidence().get(0);
        assertThat(ev.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(ev.producer()).isEqualTo("javascript");
        assertThat(ev.sourcePath()).isEqualTo("web/js/api.js");
        assertThat(ev.lineStart()).isEqualTo(5);
        assertThat(sink).isEmpty();
    }

    @Test
    void contextPathPrefixedUrlMatchesViaSegmentSuffix() {
        Artifact js = jsFile("web/js/api.js", List.of(ajax("/myapp/EditProduct", 3)));
        Artifact action = strutsAction("struts.action:/EditProduct", "/EditProduct");

        List<Link> links = extractor.extract(List.of(js), List.of(js, action), null, d -> {});

        assertThat(links).extracting(Link::targetId).containsExactly("struts.action:/EditProduct");
    }

    @Test
    void queryAndFragmentDroppedBeforeMatching() {
        Artifact js = jsFile("web/js/api.js", List.of(ajax("/api/users?active=1#top", 1)));
        Artifact action = strutsAction("struts.action:/api/users", "/api/users");

        assertThat(extractor.extract(List.of(js), List.of(js, action), null, d -> {})).hasSize(1);
    }

    @Test
    void shortEndpointPathDoesNotEndsWithMatchUnrelatedUrl() {
        Artifact js = jsFile("web/js/a.js", List.of(ajax("/notx", 1)));
        Artifact action = strutsAction("struts.action:/x", "/x");

        assertThat(extractor.extract(List.of(js), List.of(js, action), null, d -> {})).isEmpty();
    }

    @Test
    void struts2SlashlessNameMatchesAtBoundary() {
        Artifact js = jsFile("web/js/a.js", List.of(ajax("/EditProduct", 2)));
        Artifact action = strutsAction("struts.action:EditProduct", "EditProduct"); // no leading slash

        assertThat(extractor.extract(List.of(js), List.of(js, action), null, d -> {})).hasSize(1);
    }

    @Test
    void oneUrlMatchingMultipleEndpointsLinksEach() {
        Artifact js = jsFile("web/js/a.js", List.of(ajax("/EditProduct", 4)));
        Artifact a1 = strutsAction("struts.action:mod1:/EditProduct", "/EditProduct");
        Artifact a2 = strutsAction("struts.action:mod2:/EditProduct", "/EditProduct");

        List<Link> links = extractor.extract(List.of(js), List.of(js, a1, a2), null, d -> {});

        assertThat(links).extracting(Link::targetId)
                .containsExactlyInAnyOrder("struts.action:mod1:/EditProduct", "struts.action:mod2:/EditProduct");
    }

    @Test
    void emptyPathAndNonStringPathFieldSkipped() {
        Artifact js = jsFile("web/js/a.js", List.of(ajax("/", 1), ajax("/Real", 2)));
        Artifact slash = strutsAction("struts.action:slash", "/");
        Artifact nonString = endpoint("struts.action:bad", "struts.action", "path", 123);
        Artifact real = strutsAction("struts.action:/Real", "/Real");

        List<Link> links = extractor.extract(List.of(js), List.of(js, slash, nonString, real), null, d -> {});

        assertThat(links).extracting(Link::targetId).containsExactly("struts.action:/Real");
    }

    @Test
    void operatorEndpointKindsOverrideRoutesMatching() {
        Artifact js = jsFile("web/js/a.js", List.of(ajax("/svc/foo", 1)));
        Artifact ep = endpoint("custom.endpoint:foo", "custom.endpoint", "url", "/svc/foo");
        ProjectProfile profile = profile(Map.of("javascript",
                Map.of("endpointKinds", Map.of("custom.endpoint", "url"))));

        List<Link> links = extractor.extract(List.of(js), List.of(js, ep), profile, d -> {});

        assertThat(links).extracting(Link::targetId).containsExactly("custom.endpoint:foo");
    }

    @Test
    void malformedEndpointKindsEmitsDiagnosticAndUsesDefault() {
        Artifact js = jsFile("web/js/a.js", List.of(ajax("/EditProduct", 1)));
        Artifact action = strutsAction("struts.action:/EditProduct", "/EditProduct");
        ProjectProfile profile = profile(Map.of("javascript", Map.of("endpointKinds", "not-a-map")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(js), List.of(js, action), profile, sink::add);

        assertThat(links).hasSize(1); // default {struts.action: path} kicks in
        assertThat(sink).extracting(Diagnostic::code).contains("javascript.malformed_settings");
    }

    @Test
    void contextPathPrefixStrippedFromMatchedUrlDetail() {
        Artifact js = jsFile("web/js/a.js", List.of(ajax("/myapp/EditProduct", 1)));
        Artifact action = strutsAction("struts.action:/EditProduct", "/EditProduct");
        ProjectProfile profile = profile(Map.of("javascript",
                Map.of("contextPathPrefixes", List.of("/myapp"))));

        List<Link> links = extractor.extract(List.of(js), List.of(js, action), profile, d -> {});

        assertThat(links).hasSize(1);
        assertThat(links.get(0).fields()).containsEntry("url", "/EditProduct"); // prefix stripped
    }

    @Test
    void whenMultipleAjaxUrlsMatchSameEndpointFirstLineIsEvidence() {
        Artifact js = jsFile("web/js/a.js", List.of(ajax("/EditProduct", 9), ajax("/EditProduct", 3)));
        Artifact action = strutsAction("struts.action:/EditProduct", "/EditProduct");

        List<Link> links = extractor.extract(List.of(js), List.of(js, action), null, d -> {});

        assertThat(links).hasSize(1); // one link per (js, endpoint)
        assertThat(links.get(0).evidence().get(0).lineStart()).isEqualTo(3); // lowest matching line
    }

    @Test
    void jsFileWithoutAjaxUrlsEmitsNoLink() {
        Artifact js = artifact("js.file:web/js/empty.js", "js.file", "web/js/empty.js",
                new LinkedHashMap<>(), "javascript"); // no ajaxUrls field
        Artifact action = strutsAction("struts.action:/x", "/x");

        assertThat(extractor.extract(List.of(js), List.of(js, action), null, d -> {})).isEmpty();
    }

    @Test
    void noEndpointArtifactsPresentEmitsNoLink() {
        Artifact js = jsFile("web/js/a.js", List.of(ajax("/EditProduct", 1)));

        assertThat(extractor.extract(List.of(js), List.of(js), null, d -> {})).isEmpty();
    }

    @Test
    void contextPathPrefixThatDoesNotMatchLeavesUrlUnchanged() {
        Artifact js = jsFile("web/js/a.js", List.of(ajax("/EditProduct", 1)));
        Artifact action = strutsAction("struts.action:/EditProduct", "/EditProduct");
        ProjectProfile profile = profile(Map.of("javascript",
                Map.of("contextPathPrefixes", List.of("/other"))));

        List<Link> links = extractor.extract(List.of(js), List.of(js, action), profile, d -> {});

        assertThat(links).hasSize(1);
        assertThat(links.get(0).fields()).containsEntry("url", "/EditProduct"); // unchanged
    }

    @Test
    void malformedContextPathPrefixesEmitsDiagnosticAndUsesDefaultEmpty() {
        Artifact js = jsFile("web/js/a.js", List.of(ajax("/EditProduct", 1)));
        Artifact action = strutsAction("struts.action:/EditProduct", "/EditProduct");
        ProjectProfile profile = profile(Map.of("javascript",
                Map.of("contextPathPrefixes", "not-a-list")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(js), List.of(js, action), profile, sink::add);

        assertThat(links).hasSize(1); // matching still works with empty prefixes
        assertThat(sink).extracting(Diagnostic::code).contains("javascript.malformed_settings");
    }

    // ---- helpers ----

    private static Artifact jsFile(String loc, List<Map<String, Object>> ajaxUrls) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("ajaxUrls", ajaxUrls);
        return artifact("js.file:" + loc, "js.file", loc, fields, "javascript");
    }

    private static Artifact strutsAction(String id, String path) {
        return endpoint(id, "struts.action", "path", path);
    }

    private static Artifact endpoint(String id, String kind, String field, Object value) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(field, value);
        return artifact(id, kind, "WEB-INF/struts.xml", fields, "struts-xml");
    }

    private static Artifact artifact(String id, String kind, String loc,
                                     Map<String, Object> fields, String producer) {
        String name = loc.contains("/") ? loc.substring(loc.lastIndexOf('/') + 1) : loc;
        return new Artifact(id, kind, "root", name, loc, "s", loc, loc, fields, producer, "artifacts-1",
                List.of(new Evidence(producer, loc, 1, 1, "", "e", Confidence.EXACT)));
    }

    private static Map<String, Object> ajax(String url, int line) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("url", url);
        m.put("line", line);
        return m;
    }

    private static ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }
}
