package io.github.halimdakir.maintenance.tools.ci;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;

import static io.github.halimdakir.maintenance.tools.ci.ReportPolicy.Source.PYTEST;
import static io.github.halimdakir.maintenance.tools.ci.ReportPolicy.Source.SUREFIRE;

public final class CheckTestReports {
    private CheckTestReports() {}

    public static void main(String[] args) {
        try {
            check(Path.of("").toAbsolutePath());
        } catch (IOException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }

    static void check(Path workspace) throws IOException {
        checkSurefire(workspace, "services/enterprise-api");
        checkSurefire(workspace, "tools/ci-report-checker");
        checkFile(workspace, workspace.resolve("test-results/pytest.xml"), PYTEST);
    }

    private static void checkSurefire(Path workspace, String module) throws IOException {
        Path directory = workspace.resolve(module).resolve("target/surefire-reports");
        if (!Files.isDirectory(directory)) {
            throw new IOException("Missing Surefire reports for " + module);
        }
        var reports = new ArrayList<Path>();
        try (var files = Files.newDirectoryStream(directory, "TEST-*.xml")) {
            files.forEach(reports::add);
        }
        if (reports.isEmpty()) {
            throw new IOException("Missing Surefire reports for " + module);
        }
        reports.sort(Path::compareTo);
        for (Path report : reports) {
            checkFile(workspace, report, SUREFIRE);
        }
    }

    private static void checkFile(Path workspace, Path file, ReportPolicy.Source source) throws IOException {
        String name = file.getFileName().toString();
        try {
            var counts = ReportPolicy.check(ReportXml.read(file), source, File.separatorChar == '\\', workspace);
            if (counts.skipped() == 1) {
                System.out.println("Allowed skip: test_run_root_rejects_linked_directory (Windows symlink permission)");
            }
            System.out.printf("%s: %d passed, %d skipped%n", name, counts.passed(), counts.skipped());
        } catch (IOException | InvalidPathException e) {
            throw new IOException("Missing, unreadable or invalid report: " + name, e);
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage() + ": " + name, e);
        }
    }
}
