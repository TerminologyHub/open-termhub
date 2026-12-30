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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.BundleEntryComponent;
import org.hl7.fhir.r4.model.Bundle.BundleType;
import org.hl7.fhir.r4.model.CapabilityStatement;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.CodeSystem.CodeSystemHierarchyMeaning;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.ConceptMap;
import org.hl7.fhir.r4.model.Enumerations.PublicationStatus;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.OperationDefinition;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ResourceType;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.TerminologyCapabilities;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.json.JacksonTester;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.app.ServerMode;
import com.wci.termhub.fhir.util.CodeSystemLookupCache;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.fhir.util.LoincValueSetHelper;
import com.wci.termhub.model.Mapset;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Subset;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.CodeSystemLoaderUtil;
import com.wci.termhub.util.TerminologyUtility;
import com.wci.termhub.util.ThreadLocalMapper;
import com.wci.termhub.util.ValueSetLoaderUtil;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.FhirVersionEnum;
import ca.uhn.fhir.parser.IParser;

/**
 * Class tests for FhirR4Tests. Tests the functionality of the FHIR R4 endpoints, CodeSystem,
 * ValueSet, and ConceptMap. All passed ids MUST be lowercase, so they match our internally set
 * id's. With server.mode=regenstrief, LOINC LL/LG value sets from CodeSystem-loinc-sandbox-2.83-r4
 * (e.g. LL1772-4) are exposed via ValueSet search by url and read by id.
 */
@AutoConfigureMockMvc
@TestMethodOrder(OrderAnnotation.class)
@TestPropertySource(properties = "server.mode=default")
public class FhirR4RestUnitTest extends AbstractFhirR4ServerTest {

  /**
   * The logger.
   */
  private static final Logger LOGGER = LoggerFactory.getLogger(FhirR4RestUnitTest.class);

  /**
   * The port.
   */
  @LocalServerPort
  private int port;

  /**
   * The rest template.
   */
  @Autowired
  private TestRestTemplate restTemplate;

  /**
   * local host prefix.
   */
  private static final String LOCALHOST = "http://localhost:";

  /**
   * The fhir metadata.
   */
  private static final String FHIR_METADATA = "/fhir/r4/metadata";

  /**
   * Fhir url paths.
   */
  private static final String FHIR_CODESYSTEM = "/fhir/r4/CodeSystem";

  /**
   * The Constant FHIR_CONCEPTMAP.
   */
  private static final String FHIR_CONCEPTMAP = "/fhir/r4/ConceptMap";

  /**
   * The fhir VS path.
   */
  private static final String FHIR_VALUESET = "/fhir/r4/ValueSet";

  /** LL value set id from CodeSystem-loinc-sandbox-2.83-r4 (ANSWER_LIST_ID). */
  private static final String LL_VS_ID = "LL1772-4";

  /** LL value set url (/vs form). */
  private static final String LL_VS_URL = "http://loinc.org/vs/LL1772-4";

  /** LOINC sandbox concept with both {@code status} and {@code STATUS} properties. */
  private static final String LOINC_STATUS_TEST_CODE = "LG50982-4";

  /** Provider appends useSupplement/displayLanguage to the lookup cache key. */
  private static final String LOOKUP_KEY_SUFFIX = "|useSupplement=|displayLanguage=";

  /** LOINC sandbox version from CodeSystem-loinc-sandbox-2.83-r4.json. */
  private static final String LOINC_SANDBOX_VERSION = "2.83";

  /** The Constant FIND. */
  private static final int FIND = 10;

  /** The Constant DELETE. */
  private static final int DELETE = 20;

  /**
   * The parser.
   */
  private static IParser parser;

  /**
   * The object mapper.
   */
  private JsonMapper objectMapper = null;

  /**
   * The search service.
   */
  @Autowired
  private EntityRepositoryService searchService;

  /** LOINC LL/LG helper (Regenstrief mode flag). */
  @Autowired
  private LoincValueSetHelper loincValueSetHelper;

  /**
   * Sets the up once.
   *
   * @throws Exception the exception
   */
  @BeforeAll
  public void setUpOnce() throws Exception {
    parser = FhirContext.forR4().newJsonParser();

  }

  /**
   * Sets the up.
   */
  @BeforeEach
  public void setUp() {
    // The object mapper
    objectMapper = ThreadLocalMapper.get();
    JacksonTester.initFields(this, objectMapper);
  }

  /**
   * Test versions.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testVersions() throws Exception {
    // Arrange
    final String endpoint = LOCALHOST + port + "/fhir/r4/$versions";

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Parameters data = parser.parseResource(Parameters.class, content);

    // Assert
    assertNotNull(data);
    LOGGER.info("  parameters = {}", parser.encodeResourceToString(data));
    // Exactly 2 entries
    assertEquals(2, data.getParameter().size());
    // Server version matches (this will get set to a real value by docker)
    assertEquals("override-in-build-process", data.getParameter("version").getValue().toString());
    // FHIR version matches
    assertEquals("4.0.1", data.getParameter("fhirVersion").getValue().toString());
  }

  /**
   * Test code system search.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testMetadata() throws Exception {
    // Arrange
    final String endpoint = LOCALHOST + port + FHIR_METADATA;

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final CapabilityStatement data = parser.parseResource(CapabilityStatement.class, content);

    // Assert
    assertNotNull(data);
    LOGGER.info("  metadata = {}", parser.encodeResourceToString(data));
    assertEquals(ResourceType.CapabilityStatement, data.getResourceType());
    assertNotNull(data.getStatus());
    assertNotNull(data.getDate());
    assertNotNull(data.getFhirVersion());
    assertNotNull(data.getFormat());
    assertFalse(data.getRest().isEmpty());
    // url reflects the currently deployed server base
    assertEquals(LOCALHOST + port + "/fhir/r4/metadata", data.getUrl());

    // mode=terminology returns a TerminologyCapabilities (which has no 'format'
    // element). Ensure the response highlighter does not choke on it.
    final String tcContent =
        this.restTemplate.getForObject(endpoint + "?mode=terminology", String.class);
    final TerminologyCapabilities tcData =
        parser.parseResource(TerminologyCapabilities.class, tcContent);
    assertNotNull(tcData);
    LOGGER.info("  terminology metadata = {}", parser.encodeResourceToString(tcData));
    assertEquals(ResourceType.TerminologyCapabilities, tcData.getResourceType());
    assertNotNull(tcData.getStatus());
    assertNotNull(tcData.getDate());
    assertFalse(tcData.getCodeSystem().isEmpty());
    // url reflects the currently deployed server base
    assertEquals(LOCALHOST + port + "/fhir/r4/metadata?mode=terminology", tcData.getUrl());

    // Ecosystem metadata expectations
    assertTrue(data.getInstantiates().stream()
        .anyMatch(c -> "http://hl7.org/fhir/CapabilityStatement/terminology-server"
            .equals(c.getValue())));
    assertNotNull(data.getSoftware());
    assertNotNull(data.getSoftware().getReleaseDate());
    assertTrue(tcData.hasExpansion());
    assertTrue(tcData.getExpansion().getParameter().stream()
        .anyMatch(p -> "check-system-version".equals(p.getName())));
    assertTrue(tcData.getExpansion().getParameter().stream()
        .anyMatch(p -> "tx-resource".equals(p.getName())));
  }

  /**
   * Test OperationDefinition read for versions and CapabilityStatement-advertised validate-code.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testOperationDefinitionRead() throws Exception {
    final String versionsEndpoint = LOCALHOST + port + "/fhir/r4/OperationDefinition/versions";
    final ResponseEntity<String> versionsResponse =
        this.restTemplate.getForEntity(versionsEndpoint, String.class);
    assertEquals(HttpStatus.OK, versionsResponse.getStatusCode());
    final OperationDefinition versions =
        parser.parseResource(OperationDefinition.class, versionsResponse.getBody());
    assertEquals("versions", versions.getCode());

    final String metadataContent =
        this.restTemplate.getForObject(LOCALHOST + port + FHIR_METADATA, String.class);
    final CapabilityStatement capabilityStatement =
        parser.parseResource(CapabilityStatement.class, metadataContent);
    final String definition = capabilityStatement.getRestFirstRep().getResource().stream()
        .filter(r -> "CodeSystem".equals(r.getType())).flatMap(r -> r.getOperation().stream())
        .filter(op -> "validate-code".equals(op.getName())).map(op -> op.getDefinition()).findFirst()
        .orElseThrow();
    final String opDefId = new IdType(definition).getIdPart();
    final String endpoint = LOCALHOST + port + "/fhir/r4/OperationDefinition/" + opDefId;
    final ResponseEntity<String> response = this.restTemplate.getForEntity(endpoint, String.class);
    assertEquals(HttpStatus.OK, response.getStatusCode(),
        "CapabilityStatement OperationDefinition should be readable: " + endpoint);
    final OperationDefinition opDef =
        parser.parseResource(OperationDefinition.class, response.getBody());
    assertEquals("validate-code", opDef.getCode());
    assertTrue(opDef.getParameter().stream()
        .anyMatch(p -> "result".equals(p.getName())
            && p.getUse() == OperationDefinition.OperationParameterUse.OUT
            && "boolean".equals(p.getType())),
        "validate-code OperationDefinition should declare result as OUT boolean");
  }

  /**
   * Test code system search.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemSearch() throws Exception {
    // Arrange
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Bundle data = parser.parseResource(Bundle.class, content);
    final List<Resource> codeSystems =
        data.getEntry().stream().map(BundleEntryComponent::getResource).toList();

    // Assert bundle properties
    assertNotNull(data);
    assertEquals(ResourceType.Bundle, data.getResourceType());
    assertEquals(BundleType.SEARCHSET, data.getType());

    assertEquals(6, data.getTotal());
    assertNotNull(data.getMeta().getLastUpdated());
    assertFalse(data.getLink().isEmpty());
    assertEquals("self", data.getLink().get(0).getRelation());
    assertTrue(data.getLink().get(0).getUrl().endsWith(FHIR_CODESYSTEM));

    // Verify expected code systems
    final Set<String> expectedTitles =
        new HashSet<>(Set.of("ICD10CM", "LOINC", "RXNORM", "SNOMEDCT", "SNOMEDCT_US"));
    final Set<String> expectedPublishers = new HashSet<>(Set.of("SANDBOX"));

    // Assert code systems
    assertFalse(codeSystems.isEmpty());
    assertEquals(6, codeSystems.size());

    for (final Resource cs : codeSystems) {
      LOGGER.info("  code system = {}", parser.encodeResourceToString(cs));
      final CodeSystem css = (CodeSystem) cs;

      // Verify required properties
      assertNotNull(css);
      assertEquals(ResourceType.CodeSystem, css.getResourceType());
      assertNotNull(css.getId(), "Id should not be null");
      assertNotNull(css.getVersion(), "Version should not be null");
      assertNotNull(css.getName(), "Name should not be null");
      assertNotNull(css.getTitle(), "Title should not be null");
      assertNotNull(css.getUrl(), "URL should not be null");
      assertEquals(PublicationStatus.ACTIVE, css.getStatus());
      assertFalse(css.getExperimental());
      assertNotNull(css.getDate());
      assertNotNull(css.getPublisher());
      assertEquals(CodeSystemHierarchyMeaning.ISA, css.getHierarchyMeaning());
      assertFalse(css.getCompositional());
      assertNotNull(css.getContent());
      assertTrue(css.getCount() > 0);

      // Verify expected values
      expectedTitles.remove(css.getTitle());
      expectedPublishers.remove(css.getPublisher());
    }

    // Verify all expected values were found
    assertTrue(expectedTitles.isEmpty(), "Missing code systems: " + expectedTitles);
    assertTrue(expectedPublishers.isEmpty(), "Missing publishers: " + expectedPublishers);
  }

  /**
   * Test code system search.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  @Disabled
  public void testCodeSystemNotLoaded() throws Exception {
    final Terminology terminology =
        FhirUtility.getTerminology(searchService, "SNOMEDCT_US", "SANDBOX", "20260901");
    try {
      // Arrange
      final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM;
      LOGGER.info("endpoint = {}", endpoint);

      setTerminologyLoaded(terminology, false);

      // Act
      final String content = this.restTemplate.getForObject(endpoint, String.class);
      final Bundle data = parser.parseResource(Bundle.class, content);
      final List<Resource> codeSystems =
          data.getEntry().stream().map(BundleEntryComponent::getResource).toList();

      // Verify expected code systems
      final Set<String> expectedTitles =
          new HashSet<>(Set.of("ICD10CM", "LOINC", "RXNORM", "SNOMEDCT"));
      final Set<String> expectedPublishers = new HashSet<>(Set.of("SANDBOX"));

      // assert that codesystems titles are all in expectedTitles in no
      // particular order
      assertEquals(expectedTitles,
          codeSystems.stream().map(r -> ((CodeSystem) r).getTitle()).collect(Collectors.toSet()));
      assertEquals(expectedPublishers, codeSystems.stream()
          .map(r -> ((CodeSystem) r).getPublisher()).collect(Collectors.toSet()));

      // Assert code systems
      assertFalse(codeSystems.isEmpty());
      assertEquals(4, codeSystems.size());
    } finally {
      setTerminologyLoaded(terminology, true);
    }
  }

  /**
   * Test code system search by url.
   */
  @Test
  @Order(FIND)
  public void testCodeSystemSearchByUrl() {

    // Arrange
    final String codeSystemUri = "http://snomed.info/sct";
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + "?url=" + codeSystemUri;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Bundle data = parser.parseResource(Bundle.class, content);

    // Assert
    assertNotNull(data);
    assertEquals(ResourceType.Bundle, data.getResourceType());
    assertEquals(Bundle.BundleType.SEARCHSET, data.getType());
    assertEquals(2, data.getTotal());
    assertNotNull(data.getEntry());
    assertEquals(2, data.getEntry().size());
    // log the code systems
    for (final BundleEntryComponent entry : data.getEntry()) {
      final CodeSystem cs = (CodeSystem) entry.getResource();
      LOGGER.info("  code system = {}", parser.encodeResourceToString(cs));
      assertNotNull(cs);
      assertEquals(codeSystemUri, cs.getUrl());
      assertTrue("SNOMEDCT".equals(cs.getTitle()) || "SNOMEDCT_US".equals(cs.getTitle()));
    }

  }

