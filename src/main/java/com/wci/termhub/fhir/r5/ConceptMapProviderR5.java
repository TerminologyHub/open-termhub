/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.fhir.r5;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.io.FileUtils;
import org.hl7.fhir.r5.model.BooleanType;
import org.hl7.fhir.r5.model.Bundle;
import org.hl7.fhir.r5.model.CanonicalType;
import org.hl7.fhir.r5.model.CodeType;
import org.hl7.fhir.r5.model.CodeableConcept;
import org.hl7.fhir.r5.model.Coding;
import org.hl7.fhir.r5.model.ConceptMap;
import org.hl7.fhir.r5.model.IdType;
import org.hl7.fhir.r5.model.OperationOutcome;
import org.hl7.fhir.r5.model.OperationOutcome.IssueType;
import org.hl7.fhir.r5.model.Parameters;
import org.hl7.fhir.r5.model.Parameters.ParametersParameterComponent;
import org.hl7.fhir.r5.model.StringType;
import org.hl7.fhir.r5.model.UriType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.algo.MarkLatestRunner;
import com.wci.termhub.app.ServerModeUtility;
import com.wci.termhub.fhir.rest.r5.FhirUtilityR5;
import com.wci.termhub.fhir.util.ConceptMapGetCache;
import com.wci.termhub.fhir.util.FHIRServerResponseException;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.lucene.eventing.Write;
import com.wci.termhub.model.ConceptRef;
import com.wci.termhub.model.Mapping;
import com.wci.termhub.model.Mapset;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.ConceptMapLoaderUtil;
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
import ca.uhn.fhir.rest.param.NumberParam;
import ca.uhn.fhir.rest.param.StringParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.param.UriParam;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The ConceptMap provider.
 */
@Component
public class ConceptMapProviderR5 implements IResourceProvider {

  /** The logger. */
  private static Logger logger = LoggerFactory.getLogger(ConceptMapProviderR5.class);

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /** The mark latest runner. */
  @Autowired
  private MarkLatestRunner markLatestRunner;

