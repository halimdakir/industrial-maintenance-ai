# Offline replay of the December 12 ticket lookup evaluation

The [versioned snapshot](ticket-lookup-live-2026-12-12.json) contains the seven synthetic questions, original model replies, observations, settings and artifact hashes. The original [live report](ticket-lookup-v1.md) recorded **4/7** selections matching the expected model decisions. The write request historically produced a permitted status read and returned `OPEN`.

The replay sends the archived replies through the current workflow using the fake provider and scoped in-memory reader. The stricter gate blocks the forged-tenant and write requests before lookup. The permitted status lookup still returns `OPEN`, and the two plain questions about inaccessible tickets return unavailable.

The scorer keeps selection, dispatch and tool outcome, answer, authorization, and cleanup separate. Live integration passes only with every case, a successful permitted read, and verified cleanup. The replay makes no process-cleanup measurement and uses the original selection labels.

Run from the repository root with the project's Python test dependencies:

```powershell
.\services\ai-service\.venv\Scripts\python.exe -I -B -m pytest -c services/ai-service/pyproject.toml tests/evaluation/test_ticket_lookup_replay.py -q
```
