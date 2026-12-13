package com.example.chain;

import java.util.List;
import java.util.Map;

/**
 * Feature 170 (US6/FR-015) augmentation — GROUND-TRUTH INPUT, not behavior under test, not LOC-counted.
 *
 * <p>{@code getDocuments} / {@code markRead} declare method names that EXACTLY equal the
 * {@code DocumentMapper.xml} statement ids so the {@code DoNotRenameRule} by-name binding holds (the
 * java-source plugin emits a {@code java.method} + a {@code declares} edge from this class; the existing
 * {@code class.implements_statement} link the rule walks is already present from the XML mapper).
 * {@code touch} is the UNBOUND negative control — it shares the declaring class (so the {@code declares}
 * join succeeds) but has NO matching {@code mybatis.statement} id, so {@code statementId == name} fails
 * and no constraint is emitted. The class FQN {@code com.example.chain.DocumentDao} (the mapper
 * namespace) is unchanged.
 */
public class DocumentDao {

    public List<Map<String, Object>> getDocuments() {
        return List.of();
    }

    public void markRead(long id) {
    }

    public void touch() {
    }
}
