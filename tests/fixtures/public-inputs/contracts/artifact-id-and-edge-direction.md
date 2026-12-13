# Artifact ID and Edge Direction Contract

This document records the canonical artifact ID examples and materialized link
directions covered by executable contract tests. New plugins should prefer
these shapes over copying local extractor strings.

## Artifact ID Rules

Artifact IDs are stable, namespaced strings. The prefix before the first colon
is the artifact kind and must match `Artifact.kind()`.

| Kind | Identity components | Example ID | Notes |
|------|---------------------|------------|-------|
| `java.class` | Fully qualified class name | `java.class:com.acme.OrderService` | The Java type namespace is separate from member namespaces. |
| `java.method` | Fully qualified declaring type, method name, ordered parameter type list | `java.method:com.acme.OrderService#save(java.lang.String)` | Empty parameter lists are explicit: `java.method:com.acme.OrderService#save()`. |
| `java.constructor` | Fully qualified declaring type and ordered parameter type list | `java.constructor:com.acme.OrderService#<init>(java.lang.String)` | Constructor IDs do not collide with methods named `save` or fields. |
| `java.field` | Fully qualified declaring type and field name | `java.field:com.acme.OrderService#save` | Field IDs do not collide with same-named methods. |
| `spring.bean` | Bean id as declared or annotation-derived lower camel case | `spring.bean:orderService` | Bean IDs are case-sensitive; `spring.bean:OrderService` is not the annotation-derived service bean. |
| `jpa.entity` | Fully qualified entity class name | `jpa.entity:com.acme.Order` | Table mapping is represented by a separate `maps_to` link. |
| `db.table` | Catalog, schema, and table components with explicit missing markers | `db.table:catalog=@missing;schema=@missing;table=u:ORDERS` | Unquoted identifiers normalize to uppercase and use `u:`. |
| `db.table` | Catalog, schema, and table components when qualifiers are known | `db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERS` | `db.table:ORDERS` is a legacy compatibility ID, not a new canonical example. |
| `config.property` | Full property key | `config.property:app.timeout.seconds` | Prefixes such as `config.property:app.timeout` are not separate artifacts unless declared. |
| `test.junit.method` | Fully qualified test class name and test method name | `test.junit.method:com.acme.OrderServiceTest#testAll` | Coverage links point from this test artifact to production artifacts. |
| `liquibase.changeset` | ChangeSet author, id, and project-root-relative changelog path | `liquibase.changeset:alice:1:db/changelog.xml` | Included changelogs must reproduce the same ID for the same author/id/file tuple. |
| `sql.script` | Project-root-relative SQL file path | `sql.script:db/V2__orders.sql` | One per SQL file with at least one `ALTER TABLE`, `CREATE INDEX` or `MERGE` statement (509); a CREATE-only file has none. |
| `struts.action` | Project-root-relative Struts XML path and extractor-reported action element line | `struts.action:src/main/resources/struts-config.xml:9` | The path/line boundary prevents same-path actions from colliding. |
| `mybatis.statement` | Mapper namespace and statement id | `mybatis.statement:com.example.chain.DocumentDao.getDocuments` | Namespace boundaries prevent same statement IDs in different mappers from colliding. |
| `mybatis.statement` | Mapper namespace and statement id | `mybatis.statement:com.example.chain.DocumentDao.markRead` | Statement ID case is preserved. |
| `ftl.template` | Project-root-relative template path | `ftl.template:src/main/webapp/WEB-INF/ftl/workspace.ftl` | The path is the template identity. |
| `migration.risk` | Category plus 16-character SHA-256 prefix over `migration-risk-v1\0<CATEGORY>\0<SOURCE_ARTIFACT_ID>\0<RULE_KEY>` | `migration.risk:LEGACY_FRAMEWORK:619b4bd03a601b9b` | Generic risk IDs are built by `ArtifactIds.migrationRisk(...)`; plugin-owned rule keys and source artifact IDs keep categories collision-resistant. |

## Collision Boundaries

Java member IDs include both the member namespace and the relevant signature
component. These examples are distinct and must not collide:

- `java.method:com.acme.OrderService#save()`
- `java.method:com.acme.OrderService#save(java.lang.String)`
- `java.method:com.acme.OrderService#save(com.acme.Order)`
- `java.constructor:com.acme.OrderService#<init>(java.lang.String)`
- `java.field:com.acme.OrderService#save`

