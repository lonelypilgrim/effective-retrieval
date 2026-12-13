package io.effective.retrieval.plugin.js;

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

class JavaScriptStructureProviderTest {

    private final JavaScriptStructureProvider provider = new JavaScriptStructureProvider();

    @Test
    void surfacesCountsAndRepresentativeItems() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("language", "javascript");
        fields.put("sizeBytes", 1234);
        fields.put("functions", List.of(
                Map.of("name", "foo", "line", 1, "kind", "declaration"),
                Map.of("name", "bar", "line", 2, "kind", "arrow")));
        fields.put("classes", List.of(Map.of("name", "Baz", "line", 5)));
        fields.put("moduleImports", List.of(Map.of("specifier", "./util", "line", 1, "syntax", "es6")));
        fields.put("ajaxUrls", List.of(Map.of("url", "/api/orders", "line", 9)));
        fields.put("jquerySelectors", List.of(Map.of("selector", "#submit", "line", 3)));
        fields.put("dataKeys", List.of(Map.of("key", "userId", "line", 4)));

        List<StructureSection> sections = provider.sections(
                artifact("js.file:src/app.js", fields), new StructureContext(null, 50));

        Map<String, StructureSection> byName = sections.stream()
                .collect(Collectors.toMap(StructureSection::name, s -> s));
        assertThat(byName).containsKeys("file", "functions", "classes", "moduleImports", "ajaxUrls",
                "jquerySelectors", "dataKeys");

        Map<String, String> file = byName.get("file").items().stream()
                .collect(Collectors.toMap(StructureSectionItem::label, StructureSectionItem::value));
        assertThat(file).containsEntry("language", "javascript").containsEntry("sizeBytes", "1234")
                .containsEntry("functionsCount", "2").containsEntry("classesCount", "1")
                .containsEntry("ajaxUrlsCount", "1");

        StructureSectionItem foo = byName.get("functions").items().get(0);
        assertThat(foo.label()).isEqualTo("foo");
        assertThat(foo.kind()).isEqualTo("function");
        assertThat(foo.value()).isEqualTo("declaration");
        assertThat(foo.line()).isEqualTo(1);

        StructureSectionItem moduleImport = byName.get("moduleImports").items().get(0);
        assertThat(moduleImport.label()).isEqualTo("./util");
        assertThat(moduleImport.value()).isEqualTo("es6");

        assertThat(byName.get("ajaxUrls").items().get(0).label()).isEqualTo("/api/orders");
        assertThat(byName.get("ajaxUrls").items().get(0).line()).isEqualTo(9);
    }

    private static Artifact artifact(String id, Map<String, Object> fields) {
        return new Artifact(id, "js.file", "mod", "app.js", id, "summary", "", "src/app.js", fields,
                "javascript", "gen-1",
                List.of(new Evidence("javascript", "src/app.js", 1, 1, "snip", "file", Confidence.EXACT)));
    }
}
