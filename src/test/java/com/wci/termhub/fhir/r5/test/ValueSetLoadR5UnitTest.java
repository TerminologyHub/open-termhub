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

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Subset;
import com.wci.termhub.service.EntityRepositoryService;

/**
 * Test class for loaded FHIR R5 ValueSet / subset fixtures.
 */
public class ValueSetLoadR5UnitTest extends AbstractFhirR5ServerTest {

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /**
   * Shared SNOMED URI with include.version resolves to SNOMEDCT_US, not SNOMEDCT.
   *
   * @throws Exception the exception
   */
  @Test
  public void testLoadedSubsetResolvesSharedUriTerminology() throws Exception {
    final SearchParameters params =
        new SearchParameters("abbreviation:SNOMEDCT_US-723264001", null, 10, null, null);
    final ResultList<Subset> results = searchService.find(params, Subset.class);
    assertThat(results.getItems()).isNotEmpty();
    final Subset subset = results.getItems().get(0);
    assertThat(subset.getFromTerminology()).isEqualTo("SNOMEDCT_US");
    assertThat(subset.getFromVersion()).isEqualTo("20260901");
  }

}