Database table IDs include catalog and schema components even when missing. The
canonical unqualified table ID is
`db.table:catalog=@missing;schema=@missing;table=u:ORDERS`; the legacy
`db.table:ORDERS` string may appear only as compatibility metadata.

## Edge Direction Rules

Edge direction entries below are materialized graph facts. Reverse navigation is
a read-model or traversal responsibility unless this document names a distinct
reverse link type.

| Link type | Source role | Target role | Example tuple | Producer | Confidence | Duplicate and reverse policy |
|-----------|-------------|-------------|---------------|----------|------------|------------------------------|
| `bean.backs_action` | Struts action | Spring handler bean | `struts.action:src/main/resources/struts-config.xml:9` -> `spring.bean:workspaceAction` | `struts-xml` | `EXACT` | Materialize once. Do not emit the reverse `spring.bean:workspaceAction` -> `struts.action:src/main/resources/struts-config.xml:9` with the same type. |
| `injects` | Dependent Spring bean | Dependency Spring bean | `spring.bean:workspaceAction` -> `spring.bean:documentService` | `spring.xml` | `EXACT` | Materialize once. `spring.xml` is the stable XML-link sub-producer for Spring bean injection links; reverse dependency traversal is derived from the graph, not a second `injects` link. |
| `configured_as` | Spring bean | Java class or factory method | `spring.bean:workspaceAction` -> `java.class:com.example.chain.WorkspaceAction` | `spring-beans` | `EXACT` | Materialize once from bean to Java artifact. Do not emit class-to-bean `configured_as`. |
| `class.implements_statement` | Java class | MyBatis statement | `java.class:com.example.chain.DocumentDao` -> `mybatis.statement:com.example.chain.DocumentDao.getDocuments` | `mybatis` | `EXACT` | Materialize once per mapper statement the class implements. |
| `reads` | MyBatis statement | Database table | `mybatis.statement:com.example.chain.DocumentDao.getDocuments` -> `db.table:catalog=@missing;schema=@missing;table=u:DOCUMENT` | `mybatis` | `INFERRED` | Materialize statement-to-table. Reverse navigation may use the distinct `table.read_by` link type. |
| `writes` | MyBatis statement | Database table | `mybatis.statement:com.example.chain.DocumentDao.markRead` -> `db.table:catalog=@missing;schema=@missing;table=u:DOCUMENT` | `mybatis` | `INFERRED` | Materialize statement-to-table. Reverse navigation may use the distinct `table.written_by` link type. |
| `changeset.creates_table` | Liquibase changeset | Database table | `liquibase.changeset:alice:1:db/changelog.xml` -> `db.table:catalog=@missing;schema=@missing;table=u:ORDERS` | `liquibase` | `EXACT` | Materialize once per `createTable`. Do not emit table-to-changeset with the same type; referenced-only table mentions do not create this link. |
| `script.creates_table` | SQL script | Database table | `sql.script:db/V6__same_file.sql` -> `db.table:catalog=@missing;schema=@missing;table=u:ACME_SHIPMENT` | `sql-schema` | `EXACT` (`INFERRED` when a statement is unterminated) | Materialize once per table the script creates with `CREATE TABLE`, whatever else the script does to it. Never also `script.references_table` for the same pair. |
| `script.references_table` | SQL script | Database table | `sql.script:db/V2__orders.sql` -> `db.table:catalog=@missing;schema=@missing;table=u:ACME_ORDER` | `sql-schema` | `EXACT` (`INFERRED` when a statement is unterminated) | Materialize once per table the script alters, indexes, merges into, merges from, or names as a foreign-key target, only when a `db.table` with exactly that id is indexed; no unqualified-to-qualified fallback, no diagnostic for a miss. Evidence: up to eight statement ranges. |
| `has_risk` | Source artifact with modernization risk evidence | Migration risk artifact | `struts.action:src/main/resources/struts.xml:7` -> `migration.risk:LEGACY_FRAMEWORK:619b4bd03a601b9b` | Owning plugin, e.g. `struts-xml` | `EXACT` | Materialize once per `(sourceId, targetId, type, confidence, producer)`. Do not emit the reverse `migration.risk:*` -> source artifact with the same type; no `risk_of` reverse link is materialized in v1. |

Covered semantic duplicates are defined by `(sourceId, targetId, type,
confidence, producer)`. For the covered link types, the executable contract
expects one materialized link and one evidence item per semantic tuple; if a
future extractor intentionally merges evidence from multiple observations, the
merge behavior must be documented here before the test changes.