  /**
   * Test retrieving a specific CodeSystem by ID.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemById() throws Exception {
    // Arrange
    final String csId = CodeSystemLoaderUtil.mapOriginalId("69e4644c-a304-4aca-b6c6-12283dc3db2f");
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + "/" + csId;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final CodeSystem codeSystem = parser.parseResource(CodeSystem.class, content);

    // Assert
    assertNotNull(codeSystem);
    LOGGER.info("  testCodeSystemById code system = {}", parser.encodeResourceToString(codeSystem));

    // Verify resource type and id (HAPI is appending /_history/1 when meta.versionId is set)
    assertEquals(ResourceType.CodeSystem, codeSystem.getResourceType());
    final String logicalId = "CodeSystem/" + csId;
    assertTrue(
        codeSystem.getId().equals(logicalId)
            || codeSystem.getId().equals(logicalId + "/_history/1"),
        () -> "Expected " + logicalId + " or " + logicalId + "/_history/1 but was: "
            + codeSystem.getId());

    // Verify specific field values
    assertEquals("http://snomed.info/sct/731000124108/version/20260901", codeSystem.getVersion());
    assertEquals("Mini version of SNOMEDCT_US For testing purposes", codeSystem.getName());
    assertEquals("SNOMEDCT_US", codeSystem.getTitle());
    assertEquals(PublicationStatus.ACTIVE, codeSystem.getStatus());
    assertFalse(codeSystem.getExperimental());
    // ignore time component of date for assertion
    assertEquals("2026-09-01", codeSystem.getDate().toInstant().toString().substring(0, 10));
    assertEquals("SANDBOX", codeSystem.getPublisher());
    assertEquals(CodeSystemHierarchyMeaning.ISA, codeSystem.getHierarchyMeaning());
    assertFalse(codeSystem.getCompositional());
    assertEquals("fragment", codeSystem.getContent().toString().toLowerCase());
    assertEquals(581, codeSystem.getCount());

    // Verify CodeSystem properties
    assertFalse(codeSystem.getProperty().isEmpty());
    // Standard properties
    assertTrue(codeSystem.getProperty().stream()
        .anyMatch(p -> "parent".equals(p.getCode())
            && "http://hl7.org/fhir/concept-properties#parent".equals(p.getUri())
            && CodeSystem.PropertyType.CODE.equals(p.getType())));
    assertTrue(codeSystem.getProperty().stream()
        .anyMatch(p -> "status".equals(p.getCode())
            && "http://hl7.org/fhir/concept-properties#status".equals(p.getUri())
            && CodeSystem.PropertyType.CODE.equals(p.getType())));
  }

  /**
   * Test retrieving a CodeSystem by abbreviation.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemByAbbreviation() throws Exception {
    final String csId = CodeSystemLoaderUtil.mapOriginalId("69e4644c-a304-4aca-b6c6-12283dc3db2f");
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + "/SNOMEDCT_US";
    LOGGER.info("endpoint = {}", endpoint);

    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final CodeSystem codeSystem = parser.parseResource(CodeSystem.class, content);

    assertNotNull(codeSystem);
    assertEquals("SNOMEDCT_US", codeSystem.getTitle());
    assertEquals(csId, codeSystem.getIdElement().getIdPart());
  }

  /**
   * Test CodeSystem _search operation.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemSearchOperation() throws Exception {
    // Arrange
    final String searchParams = "/_search?title=SNOMEDCT&_count=50";
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + searchParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Bundle bundle = parser.parseResource(Bundle.class, content);

    // Assert
    assertNotNull(bundle);
    assertEquals(ResourceType.Bundle, bundle.getResourceType());
    assertEquals(org.hl7.fhir.r4.model.Bundle.BundleType.SEARCHSET, bundle.getType());
    assertNotNull(bundle.getMeta().getLastUpdated());
    assertFalse(bundle.getEntry().isEmpty());

    // Verify matching results contain SNOMED
    for (final BundleEntryComponent entry : bundle.getEntry()) {
      final CodeSystem cs = (CodeSystem) entry.getResource();
      LOGGER.info("CodeSystem = {}", parser.setPrettyPrint(true).encodeResourceToString(cs));
      assertTrue(cs.getName().contains("SNOMEDCT") || cs.getTitle().contains("SNOMEDCT"),
          "Search result should contain SNOMEDCT: " + cs.getName());
    }
  }

  /**
   * Test CodeSystem $validate-code operation.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemValidateCode() throws Exception {
    // Arrange
    final String code = "385487005";
    final String url = "http://snomed.info/sct";
    final String version = "http://snomed.info/sct/900000000000207008/version/20260901";
    final String validateParams =
        "/$validate-code?url=" + url + "&code=" + code + "&version=" + version;
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + validateParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    LOGGER.info("Response content = {}", content);
    final Parameters result = parser.parseResource(Parameters.class, content);

    // Assert
    assertNotNull(result, "Parameters response should not be null");
    LOGGER.info("Parameters = {}", parser.encodeResourceToString(result));

    // Verify result parameter
    assertTrue(result.hasParameter("result"), "Should have result parameter");
    assertTrue(result.getParameterBool("result"), "Result should be true");

    // Verify code parameter
    assertTrue(result.hasParameter("code"), "Should have code parameter");
    assertEquals(code, result.getParameter("code").getValue().toString(),
        "Code should match input");

    // Verify display parameter
    assertTrue(result.hasParameter("display"), "Should have display parameter");
    assertEquals("Surgical procedure on thorax",
        result.getParameter("display").getValue().toString(),
        "Display should match expected value");

    // active is only returned when explicitly requested (property=active)
    assertFalse(result.hasParameter("active"),
        "Should not have active parameter by default");

    // Verify system parameter
    assertTrue(result.hasParameter("system"), "Should have system parameter");
    assertEquals(url,
        ((org.hl7.fhir.r4.model.PrimitiveType<?>) result.getParameter("system").getValue()).asStringValue(),
        "System should match url");

    // Verify version parameter
    assertTrue(result.hasParameter("version"), "Should have version parameter");
    assertEquals(version, result.getParameter("version").getValue().toString(),
        "Version should match expected value");
  }

  /**
   * Test CodeSystem $validate-code operation with specific ID.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemValidateCodeById() throws Exception {
    // Arrange
    final String csId = CodeSystemLoaderUtil.mapOriginalId("59da0e12-363e-4c18-b8c1-00b80c4bc74d");
    final String code = "E10";
    final String validateParams = "/$validate-code?code=" + code;
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + "/" + csId + validateParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Parameters result = parser.parseResource(Parameters.class, content);

    // Assert
    assertNotNull(result);
    LOGGER.info("Parameters = {}", parser.encodeResourceToString(result));
    assertTrue(result.getParameterBool("result"));
    assertEquals(code, result.getParameter("code").getValue().toString());
    assertNotNull(result.getParameter("display"));
    assertFalse(result.hasParameter("active"),
        "Should not have active parameter by default");
    assertNotNull(result.getParameter("version"));
  }

  /**
   * Test CodeSystem $subsumes operation.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemSubsumes() throws Exception {
    // Arrange
    final String codeA = "73211009";
    final String codeB = "727499001";
    final String system = "http://snomed.info/sct";
    final String version = "http://snomed.info/sct/731000124108/version/20260901";
    final String subsumesParams = "/$subsumes?codeA=" + codeA + "&codeB=" + codeB + "&system="
        + system + "&version=" + version;
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + subsumesParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Parameters result = parser.parseResource(Parameters.class, content);

    // Assert
    assertNotNull(result, "Parameters response should not be null");
    LOGGER.info("Parameters = {}", parser.encodeResourceToString(result));

    // Verify outcome parameter
    assertNotNull(result.getParameter("outcome"));
    assertTrue(result.getParameter("outcome").getValue().toString()
        .matches("(subsumes|subsumed-by|equivalent|not-subsumed)"));
  }

  /**
   * Test CodeSystem $subsumes operation with specific ID.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemSubsumesById() throws Exception {
    // Arrange
    final String csId = CodeSystemLoaderUtil.mapOriginalId("a79d0ed1-18b0-490a-9d4f-2f211b957d9e");
    final String codeA = "73211009";
    final String codeB = "727499001";
    final String subsumesParams = "/$subsumes?codeA=" + codeA + "&codeB=" + codeB;
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + "/" + csId + subsumesParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Parameters result = parser.parseResource(Parameters.class, content);

    // Assert
    assertNotNull(result);
    assertNotNull(result.getParameter("outcome"));
    assertTrue(result.getParameter("outcome").getValue().toString()
        .matches("(subsumes|subsumed-by|equivalent|not-subsumed)"));
  }

  /**
   * Test CodeSystem $lookup operation.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookup() throws Exception {
    // Arrange
    final String code = "73211009";
    final String csId = "http://snomed.info/sct";
    final String version = "http://snomed.info/sct/900000000000207008/version/20260901";
    final String lookupParams = "/$lookup?code=" + code + "&system=" + csId + "&version=" + version;
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + lookupParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Parameters result = parser.parseResource(Parameters.class, content);

    // Assert
    assertNotNull(result, "Parameters response should not be null");
    LOGGER.info("Parameters = {}", parser.encodeResourceToString(result));

    // Verify code parameter
    assertTrue(result.hasParameter("code"), "Should have code parameter");
    assertEquals(code, result.getParameter("code").getValue().toString());

    // Verify system parameter
    assertTrue(result.hasParameter("system"), "Should have system parameter");
    assertEquals("http://snomed.info/sct",
        ((org.hl7.fhir.r4.model.PrimitiveType<?>) result.getParameter("system").getValue()).asStringValue());

    // Verify name parameter
    assertTrue(result.hasParameter("name"), "Should have name parameter");
    assertEquals("SNOMEDCT", result.getParameter("name").getValue().toString());

    // Verify version parameter
    assertTrue(result.hasParameter("version"), "Should have version parameter");
    assertEquals(version, result.getParameter("version").getValue().toString());

    // Verify display parameter
    assertTrue(result.hasParameter("display"), "Should have display parameter");
    assertEquals("Diabetes mellitus", result.getParameter("display").getValue().toString());

    // active is only returned when explicitly requested (property=active)
    assertFalse(result.hasParameter("active"),
        "Should not have active parameter by default");

    // sufficientlyDefined is only returned when explicitly requested
    assertFalse(result.hasParameter("sufficientlyDefined"),
        "Should not have sufficientlyDefined parameter by default");

    // Verify property parameters
    final List<Parameters.ParametersParameterComponent> properties =
        result.getParameter().stream().filter(p -> "property".equals(p.getName())).toList();
    assertFalse(properties.isEmpty(), "Should have properties");

    // Verify effectiveTime property
    // Re-enable when effectiveTime is added
    // final boolean hasEffectiveTime = properties.stream()
    // .anyMatch(p -> p.getPart().stream()
    // .anyMatch(part -> "effectiveTime".equals(part.getValue().toString())
    // && p.getPart().get(1).getValue().toString().equals("20020131")));
    // assertTrue(hasEffectiveTime, "Should have effectiveTime property with
    // value 20020131");

    // Verify normalForm parameter
    // Re-enable when normalForm is added
    // assertTrue(result.hasParameter("normalForm"), "Should have normalForm
    // parameter");
    // assertTrue(result.getParameter("normalForm").getValue().toString()
    // .contains("<<< 126877002|Disorder of glucose metabolism|"));

    // Verify designation parameters
    final List<Parameters.ParametersParameterComponent> designations =
        result.getParameter().stream().filter(p -> "designation".equals(p.getName())).toList();
    assertFalse(designations.isEmpty(), "Should have designations");

    // // Verify has fully specified name designation
    // boolean hasFullySpecifiedName = designations.stream().anyMatch(d ->
    // d.getPart().stream()
    // .anyMatch(p -> p.getName().equals("use") &&
    // p.getValue().toString().contains("900000000000003001")));
    // assertTrue(hasFullySpecifiedName, "Should have fully specified name
    // designation");
  }

  /**
   * Test CodeSystem $lookup operation with specific ID.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupById() throws Exception {
    // Arrange
    final String system =
        CodeSystemLoaderUtil.mapOriginalId("a79d0ed1-18b0-490a-9d4f-2f211b957d9e");
    final String code = "73211009";
    final String lookupParams = "/$lookup?code=" + code;
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + "/" + system + lookupParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Parameters result = parser.parseResource(Parameters.class, content);

    // Assert
    assertNotNull(result, "Parameters response should not be null");
    LOGGER.info("Parameters = {}", parser.encodeResourceToString(result));

    // Verify code parameter
    assertTrue(result.hasParameter("code"), "Should have code parameter");
    assertEquals(code, result.getParameter("code").getValue().toString());

    // Verify system parameter
    assertTrue(result.hasParameter("system"), "Should have system parameter");
    assertEquals("http://snomed.info/sct",
        ((org.hl7.fhir.r4.model.PrimitiveType<?>) result.getParameter("system").getValue()).asStringValue());

    // Verify name parameter
    assertTrue(result.hasParameter("name"), "Should have name parameter");
    assertEquals("SNOMEDCT", result.getParameter("name").getValue().toString());

    // Verify version parameter
    assertTrue(result.hasParameter("version"), "Should have version parameter");
    assertEquals("http://snomed.info/sct/900000000000207008/version/20260901",
        result.getParameter("version").getValue().toString());

    // Verify display parameter
    assertTrue(result.hasParameter("display"), "Should have display parameter");
    assertEquals("Diabetes mellitus", result.getParameter("display").getValue().toString());

    // active is only returned when explicitly requested (property=active)
    assertFalse(result.hasParameter("active"),
        "Should not have active parameter by default");

    // sufficientlyDefined is only returned when explicitly requested
    assertFalse(result.hasParameter("sufficientlyDefined"),
        "Should not have sufficientlyDefined parameter by default");

    // Verify property parameters
    final List<Parameters.ParametersParameterComponent> properties =
        result.getParameter().stream().filter(p -> "property".equals(p.getName())).toList();
    assertFalse(properties.isEmpty(), "Should have properties");

    // Verify effectiveTime property is added
    // Re-enable when effectiveTime
    // final boolean hasEffectiveTime = properties.stream()
    // .anyMatch(p -> p.getPart().stream()
    // .anyMatch(part -> "effectiveTime".equals(part.getValue().toString())
    // && p.getPart().get(1).getValue().toString().equals("20020131")));
    // assertTrue(hasEffectiveTime, "Should have effectiveTime property with
    // value 20020131");

    // Verify normalForm parameter
    // assertTrue(result.hasParameter("normalForm"), "Should have normalForm
    // parameter");
    // assertTrue(result.getParameter("normalForm").getValue().toString()
    // .contains("<<< 126877002|Disorder of glucose metabolism|"));

    // Verify designation parameters
    final List<Parameters.ParametersParameterComponent> designations =
        result.getParameter().stream().filter(p -> "designation".equals(p.getName())).toList();
    assertFalse(designations.isEmpty(), "Should have designations");

    // Verify has fully specified name designation
    // final boolean hasFullySpecifiedName = designations.stream()
    // .anyMatch(d -> d.getPart().stream().anyMatch(p ->
    // p.getName().equals("use")
    // && p.getValue().toString().contains("900000000000003001")));
    // assertTrue(hasFullySpecifiedName, "Should have fully specified name
    // designation");
  }

  /**
   * Test CodeSystem lookup with definition.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupWithDefinition() throws Exception {
    // Arrange
    final String system =
        CodeSystemLoaderUtil.mapOriginalId("a79d0ed1-18b0-490a-9d4f-2f211b957d9e");
    final String code = "723277005"; // Concept with definition
    final String lookupParams = "/$lookup?code=" + code;
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + "/" + system + lookupParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Parameters result = parser.parseResource(Parameters.class, content);

    // Assert
    assertNotNull(result, "Parameters response should not be null");
    LOGGER.info("Parameters = {}", parser.encodeResourceToString(result));

    // Verify code parameter
    assertTrue(result.hasParameter("code"), "Should have code parameter");
    assertEquals(code, result.getParameter("code").getValue().toString());

    // Verify system parameter
    assertTrue(result.hasParameter("system"), "Should have system parameter");
    assertEquals("http://snomed.info/sct",
        ((org.hl7.fhir.r4.model.PrimitiveType<?>) result.getParameter("system").getValue()).asStringValue());

    // Verify name parameter
    assertTrue(result.hasParameter("name"), "Should have name parameter");
    assertEquals("SNOMEDCT", result.getParameter("name").getValue().toString());

    // Verify display parameter
    assertTrue(result.hasParameter("display"), "Should have display parameter");
    assertEquals("Nonconformance to editorial policy component",
        result.getParameter("display").getValue().toString());

    // FHIR $lookup returns definition as a top-level string parameter
    assertTrue(result.hasParameter("definition"), "Should have definition parameter");
    final String definition =
        ((org.hl7.fhir.r4.model.PrimitiveType<?>) result.getParameter("definition").getValue())
            .asStringValue();
    assertEquals("A component that fails to comply with the current editorial guidance.",
        definition);

    LOGGER.info("Successfully verified definition in FHIR R4 lookup: {}", definition);
  }

  /**
   * Test valueset not loaded.
   *
   * @throws Exception the exception
   */
  @Test
  @Disabled
  public void testValuesetNotLoaded() throws Exception {
    final String vsId = ValueSetLoaderUtil.mapOriginalId("6729e634-e4ed-4adb-b8f7-7bb7861861bf");

    final Subset subset = searchService.get(vsId, Subset.class);
    try {
      // Arrange
      final String endpoint = LOCALHOST + port + FHIR_VALUESET + "/" + vsId;
      LOGGER.info("endpoint = {}", endpoint);

      // Act
      String content = this.restTemplate.getForObject(endpoint, String.class);
      final ValueSet valueSet = parser.parseResource(ValueSet.class, content);

      // Assert
      assertNotNull(valueSet);

      setValuesetLoaded(subset, false);
      content = this.restTemplate.getForObject(endpoint, String.class);
      final OperationOutcome outcome = parser.parseResource(OperationOutcome.class, content);

      // Assert
      assertEquals(1, outcome.getIssue().size());
      assertTrue(outcome.getIssueFirstRep().getDiagnostics().contains("not found"));
    } finally {
      setValuesetLoaded(subset, true);
    }
  }

