# CI report checker

This standalone Java 25 tool validates local Surefire and pytest XML. The [regression workflow](../../.github/workflows/ci.yml) runs both this tool and the [Python checker](../../.github/scripts/check_test_reports.py) against the same enterprise API and pytest reports. Both checks must pass. Java also validates the tooling reports.

## Build and run

Run from the repository root with JDK 25. The existing wrapper selects Maven. The tool has its own POM and uses JUnit Jupiter only for tests.

```powershell
.\services\enterprise-api\mvnw.cmd -f tools/ci-report-checker/pom.xml --batch-mode --no-transfer-progress --strict-checksums clean verify
if ($LASTEXITCODE) { exit $LASTEXITCODE }
java -jar tools/ci-report-checker/target/ci-report-checker.jar
exit $LASTEXITCODE
```

The build produces the tooling reports. Before running the JAR, run the enterprise API and pytest steps in the workflow for the same checkout. Preserve each test runner's exit code. The checker requires all three inputs independently.

| Producer | Required input |
|---|---|
| Enterprise API | `services/enterprise-api/target/surefire-reports/TEST-*.xml` |
| Checker | `tools/ci-report-checker/target/surefire-reports/TEST-*.xml` |
| pytest | `test-results/pytest.xml` |

## Report contract

Each file must contain exactly one `testsuite`, either as the root or directly under a wrapper. Java deliberately rejects nested suites anywhere in the document, even when the outer suite passes. The previous Python validator could miss failures inside them. Only direct `testcase` children and their direct outcomes contribute to the counts. A missing input, invalid XML, inconsistent count, error, failure, unexpected skip or suite with no executed test produces a nonzero exit. The checker cannot establish report freshness or detect every test removed before collection.

Only pytest on Windows may skip `test_run_root_rejects_linked_directory` once for the established symbolic-link permission reason. The type, message, location and reason in the skip body must match. Compare the source path lexically with the replay test in this checkout. Never read a file named in XML.

The numeric compatibility rules match CPython 3.11. Its line check uses `str.isdigit()`, which accepts more characters than decimal counters. When updating either runtime, compare both character sets with the JDK over all Unicode code points and review the counter length limit.

Compared with the active Python command, the Java command also checks its own Surefire directory and rejects documents containing a DOCTYPE. External resources and XInclude processing are disabled. The executable requires only `java.base` and `java.xml`.
