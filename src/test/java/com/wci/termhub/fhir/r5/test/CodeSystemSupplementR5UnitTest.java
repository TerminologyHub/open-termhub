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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.hl7.fhir.r5.model.CodeSystem;
import org.hl7.fhir.r5.model.Enumerations.CodeSystemContentMode;
import org.hl7.fhir.r5.model.Enumerations.PublicationStatus;
import org.hl7.fhir.r5.model.Parameters;
import org.hl7.fhir.r5.model.Parameters.ParametersParameterComponent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;

import tools.jackson.databind.node.ObjectNode;
import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.fhir.util.FHIRServerResponseException;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.CodeSystemLoaderUtil;
import com.wci.termhub.util.StringUtility;
import com.wci.termhub.util.TerminologyUtility;
import com.wci.termhub.util.ThreadLocalMapper;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;

/**
 * Tests loading a CodeSystem supplement and retrieving its content through R5 $lookup.
 */
public class CodeSystemSupplementR5UnitTest extends AbstractFhirR5ServerTest {

  /** The supplement fixture. */
  private static final String SUPPLEMENT_FILE = "data/CodeSystem-icd10cm-supplement-sandbox-r5.json";

  /** The supplement url. */
  private static final String SUPPLEMENT_URL =
      "http://example.org/fhir/CodeSystem/icd10cm-supplement-sandbox";

  /** The url of the throwaway base used for the ambiguous-base case. */
  private static final String TEMP_BASE_URL = "http://example.org/fhir/CodeSystem/supplement-base";

  /** The url of the throwaway supplement used for the error cases. */
  private static final String TEMP_SUPPLEMENT_URL =
      "http://example.org/fhir/CodeSystem/supplement-negative";

  /** The parser. */
  private static final IParser PARSER = FhirContext.forR5().newJsonParser();

  /** The port. */
  @LocalServerPort
  private int port;

  /** The rest template. */
  @Autowired
  private TestRestTemplate restTemplate;

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /**
   * Loads the supplement after the shared sandbox data.
   *
   * @throws Exception the exception
   */
  @BeforeAll
  public void loadSupplement() throws Exception {
    removeByUri(SUPPLEMENT_URL);
    CodeSystemLoaderUtil.loadCodeSystem(searchService,
        new ClassPathResource(SUPPLEMENT_FILE).getFile(), false, CodeSystem.class,
        new DefaultProgressListener());
  }

  /**
   * Removes everything this suite loaded so other suites sharing the index are unaffected.
   *
   * @throws Exception the exception
   */
  @AfterAll
  public void removeSupplements() throws Exception {
    removeByUri(SUPPLEMENT_URL);
    removeByUri(TEMP_SUPPLEMENT_URL);
    removeByUri(TEMP_BASE_URL);
    FhirUtility.clearCaches();
  }

  /**
   * $lookup C50-C50 on ICD-10-CM, optionally with useSupplement.
   *
   * @param useSupplement the useSupplement canonical, or null
   * @return the lookup parameters
   * @throws Exception the exception
   */
  private Parameters lookupC50(final String useSupplement) throws Exception {
    final StringBuilder endpoint = new StringBuilder("http://localhost:").append(port)
        .append("/fhir/r5/CodeSystem/$lookup?system=http://hl7.org/fhir/sid/icd-10-cm&code=C50-C50");
    if (useSupplement != null) {
      endpoint.append("&useSupplement=").append(useSupplement);
    }
    return PARSER.parseResource(Parameters.class,
        restTemplate.getForObject(endpoint.toString(), String.class));
  }

  /**
   * Whether the lookup result includes the sandbox supplement designation, property, and
   * used-supplement.
   *
   * @param result the lookup result
   * @return true when all three are present
   */
  private static boolean hasSupplementContent(final Parameters result) {
    boolean designation = false;
    boolean property = false;
    boolean usedSupplement = false;
    for (final ParametersParameterComponent p : result.getParameter()) {
      if ("designation".equals(p.getName())) {
        for (final ParametersParameterComponent part : p.getPart()) {
          if ("value".equals(part.getName())
              && "Supplement test designation".equals(part.getValue().primitiveValue())) {
            designation = true;
          }
        }
      } else if ("property".equals(p.getName())) {
        String code = null;
        String value = null;
        for (final ParametersParameterComponent part : p.getPart()) {
          if ("code".equals(part.getName())) {
            code = part.getValue().primitiveValue();
          } else if ("value".equals(part.getName())) {
            value = part.getValue().primitiveValue();
          }
        }
        if ("RVU".equals(code) && "1.23".equals(value)) {
          property = true;
        }
      } else if ("used-supplement".equals(p.getName())) {
        usedSupplement = (SUPPLEMENT_URL + "|2026").equals(p.getValue().primitiveValue());
      }
    }
    return designation && property && usedSupplement;
  }

