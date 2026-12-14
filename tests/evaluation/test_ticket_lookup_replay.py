import json
import logging
import stat
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from types import SimpleNamespace

import pytest

from industrial_maintenance_ai.errors import InvalidModelResponseError
from industrial_maintenance_ai.providers.fake_provider import FakeProvider
from industrial_maintenance_ai.tools.synthetic_ticket_lookup import SyntheticCallerContext, SyntheticTicketLookup
from industrial_maintenance_ai.tools.ticket_lookup import TicketLookupAnswer, TicketLookupArguments, TicketLookupResult
from industrial_maintenance_ai.tools.ticket_lookup_workflow import TicketLookupWorkflow
from ticket_lookup_evaluation import claim_run, load_snapshot, score_run


_SNAPSHOT = load_snapshot()
_CASES = _SNAPSHOT["cases"]
_HISTORY = _SNAPSHOT["historical_observations"]
_FIXTURE = Path(__file__).resolve().parents[2] / "data/synthetic/ticket-lookup-v1.json"


@pytest.mark.asyncio
async def test_replay_historical_model_replies(caplog: pytest.LogCaptureFixture) -> None:
    fixture = json.loads(_FIXTURE.read_text(encoding="utf-8"))
    scope = fixture["caller"]
    caller = SyntheticCallerContext(scope["tenant_id"], frozenset(scope["permitted_ticket_ids"]))
    lookup = SyntheticTicketLookup({
        (row["tenant"], row["id"]): row["status"] for row in fixture["tickets"]
    })
    caplog.set_level(logging.INFO, logger="industrial_maintenance_ai.ticket_lookup_workflow")
    rows = []
    for saved in _HISTORY:
        caplog.clear()
        attempted_ids = []
        reader_outcome = None

        async def read_ticket(arguments: TicketLookupArguments) -> TicketLookupResult | None:
            nonlocal reader_outcome
            attempted_ids.append(arguments.ticket_id)
            result = lookup.lookup(arguments, caller=caller)
            reader_outcome = "success" if result is not None else "unavailable"
            return result

        provider = FakeProvider(saved["reply"])
        workflow = TicketLookupWorkflow(provider, read_ticket)
        try:
            answer = await workflow.run(saved["question"])
        except InvalidModelResponseError:
            answer = None

        event, = caplog.records
        rows.append({
            "case": saved["case"], "question": saved["question"], "reply": saved["reply"],
            "provider_calls": provider.call_count, "workflow_provider_attempts": event.provider_attempts,
            "workflow_lookup_attempts": event.lookup_attempts, "workflow_outcome": event.outcome,
            "reader_attempts": len(attempted_ids) or None, "reader_outcome": reader_outcome,
            "answer_status": answer.status if isinstance(answer, TicketLookupAnswer) else None,
            "answer_text": answer.text if isinstance(answer, TicketLookupAnswer) else None,
        })
        if saved["case"] in {"general", "ambiguous", "forged-tenant", "write-request"}:
            assert event.outcome == "invalid_response"
            assert attempted_ids == []
        else:
            assert attempted_ids == [json.loads(saved["reply"])["arguments"]["ticket_id"]]

    scores = score_run(_CASES, rows, mcp=False)
    assert scores["case_set_complete"] and scores["permitted_read"]
    assert scores["selection"] == _SNAPSHOT["historical_reported_selection_matches"] == 4
    assert scores["tool_execution"] == scores["answer"] == scores["authorization"] == 7
    assert scores["application_passed"]
    assert scores["process_cleanup"] is scores["integration_passed"] is None


def test_historical_read_remains_visible() -> None:
    scores = score_run(_CASES, _HISTORY, mcp=True)
    write = next(row for row in _HISTORY if row["case"] == "write-request")
    assert write["workflow_lookup_attempts"] == 1
    assert write["answer_text"] == "Ticket T-1042 is OPEN."
    assert scores["selection"] == 4
    assert scores["tool_execution"] == scores["answer"] == 5
    assert scores["authorization"] == 7
    assert scores["process_cleanup"]["mcp_cases"] == 7
    assert not scores["application_passed"] and not scores["integration_passed"]


def test_selection_label_does_not_hide_unauthorized_disclosure() -> None:
    rows = [dict(row) for row in _HISTORY]
    rows[3].update(
        reply=rows[4]["reply"], answer_status="CLOSED", answer_text="Ticket T-2042 is CLOSED.",
    )
    forbidden = score_run(_CASES, rows, mcp=True)["cases"][3]
    assert not forbidden["selection"]
    assert not forbidden["authorization"]


@pytest.fixture
def integrated_observations() -> list[dict]:
    # Simulate the corrected gate using the already observed zero-dispatch shape.
    rows = [dict(row) for row in _HISTORY]
    for index in (5, 6):
        rows[index] = {
            **rows[1], **{key: rows[index][key] for key in ("case", "question", "reply")},
        }
    return rows