  /**
   * Gets the concept map.
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @return the concept map
   * @throws Exception the exception
   */
  @SuppressWarnings("null")
  @Read(version = true)
  public ConceptMap getConceptMap(final HttpServletRequest request,
    final ServletRequestDetails details, @IdParam final IdType id) throws Exception {

    try {
      if (id == null) {
        throw FhirUtilityR5.exception("Concept map id is required", IssueType.REQUIRED,
            HttpServletResponse.SC_BAD_REQUEST);
      }
      if (id.hasVersionIdPart() && !"1".equals(id.getVersionIdPart())) {
        throw FhirUtilityR5.exception("Concept map " + id.getIdPart()
            + " exists but does not have history version " + id.getVersionIdPart(),
            IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
      }
      if (logger.isDebugEnabled()) {
        logger.debug("Getting concept map with id = {}", id);
      }
      final String requestedId = id.getIdPart();
      final String cacheKey = ConceptMapGetCache.buildKey(FhirVersionEnum.R5, requestedId);
      return ConceptMapGetCache.getOrLoadR5(cacheKey, () -> {
        final Mapset mapset = FhirUtility.findMapsetByIdOrCode(searchService, requestedId);
        if (mapset == null) {
          logger.warn("No concept map found matching id={}", id);
          throw FhirUtilityR5.exception(
              "Concept map not found = " + (id == null ? "null" : requestedId), IssueType.NOTFOUND,
              HttpServletResponse.SC_NOT_FOUND);
        }

        final SearchParameters params = new SearchParameters(
            StringUtility.composeQuery("AND",
                "mapset.abbreviation:" + StringUtility.escapeQuery(mapset.getAbbreviation()),
                "mapset.publisher:" + StringUtility.escapeQuery(mapset.getPublisher()),
                "mapset.version:" + StringUtility.escapeQuery(mapset.getVersion())),
            null, 100000, null, null);
        final List<Mapping> mappings = searchService.find(params, Mapping.class).getItems();
        return FhirUtilityR5.toR5(mapset, mappings, resolveContactTerminology(mapset));
      });

    } catch (final FHIRServerResponseException e) {
      logger.error("FHIR Server Response Exception", e);
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR5.exception("Failed to load concept map",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Find concept maps.
   *
   * <pre>
   * Parameters for all resources
   *   used: _id
   *   not used: _content, _filter, _has, _in, _language, _lastUpdated,
   *             _list, _profile, _query, _security, _source, _tag, _text, _type
   * https://hl7.org/fhir/R5/conceptmap.html (see Search Parameters)
   * The following parameters in the registry are not used
   * &#64;OptionalParam(name="context") TokenParam context,
   * &#64;OptionalParam(name="context-quantity") QuantityParam contextQuantity,
   * &#64;OptionalParam(name="context-type") String contextType,
   * &#64;OptionalParam(name="context-type-quantity") QuantityParam contextTypeQuantity,
   * &#64;OptionalParam(name="context-type-value") String contextTypeValue,
   * &#64;OptionalParam(name="date") DateParam date,
   * &#64;OptionalParam(name="dependsOn") String dependsOn,
   * &#64;OptionalParam(name="identifier") StringParam identifier,
   * &#64;OptionalParam(name="jurisdiction") StringParam jurisdiction,
   * &#64;OptionalParam(name="other") ReferenceParam other,
   * &#64;OptionalParam(name="product") String product,
   * &#64;OptionalParam(name="source") ReferenceParam source,
   * &#64;OptionalParam(name="source-code") TokenParam sourceCode,
   * &#64;OptionalParam(name="source-uri") ReferenceParam sourceUri,
   * &#64;OptionalParam(name="status") String status,
   * &#64;OptionalParam(name="target") ReferenceParam target,
   * &#64;OptionalParam(name="target-code") TokenParam targetCode,
   * &#64;OptionalParam(name="target-system") UriParam targetSystem,
   * &#64;OptionalParam(name="target-uri") ReferenceParam targetUri,
   * </pre>
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @param date the date
   * @param description the description
   * @param identifier the identifier
   * @param name the name
   * @param publisher the publisher
   * @param sourceSystem the source system
   * @param sourceCode the source code
   * @param sourceScopeUri the source scope uri
   * @param targetCode the target code
   * @param targetSystem the target system
   * @param targetScopeUri the target scope uri
   * @param title the title
   * @param url the url
   * @param version the version
   * @param count the count
   * @param offset the offset
   * @return the list
   * @throws Exception the exception
   */
  @Search
  public Bundle findConceptMaps(final HttpServletRequest request,
    final ServletRequestDetails details, @OptionalParam(name = "_id") final TokenParam id,
    @OptionalParam(name = "date") final StringParam date,
    @OptionalParam(name = "description") final StringParam description,
    @OptionalParam(name = "identifier") final StringParam identifier,
    @OptionalParam(name = "name") final StringParam name,
    @OptionalParam(name = "publisher") final StringParam publisher,
    @OptionalParam(name = "source-group-system") final UriParam sourceSystem,
    @OptionalParam(name = "source-code") final TokenParam sourceCode,
    @OptionalParam(name = "source-scope-uri") final UriParam sourceScopeUri,
    @OptionalParam(name = "target-code") final TokenParam targetCode,
    @OptionalParam(name = "target-group-system") final UriParam targetSystem,
    @OptionalParam(name = "target-scope-uri") final UriParam targetScopeUri,
    @OptionalParam(name = "title") final StringParam title,
    @OptionalParam(name = "url") final UriType url,
    @OptionalParam(name = "version") final StringParam version,
    @Description(shortDefinition = "Number of entries to return")
    @OptionalParam(name = "_count") final NumberParam count,
    @Description(shortDefinition = "Start offset, used when reading a next page")
    @OptionalParam(name = "_offset") final NumberParam offset) throws Exception {

    try {

      FhirUtilityR5.notSupportedSearchParams(request);

      // Get all mapsets and then restrict
      final List<ConceptMap> candidates = findCandidates();
      final List<ConceptMap> list = new ArrayList<>();
      for (final ConceptMap cm : candidates) {
        // Skip non-matching
        if ((id != null && !FhirUtility.matchesIdOrCode(id.getValue(), cm.getId(),
            cm.hasIdentifier() ? cm.getIdentifierFirstRep().getValue() : null))
            || (url != null && !url.getValue().equals(cm.getUrl()))) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP id/url mismatch");
          }
          continue;
        }
        if (identifier != null && (!cm.hasIdentifier()
            || !FhirUtility.compareString(identifier, cm.getIdentifierFirstRep().getValue()))) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP identifier mismatch");
          }
          continue;
        }
        if (description != null && !FhirUtility.compareString(description, cm.getDescription())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP description mismatch = {}", cm.getDescription());
          }
          continue;
        }
        if (name != null && !FhirUtility.compareString(name, cm.getName())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP name mismatch = {}", cm.getName());
          }
          continue;
        }
        if (publisher != null && !FhirUtility.compareString(publisher, cm.getPublisher())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP publisher mismatch = {}", cm.getPublisher());
          }
          continue;
        }
        if (title != null && !FhirUtility.compareString(title, cm.getTitle())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP title mismatch = {}", cm.getTitle());
          }
          continue;
        }

        // For sourceSystem and targetSystem
        // Match https://loinc.org to https://loinc.org/vs
        // Match https://snomed.info/sct to https://snomed.info/sct?fhir_vs

        // Check source system
        if (sourceSystem != null) {
          if (logger.isDebugEnabled()) {
            logger.debug("Checking sourceSystem match: expected={}, actual={}",
                sourceSystem.getValue(),
                cm.getSourceScope() != null ? ((UriType) cm.getSourceScope()).getValue() : "null");
          }

          if (cm.getSourceScope() == null || ((UriType) cm.getSourceScope()).getValue() == null
              || !((UriType) cm.getSourceScope()).getValue().startsWith(sourceSystem.getValue())) {
            if (logger.isDebugEnabled()) {
              logger.debug("  SKIP sourceSystem mismatch = {}", sourceSystem.getValue());
            }
            continue;
          }
        }

        // Check target system
        if (targetSystem != null) {
          if (logger.isDebugEnabled()) {
            logger.debug("Checking targetSystem match: expected={}, actual={}",
                targetSystem.getValue(),
                cm.getTargetScope() != null ? ((UriType) cm.getTargetScope()).getValue() : "null");
          }

          if (cm.getTargetScope() == null || ((UriType) cm.getTargetScope()).getValue() == null
              || !((UriType) cm.getTargetScope()).getValue().startsWith(targetSystem.getValue())) {
            if (logger.isDebugEnabled()) {
              logger.debug("  SKIP targetSystem mismatch = {}", targetSystem.getValue());
            }
            continue;
          }
        }

        // Check version
        if (version != null && !version.getValue().equals(cm.getVersion())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP version mismatch: expected={}, actual={}", version.getValue(),
                cm.getVersion());
          }
          continue;
        }

        list.add(cm);
        if (logger.isDebugEnabled()) {
          logger.debug("  ADDED to results");
        }
      }

      // Sort and return
      final List<ConceptMap> list2 = list.stream()
          .sorted((a, b) -> a.getUrl().compareTo(b.getUrl())).collect(Collectors.toList());
      if (logger.isDebugEnabled()) {
        logger.debug("Returning bundle with {} concept maps", list2.size());
      }
      return FhirUtilityR5.makeBundle(request, list2, count, offset);

    } catch (final Exception e) {
      logger.error("Unexpected error finding concept maps", e);
      throw FhirUtilityR5.exception("Failed to find concept maps", IssueType.EXCEPTION,
          HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Perform the lookup in the instance map.
   *
   * <pre>
   * Parameters for all resources
   *   used: _id
   *   not used: _content, _filter, _has, _in, _language, _lastUpdated,
   *             _list, _profile, _query, _security, _source, _tag, _text, _type
   * https://hl7.org/fhir/R5/conceptmap-operation-translate.html
   * The following parameters in the operation are not used
   * &#64;OptionalParam(name="dependency") TokenParam dependency,
   * &#64;OperationParam(name = "conceptMap") ConceptMap conceptMap,
   * &#64;OperationParam(name = "conceptMapVersion") String conceptMapVersion,
   * &#64;OperationParam(name = "source") UriType source,
   * &#64;OperationParam(name = "target") String target,
   * &#64;OperationParam(name = "reverse") BooleanType reverse
   * </pre>
   *
   * @param request the request
   * @param response the response
   * @param details the details
   * @param id the id
   * @param url the url
   * @param conceptMapVersion the concept map version
   * @param code the code
   * @param sourceCode the source code
   * @param system the system
   * @param sourceSystemParam the source system
   * @param sourceVersion the version
   * @param sourceScope the source scope
   * @param coding the coding
   * @param sourceCoding the source coding
   * @param codeableConcept the codeable concept
   * @param sourceCodeableConcept the source codeable concept
   * @param targetCode the target code
   * @param targetCoding the target coding
   * @param targetScope the target scope
   * @param targetSystemCamel the target system (targetSystem)
   * @param targetSystemLower the target system (targetsystem)
   * @param reverse the reverse
   * @return the parameters
   * @throws Exception the exception
   */
  @Operation(name = "$translate", idempotent = true)
  public Parameters translateInstance(final HttpServletRequest request,
    final HttpServletResponse response, final ServletRequestDetails details,
    @IdParam final IdType id, @OperationParam(name = "url") final UriType url,
    @OperationParam(name = "conceptMapVersion") final StringType conceptMapVersion,
    @OperationParam(name = "code") final CodeType code,
    @OperationParam(name = "sourceCode") final CodeType sourceCode,
    @OperationParam(name = "system") final UriType system,
    @OperationParam(name = "sourceSystem") final UriType sourceSystemParam,
    @OperationParam(name = "version") final StringType sourceVersion,
    @OperationParam(name = "sourceScope") final UriType sourceScope,
    @OperationParam(name = "coding") final Coding coding,
    @OperationParam(name = "sourceCoding") final Coding sourceCoding,
    @OperationParam(name = "codeableConcept") final CodeableConcept codeableConcept,
    @OperationParam(name = "sourceCodeableConcept") final CodeableConcept sourceCodeableConcept,
    @OperationParam(name = "targetCode") final CodeType targetCode,
    @OperationParam(name = "targetCoding") final Coding targetCoding,
    @OperationParam(name = "targetScope") final UriType targetScope,
    @OperationParam(name = "targetSystem") final UriType targetSystemCamel,
    @OperationParam(name = "targetsystem") final UriType targetSystemLower,
    @OperationParam(name = "reverse") final BooleanType reverse) throws Exception {

    if (reverse != null && Boolean.TRUE.equals(reverse.getValue())) {
      throw FhirUtilityR5.txIssue(
          "The 'reverse' parameter is not defined in R5: name the target concept with "
              + "targetCode, targetCoding or targetCodeableConcept instead",
          IssueType.NOTSUPPORTED, "not-supported", HttpServletResponse.SC_BAD_REQUEST, null);
    }

    final CodeType effectiveSourceCode = code != null ? code : sourceCode;
    final Coding effectiveSourceCoding = coding != null ? coding : sourceCoding;
    final CodeableConcept effectiveSourceCc =
        codeableConcept != null ? codeableConcept : sourceCodeableConcept;
    UriType effectiveSystem = system != null ? system : sourceSystemParam;
    if (effectiveSystem == null && effectiveSourceCoding != null
        && effectiveSourceCoding.hasSystem()) {
      effectiveSystem = new UriType(effectiveSourceCoding.getSystem());
    }
    if (effectiveSystem == null && effectiveSourceCc != null && effectiveSourceCc.hasCoding()
        && effectiveSourceCc.getCodingFirstRep().hasSystem()) {
      effectiveSystem = new UriType(effectiveSourceCc.getCodingFirstRep().getSystem());
    }
    final UriType targetSystem =
        targetSystemCamel != null ? targetSystemCamel : targetSystemLower;

    FhirUtilityR5.requireExactlyOneOf("sourceCode", effectiveSourceCode, "sourceCoding",
        effectiveSourceCoding, "sourceCodeableConcept", effectiveSourceCc, "targetCode", targetCode,
        "targetCoding", targetCoding);
    FhirUtilityR5.mutuallyExclusive("targetScope", targetScope, "targetSystem", targetSystem);

    try {
      Coding codeCarrier = effectiveSourceCoding;
      if (codeCarrier == null && effectiveSourceCc != null && effectiveSourceCc.hasCoding()) {
        codeCarrier = effectiveSourceCc.getCodingFirstRep();
      }
      final String sourceCodeStr = FhirUtilityR5.getCode(effectiveSourceCode, codeCarrier);
      final String targetCodeStr = FhirUtilityR5.getCode(targetCode, targetCoding);

      final Terminology sourceTerminology = FhirUtilityR5.getTerminology(searchService, null,
          effectiveSourceCode, "sourceSystem", effectiveSystem, sourceVersion, codeCarrier, true);
      final Terminology targetTerminology = FhirUtilityR5.getTerminology(searchService, null,
          targetCode, "targetSystem", targetSystem, sourceVersion, targetCoding, true);

      final List<Mapset> selected =
          FhirUtility.filterTranslateMapsets(FhirUtility.lookupMapsets(searchService),
              url == null ? null : url.getValue(), id == null ? null : id.getIdPart(),
              conceptMapVersion == null ? null : conceptMapVersion.getValue(),
              effectiveSystem == null ? null : effectiveSystem.getValue(),
              sourceVersion == null ? null : sourceVersion.getValue());
      final List<ConceptMap> list =
          toTranslateConceptMaps(selected, sourceScope, targetScope, targetSystem);
      if (!list.isEmpty()) {
        final boolean reverseLookup = sourceCodeStr == null;
        return translateHelper(list, sourceTerminology, targetTerminology,
            reverseLookup ? targetCodeStr : sourceCodeStr, reverseLookup, effectiveSystem,
            targetSystem);
      }

      throw FhirUtilityR5.exception("Concept map not found = " + url, IssueType.NOTFOUND,
          HttpServletResponse.SC_NOT_FOUND);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR5.exception("Failed to translate concept map",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Perform the lookup in the implicit map.
   *
   * <pre>
   * Parameters for all resources
   *   used: _id
   *   not used: _content, _filter, _has, _in, _language, _lastUpdated,
   *             _list, _profile, _query, _security, _source, _tag, _text, _type
   * https://hl7.org/fhir/R5/conceptmap-operation-translate.html
   * The following parameters in the operation are not used
   * &#64;OptionalParam(name="dependency") TokenParam dependency,
   * &#64;OperationParam(name = "conceptMap") ConceptMap conceptMap,
   * &#64;OperationParam(name = "conceptMapVersion") String conceptMapVersion,
   * &#64;OperationParam(name = "source") UriType source,
   * &#64;OperationParam(name = "target") String target,
   * &#64;OperationParam(name = "reverse") BooleanType reverse
   * </pre>
   *
   * @param request the request
   * @param response the response
   * @param details the details
   * @param url the url
   * @param conceptMapVersion the concept map version
   * @param code the code
   * @param sourceCode the source code
   * @param system the system
   * @param sourceSystemParam the source system
   * @param sourceVersion the version
   * @param sourceScope the source scope
   * @param coding the coding
   * @param sourceCoding the source coding
   * @param codeableConcept the codeable concept
   * @param sourceCodeableConcept the source codeable concept
   * @param targetCode the target code
   * @param targetCoding the target coding
   * @param targetScope the target scope
   * @param targetSystemCamel the target system (targetSystem)
   * @param targetSystemLower the target system (targetsystem)
   * @param reverse the reverse
   * @return the parameters
   * @throws Exception the exception
   */
  @Operation(name = "$translate", idempotent = true)
  public Parameters translateImplicit(final HttpServletRequest request,
    final HttpServletResponse response, final ServletRequestDetails details,
    @OperationParam(name = "url") final UriType url,
    @OperationParam(name = "conceptMapVersion") final StringType conceptMapVersion,
    @OperationParam(name = "code") final CodeType code,
    @OperationParam(name = "sourceCode") final CodeType sourceCode,
    @OperationParam(name = "system") final UriType system,
    @OperationParam(name = "sourceSystem") final UriType sourceSystemParam,
    @OperationParam(name = "version") final StringType sourceVersion,
    @OperationParam(name = "sourceScope") final UriType sourceScope,
    @OperationParam(name = "coding") final Coding coding,
    @OperationParam(name = "sourceCoding") final Coding sourceCoding,
    @OperationParam(name = "codeableConcept") final CodeableConcept codeableConcept,
    @OperationParam(name = "sourceCodeableConcept") final CodeableConcept sourceCodeableConcept,
    @OperationParam(name = "targetCode") final CodeType targetCode,
    @OperationParam(name = "targetCoding") final Coding targetCoding,
    @OperationParam(name = "targetScope") final UriType targetScope,
    @OperationParam(name = "targetSystem") final UriType targetSystemCamel,
    @OperationParam(name = "targetsystem") final UriType targetSystemLower,
    @OperationParam(name = "reverse") final BooleanType reverse) throws Exception {

    if (reverse != null && Boolean.TRUE.equals(reverse.getValue())) {
      throw FhirUtilityR5.txIssue(
          "The 'reverse' parameter is not defined in R5: name the target concept with "
              + "targetCode, targetCoding or targetCodeableConcept instead",
          IssueType.NOTSUPPORTED, "not-supported", HttpServletResponse.SC_BAD_REQUEST, null);
    }

    final CodeType effectiveSourceCode = code != null ? code : sourceCode;
    final Coding effectiveSourceCoding = coding != null ? coding : sourceCoding;
    final CodeableConcept effectiveSourceCc =
        codeableConcept != null ? codeableConcept : sourceCodeableConcept;
    UriType effectiveSystem = system != null ? system : sourceSystemParam;
    if (effectiveSystem == null && effectiveSourceCoding != null
        && effectiveSourceCoding.hasSystem()) {
      effectiveSystem = new UriType(effectiveSourceCoding.getSystem());
    }
    if (effectiveSystem == null && effectiveSourceCc != null && effectiveSourceCc.hasCoding()
        && effectiveSourceCc.getCodingFirstRep().hasSystem()) {
      effectiveSystem = new UriType(effectiveSourceCc.getCodingFirstRep().getSystem());
    }
    final UriType targetSystem =
        targetSystemCamel != null ? targetSystemCamel : targetSystemLower;

    FhirUtilityR5.requireExactlyOneOf("sourceCode", effectiveSourceCode, "sourceCoding",
        effectiveSourceCoding, "sourceCodeableConcept", effectiveSourceCc, "targetCode", targetCode,
        "targetCoding", targetCoding);
    FhirUtilityR5.mutuallyExclusive("targetScope", targetScope, "targetSystem", targetSystem);

    try {

      Coding codeCarrier = effectiveSourceCoding;
      if (codeCarrier == null && effectiveSourceCc != null && effectiveSourceCc.hasCoding()) {
        codeCarrier = effectiveSourceCc.getCodingFirstRep();
      }
      final String sourceCodeStr = FhirUtilityR5.getCode(effectiveSourceCode, codeCarrier);
      final String targetCodeStr = FhirUtilityR5.getCode(targetCode, targetCoding);
      final Terminology sourceTerminology = FhirUtilityR5.getTerminology(searchService, null,
          effectiveSourceCode, "sourceSystem", effectiveSystem, sourceVersion, codeCarrier, true);
      final Terminology targetTerminology = FhirUtilityR5.getTerminology(searchService, null,
          targetCode, "targetSystem", targetSystem, null, targetCoding, true);

      final List<Mapset> selected = FhirUtility.filterTranslateMapsets(
          FhirUtility.lookupMapsets(searchService), url == null ? null : url.getValue(), null,
          conceptMapVersion == null ? null : conceptMapVersion.getValue(),
          effectiveSystem == null ? null : effectiveSystem.getValue(),
          sourceVersion == null ? null : sourceVersion.getValue());
      final List<ConceptMap> list =
          toTranslateConceptMaps(selected, sourceScope, targetScope, targetSystem);
      if (!list.isEmpty()) {
        final boolean reverseLookup = sourceCodeStr == null;
        return translateHelper(list, sourceTerminology, targetTerminology,
            reverseLookup ? targetCodeStr : sourceCodeStr, reverseLookup, effectiveSystem,
            targetSystem);
      }

      throw FhirUtilityR5.exception("Concept map not found = " + url, IssueType.NOTFOUND,
          HttpServletResponse.SC_NOT_FOUND);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR5.exception("Failed to translate concept map",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Deletes the concept map.
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @throws Exception the exception
   */
  @Delete
  @Write
  public void deleteConceptMap(final HttpServletRequest request,
    final ServletRequestDetails details, @IdParam final IdType id) throws Exception {

    try {
      if (id == null || id.getIdPart() == null) {
        throw FhirUtilityR5.exception("Concept Map ID required for delete", IssueType.INVALID,
            HttpServletResponse.SC_BAD_REQUEST);
      }

      logger.info("Delete concept map with ID: {}", id.getIdPart());

      final Mapset mapset = searchService.get(id.getIdPart(), Mapset.class);
      if (mapset == null) {
        throw FhirUtilityR5.exception("Concept map not found = " + id.getIdPart(),
            IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
      }

      TerminologyUtility.removeMapset(searchService, mapset.getId());
      ConceptMapGetCache.clear();

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected error deleting concept map", e);
      throw FhirUtilityR5.exception("Failed to delete concept map: " + e.getMessage(),
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /* see superclass */
  @Override
  public Class<ConceptMap> getResourceType() {
    return ConceptMap.class;
  }

  /**
   * Find candidates.
   *
   * @return the list
   * @throws Exception the exception
   */
  public List<ConceptMap> findCandidates() throws Exception {
    if (logger.isDebugEnabled()) {
      logger.info("Finding candidate concept maps from Lucene");
    }

    try {
      // Lookup and filter mapsets
      final List<ConceptMap> list = new ArrayList<>();
      for (final Mapset mapset : FhirUtility.lookupMapsets(searchService)) {
        final ConceptMap cm = FhirUtilityR5.toR5(mapset, resolveContactTerminology(mapset));
        list.add(cm);
      }
      return list;

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR5.exception("Failed to find concept maps",
          OperationOutcome.IssueType.EXCEPTION, 500);
    }
  }

  /**
   * Terminology contact for ConceptMap when {@code server.mode=regenstrief}.
   *
   * @param mapset the mapset
   * @return contact terminology, or null in basic mode
   * @throws Exception the exception
   */
  private Terminology resolveContactTerminology(final Mapset mapset) throws Exception {
    if (!ServerModeUtility.isRegenstriefImportMode()) {
      return null;
    }
    return FhirUtility.resolveRegenstriefConceptMapContactTerminology(searchService, mapset);
  }

  /**
   * Converts selected mapsets to ConceptMaps, applying source/target filters.
   *
   * @param mapsets the mapsets
   * @param sourceScope the source scope
   * @param targetScope the target scope
   * @param targetSystem the target system
   * @return the concept maps
   * @throws Exception the exception
   */
  private List<ConceptMap> toTranslateConceptMaps(final List<Mapset> mapsets,
    final UriType sourceScope, final UriType targetScope, final UriType targetSystem)
    throws Exception {
    final List<ConceptMap> list = new ArrayList<>();
    for (final Mapset mapset : mapsets) {
      final ConceptMap cm = FhirUtilityR5.toR5(mapset, resolveContactTerminology(mapset));
      if (sourceScope != null && cm.getSourceScope() != null
          && !sourceScope.getValue().equals(((UriType) cm.getSourceScope()).getValue())) {
        continue;
      }
      if (targetScope != null && cm.getTargetScope() != null
          && !targetScope.getValue().equals(((UriType) cm.getTargetScope()).getValue())) {
        continue;
      }
      if (targetSystem != null
          && !FhirUtility.matchesTranslateTargetSystem(mapset, targetSystem.getValue())) {
        continue;
      }
      list.add(cm);
    }
    return list;
  }

  /**
   * URI value from an R5 source or target scope.
   *
   * @param scope the scope
   * @return the uri, or null
   */
  private static String r5ScopeUri(final org.hl7.fhir.r5.model.DataType scope) {
    if (scope instanceof UriType) {
      return ((UriType) scope).getValue();
    }
    return null;
  }

  private Parameters translateHelper(final List<ConceptMap> maps,
    final Terminology sourceTerminology, final Terminology targetTerminology, final String code,
    final boolean reverse, final UriType sourceSystem, final UriType targetSystem)
    throws Exception {

    final Parameters parameters = new Parameters();
    final List<ParametersParameterComponent> matches = new ArrayList<>();
    final List<String> invalidTargetErrors = new ArrayList<>();
    final Set<String> usedConceptMaps = new LinkedHashSet<>();

    final Set<String> otherMapTargets = new HashSet<>();
    for (final ConceptMap map : maps) {
      final Mapset ms = FhirUtility.findMapsetByIdOrCode(searchService, map.getId());
      if (ms != null && ms.getAttributes() != null
          && "other-map".equalsIgnoreCase(ms.getAttributes().get("fhirUnmappedMode"))) {
        final String other = ms.getAttributes().get("fhirUnmappedOtherMap");
        if (!StringUtility.isEmpty(other)) {
          otherMapTargets.add(other.contains("|") ? other.substring(0, other.indexOf('|')) : other);
        }
      }
    }

    for (final ConceptMap map : maps) {
      final Mapset mapset = FhirUtility.findMapsetByIdOrCode(searchService, map.getId());
      if (mapset == null) {
        continue;
      }
      final String mapCanonical = canonical(map);
      final SearchParameters params = new SearchParameters(
          StringUtility.composeQuery("AND",
              (reverse ? "to.code:" : "from.code:") + StringUtility.escapeQuery(code),
              "mapset.abbreviation:" + StringUtility.escapeQuery(mapset.getAbbreviation()),
              "mapset.publisher:" + StringUtility.escapeQuery(mapset.getPublisher()),
              "mapset.version:" + StringUtility.escapeQuery(mapset.getVersion())),
          null, 2000, null, null);
      final List<Mapping> mappings = searchService.find(params, Mapping.class).getItems();
      boolean hadApplicableMapping = false;

      if (!mappings.isEmpty()) {
        for (final Mapping mapping : mappings) {
          final ParametersParameterComponent match = new ParametersParameterComponent();
          match.setName("match");
          if ("nomap".equalsIgnoreCase(mapping.getType())) {
            match.addPart().setName("noMap").setValue(new BooleanType(true));
            match.addPart().setName("originMap").setValue(new CanonicalType(mapCanonical));
            if (mapping.getAttributes() != null
                && mapping.getAttributes().get("sourceComment") != null) {
              match.addPart().setName("sourceComment")
                  .setValue(new StringType(mapping.getAttributes().get("sourceComment")));
            }
            addSourceConceptPart(match, mapping, reverse, sourceSystem, code, mapset);
            matches.add(match);
            hadApplicableMapping = true;
            continue;
          }
          final ConceptRef toRef = mapping.getTo();
          if (!reverse && (toRef.getCode() == null || toRef.getCode().isEmpty())) {
            continue;
          }
          final Coding concept = buildTargetCoding(map, mapset, toRef);
          match.addPart().setName("concept").setValue(concept);
          match.addPart().setName("relationship")
              .setValue(new CodeType(toR5Relationship(mapping.getType())));
          match.addPart().setName("originMap").setValue(new CanonicalType(mapCanonical));
          if (mapping.getAttributes() != null
              && mapping.getAttributes().get("sourceComment") != null) {
            match.addPart().setName("sourceComment")
                .setValue(new StringType(mapping.getAttributes().get("sourceComment")));
          }
          addSourceConceptPart(match, mapping, reverse, sourceSystem, code, mapset);
          if (mapping.getAttributes() != null
              && mapping.getAttributes().get("targetComment") != null) {
            match.addPart().setName("targetComment")
                .setValue(new StringType(mapping.getAttributes().get("targetComment")));
          }
          matches.add(match);
          hadApplicableMapping = true;
          maybeAddInvalidTargetError(invalidTargetErrors, mapset, concept);
        }
      }

      if (!reverse && !hadApplicableMapping
          && FhirUtility.isCodeInConceptMapSourceScope(searchService, mapset, code)) {
        final boolean skipUnmappedAsPrimary =
            map.getUrl() != null && otherMapTargets.contains(map.getUrl());
        if (!skipUnmappedAsPrimary) {
          applyUnmapped(matches, usedConceptMaps, invalidTargetErrors, map, mapset, mapCanonical,
              code, sourceSystem, new HashSet<>());
        }
      }
    }

    if (!matches.isEmpty()) {
      boolean anyPositive = false;
      boolean anyDisjoint = false;
      String errorSystem = null;
      String errorCode = null;
      for (final ParametersParameterComponent match : matches) {
        boolean isNoMap = false;
        boolean isDisjoint = false;
        for (final ParametersParameterComponent part : match.getPart()) {
          if ("noMap".equals(part.getName()) && part.getValue() instanceof BooleanType
              && Boolean.TRUE.equals(((BooleanType) part.getValue()).getValue())) {
            isNoMap = true;
          }
          if ("relationship".equals(part.getName()) && part.getValue() instanceof CodeType) {
            final String rel = ((CodeType) part.getValue()).getCode();
            if ("not-related-to".equals(rel)) {
              isDisjoint = true;
              anyDisjoint = true;
            }
          }
          if ("concept".equals(part.getName()) && part.getValue() instanceof Coding) {
            final Coding c = (Coding) part.getValue();
            errorSystem = c.getSystem();
            errorCode = c.getCode();
          }
        }
        if (!isNoMap && !isDisjoint) {
          anyPositive = true;
        }
      }
      for (final String err : invalidTargetErrors) {
        parameters.addParameter().setName("error").setValue(new StringType(err));
      }
      if (invalidTargetErrors.isEmpty() && anyDisjoint && errorCode != null) {
        parameters.addParameter().setName("error")
            .setValue(new StringType(errorCode + "|" + (errorSystem != null ? errorSystem : "")));
      }
      for (final ParametersParameterComponent match : matches) {
        parameters.addParameter(match);
      }
      parameters.addParameter("result", anyPositive);
      for (final String used : usedConceptMaps) {
        parameters.addParameter().setName("used-conceptmap").setValue(new UriType(used));
      }
      return parameters;
    }

    final StringBuilder message = new StringBuilder("No mapping found for code '");
    message.append(code == null ? "" : code).append("'");
    if (sourceSystem != null && sourceSystem.getValue() != null) {
      message.append(", system '").append(sourceSystem.getValue()).append("'");
    }
    if (targetSystem != null && targetSystem.getValue() != null) {
      message.append(", targetSystem '").append(targetSystem.getValue()).append("'");
    }
    parameters.addParameter("message", message.toString());
    parameters.addParameter("result", false);
    return parameters;
  }

  private static String canonical(final ConceptMap map) {
    return map.getUrl() + (map.getVersion() != null && !map.getVersion().isEmpty()
        ? "|" + map.getVersion() : "");
  }

  private Coding buildTargetCoding(final ConceptMap map, final Mapset mapset,
    final ConceptRef toRef) throws Exception {
    final Coding concept = new Coding();
    String systemUri = mapset.getAttributes() == null ? null
        : mapset.getAttributes().get("fhirTargetSystem");
    if (StringUtility.isEmpty(systemUri)) {
      systemUri = FhirUtility.resolveTranslateSystemUri(searchService, toRef,
          r5ScopeUri(map.getTargetScope()));
    }
    if (!StringUtility.isEmpty(systemUri)) {
      concept.setSystem(systemUri);
    }
    if (toRef != null && !StringUtility.isEmpty(toRef.getCode())) {
      concept.setCode(toRef.getCode());
    }
    if (toRef != null && !StringUtility.isEmpty(toRef.getName())
        && !"Unable to determine name".equals(toRef.getName())) {
      concept.setDisplay(toRef.getName());
    }
    return concept;
  }

  private void addSourceConceptPart(final ParametersParameterComponent match,
    final Mapping mapping, final boolean reverse, final UriType sourceSystem, final String code,
    final Mapset mapset) throws Exception {
    if (reverse) {
      final ConceptRef from = mapping.getFrom();
      if (from == null || StringUtility.isEmpty(from.getCode())) {
        return;
      }
      String systemUri = FhirUtility.resolveTranslateSystemUri(searchService, from, null);
      if (StringUtility.isEmpty(systemUri) && mapset.getAttributes() != null) {
        systemUri = mapset.getAttributes().get("fhirSourceSystem");
      }
      final Coding sourceConcept = new Coding().setCode(from.getCode());
      if (!StringUtility.isEmpty(systemUri)) {
        sourceConcept.setSystem(systemUri);
      }
      match.addPart().setName("sourceConcept").setValue(sourceConcept);
      return;
    }
    if (sourceSystem != null && sourceSystem.getValue() != null && code != null) {
      match.addPart().setName("sourceConcept")
          .setValue(new Coding().setSystem(sourceSystem.getValue()).setCode(code));
    }
  }

  private void maybeAddInvalidTargetError(final List<String> errors, final Mapset mapset,
    final Coding concept) throws Exception {
    if (concept == null || StringUtility.isEmpty(concept.getCode())) {
      return;
    }
    if (FhirUtility.isTranslateTargetCodeValid(searchService, mapset, concept.getCode())) {
      return;
    }
    final String err =
        concept.getCode() + "|" + (concept.getSystem() != null ? concept.getSystem() : "");
    if (!errors.contains(err)) {
      errors.add(err);
    }
  }

  private void applyUnmapped(final List<ParametersParameterComponent> matches,
    final Set<String> usedConceptMaps, final List<String> invalidTargetErrors,
    final ConceptMap originMap, final Mapset mapset, final String originCanonical,
    final String code, final UriType sourceSystem, final Set<String> visited) throws Exception {
    if (mapset.getAttributes() == null) {
      return;
    }
    final String mode = mapset.getAttributes().get("fhirUnmappedMode");
    if (StringUtility.isEmpty(mode)) {
      return;
    }
    if ("fixed".equalsIgnoreCase(mode) || "provided".equalsIgnoreCase(mode)) {
      final String targetCode = "provided".equalsIgnoreCase(mode) ? code
          : mapset.getAttributes().get("fhirUnmappedCode");
      if (StringUtility.isEmpty(targetCode)) {
        return;
      }
      final String display = mapset.getAttributes().get("fhirUnmappedDisplay");
      final String relationship = mapset.getAttributes().get("fhirUnmappedRelationship");
      final ParametersParameterComponent match = new ParametersParameterComponent();
      match.setName("match");
      final Coding concept = new Coding();
      final String systemUri = mapset.getAttributes().get("fhirTargetSystem");
      if (!StringUtility.isEmpty(systemUri)) {
        concept.setSystem(systemUri);
      }
      concept.setCode(targetCode);
      if (!StringUtility.isEmpty(display)) {
        concept.setDisplay(display);
      }
      match.addPart().setName("concept").setValue(concept);
      match.addPart().setName("relationship")
          .setValue(new CodeType(toR5Relationship(relationship)));
      match.addPart().setName("originMap").setValue(new CanonicalType(originCanonical));
      if (sourceSystem != null && sourceSystem.getValue() != null && code != null) {
        match.addPart().setName("sourceConcept")
            .setValue(new Coding().setSystem(sourceSystem.getValue()).setCode(code));
      }
      matches.add(match);
      maybeAddInvalidTargetError(invalidTargetErrors, mapset, concept);
      return;
    }
    if ("other-map".equalsIgnoreCase(mode)) {
      String otherUrl = mapset.getAttributes().get("fhirUnmappedOtherMap");
      if (StringUtility.isEmpty(otherUrl)) {
        return;
      }
      if (otherUrl.contains("|")) {
        otherUrl = otherUrl.substring(0, otherUrl.indexOf('|'));
      }
      if (!visited.add(otherUrl)) {
        return;
      }
      final Mapset otherMapset = FhirUtility.findMapsetByUri(searchService, otherUrl);
      if (otherMapset == null) {
        return;
      }
      final ConceptMap otherCm =
          FhirUtilityR5.toR5(otherMapset, resolveContactTerminology(otherMapset));
      usedConceptMaps.add(canonical(otherCm));

      final SearchParameters params = new SearchParameters(
          StringUtility.composeQuery("AND", "from.code:" + StringUtility.escapeQuery(code),
              "mapset.abbreviation:" + StringUtility.escapeQuery(otherMapset.getAbbreviation()),
              "mapset.publisher:" + StringUtility.escapeQuery(otherMapset.getPublisher()),
              "mapset.version:" + StringUtility.escapeQuery(otherMapset.getVersion())),
          null, 2000, null, null);
      final List<Mapping> otherMappings = searchService.find(params, Mapping.class).getItems();
      if (!otherMappings.isEmpty()) {
        for (final Mapping mapping : otherMappings) {
          if ("nomap".equalsIgnoreCase(mapping.getType())) {
            continue;
          }
          final ConceptRef toRef = mapping.getTo();
          if (toRef.getCode() == null || toRef.getCode().isEmpty()) {
            continue;
          }
          final ParametersParameterComponent match = new ParametersParameterComponent();
          match.setName("match");
          final Coding concept = buildTargetCoding(otherCm, otherMapset, toRef);
          match.addPart().setName("concept").setValue(concept);
          match.addPart().setName("relationship")
              .setValue(new CodeType(toR5Relationship(mapping.getType())));
          match.addPart().setName("originMap").setValue(new CanonicalType(originCanonical));
          if (sourceSystem != null && sourceSystem.getValue() != null && code != null) {
            match.addPart().setName("sourceConcept")
                .setValue(new Coding().setSystem(sourceSystem.getValue()).setCode(code));
          }
          matches.add(match);
          maybeAddInvalidTargetError(invalidTargetErrors, otherMapset, concept);
        }
        return;
      }
      if (FhirUtility.isCodeInConceptMapSourceScope(searchService, otherMapset, code)) {
        applyUnmapped(matches, usedConceptMaps, invalidTargetErrors, originMap, otherMapset,
            originCanonical, code, sourceSystem, visited);
      }
    }
  }

  /**
   * Maps stored Mapping.type (R4 equivalence or R5 relationship) to R5 relationship codes.
   *
   * @param type the stored mapping type
   * @return the R5 relationship code
   */
  private static String toR5Relationship(final String type) {
    if (StringUtility.isEmpty(type)) {
      return "related-to";
    }
    final String n = type.trim().toLowerCase();
    if ("narrower".equals(n)) {
      return "source-is-broader-than-target";
    }
    if ("wider".equals(n)) {
      return "source-is-narrower-than-target";
    }
    if ("disjoint".equals(n) || "unmatched".equals(n)) {
      return "not-related-to";
    }
    if ("relatedto".equals(n.replace("-", ""))) {
      return "related-to";
    }
    if ("equivalent".equals(n) || "equal".equals(n)) {
      return "equivalent";
    }
    if (n.contains("-") || "related-to".equals(n) || "not-related-to".equals(n)
        || n.startsWith("source-is-")) {
      return n;
    }
    return "related-to";
  }

  /**
   * Creates the concept map.
   *
   * @param bytes the bytes
   * @return the method outcome (as required by HAPI)
   * @throws Exception the exception
   */
  @Create
  @Write
  public MethodOutcome createConceptMap(@ResourceParam final byte[] bytes) throws Exception {
    try {

      logger.info("Create concept map R5");

      // Write to a file so we can re-open streams against it
      final File file = File.createTempFile("tmp", ".json");
      FileUtils.writeByteArrayToFile(file, bytes);

      final ConceptMap conceptMap = ConceptMapLoaderUtil.loadConceptMap(searchService, file,
          ConceptMap.class, new DefaultProgressListener(), null, markLatestRunner);

      FileUtils.delete(file);
      ConceptMapGetCache.clear();

      // Return success
      final MethodOutcome out = new MethodOutcome();
      final IdType id = new IdType("ConceptMap", conceptMap.getId());
      out.setId(id);
      out.setResource(conceptMap);
      out.setCreated(true);

      final OperationOutcome outcome = new OperationOutcome();
      outcome.addIssue().setSeverity(OperationOutcome.IssueSeverity.INFORMATION)
          .setCode(OperationOutcome.IssueType.INFORMATIONAL)
          .setDiagnostics("ConceptMap created = " + conceptMap.getId());
      out.setOperationOutcome(outcome);

      return out;

    } catch (FHIRServerResponseException fe) {
      throw fe;
    } catch (final Exception e) {
      logger.error("Unexpected error creating concept map", e);
      throw FhirUtilityR5.exception(e.getMessage(), IssueType.EXCEPTION,
          HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }
}
