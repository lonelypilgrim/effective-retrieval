## Per-tool matrix

| MCP tool | Schema | RC | RH | SDC | DS | TM | CH |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `search_artifacts` | `search_artifacts.schema.json` | M-schema | M-schema | M-when-applicable | M-when-applicable | M-schema | O (via `continuation`) |
| `get_artifact` | `get_artifact.schema.json` | M-schema | O | N/A | M-when-applicable | M-schema (via `truncated` + `truncation`) | N/A |
| `trace_path` | `trace_path.schema.json` | O | O | N/A | M-when-applicable | M-schema | O |
| `impact` | `impact.schema.json` | M-schema | O | N/A | M-when-applicable | O | O |
| `explain_related` | `explain_related.schema.json` | M-schema | O | N/A | M-when-applicable | O | O |
| `index_project` | `index_project.schema.json` | N/A | N/A | N/A | M-when-applicable | O | N/A |
| `index_status` | `index_status.schema.json` | N/A | N/A | N/A | M-when-applicable | O | N/A |
| `diagnostics` | `diagnostics.schema.json` | N/A | O | N/A | M-when-applicable | O | N/A |
| `list_plugins` | `list_plugins.schema.json` | N/A | N/A | N/A | N/A | N/A | N/A |
| `list_plugin_tools` | `list_plugin_tools.schema.json` | N/A | N/A | N/A | N/A | N/A | N/A |
| `get_plugin_docs` | `get_plugin_docs.schema.json` | N/A | N/A | N/A | N/A | N/A | N/A |
| `quality_report` | `quality_report.schema.json` | N/A | N/A | N/A | N/A | N/A | N/A |
