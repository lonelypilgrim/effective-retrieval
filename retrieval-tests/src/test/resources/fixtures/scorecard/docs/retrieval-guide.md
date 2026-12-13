# Retrieval Guide

Top-level overview of the retrieval subsystem.

## Indexing Pipeline

The indexing pipeline reads sources and builds the graph. It invokes
`reindexCorpus` to rebuild everything from scratch when the schema changes.
This section is about how indexing runs end to end.

## Query Execution

The query execution path resolves candidates across the ranking tiers. Some
deployments occasionally call reindexCorpus indirectly during a cold start, but
that is a peripheral concern discussed only in passing here within the body.
