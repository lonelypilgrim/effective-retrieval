package io.effective.retrieval.plugin.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SpringProtectsLinkExtractorTest {

    private final SpringProtectsLinkExtractor extractor = new SpringProtectsLinkExtractor();

    @Test
    void rulePatternMatchingActionPathEmitsProtectsLink() {
        Artifact rule = rule("security.rule:admin", "/admin/**", 12);
        Artifact action = action("struts.action:customers", "/admin/customers");

        List<Link> links = extractor.extract(List.of(rule), List.of(action));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("security.protects");
        assertThat(link.sourceId()).isEqualTo(rule.id());
        assertThat(link.targetId()).isEqualTo(action.id());
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.producer()).isEqualTo("spring-security");
        assertThat(link.fields()).containsEntry("rulePattern", "/admin/**")
                .containsEntry("actionPath", "/admin/customers");
    }

    @Test
    void evidenceCarriesRuleLineProducerAndInferredConfidencePerD10D11() {
        Artifact rule = rule("security.rule:admin", "/admin/**", 27);
        Artifact action = action("struts.action:customers", "/admin/customers");

        Link link = extractor.extract(List.of(rule), List.of(action)).get(0);

        assertThat(link.evidence()).hasSize(1);
        Evidence ev = link.evidence().get(0);
        assertThat(ev.producer()).isEqualTo("spring-security");
        assertThat(ev.sourcePath()).isEqualTo(rule.sourceLocation());
        assertThat(ev.lineStart()).isEqualTo(27); // D11: same line as rule's intercept-url
        assertThat(ev.lineEnd()).isEqualTo(27);
        assertThat(ev.confidence()).isEqualTo(Confidence.INFERRED); // D10: BOTH Link AND Evidence
    }

    @Test
    void struts2StyleActionNameWithoutLeadingSlashStillMatches() {
        // Task 1b added Struts 2.x support where action.fields.path = "workspace"
        // (no leading slash). Spring Security rules typically use leading-slash
        // patterns like "/workspace/**". Extractor should normalize both ways.
        Artifact rule = rule("security.rule:ws", "/workspace/**", 5);
        Artifact action = action("struts.action:workspace", "workspace");

        List<Link> links = extractor.extract(List.of(rule), List.of(action));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).fields()).containsEntry("actionPath", "workspace");
    }

    @Test
    void rulePatternMatchingMultipleActionsEmitsOneLinkPerAction() {
        Artifact rule = rule("security.rule:admin", "/admin/*", 5);
        Artifact a1 = action("struts.action:customers", "/admin/customers");
        Artifact a2 = action("struts.action:orders", "/admin/orders");
        Artifact a3 = action("struts.action:public", "/public");

        List<Link> links = extractor.extract(List.of(rule), List.of(a1, a2, a3));

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::targetId)
                .containsExactlyInAnyOrder("struts.action:customers", "struts.action:orders");
    }

    @Test
    void ruleWithNoMatchingActionsEmitsNoLinkSilently() {
        Artifact rule = rule("security.rule:admin", "/api/v2/**", 3);
        Artifact action = action("struts.action:home", "/home");

        List<Link> links = extractor.extract(List.of(rule), List.of(action));

        assertThat(links).isEmpty();
    }

    @Test
    void ruleWithMissingPatternFieldIsSkipped() {
        Map<String, Object> fields = new LinkedHashMap<>();
        // No "pattern" key.
        Artifact rule = ruleWithFields("security.rule:bad", fields, 1);
        Artifact action = action("struts.action:x", "/x");

        List<Link> links = extractor.extract(List.of(rule), List.of(action));

        assertThat(links).isEmpty();
    }

    @Test
    void actionWithMissingPathFieldIsSkipped() {
        Artifact rule = rule("security.rule:admin", "/**", 1);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("type", "com.example.Action");
        Artifact action = new Artifact("struts.action:nopath", "struts.action", "root",
                "x", "x", "summary", "x", "src/x.xml", fields, "struts-xml", "artifacts-1",
                List.of(new Evidence("struts-xml", "src/x.xml", 1, 1, "", "test", Confidence.EXACT)));

        List<Link> links = extractor.extract(List.of(rule), List.of(action));

        assertThat(links).isEmpty();
    }

    @Test
    void emptyInputsReturnEmptyList() {
        assertThat(extractor.extract(List.of(), List.of())).isEmpty();
        assertThat(extractor.extract(List.of(rule("security.rule:r", "/**", 1)), List.of())).isEmpty();
        assertThat(extractor.extract(List.of(), List.of(action("struts.action:a", "/x")))).isEmpty();
    }

    private static Artifact rule(String id, String pattern, int line) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("pattern", pattern);
        return ruleWithFields(id, fields, line);
    }

    private static Artifact ruleWithFields(String id, Map<String, Object> fields, int line) {
        return new Artifact(id, "security.rule", "root", id.substring("security.rule:".length()),
                id, "Security rule", "rule", "src/main/resources/applicationContext-security.xml",
                fields, "spring-security", "artifacts-1",
                List.of(new Evidence("spring-security",
                        "src/main/resources/applicationContext-security.xml",
                        line, line, "", "intercept-url", Confidence.EXACT)));
    }

    private static Artifact action(String id, String path) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("path", path);
        fields.put("type", "com.example.Action");
        return new Artifact(id, "struts.action", "root", path, path,
                "Struts action " + path, path, "src/main/resources/struts.xml", fields,
                "struts-xml", "artifacts-1",
                List.of(new Evidence("struts-xml", "src/main/resources/struts.xml",
                        4, 4, "", "action", Confidence.EXACT)));
    }
}