  /**
   * Test ValueSet search.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetSearch() throws Exception {
    // Arrange
    final String endpoint = LOCALHOST + port + FHIR_VALUESET;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Bundle bundle = parser.parseResource(Bundle.class, content);

    // Assert bundle properties
    assertNotNull(bundle);
    assertEquals(ResourceType.Bundle, bundle.getResourceType());
    assertEquals(org.hl7.fhir.r4.model.Bundle.BundleType.SEARCHSET, bundle.getType());
    assertNotNull(bundle.getMeta().getLastUpdated());
    assertFalse(bundle.getEntry().isEmpty());

    // Verify each ValueSet
    for (final BundleEntryComponent entry : bundle.getEntry()) {
      final ValueSet valueSet = (ValueSet) entry.getResource();
      assertNotNull(valueSet);
      assertEquals(ResourceType.ValueSet, valueSet.getResourceType());
      assertNotNull(valueSet.getId());
      assertNotNull(valueSet.getVersion());
      assertNotNull(valueSet.getName());
      // assertNotNull(valueSet.getTitle());
      assertEquals(PublicationStatus.ACTIVE, valueSet.getStatus());
      assertNotNull(valueSet.getPublisher());
    }
  }

  /**
   * Test retrieving a specific ValueSet by ID.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetById() throws Exception {
    // Arrange
    final String vsId =
        CodeSystemLoaderUtil.mapOriginalId("a79d0ed1-18b0-490a-9d4f-2f211b957d9e") + "_entire";
    final String endpoint = LOCALHOST + port + FHIR_VALUESET + "/" + vsId;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final ValueSet valueSet = parser.parseResource(ValueSet.class, content);

    // Assert (HAPI may append /_history/1 when meta.versionId is set)
    assertNotNull(valueSet);
    assertEquals(ResourceType.ValueSet, valueSet.getResourceType());
    final String vsLogicalId = "ValueSet/" + vsId;
    assertTrue(
        valueSet.getId().equals(vsLogicalId)
            || valueSet.getId().equals(vsLogicalId + "/_history/1"),
        () -> "Expected " + vsLogicalId + " or " + vsLogicalId + "/_history/1 but was: "
            + valueSet.getId());
    assertNotNull(valueSet.getUrl());
    assertNotNull(valueSet.getVersion());
    assertNotNull(valueSet.getName());
    assertNotNull(valueSet.getTitle());
    assertEquals(PublicationStatus.ACTIVE, valueSet.getStatus());
    assertNotNull(valueSet.getDate());
    assertNotNull(valueSet.getPublisher());
    assertNotNull(valueSet.getDescription());
  }

  /**
   * Test retrieving a ValueSet by subset code.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetBySubsetCode() throws Exception {
    final String vsId = ValueSetLoaderUtil.mapOriginalId("2fedcf46-c7dc-4fc0-8838-bfc36abd87e5");
    final String endpoint = LOCALHOST + port + FHIR_VALUESET + "/731000124108";
    LOGGER.info("endpoint = {}", endpoint);

    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final ValueSet valueSet = parser.parseResource(ValueSet.class, content);

    assertNotNull(valueSet);
    assertEquals("SNOMEDCT_US extension concepts", valueSet.getName());
    assertTrue(valueSet.getUrl() != null && valueSet.getUrl().contains("731000124108"));
    assertEquals(vsId, valueSet.getIdElement().getIdPart());
  }

  /**
   * Test retrieving a ConceptMap by identifier code.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testConceptMapByCode() throws Exception {
    final String endpoint = LOCALHOST + port + FHIR_CONCEPTMAP + "/6011000124106";
    LOGGER.info("endpoint = {}", endpoint);

    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final ConceptMap conceptMap = parser.parseResource(ConceptMap.class, content);

    assertNotNull(conceptMap);
    assertEquals("SNOMEDCT_US-ICD10CM", conceptMap.getTitle());
    assertNotEquals("6011000124106", conceptMap.getIdElement().getIdPart());
  }

  /**
   * Test ValueSet _search operation.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetSearchOperation() throws Exception {
    // Arrange
    final String searchParams = "/_search?title=SNOMEDCT&_count=50";
    final String endpoint = LOCALHOST + port + FHIR_VALUESET + searchParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Bundle bundle = parser.parseResource(Bundle.class, content);

    // Assert
    assertNotNull(bundle);
    assertEquals(ResourceType.Bundle, bundle.getResourceType());
    assertEquals(org.hl7.fhir.r4.model.Bundle.BundleType.SEARCHSET, bundle.getType());
    assertNotNull(bundle.getMeta().getLastUpdated());
    assertFalse(bundle.getEntry().isEmpty());

    // Verify matching results contain SNOMED
    for (final BundleEntryComponent entry : bundle.getEntry()) {
      final ValueSet vs = (ValueSet) entry.getResource();
      assertTrue(vs.getName().contains("SNOMED") || vs.getTitle().contains("SNOMED"),
          "Search result should contain SNOMED: " + vs.getName());
    }
  }

  /**
   * Test value set read.
   *
   * @throws Exception exception
   */
  @Test
  @Order(FIND)
  public void testValueSetRead() throws Exception {
    // Arrange
    final String endpoint = LOCALHOST + port + FHIR_VALUESET;
    LOGGER.info("endpoint = {}", endpoint);

    String content = this.restTemplate.getForObject(endpoint, String.class);
    final Bundle data = parser.parseResource(Bundle.class, content);
    final List<Resource> valueSets =
        data.getEntry().stream().map(Bundle.BundleEntryComponent::getResource).toList();

    // Assert bundle has expected number of entries
    // plus one for the loinc-sandbox-2.83-r4 code system (testCodeSystemLookupLoincWithVersion)
    final int expectedCount = CODE_SYSTEM_FILES.size() + VALUE_SET_FILES.size() + 1;
    assertEquals(expectedCount, valueSets.size(),
        "Should have " + expectedCount + " ValueSet entries, found " + valueSets.size());

    // Test each ValueSet entry
    for (final Resource resource : valueSets) {
      // Get the ValueSet ID
      final String valueSetId = resource.getIdPart();

      // Get the individual ValueSet
      content = this.restTemplate.getForObject(endpoint + "/" + valueSetId, String.class);
      final ValueSet valueSet = parser.parseResource(ValueSet.class, content);

      // Assert common properties
      assertNotNull(valueSet, "ValueSet should not be null");
      assertEquals(ResourceType.ValueSet, valueSet.getResourceType(),
          "Resource type should be ValueSet");
      assertEquals(valueSetId, valueSet.getIdPart(), "IDs should match");

      // Compare with original bundle entry
      final ValueSet originalVs = (ValueSet) resource;
      assertEquals(originalVs.getUrl(), valueSet.getUrl(), "URLs should match");
      assertEquals(originalVs.getName(), valueSet.getName(), "Names should match");
      assertEquals(originalVs.getTitle(), valueSet.getTitle(), "Titles should match");
      assertEquals(originalVs.getVersion(), valueSet.getVersion(), "Versions should match");
      assertEquals(originalVs.getPublisher(), valueSet.getPublisher(), "Publishers should match");
      assertEquals(originalVs.getDescription(), valueSet.getDescription(),
          "Descriptions should match");
      assertEquals(originalVs.getStatus(), valueSet.getStatus(), "Status should match");
    }
  }

