/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.fhir.rest.r5;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.hl7.fhir.r5.model.Parameters;
import org.hl7.fhir.r5.model.Resource;
import org.springframework.stereotype.Component;

import com.wci.termhub.fhir.util.TxResourceLoader;

import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;

/**
 * Loads R5 terminology resources supplied through the {@code tx-resource} operation parameter.
 */
@Component
public class TxResourceInterceptorR5 {

  /** The terminology resource loader. */
  private final TxResourceLoader txResourceLoader;

  /**
   * Instantiates the interceptor.
   *
   * @param txResourceLoader the terminology resource loader
   */
  public TxResourceInterceptorR5(final TxResourceLoader txResourceLoader) {
    this.txResourceLoader = txResourceLoader;
  }

  /**
   * Loads terminology resources before a terminology operation is handled.
   *
   * @param requestDetails the request details
   * @throws Exception if loading fails
   */
  @Hook(Pointcut.SERVER_INCOMING_REQUEST_PRE_HANDLED)
  public void loadTxResources(final ServletRequestDetails requestDetails) throws Exception {
    if (!isTerminologyPost(requestDetails)) {
      return;
    }

    final byte[] contents = requestDetails.loadRequestContents();
    if (contents == null || contents.length == 0) {
      return;
    }

    final Parameters parameters = requestDetails.getFhirContext().newJsonParser()
        .parseResource(Parameters.class, new String(contents, StandardCharsets.UTF_8));
    final List<Resource> resources = new ArrayList<>();
    for (final Parameters.ParametersParameterComponent parameter : parameters.getParameter()) {
      if ("tx-resource".equals(parameter.getName()) && parameter.hasResource()) {
        resources.add(parameter.getResource());
      }
    }
    txResourceLoader.loadR5(resources);
  }

  /**
   * Indicates whether the request is a supported terminology operation POST.
   *
   * @param requestDetails the request details
   * @return true if the request is supported
   */
  private boolean isTerminologyPost(final ServletRequestDetails requestDetails) {
    if (requestDetails.getServletRequest() == null
        || !"POST".equalsIgnoreCase(requestDetails.getServletRequest().getMethod())) {
      return false;
    }
    final String uri =
        requestDetails.getServletRequest().getRequestURI().toLowerCase(Locale.ROOT);
    return uri.contains("expand") || uri.contains("validate-code") || uri.contains("lookup")
        || uri.contains("subsumes") || uri.contains("translate");
  }
}
