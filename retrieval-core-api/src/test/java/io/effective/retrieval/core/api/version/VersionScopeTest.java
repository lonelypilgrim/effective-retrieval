package io.effective.retrieval.core.api.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class VersionScopeTest {

    @Test
    void precedenceOrdersFileOverPathOverSourceRootOverProject() {
        assertEquals(3, new VersionScope(VersionScope.ScopeType.FILE, "src/main/java/A.java").precedence());
        assertEquals(2, new VersionScope(VersionScope.ScopeType.PATH, "src/main/java").precedence());
        assertEquals(1, new VersionScope(VersionScope.ScopeType.SOURCE_ROOT, "java.source").precedence());
        assertEquals(0, new VersionScope(VersionScope.ScopeType.PROJECT, ".").precedence());
    }

    @Test
    void precedenceIsStrictlyDescendingFileToProject() {
        int file = new VersionScope(VersionScope.ScopeType.FILE, "a").precedence();
        int path = new VersionScope(VersionScope.ScopeType.PATH, "a").precedence();
        int sourceRoot = new VersionScope(VersionScope.ScopeType.SOURCE_ROOT, "a").precedence();
        int project = new VersionScope(VersionScope.ScopeType.PROJECT, ".").precedence();
        assertTrue(file > path && path > sourceRoot && sourceRoot > project);
    }

    @Test
    void projectScopeKeyIsDot() {
        VersionScope scope = new VersionScope(VersionScope.ScopeType.PROJECT, ".");
        assertEquals(".", scope.scopeKey());
        assertEquals(VersionScope.ScopeType.PROJECT, scope.type());
    }

    @Test
    void fileScopeKeyIsForwardSlashNormalized() {
        VersionScope scope = new VersionScope(VersionScope.ScopeType.FILE, "src\\main\\java\\com\\acme\\Patient.java");
        assertEquals("src/main/java/com/acme/Patient.java", scope.scopeKey());
    }

    @Test
    void pathScopeKeyIsForwardSlashNormalized() {
        VersionScope scope = new VersionScope(VersionScope.ScopeType.PATH, "src\\main\\java");
        assertEquals("src/main/java", scope.scopeKey());
    }

    @Test
    void sourceRootScopeKeyIsKeptAsName() {
        VersionScope scope = new VersionScope(VersionScope.ScopeType.SOURCE_ROOT, "java.source");
        assertEquals("java.source", scope.scopeKey());
    }

    @Test
    void constructorRejectsAbsolutePath() {
        assertThrows(IllegalArgumentException.class,
                () -> new VersionScope(VersionScope.ScopeType.FILE, "/abs/path/A.java"));
        assertThrows(IllegalArgumentException.class,
                () -> new VersionScope(VersionScope.ScopeType.PATH, "C:\\abs\\path"));
    }

    @Test
    void constructorRejectsBlankScopeKey() {
        assertThrows(IllegalArgumentException.class,
                () -> new VersionScope(VersionScope.ScopeType.FILE, ""));
        assertThrows(IllegalArgumentException.class,
                () -> new VersionScope(VersionScope.ScopeType.PATH, "   "));
        assertThrows(IllegalArgumentException.class,
                () -> new VersionScope(VersionScope.ScopeType.SOURCE_ROOT, null));
    }

    @Test
    void constructorRejectsNullType() {
        assertThrows(IllegalArgumentException.class, () -> new VersionScope(null, "."));
    }

    /**
     * Boundary: a project-relative relpath whose path segments contain spaces and non-ASCII (unicode)
     * characters is preserved verbatim (only backslashes are normalized to forward slashes; only
     * leading/trailing whitespace is trimmed). Internal spaces and unicode are NOT stripped, so a
     * decision key over such a file remains stable and round-trippable.
     */
    @Test
    void fileScopeKeyPreservesInternalSpacesAndUnicodeVerbatim() {
        VersionScope scope = new VersionScope(VersionScope.ScopeType.FILE,
                "src\\main\\java\\com\\acmé\\My Entity.java");
        assertEquals("src/main/java/com/acmé/My Entity.java", scope.scopeKey());
    }
}
