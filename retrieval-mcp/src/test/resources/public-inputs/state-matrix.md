# Reply-state matrix (FR-003, plan D3)

Generated from `ServedReplyStates` by `ServedReplyMatrixTest` (`-Dserved518.matrix=true`); the normal run fails if this file is stale. Fixtures: F1 the shared indexed project, F0 unbound, F2 clustering on with two clusters, F2_EMPTY clustering on with none, PRIVATE a private copy of F1 (mutating states last), STALE_PLUGIN an unbound gateway with a stale plugin service line, INDEXING a gateway held inside a forced reindex, COVERAGE JUnit test methods calling one method, BUDGET COVERAGE with a one-node trace budget, CAPPED a one-tool gateway with a per-state byte cap (default 256) delegating to F1.

| Tool | State | Fixture | Branch | Kinds | Projections | Proof |
|---|---|---|--:|---|---|---|
| assemble_fix_context | method | F1 | 0 | CLEAN |  | callers present |
| assemble_fix_context | notFound | F1 | 0 | NOT_FOUND |  | fix_context.subject_not_found |
| assemble_fix_context | detail-summary | F1 | 0 |  | detailLevel=summary | not deferred |
| assemble_fix_context | detail-standard | F1 | 0 |  | detailLevel=standard | not deferred |
| assemble_fix_context | detail-full | F1 | 0 |  | detailLevel=full | not deferred |
| assemble_fix_context | intent-modify-behavior | F1 | 0 |  | intent=modify-behavior | subject present |
| assemble_fix_context | intent-rename | F1 | 0 |  | intent=rename | subject present |
| assemble_fix_context | intent-add-test | F1 | 0 |  | intent=add-test | subject present |
| assemble_fix_context | intent-assess-risk | F1 | 0 |  | intent=assess-risk | subject present |
| assemble_fix_context | deferral | F1 | 1 |  |  | deferred |
| assemble_fix_context | invalidBudget | F1 | 2 |  |  | validation.invalid_token_budget |
| assemble_fix_context | deferral-invalidBudget | F1 | 1 |  |  | deferred |
| assemble_related_context | prompt | F1 | 0 | CLEAN, ROWS |  | not deferred |
| assemble_related_context | nonsense | F1 | 0 | DIAG, ZERO |  | related.low_signal |
| assemble_related_context | detail-summary | F1 | 0 |  | detailLevel=summary | not deferred |
| assemble_related_context | detail-standard | F1 | 0 |  | detailLevel=standard | not deferred |
| assemble_related_context | detail-full | F1 | 0 |  | detailLevel=full | not deferred |
| assemble_related_context | intent-understand | F1 | 0 |  | intent=understand | not deferred |
| assemble_related_context | intent-modify | F1 | 0 |  | intent=modify | not deferred |
| assemble_related_context | deferral | F1 | 1 |  |  | deferred |
| assemble_review_context | role-code-reviewer | F1 | 0 |  | role=code-reviewer | deterministic, target resolved |
| assemble_review_context | role-test-reviewer | F1 | 0 |  | role=test-reviewer | deterministic, target resolved |
| assemble_review_context | role-architecture-reviewer | F1 | 0 |  | role=architecture-reviewer | deterministic, target resolved |
| assemble_review_context | unknown | F1 | 0 | NOT_FOUND |  | target.unresolved |
| check_facts | true | F1 | 0 | CLEAN, ROWS |  | one confirmed |
| check_facts | unknownSubject | F1 | 0 | NOT_FOUND |  | subject-not-found |
| check_facts | empty | F1 | 0 | ZERO |  | rollup present |
| check_facts | notIndexed | F0 | 1 |  |  | check_facts.not_indexed |
| check_facts | partial | CAPPED | 0 | DIAG, ROWS |  | check_facts.delivery_truncated |
| check_facts | refusal | CAPPED | 2 |  |  | check_facts.delivery_refused |
| describe_artifact_structure | type | F1 | 0 | DIAG, ROWS |  | clustering.not_indexed |
| describe_artifact_structure | clustered | F2 | 0 | CLEAN, ZERO |  | artifact present |
| describe_artifact_structure | unbound | F0 | 2 | DIAG, NOT_FOUND |  | artifact_structure.not_found |
| describe_artifact_structure | notFound | F1 | 2 | DIAG, NOT_FOUND |  | artifact_structure.not_found |
| describe_artifact_structure | detail-summary | F1 | 0 |  | detailLevel=summary | not deferred |
| describe_artifact_structure | detail-standard | F1 | 0 |  | detailLevel=standard | not deferred |
| describe_artifact_structure | detail-full | F1 | 0 |  | detailLevel=full | not deferred |
| describe_artifact_structure | deferral | F1 | 1 |  |  | deferred |
| detect_smells | scan | F1 | 0 | DIAG, ROWS |  | detect_smells.dangling.no_opt_in |
| detect_smells | cycleOnly | F1 | 0 | ZERO |  | findingsCount 0 |
| detect_smells | minConfidence-EXACT | F1 | 0 |  | minConfidence=EXACT | findingsCount present |
| detect_smells | minConfidence-MANUAL | F1 | 0 |  | minConfidence=MANUAL | findingsCount present |
| detect_smells | minConfidence-INFERRED | F1 | 0 |  | minConfidence=INFERRED | findingsCount present |
| detect_smells | minConfidence-HEURISTIC | F1 | 0 |  | minConfidence=HEURISTIC | findingsCount present |
| detect_smells | page1 | F1 | 0 | PAGE |  | findingsCount |
| detect_smells | lastPage | F1 | 0 | LAST |  | findingsCount |
| detect_smells | refusal | CAPPED | 1 |  |  | detect_smells.delivery_refused |
| explain_related | oversizeSelf | F1 | 2 |  |  | no whyNot survives an oversized explanation |
| explain_related | path | F1 | 0 | CLEAN, ROWS |  | paths present |
| explain_related | noPath | F1 | 0 | ZERO |  | no paths |
| explain_related | selfPath | F1 | 0 | ZERO |  | whyNot self_reference |
| explain_related | pathNotFound | F1 | 0 | NOT_FOUND |  | whyNot missing_endpoint |
| explain_related | style-proof | F1 | 0 |  | style=proof | generationId |
| explain_related | style-summary | F1 | 0 |  | style=summary | generationId |
| explain_related | budget | BUDGET | 0 | DIAG |  | trace.search_budget_exhausted |
| explain_related | direction-forward | F1 | 0 |  | direction=forward | generationId |
| explain_related | direction-reverse | F1 | 0 |  | direction=reverse | generationId |
| explain_related | direction-both | F1 | 0 |  | direction=both | generationId |
| explain_related | flow | F1 | 1 |  |  | steps present |
| explain_related | noFlow | F1 | 1 |  |  | flow.no_downstream_flow |
| explain_related | flowNotFound | F1 | 1 |  |  | flow.entry_not_found |
| explain_stack_trace | mapped | F1 | 0 | CLEAN, ROWS |  | frames present |
| explain_stack_trace | unmapped | F1 | 0 | NOT_FOUND |  | frame unmapped |
| explain_stack_trace | noFrames | F1 | 0 | ZERO |  | no frames |
| explain_stack_trace | unbound | F0 | 0 | DIAG |  | not deferred |
| explain_stack_trace | deferral | F1 | 1 |  |  | deferred |
| find_unreferenced | mode-no_incoming | F1 | 0 | CLEAN, ROWS | mode=no_incoming | mode no_incoming |
| find_unreferenced | mode-orphan | F1 | 0 | ZERO | mode=orphan | mode orphan |
| find_unreferenced | mode-no_test | F1 | 0 | DIAG | mode=no_test | find_unreferenced.no_evidence_producers |
| find_unreferenced | page1 | F1 | 0 | PAGE |  | mode no_test |
| find_unreferenced | lastPage | F1 | 0 | LAST |  | mode no_test |
| find_unreferenced | deferral | F1 | 1 |  |  | deferred |
| get_architecture | default | F1 | 0 |  |  | totals present |
| get_artifact | type | F1 | 0 | CLEAN |  | result present |
| get_artifact | indexing | INDEXING | 0 | DIAG |  | index.indexing_in_progress |
| get_artifact | notFound | F1 | 1 | NOT_FOUND |  | error.code artifact.not_found |
| get_artifact | unbound | F0 | 1 | NOT_FOUND |  | an error, no result |
| get_cluster_info | notConfigured | F1 | 1 |  |  | clustering.not_indexed |
| get_cluster_info | list | F2 | 0 | CLEAN, ROWS |  | two clusters |
| get_cluster_info | empty | F2_EMPTY | 1 | ZERO |  | no clusters |
| get_cluster_info | byArtifact | F2 | 2 |  |  | cluster present |
| get_cluster_info | page1 | F2 | 0 | PAGE |  | clusters |
| get_cluster_info | lastPage | F2 | 0 | LAST |  | clusters |
| get_cluster_info | unknownArtifact | F2 | 1 | DIAG, NOT_FOUND |  | clustering.artifact_not_found |
| get_code_fragment | method | F1 | 0 | CLEAN |  | content present |
| get_code_fragment | badEvidence | F1 | 1 |  |  | fragment.evidence_index_out_of_range |
| get_code_fragment | notFound | F1 | 1 | NOT_FOUND |  | fragment.artifact_not_found |
| get_code_fragment | unbound | F0 | 1 | NOT_FOUND |  | fragment.artifact_not_found |
| get_plugin_info | roster | F1 | 0 | CLEAN, ROWS |  | plugins present |
| get_plugin_info | tools | F1 | 0 | ZERO |  | no plugins key |
| get_plugin_info | docs | F1 | 0 |  |  | sectionId echoed |
| get_plugin_info | unknownPlugin | F1 | 0 | NOT_FOUND |  | found false |
| get_plugin_info | discoveryFailure | STALE_PLUGIN | 0 | DIAG |  | plugin.discovery_failed |
| get_test_coverage | covered | COVERAGE | 0 | PAGE, ROWS |  | status ok |
| get_test_coverage | uncovered | F1 | 0 | DIAG, LAST, ZERO |  | test_coverage.no_entries |
| get_test_coverage | notFound | F1 | 0 | CLEAN, NOT_FOUND |  | unknown coverage subject |
| get_test_coverage | deferral | F1 | 1 |  |  | deferred |
| get_test_coverage | directFailure | F1 | 0 | NOT_FOUND |  | no handle on failure |
| get_test_coverage | detail-summary | F1 | 0 |  | detailLevel=summary | not deferred |
| get_test_coverage | detail-standard | F1 | 0 |  | detailLevel=standard | not deferred |
| get_test_coverage | detail-full | F1 | 0 |  | detailLevel=full | not deferred |
| get_tool_docs | all | F1 | 0 |  | section=all | toolName present |
| get_tool_docs | params | F1 | 1 |  | section=params | schema object |
| get_tool_docs | output | F1 | 1 |  | section=output | schema object |
| get_tool_docs | manual | F1 | 2 |  | section=manual | a string |
| get_tool_docs | examples | F1 | 3 |  | section=examples | an array |
| get_tool_docs | catalog | F1 | 4 |  | section=catalog | an object |
| get_tool_docs | workflows | F1 | 4 |  | section=workflows | an object |
| get_tool_docs | routing | F1 | 0 |  | section=routing | an object |
| get_tool_docs | unknownTool | F1 | 5 |  |  | invalid_parameters |
| impact | rows | F1 | 0 | DIAG, ROWS |  | impact.member_rollup |
| impact | clean | F1 | 0 | CLEAN, ROWS |  | method origin |
| impact | honestZero | F1 | 0 | DIAG, ZERO |  | impact.no_dependents |
| impact | notFound | F1 | 0 | DIAG, NOT_FOUND |  | impact.artifact_not_found |
| impact | page1 | F1 | 0 | PAGE |  | origin |
| impact | lastPage | F1 | 0 | LAST |  | origin |
| impact | detail-summary | F1 | 0 |  | detailLevel=summary | not deferred |
| impact | detail-standard | F1 | 0 |  | detailLevel=standard | not deferred |
| impact | detail-full | F1 | 0 |  | detailLevel=full | not deferred |
| impact | deferral | F1 | 1 |  |  | deferred |
| impact | refusal | CAPPED | 2 |  |  | envelope_too_large |
| manage_project_index | inspect | F1 | 0 | CLEAN | action=inspect | state SUCCEEDED |
| manage_project_index | inspectVerbose | F1 | 0 | DIAG |  | state SUCCEEDED |
| manage_project_index | diagnose | F1 | 1 |  | action=diagnose | recoveryHintTypes |
| manage_snapshot | export | F1 | 0 | CLEAN | action=export | ok true |
| query_graph | rows | F1 | 0 | CLEAN, ROWS |  | expansionCount |
| query_graph | zero | F1 | 0 | ZERO |  | no nodes |
| query_graph | direction-outgoing | F1 | 0 |  | direction=outgoing | expansionCount |
| query_graph | direction-incoming | F1 | 0 |  | direction=incoming | expansionCount |
| query_graph | direction-both | F1 | 0 |  | direction=both | expansionCount |
| query_graph | groupBy-kind | F1 | 0 |  | groupBy=kind | buckets |
| query_graph | groupBy-edge-type | F1 | 0 |  | groupBy=edge-type | buckets |
| query_graph | clamped | F1 | 0 | DIAG |  | graph_query.clamped |
| query_graph | notFound | F1 | 1 | NOT_FOUND |  | graph_query.artifact_not_found |
| query_graph | refusal | CAPPED | 2 |  |  | query_graph.delivery_refused |
| quality_report | default | F1 | 0 | ROWS |  | linkResolution available |
| quality_report | noJava | F1 | 0 | ZERO |  | zero production LOC, linkResolution unavailable |
| read_cached_result | delivery-summary | F1 | 2 |  | delivery=summary | impact payload |
| read_cached_result | delivery-standard | F1 | 2 |  | delivery=standard | impact payload |
| read_cached_result | delivery-full | F1 | 2 |  | delivery=full | impact payload |
| read_cached_result | negativeSearch | F1 | 1 |  |  | find_unreferenced payload |
| read_cached_result | notFound | F1 | 0 | NOT_FOUND |  | status not_found |
| recommend_tests | tested | COVERAGE | 0 | ROWS |  | status ok |
| recommend_tests | untested | F1 | 0 | ZERO |  | status ok |
| recommend_tests | notFound | F1 | 0 | NOT_FOUND |  | gap not-indexed |
| recommend_tests | deferral | F1 | 1 |  |  | deferred |
| resolve_symbol | unique | F1 | 0 | CLEAN |  | unique present |
| resolve_symbol | ambiguous | PRIVATE | 1 |  |  | candidates present |
| resolve_symbol | none | F1 | 2 | DIAG, NOT_FOUND |  | noExactMatch |
| resolve_symbol | unbound | F0 | 3 |  |  | resolve.index_unavailable |
| search_artifacts | rows | F1 | 0 | DIAG, ROWS |  | subject_seed.applied |
| search_artifacts | plain | F1 | 0 | CLEAN |  | generationId |
| search_artifacts | zero | F1 | 0 | ZERO |  | retrieval.no_results |
| search_artifacts | groupBy-file | F1 | 0 |  | groupBy=file | files or data |
| search_artifacts | groupBy-none | F1 | 0 |  | groupBy=none | files or data |
| search_artifacts | minConfidence-EXACT | F1 | 0 |  | minConfidence=EXACT | generationId |
| search_artifacts | minConfidence-MANUAL | F1 | 0 |  | minConfidence=MANUAL | generationId |
| search_artifacts | minConfidence-INFERRED | F1 | 0 |  | minConfidence=INFERRED | generationId |
| search_artifacts | minConfidence-HEURISTIC | F1 | 0 |  | minConfidence=HEURISTIC | generationId |
| search_artifacts | testScope-PROD | F1 | 0 |  | testScope=PROD | generationId |
| search_artifacts | testScope-TEST | F1 | 0 |  | testScope=TEST | generationId |
| search_artifacts | testScope-ANY | F1 | 0 |  | testScope=ANY | generationId |
| search_artifacts | page1 | F1 | 0 | PAGE |  | generationId |
| search_artifacts | lastPage | F1 | 0 | LAST |  | generationId |
| search_artifacts | detail-summary | F1 | 0 |  | detailLevel=summary | not deferred |
| search_artifacts | detail-standard | F1 | 0 |  | detailLevel=standard | not deferred |
| search_artifacts | detail-full | F1 | 0 |  | detailLevel=full | not deferred |
| search_artifacts | deferral | F1 | 1 |  |  | deferred |
| search_source | hits | F1 | 0 | CLEAN, ROWS |  | total |
| search_source | zero | F1 | 0 | DIAG, ZERO |  | total 0 |
| search_source | page1 | F1 | 0 | PAGE |  | returned 1 |
| search_source | lastPage | F1 | 0 | LAST |  | total |
| search_source | detail-summary | F1 | 0 |  | detailLevel=summary | not deferred |
| search_source | detail-standard | F1 | 0 |  | detailLevel=standard | not deferred |
| search_source | detail-full | F1 | 0 |  | detailLevel=full | not deferred |
| search_source | deferral | F1 | 1 |  |  | deferred |
| structural_search | rows | F1 | 0 | CLEAN, ROWS |  | generationId |
| structural_search | zero | F1 | 0 | ZERO |  | generationId |
| structural_search | leadingWildcard | F1 | 0 | DIAG |  | structural_search.leading_wildcard_scan |
| structural_search | page1 | F1 | 0 | PAGE |  | generationId |
| structural_search | lastPage | F1 | 0 | LAST |  | generationId |
| structural_search | detail-summary | F1 | 0 |  | detailLevel=summary | not deferred |
| structural_search | detail-standard | F1 | 0 |  | detailLevel=standard | not deferred |
| structural_search | detail-full | F1 | 0 |  | detailLevel=full | not deferred |
| trace_boundary_flow | nonEntrypoint | F1 | 3 | NOT_FOUND |  | entrypoint.no_match |
| trace_boundary_flow | notFound | F1 | 3 | NOT_FOUND |  | entrypoint.no_match |
| trace_boundary_flow | bounded | CAPPED | 4 |  |  | retrieval.response_truncated: not even the first key fits under 250 bytes |
| trace_boundary_flow | deferral | F1 | 1 |  |  | deferred |
| trace_boundary_flow | forwardPage1 | BOUNDARY | 0 | DIAG, PAGE, ROWS |  | the route resolves to OwnerController#find(long) and pages |
| trace_boundary_flow | forwardLastPage | BOUNDARY | 0 | LAST |  | the continued page ends the trace with its table hop and covering test |
| trace_boundary_flow | forwardClean | BOUNDARY | 0 | CLEAN |  | resolved with no method filter: no diagnostic |
| trace_boundary_flow | forwardNoPersistence | BOUNDARY | 0 | DIAG |  | entrypoint.no_persistence_hop |
| trace_boundary_flow | forwardAuditPage1 | BOUNDARY | 0 |  |  | the audit route resolves to OwnerController#audit(long) and pages |
| trace_boundary_flow | forwardTestsOnlyPage | BOUNDARY | 3 |  |  | a continued page of covering tests only, with no family row and no diagnostic |
| trace_boundary_flow | forwardUnresolved | BOUNDARY | 0 |  |  | an unresolved candidate: unresolvedReason, no handler |
| trace_boundary_flow | reverseResolved | BOUNDARY | 2 |  |  | owners: the JPA entity and a READ and a WRITE statement |
| trace_boundary_flow | forwardBudgetPage1 | BOUNDARY | 0 |  |  | a 2500-byte budget serves more than one and fewer than 20 rows, then a cursor |
| trace_boundary_flow | forwardBudgetOneRow | BOUNDARY | 0 |  |  | entrypoint.page_budget_exceeded {maxResponseSize: 200, offset: 0} on a one-row page |
| trace_boundary_flow | reverseBudgetOneRow | BOUNDARY | 2 |  |  | table.page_budget_exceeded {maxResponseSize: 200, offset: 0} on a one-row page |
| trace_boundary_flow | entrypointNoMatch | BOUNDARY | 3 | NOT_FOUND, ZERO |  | entrypoint.no_match |
| trace_boundary_flow | methodFilterRemovedAll | BOUNDARY | 3 | ZERO |  | entrypoint.method_filter_removed_all |
| trace_boundary_flow | tableNoMatch | BOUNDARY | 3 | NOT_FOUND |  | table.no_match |
| trace_boundary_flow | tableNoRows | BOUNDARY | 3 | ZERO |  | table.no_readers_writers |
| trace_boundary_flow | forwardDeferral | BOUNDARY | 1 |  |  | deferred |
| trace_boundary_flow | reverseDeferral | BOUNDARY | 1 |  |  | deferred |
| read_cached_result | delivery-trace_boundary_flow-forward | BOUNDARY | 2 |  |  | the forward trace of OwnerController#find(long) |
| read_cached_result | delivery-trace_boundary_flow-reverse | BOUNDARY | 2 |  |  | the reverse trace of owners |
| traverse | rows | F1 | 0 | CLEAN, ROWS |  | generationId |
| traverse | zero | F1 | 0 | ZERO |  | whyNot present |
| traverse | notFound | F1 | 0 | NOT_FOUND |  | whyNot missing_endpoint |
| traverse | direction-forward | F1 | 0 |  | direction=forward | generationId |
| traverse | direction-reverse | F1 | 0 |  | direction=reverse | generationId |
| traverse | direction-both | F1 | 0 |  | direction=both | generationId |
| traverse | indexing | INDEXING | 0 | DIAG |  | index.indexing_in_progress |
| traverse | deferral | F1 | 1 |  |  | deferred |
| validate_refactoring | changeType-rename | F1 | 0 |  | changeType=rename | overall present |
| validate_refactoring | changeType-delete | F1 | 0 |  | changeType=delete | overall present |
| validate_refactoring | changeType-move | F1 | 0 |  | changeType=move | overall present |
| validate_refactoring | changeType-signature-change | F1 | 0 |  | changeType=signature-change | overall present |
| validate_refactoring | zero | F1 | 0 |  |  | overall present |
| validate_refactoring | recovery | F1 | 1 | NOT_FOUND |  | recoveryHint only |
| validate_refactoring | refusal | COVERAGE | 2 |  |  | validate_refactoring.delivery_refused |
| read_cached_result | delivery-assemble_fix_context | F1 | 2 |  |  | an origin payload, not a control envelope |
| read_cached_result | delivery-assemble_related_context | F1 | 2 |  |  | an origin payload, not a control envelope |
| read_cached_result | delivery-describe_artifact_structure | F1 | 2 |  |  | an origin payload, not a control envelope |
| read_cached_result | delivery-explain_stack_trace | F1 | 2 |  |  | an origin payload, not a control envelope |
| read_cached_result | delivery-get_test_coverage | F1 | 2 |  |  | an origin payload, not a control envelope |
| read_cached_result | delivery-recommend_tests | F1 | 1 |  |  | an origin payload, not a control envelope |
| read_cached_result | delivery-search_artifacts | F1 | 2 |  |  | an origin payload, not a control envelope |
| read_cached_result | delivery-search_source | F1 | 2 |  |  | an origin payload, not a control envelope |
| read_cached_result | delivery-trace_boundary_flow | F1 | 2 | NOT_FOUND |  | entrypoint.no_match |
| read_cached_result | delivery-traverse | F1 | 2 |  |  | an origin payload, not a control envelope |
| assemble_fix_context | deferral-notFound | F1 | 1 |  |  | deferred |
| read_cached_result | delivery-assemble_fix_context-notFound | F1 | 2 | NOT_FOUND |  | fix_context.subject_not_found |
| describe_artifact_structure | deferral-notFound | F1 | 1 |  |  | deferred |
| read_cached_result | delivery-describe_artifact_structure-notFound | F1 | 2 | NOT_FOUND |  | artifact_structure.not_found |
| explain_stack_trace | deferral-notFound | F1 | 1 |  |  | deferred |
| read_cached_result | delivery-explain_stack_trace-notFound | F1 | 2 | NOT_FOUND |  | frame unmapped |
| impact | deferral-notFound | F1 | 1 |  |  | deferred |
| read_cached_result | delivery-impact-notFound | F1 | 2 | NOT_FOUND |  | impact.artifact_not_found |
| recommend_tests | deferral-notFound | F1 | 1 |  |  | deferred |
| read_cached_result | delivery-recommend_tests-notFound | F1 | 1 | NOT_FOUND |  | gap not-indexed |
| traverse | deferral-notFound | F1 | 1 |  |  | deferred |
| read_cached_result | delivery-traverse-notFound | F1 | 2 | NOT_FOUND |  | whyNot missing_endpoint |
| read_cached_result | delivery-assemble_fix_context-invalidBudget | F1 | 2 |  |  | validation.invalid_token_budget |
| manage_project_index | receiptsListing | PRIVATE | 2 |  | action=receipts | status OK |
| manage_project_index | receiptsLookup | PRIVATE | 2 |  |  | status IN_SCOPE |
| manage_project_index | receipts-too_large | PRIVATE | 2 |  | reason=too_large | status OK |
| manage_project_index | receipts-parse_failed | PRIVATE | 2 |  | reason=parse_failed | status OK |
| manage_project_index | receipts-unreadable | PRIVATE | 2 |  | reason=unreadable | status OK |
| manage_project_index | receipts-other | PRIVATE | 2 |  | reason=other | status OK |
| manage_project_index | receiptsRefusal | PRIVATE | 3 |  |  | index.receipt_path_outside_root |
| get_code_fragment | pastEof | PRIVATE | 0 | DIAG |  | fragment.range_out_of_bounds |
| manage_project_index | bind | PRIVATE | 0 |  | action=bind | state present |
| manage_snapshot | import | PRIVATE | 0 | DIAG | action=import | snapshot.imported |
| manage_project_index | reindex | PRIVATE | 0 |  | action=reindex | state present |

## Not applicable

| Obligation | Reason |
|---|---|
| assemble_fix_context/ROWS | its arrays (omitted, nextSteps, tierMembership) are packing metadata, not result rows; callers/callees are objects |
| assemble_fix_context/ZERO | as ROWS |
| detect_smells/CLEAN | every successful scan carries detect_smells.dangling.no_opt_in or .dropped_set_unavailable: the link.dangling pass runs on every scan, and no shipped plugin declares a reportWhenDropped link type (GraphSmellService#danglingFindings) |
| get_tool_docs/ROWS | documentation, not a result list: its arrays are schema fragments and examples |
| get_tool_docs/ZERO | as ROWS |
| manage_snapshot/ROWS | a file-operation result: its only arrays are diagnostics and diagnosticCodes, the codes of those same diagnostics |
| manage_snapshot/ZERO | as ROWS |
