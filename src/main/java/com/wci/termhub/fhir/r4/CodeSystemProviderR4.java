/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.fhir.r4;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.io.FileUtils;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.UriType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.wci.termhub.EnablePostLoadComputations;
import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.algo.MarkLatestRunner;
import com.wci.termhub.fhir.rest.r4.FhirUtilityR4;
import com.wci.termhub.fhir.util.CodeSystemLookupCache;
import com.wci.termhub.fhir.util.CodeSystemMetadataLookupUtility;
import com.wci.termhub.fhir.util.CodeSystemSupplementSupport;
import com.wci.termhub.fhir.util.FHIRServerResponseException;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.fhir.util.LoincConstants;
import com.wci.termhub.fhir.util.LoincValueSetHelper;
import com.wci.termhub.lucene.eventing.Write;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ConceptRelationship;
import com.wci.termhub.model.Metadata;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.CodeSystemLoaderUtil;
import com.wci.termhub.util.StringUtility;
import com.wci.termhub.util.TerminologyUtility;

import ca.uhn.fhir.context.FhirVersionEnum;
import ca.uhn.fhir.model.api.annotation.Description;
import ca.uhn.fhir.rest.annotation.Create;
import ca.uhn.fhir.rest.annotation.Delete;
import ca.uhn.fhir.rest.annotation.IdParam;
import ca.uhn.fhir.rest.annotation.Operation;
import ca.uhn.fhir.rest.annotation.OperationParam;
import ca.uhn.fhir.rest.annotation.OptionalParam;
import ca.uhn.fhir.rest.annotation.Read;
import ca.uhn.fhir.rest.annotation.ResourceParam;
import ca.uhn.fhir.rest.annotation.Search;
import ca.uhn.fhir.rest.api.MethodOutcome;
import ca.uhn.fhir.rest.param.DateRangeParam;
import ca.uhn.fhir.rest.param.NumberParam;
import ca.uhn.fhir.rest.param.StringParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.param.UriParam;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The CodeSystem provider.
 */
@Component
public class CodeSystemProviderR4 implements IResourceProvider {

  /** The logger. */
  private static Logger logger = LoggerFactory.getLogger(CodeSystemProviderR4.class);

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /** The enable post load computations. */
  @Autowired
  private EnablePostLoadComputations enablePostLoadComputations;

  /** The mark latest runner. */
  @Autowired
  private MarkLatestRunner markLatestRunner;

  /** The LOINC LL/LG value set helper (Regenstrief mode). */
  @Autowired
  private LoincValueSetHelper loincValueSetHelper;

