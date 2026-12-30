/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.fhir.rest.r4;

import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.support.WebApplicationContextUtils;

import com.wci.termhub.fhir.r4.CodeSystemProviderR4;
import com.wci.termhub.fhir.r4.ConceptMapProviderR4;
import com.wci.termhub.fhir.r4.FHIRMetadataProviderR4;
import com.wci.termhub.fhir.r4.FHIRTerminologyCapabilitiesR4;
import com.wci.termhub.fhir.r4.QuestionnaireProviderR4;
import com.wci.termhub.fhir.r4.SystemTransactionProviderR4;
import com.wci.termhub.fhir.r4.ValueSetProviderR4;
import com.wci.termhub.fhir.util.MalformedQueryEncodingInterceptor;
import com.wci.termhub.fhir.util.UnknownQueryParameter;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.LenientErrorHandler;
import ca.uhn.fhir.rest.api.EncodingEnum;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.RestfulServer;
import ca.uhn.fhir.rest.server.interceptor.ResponseHighlighterInterceptor;
import ca.uhn.fhir.rest.server.method.BaseMethodBinding;
import ca.uhn.fhir.rest.server.method.IMethodBinding;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The Hapi servlet itself.
 */
public class HapiR4RestfulServlet extends RestfulServer {

  /** The logger. */
  private static Logger logger = LoggerFactory.getLogger(HapiR4RestfulServlet.class);

  /**
   * The initialize method is automatically called when the servlet is starting up, so it can be
   * used to configure the servlet to define resource providers, or set up configuration,
   * interceptors, etc.
   *
   * @throws ServletException the servlet exception
   */
  @Override
  protected void initialize() throws ServletException {

    setDefaultResponseEncoding(EncodingEnum.JSON);
    setDefaultPrettyPrint(false);

    final FhirContext fhirContext = FhirContext.forR4();
    fhirContext.setParserErrorHandler(new LenientErrorHandler());
    setFhirContext(fhirContext);

    setServerAddressStrategy(new ca.uhn.fhir.rest.server.IncomingRequestAddressStrategy());

    /*
     * The servlet defines any number of resource providers, and configures itself to use them by
     * calling setResourceProviders()
     */
    final WebApplicationContext applicationContext =
        WebApplicationContextUtils.getWebApplicationContext(this.getServletContext());

    if (applicationContext == null) {
      throw new RuntimeException("Unexpected null application exception");
    }
    setResourceProviders(applicationContext.getBean(CodeSystemProviderR4.class),
        applicationContext.getBean(ValueSetProviderR4.class),
        applicationContext.getBean(ConceptMapProviderR4.class),
        applicationContext.getBean(QuestionnaireProviderR4.class));

    final FHIRTerminologyCapabilitiesR4 terminologyCapabilitiesR4 =
        applicationContext.getBean(FHIRTerminologyCapabilitiesR4.class);
    final FHIRMetadataProviderR4 metadataProvider = new FHIRMetadataProviderR4(this);
    metadataProvider.setTerminologyCapabilitiesR4(terminologyCapabilitiesR4);
    setServerConformanceProvider(metadataProvider);

    // Register interceptors
    registerInterceptor(new TermhubOpenApiInterceptorR4());
    registerInterceptor(new MalformedQueryEncodingInterceptor());
    registerInterceptor(applicationContext.getBean(TxResourceInterceptorR4.class));

    final ResponseHighlighterInterceptor responseHighlighterInterceptor =
        new TermhubResponseHighlighterInterceptorR4();
    responseHighlighterInterceptor.setShowRequestHeaders(false);
    responseHighlighterInterceptor.setShowResponseHeaders(true);
    registerInterceptor(responseHighlighterInterceptor);

    // Register system-level transaction provider
    registerProvider(applicationContext.getBean(SystemTransactionProviderR4.class));

    logger.info("FHIR Resource providers and interceptors registered");
  }

  /**
   * Rejects query parameters that the matched method does not declare.
   *
   * @param requestDetails the request details
   * @param requestPath the request path
   * @return the method binding
   */
  @Override
  public IMethodBinding determineResourceMethod(final RequestDetails requestDetails,
    final String requestPath) {
    final IMethodBinding binding = super.determineResourceMethod(requestDetails, requestPath);
    if (binding instanceof BaseMethodBinding) {
      final String unknown =
          UnknownQueryParameter.firstUnknown(requestDetails, (BaseMethodBinding) binding);
    if (unknown != null) {
      throw FhirUtilityR4.exception("Input parameter '" + unknown + "' is not supported",
          IssueType.NOTSUPPORTED, HttpServletResponse.SC_BAD_REQUEST);
      }
    }
    return binding;
  }
}
