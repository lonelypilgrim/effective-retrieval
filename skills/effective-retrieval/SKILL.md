---
name: effective-retrieval
version: 1.0.0
description: Use when answering questions about a Java codebase indexed by Effective Retrieval — search, read the actual source, and cite it. Covers the retrieval loop, what to do when the index is not ready, and which tools are reachable at which tier.
---

# Effective Retrieval — operator skill

Effective Retrieval is a local-first, evidence-backed Java code graph: plugins extract **artifacts**
and typed **links** into Lucene plus an immutable graph snapshot. Facts are deterministic. There are
no embeddings on the fact path, and the server is not a general notes or wiki search — use `qmd` for
markdown corpora.

## Check readiness before you trust an answer

On connect, the MCP `initialize` result carries an `instructions` string that reports the **real**
index state: the bound project root, the artifact count, and freshness. Read it.

If it says **`Index state: NOT READY`**, the server cannot answer code questions, and an empty
result means "nothing is indexed" — *not* "no such code exists". Do not infer structure from
silence. Run the remediation the text names; it is always a CLI form you can execute:

```bash
er index <project-root>
```

Use `er index <project-root> --force` when an index already exists but is unusable (incompatible,
or indexed with zero artifacts) — a plain re-index can no-op when nothing has changed.

Two states are not failures and need no command:

- **Indexing in progress** — poll `er index status` (or `manage_project_index action=inspect` on the
  Advanced tier) until it reports a terminal state. Do not start a second run.
- **Stale** — results are usable but lag the working tree. Reindex when correctness matters.

If instructions say `Index state: unavailable at connect time`, the state could not be read. Nothing
is being claimed about the index either way; check with `er index status` (or
`manage_project_index action=inspect` on the Advanced tier) before relying on results.

## The retrieval loop

1. **`search_artifacts`** (or `resolve_symbol` for a known name) to find candidates.
2. **`get_code_fragment`** on the chosen `artifactId`, `contextLines` 3–10, to read the real source.
3. **Answer from the fragment**, citing `path` and `lineStart..lineEnd`.

**Do not stop at step 1.** A ranked hit list is a set of leads. Answering from titles, scores or
snippets is how fabricated structure gets into an answer — the whole point of this server is that
every claim traces to a line of source you actually read.

## Tiers

Core tools are available by default: `search_artifacts`, `get_code_fragment`,
`assemble_related_context`, `assemble_fix_context`, `impact`, `recommend_tests`, `get_architecture`,
`traverse`, `search_source`.

`manage_project_index` is **Advanced-tier**. If you cannot see it, use the CLI `er index` form
above — that is why the connect-time remediation names the CLI rather than the tool.

Call `get_tool_docs section=workflows` for task recipes, or
`get_tool_docs section=routing toolName=<tool>` for near-peer tool choices. `routing` is **per-tool**
and is rejected without a `toolName`; only `catalog` and `workflows` are tool-independent.
