/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.fhir.util;

/**
 * Detects HAPI query-string decoding failures caused by a malformed percent-escape.
 */
public final class MalformedQueryEncoding {

  /** Client-facing diagnostics for a query string that is not valid form encoding. */
  public static final String CLIENT_MESSAGE =
      "Query string is not valid application/x-www-form-urlencoded encoding; "
          + "percent-encode a literal '%' as '%25'.";

  /** HAPI class that URL-decodes FHIR query parameter names and values. */
  private static final String URL_UTIL = "ca.uhn.fhir.util.UrlUtil";

  /**
   * Instantiates a new {@link MalformedQueryEncoding}.
   */
  private MalformedQueryEncoding() {
    // n/a
  }

  /**
   * Returns true when {@code throwable} is a {@code URLDecoder} failure raised while HAPI
   * unescapes a query string.
   *
   * @param throwable the throwable
   * @return true when the query string is malformed percent-encoding
   */
  public static boolean isMalformedQueryEncoding(final Throwable throwable) {
    if (!(throwable instanceof IllegalArgumentException)) {
      return false;
    }
    final String message = throwable.getMessage();
    if (message == null || !message.startsWith("URLDecoder:")) {
      return false;
    }
    for (final StackTraceElement element : throwable.getStackTrace()) {
      if (URL_UTIL.equals(element.getClassName())) {
        return true;
      }
    }
    return false;
  }
}
