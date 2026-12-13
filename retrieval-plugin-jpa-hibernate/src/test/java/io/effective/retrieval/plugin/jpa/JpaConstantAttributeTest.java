package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 517 plan Tests #6: JPA string attributes written as constants fold to the value a literal would
 * give (FR-006), each in its own declaring type's scope; an unfoldable value never publishes a guess. A
 * table or entity name falls back exactly as today, {@code INFERRED}, with a reason that says why; schema,
 * catalog, column name and {@code mappedBy} are omitted. Every refusal is a {@code jpa.attribute_unresolved}
 * diagnostic naming the operand (FR-005).
 */
class JpaConstantAttributeTest {

    @TempDir
    Path project;

    private ExtractionContext lastContext;

    private void write(String relativePath, String content) throws IOException {
        Path file = project.resolve("src/main/java").resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private Map<String, Artifact> extract() {
        lastContext = new ExtractionContext(JpaFixtureProject.profile(project), query -> null);
        lastContext.setFrameworkSelectionStore(FrameworkSelectionStore.empty());
        Map<String, Artifact> byId = new java.util.TreeMap<>();
        new JpaHibernateRetrievalPlugin().artifactExtractors().getFirst().extract(project, lastContext)
                .forEach(artifact -> byId.put(artifact.id(), artifact));
        return byId;
    }

    private Artifact entity(String fqn) {
        Artifact entity = extract().get("jpa.entity:" + fqn);
        assertThat(entity).as(fqn).isNotNull();
        return entity;
    }

    private List<Diagnostic> unresolved() {
        return lastContext.diagnostics().stream()
                .filter(d -> d.code().equals(JpaExtractionDiagnosticCodes.ATTRIBUTE_UNRESOLVED)).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Artifact artifact, String field) {
        return (List<Map<String, Object>>) artifact.fields().get(field);
    }

    @Test
    void aCrossFileTableConstantFoldsExactlyAndTheTableIdFollowsIt() throws IOException {
        write("org/acme/JPAUser.java", """
                package org.acme;
                import jakarta.persistence.Entity; import jakarta.persistence.Table;
                @Entity
                @Table(name = JPAUser.TABLE)
                public class JPAUser { public static final String TABLE = "SyncopeUser"; }
                """);
        write("org/acme/JPARole.java", """
                package org.acme;
                import jakarta.persistence.Entity; import jakarta.persistence.Table;
                @Entity @Table(name = JPAUser.TABLE + "Role") public class JPARole {}
                """);
        write("org/acme/Literal.java", """
                package org.acme;
                import jakarta.persistence.Entity; import jakarta.persistence.Table;
                @Entity @Table(name = "SyncopeUser") public class Literal {}
                """);
        Map<String, Artifact> artifacts = extract();
        Artifact user = artifacts.get("jpa.entity:org.acme.JPAUser");
        Artifact literal = artifacts.get("jpa.entity:org.acme.Literal");
        assertThat(user.fields()).containsEntry("table", "SyncopeUser").containsEntry("tableConfidence", "EXACT")
                .containsEntry("tableReason", literal.fields().get("tableReason"))
                .containsEntry("tableId", literal.fields().get("tableId"));
        assertThat(artifacts).containsKey((String) user.fields().get("tableId"));
        Artifact role = artifacts.get("jpa.entity:org.acme.JPARole");
        assertThat(role.fields()).containsEntry("table", "SyncopeUserRole").containsEntry("tableConfidence", "EXACT");
        assertThat(unresolved()).isEmpty();
        assertThat(lastContext.projectInputDependenceRecorded()).as("JPARole folds from JPAUser.java").isTrue();
    }

    /**
     * A class-level value reads the file's scope (static import, qualified names) and a member-level value the
     * class body, where {@code CODE} is inherited through {@code Base}; javac rejects an inherited simple name
     * in a class-level annotation, so the fixture qualifies {@code Names.SCHEMA} there.
     */
    @Test
    void sameFileStaticImportAndInheritedConstantsFold() throws IOException {
        write("org/acme/Names.java", """
                package org.acme;
                public interface Names { String SCHEMA = "core"; String ORDERS = "orders"; String CODE = "code"; }
                """);
        write("org/acme/Base.java", """
                package org.acme;
                public abstract class Base implements Names {}
                """);
        write("org/acme/Order.java", """
                package org.acme;
                import static org.acme.Names.ORDERS;
                import jakarta.persistence.*;
                @Entity(name = Order.NAME)
                @Table(name = ORDERS, schema = Names.SCHEMA, catalog = "c" + "at")
                public class Order extends Base {
                    static final String NAME = "PurchaseOrder";
                    @Id @Column(name = CODE) String code;
                    @OneToMany(mappedBy = Order.OWNER) java.util.List<Line> lines;
                    static final String OWNER = "order";
                }
                """);
        Artifact order = entity("org.acme.Order");
        assertThat(order.fields()).containsEntry("entityName", "PurchaseOrder").containsEntry("table", "orders")
                .containsEntry("schema", "core").containsEntry("catalog", "cat")
                .containsEntry("tableConfidence", "EXACT");
        assertThat(list(order, "columns")).singleElement().satisfies(c -> assertThat(c).containsEntry("columnName", "code"));
        assertThat(list(order, "relationships")).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("mappedBy", "order"));
        assertThat(unresolved()).isEmpty();
    }

