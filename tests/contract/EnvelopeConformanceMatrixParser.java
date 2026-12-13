package contract;

import fixtures.EnvelopeShapeFixtures.ContractFamily;
import fixtures.EnvelopeShapeFixtures.Expectation;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Line-iterator parser for the per-tool matrix in
 * {@code specs/030-<feature>-tool-trial/contracts/envelope-conformance-matrix.md}.
 *
 * <p>Anchors on the {@code ## Per-tool matrix} heading; reads pipe-delimited rows
 * until a blank line or the next {@code ##} heading. Rejects rows whose column
 * count does not match the header. Tolerant to surrounding whitespace, extra
 * dividers, and alignment.
 *
 * <p>Per the post-analyze C3 remediation: this is the strategy committed by
 * research.md Decision 3. A test-for-the-test
 * ({@code EnvelopeShapeMatrixParserTest}) exercises this parser against
 * intentionally-reformatted matrix samples.
 *
 * <p>Test scope only; per feature 030 spec adds zero production Java LOC.
 */
public final class EnvelopeConformanceMatrixParser {

    private static final String SECTION_HEADING = "## Per-tool matrix";

    /** Parses the canonical conformance matrix located at the standard path. */
    public static Map<String, Map<ContractFamily, Expectation>> parseCanonical() throws Exception {
        try (InputStream matrix = EnvelopeConformanceMatrixParser.class
                .getResourceAsStream("/fixtures/envelope-conformance-matrix.md")) {
            if (matrix == null) {
                throw new IllegalStateException("the canonical envelope matrix fixture is missing");
            }
            return parse(new String(matrix.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /** Parses an in-memory matrix string. Exposed for the parser test-for-the-test. */
    public static Map<String, Map<ContractFamily, Expectation>> parse(String content) {
        List<String> lines = content.lines().toList();
        int headingIndex = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).trim().equals(SECTION_HEADING)) {
                headingIndex = i;
                break;
            }
        }
        if (headingIndex < 0) {
            throw new IllegalStateException("matrix heading '" + SECTION_HEADING + "' not found");
        }

        List<List<String>> rows = new ArrayList<>();
        for (int i = headingIndex + 1; i < lines.size(); i++) {
            String raw = lines.get(i);
            String trimmed = raw.trim();
            if (trimmed.startsWith("##")) {
                break;
            }
            if (!trimmed.startsWith("|")) {
                continue;
            }
            List<String> cells = splitCells(trimmed);
            if (cells.isEmpty()) {
                continue;
            }
            if (cells.stream().allMatch(EnvelopeConformanceMatrixParser::isSeparatorCell)) {
                continue;
            }
            rows.add(cells);
        }

        if (rows.size() < 2) {
            throw new IllegalStateException("matrix table has fewer than 2 rows; expected header + data");
        }

        List<String> header = rows.get(0);
        int expectedColumns = header.size();
        // Header is: MCP tool | Schema | RC | RH | SDC | DS | TM | CH  => 8 cells
        if (expectedColumns != 8) {
            throw new IllegalStateException("matrix header expected 8 columns, got " + expectedColumns);
        }
        if (!header.get(0).equalsIgnoreCase("MCP tool")) {
            throw new IllegalStateException("matrix first column expected 'MCP tool', got '"
                    + header.get(0) + "'");
        }

        Map<String, Map<ContractFamily, Expectation>> result = new LinkedHashMap<>();
        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            if (row.size() != expectedColumns) {
                throw new IllegalStateException(
                        "matrix row " + r + " has " + row.size() + " cells, expected " + expectedColumns);
            }
            String tool = stripBackticks(row.get(0));
            Map<ContractFamily, Expectation> familyRow = new LinkedHashMap<>();
            familyRow.put(ContractFamily.RC,
                    parseExpectation(row.get(2)));
            familyRow.put(ContractFamily.RH,
                    parseExpectation(row.get(3)));
            familyRow.put(ContractFamily.SDC,
                    parseExpectation(row.get(4)));
            familyRow.put(ContractFamily.DS,
                    parseExpectation(row.get(5)));
            familyRow.put(ContractFamily.TM,
                    parseExpectation(row.get(6)));
            familyRow.put(ContractFamily.CH,
                    parseExpectation(row.get(7)));
            result.put(tool, Collections.unmodifiableMap(familyRow));
        }
        return Collections.unmodifiableMap(result);
    }

    private static List<String> splitCells(String row) {
        // Markdown pipe table: ignore leading/trailing pipe, split on |, trim each cell.
        String body = row;
        if (body.startsWith("|")) {
            body = body.substring(1);
        }
        if (body.endsWith("|")) {
            body = body.substring(0, body.length() - 1);
        }
        List<String> out = new ArrayList<>();
        for (String cell : body.split("\\|", -1)) {
            out.add(cell.trim());
        }
        return out;
    }

    private static boolean isSeparatorCell(String cell) {
        String stripped = cell.replace(":", "").replace(" ", "").replace("-", "");
        return stripped.isEmpty() && !cell.isEmpty();
    }

    private static String stripBackticks(String cell) {
        String value = cell;
        if (value.startsWith("`") && value.endsWith("`") && value.length() >= 2) {
            value = value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static Expectation parseExpectation(String cell) {
        String stripped = cell;
        int spaceIndex = stripped.indexOf(' ');
        if (spaceIndex > 0) {
            stripped = stripped.substring(0, spaceIndex);
        }
        return switch (stripped) {
            case "M-schema" -> Expectation.M_SCHEMA;
            case "M-when-applicable" -> Expectation.M_WHEN_APPLICABLE;
            case "O" -> Expectation.OPTIONAL;
            case "N/A" -> Expectation.NOT_APPLICABLE;
            default -> throw new IllegalStateException("unknown expectation cell value: '" + cell + "'");
        };
    }

    private EnvelopeConformanceMatrixParser() {
        // utility
    }
}