  /**
   * Test ValueSet $validate-code operation.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetValidateCode() throws Exception {
    // Arrange
    final String code = "73211009";
    final String url = "http://snomed.info/sct?fhir_vs";
    // system is required with code (unless inferSystem=true)
    final String validateParams =
        "/$validate-code?url=" + url + "&code=" + code + "&system=http://snomed.info/sct";
    final String endpoint = LOCALHOST + port + FHIR_VALUESET + validateParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Parameters result = parser.parseResource(Parameters.class, content);

    // Assert
    assertNotNull(result, "Parameters response should not be null");
    LOGGER.info("Parameters = {}", parser.encodeResourceToString(result));

    // Verify result parameter
    assertTrue(result.hasParameter("result"), "Should have result parameter");
    assertTrue(result.getParameterBool("result"), "Result should be true");

    // Verify display parameter
    assertTrue(result.hasParameter("display"), "Should have display parameter");
    assertEquals("Diabetes mellitus", result.getParameter("display").getValue().toString(),
        "Display should match expected value");
  }

  /**
   * Test ValueSet $validate-code operation with specific ID.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetValidateCodeById() throws Exception {
    // Arrange
    final String vsId =
        CodeSystemLoaderUtil.mapOriginalId("a79d0ed1-18b0-490a-9d4f-2f211b957d9e") + "_entire";
    final String code = "73211009";
    final String validateParams = "/$validate-code?code=" + code;
    final String endpoint = LOCALHOST + port + FHIR_VALUESET + "/" + vsId + validateParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Parameters result = parser.parseResource(Parameters.class, content);

    // Assert
    assertNotNull(result, "Parameters response should not be null");
    LOGGER.info("Parameters = {}", parser.encodeResourceToString(result));

    // Verify result parameter
    assertTrue(result.hasParameter("result"), "Should have result parameter");
    assertTrue(result.getParameterBool("result"), "Result should be true");

    // Verify display parameter
    assertTrue(result.hasParameter("display"), "Should have display parameter");
    assertEquals("Diabetes mellitus", result.getParameter("display").getValue().toString(),
        "Display should match expected value");
  }

  /**
   * Test ValueSet $expand operation.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetExpand() throws Exception {

    // Arrange
    final String expandParams =
        "/$expand?url=http://www.nlm.nih.gov/research/umls/rxnorm?fhir_vs&count=50";
    final String endpoint = LOCALHOST + port + FHIR_VALUESET + expandParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final ValueSet valueSet = parser.parseResource(ValueSet.class, content);

    // Assert
    assertNotNull(valueSet, "ValueSet should not be null");
    assertEquals(ResourceType.ValueSet, valueSet.getResourceType(),
        "Resource type should be ValueSet");

    // Verify expansion
    assertNotNull(valueSet.getExpansion(), "Expansion should not be null");
    // expansion.id is optional; ecosystem fixtures treat a fixed id as a mismatch
    assertNotNull(valueSet.getExpansion().getIdentifier(),
        "Expansion identifier should not be null");
    assertNotNull(valueSet.getExpansion().getTimestamp(), "Expansion timestamp should not be null");
    assertEquals(871, valueSet.getExpansion().getTotal());
    assertEquals(0, valueSet.getExpansion().getOffset(), "Offset should be 0");

    // Verify expansion contains
    assertNotNull(valueSet.getExpansion().getContains(), "Contains should not be null");
    assertFalse(valueSet.getExpansion().getContains().isEmpty(), "Contains should not be empty");

    // Verify first entry has required fields
    final ValueSet.ValueSetExpansionContainsComponent firstEntry =
        valueSet.getExpansion().getContains().get(0);
    assertNotNull(firstEntry.getCode(), "First entry code should not be null");
    assertNotNull(firstEntry.getDisplay(), "First entry display should not be null");
  }

  /**
   * Test ValueSet $expand operation with specific ID.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetExpandById() throws Exception {
    // Arrange
    // This id is from CodeSystem-snomedct-sandbox-20260901-r{4,5}.json
    final String vsId =
        CodeSystemLoaderUtil.mapOriginalId("a79d0ed1-18b0-490a-9d4f-2f211b957d9e") + "_entire";

    final int count = 50;
    final String expandParams = "/$expand?count=" + count;
    final String endpoint = LOCALHOST + port + FHIR_VALUESET + "/" + vsId + expandParams;
    LOGGER.info("endpoint = {}", endpoint);

    // Act
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final ValueSet valueSet = parser.parseResource(ValueSet.class, content);

    // Assert
    assertNotNull(valueSet, "ValueSet should not be null");
    assertEquals(ResourceType.ValueSet, valueSet.getResourceType(),
        "Resource type should be ValueSet");
    assertEquals(vsId, valueSet.getIdPart(), "ValueSet ID should match");

    // Verify ValueSet metadata
    assertEquals("SNOMEDCT-ENTIRE", valueSet.getTitle(), "Title should match");
    assertEquals("VS Mini version of SNOMEDCT For testing purposes", valueSet.getName(),
        "Name should match");
    assertEquals("http://snomed.info/sct/900000000000207008/version/20260901",
        valueSet.getVersion(), "Version should match");
    assertEquals(PublicationStatus.ACTIVE, valueSet.getStatus(), "Status should be active");
    assertEquals("SANDBOX", valueSet.getPublisher(), "Publisher should match");

    // Verify expansion
    assertNotNull(valueSet.getExpansion(), "Expansion should not be null");
    // expansion.id is optional; ecosystem fixtures treat a fixed id as a mismatch
    assertNotNull(valueSet.getExpansion().getIdentifier(),
        "Expansion identifier should not be null");
    assertNotNull(valueSet.getExpansion().getTimestamp(), "Expansion timestamp should not be null");

    // The total should represent all available concepts, not the count
    // parameter
    assertEquals(483, valueSet.getExpansion().getTotal(),
        "Total should be 483 but is " + valueSet.getExpansion().getTotal());
    assertEquals(0, valueSet.getExpansion().getOffset(), "Offset should be 0");

    // Verify expansion contains - should have at most 'count' items
    assertNotNull(valueSet.getExpansion().getContains(), "Contains should not be null");
    assertFalse(valueSet.getExpansion().getContains().isEmpty(), "Contains should not be empty");
    assertTrue(valueSet.getExpansion().getContains().size() <= count,
        "Contains size should be <= count: " + valueSet.getExpansion().getContains().size());

    // Verify first entry in contains
    final ValueSet.ValueSetExpansionContainsComponent firstEntry =
        valueSet.getExpansion().getContains().get(0);
    assertNotNull(firstEntry.getCode(), "First entry code should not be null");
    assertNotNull(firstEntry.getDisplay(), "First entry display should not be null");
    // assertEquals("1007411", firstEntry.getCode(), "First entry code should
    // match");
    // assertEquals("chlorpropamide / metformin", firstEntry.getDisplay(),
    // "First entry display should match");
  }

  /**
   * Test delete code system.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(DELETE)
  public void testDeleteNonExistentCodeSystem() throws Exception {

    LOGGER.info("Testing delete NonExistent CodeSystem endpoint");
    final String testId = "test-codesystem-delete";
    final String deleteUrl = LOCALHOST + port + FHIR_CODESYSTEM + "/" + testId;
    final ResponseEntity<String> response =
        restTemplate.exchange(deleteUrl, HttpMethod.DELETE, null, String.class);

    assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    LOGGER.info("Delete non-existent CodeSystem returned 404 as expected");
  }

  /**
   * Test delete value set.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(DELETE)
  public void testDeleteNonExistentValueSet() throws Exception {

    LOGGER.info("Testing delete NonExistent ValueSet endpoint");
    final String testId = "test-valueset-delete";
    final String deleteUrl = LOCALHOST + port + FHIR_VALUESET + "/" + testId;
    final ResponseEntity<String> response =
        restTemplate.exchange(deleteUrl, HttpMethod.DELETE, null, String.class);

    assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    LOGGER.info("Delete non-existent ValueSet returned 404 as expected");
  }

  /**
   * Test delete concept map.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(DELETE)
  public void testDeleteNonExistentConceptMap() throws Exception {

    LOGGER.info("Testing delete NonExistent ConceptMap endpoint");
    final String testId = "test-conceptmap-delete";
    final String deleteUrl = LOCALHOST + port + FHIR_CONCEPTMAP + "/" + testId;
    final ResponseEntity<String> response =
        restTemplate.exchange(deleteUrl, HttpMethod.DELETE, null, String.class);

    assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    LOGGER.info("Delete non-existent ConceptMap returned 404 as expected");
  }

  /**
   * Test delete implicit value set (should not be allowed).
   *
   * @throws Exception the exception
   */
  @Test
  @Order(DELETE)
  public void testDeleteImplicitValueSet() throws Exception {

    LOGGER.info("Testing delete implicit ValueSet (should not be allowed)");

    // Get Id of loaded terminology
    String id = "";
    final SearchParameters params = new SearchParameters();
    params.setQuery("*:*");
    params.setLimit(100);

    // list terminologies to verify the LOINC terminology is loaded
    final ResultList<Terminology> terminologies = searchService.find(params, Terminology.class);
    for (final Terminology t : terminologies.getItems()) {
      LOGGER.info("Terminology: {} - {}", t.getName(), t.getVersion());
      id = t.getId();
    }

    // Try to delete an implicit value set -
    // Should return 405 Method Not Allowed
    final String testId = id + "_entire";
    final String deleteUrl = LOCALHOST + port + FHIR_VALUESET + "/" + testId;
    final ResponseEntity<String> response =
        restTemplate.exchange(deleteUrl, HttpMethod.DELETE, null, String.class);

    // Should return 405 Method Not Allowed for implicit value sets
    assertEquals(HttpStatus.METHOD_NOT_ALLOWED, response.getStatusCode());
    LOGGER.info("Delete implicit ValueSet returned 405 as expected");
  }

