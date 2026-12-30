/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.group.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.hl7.fhir.r5.model.CodeSystem;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;

import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.fhir.util.FHIRServerResponseException;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.CodeSystemLoaderUtil;
import com.wci.termhub.util.StringUtility;
import com.wci.termhub.util.TerminologyUtility;

/**
 * Test class for loading FHIR Code System files.
 */
public class CodeSystemLoadUnitTest extends AbstractTerminologyTest {

  /** The logger. */
  private static final Logger LOGGER = LoggerFactory.getLogger(CodeSystemLoadUnitTest.class);

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /**
   * Test verify data loading.
   *
   * @throws Exception the exception
   */
  @Test
  public void testVerifyDataLoading() throws Exception {
    // Verify terminologies are loaded
    final SearchParameters params = new SearchParameters();
    params.setQuery("*:*");
    params.setLimit(100);

    final ResultList<Terminology> terminologies = searchService.find(params, Terminology.class);
    LOGGER.info("Found {} terminologies", terminologies.getItems().size());

    assertFalse(terminologies.getItems().isEmpty(), "Should have found terminologies");

    // Log details of each terminology
    for (final Terminology term : terminologies.getItems()) {

      if ("SANDBOX".equals(term.getPublisher()) || "SNOMEDCT_US".equals(term.getAbbreviation())) {
        continue;
      }
      LOGGER.info("Found terminology: {} ({}), version: {}, publisher: {}", term.getName(),
          term.getAbbreviation(), term.getVersion(), term.getPublisher());

      // Verify concepts are loaded for this terminology
      final SearchParameters conceptParams = new SearchParameters();
      conceptParams.setQuery("terminology:" + term.getAbbreviation());
      conceptParams.setLimit(1);

      final ResultList<Concept> concepts = searchService.find(conceptParams, Concept.class);
      LOGGER.info("Found {} concepts for terminology {}", concepts.getTotal(),
          term.getAbbreviation());
      assertTrue(concepts.getTotal() == 0,
          "Should not have found concepts for terminology " + term.getAbbreviation());
    }
  }

  /**
   * Title with spaces is kept as fhirTitle while the abbreviation is computed.
   *
   * @throws Exception the exception
   */
  @Test
  public void testComputedAbbreviationAndFhirTitle() throws Exception {
    final File file = new ClassPathResource("data/ecosystem/codesystem-simple.json").getFile();
    final CodeSystem loaded = CodeSystemLoaderUtil.loadCodeSystem(searchService, file, false,
        CodeSystem.class, new DefaultProgressListener());
    try {
      final Terminology terminology =
          searchService.get(loaded.getIdElement().getIdPart(), Terminology.class);
      assertEquals("SIMPLE_TEST_CODE_SYSTEM", terminology.getAbbreviation());
      assertEquals("Simple Test Code System", terminology.getAttributes().get("fhirTitle"));
    } finally {
      TerminologyUtility.removeTerminology(searchService, loaded.getIdElement().getIdPart());
    }
  }

