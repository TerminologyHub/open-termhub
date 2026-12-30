/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.handler.test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.wci.termhub.handler.BrowserQueryBuilder;

/**
 * Tests for BrowserQueryBuilder composition and escaping.
 */
public class BrowserQueryBuilderUnitTest {

  /** The query builder. */
  private BrowserQueryBuilder queryBuilder;

  /**
   * Sets the up.
   */
  @BeforeEach
  public void setUp() {
    queryBuilder = new BrowserQueryBuilder();
  }

  /**
   * Test build query includes stem and norm.
   */
  @Test
  public void testBuildQueryIncludesStemAndNorm() {
    final String q = queryBuilder.buildQuery("heart-attack (acute), stage-3");
    // Should contain a phrase boosted stemName clause and AND-composed words
    assertTrue(q.contains("terms.stemName:\""));
    assertTrue(q.contains("normName:("));
    // Ensure wildcard expansion occurs in normName clause
    assertTrue(q.contains("*"));
  }

  /**
   * Test is code detection.
   */
  @Test
  public void testIsCodeDetection() {
    // v2-0368-UN / software-system-type-codes-evaluation are intentionally not codes
    // (BrowserQueryBuilder.isCode N/A comments — not individual terminologies here).
    for (final String s : Arrays.asList("43189234", "C48123", "XE8CT", "PA007", "I51.2", "A01.5XXA",
        "10234-1", "HGNC:12345", "68:20.08.08", "28:32")) {
      assertTrue(queryBuilder.isCode(s), "isCode should return true for " + s);
    }
    assertFalse(queryBuilder.isCode("v2-0368-UN"),
        "isCode should return false for multi-hyphen HL7 code systems");
  }

  /**
   * Test codes are searched as code and identifier clauses, with query syntax characters escaped
   * (e.g. the colon in AHFS and HGNC codes, which would otherwise be parsed as a field separator).
   */
  @Test
  public void testCodeClausesEscaped() {
    assertTrue(queryBuilder.buildQuery("C48123")
        .startsWith("(code:C48123^100 OR identifiers.id:C48123^100 OR "));
    assertTrue(queryBuilder.buildQuery("28:32")
        .startsWith("(code:28\\:32^100 OR identifiers.id:28\\:32^100 OR "));
    assertTrue(queryBuilder.buildQuery("68:20.08.08")
        .startsWith("(code:68\\:20.08.08^100 OR identifiers.id:68\\:20.08.08^100 OR "));
    assertTrue(queryBuilder.buildQuery("HGNC:12345")
        .startsWith("(code:HGNC\\:12345^100 OR identifiers.id:HGNC\\:12345^100 OR "));
    // The hyphen is escaped, which matches the same term as unescaped
    assertTrue(queryBuilder.buildQuery("10234-1")
        .startsWith("(code:10234\\-1^100 OR identifiers.id:10234\\-1^100 OR "));
  }

  /**
   * Test a trailing * on a code stays a wildcard (prefix search) rather than being escaped.
   */
  @Test
  public void testCodeWildcardNotEscaped() {
    final String upper = queryBuilder.buildQuery("A01*");
    assertTrue(upper.startsWith("(code:A01*^100 OR identifiers.id:A01*^100 OR "), upper);
    assertFalse(upper.contains("\\*"), upper);

    final String lower = queryBuilder.buildQuery("a01*");
    assertTrue(lower.startsWith("((code:A01*^100 OR code:a01*^100) OR "), lower);
    assertFalse(lower.contains("\\*"), lower);
  }
}
