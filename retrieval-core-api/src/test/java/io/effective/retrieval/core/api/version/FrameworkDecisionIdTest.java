package io.effective.retrieval.core.api.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class FrameworkDecisionIdTest {

    @Test
    void rendersTheFiveSegmentGrammarWithFileScope() {
        String id = FrameworkDecisionId.of("jpa-hibernate", "jakarta-persistence", "persistence-api",
                VersionScope.ScopeType.FILE, "src/main/java/com/acme/Patient.java");
        assertEquals("jpa-hibernate:jakarta-persistence:persistence-api:file:"
                + "src/main/java/com/acme/Patient.java", id);
    }

    @Test
    void rendersScopeTypeCamelCase() {
        assertEquals("p:f:a:project:.",
                FrameworkDecisionId.of("p", "f", "a", VersionScope.ScopeType.PROJECT, "."));
        assertEquals("p:f:a:sourceRoot:java.source",
                FrameworkDecisionId.of("p", "f", "a", VersionScope.ScopeType.SOURCE_ROOT, "java.source"));
        assertEquals("p:f:a:path:src/main",
                FrameworkDecisionId.of("p", "f", "a", VersionScope.ScopeType.PATH, "src/main"));
        assertEquals("p:f:a:file:A.java",
                FrameworkDecisionId.of("p", "f", "a", VersionScope.ScopeType.FILE, "A.java"));
    }

    @Test
    void rejectsColonInLeadingSegments() {
        assertThrows(IllegalArgumentException.class,
                () -> FrameworkDecisionId.of("jpa:hibernate", "f", "a", VersionScope.ScopeType.FILE, "A.java"));
        assertThrows(IllegalArgumentException.class,
                () -> FrameworkDecisionId.of("p", "jakarta:persistence", "a", VersionScope.ScopeType.FILE, "A.java"));
        assertThrows(IllegalArgumentException.class,
                () -> FrameworkDecisionId.of("p", "f", "persistence:api", VersionScope.ScopeType.FILE, "A.java"));
    }

    @Test
    void rejectsBlankLeadingSegments() {
        assertThrows(IllegalArgumentException.class,
                () -> FrameworkDecisionId.of("", "f", "a", VersionScope.ScopeType.FILE, "A.java"));
        assertThrows(IllegalArgumentException.class,
                () -> FrameworkDecisionId.of("p", "  ", "a", VersionScope.ScopeType.FILE, "A.java"));
        assertThrows(IllegalArgumentException.class,
                () -> FrameworkDecisionId.of("p", "f", null, VersionScope.ScopeType.FILE, "A.java"));
    }

    @Test
    void rejectsNullScopeType() {
        assertThrows(IllegalArgumentException.class,
                () -> FrameworkDecisionId.of("p", "f", "a", null, "A.java"));
    }

    @Test
    void rejectsBlankScopeKey() {
        assertThrows(IllegalArgumentException.class,
                () -> FrameworkDecisionId.of("p", "f", "a", VersionScope.ScopeType.FILE, "   "));
    }

    @Test
    void rejectsAbsoluteScopeKey() {
        assertThrows(IllegalArgumentException.class,
                () -> FrameworkDecisionId.of("p", "f", "a", VersionScope.ScopeType.FILE, "/abs/A.java"));
    }

    /**
     * Boundary: a scopeKey whose relpath contains internal spaces and non-ASCII (unicode) characters is
     * carried verbatim into the assembled id (only leading {@code /} is rejected, only outer whitespace
     * trimmed). The id parses back by the first four {@code :} to the exact key, so a decision over such
     * a file round-trips losslessly.
     */
    @Test
    void preservesInternalSpacesAndUnicodeInScopeKeyVerbatim() {
        String key = "src/main/java/com/acmé/My Entity.java";
        String id = FrameworkDecisionId.of("jpa-hibernate", "jakarta-persistence", "persistence-api",
                VersionScope.ScopeType.FILE, key);
        assertEquals("jpa-hibernate:jakarta-persistence:persistence-api:file:"
                + "src/main/java/com/acmé/My Entity.java", id);
        assertEquals(key, id.split(":", 5)[4]);
    }

    @Test
    void preservesWindowsScopeKeyContainingColonAsRestAfterFourColons() {
        // A Windows-style scopeKey may itself contain ':'; it is the entire rest after the first four ':'.
        String windowsKey = "C:/work/A.java";
        String id = FrameworkDecisionId.of("p", "f", "a", VersionScope.ScopeType.FILE, windowsKey);
        assertEquals("p:f:a:file:C:/work/A.java", id);
        // Parse-by-first-four-colons recovers the key verbatim including its ':'.
        String[] parts = id.split(":", 5);
        assertEquals("p", parts[0]);
        assertEquals("f", parts[1]);
        assertEquals("a", parts[2]);
        assertEquals("file", parts[3]);
        assertEquals("C:/work/A.java", parts[4]);
    }
}