  /**
   * Test delete code system.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(DELETE)
  public void testCreateAndDeleteCodeSystem() throws Exception {
    LOGGER.info("Testing create, read and delete CodeSystem endpoint");

    final SearchParameters params = new SearchParameters();
    params.setQuery("*:*");
    params.setLimit(100);

    CodeSystem codeSystem =
        createCodeSystem("concurrent-cs-1", "http://example.org/concurrent-cs-1");
    String testId = codeSystem.getIdPart();
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + "/" + testId;
    LOGGER.info("endpoint = {}", endpoint);

    String content = this.restTemplate.getForObject(endpoint, String.class);
    codeSystem = parser.parseResource(CodeSystem.class, content);
    assertEquals("concurrent-cs-1", codeSystem.getTitle());
    assertEquals("http://example.org/concurrent-cs-1", codeSystem.getUrl());
    assertEquals(testId, codeSystem.getIdPart());

    deleteCodeSystem(codeSystem.getIdPart());
    content = this.restTemplate.getForObject(endpoint, String.class);
    assertTrue(content.contains("not found"));
  }

  /**
   * Test delete value set.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(DELETE)
  public void testCreateAndDeleteValueSet() throws Exception {
    LOGGER.info("Testing delete ValueSet endpoint");

    ValueSet valueSet = new ValueSet();
    valueSet.setTitle("Test ValueSet");
    valueSet.setPublisher("Test Publisher");
    valueSet.setVersion("1.0.0");
    valueSet.setUrl("http://example.org/fhir/ValueSet/" + valueSet.getIdPart());

    final String json = parser.encodeResourceToString(valueSet);
    final org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
    headers.set("Content-Type", "application/fhir+json");
    final org.springframework.http.HttpEntity<String> entity =
        new org.springframework.http.HttpEntity<>(json, headers);
    ResponseEntity<String> response =
        restTemplate.postForEntity(LOCALHOST + port + FHIR_VALUESET, entity, String.class);
    ValueSet createdValueSet = parser.parseResource(ValueSet.class, response.getBody());
    String strTestId = createdValueSet.getIdPart();
    assertNotNull(strTestId);

    final String findUrl = LOCALHOST + port + FHIR_VALUESET + "/" + strTestId;
    LOGGER.info("Find value set URL {}", findUrl);
    response = restTemplate.getForEntity(findUrl, String.class);
    assertEquals(HttpStatus.OK, response.getStatusCode());
    valueSet = parser.parseResource(ValueSet.class, response.getBody());
    assertNotNull(valueSet, "ValueSet should not be null");

    // Try to delete the value set
    final String deleteUrl = LOCALHOST + port + FHIR_VALUESET + "/" + strTestId;
    LOGGER.info("Delete value set URL {}", deleteUrl);
    response = restTemplate.exchange(deleteUrl, HttpMethod.DELETE, null, String.class);
    assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode());

    // Verify the value set is deleted by attempting to delete it again
    final ResponseEntity<String> response2 =
        restTemplate.exchange(deleteUrl, HttpMethod.DELETE, null, String.class);
    assertEquals(HttpStatus.NOT_FOUND, response2.getStatusCode());

    response = restTemplate.getForEntity(findUrl, String.class);
    assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
  }

  /**
   * Test concept map not loaded.
   *
   * @throws Exception the exception
   */
  @Test
  @Disabled
  public void testConceptMapNotLoaded() throws Exception {
    final List<Mapset> mapsets = FhirUtility.lookupMapsets(searchService);
    try {
      // Arrange
      final String endpoint = LOCALHOST + port + FHIR_CONCEPTMAP;
      LOGGER.info("endpoint = {}", endpoint);

      // Act
      String content = this.restTemplate.getForObject(endpoint, String.class);
      Bundle data = parser.parseResource(Bundle.class, content);
      List<Resource> codeSystems =
          data.getEntry().stream().map(BundleEntryComponent::getResource).toList();
      assertEquals(1, codeSystems.size());

      setMapsetLoaded(mapsets.get(0), false);
      FhirUtility.clearCaches();
      content = this.restTemplate.getForObject(endpoint, String.class);
      data = parser.parseResource(Bundle.class, content);
      codeSystems = data.getEntry().stream().map(BundleEntryComponent::getResource).toList();
      assertTrue(codeSystems.isEmpty());
    } finally {
      setMapsetLoaded(mapsets.get(0), true);
    }
  }

  /**
   * Test delete concept map.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(16)
  public void testCreateAndDeleteConceptMap() throws Exception {
    LOGGER.info("Testing create, read and delete ConceptMap endpoint");

    ConceptMap conceptMap = new ConceptMap();
    conceptMap.setTitle("Test ConceptMap");
    conceptMap.setPublisher("Test Publisher");
    conceptMap.setVersion("1.0.0");
    conceptMap.setUrl("http://example.org/fhir/ConceptMap/" + conceptMap.getIdPart());
    conceptMap.setSource(new IdType("CodeSystem/source-cs"));
    conceptMap.setTarget(new IdType("CodeSystem/target-cs"));
    conceptMap.setDate(new Date());
    conceptMap
        .setIdentifier(new Identifier().setSystem("http://example.org/fhir/ids").setValue("cm-1"));
    final String json = parser.encodeResourceToString(conceptMap);
    final org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
    headers.set("Content-Type", "application/fhir+json");
    final org.springframework.http.HttpEntity<String> entity =
        new org.springframework.http.HttpEntity<>(json, headers);
    ResponseEntity<String> response =
        restTemplate.postForEntity(LOCALHOST + port + FHIR_CONCEPTMAP, entity, String.class);
    ConceptMap createdMapset = parser.parseResource(ConceptMap.class, response.getBody());
    String testId = createdMapset.getIdPart();
    assertNotNull(testId);

    // Try to delete the concept map
    final String deleteUrl = LOCALHOST + port + FHIR_CONCEPTMAP + "/" + testId;
    LOGGER.info("Delete concept map URL {}", deleteUrl);
    response = restTemplate.exchange(deleteUrl, HttpMethod.DELETE, null, String.class);
    assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode());

    // Verify the concept map is deleted by attempting to delete it again
    final ResponseEntity<String> response2 =
        restTemplate.exchange(deleteUrl, HttpMethod.DELETE, null, String.class);

    assertEquals(HttpStatus.NOT_FOUND, response2.getStatusCode());
  }

  /**
   * Test concurrent add.
   *
   * @throws Exception the exception
   */
  @Test
  public void testConcurrentAdd() throws Exception {
    cleanupCodeSystems("http://example.org/concurrent-cs-1", "http://example.org/concurrent-cs-2");
    final List<CodeSystem> codeSystems = new ArrayList<>();
    final ExecutorService executor = Executors.newFixedThreadPool(2);

    final Callable<CodeSystem> writeTask1 = () -> {
      return createCodeSystem("concurrent-cs-1", "http://example.org/concurrent-cs-1");
    };

    final Callable<CodeSystem> writeTask2 = () -> {
      return createCodeSystem("concurrent-cs-2", "http://example.org/concurrent-cs-2");
    };

    final Future<CodeSystem> future1 = executor.submit(writeTask1);
    // Ensure the first write starts before the second
    Thread.sleep(10); // Small delay to increase chance of overlap

    final Future<CodeSystem> future2 = executor.submit(writeTask2);

    executor.shutdown();

    final CodeSystem created1 = future1.get();
    final CodeSystem created2 = future2.get();
    if (created1 != null) {
      codeSystems.add(created1);
    }
    if (created2 != null) {
      codeSystems.add(created2);
    }

    // Exactly one should fail
    Assertions.assertTrue(created1 != null ^ created2 != null,
        "Exactly one write should fail due to locking");

    if (created1 != null) {
      deleteCodeSystem(created1.getId());
    }

    if (created2 != null) {
      deleteCodeSystem(created2.getId());
    }
  }

  /**
   * Test concurrent read and add.
   *
   * @throws Exception the exception
   */
  @Test
  public void testConcurrentReadAndAdd() throws Exception {
    cleanupCodeSystems("http://example.org/concurrent-cs-1");
    final ExecutorService executor = Executors.newFixedThreadPool(2);

    final CodeSystem codeSystem =
        getNewCodeSystem("concurrent-cs-1", "http://example.org/concurrent-cs-1");
    final CodeSystem.ConceptDefinitionComponent concept =
        new CodeSystem.ConceptDefinitionComponent();
    concept.setCode("test-code");
    codeSystem.setConcept(List.of(concept));

    final Callable<CodeSystem> writeTask = () -> {
      return createCodeSystem(codeSystem);
    };

    final Callable<Parameters> readTask = () -> {
      final String code = "385487005";
      final String url = "http://snomed.info/sct";
      final String version = "http://snomed.info/sct/900000000000207008/version/20260901";
      final String validateParams =
          "/$validate-code?url=" + url + "&code=" + code + "&version=" + version;
      final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + validateParams;
      LOGGER.info("endpoint = {}", endpoint);

      // Act
      final String content = this.restTemplate.getForObject(endpoint, String.class);
      LOGGER.info("Response content = {}", content);
      return parser.parseResource(Parameters.class, content);
    };

    final Future<CodeSystem> future1 = executor.submit(writeTask);
    // Ensure the first write starts before the second
    Thread.sleep(10); // Small delay to increase chance of overlap

    final Future<Parameters> future2 = executor.submit(readTask);

    executor.shutdown();

    final CodeSystem created = future1.get();
    final Parameters parameters = future2.get();

    assertNotNull(created);
    final List<String> display = parameters.getParameter().stream()
        .filter(p -> "display".equals(p.getName())).map(p -> p.getValue().toString()).toList();
    assertEquals(1, display.size());
    assertEquals("Surgical procedure on thorax", display.get(0));

    deleteCodeSystem(created.getId());
  }

  /**
   * Test concurrent delete.
   *
   * @throws Exception the exception
   */
  @Test
  public void testConcurrentDelete() throws Exception {
    cleanupCodeSystems("http://example.org/concurrent-cs-1", "http://example.org/concurrent-cs-2");
    final ExecutorService executor = Executors.newFixedThreadPool(2);

    final CodeSystem codeSystem =
        createCodeSystem("concurrent-cs-1", "http://example.org/concurrent-cs-1");

    final Callable<Boolean> deleteCodeSystem1 = () -> {
      // return deleteCodeSystem(codeSystem.getId());
      return deleteCodeSystem(codeSystem.getIdPart());
    };

    final Callable<CodeSystem> createCodeSystem2 = () -> {
      return createCodeSystem("concurrent-cs-2", "http://example.org/concurrent-cs-2");
    };

    final Future<CodeSystem> future1 = executor.submit(createCodeSystem2);
    // Ensure the first write starts before the second
    Thread.sleep(10); // Small delay to increase chance of overlap

    final Future<Boolean> future2 = executor.submit(deleteCodeSystem1);

    executor.shutdown();

    final CodeSystem future1Result = future1.get();
    final Boolean future2Result = future2.get();
    // Exactly one should fail
    Assertions.assertTrue(future1Result != null ^ future2Result,
        "Exactly one write should fail due to locking");
    if (future1Result != null) {
      // deleteCodeSystem(future1Result.getId());
      deleteCodeSystem(future1Result.getIdPart());
    }
  }

  /**
   * Gets the new code system.
   *
   * @param id the id
   * @param url the url
   * @return the new code system
   */
  private CodeSystem getNewCodeSystem(final String id, final String url) {
    final CodeSystem codeSystem = new CodeSystem();
    codeSystem.setTitle(id);
    codeSystem.setUrl(url);
    codeSystem.setDate(new Date());
    codeSystem.setVersion("1.0");
    codeSystem.setPublisher("test");
    return codeSystem;
  }

  /**
   * Creates the code system.
   *
   * @param id the id
   * @param url the url
   * @return the code system
   */
  private CodeSystem createCodeSystem(final String id, final String url) {
    final CodeSystem codeSystem = getNewCodeSystem(id, url);
    return createCodeSystem(codeSystem);
  }

  /**
   * Creates the code system.
   *
   * @param codeSystem the code system
   * @return the code system
   */
  private CodeSystem createCodeSystem(final CodeSystem codeSystem) {
    // call the create endpoint in LOCALHOST
    // Serialize FHIR resource for POST
    final String json = parser.encodeResourceToString(codeSystem);
    final org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
    headers.set("Content-Type", "application/fhir+json");
    final org.springframework.http.HttpEntity<String> entity =
        new org.springframework.http.HttpEntity<>(json, headers);
    final ResponseEntity<String> response =
        restTemplate.postForEntity(LOCALHOST + port + FHIR_CODESYSTEM, entity, String.class);

    // if conflict, return null
    if (response.getStatusCode().value() == 409) {
      return null;
    }
    if (response.getStatusCode().value() > 399) {
      LOGGER.info("   status code = " + response.getStatusCode().value());
    }

    // OperationOutcome here means there was an error in code system provider
    return parser.parseResource(CodeSystem.class, response.getBody());
  }

