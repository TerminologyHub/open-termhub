/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.fhir.r4.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Set;
import java.util.stream.Collectors;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.BundleEntryComponent;
import org.hl7.fhir.r4.model.CapabilityStatement;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Enumerations.PublicationStatus;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.UriType;
import org.hl7.fhir.r4.model.ValueSet;
import org.hl7.fhir.r4.model.ValueSet.ConceptSetComponent;
import org.hl7.fhir.r4.model.ValueSet.ConceptSetFilterComponent;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionContainsComponent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;

/**
 * FHIR R4 ingest of Regenstrief-style ad hoc ValueSets (missing version, filters).
 */
@AutoConfigureMockMvc
@TestMethodOrder(OrderAnnotation.class)
@TestPropertySource(properties = {
    "lucene.index.directory=build/index/lucene-fhir-r4-adhoc"
})
public class AdHocValueSetR4UnitTest extends AbstractFhirR4ServerTest {

  /** FHIR ValueSet path. */
  private static final String FHIR_VALUESET = "/fhir/r4/ValueSet";

  /** FHIR CodeSystem path. */
  private static final String FHIR_CODESYSTEM = "/fhir/r4/CodeSystem";

  /** FHIR transaction path (HAPI @Transaction is POST to the FHIR base). */
  private static final String FHIR_TRANSACTION = "/fhir/r4";

  /** LOINC sandbox version from CodeSystem-loinc-sandbox-2.83-r4.json. */
  private static final String LOINC_SANDBOX_VERSION = "2.83";

  /** The port. */
  @LocalServerPort
  private int port;

  /** The rest template. */
  @Autowired
  private TestRestTemplate restTemplate;

  /** The parser. */
  private static IParser parser;

  /**
   * Always reload this class's own index; a prior class may have left setupOnce=true.
   *
   * @throws Exception the exception
   */
  @BeforeAll
  @Override
  public void setupData() throws Exception {
    setSetupOnce(false);
    super.setupData();
  }

  /**
   * Sets the up once.
   *
   * @throws Exception the exception
   */
  @BeforeAll
  public void setUpParser() throws Exception {
    parser = FhirContext.forR4().newJsonParser();
  }

