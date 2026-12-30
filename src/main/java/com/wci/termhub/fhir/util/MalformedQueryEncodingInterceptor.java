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

import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;

/**
 * Maps a malformed FHIR query-string percent-escape to HTTP 400.
 */
public class MalformedQueryEncodingInterceptor {

  /**
   * Converts a HAPI {@code URLDecoder} failure into {@link InvalidRequestException}.
   *
   * @param throwable the throwable
   * @return a 400 response exception, or null to leave other failures unchanged
   */
  @Hook(Pointcut.SERVER_PRE_PROCESS_OUTGOING_EXCEPTION)
  public BaseServerResponseException preprocessOutgoingException(final Throwable throwable) {
    if (MalformedQueryEncoding.isMalformedQueryEncoding(throwable)) {
      return new InvalidRequestException(MalformedQueryEncoding.CLIENT_MESSAGE, throwable);
    }
    return null;
  }
}