  /**
   * Delete code system.
   *
   * @param id the id
   * @return true, if successful
   */
  private boolean deleteCodeSystem(final String id) {
    // delete code system
    final String deleteUrl = LOCALHOST + port + FHIR_CODESYSTEM + "/" + id;
    final ResponseEntity<String> response =
        restTemplate.exchange(deleteUrl, HttpMethod.DELETE, null, String.class);
    if (response.getBody() != null && response.getBody().contains("OperationOutcome")) {
      final OperationOutcome operationOutcome =
          parser.parseResource(OperationOutcome.class, response.getBody());
      return !(operationOutcome.getIssue().stream()
          .filter(i -> i.getCode().equals(OperationOutcome.IssueType.CONFLICT)).count() == 1);
    }
    return true;
  }

  /**
   * Cleanup code systems.
   *
   * @param uris the uris
   */
  private void cleanupCodeSystems(final String... uris) {
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM;
    final String content = this.restTemplate.getForObject(endpoint, String.class);
    if (content.contains("OperationOutcome")) {
      final OperationOutcome operationOutcome =
          parser.parseResource(OperationOutcome.class, content);
      if (operationOutcome.getIssue().stream()
          .filter(i -> i.getDiagnostics().equals("Failed to find code systems")).count() == 1) {
        // No code systems to clean up
        return;
      }
    }
    final Bundle data = parser.parseResource(Bundle.class, content);
    final List<CodeSystem> codeSystems = data.getEntry().stream()
        .map(BundleEntryComponent::getResource).map(r -> (CodeSystem) r).toList();

    for (final String uri : uris) {
      final CodeSystem codeSystem = codeSystems.stream()
          .filter(resource -> resource.getUrl().equals(uri)).findFirst().orElse(null);
      if (codeSystem != null) {
        deleteCodeSystem(codeSystem.getIdPart());
      }
    }
  }

  /**
   * Test CodeSystem $lookup with missing code parameter returns 400.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupMissingCodeReturnsBadRequest() throws Exception {
    final String endpoint = LOCALHOST + port + "/fhir/r4/CodeSystem/$lookup";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final HttpHeaders headers = new HttpHeaders();
    headers.set("Content-Type", "application/fhir+json");
    final HttpEntity<String> requestEntity = new HttpEntity<>("", headers);

    final ResponseEntity<String> response =
        this.restTemplate.postForEntity(endpoint, requestEntity, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode(),
        "Missing code parameter should return 400");
    assertNotNull(response.getBody(), "Response should not be null");
    assertTrue(response.getBody().contains("OperationOutcome"),
        "Response should contain OperationOutcome");
    assertTrue(response.getBody().contains("issue"), "Response should contain issue");
  }

  /**
   * Test CodeSystem $lookup with blank code query parameter returns 400 instead of 500. See
   * OP-2835: an empty {@code code} param was falling through to an unhandled Lucene parse exception
   * and surfacing as a 500 instead of a 400.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupBlankCodeReturnsBadRequest() throws Exception {
    final String endpoint =
        LOCALHOST + port + "/fhir/r4/CodeSystem/$lookup?system=http://loinc.org&code=";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final HttpHeaders headers = new HttpHeaders();
    headers.set("Accept", "application/fhir+json");
    final HttpEntity<String> requestEntity = new HttpEntity<>("", headers);

    final ResponseEntity<String> response =
        this.restTemplate.exchange(endpoint, HttpMethod.GET, requestEntity, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode(),
        "Blank code parameter should return 400, not 500");
    assertNotNull(response.getBody(), "Response should not be null");
    assertTrue(response.getBody().contains("OperationOutcome"),
        "Response should contain OperationOutcome");
    assertTrue(response.getBody().contains("issue"), "Response should contain issue");
  }

  /**
   * Test CodeSystem $lookup with a raw un-encoded {@code %} in {@code code} returns 400 instead of
   * 500. See OP-3143: HAPI URL-decodes the query string and {@code URLDecoder} throws
   * {@code IllegalArgumentException} before the lookup handler runs.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupUnencodedPercentReturnsBadRequest() throws Exception {
    final String endpoint =
        LOCALHOST + port + "/fhir/r4/CodeSystem/$lookup?system=http://loinc.org&code=MON%_BLD";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final String[] raw = getRaw(endpoint);
    LOGGER.info("Response status: {}", raw[0]);
    LOGGER.info("Response body: {}", raw[1]);

    assertEquals("400", raw[0], "Unencoded % in code should return 400, not 500");
    assertNotNull(raw[1], "Response should not be null");
    assertTrue(raw[1].contains("OperationOutcome"), "Response should contain OperationOutcome");
    assertTrue(raw[1].contains("issue"), "Response should contain issue");
  }

  /**
   * Test CodeSystem $lookup with a correctly encoded percent ({@code %25}) is not treated as a
   * malformed query string. The lab mnemonic is not a LOINC code, so a successful parse is 404.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupEncodedPercentIsNotMalformed() throws Exception {
    final String endpoint =
        LOCALHOST + port + "/fhir/r4/CodeSystem/$lookup?system=http://loinc.org&code=MON%25_BLD";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final String[] raw = getRaw(endpoint);
    LOGGER.info("Response status: {}", raw[0]);
    LOGGER.info("Response body: {}", raw[1]);

    assertEquals("404", raw[0], "Encoded %25 should parse and miss the unknown code");
    assertNotNull(raw[1], "Response should not be null");
    assertTrue(raw[1].contains("OperationOutcome"), "Response should contain OperationOutcome");
  }

  /**
   * Test CodeSystem $lookup with invalid code returns 404.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupInvalidCodeReturnsBadRequest() throws Exception {
    final String endpoint = LOCALHOST + port
        + "/fhir/r4/CodeSystem/$lookup?code=INVALID_CODE&system=http://snomed.info/sct";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final HttpHeaders headers = new HttpHeaders();
    headers.set("Accept", "application/fhir+json");
    final HttpEntity<String> requestEntity = new HttpEntity<>("", headers);

    final ResponseEntity<String> response =
        this.restTemplate.exchange(endpoint, HttpMethod.GET, requestEntity, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode(), "Invalid code should return 404");
    assertNotNull(response.getBody(), "Response should not be null");
    assertTrue(response.getBody().contains("OperationOutcome"),
        "Response should contain OperationOutcome");
  }

  /**
   * Test CodeSystem $lookup with LOINC code when multiple versions exist. This test loads a fake
   * version 2.84 based on version 2.83, verifies that lookup works correctly with version specified,
   * then cleans up the fake version.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupLoincWithVersion() throws Exception {
    // Load a fake version 2.84 based on 2.83
    final ClassPathResource baseResource =
        new ClassPathResource("data/CodeSystem-loinc-sandbox-2.83-r4.json");
    final String baseJson = Files.readString(baseResource.getFile().toPath(), StandardCharsets.UTF_8);

    // Replace version 2.83 with 2.84
    final String fakeJson = baseJson.replace("\"version\": \"2.83\"", "\"version\": \"2.84\"")
        .replace("\"2.83\"", "\"2.84\"").replace("-2.83-", "-2.84-");

    // Create temporary file
    final File tempFile = File.createTempFile("CodeSystem-loinc-sandbox-2.84-r4", ".json");
    tempFile.deleteOnExit();
    Files.write(tempFile.toPath(), fakeJson.getBytes(StandardCharsets.UTF_8));

    Terminology fakeTerminology = null;
    try {
      // Load the fake version 2.84
      LOGGER.info("Loading fake LOINC version 2.84 for testing");
      CodeSystemLoaderUtil.loadCodeSystem(searchService, tempFile, false, CodeSystem.class,
          new DefaultProgressListener());

      // Find the terminology that was just loaded
      final SearchParameters params = new SearchParameters(
          "terminology:LOINC AND version:2.84 AND publisher:SANDBOX", 0, 1, null, null);
      final ResultList<Terminology> results = searchService.find(params, Terminology.class);
      if (!results.getItems().isEmpty()) {
        fakeTerminology = results.getItems().get(0);
      }

      // Now test lookup with version 2.84 - should work without "multiple objects" error
      final String code = "66480-5";
      final String system = "http://loinc.org";
      final String version = "2.84";
      final String lookupParams =
          "/$lookup?code=" + code + "&system=" + system + "&version=" + version;
      final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + lookupParams;
      LOGGER.info("Testing lookup endpoint: {}", endpoint);

      final String content = this.restTemplate.getForObject(endpoint, String.class);
      LOGGER.info("Response content = {}", content);

      // Assert - Should NOT throw "Unexpectedly found more than one object" exception
      assertNotNull(content, "Response should not be null");
      assertFalse(content.contains("Unexpectedly found more than one object"),
          "Should not find multiple objects when version is specified - this validates the fix");

      // If successful, verify the response structure
      if (!content.contains("OperationOutcome") || content.contains("\"code\":\"not-found\"")) {
        // Either success or expected not-found (if code doesn't exist in test data)
        // Both are acceptable - the important thing is no "multiple objects" error
        LOGGER.info("Test passed: No 'multiple objects' error occurred");
      }

    } finally {
      // Clean up: remove the fake version 2.84
      if (fakeTerminology != null) {
        LOGGER.info("Cleaning up fake LOINC version 2.84");
        TerminologyUtility.removeTerminology(searchService, fakeTerminology.getId());
      }
      // Delete temp file
      if (tempFile.exists()) {
        tempFile.delete();
      }
    }
  }

  /**
   * LOINC $lookup with Regenstrief mode off returns both {@code status} (valueCode) and
   * {@code STATUS} (valueString) from sandbox data.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupLoincStatusBothPropertiesWhenRegenstriefOff() throws Exception {
    assertFalse(loincValueSetHelper.isEnabled());

    final Parameters result = lookupLoincStatusTestConcept();
    final Set<String> propertyKeys = collectLookupPropertyKeys(result);

    assertTrue(propertyKeys.contains("status|active"),
        "Expected status|active property, got: " + propertyKeys);
    assertTrue(propertyKeys.contains("STATUS|Active"),
        "Expected STATUS|Active property, got: " + propertyKeys);
    assertEquals("active", ((CodeType) result.getParameter("status").getValue()).getValue());
  }

  /**
   * LOINC $lookup with Regenstrief mode on suppresses lowercase {@code status} when {@code STATUS}
   * is also present.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupLoincSuppressesStatusWhenRegenstriefOn() throws Exception {
    ReflectionTestUtils.setField(loincValueSetHelper, "mode", ServerMode.REGENSTRIEF);
    try {
      final Parameters result = lookupLoincStatusTestConcept();
      final Set<String> propertyKeys = collectLookupPropertyKeys(result);

      assertFalse(propertyKeys.contains("status|active"),
          "status should be suppressed when STATUS is present in Regenstrief mode: "
              + propertyKeys);
      assertTrue(propertyKeys.contains("STATUS|Active"),
          "Expected STATUS|Active property, got: " + propertyKeys);
      assertEquals("active", ((CodeType) result.getParameter("status").getValue()).getValue());
    } finally {
      ReflectionTestUtils.setField(loincValueSetHelper, "mode", ServerMode.DEFAULT);
    }
  }

  /**
   * Test CodeSystem $lookup for LOINC code 10-9 using source and validation JSON files. Ensures
   * that all nodes and sub-nodes from the validation file are present in the API response.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  @Disabled // Input needs work, skipping for now
  public void testCodeSystemLookupLoincJsonStructure() throws Exception {
    Terminology terminology = null;
    try {
      // Arrange - load source CodeSystem file
      final ClassPathResource sourceResource =
          new ClassPathResource("data/loinc/CodeSystem-loinc-2.78-mini-source.json");
      final File sourceFile = sourceResource.getFile();

      LOGGER.info("Loading LOINC CodeSystem from: {}", sourceFile.getPath());
      CodeSystemLoaderUtil.loadCodeSystem(searchService, sourceFile, false, CodeSystem.class,
          new DefaultProgressListener());

      // Parse source to get code and version
      final String sourceJson = Files.readString(sourceFile.toPath(), StandardCharsets.UTF_8);
      final CodeSystem sourceCodeSystem = parser.parseResource(CodeSystem.class, sourceJson);

      assertNotNull(sourceCodeSystem);
      assertFalse(sourceCodeSystem.getConcept().isEmpty());

      final String version = sourceCodeSystem.getVersion();
      final String code = sourceCodeSystem.getConceptFirstRep().getCode();
      LOGGER.info("Loaded CodeSystem version: {}, testing code: {}", version, code);

      // Find the terminology that was just loaded for cleanup
      final SearchParameters params =
          new SearchParameters("terminology:LOINC AND version:" + version, 0, 1, null, null);
      final ResultList<Terminology> results = searchService.find(params, Terminology.class);
      if (!results.getItems().isEmpty()) {
        terminology = results.getItems().get(0);
      }

      // Load expected validation JSON
      final ClassPathResource validationResource =
          new ClassPathResource("data/loinc/CodeSystem-loinc-2.78-mini-fhir-validation.json");
      final String expectedJson =
          Files.readString(validationResource.getFile().toPath(), StandardCharsets.UTF_8);

      final JsonNode expectedNode = objectMapper.readTree(expectedJson);

      // Build lookup endpoint using system, code, and version from the source
      // file
      final String system = "http://loinc.org";
      final String lookupParams =
          "/$lookup?system=" + system + "&code=" + code + "&version=" + version;
      final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + lookupParams;
      LOGGER.info("Testing LOINC lookup endpoint: {}", endpoint);

      // Act
      final String content = this.restTemplate.getForObject(endpoint, String.class);
      assertNotNull(content, "Lookup response should not be null");
      LOGGER.info("Actual response JSON: {}", content);
      LOGGER.info("Expected validation JSON: {}", expectedJson);

      // Verify we got a successful response, not an error
      assertFalse(content.contains("OperationOutcome") && content.contains("error"),
          "Lookup should succeed, not return an error. Response: " + content);

      final JsonNode actualNode = objectMapper.readTree(content);

      // Assert - compare only designations and properties using semantic keys
      final List<String> missingItems = new ArrayList<>();

      final JsonNode expectedParams = expectedNode.get("parameter");
      final JsonNode actualParams = actualNode.get("parameter");

      if (expectedParams != null && expectedParams.isArray() && actualParams != null
          && actualParams.isArray()) {

        // Build sets of actual designation/property keys (order-insensitive)
        final Set<String> actualDesignationKeys = new HashSet<>();
        final Set<String> actualPropertyKeys = new HashSet<>();

        for (final JsonNode actualParam : actualParams) {
          if (actualParam.has("name")) {
            final String name = actualParam.get("name").asString();
            if ("designation".equals(name)) {
              final String key = buildDesignationKey(actualParam);
              if (key != null) {
                actualDesignationKeys.add(key);
              }
            } else if ("property".equals(name)) {
              final String key = buildPropertyKey(actualParam);
              if (key != null) {
                actualPropertyKeys.add(key);
              }
            }
          }
        }

        // Compare expected designations/properties against actual sets
        for (final JsonNode expectedParam : expectedParams) {
          if (expectedParam.has("name")) {
            final String name = expectedParam.get("name").asString();

            if ("designation".equals(name)) {
              final String key = buildDesignationKey(expectedParam);
              if (key != null && !actualDesignationKeys.contains(key)) {
                missingItems.add("designation: " + key);
              }
            } else if ("property".equals(name)) {
              final String key = buildPropertyKey(expectedParam);
              if (key != null && !actualPropertyKeys.contains(key)) {
                missingItems.add("property: " + key);
              }
            }
          }
        }
      }

      if (!missingItems.isEmpty()) {
        LOGGER.error("Missing {} designations/properties (by semantic key):", missingItems.size());
        for (final String item : missingItems) {
          LOGGER.error("  {}", item);
        }
        assertTrue(false,
            "Missing " + missingItems.size() + " designations/properties. See logs for details.");
      }
    } finally {
      // Clean up: remove the loaded terminology
      if (terminology != null) {
        LOGGER.info("Cleaning up loaded LOINC terminology");
        TerminologyUtility.removeTerminology(searchService, terminology.getId());
      }
    }
  }

  /**
   * Build a semantic key for a designation parameter, ignoring {@code part} order.
   *
   * @param param the designation parameter
   * @return a key of the form {@code language|use|value}, or {@code null} if it cannot be built
   */
  private String buildDesignationKey(final JsonNode param) {
    if (!param.has("part") || !param.get("part").isArray()) {
      return null;
    }
    String language = "";
    String use = "";
    String value = "";

    for (final JsonNode part : param.get("part")) {
      if (!part.has("name")) {
        continue;
      }
      final String partName = part.get("name").asString();
      if ("language".equals(partName) && part.has("valueCode")) {
        language = part.get("valueCode").asString();
      } else if ("use".equals(partName) && part.has("valueCoding")) {
        final JsonNode coding = part.get("valueCoding");
        if (coding.has("code")) {
          use = coding.get("code").asString();
        } else if (coding.has("display")) {
          use = coding.get("display").asString();
        }
      } else if ("value".equals(partName) && part.has("valueString")) {
        value = part.get("valueString").asString();
      }
    }

    if (value.isEmpty()) {
      return null;
    }
    return language + "|" + use + "|" + value;
  }