  /**
   * Extensional POST without version injects the loaded LOINC version.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(1)
  public void testExtensionalPostInjectsLoincVersion() throws Exception {
    final ValueSet created = postValueSet("data/ValueSet-adhoc-sars-cov-2-aoe.json");
    assertEquals(LOINC_SANDBOX_VERSION, created.getVersion());
    assertTrue(created.hasCompose());
    assertEquals(3, created.getCompose().getIncludeFirstRep().getConcept().size());

    final ValueSet read = getValueSet(created.getIdPart());
    assertEquals(LOINC_SANDBOX_VERSION, read.getVersion());
    assertEquals("active", read.getStatus().toCode());
    assertFalse(read.getUseContext().isEmpty());
    assertFalse(read.getIdentifier().isEmpty());
    assertFalse(read.getContact().isEmpty());
    assertEquals("http://loinc.org", read.getCompose().getIncludeFirstRep().getSystem());
  }

  /**
   * Transaction bundle with extensional and intensional entries succeeds.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(2)
  public void testMixedTransactionSucceeds() throws Exception {
    final String json = readClasspath("data/Bundle-adhoc-mixed-valuesets.json");
    final ResponseEntity<String> response = postFhir(FHIR_TRANSACTION, json);
    assertEquals(HttpStatus.OK, response.getStatusCode());
    final Bundle bundle = parser.parseResource(Bundle.class, response.getBody());
    assertEquals(2, bundle.getEntry().size());
    for (final BundleEntryComponent entry : bundle.getEntry()) {
      assertNotNull(entry.getResponse());
      assertTrue(entry.getResponse().getStatus().startsWith("200")
          || entry.getResponse().getStatus().startsWith("201"),
          "Entry should succeed: " + entry.getResponse().getStatus());
      assertTrue(entry.getResource() instanceof ValueSet);
      final ValueSet vs = (ValueSet) entry.getResource();
      assertEquals(LOINC_SANDBOX_VERSION, vs.getVersion());
    }
  }

  /**
   * Intensional filter = expands matching synthetic LOINC properties.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(3)
  public void testEqualsFilterExpandAndRoundTrip() throws Exception {
    postCodeSystem("data/CodeSystem-adhoc-filter-props.json");
    final ValueSet created = postValueSet("data/ValueSet-adhoc-hl7-attachment-eq.json");
    assertEquals("2.83", created.getVersion());
    assertEquals(PublicationStatus.ACTIVE, created.getStatus());
    assertFalse(created.getUseContext().isEmpty());
    assertFalse(created.getIdentifier().isEmpty());
    final ConceptSetComponent include = created.getCompose().getIncludeFirstRep();
    assertEquals(1, include.getFilter().size());
    final ConceptSetFilterComponent filter = include.getFilterFirstRep();
    assertEquals("ValidHL7AttachmentRequest", filter.getProperty());
    assertEquals("=", filter.getOp().toCode());
    assertEquals("Y", filter.getValue());

    final ValueSet expanded = expandByUrl("http://example.org/vs/valid-hl7-attachment-requests");
    assertNotNull(expanded.getExpansion());
    final Set<String> codes = expanded.getExpansion().getContains().stream()
        .map(ValueSetExpansionContainsComponent::getCode).collect(Collectors.toSet());
    assertEquals(Set.of("A-YES"), codes);
    assertFalse(expanded.getCompose().getIncludeFirstRep().getFilter().isEmpty());
  }

  /**
   * Intensional regex filter expands matching properties and preserves draft status.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(4)
  public void testRegexFilterExpandAndDraftStatus() throws Exception {
    postCodeSystem("data/CodeSystem-adhoc-filter-props.json");
    final ValueSet created = postValueSet("data/ValueSet-adhoc-hl7-attachment-regex.json");
    assertEquals("2.83", created.getVersion());
    assertEquals(PublicationStatus.DRAFT, created.getStatus());
    final ConceptSetFilterComponent filter =
        created.getCompose().getIncludeFirstRep().getFilterFirstRep();
    assertEquals("regex", filter.getOp().toCode());

    final ValueSet expanded = expandByUrl("http://example.org/vs/valid-hl7-attachment-responses");
    final Set<String> codes = expanded.getExpansion().getContains().stream()
        .map(ValueSetExpansionContainsComponent::getCode).collect(Collectors.toSet());
    assertEquals(Set.of("A-YES", "A-NO", "A-RANK"), codes);
    assertEquals(PublicationStatus.DRAFT, getValueSet(created.getIdPart()).getStatus());
  }

  /**
   * Loaded Subset $validate-code: member hit, miss, wrong system, coding.system, instance+url,
   * unknown url.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(5)
  public void testValidateCodeLoadedSubset() throws Exception {
    final String vsUrl = "http://loinc.org/vs/loincs-for-sars-cov-2-aoe";
    final ValueSet created = ensureValueSet("data/ValueSet-adhoc-sars-cov-2-aoe.json", vsUrl);
    final String memberCode = "65222-2";
    final String system = "http://loinc.org";

    final Parameters hit = validateCodeByUrl(vsUrl, memberCode, system);
    assertTrue(hit.getParameterBool("result"), parser.encodeResourceToString(hit));
    assertTrue(hit.hasParameter("display"), "display should be set for member hit");

    final Parameters miss = validateCodeByUrl(vsUrl, "99999-9", system);
    assertFalse(miss.getParameterBool("result"), parser.encodeResourceToString(miss));

    final Parameters wrongSystem = validateCodeByUrl(vsUrl, memberCode, "http://example.org/other");
    assertFalse(wrongSystem.getParameterBool("result"), parser.encodeResourceToString(wrongSystem));

    final Parameters codingSystem = validateCodeByCoding(vsUrl, system, memberCode);
    assertTrue(codingSystem.getParameterBool("result"), parser.encodeResourceToString(codingSystem));

    final Parameters byId = validateCodeById(created.getIdPart(), vsUrl, memberCode, system);
    assertTrue(byId.getParameterBool("result"), parser.encodeResourceToString(byId));

    final ResponseEntity<String> unknown = restTemplate.getForEntity(
        "http://localhost:" + port + FHIR_VALUESET
            + "/$validate-code?url={url}&code={code}&system={system}",
        String.class, "http://loinc.org/vs/does-not-exist", memberCode, system);
    assertEquals(HttpStatus.NOT_FOUND, unknown.getStatusCode(), unknown.getBody());
    assertNotNull(unknown.getBody());
    assertTrue(unknown.getBody().contains("OperationOutcome"), unknown.getBody());
    assertFalse(unknown.getBody().contains("HAPI-0436"), unknown.getBody());
  }

  /**
   * POST $expand and $validate-code with an anonymous (inline) ValueSet; nothing is persisted.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(6)
  public void testInlineExpandAndValidateCode() throws Exception {
    postCodeSystem("data/CodeSystem-adhoc-filter-props.json");
    final String vsUrl = "http://example.org/vs/inline-anonymous";
    final ValueSet inline = adhocValueSet(null, vsUrl, "1", "Inline anonymous", "A-YES", "A-RANK");

    final Parameters expandParams = new Parameters();
    expandParams.addParameter().setName("valueSet").setResource(inline);
    final ResponseEntity<String> expandResponse =
        postFhir(FHIR_VALUESET + "/$expand", parser.encodeResourceToString(expandParams));
    assertEquals(HttpStatus.OK, expandResponse.getStatusCode(), expandResponse.getBody());
    final ValueSet expanded = parser.parseResource(ValueSet.class, expandResponse.getBody());
    final Set<String> codes = expanded.getExpansion().getContains().stream()
        .map(ValueSetExpansionContainsComponent::getCode).collect(Collectors.toSet());
    assertEquals(Set.of("A-YES", "A-RANK"), codes);

    final Parameters hit = validateCodeInline(inline, "A-YES");
    assertTrue(hit.getParameterBool("result"), parser.encodeResourceToString(hit));
    final Parameters miss = validateCodeInline(inline, "A-NO");
    assertFalse(miss.getParameterBool("result"), parser.encodeResourceToString(miss));

    final ResponseEntity<String> search = restTemplate.getForEntity(
        "http://localhost:" + port + FHIR_VALUESET + "?url={url}", String.class, vsUrl);
    assertEquals(HttpStatus.OK, search.getStatusCode(), search.getBody());
    assertTrue(parser.parseResource(Bundle.class, search.getBody()).getEntry().isEmpty(),
        search.getBody());
  }

  /**
   * PUT replaces a loaded ValueSet under the same id; rejects unknown ids, id mismatch, and
   * url/version conflicts; and the CapabilityStatement advertises update.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(7)
  public void testUpdateValueSet() throws Exception {
    postCodeSystem("data/CodeSystem-adhoc-filter-props.json");
    final String vsUrl = "http://example.org/vs/update-target";
    final ResponseEntity<String> createResponse = postFhir(FHIR_VALUESET, parser
        .encodeResourceToString(adhocValueSet(null, vsUrl, "1", "Update target", "A-YES")));
    assertEquals(HttpStatus.CREATED, createResponse.getStatusCode(), createResponse.getBody());
    final String id =
        parser.parseResource(ValueSet.class, createResponse.getBody()).getIdElement().getIdPart();

    final ResponseEntity<String> updateResponse = putValueSet(id,
        adhocValueSet(id, vsUrl, "1", "Update target v2", "A-NO", "A-RANK"));
    assertEquals(HttpStatus.OK, updateResponse.getStatusCode(), updateResponse.getBody());

    final ValueSet read = getValueSet(id);
    assertEquals("Update target v2", read.getTitle());
    final Set<String> codes = expandByUrl(vsUrl).getExpansion().getContains().stream()
        .map(ValueSetExpansionContainsComponent::getCode).collect(Collectors.toSet());
    assertEquals(Set.of("A-NO", "A-RANK"), codes);
    final ResponseEntity<String> search = restTemplate.getForEntity(
        "http://localhost:" + port + FHIR_VALUESET + "?url={url}", String.class, vsUrl);
    assertEquals(1, parser.parseResource(Bundle.class, search.getBody()).getEntry().size(),
        search.getBody());

    final ResponseEntity<String> unknown = putValueSet("does-not-exist",
        adhocValueSet("does-not-exist", vsUrl, "1", "Unknown", "A-YES"));
    assertEquals(HttpStatus.METHOD_NOT_ALLOWED, unknown.getStatusCode(), unknown.getBody());

    final ResponseEntity<String> mismatch =
        putValueSet(id, adhocValueSet("other-id", vsUrl, "1", "Mismatch", "A-YES"));
    assertEquals(HttpStatus.BAD_REQUEST, mismatch.getStatusCode(), mismatch.getBody());

    final ValueSet other = ensureValueSet("data/ValueSet-adhoc-deprecated-loinc.json",
        "http://loinc.org/vs/deprecated-loinc-terms");
    final ResponseEntity<String> conflict = putValueSet(id,
        adhocValueSet(id, other.getUrl(), other.getVersion(), "Conflict", "A-YES"));
    assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode(), conflict.getBody());
    assertEquals("Update target v2", getValueSet(id).getTitle());

    final ResponseEntity<String> metadata = restTemplate
        .getForEntity("http://localhost:" + port + FHIR_TRANSACTION + "/metadata", String.class);
    final CapabilityStatement cs = parser.parseResource(CapabilityStatement.class, metadata.getBody());
    assertTrue(cs.getRestFirstRep().getResource().stream()
        .filter(r -> "ValueSet".equals(r.getType())).flatMap(r -> r.getInteraction().stream())
        .anyMatch(i -> i.getCode() == CapabilityStatement.TypeRestfulInteraction.UPDATE),
        metadata.getBody());
  }

  /**
   * PUT bodies that the loader would reject are refused before the stored ValueSet is removed.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(8)
  public void testFailedUpdateKeepsValueSet() throws Exception {
    postCodeSystem("data/CodeSystem-adhoc-filter-props.json");
    final String vsUrl = "http://example.org/vs/update-safety";
    final ResponseEntity<String> createResponse = postFhir(FHIR_VALUESET, parser
        .encodeResourceToString(adhocValueSet(null, vsUrl, "1", "Update safety", "A-YES")));
    assertEquals(HttpStatus.CREATED, createResponse.getStatusCode(), createResponse.getBody());
    final String id =
        parser.parseResource(ValueSet.class, createResponse.getBody()).getIdElement().getIdPart();

    final ResponseEntity<String> notValueSet = putJson(id,
        "{\"resourceType\":\"Patient\",\"id\":\"" + id + "\",\"url\":\"" + vsUrl + "\"}");
    assertEquals(HttpStatus.BAD_REQUEST, notValueSet.getStatusCode(), notValueSet.getBody());
    assertEquals("Update safety", getValueSet(id).getTitle());

    final ValueSet noCodeSystem = adhocValueSet(id, vsUrl, null, "No code system", "A-YES");
    noCodeSystem.getCompose().getIncludeFirstRep().setSystem("http://example.org/not-loaded");
    final ResponseEntity<String> versionMissing = putValueSet(id, noCodeSystem);
    assertEquals(HttpStatus.BAD_REQUEST, versionMissing.getStatusCode(), versionMissing.getBody());
    assertEquals("Update safety", getValueSet(id).getTitle());

    final String otherUrl = "http://example.org/vs/update-safety-other";
    final ResponseEntity<String> otherResponse = postFhir(FHIR_VALUESET, parser.encodeResourceToString(
        adhocValueSet(null, otherUrl, LOINC_SANDBOX_VERSION, "Update safety other", "A-NO")));
    assertEquals(HttpStatus.CREATED, otherResponse.getStatusCode(), otherResponse.getBody());
    final ResponseEntity<String> injectedConflict =
        putValueSet(id, adhocValueSet(id, otherUrl, null, "Injected conflict", "A-YES"));
    assertEquals(HttpStatus.CONFLICT, injectedConflict.getStatusCode(), injectedConflict.getBody());
    assertEquals("Update safety", getValueSet(id).getTitle());
  }

  /**
   * Builds an extensional ValueSet over the ad hoc filter-props code system.
   *
   * @param id the id (may be null)
   * @param url the url
   * @param version the version
   * @param title the title
   * @param codes the member codes
   * @return the value set
   */
  private static ValueSet adhocValueSet(final String id, final String url, final String version,
    final String title, final String... codes) {
    final ValueSet vs = new ValueSet();
    vs.setId(id);
    vs.setUrl(url);
    vs.setVersion(version);
    vs.setTitle(title);
    vs.setName(title.replace(" ", ""));
    vs.setPublisher("AdHoc Filter Test");
    vs.setStatus(PublicationStatus.ACTIVE);
    final ConceptSetComponent include = vs.getCompose().addInclude();
    include.setSystem("http://example.org/adhoc-loinc-props");
    for (final String code : codes) {
      include.addConcept().setCode(code);
    }
    return vs;
  }

