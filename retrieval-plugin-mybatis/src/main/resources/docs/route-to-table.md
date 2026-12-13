# MyBatis Route-To-Table Playbook

After identifying a Java DAO, Spring mapper bean, or mapper interface, follow
its mapped statement to the canonical `db.table` through `reads` and `writes`.
Use the evidence on each edge to find the mapper XML, included SQL fragment,
or Java annotation.

ER uses JSqlParser on bounded SQL shapes from XML and supported annotations.
Structure shows complete or incomplete coverage and conditions on each table
dependency. A guarded regex reference carries heuristic confidence. A
statement can retain verified dependencies when another branch, provider, or
identifier remains unresolved.

Common diagnostics include `mybatis.dynamic_sql_unresolved`,
`mybatis.sql_fallback`, `mybatis.source_unresolved`, and
`mybatis.xml_parse_failure`. Review source evidence and the applicable
conditions before drawing conclusions about runtime database use.