  /**
   * Build a semantic key for a property parameter, ignoring {@code part} order.
   *
   * @param param the property parameter
   * @return a key of the form {@code code|value}, or {@code null} if it cannot be built
   */
  private String buildPropertyKey(final JsonNode param) {
    if (!param.has("part") || !param.get("part").isArray()) {
      return null;
    }
    String code = "";
    String value = "";

    for (final JsonNode part : param.get("part")) {
      if (!part.has("name")) {
        continue;
      }
      final String partName = part.get("name").asString();
      if ("code".equals(partName) && part.has("valueCode")) {
        code = part.get("valueCode").asString();
      } else if ("value".equals(partName)) {
        if (part.has("valueString")) {
          value = part.get("valueString").asString();
        } else if (part.has("valueCode")) {
          value = part.get("valueCode").asString();
        } else if (part.has("valueCoding")) {
          final JsonNode coding = part.get("valueCoding");
          if (coding.has("code")) {
            value = coding.get("code").asString();
          } else if (coding.has("display")) {
            value = coding.get("display").asString();
          }
        }
      }
    }

    if (code.isEmpty() || value.isEmpty()) {
      return null;
    }
    return code + "|" + value;
  }

  /**
   * Second identical LOINC $lookup is served from the response cache (both modes keyed).
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupResponseCacheHit() throws Exception {
    FhirUtility.clearCaches();

    final Parameters first = lookupLoincStatusTestConcept();
    assertNotNull(first.getParameter("code"));

    final String keyDefault = CodeSystemLookupCache.buildKey(FhirVersionEnum.R4, "http://loinc.org",
        LOINC_SANDBOX_VERSION, LOINC_STATUS_TEST_CODE, null, false)
        + LOOKUP_KEY_SUFFIX;
    assertTrue(CodeSystemLookupCache.containsKey(keyDefault),
        "Expected default-mode lookup response cached: " + keyDefault);

    final Parameters second = lookupLoincStatusTestConcept();
    assertEquals(parser.encodeResourceToString(first), parser.encodeResourceToString(second));

    ReflectionTestUtils.setField(loincValueSetHelper, "mode", ServerMode.REGENSTRIEF);
    try {
      final Parameters regen = lookupLoincStatusTestConcept();
      assertNotNull(regen.getParameter("code"));
      final String keyRegen = CodeSystemLookupCache.buildKey(FhirVersionEnum.R4, "http://loinc.org",
          LOINC_SANDBOX_VERSION, LOINC_STATUS_TEST_CODE, null, true) + LOOKUP_KEY_SUFFIX;
      assertTrue(CodeSystemLookupCache.containsKey(keyRegen),
          "Expected Regenstrief-mode lookup response cached: " + keyRegen);
      assertNotEquals(keyDefault, keyRegen);
    } finally {
      ReflectionTestUtils.setField(loincValueSetHelper, "mode", ServerMode.DEFAULT);
    }
  }

  /**
   * Calls $lookup for the LOINC sandbox concept used in status/STATUS tests.
   *
   * @return parsed Parameters response
   */
  private Parameters lookupLoincStatusTestConcept() {
    final String lookupParams = "/$lookup?code=" + LOINC_STATUS_TEST_CODE
        + "&system=http://loinc.org&version=" + LOINC_SANDBOX_VERSION;
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + lookupParams;
    LOGGER.info("Testing LOINC status lookup endpoint: {}", endpoint);

    final String content = this.restTemplate.getForObject(endpoint, String.class);
    assertNotNull(content, "Lookup response should not be null");
    assertFalse(content.contains("OperationOutcome") && content.contains("error"),
        "Lookup should succeed, not return an error. Response: " + content);
    return parser.parseResource(Parameters.class, content);
  }

  /**
   * Collects {@code code|value} keys from $lookup property parameters.
   *
   * @param parameters the lookup response
   * @return property keys
   */
  private static Set<String> collectLookupPropertyKeys(final Parameters parameters) {
    final Set<String> keys = new HashSet<>();
    for (final Parameters.ParametersParameterComponent param : parameters.getParameter()) {
      if (!"property".equals(param.getName())) {
        continue;
      }
      String code = null;
      String value = null;
      for (final Parameters.ParametersParameterComponent part : param.getPart()) {
        if ("code".equals(part.getName()) && part.getValue() instanceof CodeType codeType) {
          code = codeType.getValue();
        } else if ("value".equals(part.getName())) {
          if (part.getValue() instanceof CodeType valueCode) {
            value = valueCode.getValue();
          } else if (part.getValue() instanceof StringType valueString) {
            value = valueString.getValue();
          }
        }
      }
      if (code != null && value != null) {
        keys.add(code + "|" + value);
      }
    }
    return keys;
  }

  /**
   * Assert that all fields and values in the expected JSON tree are present in the actual tree.
   * Object fields must exist and match recursively, and array elements must have at least one
   * matching element (order-insensitive).
   *
   * @param expected the expected JSON node
   * @param actual the actual JSON node
   * @param path the JSON path for error reporting
   */
  @SuppressWarnings("unused")
  private void assertJsonContains(final JsonNode expected, final JsonNode actual,
    final String path) {
    assertNotNull(actual, "Actual JSON node should not be null at path: " + path);

    if (expected.isObject()) {
      expected.propertyNames().iterator().forEachRemaining(fieldName -> {
        final String fieldPath = path.isEmpty() ? fieldName : path + "." + fieldName;
        if (!actual.has(fieldName)) {
          final StringBuilder errorMsg = new StringBuilder("Missing field: ").append(fieldPath);
          if (actual.isObject()) {
            errorMsg.append("\nActual fields present: ");
            actual.propertyNames().iterator().forEachRemaining(f -> errorMsg.append(f).append(", "));
          }
          assertTrue(false, errorMsg.toString());
        }
        assertJsonContains(expected.get(fieldName), actual.get(fieldName), fieldPath);
      });
    } else if (expected.isArray()) {
      for (int i = 0; i < expected.size(); i++) {
        final JsonNode expectedElement = expected.get(i);
        final String elementPath = path + "[" + i + "]";
        boolean matched = false;
        for (int j = 0; j < actual.size(); j++) {
          final JsonNode actualElement = actual.get(j);
          try {
            assertJsonContains(expectedElement, actualElement, elementPath);
            matched = true;
            break;
          } catch (final AssertionError e) {
            // Try next element
          }
        }
        if (!matched) {
          final StringBuilder errorMsg = new StringBuilder("Missing array element at ")
              .append(elementPath).append(": ").append(expectedElement.toString())
              .append("\nActual array has ").append(actual.size()).append(" elements");
          if (actual.isArray() && actual.size() > 0 && actual.get(0).isObject()
              && actual.get(0).has("name")) {
            errorMsg.append("\nActual parameter names: ");
            for (int k = 0; k < Math.min(actual.size(), 20); k++) {
              final JsonNode param = actual.get(k);
              if (param.has("name")) {
                errorMsg.append(param.get("name").asString()).append(", ");
              }
            }
            if (actual.size() > 20) {
              errorMsg.append("... (showing first 20)");
            }
          }
          assertTrue(false, errorMsg.toString());
        }
      }
    } else {
      if (!expected.equals(actual)) {
        assertTrue(false, "Value mismatch at path " + path + ": expected=" + expected.toString()
            + ", actual=" + actual.toString());
      }
    }
  }