  /**
   * Validate code against an inline ValueSet via POST.
   *
   * @param inline the inline value set
   * @param code the code
   * @return the parameters
   */
  private Parameters validateCodeInline(final ValueSet inline, final String code) {
    final Parameters params = new Parameters();
    params.addParameter().setName("valueSet").setResource(inline);
    params.addParameter().setName("code").setValue(new CodeType(code));
    params.addParameter().setName("system")
        .setValue(new UriType("http://example.org/adhoc-loinc-props"));
    final ResponseEntity<String> response =
        postFhir(FHIR_VALUESET + "/$validate-code", parser.encodeResourceToString(params));
    assertEquals(HttpStatus.OK, response.getStatusCode(), response.getBody());
    return parser.parseResource(Parameters.class, response.getBody());
  }

  /**
   * Put value set.
   *
   * @param id the id
   * @param vs the value set
   * @return the response entity
   */
  private ResponseEntity<String> putValueSet(final String id, final ValueSet vs) {
    return putJson(id, parser.encodeResourceToString(vs));
  }

  /**
   * Put raw JSON to a ValueSet id.
   *
   * @param id the id
   * @param json the json
   * @return the response entity
   */
  private ResponseEntity<String> putJson(final String id, final String json) {
    final HttpHeaders headers = new HttpHeaders();
    headers.set("Content-Type", "application/fhir+json");
    return restTemplate.exchange("http://localhost:" + port + FHIR_VALUESET + "/" + id,
        HttpMethod.PUT, new HttpEntity<>(json, headers), String.class);
  }