    /**
     * Plan D9 at the JPA consumer, in SC-002's real shape: {@code @Table} on the entity is read outside its body,
     * so a qualified constant folds under a JDK supertype, written imported or package-qualified, while the
     * entity's own simple name is not in scope there (javac rejects it). A library supertype is different:
     * the constant's declared type {@code String} is read in the entity's body, where the library type could
     * declare a member type {@code String}, so even a qualified own constant refuses as external (the
     * documented library-supertype limitation), as does the column's simple name.
     */
    @Test
    void aTableNameIsReadOutsideTheEntityBodyAsJavacReadsIt() throws IOException {
        write("org/acme/JPAUser.java", """
                package org.acme;
                import jakarta.persistence.Entity; import jakarta.persistence.Table;
                @Entity @Table(name = JPAUser.TABLE)
                public class JPAUser implements java.io.Serializable { public static final String TABLE = "SyncopeUser"; }
                """);
        write("org/acme/Own.java", """
                package org.acme;
                import jakarta.persistence.Entity; import jakarta.persistence.Table;
                @Entity @Table(name = TABLE)
                public class Own { static final String TABLE = "own"; }
                """);
        write("org/acme/Lib.java", """
                package org.acme;
                import jakarta.persistence.Column; import jakarta.persistence.Entity; import jakarta.persistence.Id;
                import jakarta.persistence.Table; import org.lib.Persistable;
                @Entity @Table(name = Lib.TABLE)
                public class Lib implements Persistable {
                    static final String TABLE = "lib"; static final String COL = "c";
                    @Id @Column(name = COL) Long id;
                }
                """);
        Map<String, Artifact> artifacts = extract();
        assertThat(artifacts.get("jpa.entity:org.acme.JPAUser").fields()).containsEntry("table", "SyncopeUser")
                .containsEntry("tableConfidence", "EXACT");
        assertThat(artifacts.get("jpa.entity:org.acme.Own").fields()).containsEntry("table", "Own")
                .containsEntry("tableConfidence", "INFERRED");
        assertThat(artifacts.get("jpa.entity:org.acme.Lib").fields()).containsEntry("table", "Lib")
                .containsEntry("tableConfidence", "INFERRED");
        assertThat(unresolved()).extracting(d -> d.sourceLocation().replaceAll(".*/", "") + " "
                        + d.details().get("annotation") + " " + d.details().get("operand") + " " + d.details().get("reason"))
                .containsExactlyInAnyOrder("Own.java Table TABLE unbound", "Lib.java Table Lib.TABLE external",
                        "Lib.java Column COL external");
    }

    @Test
    void anUnfoldableTableNameFallsBackToTheEntityNameWithItsOwnReason() throws IOException {
        write("org/acme/Account.java", """
                package org.acme;
                import jakarta.persistence.Entity; import jakarta.persistence.Table;
                @Entity
                @Table(name = Missing.TABLE)
                public class Account {}
                """);
        Artifact account = entity("org.acme.Account");
        assertThat(account.fields()).containsEntry("table", "Account").containsEntry("tableConfidence", "INFERRED")
                .containsEntry("tableReason", "@Table.name is not a foldable constant: Missing.TABLE");
        assertThat(unresolved()).singleElement().satisfies(d -> {
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
            assertThat(d.sourceLocation()).isEqualTo("src/main/java/org/acme/Account.java");
            assertThat(d.details()).containsEntry("annotation", "Table").containsEntry("attribute", "name")
                    .containsEntry("expression", "Missing.TABLE").containsEntry("operand", "Missing.TABLE")
                    .containsEntry("reason", "unbound").containsEntry("line", 4);
        });
    }

