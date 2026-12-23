#!/bin/bash
#
# Runs the HL7 FHIR terminology ecosystem test suite (validator_cli txTests) against
# the R4 and R5 endpoints of a freshly started server. Each FHIR version gets its own
# empty index. All output goes under build/tx-ecosystem.
#
# Requires: a built jar (make build), java, curl.
#
# Settings (environment variables):
#   TX_TEST_VERSION  published test cases version, or a local tests directory (default 1.11.0)
#   TX_MODE          validator modes (default general)
#   TX_FHIR_VERSIONS FHIR endpoints to test (default "r4 r5")
#   TX_SUITE         run a single suite, e.g. metadata (default: all)
#   TX_PORT          server port (default 8080)
#   VALIDATOR_VERSION  validator_cli release to download (default 7.0.10)
#   VALIDATOR_JAR    use this validator_cli.jar instead of downloading
#
echo "Running HL7 terminology ecosystem tests..."

testVersion="${TX_TEST_VERSION:-1.11.0}"
mode="${TX_MODE:-general}"
fhirVersions="${TX_FHIR_VERSIONS:-r4 r5}"
port="${TX_PORT:-8080}"
validatorVersion="${VALIDATOR_VERSION:-7.0.10}"
outDir="build/tx-ecosystem"
validatorJar="${VALIDATOR_JAR:-$outDir/validator_cli-$validatorVersion.jar}"

echo "  TX_TEST_VERSION=$testVersion"
echo "  TX_MODE=$mode"
echo "  TX_FHIR_VERSIONS=$fhirVersions"
echo "  TX_SUITE=${TX_SUITE:-all}"
echo "  TX_PORT=$port"
echo "  VALIDATOR_JAR=$validatorJar"

if [[ `ls build/libs/open-termhub-*.jar 2> /dev/null | wc -l` -ne 1 ]]; then
    echo "'build/libs/open-termhub-*.jar' could not be found - run 'make build' first"
    exit 1
fi
jar_file=$(ls build/libs/open-termhub-*.jar)
echo "  Found jar file = $jar_file"

if curl -s -o /dev/null "http://localhost:$port"; then
    echo "Port $port is already in use - stop that server or set TX_PORT"
    exit 1
fi

mkdir -p $outDir
if [ ! -f "$validatorJar" ]; then
    url="https://github.com/hapifhir/org.hl7.fhir.core/releases/download/$validatorVersion/validator_cli.jar"
    echo "  Downloading $url"
    if ! curl -sfL -o "$validatorJar" "$url"; then
        echo "Unable to download validator_cli.jar"
        rm -f "$validatorJar"
        exit 1
    fi
fi

suiteArgs=""
if [ -n "${TX_SUITE}" ]; then
    suiteArgs="-suite ${TX_SUITE}"
fi

status=0
for fhirVersion in $fhirVersions; do
    echo ""
    echo "FHIR $fhirVersion"
    indexDir="$outDir/index-$fhirVersion"
    resultDir="$outDir/$fhirVersion-$mode"
    rm -rf "$indexDir" "$resultDir"
    mkdir -p "$indexDir"

    # Content-mutating and content-loading settings are forced off for a clean run
    env -u PROJECT_API_KEY -u SYNDICATION_CHECK_CRON \
        SERVER_PORT=$port INDEX_DIR="$indexDir" SERVER_MODE=default READ_ONLY=false \
        SYNDICATION_CHECK_ON_STARTUP=false \
        java ${JAVA_OPTS:=} -Xms512M -XX:+UseG1GC -XX:+UseStringDeduplication -XX:+UseCompactObjectHeaders \
        -Dspring.profiles.active=deploy -jar $jar_file > "$outDir/server-$fhirVersion.log" 2>&1 &
    serverPid=$!
    echo "  Started server pid=$serverPid log=$outDir/server-$fhirVersion.log"

    ready=false
    for i in $(seq 1 60); do
        if [ "$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:$port/fhir/$fhirVersion/metadata")" = "200" ]; then
            ready=true
            break
        fi
        sleep 2
    done
    if [ "$ready" != "true" ]; then
        echo "  Server did not start - see $outDir/server-$fhirVersion.log"
        kill $serverPid 2> /dev/null
        exit 1
    fi

    java -jar "$validatorJar" txTests \
        -tx "http://localhost:$port/fhir/$fhirVersion" \
        -test-version "$testVersion" \
        -mode "$mode" \
        $suiteArgs \
        -output "$resultDir" \
        -ssrf-protection-enabled=false > "$outDir/$fhirVersion-$mode-console.log" 2>&1
    runStatus=$?
    tail -2 "$outDir/$fhirVersion-$mode-console.log"
    if [ $runStatus -ne 0 ]; then
        status=$runStatus
    fi

    kill $serverPid 2> /dev/null
    wait $serverPid 2> /dev/null
done

echo ""
echo "Results are in $outDir"
exit $status