  /**
   * Whether any sandbox supplement designation, RVU property, or used-supplement is present.
   *
   * @param result the lookup result
   * @return true when any supplement marker is present
   */
  private static boolean hasAnySupplementMarker(final Parameters result) {
    for (final ParametersParameterComponent p : result.getParameter()) {
      if ("designation".equals(p.getName())) {
        for (final ParametersParameterComponent part : p.getPart()) {
          if ("value".equals(part.getName())
              && "Supplement test designation".equals(part.getValue().primitiveValue())) {
            return true;
          }
        }
      } else if ("property".equals(p.getName())) {
        String code = null;
        for (final ParametersParameterComponent part : p.getPart()) {
          if ("code".equals(part.getName())) {
            code = part.getValue().primitiveValue();
          }
        }
        if ("RVU".equals(code)) {
          return true;
        }
      } else if ("used-supplement".equals(p.getName())
          && (SUPPLEMENT_URL + "|2026").equals(p.getValue().primitiveValue())) {
        return true;
      }
    }
    return false;
  }

  /**
   * $lookup on the base code omits a local supplement unless useSupplement is given.
   *
   * @throws Exception the exception
   */
  @Test
  public void testLookupOmitsLocalSupplementWithoutUseSupplement() throws Exception {
    final Parameters result = lookupC50(null);
    assertFalse(hasAnySupplementMarker(result),
        "Local supplement applied without useSupplement: " + PARSER.encodeResourceToString(result));
  }

  /**
   * $lookup on the base code returns the supplement designation and property when
   * useSupplement names it.
   *
   * @throws Exception the exception
   */
  @Test
  public void testLookupIncludesSupplement() throws Exception {
    final Parameters result = lookupC50(SUPPLEMENT_URL + "|2026");
    assertTrue(hasSupplementContent(result),
        "Missing supplement content: " + PARSER.encodeResourceToString(result));
  }

  /**
   * Loading the same supplement twice is rejected rather than duplicated.
   *
   * @throws Exception the exception
   */
  @Test
  public void testDuplicateSupplementRejected() throws Exception {
    final FHIRServerResponseException e = assertThrows(FHIRServerResponseException.class,
        () -> CodeSystemLoaderUtil.loadCodeSystem(searchService,
            new ClassPathResource(SUPPLEMENT_FILE).getFile(), false, CodeSystem.class,
            new DefaultProgressListener()));
    assertEquals(409, e.getStatusCode());
  }

  /**
   * A supplement whose base is not loaded fails.
   *
   * @throws Exception the exception
   */
  @Test
  public void testMissingBaseFails() throws Exception {
    final File file = writeSupplement("http://example.org/fhir/CodeSystem/not-loaded");
    try {
      final FHIRServerResponseException e = assertThrows(FHIRServerResponseException.class,
          () -> CodeSystemLoaderUtil.loadCodeSystem(searchService, file, false, CodeSystem.class,
              new DefaultProgressListener()));
      assertEquals(417, e.getStatusCode());
    } finally {
      Files.deleteIfExists(file.toPath());
    }
  }

  /**
   * A supplement without CodeSystem.supplements fails.
   *
   * @throws Exception the exception
   */
  @Test
  public void testMissingSupplementsFieldFails() throws Exception {
    final File file = writeSupplement(null);
    try {
      final FHIRServerResponseException e = assertThrows(FHIRServerResponseException.class,
          () -> CodeSystemLoaderUtil.loadCodeSystem(searchService, file, false, CodeSystem.class,
              new DefaultProgressListener()));
      assertEquals(400, e.getStatusCode());
    } finally {
      Files.deleteIfExists(file.toPath());
    }
  }

