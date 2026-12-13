# Feature 460 prior-generation capture

The `*.java.fixture` files are copied to `src/main/java/demo/*.java`. They are the exact inputs the 0.2.7
MyBatis plugin indexed to produce `captured-0.2.7.json`. The capture ran at HEAD `f18323f7e`, which is
master `405dd1bf0` plus Spec Kit documents only.

The capture ran in-process, following features 458 and 459. A throwaway test, Capture460Test, was deleted
afterwards. It published the sources through `MyBatisPublication420Fixture` with the unmodified
`MyBatisRetrievalPlugin`. It kept only the MyBatis artifacts and the forward `reads`/`writes` links,
saved them with `GraphSnapshotStore.build`/`save`, and unpacked the gzip to plain JSON. The observed roles
are in `specs/460-mybatis-constant-provider-signatures/evidence/capture.txt`.

The replay plugin publishes these facts against identical sources. The fixtures are excluded from LOC.