  /**
   * Post value set.
   *
   * @param classpath the classpath
   * @return the value set
   * @throws Exception the exception
   */
  private ValueSet postValueSet(final String classpath) throws Exception {
    final ResponseEntity<String> response = postFhir(FHIR_VALUESET, readClasspath(classpath));
    assertTrue(response.getStatusCode() == HttpStatus.CREATED
        || response.getStatusCode() == HttpStatus.OK, response.getBody());
    return parser.parseResource(ValueSet.class, response.getBody());
  }

  /**
   * Ensures a ValueSet is loaded; reuses an existing one when a prior test already posted it.
   *
   * @param classpath the classpath
   * @param url the value set url
   * @return the value set
   * @throws Exception the exception
   */
  private ValueSet ensureValueSet(final String classpath, final String url) throws Exception {
    final ResponseEntity<String> search = restTemplate.getForEntity(
        "http://localhost:" + port + FHIR_VALUESET + "?url={url}", String.class, url);
    if (search.getStatusCode() == HttpStatus.OK && search.getBody() != null) {
      final Bundle bundle = parser.parseResource(Bundle.class, search.getBody());
      if (bundle.getEntry() != null && !bundle.getEntry().isEmpty()
          && bundle.getEntryFirstRep().getResource() instanceof ValueSet) {
        return (ValueSet) bundle.getEntryFirstRep().getResource();
      }
    }
    return postValueSet(classpath);
  }

