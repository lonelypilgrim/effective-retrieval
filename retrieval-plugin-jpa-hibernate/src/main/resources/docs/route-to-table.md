# Hibernate Route-To-Table Playbook

Use this playbook when the persistence path uses entities or repositories
instead of SQL mapper XML. Resolve entity mappings and table names through local
metadata only.

JPA annotation mappings emit `maps_to` links from
`jpa.entity:<fullyQualifiedEntityClassName>` to canonical qualified table IDs:
`db.table:catalog=<component>;schema=<component>;table=<component>`. Explicit
`@Table(name = "...")` mappings are `EXACT`; missing or blank table names are
inferred from the JPA entity name and marked `INFERRED`.

Schema and catalog values from `@Table(schema = ...)` or
`@Table(catalog = ...)` are part of the target table identity. Unqualified
legacy references such as `db.table:ORDERS` remain compatibility lookup keys
only when exactly one canonical candidate exists; ambiguous legacy references
return `db.table.legacy_ambiguous` instead of choosing a table.

Expected evidence is the entity annotation, table annotation, or mapping file
path, declaration line range, graph path to the table, and freshness state.
