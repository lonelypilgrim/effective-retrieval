/**
 * Feature 170 — the agent-task scorecard: six benchmark rows that MEASURE the agent-differentiating
 * capabilities shipped in features 166 (negative constraints), 168 (change packet + token budget),
 * 152 (recommend_tests tiers + coverage gaps), and 169 (trace_from_table) END-TO-END through the
 * shipped {@code RetrievalService} read paths the MCP/CLI surfaces share. 0 production Java; everything
 * lives in the {@code retrieval-tests} test source set (SC-006).
 *
 * <p><b>Verified service seams</b> (file:line captured 2026-06-09 against
 * {@code RetrievalService.java}):
 * <ul>
 *   <li>{@code assembleFixContext(String)} — :1328 (routes through the evolved path).</li>
 *   <li>{@code assembleFixContext(String subjectId, Integer tokenBudget, Intent intent)} — :1344
 *       (the budget overload; both return {@code FixContextPacket}).</li>
 *   <li>{@code recommendTests(List<String>, boolean includeExtended, int maxTestsPerTier)} — :1375
 *       (returns {@code RecommendTestsResult}).</li>
 *   <li>{@code traceFromTable(String tableName, RetrievalControls, String cursor)} — :783
 *       (returns {@code TableTraceResult}).</li>
 * </ul>
 *
 * <p><b>Verified labels / codes</b> (asserted as ground truth, never produced):
 * <ul>
 *   <li>{@code Tier.CALL_EVIDENCE.label()} == {@code "call-evidence"} — Tier-1 is per-test
 *       {@code tier()==CALL_EVIDENCE}, NOT mere {@code directEvidenceTests} membership.</li>
 *   <li>{@code CoverageGap.REASON_NO_TEST_LINK} == {@code "no-test-link"}.</li>
 *   <li>{@code NegativeConstraintCodes.DO_NOT_RENAME} == {@code "negative.do_not_rename"};
 *       {@code Severity.DO_NOT}; {@code Confidence.EXACT}.</li>
 *   <li>{@code TableTraceResult.Access.{READ,WRITE}}; the reader/writer hop carries
 *       {@code statement().linkType()} ∈ {@code {table.read_by, table.written_by}}.</li>
 * </ul>
 *
 * <p><b>Token-budget ceiling</b> (the critical derivation): the budget scorer derives
 * {@code ceiling = Math.min(packet.effectiveTokenBudget() * 4L, 262144)} from the SERVED packet
 * (mirrors {@code ChangePacketReadModel.java:102}: {@code BYTES_PER_TOKEN=4},
 * {@code RESPONSE_SIZE_CEILING=262144}) and asserts {@code packet.serializedByteSize() <= ceiling} —
 * NOT a flat {@code budget*4}, NOT a re-serialization. {@code effectiveTokenBudget()} is the raw
 * TOKEN budget.
 *
 * <p>Documentation only; this package declares no behavior here.
 */
package io.effective.retrieval.tests.eval.agenttask;
