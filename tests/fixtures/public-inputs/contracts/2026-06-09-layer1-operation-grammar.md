# Layer-1 Operation Grammar (FROZEN by feature 176)

**Status: FROZEN.** This grammar/vocabulary is the one back-compat obligation that
survives the pre-public contract waiver (spec 176 FR-021). Downstream features
(184 CLI S-expression encoding, optional 185 MCP encoding, and future fine-tuning)
compile against it. **It MUST NOT be changed by a later feature without an explicit
re-freeze decision.**

This note is the routing target every consolidated MCP tool maps into. The
machine-checkable mirror is `specs/176-mcp-tool-consolidation/contracts/layer1-op-map.json`
(copied to `retrieval-tests/src/test/resources/layer1-op-map.json`), and a test asserts
note ↔ fixture ↔ live 21-tool surface stay consistent.

## 1. Operations (exactly 8)

`find`, `related`, `change-packet`, `trace`, `validate`, `tests-for`, `risk`, `explain`.

## 2. Key vocabulary (exactly 20)

`target`, `to`, `budget`, `intent`, `kind`, `producer`, `path`, `module`, `depth`,
`paths`, `direction`, `links`, `entrypoint`, `table`, `action`, `projectRoot`,
`force`, `verbose`, `format`, `cursor`.

No tool needs a key outside this set (proved by the tool→op map in §5).

## 3. Delimiter & target rules (JSON-string-friendly)

- **Targets are bare atoms** — unquoted, e.g. `PatientServiceImpl#savePatient`,
  `obs_table`, `db.table:obs`. No surrounding quotes.
- **The string delimiter is the backtick (`` ` ``)** — chosen because it is
  JSON-string-safe (needs no escaping inside a JSON `"..."` value) and does not
  collide with SQL/identifier apostrophes. Use backticks only when a value contains
  whitespace or grammar punctuation; bare atoms otherwise.
- An S-expression form (feature 184) reads `(op target :key value ...)`.
- An OPTIONAL 2nd bare positional is the 2nd endpoint (`to`) for the ops whose CLI
  accepts one (`trace`, `explain`); it is a routing clarification, not a new op or
  key. For every other op a 2nd bare positional is rejected (`trailing_input`).

## 4. Per-operation keys + worked examples

| Op | Accepts (from the frozen 20) | Worked example |
|----|------------------------------|----------------|
| `find` | target, kind, producer, path, module, cursor, format | `(find PatientService :kind java.class)` |
| `related` | target, depth, format | `(related PatientServiceImpl#savePatient :depth 2)` |
| `change-packet` | target, budget, intent | `(change-packet PatientServiceImpl#savePatient :budget 4096)` |
| `trace` | target, to, depth, paths, direction, links, entrypoint, table, format | `(trace PatientServiceImpl#savePatient :to obs_table :depth 6)` |
| `validate` | target, intent | `(validate PatientServiceImpl#savePatient :intent rename)` |
| `tests-for` | target | `(tests-for PatientServiceImpl#savePatient)` |
| `risk` | projectRoot | `(risk :projectRoot \`/srv/openmrs\`)` |
| `explain` | target, projectRoot, action, force, verbose, format, intent | `(explain :action inspect :verbose true)` |

## 5. 21-tool → Layer-1 operation map (FR-020)

Refreshed for the post-180/182 surface (feature 184, FR-019): `explain_flow` was renamed to
`explain_related` (182) and `assemble_related_context` (180) was added (21 tools total). This is
doc-only; the frozen RULES (8 ops, 20 keys, backtick delimiter, bare-atom targets) are unchanged.
The fixture `layer1-op-map.json` is the authoritative machine-checked form.

| Tool | Op | Keys used |
|------|----|-----------|
| search_artifacts | find | target, kind, producer, path, module, cursor, format |
| search_source | find | target, path, format |
| get_artifact | find | target, format |
| get_code_fragment | find | target |
| describe_artifact_structure | explain | target, format |
| get_architecture | explain | projectRoot, format |
| get_cluster_info | related | target |
| get_plugin_info | explain | target |
| assemble_fix_context | change-packet | target, budget, intent |
| assemble_related_context | related | target, intent, kind |
| traverse | trace | target, to, depth, paths, direction, links, format |
| trace_boundary_flow | trace | entrypoint, table, depth |
| impact | related | target, depth, format |
| explain_related | explain | target, format |
| recommend_tests | tests-for | target |
| validate_refactoring | validate | target, intent |
| quality_report | risk | projectRoot |
| get_test_coverage | tests-for | target |
| manage_project_index | explain | action, projectRoot, force, verbose |
| manage_snapshot | explain | action, path |

### Key→property mappings worth noting

- `manage_snapshot`'s grammar key **`path` maps to the MCP property `snapshotPath`**.
- `traverse`'s grammar key **`target` maps to `fromArtifactId`** and **`to` maps to
  `toArtifactId`**; `depth`→`maxDepth`, `paths`→`maxPaths`, `links`→`linkTypeFilter`.
- `trace_boundary_flow`'s `table` maps to `tableName`.
- `manage_project_index` `action` is the required enum `inspect|reindex|bind|diagnose`;
  `force` is reindex-only and `verbose` is inspect-only.
- **`intent` has PER-OP semantics — do not transfer values across ops** (feature 189):
  - `validate`'s **`intent` maps to the CLI `--change-type` property** and is REQUIRED;
    accepted values: `rename|delete|signature-change|move`. A `(validate …)` form without
    `:intent` (or with a blank value) is a structured compile error, never a dispatch.
  - `change-packet`'s `intent` maps to `--intent` — the lenient fix-context Intent enum
    `modify-behavior|rename|add-test|assess-risk|neutral`. The two value sets overlap ONLY
    on `rename`.
  - `explain`'s `intent` is listed in the frozen per-op keys but REJECTED by the CLI
    compiler (`unsupported_in_cli`, unchanged).

  The optional `validate-refactoring` flags `--new-name`, `--new-signature`, `--new-path`,
  `--no-inferred`, `--project-root` remain DSL-unreachable (no frozen key carries them); a
  change-type-only invocation produces a complete validation verdict.

## 6. Discoverability (for feature 184)

Feature 184 compiles its CLI S-expression parser against this frozen grammar: the 8
operations in §1, the 20 keys in §2, the backtick delimiter + bare-atom rule in §3.
The fixture `contracts/layer1-op-map.json` is the machine-readable form.
