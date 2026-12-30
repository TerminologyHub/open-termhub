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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.wci.termhub.fhir.util.MalformedQueryEncoding;
import com.wci.termhub.fhir.util.MalformedQueryEncodingInterceptor;

import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.util.UrlUtil;

/**
 * Unit tests for {@link MalformedQueryEncoding} and {@link MalformedQueryEncodingInterceptor}.
 */
public class MalformedQueryEncodingUnitTest {

  /**
   * Detects an illegal hex escape from HAPI query unescaping.
   */
  @Test
  public void testIllegalHexFromUrlUtil() {
    final IllegalArgumentException thrown = unescapeFailure("MON%_BLD");
    assertTrue(MalformedQueryEncoding.isMalformedQueryEncoding(thrown));
  }

  /**
   * Detects an incomplete trailing percent-escape from HAPI query unescaping.
   */
  @Test
  public void testTrailingPercentFromUrlUtil() {
    final IllegalArgumentException thrown = unescapeFailure("MON%");
    assertTrue(MalformedQueryEncoding.isMalformedQueryEncoding(thrown));
  }

  /**
   * A correctly encoded percent is valid form encoding.
   */
  @Test
  public void testEncodedPercentIsValid() {
    assertEquals("MON%_BLD", UrlUtil.unescape("MON%25_BLD"));
  }

  /**
   * Unrelated illegal-argument failures stay server errors.
   */
  @Test
  public void testUnrelatedIllegalArgumentIsNotMalformedEncoding() {
    assertFalse(MalformedQueryEncoding.isMalformedQueryEncoding(
        new IllegalArgumentException("id cannot be null")));
  }

  /**
   * A URLDecoder message without a UrlUtil frame is not treated as a HAPI query parse failure.
   */
  @Test
  public void testUrlDecoderMessageWithoutUrlUtilFrame() {
    assertFalse(MalformedQueryEncoding.isMalformedQueryEncoding(
        new IllegalArgumentException("URLDecoder: Illegal hex characters in escape (%) pattern")));
  }

  /**
   * Null throwable is not a malformed query.
   */
  @Test
  public void testNullThrowable() {
    assertFalse(MalformedQueryEncoding.isMalformedQueryEncoding(null));
  }

  /**
   * The interceptor maps a HAPI decode failure to HTTP 400.
   */
  @Test
  public void testInterceptorMapsDecodeFailureToBadRequest() {
    final MalformedQueryEncodingInterceptor interceptor = new MalformedQueryEncodingInterceptor();
    final IllegalArgumentException thrown = unescapeFailure("MON%_BLD");
    final BaseServerResponseException mapped = interceptor.preprocessOutgoingException(thrown);
    assertInstanceOf(InvalidRequestException.class, mapped);
    assertEquals(400, mapped.getStatusCode());
    assertEquals(MalformedQueryEncoding.CLIENT_MESSAGE, mapped.getMessage());
  }

  /**
   * The interceptor leaves unrelated failures for HAPI's default handler.
   */
  @Test
  public void testInterceptorIgnoresUnrelatedFailure() {
    final MalformedQueryEncodingInterceptor interceptor = new MalformedQueryEncodingInterceptor();
    assertNull(interceptor.preprocessOutgoingException(new IllegalArgumentException("boom")));
  }

  /**
   * Runs HAPI unescape and returns the thrown illegal-argument failure.
   *
   * @param value the query value
   * @return the thrown exception
   */
  private static IllegalArgumentException unescapeFailure(final String value) {
    try {
      UrlUtil.unescape(value);
    } catch (final IllegalArgumentException e) {
      return e;
    }
    throw new AssertionError("Expected URLDecoder failure for " + value);
  }
}
