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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.hl7.fhir.r5.model.ConceptMap;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.model.Mapping;
import com.wci.termhub.model.Mapset;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.ConceptMapLoaderUtil;

/**
 * Test class for loading FHIR R5 ConceptMap files.
 */
public class ConceptMapLoadR5UnitTest extends AbstractFhirR5ServerTest {

  /** The logger. */
  private static final Logger LOGGER = LoggerFactory.getLogger(ConceptMapLoadR5UnitTest.class);

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /** List of FHIR ConceptMap files to load. */
  private static final List<String> CONCEPT_MAP_FILES =
      List.of("ConceptMap-snomedct_us-icd10cm-sandbox-20260901-r5.json");

  /**
   * Test reload of concept map.
   *
   * @throws Exception the exception
   */
  @Test
  public void testReloadConceptMap() throws Exception {
    // Should throw an exception if the code system is already loaded
    for (final String conceptMapFile : CONCEPT_MAP_FILES) {
      try {
        final Resource resource = new ClassPathResource("data/" + conceptMapFile,
            CodeSystemLoadR5UnitTest.class.getClassLoader());

        assertThrows(Exception.class, () -> {
          LOGGER.info("Attempt reload of concept map from classpath resource: data/{}",
              conceptMapFile);
          ConceptMapLoaderUtil.loadConceptMap(searchService, resource.getFile(), ConceptMap.class,
              new DefaultProgressListener());
        });

      } catch (final Exception e) {
        LOGGER.error("Error reloading code system file: {}", conceptMapFile, e);
        throw e;
      }
    }
  }

  /**
   * Loaded sandbox ConceptMap mappings expose group, rule, and priority fields.
   *
   * @throws Exception the exception
   */
  @Test
  public void testLoadedMappingsHaveGroupRulePriority() throws Exception {
    final SearchParameters params =
        new SearchParameters("from.code:40733004", null, 50, null, null);
    final ResultList<Mapping> results = searchService.find(params, Mapping.class);
    assertThat(results.getItems()).isNotEmpty();
    for (final Mapping mapping : results.getItems()) {
      assertThat(mapping.getMapset().getAbbreviation()).isEqualTo("SNOMEDCT_US-ICD10CM");
      assertThat(mapping.getGroup()).isNotBlank();
      assertThat(mapping.getRule()).isNotBlank();
      assertThat(mapping.getPriority()).isNotBlank();
    }
    // Fixture: 40733004 → B99.9 has group 1, priority 2, rule OTHERWISE TRUE
    final Mapping b999 = results.getItems().stream()
        .filter(m -> "B99.9".equals(m.getTo().getCode())).findFirst().orElseThrow();
    assertThat(b999.getGroup()).isEqualTo("1");
    assertThat(b999.getPriority()).isEqualTo("2");
    assertThat(b999.getRule()).isEqualTo("OTHERWISE TRUE");
  }

  /**
   * No-target sandbox mappings use toName "No target" instead of "Unable to determine name".
   *
   * @throws Exception the exception
   */
  @Test
  public void testNoTargetMappingsHaveNoTargetName() throws Exception {
    // Fixture: 609623002 is noMap with a target that has no code
    final SearchParameters params =
        new SearchParameters("from.code:609623002", null, 50, null, null);
    final ResultList<Mapping> results = searchService.find(params, Mapping.class);
    assertThat(results.getItems()).isNotEmpty();
    for (final Mapping mapping : results.getItems()) {
      assertThat(mapping.getMapset().getAbbreviation()).isEqualTo("SNOMEDCT_US-ICD10CM");
      assertThat(mapping.getTo().getCode()).isNull();
      assertThat(mapping.getTo().getName()).isEqualTo("No target");
    }
  }

  /**
   * Happy path: US module Canonical version wins over title prefix SNOMEDCT.
   *
   * @throws Exception the exception
   */
  @Test
  public void testSharedUriVersionHintResolvesSnomedCtUs() throws Exception {
    final Resource resource = new ClassPathResource(
        "data/ConceptMap-snomedct_us-icd10cm-version-hint-r5.json",
        ConceptMapLoadR5UnitTest.class.getClassLoader());
    ConceptMapLoaderUtil.loadConceptMap(searchService, resource.getFile(), ConceptMap.class,
        new DefaultProgressListener());

    final ResultList<Mapset> mapsets = searchService.find(
        new SearchParameters("version:shared-uri-verhint-r5", null, 10, null, null), Mapset.class);
    assertThat(mapsets.getItems()).isNotEmpty();
    final Mapset mapset = mapsets.getItems().get(0);
    assertThat(mapset.getFromTerminology()).isEqualTo("SNOMEDCT_US");
    assertThat(mapset.getAbbreviation()).isEqualTo("SNOMEDCT-ICD10CM-VER");

    final ResultList<Mapping> mappings = searchService.find(
        new SearchParameters("mapset.version:shared-uri-verhint-r5", null, 10, null, null),
        Mapping.class);
    assertThat(mappings.getItems()).isNotEmpty();
    assertThat(mappings.getItems().get(0).getFrom().getTerminology()).isEqualTo("SNOMEDCT_US");
  }

  /**
   * No version hint: title abbreviation SNOMEDCT_US wins over releaseDate among URI twins.
   *
   * @throws Exception the exception
   */
  @Test
  public void testSharedUriNoVersionHintUsesTitleAbbreviation() throws Exception {
    final Resource resource = new ClassPathResource(
        "data/ConceptMap-snomedct_us-icd10cm-no-version-hint-r5.json",
        ConceptMapLoadR5UnitTest.class.getClassLoader());
    ConceptMapLoaderUtil.loadConceptMap(searchService, resource.getFile(), ConceptMap.class,
        new DefaultProgressListener());

    final ResultList<Mapset> mapsets = searchService.find(
        new SearchParameters("version:shared-uri-novhint-r5", null, 10, null, null), Mapset.class);
    assertThat(mapsets.getItems()).isNotEmpty();
    assertThat(mapsets.getItems().get(0).getFromTerminology()).isEqualTo("SNOMEDCT_US");
    assertThat(mapsets.getItems().get(0).getAbbreviation()).isEqualTo("SNOMEDCT_US-ICD10CM-NOV");

    final ResultList<Mapping> mappings = searchService.find(
        new SearchParameters("mapset.version:shared-uri-novhint-r5", null, 10, null, null),
        Mapping.class);
    assertThat(mappings.getItems()).isNotEmpty();
    assertThat(mappings.getItems().get(0).getFrom().getTerminology()).isEqualTo("SNOMEDCT_US");
  }

}
