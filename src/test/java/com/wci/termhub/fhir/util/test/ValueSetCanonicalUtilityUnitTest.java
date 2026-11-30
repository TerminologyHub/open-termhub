/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.fhir.util.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.wci.termhub.fhir.util.ValueSetCanonicalUtility;

/**
 * Unit tests for {@link ValueSetCanonicalUtility}.
 */
public class ValueSetCanonicalUtilityUnitTest {

  /**
   * Canonical join and strip.
   */
  @Test
  public void testCanonicalAndStrip() {
    assertEquals("http://example.org/cs|1.0",
        ValueSetCanonicalUtility.canonical("http://example.org/cs", "1.0"));
    assertEquals("http://example.org/cs",
        ValueSetCanonicalUtility.canonical("http://example.org/cs", null));
    assertEquals("http://example.org/cs",
        ValueSetCanonicalUtility.stripCanonicalVersion("http://example.org/cs|1.0"));
    assertEquals("1.0", ValueSetCanonicalUtility.canonicalVersionPart("http://example.org/cs|1.0"));
    assertNull(ValueSetCanonicalUtility.canonicalVersionPart("http://example.org/cs"));
  }

  /**
   * Version constraint matching including wildcards.
   */
  @Test
  public void testVersionMatches() {
    assertTrue(ValueSetCanonicalUtility.versionMatches(null, "1.0"));
    assertTrue(ValueSetCanonicalUtility.versionMatches("1.0", "1.0"));
    assertFalse(ValueSetCanonicalUtility.versionMatches("1.0", "2.0"));
    assertTrue(ValueSetCanonicalUtility.versionMatches("1.x.x", "1.2.3"));
    assertFalse(ValueSetCanonicalUtility.versionMatches("1.x.x", "2.0.0"));
  }

  /**
   * Base URL strips fhir_vs expression suffixes.
   */
  @Test
  public void testGetBaseUrl() {
    assertEquals("http://snomed.info/sct?fhir_vs",
        ValueSetCanonicalUtility.getBaseUrl("http://snomed.info/sct?fhir_vs=ecl/<<123"));
    assertEquals("http://example.org/ValueSet/x",
        ValueSetCanonicalUtility.getBaseUrl("http://example.org/ValueSet/x|1.0"));
  }
}