  /**
   * Gets the code system.
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @return the code system
   * @throws Exception the exception
   */
  @Read(version = true)
  public CodeSystem getCodeSystem(final HttpServletRequest request,
    final ServletRequestDetails details, @IdParam final IdType id) throws Exception {

    try {
      if (id != null && id.hasVersionIdPart() && !"1".equals(id.getVersionIdPart())) {
        throw FhirUtilityR4.exception("CodeSystem " + id.getIdPart()
            + " exists but does not have history version " + id.getVersionIdPart(),
            IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
      }
      if (logger.isDebugEnabled()) {
        logger.debug("Looking for code system with ID: {}", id != null ? id.getIdPart() : "null");
      }

      final String idPart = id != null ? id.getIdPart() : null;
      Terminology uuidMatch = null;
      final List<Terminology> codeMatches = new ArrayList<>();
      for (final Terminology terminology : FhirUtility.lookupTerminologies(searchService)) {
        if (idPart != null && idPart.equals(terminology.getId())) {
          uuidMatch = terminology;
          break;
        }
        if (idPart != null && idPart.equals(terminology.getAbbreviation())) {
          codeMatches.add(terminology);
        }
      }
      final Terminology match =
          uuidMatch != null ? uuidMatch : TerminologyUtility.getLatestTerminology(codeMatches);
      if (match != null) {
        final java.util.List<Metadata> metadata =
            CodeSystemMetadataLookupUtility.getMetadataForTerminology(searchService, match);
        return FhirUtilityR4.toR4(match, metadata);
      }
      throw FhirUtilityR4.exception(
          "Code system not found = " + (id == null ? "null" : id.getIdPart()), IssueType.NOTFOUND,
          HttpServletResponse.SC_NOT_FOUND);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to load code system",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Find code systems.
   *
   * <pre>
   * Parameters for all resources
   *   used: _id
   *   not used: _content, _filter, _has, _in, _language, _lastUpdated,
   *             _list, _profile, _query, _security, _source, _tag, _text, _type
   * https://hl7.org/fhir/R4/codesystem.html (see Search Parameters)
   * The following parameters in the registry are not used
   * &#64;OptionalParam(name="code") String code,
   * &#64;OptionalParam(name="context") TokenParam
   * &#64;OptionalParam(name="context-quantity") QuantityParam contextQuantity,
   * &#64;OptionalParam(name="context-type") String contextType,
   * &#64;OptionalParam(name="context-type-quantity") QuantityParam contextTypeQuantity,
   * &#64;OptionalParam(name="context-type-value") String contextTypeValue,
   * &#64;OptionalParam(name="identifier") StringParam identifier,
   * &#64;OptionalParam(name="jurisdiction") StringParam jurisdiction,
   * &#64;OptionalParam(name="status") String status,
   * </pre>
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @param code the code
   * @param date the date
   * @param description the description
   * @param name the name
   * @param publisher the publisher
   * @param title the title
   * @param url the url
   * @param system the system
   * @param version the version
   * @param count the count
   * @param offset the offset
   * @return the list
   * @throws Exception the exception
   */
  @Search
  public Bundle findCodeSystems(final HttpServletRequest request,
    final ServletRequestDetails details, @OptionalParam(name = "_id") final TokenParam id,
    @OptionalParam(name = "code") final TokenParam code,
    @OptionalParam(name = "date") final DateRangeParam date,
    @OptionalParam(name = "description") final StringParam description,
    @OptionalParam(name = "name") final StringParam name,
    @OptionalParam(name = "publisher") final StringParam publisher,
    @OptionalParam(name = "title") final StringParam title,
    @OptionalParam(name = "url") final UriParam url,
    @OptionalParam(name = "system") final UriParam system,
    @OptionalParam(name = "version") final StringParam version,
    @Description(shortDefinition = "Number of entries to return") @OptionalParam(
        name = "_count") final NumberParam count,
    @Description(shortDefinition = "Start offset, used when reading a next page") @OptionalParam(
        name = "_offset") final NumberParam offset)
    throws Exception {

    try {

      FhirUtilityR4.notSupportedSearchParams(request);
      FhirUtilityR4.mutuallyExclusive("url", url, "system", system);

      final List<CodeSystem> list = new ArrayList<>();
      for (final Terminology terminology : FhirUtility.lookupTerminologies(searchService)) {
        final CodeSystem cs;
        try {
          final java.util.List<Metadata> metadata =
              CodeSystemMetadataLookupUtility.getMetadataForTerminology(searchService, terminology);
          cs = FhirUtilityR4.toR4(terminology, metadata);
        } catch (final Exception e) {
          logger.warn("Skipping CodeSystem search entry for terminology id={}: {}",
              terminology.getId(), e.toString());
          continue;
        }

        final Set<String> mapsetsMatchingCodes = new HashSet<>();
        if (code != null) {
          mapsetsMatchingCodes.addAll(searchService
              .find(new SearchParameters("to.code:" + StringUtility.escapeQuery(code.getValue()),
                  null, 2000, null, null), Concept.class, null)
              .getItems().stream().map(c -> c.getCode()).collect(Collectors.toSet()));
        }

        // Skip non-matching
        if ((id != null && !FhirUtility.matchesIdOrCode(id.getValue(), cs.getId(), cs.getTitle()))
            || (url != null && !url.getValue().equals(cs.getUrl()))
            || (system != null && !system.getValue().equals(cs.getUrl()))) {
          continue;
        }
        if (date != null && !FhirUtility.compareDate(date, cs.getDate())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP date mismatch = " + cs.getDate());
          }
          continue;
        }
        if (description != null && !FhirUtility.compareString(description, cs.getDescription())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP description mismatch = " + cs.getDescription());
          }
          continue;
        }
        if (name != null && !FhirUtility.compareString(name, cs.getName())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP name mismatch = " + cs.getName());
          }
          continue;
        }
        if (publisher != null && !FhirUtility.compareString(publisher, cs.getPublisher())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP publisher mismatch = " + cs.getPublisher());
          }
          continue;
        }
        if (title != null && !FhirUtility.compareString(title, cs.getTitle())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP title mismatch = " + cs.getTitle());
          }
          continue;
        }
        if (version != null && !FhirUtility.compareString(version, cs.getVersion())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP version mismatch = " + cs.getVersion());
          }
          continue;
        }
        if (code != null && !mapsetsMatchingCodes.contains(code.getValue())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP code not found = " + code.getValue());
          }
          continue;
        }
        list.add(cs);
      }

      return FhirUtilityR4.makeBundle(request, list, count, offset);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to find code systems",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Lookup implicit.
   *
   * <pre>
   * https://build.fhir.org/codesystem-operation-lookup.html
   * All properties implemented.
   * </pre>
   *
   * @param request the request
   * @param response the response
   * @param details the details
   * @param code the code
   * @param system the system
   * @param version the version
   * @param coding the coding
   * @param displayLanguage the display language
   * @param properties the properties
   * @param useSupplement the use supplement
   * @return the parameters
   * @throws Exception the exception
   */
  @Operation(name = "$lookup", idempotent = true)
  public Parameters lookupImplicit(final HttpServletRequest request,
    final HttpServletResponse response, final ServletRequestDetails details,
    @OperationParam(name = "code", min = 0, max = 1, typeName = "code") final CodeType code,
    @OperationParam(name = "system", min = 0, max = 1, typeName = "uri") final UriType system,
    @OperationParam(name = "version", min = 0, max = 1,
        typeName = "string") final StringType version,
    @OperationParam(name = "coding", min = 0, max = 1, typeName = "Coding") final Coding coding,
    @OperationParam(name = "displayLanguage", min = 0, max = 1,
        typeName = "code") final CodeType displayLanguage,
    @OperationParam(name = "property", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "code") final Set<CodeType> properties,
    @OperationParam(name = "useSupplement", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> useSupplement)
    throws Exception {

    try {
      FhirUtilityR4.mutuallyExclusive("code", code, "coding", coding);
      FhirUtilityR4.requireCode(code, coding);

      final Terminology terminology = FhirUtilityR4.getTerminology(searchService, null, code,
          "system", system, version, coding);

      final String codeStr = FhirUtilityR4.getCode(code, coding);
      return lookupHelper(terminology, codeStr, properties, displayLanguage, useSupplement);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to lookup code", OperationOutcome.IssueType.EXCEPTION,
          HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Lookup instance. https://build.fhir.org/codesystem-operation-lookup.html
   *
   * <pre>
   * https://build.fhir.org/codesystem-operation-lookup.html
   * All properties implemented.
   * </pre>
   *
   * @param request the request
   * @param response the response
   * @param details the details
   * @param id the id
   * @param code the code
   * @param system the system
   * @param version the version
   * @param coding the coding
   * @param displayLanguage the display language
   * @param properties the properties
   * @param useSupplement the use supplement
   * @return the parameters
   * @throws Exception the exception
   */
  @Operation(name = "$lookup", idempotent = true)
  public Parameters lookupInstance(final HttpServletRequest request,
    final HttpServletResponse response, final ServletRequestDetails details,
    @IdParam final IdType id,
    @OperationParam(name = "code", min = 0, max = 1, typeName = "code") final CodeType code,
    @OperationParam(name = "system", min = 0, max = 1, typeName = "uri") final UriType system,
    @OperationParam(name = "version", min = 0, max = 1,
        typeName = "string") final StringType version,
    @OperationParam(name = "coding", min = 0, max = 1, typeName = "Coding") final Coding coding,
    @OperationParam(name = "displayLanguage", min = 0, max = 1,
        typeName = "code") final CodeType displayLanguage,
    @OperationParam(name = "property", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "code") final Set<CodeType> properties,
    @OperationParam(name = "useSupplement", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> useSupplement)
    throws Exception {

    try {

      FhirUtilityR4.mutuallyExclusive("code", code, "coding", coding);
      FhirUtilityR4.requireCode(code, coding);
      // FhirUtility.notSupported("date", date);

      final Terminology terminology =
          FhirUtilityR4.getTerminology(searchService, id, null, null, null, null, null);

      final String codeStr = FhirUtilityR4.getCode(code, coding);
      return lookupHelper(terminology, codeStr, properties, displayLanguage, useSupplement);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to lookup code", OperationOutcome.IssueType.EXCEPTION,
          HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Validate code implicit.
   *
   * <pre>
   * https://hl7.org/fhir/R4/codesystem-operation-validate-code.html
   * The following parameters are not used:
   * &#64;OperationParam(name = "codeSystem") CodeSystem codeSystem
   * &#64;OperationParam(name = "date") DateTimeType date,
   * &#64;OperationParam(name = "codeableConcept") CodeableConcept codeableConcept
   * &#64;OperationParam(name = "abstract") BooleanType abstract
   * &#64;OperationParam(name = "displayLanguage") String displayLanguage
   * </pre>
   *
   * @param request the request
   * @param response the response
   * @param details the details
   * @param url the url
   * @param code the code
   * @param version the version
   * @param display the display
   * @param coding the coding
   * @param codeableConcept the codeable concept
   * @param lenientDisplayValidation the lenient display validation
   * @param useSupplement the use supplement
   * @param displayLanguage the display language
   * @return the parameters
   * @throws Exception the exception
   */
  @Operation(name = "$validate-code", idempotent = true, returnParameters = {
      @OperationParam(name = "result", min = 1, max = 1, type = BooleanType.class),
      @OperationParam(name = "message", min = 0, max = 1, type = StringType.class),
      @OperationParam(name = "display", min = 0, max = 1, type = StringType.class),
      @OperationParam(name = "code", min = 0, max = 1, type = CodeType.class),
      @OperationParam(name = "system", min = 0, max = 1, type = UriType.class),
      @OperationParam(name = "version", min = 0, max = 1, type = StringType.class),
      @OperationParam(name = "active", min = 0, max = 1, type = BooleanType.class)
  })
  public Parameters validateCodeImplicit(final HttpServletRequest request,
    final HttpServletResponse response, final ServletRequestDetails details,
    @OperationParam(name = "url", min = 0, max = 1, typeName = "uri") final UriType url,
    @OperationParam(name = "code", min = 0, max = 1, typeName = "code") final CodeType code,
    @OperationParam(name = "version", min = 0, max = 1,
        typeName = "string") final StringType version,
    @OperationParam(name = "display", min = 0, max = 1,
        typeName = "string") final StringType display,
    @OperationParam(name = "coding", min = 0, max = 1, typeName = "Coding") final Coding coding,
    @OperationParam(name = "codeableConcept", min = 0, max = 1,
        typeName = "CodeableConcept") final CodeableConcept codeableConcept,
    @OperationParam(name = "lenient-display-validation", min = 0, max = 1,
        typeName = "boolean") final BooleanType lenientDisplayValidation,
    @OperationParam(name = "useSupplement", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> useSupplement,
    @OperationParam(name = "displayLanguage", min = 0, max = 1,
        typeName = "code") final CodeType displayLanguage)
    throws Exception {

    try {

      FhirUtilityR4.mutuallyExclusive("code", code, "coding", coding);
      FhirUtilityR4.mutuallyRequired("display", display, "code", code, "coding", coding);
      if (codeableConcept != null && code == null && coding == null) {
        return buildCsCodeableConceptIncompleteOrValidate(codeableConcept, url, version, display,
            lenientDisplayValidation, useSupplement, displayLanguage);
      }
      if (code == null && coding == null) {
        throw FhirUtilityR4.txIssue("code", OperationOutcome.IssueType.INVALID, "invalid-data",
            HttpServletResponse.SC_BAD_REQUEST, null);
      }
      if (coding != null && !coding.hasCode()) {
        return buildCsCodingIncompleteParameters(coding, url);
      }
      if (coding != null && coding.hasCode() && !coding.hasSystem()
          && (url == null || url.isEmpty())) {
        return buildCsCodingIncompleteParameters(coding, url);
      }
      if ((url == null || url.isEmpty()) && (coding == null || !coding.hasSystem())) {
        throw FhirUtilityR4.txIssue("code", OperationOutcome.IssueType.INVALID, "invalid-data",
            HttpServletResponse.SC_BAD_REQUEST, null);
      }

      final Terminology terminology =
          FhirUtilityR4.getTerminology(searchService, null, code, "url", url, version, coding);

      final String codeStr = FhirUtilityR4.getCode(code, coding);
      final boolean lenient = lenientDisplayValidation == null
          || !Boolean.FALSE.equals(lenientDisplayValidation.getValue());
      return validateHelper(terminology, codeStr, display, lenient, useSupplement, displayLanguage,
          coding != null);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to validate code", OperationOutcome.IssueType.EXCEPTION,
          HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Validate code instance.
   *
   * <pre>
   * https://hl7.org/fhir/R4/codesystem-operation-validate-code.html
   * </pre>
   *
   * @param request the request
   * @param response the response
   * @param details the details
   * @param id the id
   * @param url the url
   * @param version the version
   * @param code the code
   * @param display the display
   * @param coding the coding
   * @param codeableConcept the codeable concept
   * @param lenientDisplayValidation the lenient display validation
   * @param useSupplement the use supplement
   * @param displayLanguage the display language
   * @return the parameters
   * @throws Exception the exception
   */
  @Operation(name = "$validate-code", idempotent = true, returnParameters = {
      @OperationParam(name = "result", min = 1, max = 1, type = BooleanType.class),
      @OperationParam(name = "message", min = 0, max = 1, type = StringType.class),
      @OperationParam(name = "display", min = 0, max = 1, type = StringType.class),
      @OperationParam(name = "code", min = 0, max = 1, type = CodeType.class),
      @OperationParam(name = "system", min = 0, max = 1, type = UriType.class),
      @OperationParam(name = "version", min = 0, max = 1, type = StringType.class),
      @OperationParam(name = "active", min = 0, max = 1, type = BooleanType.class)
  })
  public Parameters validateCodeInstance(final HttpServletRequest request,
    final HttpServletResponse response, final ServletRequestDetails details,
    @IdParam final IdType id,
    @OperationParam(name = "url", min = 0, max = 1, typeName = "uri") final UriType url,
    @OperationParam(name = "version", min = 0, max = 1,
        typeName = "string") final StringType version,
    @OperationParam(name = "code", min = 0, max = 1, typeName = "code") final CodeType code,
    @OperationParam(name = "display", min = 0, max = 1,
        typeName = "string") final StringType display,
    @OperationParam(name = "coding", min = 0, max = 1, typeName = "Coding") final Coding coding,
    @OperationParam(name = "codeableConcept", min = 0, max = 1,
        typeName = "CodeableConcept") final CodeableConcept codeableConcept,
    @OperationParam(name = "lenient-display-validation", min = 0, max = 1,
        typeName = "boolean") final BooleanType lenientDisplayValidation,
    @OperationParam(name = "useSupplement", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> useSupplement,
    @OperationParam(name = "displayLanguage", min = 0, max = 1,
        typeName = "code") final CodeType displayLanguage)
    throws Exception {

    try {

      FhirUtilityR4.mutuallyExclusive("code", code, "coding", coding);
      FhirUtilityR4.mutuallyRequired("display", display, "code", code, "coding", coding);
      if (code == null && coding == null && codeableConcept == null) {
        throw FhirUtilityR4.txIssue("code", OperationOutcome.IssueType.INVALID, "invalid-data",
            HttpServletResponse.SC_BAD_REQUEST, null);
      }

      final Terminology terminology =
          FhirUtilityR4.getTerminology(searchService, id, code, "url", url, version, coding);

      final String codeStr = FhirUtilityR4.getCode(code, coding);
      final boolean lenient = lenientDisplayValidation == null
          || !Boolean.FALSE.equals(lenientDisplayValidation.getValue());
      return validateHelper(terminology, codeStr, display, lenient, useSupplement, displayLanguage,
          coding != null);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to validate code", OperationOutcome.IssueType.EXCEPTION,
          HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }

  }

  /**
   * Batch validate-code (CodeSystem/$batch-validate-code).
   *
   * @param request the request
   * @param response the response
   * @param details the details
   * @param input the batch Parameters
   * @return one validation result per request entry
   * @throws Exception the exception
   */
  @Operation(name = "$batch-validate-code", idempotent = true)
  public Parameters batchValidateCode(final HttpServletRequest request,
    final HttpServletResponse response, final ServletRequestDetails details,
    @ResourceParam final Parameters input) throws Exception {
    final UriType topUrl = batchParamUri(input, "url");
    final StringType topVersion = batchParamString(input, "version");
    final BooleanType topLenient = batchParamBoolean(input, "lenient-display-validation");
    final CodeType topDisplayLanguage = batchParamCode(input, "displayLanguage");
    final List<CanonicalType> topUseSupplement = batchParamCanonicals(input, "useSupplement");
    final Parameters out = new Parameters();
    for (final Parameters entry : batchValidationEntries(input)) {
      out.addParameter().setName("validation")
          .setResource(batchValidateOneCodeSystem(request, response, details, topUrl, topVersion,
              topLenient, topDisplayLanguage, topUseSupplement, entry));
    }
    return out;
  }

  /**
   * Subsumes implicit.
   *
   * <pre>
   * https://hl7.org/fhir/R4/codesystem-operation-subsumes.html All parameters
   * supported.
   * </pre>
   *
   * @param request the request
   * @param response the response
   * @param details the details
   * @param codeA the code A
   * @param codeB the code B
   * @param system the system
   * @param codingA the coding A
   * @param codingB the coding B
   * @param version the version
   * @return the parameters
   * @throws Exception the exception
   */
  @Operation(name = "$subsumes", idempotent = true)
  public Parameters subsumesImplicit(final HttpServletRequest request,
    final HttpServletResponse response, final ServletRequestDetails details,
    @OperationParam(name = "codeA", min = 0, max = 1, typeName = "code") final CodeType codeA,
    @OperationParam(name = "codeB", min = 0, max = 1, typeName = "code") final CodeType codeB,
    @OperationParam(name = "system", min = 0, max = 1, typeName = "uri") final UriType system,
    @OperationParam(name = "codingA", min = 0, max = 1, typeName = "Coding") final Coding codingA,
    @OperationParam(name = "codingB", min = 0, max = 1, typeName = "Coding") final Coding codingB,
    @OperationParam(name = "version", min = 0, max = 1,
        typeName = "string") final StringType version)
    throws Exception {

    try {
      return subsumesHelper(null, system, version, codeA, codeB, codingA, codingB);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to check if A subsumes B",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Subsumes instance.
   *
   * <pre>
   * https://hl7.org/fhir/R4/codesystem-operation-subsumes.html All parameters
   * supported.
   * </pre>
   *
   * @param request the request
   * @param response the response
   * @param details the details
   * @param id the id
   * @param codeA the code A
   * @param codeB the code B
   * @param system the system
   * @param codingA the coding A
   * @param codingB the coding B
   * @param version the version
   * @return the parameters
   * @throws Exception the exception
   */
  @Operation(name = "$subsumes", idempotent = true)
  public Parameters subsumesInstance(final HttpServletRequest request,
    final HttpServletResponse response, final ServletRequestDetails details,
    @IdParam final IdType id,
    @OperationParam(name = "codeA", min = 0, max = 1, typeName = "code") final CodeType codeA,
    @OperationParam(name = "codeB", min = 0, max = 1, typeName = "code") final CodeType codeB,
    @OperationParam(name = "system", min = 0, max = 1, typeName = "uri") final UriType system,
    @OperationParam(name = "codingA", min = 0, max = 1, typeName = "Coding") final Coding codingA,
    @OperationParam(name = "codingB", min = 0, max = 1, typeName = "Coding") final Coding codingB,
    @OperationParam(name = "version", min = 0, max = 1,
        typeName = "string") final StringType version)
    throws Exception {

    try {
      return subsumesHelper(id, system, version, codeA, codeB, codingA, codingB);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to check if A subsumes B",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }

  }

  /**
   * Echoes used-supplement with global packs first (ecosystem fixture order).
   *
   * @param result lookup parameters
   * @param resolvedSupplements resolved supplements
   */
  private static void echoUsedSupplementsGlobalFirst(final Parameters result,
    final List<Terminology> resolvedSupplements) {
    if (resolvedSupplements == null) {
      return;
    }
    final LinkedHashSet<String> echoes = new LinkedHashSet<>();
    for (final Terminology supplement : resolvedSupplements) {
      if (supplement == null || supplement.getAttributes() == null) {
        continue;
      }
      if (!"true".equalsIgnoreCase(supplement.getAttributes().get("fhirSupplementGlobal"))) {
        continue;
      }
      final String echo = CodeSystemSupplementSupport.toUsedSupplementEcho(supplement);
      if (echo != null && echoes.add(echo)) {
        result.addParameter().setName("used-supplement").setValue(new CanonicalType(echo));
      }
    }
    for (final Terminology supplement : resolvedSupplements) {
      if (supplement == null) {
        continue;
      }
      if (supplement.getAttributes() != null
          && "true".equalsIgnoreCase(supplement.getAttributes().get("fhirSupplementGlobal"))) {
        continue;
      }
      final String echo = CodeSystemSupplementSupport.toUsedSupplementEcho(supplement);
      if (echo != null && echoes.add(echo)) {
        result.addParameter().setName("used-supplement").setValue(new CanonicalType(echo));
      }
    }
  }

  /**
   * Lookup helper.
   *
   * @param terminology the terminology
   * @param code the code
   * @param properties the properties
   * @param displayLanguage the display language
   * @param useSupplement the use supplement
   * @return the parameters
   * @throws Exception the exception
   */
  private Parameters lookupHelper(final Terminology terminology, final String code,
    final Set<CodeType> properties, final CodeType displayLanguage,
    final List<CanonicalType> useSupplement) throws Exception {

    final List<String> requestedSupplements = new ArrayList<>();
    if (useSupplement != null) {
      for (final CanonicalType canonical : useSupplement) {
        if (canonical != null && canonical.getValue() != null && !canonical.getValue().isEmpty()) {
          requestedSupplements.add(canonical.getValue());
        }
      }
    }
    CodeSystemSupplementSupport.addGlobalLangPackCanonicals(searchService, terminology.getUri(),
        terminology.getVersion(), requestedSupplements);
    CodeSystemSupplementSupport.addGlobalExtensionCodesCanonicals(searchService,
        terminology.getUri(), terminology.getVersion(), requestedSupplements);
    CodeSystemSupplementSupport.addLoadedSupplementCanonicals(searchService, terminology.getUri(),
        terminology.getVersion(), requestedSupplements);
    final List<Terminology> resolvedSupplements = CodeSystemSupplementSupport.resolveSupplements(
        searchService, requestedSupplements, terminology.getUri(), terminology.getVersion());
    for (int i = 0; i < resolvedSupplements.size(); i++) {
      if (resolvedSupplements.get(i) == null) {
        throw FhirUtilityR4.txIssue("Required supplement not found: " + requestedSupplements.get(i),
            OperationOutcome.IssueType.NOTFOUND, "not-found", HttpServletResponse.SC_BAD_REQUEST,
            null);
      }
    }

    // Lookup concept (include version and publisher to ensure uniqueness)
    final StringBuilder queryBuilder = new StringBuilder();
    queryBuilder.append("code:").append(StringUtility.escapeQuery(code));
    queryBuilder.append(" AND terminology:")
        .append(StringUtility.escapeQuery(terminology.getAbbreviation()));
    if (!StringUtility.isEmpty(terminology.getVersion())) {
      queryBuilder.append(" AND version:")
          .append(StringUtility.escapeQuery(terminology.getVersion()));
    }
    if (!StringUtility.isEmpty(terminology.getPublisher())) {
      queryBuilder.append(" AND publisher:")
          .append(StringUtility.escapeQuery(terminology.getPublisher()));
    }
    final SearchParameters params = new SearchParameters(queryBuilder.toString(), 0, 2, null, null);
    Concept concept = searchService.findSingle(params, Concept.class);
    final String reservedDisplay =
        CodeSystemSupplementSupport.reservedCodeDefaultDisplay(terminology, code);
    if (concept == null && reservedDisplay != null) {
      Concept fromSupplement = null;
      Terminology fromSupplementTerm = null;
      for (final Terminology supplement : resolvedSupplements) {
        if (supplement == null) {
          continue;
        }
        final Concept overlay = TerminologyUtility.getConcept(searchService, supplement, code);
        if (overlay != null) {
          fromSupplement = overlay;
          fromSupplementTerm = supplement;
          break;
        }
      }
      if (fromSupplement != null) {
        concept = CodeSystemSupplementSupport.syntheticReservedConcept(code,
            fromSupplement.getName() != null && !fromSupplement.getName().isEmpty()
                ? fromSupplement.getName() : reservedDisplay,
            terminology);
        concept = CodeSystemSupplementSupport.mergeConcept(concept, fromSupplement,
            CodeSystemSupplementSupport.toUsedSupplementEcho(fromSupplementTerm));
      } else {
        concept = CodeSystemSupplementSupport.syntheticReservedConcept(code, reservedDisplay,
            terminology);
      }
    }
    if (concept == null) {
      throw FhirUtilityR4.exception("Unable to find code for system/version = " + code,
          OperationOutcome.IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
    }
    for (final Terminology supplement : resolvedSupplements) {
      if (supplement == null) {
        continue;
      }
      final Concept overlay = TerminologyUtility.getConcept(searchService, supplement, code);
      concept = CodeSystemSupplementSupport.mergeConcept(concept, overlay,
          CodeSystemSupplementSupport.toUsedSupplementEcho(supplement));
    }

    // Lookup parents/children (scoped to this terminology version, like the
    // concept query)
    final String termQuery = TerminologyUtility.getTerminologyQuery(terminology.getAbbreviation(),
        terminology.getPublisher(), terminology.getVersion());
    final List<ConceptRelationship> relationships = searchService
        .findAll(StringUtility.composeQuery("AND", termQuery, "active:true", "hierarchical:true",
            "from.code:" + StringUtility.escapeQuery(code)), null, ConceptRelationship.class);
    final List<ConceptRelationship> children = searchService
        .findAll(StringUtility.composeQuery("AND", termQuery, "active:true", "hierarchical:true",
            "to.code:" + StringUtility.escapeQuery(code)), null, ConceptRelationship.class);

    final boolean isLoinc =
        terminology.getUri() != null && terminology.getUri().contains(LoincConstants.LOINC_URI);
    final boolean regenstriefMode = loincValueSetHelper.isEnabled() && isLoinc;

    final Set<String> propertySet = normalizeLookupProperties(properties);
    final String cacheKey = CodeSystemLookupCache.buildKey(FhirVersionEnum.R4, terminology.getUri(),
        terminology.getVersion(), code, propertySet, regenstriefMode) + "|useSupplement="
        + String.join(",", requestedSupplements) + "|displayLanguage="
        + (displayLanguage == null || displayLanguage.getValue() == null ? ""
            : displayLanguage.getValue());
    final Parameters cached = CodeSystemLookupCache.getR4(cacheKey);
    if (cached != null) {
      return cached;
    }

    final Map<String, String> displayMap = FhirUtility.getDisplayMap(searchService, terminology);
    // LOINC toR4 does not use conceptNameMap; skip the expensive full-concept
    // scan
    Map<String, String> conceptNameMap = null;
    if (!isLoinc) {
      try {
        conceptNameMap = FhirUtility.getConceptNameMap(searchService, terminology);
      } catch (final Exception e) {
        logger.debug("Failed to get concept name map: {}", e.getMessage());
      }
    }

    final Parameters result = FhirUtilityR4.toR4(FhirUtilityR4.toR4(terminology), concept,
        propertySet, displayMap, relationships,
        children == null ? null
            : children.stream().map(r -> r.getFrom()).collect(Collectors.toList()),
        conceptNameMap, searchService, regenstriefMode);
    final Set<String> lookupLanguages = displayLanguage == null
        || displayLanguage.getValue() == null || displayLanguage.getValue().isEmpty() ? null
            : new LinkedHashSet<>(FhirUtility.parseLanguageTags(displayLanguage.getValue()));
    final String csLanguage = terminology.getAttributes() == null ? null
        : terminology.getAttributes().get("fhirLanguage");
    final boolean zxxOnly = lookupLanguages != null && !lookupLanguages.isEmpty()
        && lookupLanguages.stream().allMatch(t -> t != null && t.equalsIgnoreCase("zxx"));
    // zxx = no linguistic content: keep CodeSystem.concept.display, do not pick
    // designations
    if (lookupLanguages != null && !lookupLanguages.isEmpty() && !zxxOnly) {
      final String preferred =
          FhirUtility.preferredDisplay(concept, lookupLanguages, true, csLanguage);
      if (preferred != null) {
        for (final Parameters.ParametersParameterComponent p : result.getParameter()) {
          if ("display".equals(p.getName())) {
            p.setValue(new StringType(preferred));
            break;
          }
        }
      }
    }
    echoUsedSupplementsGlobalFirst(result, resolvedSupplements);
    if (displayLanguage != null && displayLanguage.getValue() != null
        && !displayLanguage.getValue().isEmpty()) {
      final String lang = displayLanguage.getValue();
      final String preferredStrict = zxxOnly ? null
          : FhirUtility.preferredDisplay(concept, lookupLanguages, false, csLanguage);
      // warn only when no designation matches the requested language
      if (preferredStrict == null && !"en".equalsIgnoreCase(lang)
          && !lang.toLowerCase(Locale.ROOT).startsWith("en-")) {
        result.addParameter().setName("warning").setValue(new StringType("Display language '" + lang
            + "' is not supported for this" + " code system; returning the default display."));
      }
    }
    // Ecosystem fixtures expect version after used-supplement
    Parameters.ParametersParameterComponent versionParam = null;
    for (int i = 0; i < result.getParameter().size(); i++) {
      final Parameters.ParametersParameterComponent p = result.getParameter().get(i);
      if ("version".equals(p.getName())) {
        versionParam = p;
        result.getParameter().remove(i);
        break;
      }
    }
    if (versionParam != null) {
      result.addParameter(versionParam);
    }
    CodeSystemLookupCache.putR4(cacheKey, result);
    return result;
  }

  /**
   * Builds the cs coding incomplete parameters.
   *
   * @param coding the coding
   * @param url the url
   * @return the parameters
   */
  private Parameters buildCsCodingIncompleteParameters(final Coding coding, final UriType url) {
    final Parameters parameters = new Parameters();
    final OperationOutcome oo = new OperationOutcome();
    final OperationOutcome.OperationOutcomeIssueComponent incomplete =
        new OperationOutcome.OperationOutcomeIssueComponent();
    incomplete.setSeverity(OperationOutcome.IssueSeverity.WARNING);
    incomplete.setCode(OperationOutcome.IssueType.INVALID);
    incomplete.getDetails().addCoding()
        .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("invalid-data");
    if (coding != null && !coding.hasCode()) {
      incomplete.getDetails().setText("Coding has no code, so it cannot be validated");
    } else {
      incomplete.getDetails()
          .setText("Coding has no system. A code with no system has no defined meaning, "
              + "and it cannot be validated. A system should be provided");
    }
    incomplete.addExpression("Coding");
    incomplete.addLocation("Coding");
    oo.addIssue(incomplete);
    parameters.addParameter(
        new Parameters.ParametersParameterComponent().setName("issues").setResource(oo));
    if (coding != null && coding.hasCode()) {
      parameters.addParameter(new Parameters.ParametersParameterComponent().setName("code")
          .setValue(new CodeType(coding.getCode())));
    }
    parameters.addParameter(new Parameters.ParametersParameterComponent().setName("message")
        .setValue(new StringType(incomplete.getDetails().getText())));
    parameters.addParameter(new Parameters.ParametersParameterComponent().setName("result")
        .setValue(new BooleanType(false)));
    final String systemUri = coding != null && coding.hasSystem() ? coding.getSystem()
        : (url != null ? url.getValue() : null);
    if (systemUri != null) {
      parameters.addParameter(new Parameters.ParametersParameterComponent().setName("system")
          .setValue(new UriType(systemUri)));
    }
    return parameters;
  }

  /**
   * Builds the cs codeable concept incomplete or validate.
   *
   * @param codeableConcept the codeable concept
   * @param url the url
   * @param version the version
   * @param display the display
   * @param lenientDisplayValidation the lenient display validation
   * @param useSupplement the use supplement
   * @param displayLanguage the display language
   * @return the parameters
   * @throws Exception the exception
   */
  private Parameters buildCsCodeableConceptIncompleteOrValidate(
    final CodeableConcept codeableConcept, final UriType url, final StringType version,
    final StringType display, final BooleanType lenientDisplayValidation,
    final List<CanonicalType> useSupplement, final CodeType displayLanguage) throws Exception {
    final Coding first = codeableConcept != null && codeableConcept.hasCoding()
        ? codeableConcept.getCodingFirstRep() : null;
    if (first == null || !first.hasCode() || !first.hasSystem()) {
      final Parameters parameters = new Parameters();
      parameters.addParameter(new Parameters.ParametersParameterComponent()
          .setName("codeableConcept").setValue(codeableConcept));
      final OperationOutcome oo = new OperationOutcome();
      final OperationOutcome.OperationOutcomeIssueComponent incomplete =
          new OperationOutcome.OperationOutcomeIssueComponent();
      incomplete.setSeverity(OperationOutcome.IssueSeverity.WARNING);
      incomplete.setCode(OperationOutcome.IssueType.INVALID);
      incomplete.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("invalid-data");
      if (first != null && !first.hasCode()) {
        incomplete.getDetails().setText("Coding has no code, so it cannot be validated");
      } else {
        incomplete.getDetails()
            .setText("Coding has no system. A code with no system has no defined meaning, "
                + "and it cannot be validated. A system should be provided");
      }
      incomplete.addExpression("CodeableConcept.coding[0]");
      incomplete.addLocation("CodeableConcept.coding[0]");
      oo.addIssue(incomplete);
      parameters.addParameter(
          new Parameters.ParametersParameterComponent().setName("issues").setResource(oo));
      parameters.addParameter(new Parameters.ParametersParameterComponent().setName("message")
          .setValue(new StringType(incomplete.getDetails().getText())));
      parameters.addParameter(new Parameters.ParametersParameterComponent().setName("result")
          .setValue(new BooleanType(false)));
      return parameters;
    }
    final UriType effectiveUrl =
        url != null && !url.isEmpty() ? url : new UriType(first.getSystem());
    final Terminology terminology = FhirUtilityR4.getTerminology(searchService, null,
        new CodeType(first.getCode()), "url", effectiveUrl, version, first);
    final boolean lenient = lenientDisplayValidation == null
        || !Boolean.FALSE.equals(lenientDisplayValidation.getValue());
    final Parameters result = validateHelper(terminology, first.getCode(),
        display != null ? display
            : (first.hasDisplay() ? new StringType(first.getDisplay()) : null),
        lenient, useSupplement, displayLanguage);
    if (!hasCsParameter(result, "codeableConcept")) {
      result.getParameter().add(0, new Parameters.ParametersParameterComponent()
          .setName("codeableConcept").setValue(codeableConcept));
    }
    return result;
  }

  /**
   * Checks for cs parameter.
   *
   * @param parameters the parameters
   * @param name the name
   * @return true, if successful
   */
  private static boolean hasCsParameter(final Parameters parameters, final String name) {
    for (final Parameters.ParametersParameterComponent ppc : parameters.getParameter()) {
      if (name.equals(ppc.getName())) {
        return true;
      }
    }
    return false;
  }

  /**
   * Validate helper.
   *
   * @param terminology the terminology
   * @param code the code
   * @param display the display
   * @param lenientDisplay the lenient display
   * @param useSupplement the use supplement
   * @param displayLanguage the display language
   * @return the parameters
   * @throws Exception the exception
   */
  private Parameters validateHelper(final Terminology terminology, final String code,
    final StringType display, final boolean lenientDisplay, final List<CanonicalType> useSupplement,
    final CodeType displayLanguage) throws Exception {
    return validateHelper(terminology, code, display, lenientDisplay, useSupplement,
        displayLanguage, false);
  }

  /**
   * Validate helper.
   *
   * @param terminology the terminology
   * @param code the code
   * @param display the display
   * @param lenientDisplay the lenient display
   * @param useSupplement the use supplement
   * @param displayLanguage the display language
   * @param fromCoding the from coding
   * @return the parameters
   * @throws Exception the exception
   */
  private Parameters validateHelper(final Terminology terminology, final String code,
    final StringType display, final boolean lenientDisplay, final List<CanonicalType> useSupplement,
    final CodeType displayLanguage, final boolean fromCoding) throws Exception {
    final String issuePathRoot = fromCoding ? "Coding" : "code";
    final String invalidCodePath = fromCoding ? "Coding.code" : "code";

    if (terminology != null && terminology.getAttributes() != null
        && "supplement".equals(terminology.getAttributes().get("fhirContent"))) {
      final String systemUri = terminology.getUri();
      final String version = terminology.getVersion();
      final String systemEcho =
          systemUri + (version == null || version.isEmpty() ? "" : "|" + version);
      final String messageText = "CodeSystem " + systemEcho
          + " is a supplement, so can't be used as a value in Coding.system";
      final Parameters parameters = new Parameters();
      if (code != null) {
        parameters.addParameter(new Parameters.ParametersParameterComponent().setName("code")
            .setValue(new CodeType(code)));
      }
      final OperationOutcome oo = new OperationOutcome();
      final OperationOutcome.OperationOutcomeIssueComponent issue =
          new OperationOutcome.OperationOutcomeIssueComponent();
      issue.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      issue.setCode(OperationOutcome.IssueType.INVALID);
      issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
          .setCode("invalid-data");
      issue.getDetails().setText(messageText);
      issue.addExpression("Coding.system");
      issue.addLocation("Coding.system");
      oo.addIssue(issue);
      parameters.addParameter(
          new Parameters.ParametersParameterComponent().setName("issues").setResource(oo));
      parameters.addParameter(new Parameters.ParametersParameterComponent().setName("message")
          .setValue(new StringType(messageText)));
      parameters.addParameter(new Parameters.ParametersParameterComponent().setName("result")
          .setValue(new BooleanType(false)));
      if (systemUri != null) {
        parameters.addParameter(new Parameters.ParametersParameterComponent().setName("system")
            .setValue(new UriType(systemUri)));
      }
      return parameters;
    }
    if (terminology == null) {
      throw FhirUtilityR4.exception("Code system not found", OperationOutcome.IssueType.NOTFOUND,
          HttpServletResponse.SC_NOT_FOUND);
    }

    // Lookup concept (include version and publisher to ensure uniqueness)
    final StringBuilder queryBuilder = new StringBuilder();

    if (!StringUtility.isEmpty(code)) {
      queryBuilder.append("code:").append(StringUtility.escapeQuery(code));
    }
    if (!StringUtility.isEmpty(terminology.getAbbreviation())) {
      if (queryBuilder.length() > 0) {
        queryBuilder.append(" AND ");
      }
      queryBuilder.append(" terminology:")
          .append(StringUtility.escapeQuery(terminology.getAbbreviation()));
    }
    if (!StringUtility.isEmpty(terminology.getVersion())) {
      queryBuilder.append(" AND version:")
          .append(StringUtility.escapeQuery(terminology.getVersion()));
    }
    if (!StringUtility.isEmpty(terminology.getPublisher())) {
      queryBuilder.append(" AND publisher:")
          .append(StringUtility.escapeQuery(terminology.getPublisher()));
    }
    final SearchParameters params = new SearchParameters(queryBuilder.toString(), 0, 2, null, null);

    Concept concept = searchService.findSingle(params, Concept.class);
    if (concept != null) {
      final List<String> requested = new ArrayList<>();
      if (useSupplement != null) {
        for (final CanonicalType canonical : useSupplement) {
          if (canonical != null && canonical.getValue() != null
              && !canonical.getValue().isEmpty()) {
            requested.add(canonical.getValue());
          }
        }
      }
      CodeSystemSupplementSupport.addGlobalLangPackCanonicals(searchService, terminology.getUri(),
          terminology.getVersion(), requested);
      CodeSystemSupplementSupport.addGlobalExtensionCodesCanonicals(searchService,
          terminology.getUri(), terminology.getVersion(), requested);
      if (!requested.isEmpty()) {
        final List<Terminology> resolved = CodeSystemSupplementSupport.resolveSupplements(
            searchService, requested, terminology.getUri(), terminology.getVersion());
        for (int i = 0; i < resolved.size(); i++) {
          if (resolved.get(i) == null) {
            throw FhirUtilityR4.txIssue("Required supplement not found: " + requested.get(i),
                OperationOutcome.IssueType.NOTFOUND, "not-found",
                HttpServletResponse.SC_BAD_REQUEST, null);
          }
        }
        final Map<String, Concept> byCode =
            CodeSystemSupplementSupport.loadSupplementConceptsByCode(searchService, resolved);
        if (byCode.containsKey(concept.getCode())) {
          concept =
              CodeSystemSupplementSupport.mergeConcept(concept, byCode.get(concept.getCode()));
        }
      }
    } else if (terminology != null) {
      final String reservedDisplay =
          CodeSystemSupplementSupport.reservedCodeDefaultDisplay(terminology, code);
      if (reservedDisplay != null) {
        final List<String> requested = new ArrayList<>();
        if (useSupplement != null) {
          for (final CanonicalType canonical : useSupplement) {
            if (canonical != null && canonical.getValue() != null
                && !canonical.getValue().isEmpty()) {
              requested.add(canonical.getValue());
            }
          }
        }
        CodeSystemSupplementSupport.addGlobalExtensionCodesCanonicals(searchService,
            terminology.getUri(), terminology.getVersion(), requested);
        CodeSystemSupplementSupport.addGlobalLangPackCanonicals(searchService, terminology.getUri(),
            terminology.getVersion(), requested);
        final List<Terminology> resolved =
            requested.isEmpty() ? List.of() : CodeSystemSupplementSupport.resolveSupplements(
                searchService, requested, terminology.getUri(), terminology.getVersion());
        for (int i = 0; i < resolved.size(); i++) {
          if (resolved.get(i) == null) {
            throw FhirUtilityR4.txIssue("Required supplement not found: " + requested.get(i),
                OperationOutcome.IssueType.NOTFOUND, "not-found",
                HttpServletResponse.SC_BAD_REQUEST, null);
          }
        }
        Concept fromSupplement = null;
        Terminology fromSupplementTerm = null;
        for (final Terminology supplement : resolved) {
          if (supplement == null) {
            continue;
          }
          final Concept overlay = TerminologyUtility.getConcept(searchService, supplement, code);
          if (overlay != null) {
            fromSupplement = overlay;
            fromSupplementTerm = supplement;
            break;
          }
        }
        if (fromSupplement != null) {
          concept = CodeSystemSupplementSupport.syntheticReservedConcept(code,
              fromSupplement.getName() != null && !fromSupplement.getName().isEmpty()
                  ? fromSupplement.getName() : reservedDisplay,
              terminology);
          concept = CodeSystemSupplementSupport.mergeConcept(concept, fromSupplement,
              CodeSystemSupplementSupport.toUsedSupplementEcho(fromSupplementTerm));
          if (fromSupplementTerm.getAttributes() != null
              && "extension-codes"
                  .equals(fromSupplementTerm.getAttributes().get("fhirSupplementType"))
              && !"true".equalsIgnoreCase(
                  fromSupplementTerm.getAttributes().get("fhirSupplementGlobal"))) {
            concept.getAttributes().put("fhirExtensionCodesLocal", "true");
          }
        } else {
          concept = CodeSystemSupplementSupport.syntheticReservedConcept(code, reservedDisplay,
              terminology);
          concept.getAttributes().put("fhirReservedUndefined", "true");
        }
      } else {
        // Code outside the code system and outside reserved spaces
        final String systemUri = terminology.getUri();
        final String version = terminology.getVersion();
        final String messageText =
            code + "|" + systemUri + (version == null || version.isEmpty() ? "" : "|" + version);
        final Parameters unknown = new Parameters();
        unknown.addParameter(new Parameters.ParametersParameterComponent().setName("code")
            .setValue(new CodeType(code)));
        final OperationOutcome oo = new OperationOutcome();
        final OperationOutcome.OperationOutcomeIssueComponent issue =
            new OperationOutcome.OperationOutcomeIssueComponent();
        issue.setSeverity(OperationOutcome.IssueSeverity.ERROR);
        issue.setCode(OperationOutcome.IssueType.CODEINVALID);
        issue.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
            .setCode("invalid-code");
        issue.getDetails().setText(messageText);
        issue.addExpression(invalidCodePath);
        issue.addLocation(invalidCodePath);
        oo.addIssue(issue);
        unknown.addParameter(
            new Parameters.ParametersParameterComponent().setName("issues").setResource(oo));
        unknown.addParameter(new Parameters.ParametersParameterComponent().setName("message")
            .setValue(new StringType(messageText)));
        unknown.addParameter(new Parameters.ParametersParameterComponent().setName("result")
            .setValue(new BooleanType(false)));
        if (systemUri != null) {
          unknown.addParameter(new Parameters.ParametersParameterComponent().setName("system")
              .setValue(new UriType(systemUri)));
        }
        return unknown;
      }
    }

    // Undefined reserved codes accept any display (result true; preferred =
    // default display)
    final boolean reservedUndefined = concept != null && concept.getAttributes() != null
        && "true".equals(concept.getAttributes().get("fhirReservedUndefined"));
    final String providedDisplay = display == null ? null : display.getValue();
    final Parameters parameters;
    if (reservedUndefined) {
      parameters = FhirUtilityR4.toR4ValidateCode(FhirUtilityR4.toR4(terminology), concept, null,
          lenientDisplay, displayLanguage == null ? null : displayLanguage.getValue(),
          issuePathRoot);
      if (providedDisplay != null && !providedDisplay.isEmpty()
          && !providedDisplay.equals(concept.getName())) {
        // informational: display not fixed without useSupplement
        final String messageText = providedDisplay + "|" + concept.getName();
        final OperationOutcome oo = new OperationOutcome();
        final OperationOutcome.OperationOutcomeIssueComponent issue =
            new OperationOutcome.OperationOutcomeIssueComponent();
        issue.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
        issue.setCode(OperationOutcome.IssueType.INVALID);
        issue.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
            .setCode("invalid-display");
        issue.getDetails().setText(messageText);
        issue.addExpression(fromCoding ? "Coding.display" : "display");
        oo.addIssue(issue);
        // insert issues/message before result
        int resultIdx = -1;
        for (int i = 0; i < parameters.getParameter().size(); i++) {
          if ("result".equals(parameters.getParameter().get(i).getName())) {
            resultIdx = i;
            break;
          }
        }
        final Parameters.ParametersParameterComponent issuesParam =
            new Parameters.ParametersParameterComponent().setName("issues").setResource(oo);
        final Parameters.ParametersParameterComponent messageParam =
            new Parameters.ParametersParameterComponent().setName("message")
                .setValue(new StringType(messageText));
        if (resultIdx >= 0) {
          parameters.getParameter().add(resultIdx, messageParam);
          parameters.getParameter().add(resultIdx, issuesParam);
        } else {
          parameters.addParameter(issuesParam);
          parameters.addParameter(messageParam);
        }
      }
    } else {
      final boolean localExtensionCodes = concept != null && concept.getAttributes() != null
          && "true".equals(concept.getAttributes().get("fhirExtensionCodesLocal"));
      parameters = FhirUtilityR4.toR4ValidateCode(FhirUtilityR4.toR4(terminology), concept,
          providedDisplay, lenientDisplay || localExtensionCodes,
          displayLanguage == null ? null : displayLanguage.getValue(), issuePathRoot);
    }
    if (terminology != null && terminology.getVersion() != null
        && !terminology.getVersion().isEmpty()) {
      boolean hasVersion = false;
      for (final Parameters.ParametersParameterComponent p : parameters.getParameter()) {
        if ("version".equals(p.getName())) {
          hasVersion = true;
          break;
        }
      }
      if (!hasVersion) {
        final String fhirVersion = terminology.getAttributes() == null ? null
            : terminology.getAttributes().get("fhirVersion");
        parameters.addParameter(new Parameters.ParametersParameterComponent().setName("version")
            .setValue(new StringType(fhirVersion != null && !fhirVersion.isEmpty() ? fhirVersion
                : terminology.getVersion())));
      }
    }
    return parameters;
  }

  /**
   * Subsumes helper.
   *
   * @param id the id
   * @param system the system
   * @param version the version
   * @param codeAParam the code A param
   * @param codeBParam the code B param
   * @param codingA the coding A
   * @param codingB the coding B
   * @return the parameters
   * @throws Exception the exception
   */
  private Parameters subsumesHelper(final IdType id, final UriType system, final StringType version,
    final CodeType codeAParam, final CodeType codeBParam, final Coding codingA,
    final Coding codingB) throws Exception {
    // system may come from codingA/codingB when the system parameter is omitted
    final boolean hasCodingSystem =
        (codingA != null && codingA.hasSystem()) || (codingB != null && codingB.hasSystem());
    if (id == null && system == null && !hasCodingSystem) {
      throw FhirUtilityR4.txIssue(
          "One of id or system parameters must be supplied for the $subsumes operation.",
          IssueType.INVALID, "invalid-data", HttpServletResponse.SC_BAD_REQUEST, null);
    }

    FhirUtilityR4.requireExactlyOneOf("codeA", codeAParam, "codingA", codingA);
    FhirUtilityR4.requireExactlyOneOf("codeB", codeBParam, "codingB", codingB);

    final Terminology terminologyA = FhirUtilityR4.getTerminology(searchService, id, codeAParam,
        "system", system, version, codingA);
    final Terminology terminologyB = FhirUtilityR4.getTerminology(searchService, id, codeBParam,
        "system", system, version, codingB);

    if (terminologyA == null && terminologyB == null) {
      throw FhirUtilityR4.txIssue("Unable to determine code system for $subsumes operation.",
          IssueType.INVALID, "invalid-data", HttpServletResponse.SC_BAD_REQUEST, null);
    }

    Terminology terminology = terminologyB;
    if (terminologyA == null) {
      terminology = terminologyB;
    } else if (terminologyB == null) {
      terminology = terminologyA;
    } else if (!terminologyA.getId().equals(terminologyB.getId())) {
      throw FhirUtilityR4.txIssue("Incompatable code system A/B for $subsumes operation.",
          IssueType.INVALID, "invalid-data", HttpServletResponse.SC_BAD_REQUEST, null);
    }

    final String codeA = FhirUtilityR4.getCode(codeAParam, codingA);
    final String codeB = FhirUtilityR4.getCode(codeBParam, codingB);

    final Concept conceptA = TerminologyUtility.getConcept(searchService, terminology, codeA);
    if (conceptA == null) {
      throw FhirUtilityR4.txIssue("Unknown code " + codeA + " in " + terminology.getUri(),
          OperationOutcome.IssueType.CODEINVALID, "invalid-code",
          HttpServletResponse.SC_BAD_REQUEST, codingA != null ? "codingA" : "codeA");
    }
    final Concept conceptB = TerminologyUtility.getConcept(searchService, terminology, codeB);
    if (conceptB == null) {
      throw FhirUtilityR4.txIssue("Unknown code " + codeB + " in " + terminology.getUri(),
          OperationOutcome.IssueType.CODEINVALID, "invalid-code",
          HttpServletResponse.SC_BAD_REQUEST, codingB != null ? "codingB" : "codeB");
    }

    // equivalent http://hl7.org/fhir/concept-subsumption-outcome Equivalent
    // subsumes http://hl7.org/fhir/concept-subsumption-outcome Subsumes
    // subsumed-by http://hl7.org/fhir/concept-subsumption-outcome Subsumed-By
    // not-subsumed http://hl7.org/fhir/concept-subsumption-outcome Not-Subsumed
    if (codeA.equals(codeB)) {
      return FhirUtilityR4.toR4Subsumes("equivalent", terminology);
    }

    // If A is an ancestor of b
    if (TerminologyUtility.getAncestorCodes(searchService, conceptB).contains(conceptA.getCode())) {
      return FhirUtilityR4.toR4Subsumes("subsumes", terminology);
    } else if (TerminologyUtility.getAncestorCodes(searchService, conceptA)
        .contains(conceptB.getCode())) {
      return FhirUtilityR4.toR4Subsumes("subsumed-by", terminology);
    }
    return FhirUtilityR4.toR4Subsumes("not-subsumed", terminology);
  }

  /**
   * Create a new CodeSystem resource.
   *
   * @param bytes the bytes
   * @return the method outcome (as required by HAPI)
   * @throws Exception the exception
   */
  @Create
  @Write
  public MethodOutcome createCodeSystem(@ResourceParam final byte[] bytes) throws Exception {

    try {
      logger.info("Create code system R4");

      // Write to a file so we can re-open streams against it
      final File file = File.createTempFile("tmp", ".json");
      FileUtils.writeByteArrayToFile(file, bytes);

      // Use existing loader utility
      final CodeSystem codeSystem = CodeSystemLoaderUtil.loadCodeSystem(searchService, file,
          enablePostLoadComputations.isEnabled(), CodeSystem.class, new DefaultProgressListener(),
          null, markLatestRunner);

      FileUtils.delete(file);

      // Return success
      final MethodOutcome out = new MethodOutcome();
      final IdType id = new IdType("CodeSystem", codeSystem.getId());
      out.setId(id);
      out.setResource(codeSystem);
      out.setCreated(true);

      final OperationOutcome outcome = new OperationOutcome();
      outcome.addIssue().setSeverity(OperationOutcome.IssueSeverity.INFORMATION)
          .setCode(OperationOutcome.IssueType.INFORMATIONAL)
          .setDiagnostics("CodeSystem created = " + codeSystem.getId());
      out.setOperationOutcome(outcome);

      FhirUtility.clearCaches();
      CodeSystemLookupCache.clear();
      return out;

    } catch (FHIRServerResponseException fe) {
      logger.error("Unexpected error creating code system", fe);
      throw fe;
    } catch (final Exception e) {
      logger.error("Unexpected error creating code system", e);
      throw FhirUtilityR4.exception("Failed to create code system: " + e.getMessage(),
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Deletes the code system.
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @throws Exception the exception
   */
  @Delete
  @Write
  public void deleteCodeSystem(final HttpServletRequest request,
    final ServletRequestDetails details, @IdParam final IdType id) throws Exception {

    try {
      if (id == null || id.getIdPart() == null) {
        throw FhirUtilityR4.exception("Code system ID required for delete", IssueType.INVALID,
            HttpServletResponse.SC_BAD_REQUEST);
      }

      logger.info("Delete code system with ID: {}", id.getIdPart());

      final Terminology terminology = searchService.get(id.getIdPart(), Terminology.class);
      if (terminology == null) {
        throw FhirUtilityR4.exception("Code system not found = " + id.getIdPart(),
            IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
      }

      CodeSystemMetadataLookupUtility.clearCacheForTerminology(terminology.getId());
      FhirUtility.clearCaches();
      CodeSystemLookupCache.clear();
      TerminologyUtility.removeTerminology(searchService, terminology.getId());

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected error deleting code system", e);
      throw FhirUtilityR4.exception("Failed to delete code system: " + e.getMessage(),
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Resolves lookup {@code property} params. {@code *} means return all
   * properties (null filter).
   *
   * @param properties the requested properties
   * @return null for all properties, otherwise the requested codes
   */
  private static Set<String> normalizeLookupProperties(final Set<CodeType> properties) {
    if (properties == null) {
      return null;
    }
    final Set<String> propertySet =
        properties.stream().map(CodeType::getValue).collect(Collectors.toSet());
    if (propertySet.contains("*")) {
      return null;
    }
    return propertySet;
  }

  /**
   * Batch validate one code system.
   *
   * @param request the request
   * @param response the response
   * @param details the details
   * @param topUrl the top url
   * @param topVersion the top version
   * @param topLenient the top lenient
   * @param topDisplayLanguage the top display language
   * @param topUseSupplement the top use supplement
   * @param entry the entry
   * @return the org.hl 7 .fhir.r 4 .model. resource
   */
  private org.hl7.fhir.r4.model.Resource batchValidateOneCodeSystem(
    final HttpServletRequest request, final HttpServletResponse response,
    final ServletRequestDetails details, final UriType topUrl, final StringType topVersion,
    final BooleanType topLenient, final CodeType topDisplayLanguage,
    final List<CanonicalType> topUseSupplement, final Parameters entry) {
    final CodeType code = batchParamCode(entry, "code");
    final Coding coding = batchParamCoding(entry, "coding");
    final CodeableConcept codeableConcept = batchParamCodeableConcept(entry, "codeableConcept");
    if (code == null && coding == null && codeableConcept == null) {
      return batchMissingCodeOutcome(
          "Unable to find code to validate (looked for coding | codeableConcept | code in parameters)");
    }
    final UriType url = batchFirstUri(batchParamUri(entry, "url"), topUrl);
    final StringType version = batchFirstString(batchParamString(entry, "version"), topVersion);
    final BooleanType lenient =
        batchFirstBoolean(batchParamBoolean(entry, "lenient-display-validation"), topLenient);
    final CodeType displayLanguage =
        batchFirstCode(batchParamCode(entry, "displayLanguage"), topDisplayLanguage);
    final List<CanonicalType> useSupplement = batchMergeCanonicals(entry, topUseSupplement);
    final StringType display = batchParamString(entry, "display");
    try {
      return validateCodeImplicit(request, response, details, url, code, version, display, coding,
          codeableConcept, lenient, useSupplement, displayLanguage);
    } catch (final FHIRServerResponseException e) {
      final String systemUri = resolveBatchSystemUri(url, coding, codeableConcept);
      if (isUnknownCodeSystemException(e) && systemUri != null) {
        final String codeStr = code != null ? code.getValue()
            : (coding != null ? coding.getCode()
                : (codeableConcept != null && codeableConcept.hasCoding()
                    ? codeableConcept.getCodingFirstRep().getCode() : null));
        return buildCsUnknownCodeSystemParameters(codeStr, systemUri, coding != null);
      }
      if (e.getOperationOutcome() instanceof OperationOutcome) {
        return (OperationOutcome) e.getOperationOutcome();
      }
      return batchMissingCodeOutcome(e.getMessage());
    } catch (final Exception e) {
      logger.error("Unexpected batch validate error", e);
      return batchMissingCodeOutcome("Failed to validate code");
    }
  }

  /**
   * Checks if is unknown code system exception.
   *
   * @param e the e
   * @return true, if is unknown code system exception
   */
  private static boolean isUnknownCodeSystemException(final FHIRServerResponseException e) {
    if (e == null) {
      return false;
    }
    final String message = e.getMessage() == null ? "" : e.getMessage();
    return e.getStatusCode() == HttpServletResponse.SC_NOT_FOUND
        || message.toLowerCase(Locale.ROOT).contains("code system not found");
  }

  /**
   * Resolve batch system uri.
   *
   * @param url the url
   * @param coding the coding
   * @param codeableConcept the codeable concept
   * @return the string
   */
  private static String resolveBatchSystemUri(final UriType url, final Coding coding,
    final CodeableConcept codeableConcept) {
    if (url != null && !url.isEmpty()) {
      return url.getValue();
    }
    if (coding != null && coding.hasSystem()) {
      return coding.getSystem();
    }
    if (codeableConcept != null && codeableConcept.hasCoding()
        && codeableConcept.getCodingFirstRep().hasSystem()) {
      return codeableConcept.getCodingFirstRep().getSystem();
    }
    return null;
  }

  /**
   * Builds the cs unknown code system parameters.
   *
   * @param code the code
   * @param systemUri the system uri
   * @param fromCoding the from coding
   * @return the parameters
   */
  private static Parameters buildCsUnknownCodeSystemParameters(final String code,
    final String systemUri, final boolean fromCoding) {
    final Parameters parameters = new Parameters();
    if (code != null) {
      parameters.addParameter().setName("code").setValue(new CodeType(code));
    }
    final OperationOutcome oo = new OperationOutcome();
    final OperationOutcome.OperationOutcomeIssueComponent issue =
        new OperationOutcome.OperationOutcomeIssueComponent();
    issue.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    issue.setCode(OperationOutcome.IssueType.NOTFOUND);
    issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("not-found");
    issue.getDetails().setText("A definition for CodeSystem '" + systemUri
        + "' could not be found, so the code cannot be validated");
    final String path = fromCoding ? "Coding.system" : "system";
    issue.addExpression(path);
    issue.addLocation(path);
    oo.addIssue(issue);
    parameters.addParameter().setName("issues").setResource(oo);
    parameters.addParameter().setName("message")
        .setValue(new StringType("A definition for CodeSystem '" + systemUri
            + "' could not be found, so the code cannot be validated"));
    parameters.addParameter().setName("result").setValue(new BooleanType(false));
    parameters.addParameter().setName("system").setValue(new UriType(systemUri));
    parameters.addParameter().setName("x-caused-by-unknown-system")
        .setValue(new CanonicalType(systemUri));
    return parameters;
  }

  /**
   * Batch validation entries.
   *
   * @param input the input
   * @return the list
   */
  private static List<Parameters> batchValidationEntries(final Parameters input) {
    final List<Parameters> entries = new ArrayList<>();
    if (input == null) {
      return entries;
    }
    for (final Parameters.ParametersParameterComponent parameter : input.getParameter()) {
      if ("validation".equals(parameter.getName())
          && parameter.getResource() instanceof Parameters) {
        entries.add((Parameters) parameter.getResource());
      }
    }
    return entries;
  }

  /**
   * Batch param uri.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the uri type
   */
  private static UriType batchParamUri(final Parameters parameters, final String name) {
    final Parameters.ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !parameter.hasValue()) {
      return null;
    }
    if (parameter.getValue() instanceof UriType) {
      return (UriType) parameter.getValue();
    }
    return new UriType(parameter.getValue().primitiveValue());
  }

  /**
   * Batch param string.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the string type
   */
  private static StringType batchParamString(final Parameters parameters, final String name) {
    final Parameters.ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !parameter.hasValue()) {
      return null;
    }
    if (parameter.getValue() instanceof StringType) {
      return (StringType) parameter.getValue();
    }
    return new StringType(parameter.getValue().primitiveValue());
  }

  /**
   * Batch param boolean.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the boolean type
   */
  private static BooleanType batchParamBoolean(final Parameters parameters, final String name) {
    final Parameters.ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !parameter.hasValue()) {
      return null;
    }
    if (parameter.getValue() instanceof BooleanType) {
      return (BooleanType) parameter.getValue();
    }
    return new BooleanType(parameter.getValue().primitiveValue());
  }

  /**
   * Batch param code.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the code type
   */
  private static CodeType batchParamCode(final Parameters parameters, final String name) {
    final Parameters.ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !parameter.hasValue()) {
      return null;
    }
    if (parameter.getValue() instanceof CodeType) {
      return (CodeType) parameter.getValue();
    }
    return new CodeType(parameter.getValue().primitiveValue());
  }

  /**
   * Batch param coding.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the coding
   */
  private static Coding batchParamCoding(final Parameters parameters, final String name) {
    final Parameters.ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !(parameter.getValue() instanceof Coding)) {
      return null;
    }
    return (Coding) parameter.getValue();
  }

  /**
   * Batch param codeable concept.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the codeable concept
   */
  private static CodeableConcept batchParamCodeableConcept(final Parameters parameters,
    final String name) {
    final Parameters.ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !(parameter.getValue() instanceof CodeableConcept)) {
      return null;
    }
    return (CodeableConcept) parameter.getValue();
  }

  /**
   * Batch param canonicals.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the list
   */
  private static List<CanonicalType> batchParamCanonicals(final Parameters parameters,
    final String name) {
    final List<CanonicalType> values = new ArrayList<>();
    if (parameters == null) {
      return values;
    }
    for (final Parameters.ParametersParameterComponent parameter : parameters.getParameter()) {
      if (!name.equals(parameter.getName()) || !parameter.hasValue()) {
        continue;
      }
      if (parameter.getValue() instanceof CanonicalType) {
        values.add((CanonicalType) parameter.getValue());
      } else {
        values.add(new CanonicalType(parameter.getValue().primitiveValue()));
      }
    }
    return values;
  }

  /**
   * Batch merge canonicals.
   *
   * @param entry the entry
   * @param top the top
   * @return the list
   */
  private static List<CanonicalType> batchMergeCanonicals(final Parameters entry,
    final List<CanonicalType> top) {
    final List<CanonicalType> fromEntry = batchParamCanonicals(entry, "useSupplement");
    if (!fromEntry.isEmpty()) {
      return fromEntry;
    }
    return top;
  }

  /**
   * Batch find param.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the parameters. parameters parameter component
   */
  private static Parameters.ParametersParameterComponent batchFindParam(final Parameters parameters,
    final String name) {
    if (parameters == null || name == null) {
      return null;
    }
    for (final Parameters.ParametersParameterComponent parameter : parameters.getParameter()) {
      if (name.equals(parameter.getName())) {
        return parameter;
      }
    }
    return null;
  }

  /**
   * Batch first uri.
   *
   * @param preferred the preferred
   * @param fallback the fallback
   * @return the uri type
   */
  private static UriType batchFirstUri(final UriType preferred, final UriType fallback) {
    return preferred != null && !preferred.isEmpty() ? preferred : fallback;
  }

  /**
   * Batch first string.
   *
   * @param preferred the preferred
   * @param fallback the fallback
   * @return the string type
   */
  private static StringType batchFirstString(final StringType preferred,
    final StringType fallback) {
    return preferred != null && !preferred.isEmpty() ? preferred : fallback;
  }

  /**
   * Batch first boolean.
   *
   * @param preferred the preferred
   * @param fallback the fallback
   * @return the boolean type
   */
  private static BooleanType batchFirstBoolean(final BooleanType preferred,
    final BooleanType fallback) {
    return preferred != null ? preferred : fallback;
  }

  /**
   * Batch first code.
   *
   * @param preferred the preferred
   * @param fallback the fallback
   * @return the code type
   */
  private static CodeType batchFirstCode(final CodeType preferred, final CodeType fallback) {
    return preferred != null && !preferred.isEmpty() ? preferred : fallback;
  }

  /**
   * Batch missing code outcome.
   *
   * @param text the text
   * @return the operation outcome
   */
  private static OperationOutcome batchMissingCodeOutcome(final String text) {
    final OperationOutcome outcome = new OperationOutcome();
    final OperationOutcome.OperationOutcomeIssueComponent issue =
        new OperationOutcome.OperationOutcomeIssueComponent();
    issue.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    issue.setCode(OperationOutcome.IssueType.INVALID);
    issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("invalid-data");
    issue.getDetails().setText(text);
    outcome.addIssue(issue);
    return outcome;
  }

  /**
   * Gets the resource type.
   *
   * @return the resource type
   */
  /* see superclass */
  @Override
  public Class<CodeSystem> getResourceType() {
    return CodeSystem.class;
  }
}