  /**
   * Post code system. Ignore conflict if already loaded.
   *
   * @param classpath the classpath
   * @throws Exception the exception
   */
  private void postCodeSystem(final String classpath) throws Exception {
    final ResponseEntity<String> response = postFhir(FHIR_CODESYSTEM, readClasspath(classpath));
    assertTrue(response.getStatusCode() == HttpStatus.CREATED
        || response.getStatusCode() == HttpStatus.OK
        || response.getStatusCode() == HttpStatus.CONFLICT, response.getBody());
  }

  /**
   * Gets the value set.
   *
   * @param id the id
   * @return the value set
   */
  private ValueSet getValueSet(final String id) {
    final ResponseEntity<String> response =
        restTemplate.getForEntity("http://localhost:" + port + FHIR_VALUESET + "/" + id,
            String.class);
    assertEquals(HttpStatus.OK, response.getStatusCode());
    return parser.parseResource(ValueSet.class, response.getBody());
  }

  /**
   * Expand by url.
   *
   * @param url the url
   * @return the value set
   */
  private ValueSet expandByUrl(final String url) {
    final ResponseEntity<String> response = restTemplate.getForEntity(
        "http://localhost:" + port + FHIR_VALUESET + "/$expand?url={url}&includeDefinition=true",
        String.class, url);
    assertEquals(HttpStatus.OK, response.getStatusCode(), response.getBody());
    return parser.parseResource(ValueSet.class, response.getBody());
  }