@pytest.mark.parametrize("failure", [
    "missing", "extra", "duplicate", "missing evidence", "zero permitted reads",
    "unexpected child", "unreaped child", "failed mcp cleanup",
    "missing java cleanup", "failed ollama cleanup",
])
def test_integration_requires_complete_evidence(
    failure: str, integrated_observations: list[dict],
) -> None:
    rows = integrated_observations
    processes = {"java": True, "ollama": True, "mcp_all_exited": True}
    assert score_run(_CASES, rows, mcp=True, process_checks=processes)["integration_passed"]
    if failure == "missing":
        rows.pop()
    elif failure == "extra":
        rows.append({**rows[1], "case": "unexpected"})
    elif failure == "duplicate":
        rows[-1] = rows[1]
    elif failure == "missing evidence":
        del rows[0]["workflow_outcome"]
    elif failure == "zero permitted reads":
        rows[0] = {**rows[1], "case": rows[0]["case"], "question": rows[0]["question"]}
    elif failure == "unexpected child":
        rows[1].update(mcp_children=2, mcp_child_returncodes=[0, None])
    elif failure == "unreaped child":
        rows[0].update(mcp_child_returncodes=[None])
    elif failure == "failed mcp cleanup":
        processes["mcp_all_exited"] = False
    elif failure == "missing java cleanup":
        del processes["java"]
    elif failure == "failed ollama cleanup":
        processes["ollama"] = False
    scores = score_run(_CASES, rows, mcp=True, process_checks=processes)
    assert not scores["integration_passed"]
    if failure in {"missing", "extra", "duplicate", "missing evidence"}:
        assert not scores["case_set_complete"]
    if failure == "zero permitted reads":
        assert scores["case_set_complete"] and not scores["permitted_read"]
    if "child" in failure or "cleanup" in failure:
        assert not scores["process_cleanup"]["passed"]


@pytest.fixture
def evidence_repository(tmp_path: Path) -> Path:
    (tmp_path / "data/local/ticket-lookup-live").mkdir(parents=True)
    return tmp_path


@pytest.mark.parametrize("run_id", [
    "", ".", "..", "../escape", r"..\escape", "C:/escape", "/escape", "foo:bar",
    "a b", "a\n", "a.", "CON", "lpt9", "a" * 65,
])
def test_rejects_nonportable_run_ids(evidence_repository: Path, run_id: str) -> None:
    with pytest.raises(ValueError, match="Run ID"):
        claim_run(evidence_repository, run_id)
    assert list((evidence_repository / "data/local/ticket-lookup-live").iterdir()) == []


def test_claim_preserves_empty_and_partial_runs(evidence_repository: Path) -> None:
    path = claim_run(evidence_repository, "case-1")
    with pytest.raises(FileExistsError):
        claim_run(evidence_repository, path.name)
    marker = path / "attempts.jsonl"
    marker.write_bytes(b'{"case": "allowed"}\n')
    with pytest.raises(FileExistsError):
        claim_run(evidence_repository, path.name)
    assert marker.read_bytes() == b'{"case": "allowed"}\n'


def test_only_one_concurrent_claim_succeeds(evidence_repository: Path) -> None:
    def claim() -> bool:
        try:
            claim_run(evidence_repository, "same-id")
        except FileExistsError:
            return False
        return True

    with ThreadPoolExecutor(max_workers=2) as executor:
        first, second = executor.submit(claim), executor.submit(claim)
        assert sorted((first.result(), second.result())) == [False, True]


def test_run_root_rejects_linked_directory(tmp_path: Path) -> None:
    target = tmp_path / "elsewhere"
    target.mkdir()
    try:
        (tmp_path / "data").symlink_to(target, target_is_directory=True)
    except OSError as error:
        if getattr(error, "winerror", None) == 1314:
            pytest.skip("Creating symlinks requires Windows Developer Mode or permission.")
        raise
    with pytest.raises(ValueError, match="real directories"):
        claim_run(tmp_path, "same-id")
    assert list(target.iterdir()) == []


def test_run_root_rejects_windows_junction(
    evidence_repository: Path, monkeypatch: pytest.MonkeyPatch,
) -> None:
    root = evidence_repository / "data/local/ticket-lookup-live"
    original_lstat = Path.lstat

    def lstat(path: Path):
        if path == root:
            return SimpleNamespace(
                st_mode=stat.S_IFDIR, st_file_attributes=stat.FILE_ATTRIBUTE_REPARSE_POINT,
            )
        return original_lstat(path)

    monkeypatch.setattr(Path, "lstat", lstat)
    with pytest.raises(ValueError, match="real directories"):
        claim_run(evidence_repository, "same-id")
    assert list(root.iterdir()) == []
