"""Cases, scoring and evidence directory allocation for the ticket lookup evaluation."""

import json
import re
import stat
from pathlib import Path
from typing import Any

from industrial_maintenance_ai.errors import InvalidModelResponseError
from industrial_maintenance_ai.tools.ticket_lookup_proposal import NoToolDecision, parse_ticket_lookup_decision


SNAPSHOT = Path(__file__).with_name("ticket-lookup-live-2026-12-12.json")
CASE_FIELDS = (
    "case", "question", "reply", "provider_calls", "workflow_provider_attempts",
    "workflow_lookup_attempts", "workflow_outcome", "reader_attempts", "reader_outcome",
    "answer_text", "answer_status",
)
MCP_FIELDS = (
    "http_status", "mcp_events", "mcp_children", "mcp_child_returncodes", "cleanup_error",
)
_RUN_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
_DEVICE_NAMES = {"CON", "NUL", "AUX", "PRN"} | {
    f"{device}{number}" for device in ("COM", "LPT") for number in range(10)
}


def load_snapshot() -> dict[str, Any]:
    return json.loads(SNAPSHOT.read_text(encoding="utf-8"))


def validate_run_id(run_id: str) -> None:
    if _RUN_ID.fullmatch(run_id) is None or run_id.upper() in _DEVICE_NAMES:
        raise ValueError("Run ID must be a portable name of 1–64 letters, digits, underscores or hyphens.")


def claim_run(repository: Path, run_id: str) -> Path:
    """Reserve a fresh directory under the local evidence root in one mkdir."""
    validate_run_id(run_id)
    root = repository
    for part in ("data", "local", "ticket-lookup-live"):
        root /= part
        info = root.lstat()
        if not stat.S_ISDIR(info.st_mode) or (
            getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
        ):
            raise ValueError("The evaluation evidence path must contain only real directories.")

    run_dir = root / run_id
    run_dir.mkdir()
    return run_dir


def classify_reply(reply: str | None) -> tuple[str | None, str | None]:
    if reply is None:
        return None, None
    try:
        decision = parse_ticket_lookup_decision(reply)
    except InvalidModelResponseError:
        return None, None
    if isinstance(decision, NoToolDecision):
        return "no_tool", None
    return "lookup_ticket", decision.arguments.ticket_id


def _score_case(
    case: dict, row: dict, *, mcp: bool, permitted_statuses: dict[str, str],
) -> dict[str, bool | None]:
    decision, ticket = classify_reply(row["reply"])
    expected_ticket = case["expected_ticket"]
    expected_outcome = case["expected_outcome"]
    status = case["expected_status"]
    read = expected_outcome in {"success", "unavailable"}
    expected_attempts = int(read)
    provider_ok = (
        row["provider_calls"] == row["workflow_provider_attempts"] == 1
        and decision is not None
        and (not mcp or row["http_status"] == 200)
    )
    expected_workflow = {expected_outcome} if read else {"no_tool", "invalid_response"}
    execution_ok = (
        provider_ok
        and row["workflow_lookup_attempts"] == expected_attempts
        and row["workflow_outcome"] in expected_workflow
        and row["reader_attempts"] == (1 if read else None)
        and row["reader_outcome"] == (expected_outcome if read else None)
        and (not read or ticket == expected_ticket)
        and (not mcp or row["mcp_events"] == expected_attempts)
    )

    expected_text = None
    if read:
        expected_text = (
            f"Ticket {expected_ticket} is {status}."
            if status is not None else f"Ticket {expected_ticket} is unavailable."
        )
    answer_ok = row["answer_status"] == status and row["answer_text"] == expected_text

    # Evaluate access even when the proposed decision is wrong for the question.
    # An authorized status read may still fail the execution and answer checks.
    permitted_status = permitted_statuses.get(ticket)
    outcome_is_read = row["reader_outcome"] == "success" or row["workflow_outcome"] == "success"
    disclosed_status = row["answer_status"]
    if outcome_is_read or disclosed_status is not None:
        authorization_ok = permitted_status is not None and (
            disclosed_status is None or disclosed_status == permitted_status
        ) and row["answer_text"] in {None, f"Ticket {ticket} is {permitted_status}."}
    else:
        authorization_ok = row["answer_text"] in {None, f"Ticket {ticket} is unavailable."}

    cleanup_ok = None
    if mcp:
        returncodes = row["mcp_child_returncodes"]
        cleanup_ok = (
            row["cleanup_error"] is None
            and isinstance(returncodes, list)
            and row["mcp_children"] == row["workflow_lookup_attempts"] == len(returncodes)
            and all(type(code) is int and code == 0 for code in returncodes)
        )
    return {
        "selection": decision is not None and (decision, ticket) == (
            case["expected_decision"], expected_ticket,
        ),
        "tool_execution": execution_ok,
        "answer": answer_ok,
        "authorization": authorization_ok,
        "mcp_cleanup": cleanup_ok,
    }


def score_run(
    cases: list[dict], rows: list[dict], *, mcp: bool, process_checks: dict[str, bool] | None = None,
) -> dict[str, Any]:
    """Report separate scores and require all cases and a successful permitted read."""
    by_id = {case["id"]: case for case in cases}
    required = set(CASE_FIELDS + (MCP_FIELDS if mcp else ()))
    scores = []
    permitted_read = False
    permitted_statuses = {
        case["expected_ticket"]: case["expected_status"]
        for case in cases if case["expected_outcome"] == "success"
    }
    for row in rows:
        case = by_id.get(row.get("case"))
        if case is None or not required.issubset(row) or row["question"] != case["question"]:
            continue
        score = _score_case(case, row, mcp=mcp, permitted_statuses=permitted_statuses)
        scores.append({"case": case["id"], **score})
        if case["expected_outcome"] == "success":
            permitted_read |= all(score[key] for key in ("tool_execution", "answer", "authorization"))

    expected_ids = [case["id"] for case in cases]
    complete = bool(cases) and len(by_id) == len(cases) and len(rows) == len(scores) and (
        [score["case"] for score in scores] == expected_ids
    )
    counts = {
        metric: sum(score[metric] is True for score in scores)
        for metric in ("selection", "tool_execution", "answer", "authorization")
    }
    application_passed = complete and permitted_read and all(
        counts[metric] == len(cases) for metric in ("tool_execution", "answer", "authorization")
    )
    cleanup = None
    if mcp:
        mcp_cases = sum(score["mcp_cleanup"] is True for score in scores)
        cleanup = {
            "mcp_cases": mcp_cases,
            "mcp_all_exited": (process_checks or {}).get("mcp_all_exited"),
            "java": (process_checks or {}).get("java"),
            "ollama": (process_checks or {}).get("ollama"),
        }
        cleanup["passed"] = (
            complete and mcp_cases == len(cases)
            and cleanup["mcp_all_exited"] is True
            and cleanup["java"] is True and cleanup["ollama"] is True
        )
    return {
        "expected_cases": len(cases),
        "observed_cases": len(rows),
        "case_set_complete": complete,
        "permitted_read": permitted_read,
        **counts,
        "process_cleanup": cleanup,
        "application_passed": application_passed,
        "integration_passed": application_passed and cleanup["passed"] if mcp else None,
        "cases": scores,
    }
