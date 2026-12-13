# SQL Route-To-Table Playbook

Use this playbook as the final verification step for route-to-table workflows.
Prefer canonical qualified table identifiers and mapped read/write links before
broad SQL text search. Table artifacts use
`db.table:catalog=<component>;schema=<component>;table=<component>` and preserve
`legacyId` metadata for safe compatibility with old `db.table:ORDERS` lookups.

Supported DDL is common `CREATE TABLE` syntax with unqualified,
schema-qualified, catalog/schema-qualified, and quoted table identifiers.
Comments and string literals that mention `CREATE TABLE` do not create table
artifacts.

Expected evidence is a project-relative schema or migration path, an exact
1-based line range for supported declarations, freshness state, rank, and
normalized score. Malformed or unsupported SQL reports `sql.parse_failure` or
`sql.reduced_precision` instead of fabricating exact evidence.