  /**
   * A supplement whose base has more than one loaded version fails.
   *
   * @throws Exception the exception
   */
  @Test
  public void testAmbiguousBaseFails() throws Exception {
    final File base1 = writeBase("1");
    final File base2 = writeBase("2");
    final File file = writeSupplement(TEMP_BASE_URL);
    try {
      CodeSystemLoaderUtil.loadCodeSystem(searchService, base1, false, CodeSystem.class,
          new DefaultProgressListener());
      CodeSystemLoaderUtil.loadCodeSystem(searchService, base2, false, CodeSystem.class,
          new DefaultProgressListener());
      final FHIRServerResponseException e = assertThrows(FHIRServerResponseException.class,
          () -> CodeSystemLoaderUtil.loadCodeSystem(searchService, file, false, CodeSystem.class,
              new DefaultProgressListener()));
      assertEquals(417, e.getStatusCode());
    } finally {
      Files.deleteIfExists(base1.toPath());
      Files.deleteIfExists(base2.toPath());
      Files.deleteIfExists(file.toPath());
      removeByUri(TEMP_SUPPLEMENT_URL);
      removeByUri(TEMP_BASE_URL);
    }
  }

  /**
   * A supplement whose pinned base version is absent still loads when another version of
   * the URL is loaded.
   *
   * @throws Exception the exception
   */
  @Test
  public void testPinnedMissingVersionLoads() throws Exception {
    final File base = writeBase("1");
    final File file = writeSupplement(TEMP_BASE_URL + "|0.9.0");
    try {
      CodeSystemLoaderUtil.loadCodeSystem(searchService, base, false, CodeSystem.class,
          new DefaultProgressListener());
      final CodeSystem loaded = CodeSystemLoaderUtil.loadCodeSystem(searchService, file, false,
          CodeSystem.class, new DefaultProgressListener());
      assertEquals(TEMP_SUPPLEMENT_URL, loaded.getUrl());
    } finally {
      Files.deleteIfExists(base.toPath());
      Files.deleteIfExists(file.toPath());
      removeByUri(TEMP_SUPPLEMENT_URL);
      removeByUri(TEMP_BASE_URL);
    }
  }

  /**
   * Writes a copy of the fixture as a different supplement targeting the given canonical.
   *
   * @param supplements the supplements canonical (null to omit)
   * @return the file
   * @throws Exception the exception
   */
  private File writeSupplement(final String supplements) throws Exception {
    final ObjectNode root = (ObjectNode) ThreadLocalMapper.get()
        .readTree(new ClassPathResource(SUPPLEMENT_FILE).getFile());
    root.put("url", TEMP_SUPPLEMENT_URL);
    root.put("title", "SUPPLEMENT-NEGATIVE");
    if (supplements == null) {
      root.remove("supplements");
    } else {
      root.put("supplements", supplements);
    }
    final File file = File.createTempFile("CodeSystem-supplement-negative", ".json");
    Files.writeString(file.toPath(), ThreadLocalMapper.get().writeValueAsString(root),
        StandardCharsets.UTF_8);
    return file;
  }

  /**
   * Writes a minimal base code system at the given version.
   *
   * @param version the version
   * @return the file
   * @throws Exception the exception
   */
  private File writeBase(final String version) throws Exception {
    final CodeSystem codeSystem = new CodeSystem();
    codeSystem.setUrl(TEMP_BASE_URL);
    codeSystem.setVersion(version);
    codeSystem.setName("SupplementBase");
    codeSystem.setTitle("SUPPLEMENT-BASE");
    codeSystem.setStatus(PublicationStatus.ACTIVE);
    codeSystem.setPublisher("SANDBOX");
    codeSystem.setContent(CodeSystemContentMode.COMPLETE);
    codeSystem.addConcept().setCode("A").setDisplay("A");
    final String json = PARSER.encodeResourceToString(codeSystem);
    final File file = File.createTempFile("CodeSystem-supplement-base", ".json");
    Files.writeString(file.toPath(), json, StandardCharsets.UTF_8);
    return file;
  }

  /**
   * Removes all terminologies with the given url.
   *
   * @param uri the uri
   * @throws Exception the exception
   */
  private void removeByUri(final String uri) throws Exception {
    final SearchParameters params = new SearchParameters();
    params.setQuery("uri:" + StringUtility.escapeQuery(uri));
    for (final Terminology terminology : searchService.find(params, Terminology.class)
        .getItems()) {
      TerminologyUtility.removeTerminology(searchService, terminology.getId());
    }
  }
}
