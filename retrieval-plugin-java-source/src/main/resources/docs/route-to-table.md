# Java Route-To-Table Playbook

Use this playbook after a route or UI entrypoint is known. Search for the
handling Java method with exact route, class, or method identifiers before
falling back to broad text search.

Expected evidence is a project-relative Java source path and method line range.
Rank and normalized score must stay visible so agents can prefer exact or probe
matches over BM25-only matches.

When the project has been indexed with the Java source plugin enabled, follow
Java `calls` links from the handler method toward service and DAO methods. The
Java source plugin does not claim Java-to-MyBatis `invokes` links; persistence
handoff links must come from the relevant persistence plugin, such as MyBatis,
JPA/Hibernate, or SQL schema extraction.
