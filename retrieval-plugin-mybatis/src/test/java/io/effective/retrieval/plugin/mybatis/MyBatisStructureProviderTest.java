package io.effective.retrieval.plugin.mybatis;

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

class MyBatisStructureProviderTest {

    private final MyBatisStructureProvider provider = new MyBatisStructureProvider();

    @Test
    void surfacesSqlTypeTablesLockingButNeverRawSql() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sqlType", "SELECT");
        fields.put("statementKind", "SELECT");
        fields.put("namespace", "com.example.OrderMapper");
        fields.put("statementId", "findById");
        fields.put("tables", List.of("customers", "orders"));
        fields.put("locking", "FOR UPDATE");
        fields.put("includeRefId", "baseColumns");
        fields.put("sql", "SELECT * FROM orders o JOIN customers c ON c.id = o.customer_id FOR UPDATE");

        List<StructureSection> sections = provider.sections(
                artifact("mybatis.statement:com.example.OrderMapper.findById", fields),
                new StructureContext(null, 50));

        Map<String, StructureSection> byName = sections.stream()
                .collect(Collectors.toMap(StructureSection::name, s -> s));
        assertThat(byName).containsKeys("statement", "tables");

        Map<String, String> statement = byName.get("statement").items().stream()
                .collect(Collectors.toMap(StructureSectionItem::label, StructureSectionItem::value));
        assertThat(statement).containsEntry("sqlType", "SELECT")
                .containsEntry("namespace", "com.example.OrderMapper")
                .containsEntry("statementId", "findById")
                .containsEntry("locking", "FOR UPDATE")
                .containsEntry("includeRefId", "baseColumns");

        assertThat(byName.get("tables").items()).extracting(StructureSectionItem::label)
                .containsExactly("customers", "orders");
        assertThat(byName.get("tables").items()).allSatisfy(item ->
                assertThat(item.kind()).isEqualTo("table"));

        // The statement section surfaces exactly the safe fact keys — never a raw-SQL key.
        assertThat(byName.get("statement").items()).extracting(StructureSectionItem::label)
                .containsExactlyInAnyOrder("sqlType", "namespace", "statementId", "locking", "includeRefId");
        // No section, label, or value may carry raw SQL text under ANY key.
        for (StructureSection section : sections) {
            assertThat(section.items()).noneMatch(item -> "sql".equals(item.label()));
            assertThat(section.items()).noneMatch(item -> item.value() != null
                    && item.value().toUpperCase(java.util.Locale.ROOT).matches(".*\\bSELECT\\b.*\\bFROM\\b.*"));
        }
    }

    private static Artifact artifact(String id, Map<String, Object> fields) {
        return new Artifact(id, "mybatis.statement", "mod", "findById", id, "summary", "", "OrderMapper.xml",
                fields, "mybatis", "gen-1",
                List.of(new Evidence("mybatis", "OrderMapper.xml", 8, 8, "snip", "statement", Confidence.EXACT)));
    }
}
