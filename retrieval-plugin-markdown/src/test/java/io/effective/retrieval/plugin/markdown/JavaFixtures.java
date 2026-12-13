package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Synthetic non-markdown artifacts (java.class/java.method/db.table) + doc.* artifacts for the markdown
 * link tests, so the resolver/supersession tests run with NO dependency on the real java-source/
 * sql-schema plugins (they build their own snapshots).
 */
final class JavaFixtures {

    private JavaFixtures() {
    }

    static Artifact javaClass(String fqn) {
        return new Artifact("java.class:" + fqn, "java.class", "root", simple(fqn), fqn,
                "Java class " + fqn, "s", "src/main/java/" + fqn.replace('.', '/') + ".java",
                Map.of(), "java-source", "g",
                List.of(new Evidence("java-source", "src/main/java/" + fqn.replace('.', '/') + ".java",
                        1, 1, "", "r", Confidence.EXACT)));
    }

    static Artifact javaMethod(String fqcn, String name, List<String> paramTypes) {
        String qn = fqcn + "#" + name + "(" + String.join(",", paramTypes) + ")";
        return new Artifact("java.method:" + qn, "java.method", "root", name, qn,
                "Java method " + qn, "s", "src/main/java/" + fqcn.replace('.', '/') + ".java",
                Map.of(), "java-source", "g",
                List.of(new Evidence("java-source", "src/main/java/" + fqcn.replace('.', '/') + ".java",
                        2, 2, "", "r", Confidence.EXACT)));
    }

    static Artifact dbTable(String name) {
        return new Artifact("db.table:" + name.toUpperCase(), "db.table", "root", name, name,
                "Database table " + name, "s", "src/main/resources/db/schema.sql",
                Map.of(), "sql-schema", "g",
                List.of(new Evidence("sql-schema", "src/main/resources/db/schema.sql", 1, 1, "", "r",
                        Confidence.EXACT)));
    }

    /** A doc.section carrying the supplied codeRefs (the field the reference resolver reads). */
    static Artifact docSection(String id, List<String> codeRefs) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("codeRefs", codeRefs);
        return new Artifact(id, "doc.section", "root", "h", id.substring("doc.section:".length()),
                "Doc section", "s", relpathOf(id, "doc.section:"), fields, "markdown", "g",
                List.of(new Evidence("markdown", relpathOf(id, "doc.section:"), 1, 1, "", "r",
                        Confidence.EXACT)));
    }

    static Artifact docFile(String id) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("supersededBy", "");
        return new Artifact(id, "doc.file", "root", "f", id.substring("doc.file:".length()),
                "Doc file", "s", id.substring("doc.file:".length()), fields, "markdown", "g",
                List.of(new Evidence("markdown", id.substring("doc.file:".length()), 1, 1, "", "r",
                        Confidence.EXACT)));
    }

    static Artifact docFileSuperseded(String id, String supersededById) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("supersededBy", supersededById);
        return new Artifact(id, "doc.file", "root", "f", id.substring("doc.file:".length()),
                "Doc file", "s", id.substring("doc.file:".length()), fields, "markdown", "g",
                List.of(new Evidence("markdown", id.substring("doc.file:".length()), 1, 1, "", "r",
                        Confidence.EXACT)));
    }

    private static String relpathOf(String id, String prefix) {
        String rest = id.substring(prefix.length());
        int hash = rest.lastIndexOf('#');
        return hash >= 0 ? rest.substring(0, hash) : rest;
    }

    private static String simple(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot >= 0 ? fqn.substring(dot + 1) : fqn;
    }
}
