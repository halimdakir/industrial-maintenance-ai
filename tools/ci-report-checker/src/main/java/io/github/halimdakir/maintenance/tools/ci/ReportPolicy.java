package io.github.halimdakir.maintenance.tools.ci;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

final class ReportPolicy {
    private static final String REPLAY = "tests/evaluation/test_ticket_lookup_replay.py";
    private static final String REASON = "Creating symlinks requires Windows Developer Mode or permission.";

    // Preserve CPython 3.11 digit semantics exactly. These are the two range differences
    // between its digit set and JDK 25 Character.isDigit over all Unicode code points.
    private static final String DECIMAL = "[\\p{Nd}"
            + "&&[^\\x{10d40}-\\x{10d49}\\x{116d0}-\\x{116e3}\\x{11bf0}-\\x{11bf9}\\x{11f50}-\\x{11f59}"
            + "\\x{16130}-\\x{16139}\\x{16d70}-\\x{16d79}\\x{1ccf0}-\\x{1ccf9}\\x{1e4f0}-\\x{1e4f9}"
            + "\\x{1e5f1}-\\x{1e5fa}]]";
    private static final String LINE_DIGIT = "[" + DECIMAL
            + "\u00b2-\u00b3\u00b9\u1369-\u1371\u19da\u2070\u2074-\u2079\u2080-\u2089\u2460-\u2468"
            + "\u2474-\u247c\u2488-\u2490\u24ea\u24f5-\u24fd\u24ff\u2776-\u277e\u2780-\u2788"
            + "\u278a-\u2792\\x{10a40}-\\x{10a43}\\x{10e60}-\\x{10e68}\\x{11052}-\\x{1105a}"
            + "\\x{1f100}-\\x{1f10a}]";
    private static final Pattern LOCATION = Pattern.compile("(.+):" + LINE_DIGIT + "+: " + Pattern.quote(REASON));

    enum Source { SUREFIRE, PYTEST }

    record Counts(int passed, int skipped) {}

    private ReportPolicy() {}

    static Counts check(Element root, Source source, boolean windows, Path workspace) {
        var suites = named(root, "testsuite") ? List.of(root) : children(root, "testsuite");
        // Only suite uniqueness is document-wide. A nested suite can hide failures from direct counts.
        if (suites.size() != 1 || root.getOwnerDocument().getElementsByTagNameNS("*", "testsuite").getLength() != 1) {
            throw new IllegalArgumentException("Expected one test suite");
        }
        Element suite = suites.getFirst();
        var cases = children(suite, "testcase");
        if (cases.isEmpty() || cases.size() != count(suite, "tests")) {
            throw new IllegalArgumentException("Empty or incomplete report");
        }
        if (count(suite, "errors") != 0 || count(suite, "failures") != 0) {
            throw new IllegalArgumentException("Test failures or errors");
        }

        int skipped = 0;
        for (Element test : cases) {
            if (!children(test, "failure").isEmpty() || !children(test, "error").isEmpty()) {
                throw new IllegalArgumentException("Failed test");
            }
            for (Element skip : children(test, "skipped")) {
                if (source != Source.PYTEST || !windows || skipped != 0 || !allowedSkip(test, skip, workspace)) {
                    throw new IllegalArgumentException("Unexpected skip");
                }
                skipped++;
            }
        }
        if (skipped != count(suite, "skipped") || skipped == cases.size()) {
            throw new IllegalArgumentException("Inconsistent skips or no executed tests");
        }
        return new Counts(cases.size() - skipped, skipped);
    }

    private static boolean allowedSkip(Element test, Element skip, Path workspace) {
        if (!"test_run_root_rejects_linked_directory".equals(test.getAttribute("name"))
                || !"pytest.skip".equals(skip.getAttribute("type")) || !REASON.equals(skip.getAttribute("message"))) {
            return false;
        }
        // Only the text before the first child element is pytest's location.
        var text = new StringBuilder();
        for (Node node = skip.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element) {
                break;
            }
            if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
                text.append(node.getNodeValue());
            }
        }
        var location = LOCATION.matcher(text);
        if (!location.matches()) {
            return false;
        }
        // Compare lexically, without opening a path supplied by the report.
        Path file = Path.of(location.group(1));
        for (Path part : file) {
            if (part.toString().equals("..")) {
                return false;
            }
        }
        // pathlib on Windows lowercases paths. Path.equals also folds lookalikes such as dotless i.
        String actual = workspace.resolve(file).normalize().toString();
        String expected = workspace.resolve(REPLAY).normalize().toString();
        return actual.toLowerCase(Locale.ROOT).equals(expected.toLowerCase(Locale.ROOT));
    }

    private static int count(Element suite, String name) {
        String value = suite.getAttribute(name);
        try {
            // Generated reports use ASCII. Python int also allows padded Unicode decimals and separators.
            if (!value.matches("[0-9]+")) {
                value = value.replaceAll("(?U)^\\s+|\\s+$", "");
                if (!value.matches("[+-]?" + DECIMAL + "++(?:_" + DECIMAL + "++)*+")) {
                    throw new NumberFormatException();
                }
                value = Pattern.compile(DECIMAL).matcher(value.replace("_", ""))
                        .replaceAll(m -> Integer.toString(Character.digit(m.group().codePointAt(0), 10)));
            }
            // The pinned Python checker uses the default 4,300 decimal digit limit.
            int sign = value.startsWith("+") || value.startsWith("-") ? 1 : 0;
            if (value.length() - sign > 4300) {
                throw new NumberFormatException();
            }
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Missing or invalid " + name + " count");
        }
    }

    private static boolean named(Element element, String name) {
        return element.getNamespaceURI() == null && name.equals(element.getTagName());
    }

    private static List<Element> children(Element parent, String name) {
        // Only immediate children contribute to case and outcome counts.
        var matches = new ArrayList<Element>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element child && named(child, name)) {
                matches.add(child);
            }
        }
        return matches;
    }
}
