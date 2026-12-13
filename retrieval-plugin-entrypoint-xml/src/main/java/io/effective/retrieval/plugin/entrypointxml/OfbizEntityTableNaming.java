package io.effective.retrieval.plugin.entrypointxml;

/**
 * Feature 263 (D-1a-iii, FR-002) — the REPLICATED OFBiz {@code ModelUtil.javaNameToDbName} derivation: an
 * entity name (PascalCase, e.g. {@code OrderHeader}) maps to its physical table name ({@code ORDER_HEADER}).
 *
 * <p>This is a byte-for-byte replica of feature 256's {@code OfbizTableIdentity.javaNameToDbName}, replicated
 * here because entrypoint-xml MUST NOT import the ofbiz-entity plugin (Principle I — a different plugin). A
 * cross-plugin parity contract test ({@code DbTableIdParityContractTest} in {@code retrieval-tests}, which can
 * see both plugins) asserts the two derivations cannot silently diverge; the non-dangling guard in
 * {@link EntrypointXmlWritesTableLinkExtractor} turns any real divergence (or an explicit
 * {@code <entity table-name>} override that the convention cannot derive) into an honest miss, never a wrong
 * link.
 */
public final class OfbizEntityTableNaming {

    private OfbizEntityTableNaming() {
    }

    /**
     * The OFBiz {@code ModelUtil.javaNameToDbName} convention: uppercase the first char, then insert
     * {@code _} before each subsequent uppercase char, all upper-cased
     * ({@code Party}→{@code PARTY}, {@code OrderHeader}→{@code ORDER_HEADER}). A null/empty name yields the
     * empty string (the non-dangling guard then suppresses any link).
     */
    public static String deriveTableName(String entityName) {
        if (entityName == null || entityName.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        // Upper-case the first char unconditionally (matches OFBiz ModelUtil — the first char is never
        // prefixed with '_').
        out.append(Character.toUpperCase(entityName.charAt(0)));
        for (int i = 1; i < entityName.length(); i++) {
            char c = entityName.charAt(i);
            if (Character.isUpperCase(c)) {
                out.append('_');
            }
            out.append(Character.toUpperCase(c));
        }
        return out.toString();
    }
}
