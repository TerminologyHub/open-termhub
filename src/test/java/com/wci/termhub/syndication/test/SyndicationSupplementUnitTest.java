/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.syndication.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.SyndicatedContent;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.syndication.SyndicationFeed;
import com.wci.termhub.syndication.SyndicationManager;
import com.wci.termhub.syndication.SyndicationResults;

/**
 * Tests that a supplement listed before its base in the feed is loaded after it, once.
 */
@Import(SyndicationLoadReloadUnitTest.MockConfig.class)
public class SyndicationSupplementUnitTest extends AbrstractSyndicationTest {

  /** The syndication manager. */
  @Autowired
  private SyndicationManager syndicationManager;

  /** The mock client. */
  @Autowired
  private MockSyndicationClient mockClient;

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /**
   * Test supplement before base in feed.
   *
   * @throws Exception the exception
   */
  @Test
  public void testSupplementBeforeBaseInFeed() throws Exception {
    final SyndicationFeed feed = new SyndicationFeed();
    feed.setEntries(new ArrayList<>());
    feed.getEntries()
        .add(SyndicationTestDataHelper.createCodeSystemEntry("urn:uuid:icd10cm-supp-2026",
            "ICD10CM-SUPP 2026", "SANDBOX", "2026", "ICD10CM-SUPP",
            "CodeSystem-icd10cm-supplement-sandbox-r5.json"));
    feed.getEntries().add(SyndicationTestDataHelper.createCodeSystemEntry("urn:uuid:icd10cm-2026",
        "ICD10CM 2026", "SANDBOX", "2026", "ICD10CM", "CodeSystem-icd10cm-sandbox-2026-r5.json"));

    mockClient.setNextFeed(feed);
    final SyndicationResults first = syndicationManager.performSyndicationCheck();
    assertEquals(0, first.getTotalErrors(), "Errors: " + first.getErrorMessages());
    assertEquals(2, first.getCodeSystemLoaded());
    assertEquals(1, countTerminologies("ICD10CM"));
    assertEquals(1, countTerminologies("ICD10CM-SUPP"));
    assertTrue(isTracked("ICD10CM-SUPP"));

    // Re-syndicating the same feed loads nothing and creates no duplicates
    mockClient.setNextFeed(feed);
    final SyndicationResults second = syndicationManager.performSyndicationCheck();
    assertEquals(0, second.getTotalLoaded());
    assertEquals(1, countTerminologies("ICD10CM-SUPP"));
  }

  /**
   * Count terminologies with an abbreviation.
   *
   * @param abbreviation the abbreviation
   * @return the count
   * @throws Exception the exception
   */
  private long countTerminologies(final String abbreviation) throws Exception {
    final SearchParameters params = new SearchParameters();
    params.setQuery(String.format("abbreviation:\"%s\" AND publisher:\"SANDBOX\"", abbreviation));
    return searchService.find(params, Terminology.class).getItems().stream()
        .filter(t -> abbreviation.equals(t.getAbbreviation())).count();
  }

  /**
   * Whether syndicated content is tracked for an identifier.
   *
   * @param identifier the content item identifier
   * @return true if tracked
   * @throws Exception the exception
   */
  private boolean isTracked(final String identifier) throws Exception {
    final SearchParameters params = new SearchParameters();
    params.setQuery(String.format("contentItemIdentifier:\"%s\" AND contentItemVersion:\"2026\"",
        identifier));
    final ResultList<SyndicatedContent> results =
        searchService.find(params, SyndicatedContent.class);
    return results.getTotal() > 0;
  }
}
