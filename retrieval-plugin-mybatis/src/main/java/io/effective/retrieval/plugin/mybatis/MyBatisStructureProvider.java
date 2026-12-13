package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rich {@link StructureProvider} for {@code mybatis.statement} artifacts
 * (Feature 058): the SQL verb ({@code sqlType}, NOT raw SQL), referenced tables,
 * locking clause, and mapper identity. The full {@code sql} text field is never
 * surfaced. Pure function of {@link Artifact#fields()}.
 */
public final class MyBatisStructureProvider implements StructureProvider {

    @Override
    public String pluginId() {
        return "mybatis";
    }

    @Override
    public Set<String> supportedKinds() {
        return Set.of("mybatis.statement", "mybatis.mapper");
    }

    @Override
    public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
        Map<String, Object> fields = artifact.fields();
        if ("mybatis.mapper".equals(artifact.kind())) {
            return mapperSections(fields, ctx);
        }
        List<StructureSection> sections = new ArrayList<>();

        List<StructureSectionItem> statement = new ArrayList<>();
        addFact(statement, "sqlType", str(fields, "sqlType"));
        addFact(statement, "namespace", str(fields, "namespace"));
        addFact(statement, "statementId", str(fields, "statementId"));
        addFact(statement, "locking", str(fields, "locking"));
        addFact(statement, "includeRefId", str(fields, "includeRefId"));
        addFact(statement, "unsupportedReason", str(fields, "unsupportedReason"));
        if (!statement.isEmpty()) {
            sections.add(StructureSection.of("statement", "Statement", statement));
        }

        List<StructureSectionItem> tables = new ArrayList<>();
        int cap = ctx.maxItemsPerSection();
        for (Object table : list(fields, "tables")) {
            if (tables.size() >= cap) {
                break;
            }
            String name = strOf(table);
            if (name != null) {
                tables.add(StructureSectionItem.of(name, "table", null));
            }
        }
        if (!tables.isEmpty()) {
            sections.add(StructureSection.of("tables", "Tables", tables));
        }

        if (fields.get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> analysis) {
            addAnalysisSections(sections, analysis, cap);
        }
        return sections;
    }

    private static void addAnalysisSections(List<StructureSection> sections, Map<?, ?> analysis, int cap) {
        List<StructureSectionItem> coverage = new ArrayList<>();
        addFact(coverage, "coverage", strOf(analysis.get("coverage")));
        addFact(coverage, "reasonCodes", strOf(analysis.get("reasonCodes")));
        addFact(coverage, "providerType", strOf(analysis.get("providerType")));
        addFact(coverage, "providerMethod", strOf(analysis.get("providerMethod")));
        if (!coverage.isEmpty()) {
            sections.add(StructureSection.of("mybatis.analysis", "MyBatis analysis", coverage));
        }
        if (!(analysis.get("dependencies") instanceof List<?> dependencies) || dependencies.isEmpty()) {
            return;
        }
        List<StructureSectionItem> items = new ArrayList<>();
        for (Object element : dependencies) {
            if (items.size() >= cap) {
                break;
            }
            if (element instanceof Map<?, ?> dependency && dependency.get("targetId") instanceof String id
                    && dependency.get("direction") instanceof String direction
                    && dependency.get("confidence") instanceof String confidence) {
                Map<String, Object> details = new java.util.LinkedHashMap<>();
                dependency.forEach((key, value) -> {
                    if (key instanceof String name && value != null) {
                        details.put(name, value);
                    }
                });
                items.add(new StructureSectionItem(id, direction, strOf(dependency.get("applicability")), null,
                        null, id, Confidence.valueOf(confidence), details));
            }
        }
        var truncation = dependencies.size() > items.size()
                ? new StructureTruncation("mybatis.dependencies", cap, items.size(),
                        dependencies.size() - items.size(), null) : null;
        sections.add(new StructureSection("mybatis.dependencies", "Table dependencies", items, truncation));
    }

    /**
     * Feature 065: whole-mapper structure — a facts section (namespace, statement count, per-verb
     * counts) plus bounded Statements and Tables sections. Pure function of the mapper's fields;
     * never surfaces raw SQL.
     */
    private static List<StructureSection> mapperSections(Map<String, Object> fields, StructureContext ctx) {
        List<StructureSection> sections = new ArrayList<>();
        List<StructureSectionItem> facts = new ArrayList<>();
        addFact(facts, "namespace", str(fields, "namespace"));
        addFact(facts, "statementCount", str(fields, "statementCount"));
        if (fields.get("sqlTypeCounts") instanceof Map<?, ?> verbs) {
            java.util.SortedMap<String, String> sorted = new java.util.TreeMap<>();
            verbs.forEach((key, value) -> sorted.put(String.valueOf(key), String.valueOf(value)));
            sorted.forEach((key, value) -> addFact(facts, key, value));
        }
        if (!facts.isEmpty()) {
            sections.add(StructureSection.of("mapper", "Mapper", facts));
        }
        addListSection(sections, fields, "statements", "Statements", "statement", ctx);
        addListSection(sections, fields, "tables", "Tables", "table", ctx);
        return sections;
    }

    private static void addListSection(List<StructureSection> sections, Map<String, Object> fields,
            String field, String title, String itemKind, StructureContext ctx) {
        List<StructureSectionItem> items = new ArrayList<>();
        int cap = ctx.maxItemsPerSection();
        for (Object element : list(fields, field)) {
            if (items.size() >= cap) {
                break;
            }
            String name = strOf(element);
            if (name != null && !name.isBlank()) {
                items.add(StructureSectionItem.of(name, itemKind, null));
            }
        }
        if (!items.isEmpty()) {
            sections.add(StructureSection.of(field, title, items));
        }
    }

    private static void addFact(List<StructureSectionItem> items, String label, String value) {
        if (value != null && !value.isBlank()) {
            items.add(StructureSectionItem.of(label, "fact", value));
        }
    }

    private static String str(Map<String, Object> fields, String key) {
        return strOf(fields.get(key));
    }

    private static String strOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static List<?> list(Map<String, Object> fields, String key) {
        return fields.get(key) instanceof List<?> list ? list : List.of();
    }
}
