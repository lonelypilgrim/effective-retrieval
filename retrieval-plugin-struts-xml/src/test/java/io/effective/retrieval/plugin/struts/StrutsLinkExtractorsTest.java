package io.effective.retrieval.plugin.struts;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StrutsLinkExtractorsTest {

    private final BeanBacksActionLinkExtractor beanLinkExtractor = new BeanBacksActionLinkExtractor();
    private final StrutsTemplateLinkExtractor templateLinkExtractor = new StrutsTemplateLinkExtractor();

    @Test
    void actionTypeMatchingSpringBeanClassEmitsExactBeanBacksActionLink() {
        Artifact action = action("/customers", "com.example.CustomerAction", List.of());
        Artifact bean = bean("spring.bean:customerAction", "com.example.CustomerAction");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = beanLinkExtractor.extract(List.of(action), List.of(bean), sink::add);

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("bean.backs_action");
        assertThat(link.sourceId()).isEqualTo(action.id());
        assertThat(link.targetId()).isEqualTo(bean.id());
        // Feature 060: class-FQN exact match = EXACT confidence (was INFERRED pre-060).
        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(link.producer()).isEqualTo("struts-xml");
        assertThat(sink).isEmpty();
    }

    @Test
    void actionTypeNotMatchingAnyBeanEmitsUnresolvedDiagnostic() {
        Artifact action = action("/x", "com.example.PojoAction", List.of());
        Artifact bean = bean("spring.bean:other", "com.example.OtherBean");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = beanLinkExtractor.extract(List.of(action), List.of(bean), sink::add);

        assertThat(links).isEmpty();
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("bean.backs_action_unresolved");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("struts-xml");
        assertThat(d.affectedArtifactIds()).containsExactly(action.id());
        assertThat(d.details()).containsEntry("type", "com.example.PojoAction");
    }

    @Test
    void actionTypeMatchingMultipleBeansEmitsOneLinkAndAmbiguousDiagnostic() {
        Artifact action = action("/x", "com.example.SharedAction", List.of());
        Artifact beanA = bean("spring.bean:a", "com.example.SharedAction");
        Artifact beanB = bean("spring.bean:b", "com.example.SharedAction");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = beanLinkExtractor.extract(List.of(action), List.of(beanA, beanB), sink::add);

        // Feature 060 F16: emit AT MOST ONE link per action; pick lexicographically
        // smallest bean id; surface a bean.backs_action_ambiguous WARN diagnostic.
        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:a");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("bean.backs_action_ambiguous");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.details()).containsEntry("pickedBeanId", "spring.bean:a");
    }

    @Test
    void actionNameMatchingBeanIdEmitsInferredFallbackLink() {
        // Feature 060: when class-FQN fails AND action.name == bean.id, emit
        // an INFERRED-confidence link. bean.backs_action_unresolved MUST NOT fire.
        Artifact action = actionWithName("/login", "com.example.NonexistentClass", "loginAction", List.of());
        Artifact bean = bean("spring.bean:loginAction", "com.example.DifferentClass");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = beanLinkExtractor.extract(List.of(action), List.of(bean), sink::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).type()).isEqualTo("bean.backs_action");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:loginAction");
        // Diagnostic-ordering guard: unresolved MUST NOT fire when tier 2 succeeds.
        assertThat(sink).extracting(Diagnostic::code).doesNotContain("bean.backs_action_unresolved");
    }

    @Test
    void forwardPathEndingInFtlMatchingTemplateEmitsRendersTemplateLink() {
        Map<String, Object> forward = new LinkedHashMap<>();
        forward.put("name", "success");
        forward.put("path", "/templates/customer.ftl");
        forward.put("line", 5);
        Artifact action = action("/save", "com.example.SaveAction", List.of(forward));
        Artifact template = template("ftl.template:webapp/WEB-INF/templates/customer.ftl",
                "webapp/WEB-INF/templates/customer.ftl");

        List<Link> links = templateLinkExtractor.extract(List.of(action), List.of(template));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("renders_template");
        assertThat(link.sourceId()).isEqualTo(action.id());
        assertThat(link.targetId()).isEqualTo(template.id());
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.fields()).containsEntry("forwardPath", "/templates/customer.ftl");
    }

    @Test
    void forwardPathNotEndingInFtlDoesNotEmitLink() {
        Map<String, Object> forward = new LinkedHashMap<>();
        forward.put("name", "success");
        forward.put("path", "/templates/customer.jsp");
        forward.put("line", 5);
        Artifact action = action("/save", "com.example.SaveAction", List.of(forward));
        Artifact template = template("ftl.template:webapp/customer.ftl", "webapp/customer.ftl");

        List<Link> links = templateLinkExtractor.extract(List.of(action), List.of(template));

        assertThat(links).isEmpty();
    }

    @Test
    void forwardWithFtlButNoMatchingTemplateEmitsZeroLinksAndZeroDiagnostics() {
        Map<String, Object> forward = new LinkedHashMap<>();
        forward.put("name", "success");
        forward.put("path", "/templates/missing.ftl");
        forward.put("line", 5);
        Artifact action = action("/save", "com.example.SaveAction", List.of(forward));

        List<Link> links = templateLinkExtractor.extract(List.of(action), List.of());

        // Graceful degradation when 042 is inactive: zero links, no diagnostic.
        assertThat(links).isEmpty();
    }

    @Test
    void emptyTemplateListReturnsEmptyLinksWithoutIteratingActions() {
        Artifact action = action("/save", "com.example.SaveAction", List.of());

        List<Link> links = templateLinkExtractor.extract(List.of(action), List.of());

        assertThat(links).isEmpty();
    }

    @Test
    void multipleForwardsToSameTemplateProduceOnlyOneLink() {
        Map<String, Object> forwardA = new LinkedHashMap<>();
        forwardA.put("name", "ok"); forwardA.put("path", "/t/dup.ftl"); forwardA.put("line", 5);
        Map<String, Object> forwardB = new LinkedHashMap<>();
        forwardB.put("name", "bad"); forwardB.put("path", "/t/dup.ftl"); forwardB.put("line", 6);
        Artifact action = action("/x", "com.example.X", List.of(forwardA, forwardB));
        Artifact template = template("ftl.template:webapp/t/dup.ftl", "webapp/t/dup.ftl");

        List<Link> links = templateLinkExtractor.extract(List.of(action), List.of(template));

        assertThat(links).hasSize(1);
    }

    @Test
    void beanLinkUsesActionEvidenceLineAndPath() {
        Artifact action = action("/x", "com.example.X", List.of());
        Artifact bean = bean("spring.bean:x", "com.example.X");
        List<Diagnostic> sink = new ArrayList<>();

        Link link = beanLinkExtractor.extract(List.of(action), List.of(bean), sink::add).get(0);

        assertThat(link.evidence()).hasSize(1);
        assertThat(link.evidence().get(0).producer()).isEqualTo("struts-xml");
        assertThat(link.evidence().get(0).sourcePath()).isEqualTo("WEB-INF/struts.xml");
        assertThat(link.evidence().get(0).lineStart()).isEqualTo(7);
    }

    @Test
    void zeroActionsZeroBeansEmitsZeroLinksZeroDiagnostics() {
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = beanLinkExtractor.extract(List.of(), List.of(), sink::add);

        assertThat(links).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void zeroActionsWithBeansEmitsZeroLinksZeroDiagnostics() {
        Artifact bean = bean("spring.bean:x", "com.example.X");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = beanLinkExtractor.extract(List.of(), List.of(bean), sink::add);

        assertThat(links).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void beanWithoutClassNameFieldIsIgnored() {
        Artifact action = action("/x", "com.example.X", List.of());
        // Bean has no "className" field — should not match anything in tier 1.
        // Tier 2 (action.name == bean.id) also misses because the bean id "y" does
        // not match the action's name (which is unset on this fixture).
        Map<String, Object> fields = new LinkedHashMap<>();
        Artifact bean = new Artifact("spring.bean:y", "spring.bean", "module", "y", "y", "summary", "y",
                "src/x.xml", fields, "spring-beans", "artifacts-1",
                List.of(new Evidence("spring-beans", "src/x.xml", 1, 1, "", "test", Confidence.EXACT)));
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = beanLinkExtractor.extract(List.of(action), List.of(bean), sink::add);

        assertThat(links).isEmpty();
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("bean.backs_action_unresolved");
    }

    @Test
    void struts2ActionShapeFlowsThroughTemplateLinkExtractor() {
        // Task 1b regression: Struts 2.x artifacts carry `name` in the existing
        // `path` field (schema compatibility). The template link extractor's
        // `endsWith` matching must still resolve `.ftl` forward paths even when
        // the action's `path` field has no leading slash (Struts 2.x convention).
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", "success");
        result.put("type", "freemarker");
        result.put("path", "/WEB-INF/ftl/workspace.ftl");
        result.put("line", 7);
        // Struts 2.x action: `path` slot contains the action name ("workspace",
        // not "/workspace"); forwards came from a <result> text content.
        Artifact action = action("workspace", "workspaceAction", List.of(result));
        Artifact template = template("ftl.template:WEB-INF/ftl/workspace.ftl",
                "WEB-INF/ftl/workspace.ftl");

        List<Link> links = templateLinkExtractor.extract(List.of(action), List.of(template));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("renders_template");
        assertThat(link.sourceId()).isEqualTo(action.id());
        assertThat(link.targetId()).isEqualTo(template.id());
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.fields()).containsEntry("forwardPath", "/WEB-INF/ftl/workspace.ftl");
    }

    private static Artifact action(String path, String type, List<Map<String, Object>> forwards) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("path", path);
        fields.put("type", type);
        fields.put("forwards", forwards);
        return new Artifact("struts.action:WEB-INF/struts.xml:7", "struts.action", "root",
                path, path + ":" + type, "Struts action " + path, path + " type=" + type,
                "WEB-INF/struts.xml", fields, "struts-xml", "artifacts-1",
                List.of(new Evidence("struts-xml", "WEB-INF/struts.xml", 7, 7, "", "test", Confidence.EXACT)));
    }

    private static Artifact bean(String id, String className) {
        Map<String, Object> fields = new LinkedHashMap<>();
        // Feature 060 C3: spring-beans plugin persists the class FQN under
        // "className" (NOT "class" — that was the pre-060 bug fingerprint).
        fields.put("className", className);
        return new Artifact(id, "spring.bean", "module", id.substring("spring.bean:".length()),
                className, "Spring bean " + className, className, "src/main/resources/applicationContext.xml",
                fields, "spring-beans", "artifacts-1",
                List.of(new Evidence("spring-beans", "src/main/resources/applicationContext.xml",
                        1, 1, "", "test", Confidence.EXACT)));
    }

    private static Artifact actionWithName(String path, String type, String name, List<Map<String, Object>> forwards) {
        // Helper that adds the action.name field (Struts 1.x convention) for tier-2 fallback testing.
        Artifact base = action(path, type, forwards);
        Map<String, Object> fields = new LinkedHashMap<>(base.fields());
        fields.put("name", name);
        return new Artifact(base.id(), base.kind(), base.module(), base.name(), base.qualifiedName(),
                base.summary(), base.searchableText(), base.sourceLocation(), fields, base.producer(),
                base.generationId(), base.evidence());
    }

    private static Artifact template(String id, String location) {
        return new Artifact(id, "ftl.template", "root",
                location.substring(location.lastIndexOf('/') + 1),
                location, "Template " + location, location, location,
                Map.of(), "freemarker", "artifacts-1",
                List.of(new Evidence("freemarker", location, 1, 1, "", "test", Confidence.EXACT)));
    }
}
