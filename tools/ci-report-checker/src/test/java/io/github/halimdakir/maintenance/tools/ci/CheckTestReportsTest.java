package io.github.halimdakir.maintenance.tools.ci;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CheckTestReportsTest {
    private static final String API = "services/enterprise-api/target/surefire-reports";
    private static final String TOOL = "tools/ci-report-checker/target/surefire-reports";
    private static final String SUITE = """
            <testsuite tests="1" failures="0" errors="0" skipped="0"><testcase name="ok"/></testsuite>
            """;

    @TempDir Path root;

    @BeforeEach
    void prepareReports() throws IOException {
        for (String folder : new String[]{API, TOOL}) {
            Files.writeString(Files.createDirectories(root.resolve(folder)).resolve("TEST-one.xml"), SUITE);
        }
        Files.createDirectories(root.resolve("test-results"));
        Files.writeString(root.resolve("test-results/pytest.xml"), "<testsuites>" + SUITE + "</testsuites>");
    }

    @Test
    void acceptsIndependentReportsWithMultipleJavaFiles() throws IOException {
        Files.writeString(root.resolve(API).resolve("TEST-two.xml"), SUITE);
        CheckTestReports.check(root);
    }

    @ParameterizedTest
    @ValueSource(strings = {API, TOOL})
    void requiresEachJavaDirectoryToHaveItsOwnReport(String folder) throws IOException {
        Path directory = root.resolve(folder);
        Files.move(directory.resolve("TEST-one.xml"), directory.resolve("other.xml"));
        var error = assertThrows(IOException.class, () -> CheckTestReports.check(root));
        assertTrue(error.getMessage().contains("Missing Surefire"));
    }

    @ParameterizedTest
    @ValueSource(strings = {API, TOOL})
    void aValidReportCannotHideAnotherFailure(String folder) throws IOException {
        Files.writeString(root.resolve(folder).resolve("TEST-two.xml"), SUITE.replace("/>", "><failure/></testcase>"));
        assertThrows(IOException.class, () -> CheckTestReports.check(root));
    }

    @ParameterizedTest
    @ValueSource(strings = {API + "/TEST-one.xml", TOOL + "/TEST-one.xml", "test-results/pytest.xml"})
    void rejectsFailureHiddenInNestedSuiteForEachProducer(String report) throws IOException {
        String failed = """
                <testsuite tests="1" failures="1" errors="0" skipped="0">
                    <testcase name="hidden"><failure/></testcase>
                </testsuite>
                """;
        String outer = SUITE.replace("</testsuite>", failed + "</testsuite>");
        String xml = report.endsWith("pytest.xml") ? "<testsuites>" + outer + "</testsuites>" : outer;
        Files.writeString(root.resolve(report), xml);

        var error = assertThrows(IOException.class, () -> CheckTestReports.check(root));
        assertTrue(error.getMessage().contains("Expected one test suite"));
    }

    @Test
    void requiresWellFormedPytestReport() throws IOException {
        Path report = root.resolve("test-results/pytest.xml");
        Files.move(report, report.resolveSibling("other.xml"));
        assertThrows(IOException.class, () -> CheckTestReports.check(root));
        Files.writeString(report, "<testsuites>");
        assertThrows(IOException.class, () -> CheckTestReports.check(root));
    }
}
