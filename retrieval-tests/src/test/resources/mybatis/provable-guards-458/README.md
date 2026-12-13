# Feature 458 prior-generation capture

`OrdersMapper.xml.fixture` and `SharedMapper.xml.fixture` are the exact mappers indexed by the
0.2.5 MyBatis plugin at HEAD `bb4993154` (master `6f22e69fe` plus Spec Kit documents only).

The capture ran in-process. A throwaway test published both mappers through
`MyBatisPublication420Fixture` with the unmodified `MyBatisRetrievalPlugin`, kept only the
MyBatis artifacts and the forward `reads`/`writes` links of MyBatis statements, saved them with
`GraphSnapshotStore.build`/`save`, and unpacked the gzip to plain JSON (`load` auto-detects the
format). The roles it observed are in
`specs/458-mybatis-provable-dynamic-guards/evidence/capture.txt`.

The replay plugin publishes these facts against identical sources. The fixture is excluded from LOC.