  /**
   * Validate code by value set url.
   *
   * @param url the value set url
   * @param code the code
   * @param system the system
   * @return the parameters
   */
  private Parameters validateCodeByUrl(final String url, final String code, final String system) {
    final ResponseEntity<String> response = restTemplate.getForEntity(
        "http://localhost:" + port + FHIR_VALUESET
            + "/$validate-code?url={url}&code={code}&system={system}",
        String.class, url, code, system);
    assertEquals(HttpStatus.OK, response.getStatusCode(), response.getBody());
    return parser.parseResource(Parameters.class, response.getBody());
  }

  /**
   * Validate code using coding.system and coding.code query params.
   *
   * @param url the value set url
   * @param system the coding system
   * @param code the coding code
   * @return the parameters
   */
  private Parameters validateCodeByCoding(final String url, final String system,
    final String code) {
    final ResponseEntity<String> response = restTemplate.getForEntity(
        "http://localhost:" + port + FHIR_VALUESET
            + "/$validate-code?url={url}&coding={coding}",
        String.class, url, system + "|" + code);
    assertEquals(HttpStatus.OK, response.getStatusCode(), response.getBody());
    return parser.parseResource(Parameters.class, response.getBody());
  }

  /**
   * Validate code by ValueSet id, also passing url.
   *
   * @param id the value set id
   * @param url the url
   * @param code the code
   * @param system the system
   * @return the parameters
   */
  private Parameters validateCodeById(final String id, final String url, final String code,
    final String system) {
    final ResponseEntity<String> response = restTemplate.getForEntity(
        "http://localhost:" + port + FHIR_VALUESET
            + "/{id}/$validate-code?url={url}&code={code}&system={system}",
        String.class, id, url, code, system);
    assertEquals(HttpStatus.OK, response.getStatusCode(), response.getBody());
    return parser.parseResource(Parameters.class, response.getBody());
  }

  /**
   * Post fhir.
   *
   * @param path the path
   * @param json the json
   * @return the response entity
   */
  private ResponseEntity<String> postFhir(final String path, final String json) {
    final HttpHeaders headers = new HttpHeaders();
    headers.set("Content-Type", "application/fhir+json");
    return restTemplate.postForEntity("http://localhost:" + port + path,
        new HttpEntity<>(json, headers), String.class);
  }

  /**
   * Read classpath.
   *
   * @param path the path
   * @return the string
   * @throws Exception the exception
   */
  private static String readClasspath(final String path) throws Exception {
    return Files.readString(new ClassPathResource(path).getFile().toPath(), StandardCharsets.UTF_8);
  }

  /**
   * Teardown. POSTed CodeSystems/ValueSets must not leak into later FHIR R4 tests.
   */
  @AfterAll
  public static void teardown() {
    setSetupOnce(false);
  }
}
