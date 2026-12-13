package contract;

import fixtures.EnvelopeShapeFixtures.ContractFamily;
import fixtures.EnvelopeShapeFixtures.EnvelopeConformanceMatrix;
import fixtures.EnvelopeShapeFixtures.Expectation;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Test-for-the-test for {@link EnvelopeConformanceMatrixParser} (post-analyze C3
 * remediation per feature 030 analysis findings).
 *
 * <p>Exercises the parser against three intentionally-reformatted matrix samples
 * (extra alignment whitespace, extra blank rows, separator-only rows) and asserts
 * identical normalized output. Also exercises rejection paths for malformed input
 * so the parser fails loudly on drift instead of silently misparsing.
 */
class EnvelopeShapeMatrixParserTest {

    private static final String SAMPLE_BASE = """
            # Test Matrix Sample
            Some preamble.

            ## Per-tool matrix

            | MCP tool | Schema | RC | RH | SDC | DS | TM | CH |
            | --- | --- | --- | --- | --- | --- | --- | --- |
            | `search_artifacts` | `search_artifacts.schema.json` | M-schema | M-schema | M-when-applicable | M-when-applicable | M-schema | O |
            | `get_artifact` | `get_artifact.schema.json` | M-schema | O | N/A | M-when-applicable | M-schema | N/A |

            ## Next section
            """;

    private static final String SAMPLE_EXTRA_WHITESPACE = """
            # Test Matrix Sample
            Some preamble.

            ## Per-tool matrix

            |   MCP tool        |   Schema                        |    RC     |    RH     |    SDC               |    DS                |    TM     |    CH    |
            |   ---             |   ---                           |    ---    |    ---    |    ---               |    ---               |    ---    |    ---   |
            |   `search_artifacts` | `search_artifacts.schema.json` |   M-schema |  M-schema |  M-when-applicable   |  M-when-applicable   |  M-schema |  O      |
            |   `get_artifact`  |   `get_artifact.schema.json`    | M-schema  |    O      | N/A                  | M-when-applicable    | M-schema  | N/A     |

            ## Next section
            """;

    private static final String SAMPLE_EXTRA_SEPARATOR_ROWS = """
            # Test Matrix Sample

            ## Per-tool matrix

            | MCP tool | Schema | RC | RH | SDC | DS | TM | CH |
            |:---------|:-------|:---|:---|:----|:---|:---|:---|
            | `search_artifacts` | `search_artifacts.schema.json` | M-schema | M-schema | M-when-applicable | M-when-applicable | M-schema | O |
            |:---|:---|:---|:---|:---|:---|:---|:---|
            | `get_artifact` | `get_artifact.schema.json` | M-schema | O | N/A | M-when-applicable | M-schema | N/A |

            ## Next section
            """;

    @Test
    void parsesBaselineMatrix() {
        Map<String, Map<ContractFamily, Expectation>> parsed =
                EnvelopeConformanceMatrixParser.parse(SAMPLE_BASE);

        assertThat(parsed).containsOnlyKeys("search_artifacts", "get_artifact");
        assertThat(parsed.get("search_artifacts")).containsEntry(
                ContractFamily.RC,
                Expectation.M_SCHEMA);
        assertThat(parsed.get("search_artifacts")).containsEntry(
                ContractFamily.CH,
                Expectation.OPTIONAL);
        assertThat(parsed.get("get_artifact")).containsEntry(
                ContractFamily.SDC,
                Expectation.NOT_APPLICABLE);
        assertThat(parsed.get("get_artifact")).containsEntry(
                ContractFamily.DS,
                Expectation.M_WHEN_APPLICABLE);
    }

    @Test
    void normalizesExtraWhitespaceIdenticallyToBaseline() {
        Map<String, Map<ContractFamily, Expectation>> baseline =
                EnvelopeConformanceMatrixParser.parse(SAMPLE_BASE);
        Map<String, Map<ContractFamily, Expectation>> reformatted =
                EnvelopeConformanceMatrixParser.parse(SAMPLE_EXTRA_WHITESPACE);

        assertThat(reformatted).isEqualTo(baseline);
    }

    @Test
    void treatsExtraSeparatorRowsAsNonContent() {
        Map<String, Map<ContractFamily, Expectation>> baseline =
                EnvelopeConformanceMatrixParser.parse(SAMPLE_BASE);
        Map<String, Map<ContractFamily, Expectation>> reformatted =
                EnvelopeConformanceMatrixParser.parse(SAMPLE_EXTRA_SEPARATOR_ROWS);

        assertThat(reformatted).isEqualTo(baseline);
    }

    @Test
    void failsLoudlyOnMissingHeading() {
        String malformed = """
                # Test Matrix Sample
                No per-tool matrix section here.
                """;
        assertThatThrownBy(() -> EnvelopeConformanceMatrixParser.parse(malformed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("matrix heading");
    }

    @Test
    void failsLoudlyOnWrongHeaderColumnCount() {
        String malformed = """
                ## Per-tool matrix

                | MCP tool | RC | RH |
                | --- | --- | --- |
                | `search_artifacts` | M-schema | M-schema |
                """;
        assertThatThrownBy(() -> EnvelopeConformanceMatrixParser.parse(malformed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("8 columns");
    }

    @Test
    void failsLoudlyOnUnknownExpectationToken() {
        String malformed = """
                ## Per-tool matrix

                | MCP tool | Schema | RC | RH | SDC | DS | TM | CH |
                | --- | --- | --- | --- | --- | --- | --- | --- |
                | `search_artifacts` | `s.json` | BOGUS | M-schema | M-when-applicable | M-when-applicable | M-schema | O |
                """;
        assertThatThrownBy(() -> EnvelopeConformanceMatrixParser.parse(malformed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("BOGUS");
    }

    @Test
    void parsesCanonicalMatrixWithActiveGatewayToolRows() throws Exception {
        Map<String, Map<ContractFamily, Expectation>> parsed =
                EnvelopeConformanceMatrixParser.parseCanonical();

        // Feature 267: the retired workflow-recommendation row was removed from the canonical matrix → 12.
        assertThat(parsed).hasSize(12);
        assertThat(parsed.keySet()).containsExactlyElementsOf(EnvelopeConformanceMatrix.TOOLS);
    }
}
