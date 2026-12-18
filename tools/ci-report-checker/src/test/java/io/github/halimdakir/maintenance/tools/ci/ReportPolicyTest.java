package io.github.halimdakir.maintenance.tools.ci;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.github.halimdakir.maintenance.tools.ci.ReportPolicy.Source.PYTEST;
import static io.github.halimdakir.maintenance.tools.ci.ReportPolicy.Source.SUREFIRE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReportPolicyTest {
    private static final String PASS = "<testcase name='passed'/>";
    private static final String REPLAY = "tests/evaluation/test_ticket_lookup_replay.py";
    private static final String REASON = "Creating symlinks requires Windows Developer Mode or permission.";
    private static final String SKIP = """
            <testcase name="test_run_root_rejects_linked_directory">
              <skipped type="pytest.skip" message="%s">%s:197: %s</skipped>
            </testcase>
            """.formatted(REASON, REPLAY, REASON);

    @TempDir Path workspace;

    private ReportPolicy.Counts check(String xml, ReportPolicy.Source source, boolean windows) throws IOException {
        var file = Files.writeString(workspace.resolve("sample.xml"), xml);
        return ReportPolicy.check(ReportXml.read(file), source, windows, workspace);
    }

    private static String suite(int tests, int skipped, String cases) {
        return """
                <testsuite tests="%d" errors="0" failures="0" skipped="%d">%s</testsuite>
                """.formatted(tests, skipped, cases);
    }

    @Test
    void acceptsBothSuiteShapesAndIgnoresNestedCases() throws IOException {
        var xml = suite(1, 0, PASS + "<other>" + PASS + "</other>");
        assertEquals(new ReportPolicy.Counts(1, 0), check(xml, SUREFIRE, false));
        assertEquals(new ReportPolicy.Counts(1, 0), check("<testsuites>" + xml + "</testsuites>", PYTEST, false));
    }

    @Test
    void rejectsAdditionalSuitesAtAnyDepthEvenWhenPassing() {
        var extra = "<other>" + suite(1, 0, PASS) + "</other>";
        var nested = suite(1, 0, PASS + extra);
        var sibling = "<testsuites>" + suite(1, 0, PASS) + extra + "</testsuites>";
        assertThrows(IllegalArgumentException.class, () -> check(nested, SUREFIRE, false));
        assertThrows(IllegalArgumentException.class, () -> check(sibling, PYTEST, false));
    }

    @Test
    void onlyDirectChildrenOfTheCaseAreOutcomes() throws IOException {
        var xml = suite(1, 0, "<testcase><other><failure/><error/><skipped/></other></testcase>");
        assertEquals(new ReportPolicy.Counts(1, 0), check(xml, SUREFIRE, false));
    }

    @Test
    void requiresOneNonemptySuite() {
        var xml = suite(1, 0, PASS);
        for (String invalid : new String[]{"<testsuites/>", suite(0, 0, ""), "<testsuites>" + xml + xml + "</testsuites>"}) {
            assertThrows(IllegalArgumentException.class, () -> check(invalid, PYTEST, false));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"tests", "errors", "failures", "skipped"})
    void rejectsWrongMissingAndMalformedCounts(String name) {
        String xml = suite(1, 0, PASS);
        String attribute = name + "=\"" + (name.equals("tests") ? 1 : 0) + "\"";
        for (String replacement : new String[]{"", name + "=\"2\"", name + "=\"bad\""}) {
            assertThrows(IllegalArgumentException.class,
                    () -> check(xml.replace(attribute, replacement), PYTEST, false));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"error", "failure", "skipped"})
    void rejectsIndividualOutcomesDespiteCleanCounters(String outcome) {
        String xml = suite(1, 0, "<testcase><" + outcome + "/></testcase>");
        for (var source : ReportPolicy.Source.values()) {
            assertThrows(IllegalArgumentException.class, () -> check(xml, source, true));
        }
    }

    @Test
    void allowsOneMatchingSkipAlongsideAnExecutedTest() throws IOException {
        var xml = suite(2, 1, PASS + SKIP);
        assertEquals(new ReportPolicy.Counts(1, 1), check(xml, PYTEST, true));
        assertThrows(IllegalArgumentException.class, () -> check(xml, SUREFIRE, true));
        assertThrows(IllegalArgumentException.class, () -> check(xml, PYTEST, false));
        assertThrows(IllegalArgumentException.class, () -> check(suite(3, 2, PASS + SKIP + SKIP), PYTEST, true));
        assertThrows(IllegalArgumentException.class, () -> check(suite(1, 1, SKIP), PYTEST, true));
        assertThrows(IllegalArgumentException.class, () -> check(suite(2, 0, PASS + SKIP), PYTEST, true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"test", "message", "reason", "type", "file", "location", "line", "parent", "long-s", "dotless-i"})
    void rejectsNearMatches(String change) {
        String changed = switch (change) {
            case "test" -> SKIP.replace("linked_directory", "other");
            case "message" -> SKIP.replace("message=\"Creating", "message=\"Other");
            case "reason" -> SKIP.replace(": Creating", ": Other");
            case "type" -> SKIP.replace("pytest.skip", "pytest.xfail");
            case "file" -> SKIP.replace(REPLAY, "tests/evaluation/other.py");
            case "location" -> SKIP.replace(":197: ", ":197");
            case "line" -> SKIP.replace(":197:", ":x:");
            case "long-s" -> SKIP.replace(REPLAY, REPLAY.replace("tests", "te\u017fts"));
            case "dotless-i" -> SKIP.replace(REPLAY, REPLAY.replace("ticket", "t\u0131cket"));
            case "parent" -> SKIP.replace(REPLAY, "other/../" + REPLAY);
            default -> throw new AssertionError(change);
        };
        assertThrows(IllegalArgumentException.class, () -> check(suite(2, 1, PASS + changed), PYTEST, true));
    }

    @Test
    void matchesPythonDigitRulesForLinesAndCounts() throws IOException {
        var xml = suite(2, 1, PASS + SKIP);
        // Superscript two is a Python digit but is not a decimal counter.
        assertEquals(1, check(xml.replace(":197:", ":\u00b2:"), PYTEST, true).skipped());
        assertThrows(IllegalArgumentException.class,
                () -> check(xml.replace("tests=\"2\"", "tests=\"\u00b2\""), PYTEST, true));
        String newerDigit = Character.toString(0x11f50);
        assertThrows(IllegalArgumentException.class,
                () -> check(xml.replace(":197:", ":" + newerDigit + ":"), PYTEST, true));
        var padded = xml.replace("tests=\"2\"", "tests=\"\u00a0+0_\u0662 \"");
        assertEquals(1, check(padded, PYTEST, true).passed());
    }

    @Test
    void enforcesPythonCounterLengthLimitEvenForLeadingZeros() throws IOException {
        var xml = suite(1, 0, PASS);
        String digits = "0".repeat(4299) + "1";
        var atLimit = xml.replace("tests=\"1\"", "tests=\"" + digits + "\"");
        assertEquals(1, check(atLimit, PYTEST, true).passed());
        assertThrows(IllegalArgumentException.class,
                () -> check(atLimit.replace(digits, "0" + digits), PYTEST, true));
    }

    @Test
    void handlesRelativeAndNativeAbsolutePaths() throws IOException {
        for (String path : new String[]{"./" + REPLAY, workspace.resolve(REPLAY).toString()}) {
            var xml = suite(2, 1, PASS + SKIP.replace(REPLAY, path.replace("&", "&amp;")));
            assertEquals(1, check(xml, PYTEST, true).skipped());
        }
    }
}
