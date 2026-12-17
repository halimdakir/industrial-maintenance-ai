package io.github.halimdakir.maintenance.tools.ci;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

final class ReportXml {
    private ReportXml() {}

    static Element read(Path report) throws IOException {
        var factory = DocumentBuilderFactory.newDefaultNSInstance();
        try {
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);

            var parser = factory.newDocumentBuilder();
            // The CLI reports a fixed diagnostic instead of echoing XML or system identifiers.
            parser.setErrorHandler(new DefaultHandler());
            try (InputStream input = Files.newInputStream(report)) {
                return parser.parse(input).getDocumentElement();
            }
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("Secure XML configuration unavailable", e);
        } catch (SAXException e) {
            throw new IOException("Malformed or prohibited report XML", e);
        }
    }
}
