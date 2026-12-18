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

## First Java citation

Use JDK 25, an absolute trusted distribution path in `ER_JAR` and the canonical checkout
directory in `EFFECTIVE_RETRIEVAL_ROOT`. Get host approval for the launch, reads and index
writes first. Stop if denied. Start a stdio session with the root passed in its environment.
Replace both example paths before running.

```sh
export ER_JAR=/absolute/path/to/distribution.jar
export EFFECTIVE_RETRIEVAL_ROOT=/absolute/path/to/project
java --illegal-native-access=deny -cp "$ER_JAR" io.effective.retrieval.mcp.AgentServerMain
```

1. Check `tools/list` for `er_project`, `er_lookup`, `open_source` and `cite_source`.
   Stop if any is absent. Confirm the root, freshness and verification with `er_project`.
2. For a trusted working tree use explicit file verification. With an example Invoice
   project, send `{"mode":"file","query":"src/main/java/p/Invoice.java","references":true,"verification":"file"}`
   to `er_lookup`. Pass the returned `sourceRef` as `ref` to `open_source`. This is a preview.
   For strict verification on supported Linux hosts, first authorize native access
   for the entire trusted classpath. Replace the JVM flag with `--enable-native-access=ALL-UNNAMED`
   at launch and use `"verification":"strict"` in both lookups (steps 2 and 4).
   Stop on refusal.
3. When missing or out of date, index separately with
   `java -jar "$ER_JAR" index "$EFFECTIVE_RETRIEVAL_ROOT"` and check for FRESH in
   `er_project`. If interrupted or busy, check for a running writer before retrying.
   Use current file or literal lookup while waiting. Incomplete access cannot prove absence.
4. Send `{"mode":"symbol","query":"p.Invoice#save(int)","references":true,"verification":"file"}`
   to `er_lookup`. Check the exact ID and `sourceLine`, then call `cite_source` with
   `{"ref":"<sourceRef>","role":"declaration"}`. Match path, line, role and untrusted text.
   After an edit, restart or `stale_reference`, check freshness and select again in the
   current session. A declaration alone cannot prove execution.

The rest of this guide covers legacy tools and assumes an installed `er` wrapper.

## Legacy serve and er wrapper readiness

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

## Legacy retrieval loop

1. **`search_artifacts`** (or `resolve_symbol` for a known name) to find candidates.
2. **`get_code_fragment`** on the chosen `artifactId`, `contextLines` 3–10, to read the real source.
3. **Answer from the fragment**, citing `path` and `lineStart..lineEnd`.

**Do not stop at step 1.** A ranked hit list is a set of leads. Answering from titles, scores or
snippets is how fabricated structure gets into an answer — the whole point of this server is that
every claim traces to a line of source you actually read.

## Legacy tiers

Core tools are available by default: `search_artifacts`, `get_code_fragment`,
`assemble_related_context`, `assemble_fix_context`, `impact`, `recommend_tests`, `get_architecture`,
`traverse`, `search_source`.

`manage_project_index` is **Advanced-tier**. If you cannot see it, use the CLI `er index` form
above — that is why the connect-time remediation names the CLI rather than the tool.

Call `get_tool_docs section=workflows` for task recipes, or
`get_tool_docs section=routing toolName=<tool>` for near-peer tool choices. `routing` is **per-tool**
and is rejected without a `toolName`; only `catalog` and `workflows` are tool-independent.
