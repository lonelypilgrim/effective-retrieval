# Feature 457 prior-generation capture

`OrdersMapper.xml.fixture` is the exact mapper indexed by the 0.2.4 MyBatis
plugin: the production code of merge base `f708ff7a2` (first captured at HEAD `91e08ee2b`; re-captured after `bindRows` was added, with the changed production files restored from `f708ff7a2`).

The capture ran in-process: a throwaway test published the fixture through
`MyBatisPublication420Fixture` with the unmodified `MyBatisRetrievalPlugin`.
It kept only MyBatis artifacts and the forward `reads`/`writes` links of
MyBatis statements, saved them with `GraphSnapshotStore.build`/`save`,
and unpacked the gzip to plain JSON (`load` auto-detects the format). The
roles it observed are in `specs/457-mybatis-dialect-tokens/evidence/capture.txt`.

The replay plugin publishes these facts against identical sources, and ER
builds and attests every store through the normal publisher. The fixture is
excluded from LOC.
