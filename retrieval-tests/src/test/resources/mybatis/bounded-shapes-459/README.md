# Feature 459 prior-generation captures

`OrdersMapper.xml.fixture` (captured as `captured-0.2.6.json`) and `OrdersMapperBindRootOnly.xml.fixture`
with `retrieval-profile.yml.fixture` (captured as `captured-0.2.6-bindroot-only.json`, from the 0.2.6 code at
RED commit `41ff176c6` in a throwaway worktree) are the exact inputs indexed by the 0.2.6 MyBatis plugin. The
first was captured at HEAD `834fe751c` (master `6459d39f0` plus Spec Kit documents only).

The captures ran in-process, following feature 458's procedure. A throwaway test, Capture459Test, was
deleted afterwards. It published each mapper through `MyBatisPublication420Fixture` with the unmodified
`MyBatisRetrievalPlugin`. It kept only the MyBatis artifacts and the forward `reads`/`writes` links of
MyBatis statements, saved them with `GraphSnapshotStore.build`/`save`, and unpacked the gzip to plain
JSON. The roles it observed are in `specs/459-mybatis-bounded-dynamic-shape-coverage/evidence/capture.txt`.

The replay plugin publishes these facts against identical sources. The fixtures are excluded from LOC.
