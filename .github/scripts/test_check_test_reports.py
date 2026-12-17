"""Exercise the CI report policy using isolated Surefire and pytest XML."""

import sys
import xml.etree.ElementTree as ET
from pathlib import Path

import pytest

import check_test_reports as reports


@pytest.fixture
def suite(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> ET.Element:
    monkeypatch.setattr(reports, "SUREFIRE", tmp_path)
    monkeypatch.setattr(reports, "PYTEST", tmp_path / "pytest.xml")
    root = ET.Element("testsuite", tests="1", failures="0", errors="0", skipped="0")
    ET.SubElement(root, "testcase", name="passed")
    ET.ElementTree(root).write(tmp_path / "TEST-example.xml")
    return root


def write_pytest(suite: ET.Element) -> None:
    wrapper = ET.Element("testsuites")
    wrapper.append(suite)
    ET.ElementTree(wrapper).write(reports.PYTEST)


def add_skip(suite: ET.Element) -> ET.Element:
    case = ET.SubElement(suite, "testcase", name="test_run_root_rejects_linked_directory")
    reason = "Creating symlinks requires Windows Developer Mode or permission."
    skip = ET.SubElement(case, "skipped", type="pytest.skip", message=reason)
    skip.text = f"tests/evaluation/test_ticket_lookup_replay.py:197: {reason}"
    suite.set("tests", str(len(suite)))
    suite.set("skipped", str(len(suite.findall("testcase/skipped"))))
    return skip


def test_passing_reports(suite: ET.Element) -> None:
    write_pytest(suite)
    reports.main()


def test_missing_or_malformed_pytest_report(suite: ET.Element) -> None:
    with pytest.raises(FileNotFoundError):
        reports.main()
    reports.PYTEST.write_text("<testsuites>", encoding="utf-8")
    with pytest.raises(ET.ParseError):
        reports.main()


def test_empty_suite(suite: ET.Element) -> None:
    suite.remove(suite[0])
    suite.set("tests", "0")
    write_pytest(suite)
    with pytest.raises(SystemExit, match="Empty"):
        reports.main()


def test_missing_java_report(suite: ET.Element, monkeypatch: pytest.MonkeyPatch) -> None:
    write_pytest(suite)
    monkeypatch.setattr(reports, "SUREFIRE", reports.SUREFIRE / "missing")
    with pytest.raises(SystemExit, match="Missing Java"):
        reports.main()


@pytest.mark.parametrize("counter", ["tests", "skipped", "errors", "failures"])
def test_bad_suite_counts(suite: ET.Element, counter: str) -> None:
    suite.set(counter, "2" if counter == "tests" else "1")
    write_pytest(suite)
    with pytest.raises(SystemExit):
        reports.main()


@pytest.mark.parametrize("outcome", ["error", "failure", "skipped"])
def test_java_bad_outcome_despite_clean_totals(suite: ET.Element, outcome: str) -> None:
    write_pytest(suite)
    ET.SubElement(suite[0], outcome)
    ET.ElementTree(suite).write(reports.SUREFIRE / "TEST-example.xml")
    with pytest.raises(SystemExit):
        reports.main()


def test_only_one_windows_permission_skip(suite: ET.Element, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(sys, "platform", "win32")
    add_skip(suite)
    write_pytest(suite)
    reports.main()

    add_skip(suite)
    write_pytest(suite)
    with pytest.raises(SystemExit, match="Unexpected skip"):
        reports.main()


@pytest.mark.parametrize("change", ["test", "reason", "type", "file", "location", "platform"])
def test_other_skips_fail(suite: ET.Element, monkeypatch: pytest.MonkeyPatch, change: str) -> None:
    monkeypatch.setattr(sys, "platform", "linux" if change == "platform" else "win32")
    skip = add_skip(suite)
    if change == "test":
        suite[-1].set("name", "another_test")
    elif change == "reason":
        skip.set("message", "unavailable")
    elif change == "type":
        skip.set("type", "pytest.xfail")
    elif change == "file":
        skip.text = f"tests/evaluation/other.py:197: {skip.get('message')}"
    elif change == "location":
        skip.text = "tests/evaluation/test_ticket_lookup_replay.py:197"
    write_pytest(suite)
    with pytest.raises(SystemExit, match="Unexpected skip"):
        reports.main()
