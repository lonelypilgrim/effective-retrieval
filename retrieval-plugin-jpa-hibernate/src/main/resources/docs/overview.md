# JPA and Hibernate Plugin

Extracts source-backed JPA entity artifacts from direct Javax/Jakarta
`@Entity` annotations and Hibernate `.hbm.xml` mapping files. Hibernate XML
extraction scans configured `resource.main`/`resource.test` roots and legacy
`resources`/`testResources` aliases, or the deterministic `src/main/resources`
fallback. It parses `.hbm.xml` files independent of XML attribute order and
emits project-relative `<class>` element line ranges.
Missing XML `name` or `table` attributes, malformed mapping XML, unreadable
mapping files, and source-root fallback or missing states emit diagnostics
instead of guessed artifacts.

Annotation recognition is source-local: fully qualified JPA
annotations, explicit JPA imports, and `javax.persistence.*` or
`jakarta.persistence.*` wildcard imports are supported; simple names without
that evidence are ignored. Annotation extraction reads standard
`java.source`/`java.test` roots, explicit `generated.source` roots, and legacy
`java`/`tests` aliases.

JPA entity artifacts preserve original case-sensitive class names, fully
qualified names, table names, schema/catalog values, field names, and column
names. Hibernate XML uses schema/catalog values in canonical qualified
`db.table` IDs and also preserves legacy table lookup metadata for safe
compatibility.
Column and primary-key facts from `@Id` and `@Column` are stored as searchable
structural metadata on the `jpa.entity` artifact. Relationship
annotations such as `@ManyToOne` and `@OneToMany` are recorded as source-form
metadata only; relationship graph links are deferred to the future JPA
Relationship Graph Extraction feature.

Evidence points to project-relative Java or mapping XML declarations with
1-based line ranges when available. Shared operational diagnostics include
`profile.source_root_missing`, `profile.source_root_fallback`,
`io.parse_failure`, `io.read_failure`, and
`xml.missing_required_attribute`. JPA-specific diagnostics remain plugin-owned
for unverified annotation names, unsupported declaration shapes, relationship
gaps, and reduced evidence precision.
