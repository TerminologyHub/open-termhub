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
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.io.FileUtils;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.ConceptMap;
import org.hl7.fhir.r4.model.Enumerations.ConceptMapEquivalence;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Parameters.ParametersParameterComponent;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.UriType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.algo.MarkLatestRunner;
import com.wci.termhub.app.ServerModeUtility;
import com.wci.termhub.fhir.rest.r4.FhirUtilityR4;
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
 * The ConceptMap provider.
 */
@Component
public class ConceptMapProviderR4 implements IResourceProvider {

  /** The logger. */
  private static Logger logger = LoggerFactory.getLogger(ConceptMapProviderR4.class);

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
        throw FhirUtilityR4.exception("Concept map id is required", IssueType.REQUIRED,
            HttpServletResponse.SC_BAD_REQUEST);
      }
      if (id.hasVersionIdPart() && !"1".equals(id.getVersionIdPart())) {
        throw FhirUtilityR4.exception("Concept map " + id.getIdPart()
            + " exists but does not have history version " + id.getVersionIdPart(),
            IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
      }
      final String cacheKey = ConceptMapGetCache.buildKey(FhirVersionEnum.R4, id.getIdPart());
      return ConceptMapGetCache.getOrLoadR4(cacheKey, () -> {
        final Mapset mapset = FhirUtility.findMapsetByIdOrCode(searchService, id.getIdPart());
        if (mapset == null) {
          throw FhirUtilityR4.exception(
              "Concept map not found = " + (id == null ? "null" : id.getIdPart()),
              IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
        }
        final SearchParameters params = new SearchParameters(
            StringUtility.composeQuery("AND",
                "mapset.abbreviation:" + StringUtility.escapeQuery(mapset.getAbbreviation()),
                "mapset.publisher:" + StringUtility.escapeQuery(mapset.getPublisher()),
                "mapset.version:" + StringUtility.escapeQuery(mapset.getVersion())),
            null, 100000, null, null);
        final List<Mapping> mappings = searchService.find(params, Mapping.class).getItems();
        return FhirUtilityR4.toR4(mapset, mappings, resolveContactTerminology(mapset));
      });
    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to load concept map",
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
   * https://hl7.org/fhir/R4/conceptmap.html (see Search Parameters)
   * The following parameters in the registry are not used
   * &#64;OptionalParam(name="context") TokenParam context,
   * &#64;OptionalParam(name="context-quantity") QuantityParam contextQuantity,
   * &#64;OptionalParam(name="context-type") String contextType,
   * &#64;OptionalParam(name="context-type-quantity") QuantityParam contextTypeQuantity,
   * &#64;OptionalParam(name="context-type-value") String contextTypeValue,
   * &#64;OptionalParam(name="dependsOn") String dependsOn,
   * &#64;OptionalParam(name="identifier") StringParam identifier,
   * &#64;OptionalParam(name="jurisdiction") StringParam jurisdiction,
   * &#64;OptionalParam(name="other") ReferenceParam other,
   * &#64;OptionalParam(name="product") String product,
   * &#64;OptionalParam(name="source") ReferenceParam source,
   * &#64;OptionalParam(name="source-code") TokenParam source,
   * &#64;OptionalParam(name="source-uri") ReferenceParamsourceUri,
   * &#64;OptionalParam(name="source") ReferenceParam source,
   * &#64;OptionalParam(name="status") String status,
   * &#64;OptionalParam(name="target") ReferenceParam source,
   * &#64;OptionalParam(name="target-code") TokenParam source,
   * &#64;OptionalParam(name="target-system") String sourceSystem,
   * &#64;OptionalParam(name="target-uri") ReferenceParamsourceUri,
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
   * @param sourceCode the source code
   * @param sourceSystem the source system
   * @param targetCode the target code
   * @param targetSystem the target system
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
    @OptionalParam(name = "date") final DateRangeParam date,
    @OptionalParam(name = "description") final StringParam description,
    @OptionalParam(name = "identifier") final StringParam identifier,
    @OptionalParam(name = "name") final StringParam name,
    @OptionalParam(name = "publisher") final StringParam publisher,
    @OptionalParam(name = "source-code") final TokenParam sourceCode,
    @OptionalParam(name = "source-system") final UriParam sourceSystem,
    @OptionalParam(name = "target-code") final TokenParam targetCode,
    @OptionalParam(name = "target-system") final UriParam targetSystem,
    @OptionalParam(name = "title") final StringParam title,
    @OptionalParam(name = "url") final StringParam url,
    @OptionalParam(name = "version") final StringParam version,
    @Description(shortDefinition = "Number of entries to return")
    @OptionalParam(name = "_count") final NumberParam count,
    @Description(shortDefinition = "Start offset, used when reading a next page")
    @OptionalParam(name = "_offset") final NumberParam offset) throws Exception {

    try {

      FhirUtilityR4.notSupportedSearchParams(request);

      // Lookup source codes if they're specified
      final Set<String> mapsetsMatchingSourceCodes = new HashSet<>();
      if (sourceCode != null) {
        if (sourceSystem != null) {
          mapsetsMatchingSourceCodes
              .addAll(
                  searchService
                      .find(new SearchParameters(
                          "fromTerminology:"
                              + FhirUtility.lookupTerminology(searchService,
                                  sourceSystem.getValue())
                              + " AND from.code:"
                              + StringUtility.escapeQuery(sourceCode.getValue()),
                          null, 2000, null, null), Mapping.class)
                      .getItems().stream().map(m -> m.getMapset().getCode())
                      .collect(Collectors.toSet()));
        } else {
          mapsetsMatchingSourceCodes.addAll(searchService
              .find(new SearchParameters(
                  "from.code:" + StringUtility.escapeQuery(sourceCode.getValue()), null, 2000, null,
                  null), Mapping.class)
              .getItems().stream().map(m -> m.getMapset().getCode()).collect(Collectors.toSet()));
        }
      }
      // Lookup target codes if they're specified
      final Set<String> mapsetsMatchingTargetCodes = new HashSet<>();
      if (targetCode != null) {
        if (targetSystem != null) {
          mapsetsMatchingTargetCodes
              .addAll(
                  searchService
                      .find(new SearchParameters(
                          "toTerminology:"
                              + FhirUtility.lookupTerminology(searchService,
                                  targetSystem.getValue())
                              + " AND to.code:" + StringUtility.escapeQuery(targetCode.getValue()),
                          null, 2000, null, null), Mapping.class)
                      .getItems().stream().map(m -> m.getMapset().getCode())
                      .collect(Collectors.toSet()));
        } else {
          mapsetsMatchingTargetCodes.addAll(searchService
              .find(new SearchParameters(
                  "to.code:" + StringUtility.escapeQuery(targetCode.getValue()), null, 2000, null,
                  null), Mapping.class)
              .getItems().stream().map(m -> m.getMapset().getCode()).collect(Collectors.toSet()));
        }
      }

      final List<ConceptMap> list = new ArrayList<>();
      final List<ConceptMap> candidates = findCandidates();
      for (final ConceptMap cm : candidates) {

        // Skip non-matching
        if ((id != null && !FhirUtility.matchesIdOrCode(id.getValue(), cm.getId(),
            cm.hasIdentifier() ? cm.getIdentifier().getValue() : null))
            || (url != null && !url.getValue().equals(cm.getUrl()))) {
          continue;
        }
        if (identifier != null
            && !FhirUtility.compareString(identifier, cm.getIdentifier().getValue())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP identifier mismatch = {}", cm.getIdentifier().getValue());
          }
          continue;
        }
        if (date != null && !FhirUtility.compareDateRange(date, cm.getDate())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP date mismatch = {}", cm.getDate());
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
        if (version != null && !FhirUtility.compareString(version, cm.getVersion())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP version mismatch = {}", cm.getVersion());
          }
          continue;
        }

        if (logger.isDebugEnabled()) {
          logger.debug(" sourceSystem = {}, targetSystem = {}", cm.getSource(), cm.getTarget());
        }

        // For sourceSystem and targetSystem
        // Match https://loinc.org to https://loinc.org/vs
        // Match https://snomed.info/sct to https://snomed.info/sct?fhir_vs
        if (sourceSystem != null
            && (cm.getSourceUriType() == null || cm.getSourceUriType().getValue() == null
                || !cm.getSourceUriType().getValue().startsWith(sourceSystem.getValue()))) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP sourceSystem mismatch = {}, {}", sourceSystem.getValue(),
                cm.getSourceUriType() != null ? cm.getSourceUriType().getValue() : "null");
          }
          continue;
        }
        if (targetSystem != null
            && (cm.getTargetUriType() == null || cm.getTargetUriType().getValue() == null
                || !cm.getTargetUriType().getValue().startsWith(targetSystem.getValue()))) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP targetSystem mismatch = {}, {}", targetSystem.getValue(),
                cm.getTargetUriType() != null ? cm.getTargetUriType().getValue() : "null");
          }
          continue;
        }

        if (sourceCode != null && !mapsetsMatchingSourceCodes.contains(sourceCode.getValue())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP source-code not found = {}", sourceCode.getValue());
          }
          continue;
        }
        if (targetCode != null && !mapsetsMatchingTargetCodes.contains(targetCode.getValue())) {
          if (logger.isDebugEnabled()) {
            logger.debug("  SKIP target-code not found = {}", targetCode.getValue());
          }
          continue;
        }
        list.add(cm);
      }

      // Sort the results by uri.
      final List<ConceptMap> list2 =
          list.stream().sorted((a, b) -> a.getUrl().compareTo(b.getUrl())).toList();
      return FhirUtilityR4.makeBundle(request, list2, count, offset);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to find concept maps",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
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
   * https://hl7.org/fhir/R4/conceptmap-operation-translate.html
   * The following parameters in the operation are not used
   * &#64;OptionalParam(name="dependency") ?? dependency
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
   * @param system the system
   * @param version the version
   * @param coding the coding
   * @param codeableConcept the codeable concept
   * @param source the source
   * @param target the target
   * @param targetSystem the target system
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
    @OperationParam(name = "system") final UriType system,
    @OperationParam(name = "version") final StringType version,
    @OperationParam(name = "coding") final Coding coding,
    @OperationParam(name = "codeableConcept") final CodeableConcept codeableConcept,
    @OperationParam(name = "source") final UriType source,
    @OperationParam(name = "target") final UriType target,
    @OperationParam(name = "targetsystem") final UriType targetSystem,
    @OperationParam(name = "reverse") final BooleanType reverse) throws Exception {

    FhirUtilityR4.requireExactlyOneOf("code", code, "coding", coding, "codeableConcept",
        codeableConcept);
    // FhirUtilityR4.mutuallyRequired("code", code, "system", system);
    FhirUtilityR4.mutuallyExclusive("code", code, "coding", coding);

    try {

      final String codeStr = FhirUtilityR4.getCode(code, coding);
      final Terminology terminology = FhirUtilityR4.getTerminology(searchService, null, code,
          "system", system, version, coding, true);

      final boolean reverseFlag = reverse != null && Boolean.TRUE.equals(reverse.getValue());
      final List<Mapset> selected = FhirUtility.filterTranslateMapsets(
          FhirUtility.lookupMapsets(searchService), url == null ? null : url.getValue(),
          id == null ? null : id.getIdPart(),
          conceptMapVersion == null ? null : conceptMapVersion.getValue(),
          reverseFlag ? null : (system == null ? null : system.getValue()),
          version == null ? null : version.getValue());
      final List<ConceptMap> list =
          toTranslateConceptMaps(selected, source, target, reverseFlag ? system : targetSystem,
              reverseFlag, targetSystem);
      if (!list.isEmpty()) {
        return translateHelper(list, terminology, codeStr, reverseFlag, system, targetSystem);
      }

      throw FhirUtilityR4.exception("Concept map not found = " + url, IssueType.NOTFOUND,
          HttpServletResponse.SC_NOT_FOUND);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to translate concept map",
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
   * https://hl7.org/fhir/R4/conceptmap-operation-translate.html
   * The following parameters in the operation are not used
   * &#64;OptionalParam(name="dependency") ?? dependency
   * &#64;OperationParam(name = "conceptMap") ConceptMap conceptMap,
   * &#64;OperationParam(name = "conceptMapVersion") String conceptMapVersion,
   * &#64;OperationParam(name = "source") String source,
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
   * @param sourceSystem the source system
   * @param version the version
   * @param coding the coding
   * @param sourceCoding the source coding
   * @param codeableConcept the codeable concept
   * @param sourceCodeableConcept the source codeable concept
   * @param source the source
   * @param target the target
   * @param targetCodeCamel the target code (targetCode)
   * @param targetCodeLower the target code (targetcode)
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
    @OperationParam(name = "sourceSystem") final UriType sourceSystem,
    @OperationParam(name = "version") final StringType version,
    @OperationParam(name = "coding") final Coding coding,
    @OperationParam(name = "sourceCoding") final Coding sourceCoding,
    @OperationParam(name = "codeableConcept") final CodeableConcept codeableConcept,
    @OperationParam(name = "sourceCodeableConcept") final CodeableConcept sourceCodeableConcept,
    @OperationParam(name = "source") final UriType source,
    @OperationParam(name = "target") final UriType target,
    @OperationParam(name = "targetCode") final CodeType targetCodeCamel,
    @OperationParam(name = "targetcode") final CodeType targetCodeLower,
    @OperationParam(name = "targetSystem") final UriType targetSystemCamel,
    @OperationParam(name = "targetsystem") final UriType targetSystemLower,
    @OperationParam(name = "reverse") final BooleanType reverse) throws Exception {

    final CodeType effectiveCode = code != null ? code : sourceCode;
    final Coding effectiveCoding = coding != null ? coding : sourceCoding;
    final CodeableConcept effectiveCc =
        codeableConcept != null ? codeableConcept : sourceCodeableConcept;
    final CodeType targetCode = targetCodeCamel != null ? targetCodeCamel : targetCodeLower;
    UriType effectiveSystem = system != null ? system : sourceSystem;
    if (effectiveSystem == null && effectiveCoding != null && effectiveCoding.hasSystem()) {
      effectiveSystem = new UriType(effectiveCoding.getSystem());
    }
    if (effectiveSystem == null && effectiveCc != null && effectiveCc.hasCoding()
        && effectiveCc.getCodingFirstRep().hasSystem()) {
      effectiveSystem = new UriType(effectiveCc.getCodingFirstRep().getSystem());
    }
    final UriType targetSystem =
        targetSystemCamel != null ? targetSystemCamel : targetSystemLower;

    FhirUtilityR4.requireExactlyOneOf("code", effectiveCode, "coding", effectiveCoding,
        "codeableConcept", effectiveCc, "targetcode", targetCode);
    FhirUtilityR4.mutuallyExclusive("target", target, "targetSystem", targetSystem);

    try {

      Coding codeCarrier = effectiveCoding;
      if (codeCarrier == null && effectiveCc != null && effectiveCc.hasCoding()) {
        codeCarrier = effectiveCc.getCodingFirstRep();
      }
      final String sourceCodeStr = FhirUtilityR4.getCode(effectiveCode, codeCarrier);
      final String targetCodeStr = targetCode == null ? null : targetCode.getCode();
      final boolean reverseFlag = (reverse != null && Boolean.TRUE.equals(reverse.getValue()))
          || (sourceCodeStr == null && targetCodeStr != null);
      final String codeStr = reverseFlag && sourceCodeStr == null ? targetCodeStr : sourceCodeStr;
      final Terminology terminology = FhirUtilityR4.getTerminology(searchService, null,
          effectiveCode != null ? effectiveCode : targetCode, "system", effectiveSystem, version,
          codeCarrier, true);

      final boolean reverseParam =
          reverse != null && Boolean.TRUE.equals(reverse.getValue()) && targetCodeStr == null;
      List<Mapset> selected = FhirUtility.filterTranslateMapsets(
          FhirUtility.lookupMapsets(searchService), url == null ? null : url.getValue(), null,
          conceptMapVersion == null ? null : conceptMapVersion.getValue(),
          reverseParam ? null : (effectiveSystem == null ? null : effectiveSystem.getValue()),
          version == null ? null : version.getValue());
      List<ConceptMap> list;
      if (reverseParam) {
        // Prefer maps where request system is the map target (true reverse). If none, fall back
        // to maps where system is the map source (double-reverse / no matches expected).
        list = toTranslateConceptMaps(selected, source, target, effectiveSystem, true, targetSystem);
        if (list.isEmpty() && effectiveSystem != null) {
          selected = FhirUtility.filterTranslateMapsets(FhirUtility.lookupMapsets(searchService),
              url == null ? null : url.getValue(), null,
              conceptMapVersion == null ? null : conceptMapVersion.getValue(),
              effectiveSystem.getValue(), version == null ? null : version.getValue());
          list = toTranslateConceptMaps(selected, source, target, targetSystem, false, null);
        }
      } else {
        list = toTranslateConceptMaps(selected, source, target, targetSystem, false, null);
      }
      if (!list.isEmpty()) {
        return translateHelper(list, terminology, codeStr, reverseFlag, effectiveSystem,
            targetSystem);
      }

      throw FhirUtilityR4.exception("Concept map not found = " + url, IssueType.NOTFOUND,
          HttpServletResponse.SC_NOT_FOUND);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to translate concept map",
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
        throw FhirUtilityR4.exception("Concept Map ID required for delete", IssueType.INVALID,
            HttpServletResponse.SC_BAD_REQUEST);
      }

      logger.info("Delete concept map with ID: {}", id.getIdPart());

      final Mapset mapset = searchService.get(id.getIdPart(), Mapset.class);
      if (mapset == null) {
        throw FhirUtilityR4.exception("Concept map not found = " + id.getIdPart(),
            IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
      }

      TerminologyUtility.removeMapset(searchService, mapset.getId());
      ConceptMapGetCache.clear();

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected error deleting concept map", e);
      throw FhirUtilityR4.exception("Failed to delete concept map: " + e.getMessage(),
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

    try {
      // Lookup and filter mapsets
      final List<ConceptMap> list = new ArrayList<>();
      for (final Mapset mapset : FhirUtility.lookupMapsets(searchService)) {
        final ConceptMap cm = FhirUtilityR4.toR4(mapset, resolveContactTerminology(mapset));
        list.add(cm);
      }
      return list;

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR4.exception("Failed to find concept maps",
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
   * @param source the source
   * @param target the target
   * @param targetSystem the target system (or map-target system when reverseParam)
   * @param reverseParam true when R4 reverse=true (system is map target)
   * @param desiredSourceSystem when reverseParam, the map source system to match
   * @return the concept maps
   * @throws Exception the exception
   */
  private List<ConceptMap> toTranslateConceptMaps(final List<Mapset> mapsets, final UriType source,
    final UriType target, final UriType targetSystem, final boolean reverseParam,
    final UriType desiredSourceSystem) throws Exception {
    final List<ConceptMap> list = new ArrayList<>();
    for (final Mapset mapset : mapsets) {
      final ConceptMap cm = FhirUtilityR4.toR4(mapset, resolveContactTerminology(mapset));
      if (source != null && cm.getSourceUriType() != null
          && !source.getValue().equals(cm.getSourceUriType().getValue())) {
        continue;
      }
      if (target != null && cm.getTargetUriType() != null
          && !target.getValue().equals(cm.getTargetUriType().getValue())) {
        continue;
      }
      if (reverseParam) {
        if (targetSystem != null
            && !FhirUtility.matchesTranslateTargetSystem(mapset, targetSystem.getValue())) {
          continue;
        }
        if (desiredSourceSystem != null && mapset.getAttributes() != null) {
          final String src = mapset.getAttributes().get("fhirSourceSystem");
          if (!StringUtility.isEmpty(src) && !src.equals(desiredSourceSystem.getValue())) {
            continue;
          }
        }
      } else if (targetSystem != null
          && !FhirUtility.matchesTranslateTargetSystem(mapset, targetSystem.getValue())) {
        continue;
      }
      list.add(cm);
    }
    return list;
  }

  /**
   * Translate helper.
   *
   * @param maps the maps
   * @param terminology the terminology
   * @param code the code
   * @param reverse the reverse
   * @param sourceSystem the source system (or code system when reverse)
   * @param targetSystem the target system parameter
   * @return the parameters
   * @throws Exception the exception
   */
  private Parameters translateHelper(final List<ConceptMap> maps, final Terminology terminology,
    final String code, final boolean reverse, final UriType sourceSystem,
    final UriType targetSystem) throws Exception {

    final Parameters parameters = new Parameters();
    final List<ParametersParameterComponent> matches = new ArrayList<>();
    final List<String> invalidTargetErrors = new ArrayList<>();
    final Set<String> usedConceptMaps = new LinkedHashSet<>();

    // Maps that are other-map targets of another primary map: skip their unmapped as entry points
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
      if (logger.isDebugEnabled()) {
        logger.debug("Processing concept map: id={}, abbreviation={}, version={}", map.getId(),
            mapset.getAbbreviation(), mapset.getVersion());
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
          final ConceptRef toRef = mapping.getTo();
          final boolean emptyTarget = toRef == null || toRef.getCode() == null
              || toRef.getCode().isEmpty();
          if ("nomap".equalsIgnoreCase(mapping.getType())
              || (!reverse && emptyTarget && "unmatched".equalsIgnoreCase(mapping.getType()))) {
            match.addPart().setName("noMap").setValue(new BooleanType(true));
            match.addPart().setName("originMap").setValue(new CanonicalType(mapCanonical));
            match.addPart().setName("source").setValue(new CanonicalType(mapCanonical));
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
          // concept is always the map target; sourceConcept is the map source (even when reverse)
          if (!reverse && (toRef.getCode() == null || toRef.getCode().isEmpty())) {
            continue;
          }
          final Coding concept = buildTargetCoding(map, mapset, toRef);
          match.addPart().setName("concept").setValue(concept);
          final ConceptMapEquivalence eq = FhirUtilityR4.toEquivalence(mapping.getType());
          match.addPart().setName("equivalence").setValue(new CodeType(eq.toCode()));
          match.addPart().setName("originMap").setValue(new CanonicalType(mapCanonical));
          match.addPart().setName("source").setValue(new CanonicalType(mapCanonical));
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

      // Unmapped only for forward translate when no element applied and code is in sourceScope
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
          if ("equivalence".equals(part.getName()) && part.getValue() instanceof CodeType) {
            final String eq = ((CodeType) part.getValue()).getCode();
            if ("disjoint".equals(eq) || "unmatched".equals(eq)) {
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
      message.append(", targetsystem '").append(targetSystem.getValue()).append("'");
    }
    parameters.addParameter("message", message.toString());
    parameters.addParameter("result", false);
    return parameters;
  }

  /**
   * Canonical ConceptMap reference url|version.
   *
   * @param map the map
   * @return the canonical
   */
  private static String canonical(final ConceptMap map) {
    return map.getUrl() + (map.getVersion() != null && !map.getVersion().isEmpty()
        ? "|" + map.getVersion() : "");
  }

  /**
   * Builds the target Coding for a mapping.
   *
   * @param map the map
   * @param mapset the mapset
   * @param toRef the to concept
   * @return the coding
   * @throws Exception the exception
   */
  private Coding buildTargetCoding(final ConceptMap map, final Mapset mapset,
    final ConceptRef toRef) throws Exception {
    final Coding concept = new Coding();
    // Prefer group target code system over sourceScope/targetScope ValueSet URIs
    String systemUri = mapset.getAttributes() == null ? null
        : mapset.getAttributes().get("fhirTargetSystem");
    if (StringUtility.isEmpty(systemUri)) {
      final String fallbackUri =
          map.getTargetUriType() == null ? null : map.getTargetUriType().getValue();
      systemUri = FhirUtility.resolveTranslateSystemUri(searchService, toRef, fallbackUri);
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

  /**
   * Adds sourceConcept to a match.
   *
   * @param match the match
   * @param mapping the mapping
   * @param reverse the reverse
   * @param sourceSystem the request system
   * @param code the request code
   * @param mapset the mapset
   * @throws Exception the exception
   */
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
      if (!StringUtility.isEmpty(from.getName())
          && !"Unable to determine name".equals(from.getName())) {
        sourceConcept.setDisplay(from.getName());
      }
      match.addPart().setName("sourceConcept").setValue(sourceConcept);
      return;
    }
    if (sourceSystem != null && sourceSystem.getValue() != null && code != null) {
      match.addPart().setName("sourceConcept")
          .setValue(new Coding().setSystem(sourceSystem.getValue()).setCode(code));
    }
  }

  /**
   * Records an error when the target code is not in its code system.
   *
   * @param errors the errors
   * @param mapset the mapset
   * @param concept the concept
   * @throws Exception the exception
   */
  private void maybeAddInvalidTargetError(final List<String> errors, final Mapset mapset,
    final Coding concept) throws Exception {
    if (concept == null || StringUtility.isEmpty(concept.getCode())) {
      return;
    }
    if (FhirUtility.isTranslateTargetCodeValid(searchService, mapset, concept.getCode())) {
      return;
    }
    final String err = concept.getCode() + "|" + (concept.getSystem() != null ? concept.getSystem() : "");
    if (!errors.contains(err)) {
      errors.add(err);
    }
  }

  /**
   * Applies group.unmapped for a code with no element mapping.
   *
   * @param matches the matches
   * @param usedConceptMaps the used concept maps
   * @param invalidTargetErrors the invalid target errors
   * @param originMap the origin map
   * @param mapset the mapset
   * @param originCanonical the origin canonical
   * @param code the code
   * @param sourceSystem the source system
   * @param visited other-map urls already visited
   * @throws Exception the exception
   */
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
      final ConceptMapEquivalence eq = FhirUtilityR4.toEquivalence(relationship);
      match.addPart().setName("equivalence").setValue(new CodeType(eq.toCode()));
      match.addPart().setName("originMap").setValue(new CanonicalType(originCanonical));
      match.addPart().setName("source").setValue(new CanonicalType(originCanonical));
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
          FhirUtilityR4.toR4(otherMapset, resolveContactTerminology(otherMapset));
      final String otherCanonical = canonical(otherCm);
      usedConceptMaps.add(otherCanonical);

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
          final ConceptMapEquivalence eq = FhirUtilityR4.toEquivalence(mapping.getType());
          match.addPart().setName("equivalence").setValue(new CodeType(eq.toCode()));
          match.addPart().setName("originMap").setValue(new CanonicalType(originCanonical));
          match.addPart().setName("source").setValue(new CanonicalType(originCanonical));
          if (sourceSystem != null && sourceSystem.getValue() != null && code != null) {
            match.addPart().setName("sourceConcept")
                .setValue(new Coding().setSystem(sourceSystem.getValue()).setCode(code));
          }
          matches.add(match);
          maybeAddInvalidTargetError(invalidTargetErrors, otherMapset, concept);
        }
        return;
      }
      // Delegate further unmapped on the other map; originMap stays the entry map
      if (FhirUtility.isCodeInConceptMapSourceScope(searchService, otherMapset, code)) {
        applyUnmapped(matches, usedConceptMaps, invalidTargetErrors, originMap, otherMapset,
            originCanonical, code, sourceSystem, visited);
      }
    }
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

      logger.info("Create concept map R4");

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
      throw FhirUtilityR4.exception(e.getMessage(), IssueType.EXCEPTION,
          HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

}
