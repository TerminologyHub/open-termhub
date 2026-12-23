# HL7 Terminology Ecosystem Tests

The [FHIR terminology ecosystem IG](https://build.fhir.org/ig/HL7/fhir-tx-ecosystem-ig/) publishes a conformance
test suite for terminology servers. It is run with the HL7 validator (`validator_cli.jar txTests`) against a
server's FHIR endpoint. Servers listed on the IG's
[approved servers](https://build.fhir.org/ig/HL7/fhir-tx-ecosystem-ig/en/approved-servers.html) page report the
test cases version and modes they pass.

Open Termhub passes test cases version `1.11.0` in mode `general` on both the R4 and R5 endpoints.

## Prerequisites
* Java 25+
* `curl`
* Port 8080 free (or set `TX_PORT`)

## Running

```
make build
make test-fhir-tx
```

`make test-fhir-tx` runs [tx-ecosystem.sh](../tx-ecosystem.sh), which for each FHIR version (R4, then R5):

1. Downloads `validator_cli.jar` (release `7.0.10`) from the
   [org.hl7.fhir.core releases](https://github.com/hapifhir/org.hl7.fhir.core/releases), once.
2. Starts the server from `build/libs/open-termhub-*.jar` with an empty index, `SERVER_MODE=default`, read-only off,
   and syndication off.
3. Runs `txTests` against `http://localhost:8080/fhir/r4` (or `/fhir/r5`).
4. Stops the server.

The exit code is non-zero if any run fails. A passing run ends with a line like:

```
Open Termhub R4 FHIR Terminology Server ... passed all 789 HL7 terminology service tests (mode general, tests v1.11.0, runner v7.0.10)
```

## Settings

| Variable | Default | Meaning |
| --- | --- | --- |
| `TX_TEST_VERSION` | `1.11.0` | Published test cases version, or a local directory containing `test-cases.json` |
| `TX_MODE` | `general` | Validator modes, comma separated |
| `TX_FHIR_VERSIONS` | `r4 r5` | Endpoints to test |
| `TX_SUITE` | all | Run a single suite (e.g. `metadata`) |
| `TX_PORT` | `8080` | Server port |
| `VALIDATOR_VERSION` | `7.0.10` | validator_cli release to download |
| `VALIDATOR_JAR` | downloaded | Path to an existing `validator_cli.jar` |
| `JAVA_OPTS` | | Extra server JVM options (e.g. `-Xmx12g`) |

Examples:

```
# One suite against R4 only
TX_FHIR_VERSIONS=r4 TX_SUITE=metadata make test-fhir-tx

# Test cases from a local checkout of the IG
TX_TEST_VERSION=/path/to/fhir-tx-ecosystem-ig/tests make test-fhir-tx
```

The validator needs `-ssrf-protection-enabled=false` to call `http://localhost`; the script passes it.

## Results

Everything is written under `build/tx-ecosystem/` (removed by `make clean`):

| Path | Contents |
| --- | --- |
| `r4-general-console.log`, `r5-general-console.log` | Validator console output, including the summary line and any `Failed Tests:` list |
| `r4-general/`, `r5-general/` | `test-results.json`, `report.json`, and `expected/` and `actual/` responses for failures |
| `server-r4.log`, `server-r5.log` | Server logs |
| `index-r4/`, `index-r5/` | The index used by each run |
