package io.effective.retrieval.mcp.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Feature 532 (T006, plan D1, FR-002, FR-003a, FR-011): exact values and the exact stderr line per input. */
class IndexIsolationConfigTest {
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    @Test
    void anEmptyEnvironmentIsChildModeWithNoOptionsAndTheDefaultBudgetSilently() {
        IndexIsolationConfig config = IndexIsolationConfig.fromEnvironment(name -> null, err);

        assertThat(config).isEqualTo(new IndexIsolationConfig(IndexExecution.CHILD, List.of(), 7200));
        assertThat(stderr()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "on"})
    void emptyOrOnKeepsChildModeSilently(String value) {
        assertThat(config("ER_INDEX_ISOLATION", value).execution()).isEqualTo(IndexExecution.CHILD);
        assertThat(stderr()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"off", " OFF ", "Off"})
    void offInAnyCaseAndTrimmedRunsInProcessSilently(String value) {
        assertThat(config("ER_INDEX_ISOLATION", value).execution()).isEqualTo(IndexExecution.IN_PROCESS);
        assertThat(stderr()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "0", "nope"})
    void anUnrecognizedValueKeepsChildModeAndWarnsOnce(String value) {
        assertThat(config("ER_INDEX_ISOLATION", value).execution()).isEqualTo(IndexExecution.CHILD);
        assertThat(stderr()).isEqualTo("effective-retrieval: ER_INDEX_ISOLATION=" + value + " is not recognized; "
                + "index isolation stays on (set it to \"off\" to disable)" + System.lineSeparator());
    }

    @Test
    void aPositiveTimeoutIsUsedSilently() {
        assertThat(config("ER_INDEX_TIMEOUT_SECONDS", "600").timeoutSeconds()).isEqualTo(600);
        assertThat(stderr()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-5", "abc", "99999999999"})
    void anUnusableTimeoutKeepsTheDefaultAndWarnsOnce(String value) {
        assertThat(config("ER_INDEX_TIMEOUT_SECONDS", value).timeoutSeconds()).isEqualTo(7200);
        assertThat(stderr()).isEqualTo("effective-retrieval: ER_INDEX_TIMEOUT_SECONDS=" + value
                + " is not a positive integer; using 7200" + System.lineSeparator());
    }

    @Test
    void javaOptionsSplitOnAnyWhitespace() {
        assertThat(config("ER_INDEX_JAVA_OPTS", "  -Xmx2g\t-Dx=y  ").javaOptions())
                .containsExactly("-Xmx2g", "-Dx=y");
        assertThat(config("ER_INDEX_JAVA_OPTS", "   ").javaOptions()).isEmpty();
        assertThat(stderr()).isEmpty();
    }

    @Test
    void allThreeTogether() {
        Map<String, String> env = new HashMap<>();
        env.put("ER_INDEX_ISOLATION", "off");
        env.put("ER_INDEX_JAVA_OPTS", "-Xmx8g");
        env.put("ER_INDEX_TIMEOUT_SECONDS", "14400");

        assertThat(IndexIsolationConfig.fromEnvironment(env::get, err))
                .isEqualTo(new IndexIsolationConfig(IndexExecution.IN_PROCESS, List.of("-Xmx8g"), 14400));
    }

    private IndexIsolationConfig config(String name, String value) {
        return IndexIsolationConfig.fromEnvironment(key -> key.equals(name) ? value : null, err);
    }

    private String stderr() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }
}
