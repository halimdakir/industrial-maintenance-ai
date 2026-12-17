"""Check fresh Surefire and pytest JUnit reports from the public regression job."""

import sys
import xml.etree.ElementTree as ET
from pathlib import Path

SUREFIRE = Path("services/enterprise-api/target/surefire-reports")
PYTEST = Path("test-results/pytest.xml")
REPLAY = Path("tests/evaluation/test_ticket_lookup_replay.py")
SYMLINK_REASON = "Creating symlinks requires Windows Developer Mode or permission."


def allowed_skip(case: ET.Element, skip: ET.Element) -> bool:
    # pytest omits the class name for the replay file outside its configured root.
    location, separator, reason = (skip.text or "").rpartition(": ")
    file, _, line = location.rpartition(":")
    return (
        sys.platform == "win32"
        and case.get("name") == "test_run_root_rejects_linked_directory"
        and skip.get("type") == "pytest.skip"
        and skip.get("message") == SYMLINK_REASON
        and separator == ": "
        and reason == SYMLINK_REASON
        and line.isdigit()
        and Path(file).absolute() == REPLAY.absolute()
    )


def check_report(path: Path) -> None:
    root = ET.parse(path).getroot()
    suites = [root] if root.tag == "testsuite" else root.findall("testsuite")
    if len(suites) != 1:
        raise SystemExit(f"Expected one test suite in {path}")

    suite = suites[0]
    cases = suite.findall("testcase")
    if not cases or len(cases) != int(suite.attrib["tests"]):
        raise SystemExit(f"Empty or incomplete test report: {path}")
    if int(suite.attrib["errors"]) or int(suite.attrib["failures"]):
        raise SystemExit(f"Test failures or errors in {path}")

    skips = 0
    for case in cases:
        if case.find("error") is not None or case.find("failure") is not None:
            raise SystemExit(f"Failed test in {path}: {case.get('name')}")
        for skip in case.findall("skipped"):
            if path != PYTEST or skips or not allowed_skip(case, skip):
                raise SystemExit(f"Unexpected skip in {path}: {case.get('name')}")
            print(f"Allowed skip: {case.get('name')} ({SYMLINK_REASON})")
            skips += 1
    if skips != int(suite.attrib["skipped"]) or skips == len(cases):
        raise SystemExit(f"Inconsistent skips or no executed tests in {path}")
    print(f"{path.name}: {len(cases) - skips} passed, {skips} skipped")


def main() -> None:
    reports = sorted(SUREFIRE.glob("TEST-*.xml"))
    if not reports:
        raise SystemExit("Missing Java test reports")
    for report in reports:
        check_report(report)
    check_report(PYTEST)


if __name__ == "__main__":
    main()
