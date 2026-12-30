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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Subset;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.TerminologyUtility;
import com.wci.termhub.util.ValueSetLoaderUtil;

/**
 * Test class for loaded FHIR R4 ValueSet / subset fixtures.
 */
public class ValueSetLoadR4UnitTest extends AbstractFhirR4ServerTest {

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

  /**
   * Title with spaces is kept as fhirTitle while the abbreviation is computed, and a second
   * ValueSet whose title computes to the same abbreviation gets _2.
   *
   * @throws Exception the exception
   */
  @Test
  public void testComputedAbbreviationClashAndFhirTitle() throws Exception {
    final List<String> loadedIds = new ArrayList<>();
    try {
      final ValueSet first = ValueSetLoaderUtil.loadValueSet(searchService,
          writeValueSet("op1866-vs-1", "http://example.org/op1866/vs-1", "Clash Test Value Set"),
          ValueSet.class, new DefaultProgressListener());
      loadedIds.add(first.getIdElement().getIdPart());
      final ValueSet second = ValueSetLoaderUtil.loadValueSet(searchService,
          writeValueSet("op1866-vs-2", "http://example.org/op1866/vs-2", "clash test value set"),
          ValueSet.class, new DefaultProgressListener());
      loadedIds.add(second.getIdElement().getIdPart());

      assertThat(first.getTitle()).isEqualTo("Clash Test Value Set");
      final Subset s1 = searchService.get(first.getIdElement().getIdPart(), Subset.class);
      final Subset s2 = searchService.get(second.getIdElement().getIdPart(), Subset.class);
      assertThat(s1.getAbbreviation()).isEqualTo("CLASH_TEST_VALUE_SET");
      assertThat(s1.getAttributes().get("fhirTitle")).isEqualTo("Clash Test Value Set");
      assertThat(s2.getAbbreviation()).isEqualTo("CLASH_TEST_VALUE_SET_2");
      assertThat(s2.getAttributes().get("fhirTitle")).isEqualTo("clash test value set");
    } finally {
      for (final String id : loadedIds) {
        TerminologyUtility.removeSubset(searchService, id);
      }
    }
  }

  /**
   * Write value set.
   *
   * @param id the id
   * @param url the url
   * @param title the title
   * @return the file
   * @throws Exception the exception
   */
  private static File writeValueSet(final String id, final String url, final String title)
    throws Exception {
    final File file = File.createTempFile(id, ".json");
    file.deleteOnExit();
    Files.writeString(file.toPath(),
        "{\"resourceType\":\"ValueSet\",\"id\":\"" + id + "\",\"url\":\"" + url
            + "\",\"version\":\"1\",\"name\":\"" + id + "\",\"title\":\"" + title
            + "\",\"status\":\"active\",\"publisher\":\"OP-1866 test\"}",
        StandardCharsets.UTF_8);
    return file;
  }

}
