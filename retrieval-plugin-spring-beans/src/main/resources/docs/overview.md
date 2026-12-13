# Spring Beans Plugin

Extracts `spring.bean` artifacts from Spring XML and direct Java annotations.
Spring XML extraction scans configured `resource.main`/`resource.test` roots
and legacy `resources`/`testResources` aliases, or the deterministic
`src/main/resources` fallback. It recognizes Spring beans XML by root element
or namespace, preserves the XML `id` as the canonical bean name, and stores XML
`name` values as searchable alias metadata on ID-backed beans. XML evidence
points to project-relative bean element line ranges. Missing required XML
attributes, malformed XML, unreadable XML, and source-root fallback or missing
states emit diagnostics instead of guessed artifacts.

For Java annotations, direct stereotypes and direct `@Bean` methods preserve
original case-sensitive bean names, aliases, qualified Java names, source root,
test-scope metadata, and source-backed evidence. Annotation extraction reads
standard `java.source`/`java.test` roots, explicit `generated.source` roots, and
legacy `java`/`tests` aliases.

The plugin emits `configured_as` links from annotation beans to known Java class
or Java method artifacts, and `injects` links for explicit `@Autowired`
constructor, field, and method injection when the target Spring bean is known
and unambiguous. `@Qualifier("beanName")` may resolve by canonical bean name or
alias. Ambiguous or unresolved targets produce diagnostics instead of guessed
links.

Meta-annotation-derived beans, implicit single-constructor injection, and Java
MVC route extraction are outside this plugin feature. Use diagnostics such as
`spring.annotation_unrecognized`, `spring.meta_annotation_unsupported`,
`spring.configured_as_unresolved`, `spring.injection_ambiguous`,
`spring.injection_unresolved`, `spring.qualifier_unresolved`,
`profile.source_root_missing`, `profile.source_root_fallback`,
`xml.missing_required_attribute`, `io.parse_failure`, and `io.read_failure` to
decide the next local source location to inspect.