    @Test
    void anUnfoldableEntityNameKeepsTheSimpleNameWithItsOwnReason() throws IOException {
        write("org/acme/Invoice.java", """
                package org.acme;
                import jakarta.persistence.*;
                import org.lib.Names;
                @Entity(name = Names.INVOICE)
                public class Invoice {}
                """);
        Artifact invoice = entity("org.acme.Invoice");
        assertThat(invoice.fields()).containsEntry("entityName", "Invoice").containsEntry("table", "Invoice")
                .containsEntry("tableConfidence", "INFERRED")
                .containsEntry("tableReason", "@Entity.name is not a foldable constant: Names.INVOICE");
        assertThat(unresolved()).singleElement().satisfies(d -> assertThat(d.details())
                .containsEntry("annotation", "Entity").containsEntry("operand", "Names.INVOICE")
                .containsEntry("reason", "external"));
        assertThat(lastContext.projectInputDependenceRecorded()).as("a library constant is no project input").isFalse();
    }

    @Test
    void unfoldableSchemaCatalogColumnAndMappedByArePublishedAsNothing() throws IOException {
        write("org/acme/Ledger.java", """
                package org.acme;
                import jakarta.persistence.*;
                @Entity
                @Table(name = "ledger", schema = Missing.SCHEMA, catalog = Missing.CATALOG)
                public class Ledger {
                    @Id @Column(name = Missing.COLUMN) Long id;
                    @OneToMany(mappedBy = Missing.OWNER) java.util.List<Entry> entries;
                }
                """);
        Artifact ledger = entity("org.acme.Ledger");
        assertThat(ledger.fields()).containsEntry("table", "ledger").containsEntry("tableConfidence", "EXACT")
                .doesNotContainKeys("schema", "catalog");
        assertThat(list(ledger, "columns")).singleElement().satisfies(c -> assertThat(c).doesNotContainKey("columnName"));
        assertThat(list(ledger, "relationships")).singleElement().satisfies(r -> assertThat(r).doesNotContainKey("mappedBy"));
        assertThat(unresolved()).extracting(d -> d.details().get("annotation") + "." + d.details().get("attribute") + "="
                        + d.details().get("operand") + "@" + d.details().get("line"))
                .containsExactlyInAnyOrder("Table.schema=Missing.SCHEMA@4", "Table.catalog=Missing.CATALOG@4",
                        "Column.name=Missing.COLUMN@6", "OneToMany.mappedBy=Missing.OWNER@7");
    }

    @Test
    void aLiteralOnlyEntityIsUnchangedAndNeverBuildsTheTable() throws IOException {
        write("org/acme/Plain.java", """
                package org.acme;
                import jakarta.persistence.*;
                @Entity @Table(name = "plain", schema = "s") public class Plain { @Id @Column(name = "id") Long id; }
                """);
        Artifact plain = entity("org.acme.Plain");
        assertThat(plain.fields()).containsEntry("table", "plain").containsEntry("schema", "s")
                .containsEntry("tableReason", "Explicit @Table(name) mapping");
        assertThat(io.effective.retrieval.javaparse.constant.JavaConstantTable.built(lastContext)).isFalse();
        assertThat(unresolved()).isEmpty();
    }

    /**
     * A constant that folds to blank text is the blank literal written another way: the entity, its columns and
     * relationships publish exactly what the literal twin publishes (table fallback, omitted names), and no
     * refusal is reported because nothing was refused.
     */
    @Test
    void aBlankFoldedValueBehavesExactlyAsTheBlankLiteralDoes() throws IOException {
        String body = """
                @Entity @Table(name = %1$s, schema = %1$s, catalog = %1$s)
                public class Ledger {
                    @Id @Column(name = %1$s) Long id;
                    @OneToMany(mappedBy = %1$s) java.util.List<Ledger> children;
                }
                """;
        write("org/acme/a/Ledger.java", "package org.acme.a;\nimport jakarta.persistence.*;\n"
                + body.formatted("\"\""));
        write("org/acme/b/Ledger.java", "package org.acme.b;\nimport jakarta.persistence.*;\n"
                + body.formatted("Blank.NONE") + "interface Blank { String NONE = \"\"; }\n");
        Map<String, Artifact> artifacts = extract();
        Artifact literal = artifacts.get("jpa.entity:org.acme.a.Ledger");
        Artifact folded = artifacts.get("jpa.entity:org.acme.b.Ledger");
        assertThat(literal.fields()).containsEntry("table", "Ledger");
        assertThat(folded.fields().toString().replace("org.acme.b.", "org.acme.a.").replace("org/acme/b/", "org/acme/a/"))
                .isEqualTo(literal.fields().toString());
        assertThat(unresolved()).isEmpty();
    }
}
