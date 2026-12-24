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
import static org.junit.jupiter.api.Assertions.assertNotSame;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.wci.termhub.lucene.LuceneDataAccess;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;

/**
 * Unit test for the LuceneDataAccess reader cache.
 */
public class LuceneReaderCacheUnitTest extends AbstractTerminologyTest {

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /** The lucene data access. */
  @Autowired
  private LuceneDataAccess luceneDataAccess;

  /**
   * Test that a cleared reader is closed and the next search opens a new one.
   *
   * @throws Exception the exception
   */
  @Test
  public void testClearedReaderIsClosed() throws Exception {
    final SearchParameters params = new SearchParameters(1000, 0);
    assertEquals(6, searchService.findAll(params, Terminology.class).getItems().size());
    final IndexReader before = luceneDataAccess.getIndexReader(Terminology.class);

    LuceneDataAccess.clearReaderForClass(Terminology.class);
    assertEquals(0, before.getRefCount());

    assertEquals(6, searchService.findAll(params, Terminology.class).getItems().size());
    assertNotSame(before, luceneDataAccess.getIndexReader(Terminology.class));
  }

  /**
   * Test that a reader held by an in-flight search survives a clear until released.
   *
   * @throws Exception the exception
   */
  @Test
  public void testHeldReaderSurvivesClear() throws Exception {
    final IndexReader reader = luceneDataAccess.getIndexReader(Terminology.class);
    reader.incRef();

    LuceneDataAccess.clearReaders();
    assertEquals(1, reader.getRefCount());
    assertEquals(6, new IndexSearcher(reader).count(new MatchAllDocsQuery()));

    reader.decRef();
    assertEquals(0, reader.getRefCount());
  }
}
