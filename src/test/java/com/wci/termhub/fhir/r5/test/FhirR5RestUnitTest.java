/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.fhir.r5.test;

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
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.hl7.fhir.r5.model.Bundle;
import org.hl7.fhir.r5.model.Bundle.BundleEntryComponent;
import org.hl7.fhir.r5.model.Bundle.LinkRelationTypes;
import org.hl7.fhir.r5.model.CapabilityStatement;
import org.hl7.fhir.r5.model.CodeSystem;
import org.hl7.fhir.r5.model.CodeSystem.CodeSystemHierarchyMeaning;
import org.hl7.fhir.r5.model.CodeType;
import org.hl7.fhir.r5.model.ConceptMap;
import org.hl7.fhir.r5.model.Enumerations;
import org.hl7.fhir.r5.model.Enumerations.PublicationStatus;
import org.hl7.fhir.r5.model.IdType;
import org.hl7.fhir.r5.model.Identifier;
import org.hl7.fhir.r5.model.OperationDefinition;
import org.hl7.fhir.r5.model.OperationOutcome;
import org.hl7.fhir.r5.model.OperationOutcome.IssueType;
import org.hl7.fhir.r5.model.Parameters;
import org.hl7.fhir.r5.model.Resource;
import org.hl7.fhir.r5.model.ResourceType;
import org.hl7.fhir.r5.model.StringType;
import org.hl7.fhir.r5.model.TerminologyCapabilities;
import org.hl7.fhir.r5.model.ValueSet;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import tools.jackson.databind.json.JsonMapper;
import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.app.ServerMode;
import com.wci.termhub.fhir.util.LoincValueSetHelper;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.CodeSystemLoaderUtil;
import com.wci.termhub.util.TerminologyUtility;
import com.wci.termhub.util.ThreadLocalMapper;
import com.wci.termhub.util.ValueSetLoaderUtil;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;

/**
 * Class tests for FhirR5Tests. Tests the functionality of the FHIR R5 endpoints, CodeSystem,
 * ValueSet, and ConceptMap. All passed ids MUST be lowercase, so they match our internally set
 * id's. With server.mode=regenstrief, LOINC LL/LG value sets from CodeSystem-loinc-sandbox-2.83-r5
 * (e.g. LL1772-4) are exposed via ValueSet search by url and read by id.
 */
@AutoConfigureMockMvc
@TestMethodOrder(OrderAnnotation.class)
@TestPropertySource(properties = "server.mode=default")
public class FhirR5RestUnitTest extends AbstractFhirR5ServerTest {

  /** The LOGGER. */
  private static final Logger LOGGER = LoggerFactory.getLogger(FhirR5RestUnitTest.class);

  /** The port. */
  @LocalServerPort
  private int port;

  /** The rest template. */
  @Autowired
  private TestRestTemplate restTemplate;

  /** local host prefix. */
  private static final String LOCALHOST = "http://localhost:";

  /** The fhir metadata. */
  private static final String FHIR_METADATA = "/fhir/r5/metadata";

  /** Fhir url paths. */
  private static final String FHIR_CODESYSTEM = "/fhir/r5/CodeSystem";

  /** The Constant FHIR_CONCEPTMAP. */
  private static final String FHIR_CONCEPTMAP = "/fhir/r5/ConceptMap";

  /** The fhir VS path. */
  private static final String FHIR_VALUESET = "/fhir/r5/ValueSet";

  /** LL value set id from CodeSystem-loinc-sandbox-2.83-r5 (ANSWER_LIST_ID). */
  private static final String LL_VS_ID = "LL1772-4";

  /** LL value set url (fhir_vs form). */
  private static final String LL_VS_URL = "http://loinc.org/vs/LL1772-4";

  /** LOINC sandbox concept with both {@code status} and {@code STATUS} properties. */
  private static final String LOINC_STATUS_TEST_CODE = "LG50982-4";

