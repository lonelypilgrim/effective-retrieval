# Feature 428 prior-generation capture

The two Java fixtures are the exact project sources indexed by the
0.2.3 MyBatis plugin from feature base `a430b8f9f`. The jar was packaged
at `7c18f5d1a`, which differs from the base only in Spec Kit documents.

- Jar SHA-256: `f78985a5e8e1a8c89aa6797a7dd13e25f304c474f73804158336f7d99fe63e01`.
- Package: `./mvnw -o -pl retrieval-tests -am -DskipTests package`.
- Capture: `ER_JAR=<base shaded jar> ./index.sh <fixture project> index`.
  Read the gzipped `.effective-retrieval/graph-snapshot.json`, retain the
  schema and generation IDs, select only MyBatis artifacts and its forward
  reads and writes, and omit the computed adjacency maps.

The replay plugin publishes these captured facts against identical
sources. ER builds and attests the Lucene, graph, cache and manifest
stores through the normal publisher. The fixture is excluded from LOC.
