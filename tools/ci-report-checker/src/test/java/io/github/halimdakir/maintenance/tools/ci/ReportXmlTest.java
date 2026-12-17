package io.github.halimdakir.maintenance.tools.ci;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReportXmlTest {
    @TempDir Path directory;

    @ParameterizedTest
    @ValueSource(strings = {
            "<testsuite>",
            "<!DOCTYPE testsuite><testsuite/>",
            "<!DOCTYPE testsuite [<!ENTITY fixture 'synthetic'>]><testsuite>&fixture;</testsuite>"
    })
    void rejectsMalformedXmlAndDoctypes(String xml) throws IOException {
        Path report = Files.writeString(directory.resolve("report.xml"), xml);
        assertThrows(IOException.class, () -> ReportXml.read(report));
    }

    @Test
    void rejectsExternalEntitiesEvenWhenLocalResourceExists() throws IOException {
        var resource = Files.writeString(directory.resolve("example.txt"), "synthetic");
        String xml = """
                <!DOCTYPE testsuite [<!ENTITY fixture SYSTEM "%s">]>
                <testsuite>&fixture;</testsuite>
                """.formatted(resource.toUri());
        Path report = Files.writeString(directory.resolve("report.xml"), xml);
        assertThrows(IOException.class, () -> ReportXml.read(report));
    }

    @Test
    void doesNotLoadExternalIncludes() throws IOException {
        var resource = Files.writeString(directory.resolve("case.xml"), "<testcase/>");
        String xml = """
                <testsuite xmlns:xi="http://www.w3.org/2001/XInclude">
                  <xi:include href="%s"/>
                </testsuite>
                """.formatted(resource.toUri());
        var root = ReportXml.read(Files.writeString(directory.resolve("report.xml"), xml));
        assertEquals(0, root.getElementsByTagName("testcase").getLength());
        assertEquals(1, root.getElementsByTagNameNS("http://www.w3.org/2001/XInclude", "include").getLength());
    }
}
