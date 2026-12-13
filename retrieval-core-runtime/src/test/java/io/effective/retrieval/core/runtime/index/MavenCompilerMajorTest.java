package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (FR-001, D5): {@link MavenProjectRootDetector#mavenCompilerMajor(Path)} — the MAVEN tier of
 * the language-level resolver. Covers each detection branch with exact expected majors:
 * <ul>
 *   <li>Tier A {@code <properties>} precedence release &gt; source &gt; target;</li>
 *   <li>Tier B {@code maven-compiler-plugin <configuration>} when properties are absent;</li>
 *   <li>{@code ${prop}} placeholder resolution in both tiers;</li>
 *   <li>legacy {@code 1.8} token → 8;</li>
 *   <li>absent pom / no compiler signal / malformed pom → empty (resolver falls through).</li>
 * </ul>
 */
class MavenCompilerMajorTest {

    private final MavenProjectRootDetector detector = new MavenProjectRootDetector();

    private Path writePom(Path dir, String body) throws IOException {
        Path pom = dir.resolve("pom.xml");
        Files.writeString(pom, "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n"
                + "<modelVersion>4.0.0</modelVersion>\n"
                + "<groupId>g</groupId><artifactId>a</artifactId><version>1</version>\n"
                + body + "\n</project>\n");
        return dir;
    }

    @Test
    void readsCompilerReleaseFromProperties(@TempDir Path dir) throws IOException {
        writePom(dir, "<properties><maven.compiler.release>21</maven.compiler.release></properties>");
        assertThat(detector.mavenCompilerMajor(dir)).contains(21);
    }

    @Test
    void releasePropertyWinsOverSourceAndTarget(@TempDir Path dir) throws IOException {
        writePom(dir, "<properties>"
                + "<maven.compiler.release>21</maven.compiler.release>"
                + "<maven.compiler.source>11</maven.compiler.source>"
                + "<maven.compiler.target>11</maven.compiler.target>"
                + "</properties>");
        // release has highest precedence in tier A.
        assertThat(detector.mavenCompilerMajor(dir)).contains(21);
    }

    @Test
    void sourcePropertyUsedWhenReleaseAbsentAndWinsOverTarget(@TempDir Path dir) throws IOException {
        writePom(dir, "<properties>"
                + "<maven.compiler.source>17</maven.compiler.source>"
                + "<maven.compiler.target>11</maven.compiler.target>"
                + "</properties>");
        assertThat(detector.mavenCompilerMajor(dir)).contains(17);
    }

    @Test
    void targetPropertyUsedWhenReleaseAndSourceAbsent(@TempDir Path dir) throws IOException {
        writePom(dir, "<properties><maven.compiler.target>8</maven.compiler.target></properties>");
        assertThat(detector.mavenCompilerMajor(dir)).contains(8);
    }

    @Test
    void legacyOnePointEightSourceTokenResolvesToEight(@TempDir Path dir) throws IOException {
        writePom(dir, "<properties><maven.compiler.source>1.8</maven.compiler.source></properties>");
        assertThat(detector.mavenCompilerMajor(dir)).contains(8);
    }

    @Test
    void readsCompilerLevelFromPluginConfigurationWhenPropertiesAbsent(@TempDir Path dir) throws IOException {
        writePom(dir, "<build><plugins><plugin>"
                + "<artifactId>maven-compiler-plugin</artifactId>"
                + "<configuration><release>23</release></configuration>"
                + "</plugin></plugins></build>");
        // Tier B: plugin configuration is consulted when no <properties> compiler key is present.
        assertThat(detector.mavenCompilerMajor(dir)).contains(23);
    }

    @Test
    void pluginConfigurationSourceUsedWhenReleaseAbsentInPlugin(@TempDir Path dir) throws IOException {
        writePom(dir, "<build><plugins><plugin>"
                + "<artifactId>maven-compiler-plugin</artifactId>"
                + "<configuration><source>17</source><target>17</target></configuration>"
                + "</plugin></plugins></build>");
        assertThat(detector.mavenCompilerMajor(dir)).contains(17);
    }

    @Test
    void propertiesTierWinsOverPluginConfiguration(@TempDir Path dir) throws IOException {
        writePom(dir, "<properties><maven.compiler.release>21</maven.compiler.release></properties>"
                + "<build><plugins><plugin>"
                + "<artifactId>maven-compiler-plugin</artifactId>"
                + "<configuration><release>11</release></configuration>"
                + "</plugin></plugins></build>");
        // Tier A (properties) is consulted before tier B (plugin), so 21 wins.
        assertThat(detector.mavenCompilerMajor(dir)).contains(21);
    }

    @Test
    void placeholderInPropertiesTierIsNotResolvedAndFallsThrough(@TempDir Path dir) throws IOException {
        // Behavioral pin: the PROPERTIES tier reads the raw value WITHOUT placeholder resolution (only the
        // plugin-configuration tier resolves ${prop}). A property whose only compiler value is a
        // placeholder therefore yields no major from tier A; with nothing else present the result is empty.
        writePom(dir, "<properties>"
                + "<java.version>21</java.version>"
                + "<maven.compiler.release>${java.version}</maven.compiler.release>"
                + "</properties>");
        assertThat(detector.mavenCompilerMajor(dir)).isEmpty();
    }

    @Test
    void placeholderInPropertiesFallsThroughToPluginConfigResolution(@TempDir Path dir) throws IOException {
        // When the properties tier holds only an unresolved placeholder but the plugin config holds a
        // resolvable one, the plugin (tier B) supplies the major.
        writePom(dir, "<properties>"
                + "<java.version>21</java.version>"
                + "<maven.compiler.release>${java.version}</maven.compiler.release>"
                + "</properties>"
                + "<build><plugins><plugin>"
                + "<artifactId>maven-compiler-plugin</artifactId>"
                + "<configuration><release>${java.version}</release></configuration>"
                + "</plugin></plugins></build>");
        assertThat(detector.mavenCompilerMajor(dir)).contains(21);
    }

    @Test
    void resolvesPlaceholderInPluginConfiguration(@TempDir Path dir) throws IOException {
        writePom(dir, "<properties><jdk>17</jdk></properties>"
                + "<build><plugins><plugin>"
                + "<artifactId>maven-compiler-plugin</artifactId>"
                + "<configuration><release>${jdk}</release></configuration>"
                + "</plugin></plugins></build>");
        assertThat(detector.mavenCompilerMajor(dir)).contains(17);
    }

    @Test
    void unresolvablePlaceholderInPropertiesYieldsEmpty(@TempDir Path dir) throws IOException {
        writePom(dir, "<properties>"
                + "<maven.compiler.release>${missing.prop}</maven.compiler.release>"
                + "</properties>");
        // No matching property => the value stays a placeholder, parses to no major.
        assertThat(detector.mavenCompilerMajor(dir)).isEmpty();
    }

    @Test
    void nonCompilerPluginIsIgnored(@TempDir Path dir) throws IOException {
        writePom(dir, "<build><plugins><plugin>"
                + "<artifactId>maven-surefire-plugin</artifactId>"
                + "<configuration><release>21</release></configuration>"
                + "</plugin></plugins></build>");
        // The release element under a NON-compiler plugin must not be read.
        assertThat(detector.mavenCompilerMajor(dir)).isEmpty();
    }

    @Test
    void noCompilerSignalYieldsEmpty(@TempDir Path dir) throws IOException {
        writePom(dir, "<properties><unrelated>x</unrelated></properties>");
        assertThat(detector.mavenCompilerMajor(dir)).isEmpty();
    }

    @Test
    void absentPomYieldsEmpty(@TempDir Path dir) {
        // No pom.xml in the dir at all.
        assertThat(detector.mavenCompilerMajor(dir)).isEmpty();
    }

    @Test
    void nullProjectRootYieldsEmpty() {
        assertThat(detector.mavenCompilerMajor(null)).isEmpty();
    }

    @Test
    void malformedPomYieldsEmptyNotThrows(@TempDir Path dir) throws IOException {
        // Not well-formed XML: the secure-DOM parse fails and the method returns empty (resolver falls
        // through to the runtime-JDK tier), it does NOT propagate the SAXException.
        Files.writeString(dir.resolve("pom.xml"), "<project><properties><maven.compiler.release>21");
        assertThat(detector.mavenCompilerMajor(dir)).isEmpty();
    }

    @Test
    void nonNumericCompilerValueYieldsEmpty(@TempDir Path dir) throws IOException {
        writePom(dir, "<properties><maven.compiler.release>lts</maven.compiler.release></properties>");
        assertThat(detector.mavenCompilerMajor(dir)).isEmpty();
    }

    @Test
    void compilerMajorTokenParsingIsExact() {
        // The shared token parser: plain, legacy 1.N, and rejection cases.
        assertThat(MavenProjectRootDetector.compilerMajor("21")).contains(21);
        assertThat(MavenProjectRootDetector.compilerMajor(" 17 ")).contains(17);
        assertThat(MavenProjectRootDetector.compilerMajor("1.8")).contains(8);
        assertThat(MavenProjectRootDetector.compilerMajor("1.6")).contains(6);
        assertThat(MavenProjectRootDetector.compilerMajor(null)).isEmpty();
        assertThat(MavenProjectRootDetector.compilerMajor("")).isEmpty();
        assertThat(MavenProjectRootDetector.compilerMajor("   ")).isEmpty();
        assertThat(MavenProjectRootDetector.compilerMajor("0")).isEmpty();
        assertThat(MavenProjectRootDetector.compilerMajor("eleven")).isEmpty();
    }

    @Test
    void emptyPropertyValueDoesNotCountAsSignal(@TempDir Path dir) throws IOException {
        // A blank release falls through to source; both blank => empty.
        Optional<Integer> none = detector.mavenCompilerMajor(
                writePom(dir, "<properties>"
                        + "<maven.compiler.release> </maven.compiler.release>"
                        + "<maven.compiler.source></maven.compiler.source>"
                        + "</properties>"));
        assertThat(none).isEmpty();
    }
}
