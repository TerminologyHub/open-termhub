# Step-by-step instructions with Sandbox data
Instructions on using data local to this project to get Open Termhub up and running within 5 minutes.

[Tutorial Training Video](https://youtu.be/XYFQPP71lvo)


## Prerequisites/Setup
* Java 25+ or docker
* This tutorial assumes you have cloned this open-termhub repository.


## Build and run the server

### Option 1: build/run without docker

One option is to just build the code and run the server locally and use an INDEX_DIR environment variable to specify the directory where Lucene indexes should live (make sure this directory exists)

```
# On Windows use export INDEX_DIR=c:/temp/opentermhub/index
# On Windows if running within wsl use export INDEX_DIR=/mnt/c/tmp/opentermhub/index
export INDEX_DIR=/tmp/opentermhub/index
export ENABLE_POST_LOAD_COMPUTATIONS=false
export JAVA_OPTS=-Xmx4g
/bin/rm -rf $INDEX_DIR/*; mkdir -p $INDEX_DIR
make build run
```

### Option 2: run with latest public docker image

The final option is to run the latest published public docker image as a container with an INDEX_DIR environment variable to specify where the Lucene indexes should live (make sure this directory exists):

```
# On Windows use export INDEX_DIR=c:/tmp/opentermhub/index
# On Windows if running within wsl use export INDEX_DIR=/mnt/c/tmp/opentermhub/index
export INDEX_DIR=/tmp/opentermhub/index
/bin/rm -rf $INDEX_DIR/*; mkdir -p $INDEX_DIR; chmod -R a+rwx $INDEX_DIR
docker run -d --rm --name open-termhub \
  -e JAVA_OPTS=-Xmx4g \
  -e ENABLE_POST_LOAD_COMPUTATIONS=false \
  -v "$INDEX_DIR":/index -p 8080:8080 wcinformatics/open-termhub:latest
```

**[Back to top](#step-by-step-instructions-with-sandbox-data)**


## View API Documentation

All three of the above options will yield a running server and you should now you should be able to access the Swagger UI pages:
* Swagger [http://localhost:8080/swagger-ui/index.html](http://localhost:8080/swagger-ui/index.html)
* FHIR R4 Swagger [http://localhost:8080/fhir/r4/swagger-ui/index.html](http://localhost:8080/fhir/r4/swagger-ui/index.html)
* FHIR R5 Swagger [http://localhost:8080/fhir/r5/swagger-ui/index.html](http://localhost:8080/fhir/r5/swagger-ui/index.html)

**[Back to top](#step-by-step-instructions-with-sandbox-data)**


## Loading SANDBOX data

The sandbox data is a collection of mini terminology assets derived from the major
vocabularies used in healthcare in the US including SNOMED, LOINC, RXNORM, ICD10.
This data exactly corresponds to the data in the "Sandbox" public project in TermHub
cloud server itself. Copies of these files exist in src/main/resources/data and so
can be loaded directly from here once the server is running.

Use one of the options above to ensure the server is running and then run the
following curl commands which will load the data from FHIR R5 CodeSystem and ConceptMap
resources.


#### Load Sandbox SNOMEDCT_US

```
curl -X POST 'http://localhost:8080/fhir/CodeSystem/$load' \
  -H 'Content-Type: multipart/form-data' \
  -F 'resource=@src/main/resources/data/CodeSystem-snomedct_us-sandbox-20260901-r5.json' | jq
```

#### Load Sandbox RXNORM

```
curl -X POST 'http://localhost:8080/fhir/CodeSystem/$load' \
  -H 'Content-Type: multipart/form-data' \
  -F 'resource=@src/main/resources/data/CodeSystem-rxnorm-sandbox-10052026-r5.json' | jq
```

#### Load Sandbox ICD10CM

```
curl -X POST 'http://localhost:8080/fhir/CodeSystem/$load' \
  -H 'Content-Type: multipart/form-data' \
  -F 'resource=@src/main/resources/data/CodeSystem-icd10cm-sandbox-2026-r5.json' | jq
```

#### Load Sandbox LOINC

```
curl -X POST 'http://localhost:8080/fhir/CodeSystem/$load' \
  -H 'Content-Type: multipart/form-data' \
  -F 'resource=@src/main/resources/data/CodeSystem-loinc-sandbox-2.83-r5.json' | jq
```

#### Load the SNOMEDCT_US to ICD10CM concept maps

```
curl -X POST 'http://localhost:8080/fhir/ConceptMap/$load' \
  -H 'Content-Type: multipart/form-data' \
  -F 'resource=@src/main/resources/data/ConceptMap-snomedct_us-icd10cm-sandbox-20260901-r5.json' | jq
```

#### Load the SNOMEDCT_US EXTENSION value set

```
curl -X POST 'http://localhost:8080/fhir/ValueSet/$load' \
  -H 'Content-Type: multipart/form-data' \
  -F 'resource=@src/main/resources/data/ValueSet-snomedct_us-extension-sandbox-20260901-r5.json' | jq
```

#### Load the SNOMEDCT_US CORE value set

```
curl -X POST 'http://localhost:8080/fhir/ValueSet/$load' \
  -H 'Content-Type: multipart/form-data' \
  -F 'resource=@src/main/resources/data/ValueSet-snomedct_us-core-sandbox-20260901-r5.json' | jq
```

After running the commands above, the running server should be loaded with the
specified data.  The entire runtime for this is about 1 min.

**[Back to top](#step-by-step-instructions-with-sandbox-data)**


## Demonstrating the Server

Now that we have data loaded, we can try a several curl commands to demonstrate
basic function. Alternatively, you can

[![Run in Postman](https://run.pstmn.io/button.svg)](postman-open-termhub-tutorial1.json).

### Testing the Terminology API

The following code block has a number of curl commands that test a few of the terminology API endpoints of the server to demonstrate basic function.

```
# Find terminologies (e.g. code systems)
curl -s "http://localhost:8080/terminology" | jq

# Find terminology metadata
id=`curl -s "http://localhost:8080/terminology" | jq -r '.items[0].id' | perl -pe 's/\r//;'`
curl -s "http://localhost:8080/terminology/$id/metadata" | jq

# Get a SNOMEDCT concept, or relationships, or trees by code
curl -s "http://localhost:8080/concept/SNOMEDCT_US/107907001" | jq
curl -s "http://localhost:8080/concept/SNOMEDCT_US/107907001/relationships" | jq
curl -s "http://localhost:8080/concept/SNOMEDCT_US/107907001/trees" | jq

# Perform a SNOMEDCT search with a word query
curl -s "http://localhost:8080/concept?terminology=SNOMEDCT_US&query=diabetes&include=minimal" | jq

# Perform a SNOMEDCT search with a code query
curl -s "http://localhost:8080/concept?terminology=SNOMEDCT_US&query=73211009&include=minimal" | jq

# Perform a SNOMEDCT search with just an ECL expression
curl -s -s "http://localhost:8080/concept?terminology=SNOMEDCT_US&expression=%3C%3C128927009&include=minimal" | jq

# Perform a SNOMEDCT search with a query and an ECL expression
curl -s "http://localhost:8080/concept?terminology=SNOMEDCT_US&query=gastrointestinal&expression=%3C%3C128927009&include=minimal" | jq

# Find mapsets (e.g. concept maps)
curl -s "http://localhost:8080/mapset" | jq

# Find mappings across all mapsets
curl -s "http://localhost:8080/mapping" | jq

# Find mapset mappings
curl -s "http://localhost:8080/mapset/SNOMEDCT_US-ICD10CM/mapping" | jq

# Find mappings in a particular mapset for a particular "from" code
curl -s "http://localhost:8080/mapset/SNOMEDCT_US-ICD10CM/mapping?query=300862005" | jq
curl -s "http://localhost:8080/mapset/SNOMEDCT_US-ICD10CM/mapping?query=from.code:300862005" | jq

# Find subsets (e.g. value sets)
curl -s "http://localhost:8080/subset" | jq

# Find members across all subsets
curl -s "http://localhost:8080/member" | jq

# Find subset members
curl -s "http://localhost:8080/subset/SNOMEDCT_US-EXTENSION/member" | jq

# Find members in a particular subset for a particular code
curl -s "http://localhost:8080/subset/SNOMEDCT_US-CORE/member?query=diabetes" | jq
curl -s "http://localhost:8080/subset/SNOMEDCT_US-CORE/member?query=name:diabetes" | jq

# Find concepts using an ECL Expression for this subset
curl -s "http://localhost:8080/concept?terminology=SNOMEDCT_US&query=diabetes&expression=%5E900000000000207008&include=minimal" | jq

# Find concept using bulk search
# NOTE: Must have carriage return between each term and content type must be text/plain
# NOTE: Limit is the number of results to return for each term
# NOTE: the handler=browser does a form of search that matches what the embedded browser does (leave blank for default lookup)
curl -s -X POST "http://localhost:8080/concept/bulk?terminology=SNOMEDCT_US&limit=1&active=true&handler=browser" -H 'Content-Type: text/plain'  --data-binary $'heart\nprocedure' | jq
```

### Testing the FHIR R4 API

The following code block has a number of curl commands that test a few of the FHIR R4 API endpoints of the server to demonstrate basic function.

```
# Find CodeSystems
curl -s 'http://localhost:8080/fhir/r4/CodeSystem' | jq

# Perform a SNOMEDCT CodeSystem $lookup for a code
curl -s 'http://localhost:8080/fhir/r4/CodeSystem/$lookup?system=http://snomed.info/sct&code=73211009' | jq

# Find ConceptMaps
curl -s 'http://localhost:8080/fhir/r4/ConceptMap' | jq

# Perform a ConceptMap $translate to find "target" codes for a SNOMEDCT code
curl -s 'http://localhost:8080/fhir/r4/ConceptMap/$translate?url=http://snomed.info/sct?fhir_cm=6011000124106-instance&system=http://snomed.info/sct&code=300862005' | jq

# Find implied ValueSets for CodeSystem and explicit value set
curl -s 'http://localhost:8080/fhir/r4/ValueSet' | jq
curl -s 'http://localhost:8080/fhir/r4/ValueSet?url=http://snomed.info/sct?fhir_vs' | jq
curl -s 'http://localhost:8080/fhir/r4/ValueSet?url=http://snomed.info/sct?fhir_vs=731000124108-instance' | jq

# Get a value set by id (pick the first one)
id=`curl -s 'http://localhost:8080/fhir/r4/ValueSet' | jq -r '.entry[0].resource.id' | perl -pe 's/\r//;'`
curl -s "http://localhost:8080/fhir/r4/ValueSet/$id" | jq

# Perform an $expand operation on the implicit ValueSet representing SNOMEDCT
curl -s 'http://localhost:8080/fhir/r4/ValueSet/$expand?url=http://snomed.info/sct?fhir_vs' | jq

# Perform an $expand operation on an explicit value set
curl -s 'http://localhost:8080/fhir/r4/ValueSet/$expand?url=http://snomed.info/sct?fhir_vs=731000124108-instance' | jq

# Perform a SNOMEDCT search via a ValueSet $expand with a filter parameter
curl -s 'http://localhost:8080/fhir/r4/ValueSet/$expand?url=http://snomed.info/sct?fhir_vs&filter=diabetes' | jq
curl -s 'http://localhost:8080/fhir/r4/ValueSet/$expand?url=http://snomed.info/sct?fhir_vs=900000000000207008-instance&filter=diabetes' | jq

# Perform a SNOMEDCT search via a ValueSet $expand with a filter and an ECL expression
curl -s 'http://localhost:8080/fhir/r4/ValueSet/$expand?url=http://snomed.info/sct?fhir_vs=ecl/%3C%3C128927009&filter=gastrointestinal' | jq
```

### Testing the FHIR R5 API

The following code block has a number of curl commands that test a few of the FHIR R5 API endpoints of the server to demonstrate basic function.

```
# Find CodeSystems
curl -s 'http://localhost:8080/fhir/r5/CodeSystem' | jq

# Perform a SNOMEDCT CodeSystem $lookup for a code
curl -s 'http://localhost:8080/fhir/r5/CodeSystem/$lookup?system=http://snomed.info/sct&code=73211009' | jq

# Find ConceptMaps
curl -s 'http://localhost:8080/fhir/r5/ConceptMap' | jq

# Perform a ConceptMap $translate to find "target" codes for a SNOMEDCT code
curl -s 'http://localhost:8080/fhir/r5/ConceptMap/$translate?url=http://snomed.info/sct?fhir_cm=6011000124106-instance&system=http://snomed.info/sct&sourceCode=300862005' | jq

# Find implied ValueSets for CodeSystems and explicit value sets
curl -s 'http://localhost:8080/fhir/r5/ValueSet' | jq
curl -s 'http://localhost:8080/fhir/r5/ValueSet?url=http://snomed.info/sct?fhir_vs' | jq
curl -s 'http://localhost:8080/fhir/r5/ValueSet?url=http://snomed.info/sct?fhir_vs=731000124108-instance' | jq

# Get a value set by id (pick the first one)
id=`curl -s 'http://localhost:8080/fhir/r5/ValueSet' | jq -r '.entry[0].resource.id' | perl -pe 's/\r//;'`
curl -s "http://localhost:8080/fhir/r5/ValueSet/$id" | jq

# Perform an $expand operation on the implicit ValueSet representing SNOMEDCT
curl -s 'http://localhost:8080/fhir/r5/ValueSet/$expand?url=http://snomed.info/sct?fhir_vs' | jq

# Perform an $expand operation on an explicit value set
curl -s 'http://localhost:8080/fhir/r5/ValueSet/$expand?url=http://snomed.info/sct?fhir_vs=731000124108-instance' | jq

# Perform a SNOMEDCT search via a ValueSet $expand with a filter parameter
curl -s 'http://localhost:8080/fhir/r5/ValueSet/$expand?url=http://snomed.info/sct?fhir_vs&filter=diabetes' | jq
curl -s 'http://localhost:8080/fhir/r5/ValueSet/$expand?url=http://snomed.info/sct?fhir_vs=900000000000207008-instance&filter=diabetes' | jq

# Perform a SNOMEDCT search via a ValueSet $expand with a filter and an ECL expression
curl -s 'http://localhost:8080/fhir/r5/ValueSet/$expand?url=http://snomed.info/sct?fhir_vs=ecl/%3C%3C128927009&filter=gastrointestinal' | jq
```

**[Back to top](#step-by-step-instructions-with-sandbox-data)**

### ValueSet create, update, delete, and anonymous operations

The FHIR ValueSet endpoints (R4 shown; replace `r4` with `r5` for R5) support create (POST), read, search,
update (PUT), and delete. Update replaces the value set under the same id; PUT to an unknown id returns 405
(update-as-create is not supported). `$expand` and `$validate-code` also accept an anonymous value set in a
POSTed `Parameters` body; it is evaluated but not stored. These calls are rejected with 403 in read-only mode.

```
# Create a value set (note the returned id)
cat > vs.json <<'EOF'
{ "resourceType": "ValueSet", "url": "http://example.org/vs/demo", "version": "1", "title": "Demo",
  "name": "Demo", "publisher": "Demo", "status": "active",
  "compose": { "include": [ { "system": "http://snomed.info/sct",
    "concept": [ { "code": "73211009" }, { "code": "170742000" } ] } ] } }
EOF
id=`curl -s -X POST 'http://localhost:8080/fhir/r4/ValueSet' -H 'Content-Type: application/fhir+json' -d @vs.json | jq -r '.id'`

# Update it (the body id must match the URL id)
jq --arg id "$id" '.id = $id | .title = "Demo v2"' vs.json > vs2.json
curl -s -X PUT "http://localhost:8080/fhir/r4/ValueSet/$id" -H 'Content-Type: application/fhir+json' -d @vs2.json | jq

# Expand an anonymous value set
jq '{resourceType: "Parameters", parameter: [{name: "valueSet", resource: .}]}' vs.json > expand.json
curl -s -X POST 'http://localhost:8080/fhir/r4/ValueSet/$expand' -H 'Content-Type: application/fhir+json' -d @expand.json | jq

# Validate a code against an anonymous value set
jq '{resourceType: "Parameters", parameter: [{name: "valueSet", resource: .},
  {name: "code", valueCode: "73211009"}, {name: "system", valueUri: "http://snomed.info/sct"}]}' vs.json > validate.json
curl -s -X POST 'http://localhost:8080/fhir/r4/ValueSet/$validate-code' -H 'Content-Type: application/fhir+json' -d @validate.json | jq

# Delete it
curl -s -X DELETE "http://localhost:8080/fhir/r4/ValueSet/$id"
```

**[Back to top](#step-by-step-instructions-with-sandbox-data)**


### View in Browser

Once data is loaded, you can visualize it within the embedded terminology browser.

See [http://localhost:8080/index.html](http://localhost:8080/index.html)

This is a locally-available version of the TermHub browser that lets you interact with the
content loaded into the open termhub container. The hierarchy stuff will only work
properly if you use `ENABLE_POST_LOAD_COMPUTATIONS=true` when loading data.

**[Back to top](#step-by-step-instructions-with-sandbox-data)**

