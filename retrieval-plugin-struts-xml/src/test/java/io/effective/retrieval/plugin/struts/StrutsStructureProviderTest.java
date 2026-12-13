package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StrutsStructureProviderTest {

    private final StrutsStructureProvider provider = new StrutsStructureProvider();

    @Test
    void surfacesActionFactsAndForwardsAsRoutes() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("path", "/order");
        fields.put("type", "com.example.OrderAction");
        fields.put("method", "execute");
        fields.put("input", "/order-form.jsp");
        fields.put("scope", "request");
        fields.put("name", "orderForm");
        fields.put("forwards", List.of(
                Map.of("name", "success", "path", "/ok.jsp", "line", 10),
                Map.of("path", "/err.jsp", "line", 12)));

        List<StructureSection> sections = provider.sections(
                artifact("struts.action:/order", fields), new StructureContext(null, 50));

        Map<String, StructureSection> byName = sections.stream()
                .collect(Collectors.toMap(StructureSection::name, s -> s));
        assertThat(byName).containsKeys("action", "forwards");

        Map<String, String> action = byName.get("action").items().stream()
                .collect(Collectors.toMap(StructureSectionItem::label, StructureSectionItem::value));
        assertThat(action).containsEntry("path", "/order").containsEntry("type", "com.example.OrderAction")
                .containsEntry("method", "execute").containsEntry("input", "/order-form.jsp")
                .containsEntry("scope", "request").containsEntry("name", "orderForm");

        List<StructureSectionItem> forwards = byName.get("forwards").items();
        assertThat(forwards).hasSize(2);
        assertThat(forwards.get(0).label()).isEqualTo("success");
        assertThat(forwards.get(0).kind()).isEqualTo("route");
        assertThat(forwards.get(0).value()).isEqualTo("/ok.jsp");
        assertThat(forwards.get(0).line()).isEqualTo(10);
        // forward with no name falls back to its path as the label
        assertThat(forwards.get(1).label()).isEqualTo("/err.jsp");
        assertThat(forwards.get(1).line()).isEqualTo(12);
    }

    private static Artifact artifact(String id, Map<String, Object> fields) {
        return new Artifact(id, "struts.action", "mod", "/order", id, "summary", "", "struts-config.xml", fields,
                "struts-xml", "gen-1",
                List.of(new Evidence("struts-xml", "struts-config.xml", 5, 5, "snip", "action", Confidence.EXACT)));
    }
}