  /**
   * Test CodeSystem read with unknown ID returns 404.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemReadUnknownIdReturnsNotFound() throws Exception {
    final String endpoint = LOCALHOST + port + "/fhir/r4/CodeSystem/UNKNOWN_ID";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final ResponseEntity<String> response = this.restTemplate.getForEntity(endpoint, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode(), "Unknown ID should return 404");
    assertNotNull(response.getBody(), "Response should not be null");
    assertTrue(response.getBody().contains("OperationOutcome"),
        "Response should contain OperationOutcome");
  }

  /**
   * Test CodeSystem vread with _history/1 returns 200 and valid CodeSystem.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemVreadHistoryVersion1ReturnsOk() throws Exception {
    final String csId = CodeSystemLoaderUtil.mapOriginalId("69e4644c-a304-4aca-b6c6-12283dc3db2f");
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + "/" + csId + "/_history/1";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final CodeSystem codeSystem = parser.parseResource(CodeSystem.class, content);

    assertNotNull(codeSystem);
    assertEquals(ResourceType.CodeSystem, codeSystem.getResourceType());
    assertTrue(codeSystem.getId().equals("CodeSystem/" + csId)
        || codeSystem.getId().equals("CodeSystem/" + csId + "/_history/1"));
  }

  /**
   * Test CodeSystem vread with non-existent history version returns 404 and OperationOutcome
   * stating resource exists but does not have that history version.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemVreadHistoryVersionNonExistentReturnsNotFound() throws Exception {
    final String csId = CodeSystemLoaderUtil.mapOriginalId("69e4644c-a304-4aca-b6c6-12283dc3db2f");
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM + "/" + csId + "/_history/22";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final ResponseEntity<String> response = this.restTemplate.getForEntity(endpoint, String.class);

    assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    assertNotNull(response.getBody());
    final OperationOutcome outcome =
        parser.parseResource(OperationOutcome.class, response.getBody());
    assertNotNull(outcome.getIssue());
    assertFalse(outcome.getIssue().isEmpty());
    assertEquals(OperationOutcome.IssueSeverity.ERROR, outcome.getIssueFirstRep().getSeverity());
    assertEquals(IssueType.NOTFOUND, outcome.getIssueFirstRep().getCode());
    assertTrue(
        outcome.getIssueFirstRep().getDiagnostics() != null && outcome.getIssueFirstRep()
            .getDiagnostics().contains("exists but does not have history version 22"),
        "Diagnostics should state resource exists but does not have history version 22");
  }

  /**
   * Test ValueSet $expand with missing URL parameter returns 400.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetExpandMissingUrlReturnsBadRequest() throws Exception {
    final String endpoint = LOCALHOST + port + "/fhir/r4/ValueSet/$expand";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final HttpHeaders headers = new HttpHeaders();
    headers.set("Content-Type", "application/fhir+json");
    final HttpEntity<String> requestEntity = new HttpEntity<>("", headers);

    final ResponseEntity<String> response =
        this.restTemplate.postForEntity(endpoint, requestEntity, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode(),
        "Missing URL parameter should return 400");
    assertNotNull(response.getBody(), "Response should not be null");
    assertTrue(response.getBody().contains("OperationOutcome"),
        "Response should contain OperationOutcome");
  }

  /**
   * Test ValueSet $expand rejects the unknown version parameter.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetExpandUnknownVersionReturnsBadRequest() throws Exception {
    final String expandParams =
        "/$expand?url=http://www.nlm.nih.gov/research/umls/rxnorm?fhir_vs&version=2.81";
    final String endpoint = LOCALHOST + port + FHIR_VALUESET + expandParams;
    final ResponseEntity<String> response = this.restTemplate.getForEntity(endpoint, String.class);

    assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode(),
        "Unknown version parameter should return 400");
    assertNotNull(response.getBody(), "Response should not be null");
    assertTrue(response.getBody().contains("OperationOutcome"),
        "Response should contain OperationOutcome");
    assertTrue(response.getBody().contains("Input parameter 'version' is not supported"),
        "Diagnostics should name the unknown parameter");
  }

  /**
   * Test ValueSet $expand accepts valueSetVersion and rejects an unknown search parameter.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetExpandValueSetVersionAndUnknownSearchParam() throws Exception {
    final String base = "/$expand?url=http://www.nlm.nih.gov/research/umls/rxnorm?fhir_vs&count=1";
    final String endpoint = LOCALHOST + port + FHIR_VALUESET + base;
    final ResponseEntity<String> expandedResponse =
        this.restTemplate.getForEntity(endpoint, String.class);
    assertEquals(HttpStatus.OK, expandedResponse.getStatusCode(), expandedResponse.getBody());
    final ValueSet expanded = parser.parseResource(ValueSet.class, expandedResponse.getBody());
    assertNotNull(expanded.getVersion(), "Expanded value set should have a version");

    final String versioned = endpoint + "&valueSetVersion="
        + URLEncoder.encode(expanded.getVersion(), StandardCharsets.UTF_8);
    final ResponseEntity<String> versionedResponse =
        this.restTemplate.getForEntity(versioned, String.class);
    assertEquals(HttpStatus.OK, versionedResponse.getStatusCode(),
        "Declared valueSetVersion should expand");

    final String search = LOCALHOST + port + FHIR_VALUESET + "?notAParam=1";
    final ResponseEntity<String> searchResponse =
        this.restTemplate.getForEntity(search, String.class);
    assertEquals(HttpStatus.BAD_REQUEST, searchResponse.getStatusCode(), searchResponse.getBody());
    assertNotNull(searchResponse.getBody(), "Response should not be null");
    assertTrue(searchResponse.getBody().contains("notAParam"), searchResponse.getBody());
  }

  /**
   * Test ValueSet $validate-code with missing parameters returns 400.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetValidateCodeMissingParametersReturnsBadRequest() throws Exception {
    final String endpoint = LOCALHOST + port + "/fhir/r4/ValueSet/$validate-code";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final HttpHeaders headers = new HttpHeaders();
    headers.set("Content-Type", "application/fhir+json");
    final HttpEntity<String> requestEntity = new HttpEntity<>("", headers);

    final ResponseEntity<String> response =
        this.restTemplate.postForEntity(endpoint, requestEntity, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode(),
        "Missing parameters should return 400");
    assertNotNull(response.getBody(), "Response should not be null");
    assertTrue(response.getBody().contains("OperationOutcome"),
        "Response should contain OperationOutcome");
  }

  /**
   * Test ValueSet read with unknown ID returns 404.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetReadUnknownIdReturnsNotFound() throws Exception {
    final String endpoint = LOCALHOST + port + "/fhir/r4/ValueSet/UNKNOWN_ID";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final ResponseEntity<String> response = this.restTemplate.getForEntity(endpoint, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode(), "Unknown ID should return 404");
    assertNotNull(response.getBody(), "Response should not be null");
    assertTrue(response.getBody().contains("OperationOutcome"),
        "Response should contain OperationOutcome");
  }

  /**
   * Test ValueSet read by LL code with server.mode=default.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testValueSetReadLllgByCodeDefaultMode() throws Exception {
    final String endpoint = LOCALHOST + port + FHIR_VALUESET + "/" + LL_VS_ID;
    LOGGER.info("endpoint = {}", endpoint);

    final ResponseEntity<String> response = this.restTemplate.getForEntity(endpoint, String.class);
    assertEquals(HttpStatus.OK, response.getStatusCode());
    final ValueSet vs = parser.parseResource(ValueSet.class, response.getBody());
    assertEquals(LL_VS_URL, vs.getUrl());
    assertNotEquals(LL_VS_ID, vs.getIdElement().getIdPart());
  }

  /**
   * Test ValueSet search by url for LOINC LL value set (from CodeSystem-loinc-sandbox-2.83-r4).
   * Requires server.mode=regenstrief.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  @Disabled("Disabled until we have a way to test this")
  public void testValueSetSearchByUrlLllg() throws Exception {
    final String endpoint =
        LOCALHOST + port + FHIR_VALUESET + "?url=" + URLEncoder.encode(LL_VS_URL, "UTF-8");
    LOGGER.info("Testing endpoint: {}", endpoint);

    final String content = this.restTemplate.getForObject(endpoint, String.class);
    final Bundle bundle = parser.parseResource(Bundle.class, content);

    assertNotNull(bundle);
    assertEquals(ResourceType.Bundle, bundle.getResourceType());
    assertTrue(bundle.getTotal() >= 1,
        "Bundle should contain at least one LL value set for url=" + LL_VS_URL);
    final boolean found = bundle.getEntry().stream().anyMatch(
        e -> e.getResource() instanceof ValueSet && LL_VS_ID.equals(e.getResource().getIdPart())
            && LL_VS_URL.equals(((ValueSet) e.getResource()).getUrl()));
    assertTrue(found, "Bundle should contain ValueSet " + LL_VS_ID + " with url " + LL_VS_URL);
  }

  /**
   * Test ConceptMap $translate with missing parameters returns 400.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testConceptMapTranslateMissingParametersReturnsBadRequest() throws Exception {
    final String endpoint = LOCALHOST + port + "/fhir/r4/ConceptMap/$translate";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final HttpHeaders headers = new HttpHeaders();
    headers.set("Content-Type", "application/fhir+json");
    final HttpEntity<String> requestEntity = new HttpEntity<>("", headers);

    final ResponseEntity<String> response =
        this.restTemplate.postForEntity(endpoint, requestEntity, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode(),
        "Missing parameters should return 400");
    assertNotNull(response.getBody(), "Response should not be null");
    assertTrue(response.getBody().contains("OperationOutcome"),
        "Response should contain OperationOutcome");
  }

  /**
   * Test ConceptMap read with unknown ID returns 404.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testConceptMapReadUnknownIdReturnsNotFound() throws Exception {
    final String endpoint = LOCALHOST + port + "/fhir/r4/ConceptMap/UNKNOWN_ID";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final ResponseEntity<String> response = this.restTemplate.getForEntity(endpoint, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode(), "Unknown ID should return 404");
    assertNotNull(response.getBody(), "Response should not be null");
    assertTrue(response.getBody().contains("OperationOutcome"),
        "Response should contain OperationOutcome");
  }

  /**
   * Test Bundle $transaction with invalid bundle type returns 400.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testBundleTransactionInvalidTypeReturnsBadRequest() throws Exception {
    final String endpoint = LOCALHOST + port + "/fhir/r4/$transaction";
    LOGGER.info("Testing endpoint: {}", endpoint);

    final String requestBody = "{\"resourceType\":\"Bundle\",\"type\":\"invalid-type\"}";
    final HttpHeaders headers = new HttpHeaders();
    headers.set("Content-Type", "application/fhir+json");
    final HttpEntity<String> requestEntity = new HttpEntity<>(requestBody, headers);

    final ResponseEntity<String> response =
        this.restTemplate.postForEntity(endpoint, requestEntity, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode(),
        "Invalid bundle type should return 400");
    assertNotNull(response.getBody(), "Response should not be null");
    assertTrue(response.getBody().contains("OperationOutcome"),
        "Response should contain OperationOutcome");
  }

  /**
   * Test that error responses never return 500 status.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testErrorResponsesNeverReturn500() throws Exception {
    final String[] endpoints = {
        LOCALHOST + port + "/fhir/r4/CodeSystem/$lookup",
        LOCALHOST + port + "/fhir/r4/ValueSet/$expand",
        LOCALHOST + port + "/fhir/r4/ConceptMap/$translate",
        LOCALHOST + port + "/fhir/r4/CodeSystem/UNKNOWN_ID",
        LOCALHOST + port + "/fhir/r4/ValueSet/UNKNOWN_ID",
        LOCALHOST + port + "/fhir/r4/ConceptMap/UNKNOWN_ID"
    };

    for (final String endpoint : endpoints) {
      LOGGER.info("Testing endpoint: {}", endpoint);

      final HttpHeaders headers = new HttpHeaders();
      headers.set("Content-Type", "application/fhir+json");
      final HttpEntity<String> requestEntity = new HttpEntity<>("", headers);

      final ResponseEntity<String> response =
          this.restTemplate.postForEntity(endpoint, requestEntity, String.class);
      LOGGER.info("Response status for {}: {}", endpoint, response.getStatusCode());

      assertTrue(response.getStatusCode().is4xxClientError(), "Endpoint " + endpoint
          + " should return 4xx, not 5xx. Status: " + response.getStatusCode());
    }
  }

  /**
   * GET a raw URL without client-side encoding of {@code %}. {@link java.net.URI#create} and
   * {@code TestRestTemplate} reject or rewrite an un-encoded percent, which would miss OP-3143.
   *
   * @param endpoint the endpoint
   * @return status code and body
   * @throws Exception the exception
   */
  private static String[] getRaw(final String endpoint) throws Exception {
    @SuppressWarnings("deprecation")
    final HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
    conn.setRequestProperty("Accept", "application/fhir+json");
    conn.setInstanceFollowRedirects(false);
    final int status = conn.getResponseCode();
    final InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
    final String body =
        stream == null ? "" : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    conn.disconnect();
    return new String[] {
        String.valueOf(status), body
    };
  }

  /**
   * Teardown.
   */
  @AfterAll
  public static void teardown() {
    // There are tests that delete content. So any subsequent tests should re-setup the data
    setSetupOnce(false);
  }
}