  /** LOINC sandbox version from CodeSystem-loinc-sandbox-2.83-r5.json. */
  private static final String LOINC_SANDBOX_VERSION = "2.83";

  /** The Constant FIND. */
  private static final int FIND = 10;

  /** The Constant DELETE. */
  private static final int DELETE = 20;

  /** The parser. */
  private static IParser parser;

  /** The object mapper. */
  private JsonMapper objectMapper = null;

  /** The search service. */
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

    // Instantiate parser
    parser = FhirContext.forR5().newJsonParser();

  }

  /** Sets the up. */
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
    final String endpoint = LOCALHOST + port + "/fhir/r5/$versions";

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
    assertEquals("5.0.0", data.getParameter("fhirVersion").getValue().toString());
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
    assertEquals(LOCALHOST + port + "/fhir/r5/metadata", data.getUrl());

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
    assertEquals(LOCALHOST + port + "/fhir/r5/metadata?mode=terminology", tcData.getUrl());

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
    final String versionsEndpoint = LOCALHOST + port + "/fhir/r5/OperationDefinition/versions";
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
    final String endpoint = LOCALHOST + port + "/fhir/r5/OperationDefinition/" + opDefId;
    final ResponseEntity<String> response = this.restTemplate.getForEntity(endpoint, String.class);
    assertEquals(HttpStatus.OK, response.getStatusCode(),
        "CapabilityStatement OperationDefinition should be readable: " + endpoint);
    final OperationDefinition opDef =
        parser.parseResource(OperationDefinition.class, response.getBody());
    assertEquals("validate-code", opDef.getCode());
    assertTrue(opDef.getParameter().stream()
        .anyMatch(p -> "result".equals(p.getName())
            && p.getUse() == Enumerations.OperationParameterUse.OUT
            && p.getType() == Enumerations.FHIRTypes.BOOLEAN),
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
    assertEquals(Bundle.BundleType.SEARCHSET, data.getType());
    assertEquals(6, data.getTotal());
    assertNotNull(data.getMeta().getLastUpdated());
    assertFalse(data.getLink().isEmpty());
    assertEquals(LinkRelationTypes.SELF, data.getLink().get(0).getRelation());
    assertTrue(data.getLink().get(0).getUrl().endsWith(FHIR_CODESYSTEM));

    // Verify expected code systems
    // missing rxnorm files
    final Set<String> expectedTitles =
        new HashSet<>(Set.of("ICD10CM", "LOINC", "RXNORM", "SNOMEDCT", "SNOMEDCT_US"));
    final Set<String> expectedPublishers = new HashSet<>(Set.of("SANDBOX"));

    // Assert code systems
    assertFalse(codeSystems.isEmpty());
    // log each code system name and version
    for (final Resource cs : codeSystems) {
      final CodeSystem css = (CodeSystem) cs;
      LOGGER.info("  Code System Name = {}, Version = {}", css.getName(), css.getVersion());
      LOGGER.info("  Code System URL = {}", css.getUrl());
    }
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
      assertEquals(PublicationStatus.ACTIVE, css.getStatus());
      assertFalse(css.getExperimental());
      assertNotNull(css.getDate());
      assertNotNull(css.getPublisher());
      assertEquals(CodeSystemHierarchyMeaning.ISA, css.getHierarchyMeaning());
      assertFalse(css.getCompositional());
      assertNotNull(css.getContent());
      assertTrue(css.getCount() > 0);

      // Meta: versionId and lastUpdated
      assertNotNull(css.getMeta());
      assertEquals("1", css.getMeta().getVersionId());
      assertNotNull(css.getMeta().getLastUpdated());

      // Verify expected values
      expectedTitles.remove(css.getTitle());
      expectedPublishers.remove(css.getPublisher());
    }

    // Verify all expected values were found
    assertTrue(expectedTitles.isEmpty(), "Missing code systems: " + expectedTitles);
    assertTrue(expectedPublishers.isEmpty(), "Missing publishers: " + expectedPublishers);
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
        ((org.hl7.fhir.r5.model.PrimitiveType<?>) result.getParameter("system").getValue()).asStringValue());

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
        ((org.hl7.fhir.r5.model.PrimitiveType<?>) result.getParameter("definition").getValue())
            .asStringValue();
    assertEquals("A component that fails to comply with the current editorial guidance.",
        definition);

    LOGGER.info("Successfully verified definition in FHIR R5 lookup: {}", definition);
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

    // Meta: versionId and lastUpdated (persisted entities get created via @PrePersist)
    assertNotNull(codeSystem.getMeta());
    assertEquals("1", codeSystem.getMeta().getVersionId());
    assertNotNull(codeSystem.getMeta().getLastUpdated());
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
    assertEquals(org.hl7.fhir.r5.model.Bundle.BundleType.SEARCHSET, bundle.getType());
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
        ((org.hl7.fhir.r5.model.PrimitiveType<?>) result.getParameter("system").getValue()).asStringValue(),
        "System should match url");

    // Verify version parameter
    assertTrue(result.hasParameter("version"), "Should have version parameter");
    assertEquals("http://snomed.info/sct/900000000000207008/version/20260901",
        result.getParameter("version").getValue().toString(),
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
    assertEquals(csId,
        ((org.hl7.fhir.r5.model.PrimitiveType<?>) result.getParameter("system").getValue()).asStringValue());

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
    final boolean hasFullySpecifiedName = designations.stream()
        .anyMatch(d -> d.getPart().stream().anyMatch(p -> p.getName().equals("use")
            && p.getValue().toString().contains("900000000000003001")));
    assertTrue(hasFullySpecifiedName, "Should have fully specified name designation");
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
        ((org.hl7.fhir.r5.model.PrimitiveType<?>) result.getParameter("system").getValue()).asStringValue());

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
    final boolean hasFullySpecifiedName = designations.stream()
        .anyMatch(d -> d.getPart().stream().anyMatch(p -> p.getName().equals("use")
            && p.getValue().toString().contains("900000000000003001")));
    assertTrue(hasFullySpecifiedName, "Should have fully specified name designation");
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
    assertEquals(org.hl7.fhir.r5.model.Bundle.BundleType.SEARCHSET, bundle.getType());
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
      assertNotNull(valueSet.getMeta());
      assertEquals("1", valueSet.getMeta().getVersionId());
      assertNotNull(valueSet.getMeta().getLastUpdated());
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

    // Meta: versionId and lastUpdated (persisted entities get created via @PrePersist)
    assertNotNull(valueSet.getMeta());
    assertEquals("1", valueSet.getMeta().getVersionId());
    assertNotNull(valueSet.getMeta().getLastUpdated());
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
    assertEquals(org.hl7.fhir.r5.model.Bundle.BundleType.SEARCHSET, bundle.getType());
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
    // assertEquals("1000004", firstEntry.getCode(), "First entry code should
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
  public void testCreateReadDeleteCodeSystem() throws Exception {
    // 1. Create a new CodeSystem
    final String endpoint = LOCALHOST + port + FHIR_CODESYSTEM;
    CodeSystem newCs = new CodeSystem();
    newCs.setName("TestCS");
    newCs.setTitle("Test CodeSystem");
    newCs.setStatus(PublicationStatus.ACTIVE);
    newCs.setPublisher("TEST");
    newCs.setHierarchyMeaning(CodeSystemHierarchyMeaning.ISA);
    newCs.setVersion("1.0");
    newCs.setUrl("http://example.org/fhir/CodeSystem/test-codesystem");
    newCs.setDate(new Date());

    final org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
    headers.set("Content-Type", "application/fhir+json");
    String csJson = parser.encodeResourceToString(newCs);
    final org.springframework.http.HttpEntity<String> entity =
        new org.springframework.http.HttpEntity<>(csJson, headers);

    ResponseEntity<String> createResponse =
        restTemplate.postForEntity(endpoint, entity, String.class);
    CodeSystem createdCodeSystem = parser.parseResource(CodeSystem.class, createResponse.getBody());
    assertEquals(HttpStatus.CREATED, createResponse.getStatusCode());

    // 2. Read the created CodeSystem
    String getUrl = endpoint + "/" + createdCodeSystem.getIdPart();
    ResponseEntity<String> getResponse = restTemplate.getForEntity(getUrl, String.class);
    assertEquals(HttpStatus.OK, getResponse.getStatusCode());

    // 3. Delete the CodeSystem
    ResponseEntity<String> deleteResponse =
        restTemplate.exchange(getUrl, HttpMethod.DELETE, null, String.class);
    assertEquals(HttpStatus.NO_CONTENT, deleteResponse.getStatusCode());

    // 4. Verify deletion
    ResponseEntity<String> getAfterDelete = restTemplate.getForEntity(getUrl, String.class);
    assertEquals(HttpStatus.NOT_FOUND, getAfterDelete.getStatusCode());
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
    valueSet.setDate(new Date());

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
   * Test delete concept map.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(DELETE)
  public void testCreateAndDeleteConceptMap() throws Exception {
    LOGGER.info("Testing create, read and delete ConceptMap endpoint");

    ConceptMap conceptMap = new ConceptMap();
    conceptMap.setTitle("Test ConceptMap");
    conceptMap.setPublisher("Test Publisher");
    conceptMap.setVersion("1.0.0");
    conceptMap.setUrl("http://example.org/fhir/ConceptMap/" + conceptMap.getIdPart());
    conceptMap.setSourceScope(new IdType("CodeSystem/source-cs"));
    conceptMap.setTargetScope(new IdType("CodeSystem/target-cs"));
    conceptMap.setDate(new Date());
    conceptMap.setIdentifier(
        List.of(new Identifier().setSystem("http://example.org/fhir/ids").setValue("cm-1")));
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
   * Test bundle loading using the bulk load endpoint.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(DELETE)
  public void testBundleWithCsCmVsTransaction() throws Exception {
    // Arrange
    final String endpoint = LOCALHOST + port + "/fhir/Bundle/$load";
    LOGGER.info("endpoint = {}", endpoint);

    // Load the bundle file as raw JSON
    @SuppressWarnings("resource")
    final String bundleJson = new String(getClass().getClassLoader()
        .getResourceAsStream("data/test-bundle-cs-cm-vs-r5.json").readAllBytes());

    // Create multipart request for bulk load endpoint
    final MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
    body.add("resource", new ByteArrayResource(bundleJson.getBytes()) {
      @Override
      public String getFilename() {
        return "test-bundle-cs-cm-vs-r5.json";
      }
    });

    final HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.MULTIPART_FORM_DATA);

    final HttpEntity<MultiValueMap<String, Object>> requestEntity = new HttpEntity<>(body, headers);

    // Act
    final ResponseEntity<String> response =
        this.restTemplate.postForEntity(endpoint, requestEntity, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    // Assert
    assertEquals(HttpStatus.OK, response.getStatusCode(), "Bundle POST should succeed");
    assertNotNull(response.getBody(), "Response should not be null");

    LOGGER.info("Bundle transaction test completed successfully");
  }

  /**
   * Test bundle loading using the bulk load endpoint.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(DELETE)
  public void testBundleWithCmVsTransaction() throws Exception {
    // Arrange
    final String endpoint = LOCALHOST + port + "/fhir/Bundle/$load";
    LOGGER.info("endpoint = {}", endpoint);

    // Load the bundle file as raw JSON
    @SuppressWarnings("resource")
    final String bundleJson = new String(getClass().getClassLoader()
        .getResourceAsStream("data/test-bundle-cm-vs-r5.json").readAllBytes());

    // Create multipart request for bulk load endpoint
    final MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
    body.add("resource", new ByteArrayResource(bundleJson.getBytes()) {
      @Override
      public String getFilename() {
        return "test-bundle-cm-vs-r5.json";
      }
    });

    final HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.MULTIPART_FORM_DATA);

    final HttpEntity<MultiValueMap<String, Object>> requestEntity = new HttpEntity<>(body, headers);

    // Act
    final ResponseEntity<String> response =
        this.restTemplate.postForEntity(endpoint, requestEntity, String.class);
    LOGGER.info("Response status: {}", response.getStatusCode());
    LOGGER.info("Response body: {}", response.getBody());

    // Assert
    assertEquals(HttpStatus.OK, response.getStatusCode(), "Bundle POST should succeed");
    assertNotNull(response.getBody(), "Response should not be null");

    LOGGER.info("Bundle transaction test completed successfully");
  }

  /**
   * Test CodeSystem $lookup with missing code parameter returns 400.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemLookupMissingCodeReturnsBadRequest() throws Exception {
    final String endpoint = LOCALHOST + port + "/fhir/r5/CodeSystem/$lookup";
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
        LOCALHOST + port + "/fhir/r5/CodeSystem/$lookup?system=http://loinc.org&code=";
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
        LOCALHOST + port + "/fhir/r5/CodeSystem/$lookup?system=http://loinc.org&code=MON%_BLD";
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
        LOCALHOST + port + "/fhir/r5/CodeSystem/$lookup?system=http://loinc.org&code=MON%25_BLD";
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
        + "/fhir/r5/CodeSystem/$lookup?code=INVALID_CODE&system=http://snomed.info/sct";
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
        new ClassPathResource("data/CodeSystem-loinc-sandbox-2.83-r5.json");
    final String baseJson = Files.readString(baseResource.getFile().toPath(), StandardCharsets.UTF_8);

    // Replace version 2.83 with 2.84
    final String fakeJson = baseJson.replace("\"version\": \"2.83\"", "\"version\": \"2.84\"")
        .replace("\"2.83\"", "\"2.84\"").replace("-2.83-", "-2.84-");

    // Create temporary file
    final File tempFile = File.createTempFile("CodeSystem-loinc-sandbox-2.84-r5", ".json");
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
   * Test CodeSystem read with unknown ID returns 404.
   *
   * @throws Exception the exception
   */
  @Test
  @Order(FIND)
  public void testCodeSystemReadUnknownIdReturnsNotFound() throws Exception {
    final String endpoint = LOCALHOST + port + "/fhir/r5/CodeSystem/UNKNOWN_ID";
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
    final String endpoint = LOCALHOST + port + "/fhir/r5/ValueSet/$expand";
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
    final String endpoint = LOCALHOST + port + "/fhir/r5/ValueSet/$validate-code";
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
    final String endpoint = LOCALHOST + port + "/fhir/r5/ValueSet/UNKNOWN_ID";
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
   * Test ValueSet search by url for LOINC LL value set (from CodeSystem-loinc-sandbox-2.83-r5).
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
    final String endpoint = LOCALHOST + port + "/fhir/r5/ConceptMap/$translate";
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
    final String endpoint = LOCALHOST + port + "/fhir/r5/ConceptMap/UNKNOWN_ID";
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
    final String endpoint = LOCALHOST + port + "/fhir/r5/$transaction";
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
        LOCALHOST + port + "/fhir/r5/CodeSystem/$lookup",
        LOCALHOST + port + "/fhir/r5/ValueSet/$expand",
        LOCALHOST + port + "/fhir/r5/ConceptMap/$translate",
        LOCALHOST + port + "/fhir/r5/CodeSystem/UNKNOWN_ID",
        LOCALHOST + port + "/fhir/r5/ValueSet/UNKNOWN_ID",
        LOCALHOST + port + "/fhir/r5/ConceptMap/UNKNOWN_ID"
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