  /**
   * CodeSystems with different URLs whose titles compute to the same abbreviation get _2; the raw
   * titles are kept as fhirTitle.
   *
   * @throws Exception the exception
   */
  @Test
  public void testAbbreviationClashGetsSuffix() throws Exception {
    final List<String> loadedIds = new ArrayList<>();
    try {
      final CodeSystem first = CodeSystemLoaderUtil.loadCodeSystem(searchService,
          writeCodeSystem("op1866-clash-1", "http://example.org/op1866/clash-1", "Clash Test"),
          false, CodeSystem.class, new DefaultProgressListener());
      loadedIds.add(first.getIdElement().getIdPart());
      final CodeSystem second = CodeSystemLoaderUtil.loadCodeSystem(searchService,
          writeCodeSystem("op1866-clash-2", "http://example.org/op1866/clash-2", "clash test"),
          false, CodeSystem.class, new DefaultProgressListener());
      loadedIds.add(second.getIdElement().getIdPart());

      final Terminology t1 =
          searchService.get(first.getIdElement().getIdPart(), Terminology.class);
      final Terminology t2 =
          searchService.get(second.getIdElement().getIdPart(), Terminology.class);
      assertEquals("CLASH_TEST", t1.getAbbreviation());
      assertEquals("CLASH_TEST_2", t2.getAbbreviation());
      assertEquals("Clash Test", t1.getAttributes().get("fhirTitle"));
      assertEquals("clash test", t2.getAttributes().get("fhirTitle"));

      final FHIRServerResponseException e = assertThrows(FHIRServerResponseException.class,
          () -> CodeSystemLoaderUtil.loadCodeSystem(searchService,
              writeCodeSystem("op1866-clash-2", "http://example.org/op1866/clash-2", "clash test"),
              false, CodeSystem.class, new DefaultProgressListener()));
      assertEquals(409, e.getStatusCode());
    } finally {
      for (final String id : loadedIds) {
        TerminologyUtility.removeTerminology(searchService, id);
      }
    }
  }

  /**
   * A CodeSystem whose url+version is already being loaded is rejected as a duplicate.
   *
   * @throws Exception the exception
   */
  @Test
  public void testInProgressLoadRejected() throws Exception {
    final String url = "http://example.org/op-load/in-progress";
    final Terminology inProgress = new Terminology();
    inProgress.setId(UUID.randomUUID().toString());
    inProgress.setUri(url);
    inProgress.setVersion("1");
    inProgress.setAbbreviation("IN_PROGRESS_LOAD");
    inProgress.setPublisher("OP-1866 test");
    inProgress.setName("in-progress");
    final Map<String, String> attributes = new HashMap<>();
    attributes.put("loaded", "false");
    attributes.put("fhirVersion", "1");
    inProgress.setAttributes(attributes);
    searchService.add(Terminology.class, inProgress);
    final File file = writeCodeSystem("in-progress-load", url, "In Progress Load");
    try {
      final FHIRServerResponseException e = assertThrows(FHIRServerResponseException.class,
          () -> CodeSystemLoaderUtil.loadCodeSystem(searchService, file, false, CodeSystem.class,
              new DefaultProgressListener()));
      assertEquals(409, e.getStatusCode());
    } finally {
      Files.deleteIfExists(file.toPath());
      searchService.remove(inProgress.getId(), Terminology.class);
      final SearchParameters params = new SearchParameters();
      params.setQuery("uri:" + StringUtility.escapeQuery(url));
      params.setFilterUnloaded(false);
      params.setLimit(10);
      for (final Terminology terminology : searchService.find(params, Terminology.class)
          .getItems()) {
        TerminologyUtility.removeTerminology(searchService, terminology.getId());
      }
    }
  }

  /**
   * lookupTerminologies returns every loaded terminology, matching findAll.
   *
   * @throws Exception the exception
   */
  @Test
  public void testLookupTerminologiesReturnsAll() throws Exception {
    FhirUtility.clearCaches();
    assertEquals(searchService.findAll("*:*", null, Terminology.class).size(),
        FhirUtility.lookupTerminologies(searchService).size());
  }

  /**
   * Write code system.
   *
   * @param id the id
   * @param url the url
   * @param title the title
   * @return the file
   * @throws Exception the exception
   */
  private static File writeCodeSystem(final String id, final String url, final String title)
    throws Exception {
    final File file = File.createTempFile(id, ".json");
    file.deleteOnExit();
    Files.writeString(file.toPath(),
        "{\"resourceType\":\"CodeSystem\",\"id\":\"" + id + "\",\"url\":\"" + url
            + "\",\"version\":\"1\",\"name\":\"" + id + "\",\"title\":\"" + title
            + "\",\"status\":\"active\",\"publisher\":\"OP-1866 test\",\"content\":\"complete\","
            + "\"concept\":[{\"code\":\"A\",\"display\":\"A\"}]}",
        StandardCharsets.UTF_8);
    return file;
  }
}
