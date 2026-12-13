# Java Source Retrieval Model

Extracts Java source structure as evidence-backed artifacts. The Java source
plugin emits language-level artifacts for classes, interfaces, enums, records,
annotations, methods, constructors, fields, enum constants, record components,
and annotation members.

Artifact metadata is structural: package, imports, modifiers, annotations and
annotation values, generic type parameters, supertypes, interfaces, parameters,
throws clauses, field flags, source root, deterministic module label, and
test-scope state where available. Searchable text is built from those
structural fields.

Profile root resolution reads standard root kinds `java.source`, `java.test`,
and explicit `generated.source`, plus legacy aliases `java` and `tests`.
Missing or fallback roots emit shared operational diagnostics
`profile.source_root_missing` and `profile.source_root_fallback`; unreadable or
unparseable Java files emit `io.read_failure` and `io.parse_failure`.

The plugin does not store raw declaration snippets, method bodies, method-body
previews, or full file source as artifact fields. Evidence uses
project-relative paths and 1-based line ranges when JavaParser provides them.

The plugin also emits source-backed project-local Java `calls` links during
indexing. Calls are resolved only against known Java artifacts from the current
project. Exact method and constructor targets use `INFERRED` confidence;
unambiguous class fallback uses `HEURISTIC` confidence and emits a diagnostic.
JDK, external-library, comment, string-literal, import-only, declaration-only,
and variable-name text does not create Java graph links.

Framework annotations such as Spring, JPA, Struts, or Lombok annotations are
recorded only as Java annotation metadata. Framework interpretation, Lombok
synthesis, bytecode analysis, Lucene ranking, and MCP rendering are handled by
separate features or plugins.
