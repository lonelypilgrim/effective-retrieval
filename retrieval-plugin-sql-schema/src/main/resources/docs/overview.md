# SQL Schema Plugin

Extracts database table artifacts from SQL migrations and schema files. Evidence
points to project-root-relative SQL files and the statement line when available.

A SQL file that contains `ALTER TABLE`, `CREATE INDEX` or `MERGE` statements is also a `sql.script`
artifact (feature 509). Its `tableRefs` field records, per table, the verbs, statement ranges (at most
eight) and statement count. `script.creates_table` links it to each table it creates, and
`script.references_table` to each table it changes that is indexed under exactly the same id. A file
with only `CREATE TABLE` statements gets no script. `CREATE TABLE IF NOT EXISTS x` names the table `x`.
