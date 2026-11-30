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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.wci.termhub.fhir.util.UnknownQueryParameter;

import ca.uhn.fhir.rest.annotation.Metadata;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.method.BaseMethodBinding;

/**
 * Unit tests for {@link UnknownQueryParameter}.
 */
public class UnknownQueryParameterUnitTest {

  /**
   * Allows transport parameters including nocache.
   *
   * @throws Exception the exception
   */
  @Test
  public void testAllowsNocacheAndFormat() throws Exception {
    final Method method = Stub.class.getDeclaredMethod("metadata");
    final BaseMethodBinding binding = mock(BaseMethodBinding.class);
    when(binding.getMethod()).thenReturn(method);
    when(binding.getParameters()).thenReturn(List.of());

    final RequestDetails details = mock(RequestDetails.class);
    when(details.getParameters()).thenReturn(Map.of("_format", new String[] {
        "json"
    }, "_pretty", new String[] {
        "true"
    }, "nocache", new String[] {
        "1"
    }, "mode", new String[] {
        "terminology"
    }));

    assertNull(UnknownQueryParameter.firstUnknown(details, binding));
  }

  /**
   * Rejects undeclared parameters.
   *
   * @throws Exception the exception
   */
  @Test
  public void testRejectsUnknown() throws Exception {
    final Method method = Stub.class.getDeclaredMethod("metadata");
    final BaseMethodBinding binding = mock(BaseMethodBinding.class);
    when(binding.getMethod()).thenReturn(method);
    when(binding.getParameters()).thenReturn(List.of());

    final RequestDetails details = mock(RequestDetails.class);
    when(details.getParameters()).thenReturn(Map.of("bogus", new String[] {
        "x"
    }));

    assertEquals("bogus", UnknownQueryParameter.firstUnknown(details, binding));
  }

  /**
   * Stub metadata method.
   */
  private static final class Stub {
    /**
     * Metadata.
     */
    @Metadata
    public void metadata() {
      // n/a
    }
  }
}
