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
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.apache.commons.io.FileUtils;
import org.hl7.fhir.r5.model.BooleanType;
import org.hl7.fhir.r5.model.Bundle;
import org.hl7.fhir.r5.model.CanonicalType;
import org.hl7.fhir.r5.model.CodeType;
import org.hl7.fhir.r5.model.CodeableConcept;
import org.hl7.fhir.r5.model.Coding;
import org.hl7.fhir.r5.model.DateTimeType;
import org.hl7.fhir.r5.model.IdType;
import org.hl7.fhir.r5.model.IntegerType;
import org.hl7.fhir.r5.model.OperationOutcome;
import org.hl7.fhir.r5.model.OperationOutcome.IssueType;
import org.hl7.fhir.r5.model.Parameters;
import org.hl7.fhir.r5.model.StringType;
import org.hl7.fhir.r5.model.UriType;
import org.hl7.fhir.r5.model.ValueSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.algo.MarkLatestRunner;
import com.wci.termhub.fhir.rest.r5.FhirUtilityR5;
import com.wci.termhub.fhir.util.FHIRServerResponseException;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.fhir.util.LoincValueSetHelper;
import com.wci.termhub.fhir.util.ValueSetExpandCache;
import com.wci.termhub.fhir.util.ValueSetSearchCache;
import com.wci.termhub.lucene.eventing.Write;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.Subset;
import com.wci.termhub.model.SubsetMember;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.TerminologyUtility;
import com.wci.termhub.util.ValueSetLoaderUtil;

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
import ca.uhn.fhir.rest.annotation.Update;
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
 * The ValueSet provider.
 */
@Component
public class ValueSetProviderR5 implements IResourceProvider {

  /** The logger. */
  private static Logger logger = LoggerFactory.getLogger(ValueSetProviderR5.class);

  /** The operation context. */
  @Autowired
  private ValueSetOperationContextR5 operationContext;

  /** The expand support. */
  @Autowired
  private ValueSetExpandSupportR5 expandSupport;

  /** The validate support. */
  @Autowired
  private ValueSetValidateSupportR5 validateSupport;

  /** The lookup support. */
  @Autowired
  private ValueSetLookupSupportR5 lookupSupport;

  /** The compose support. */
  @Autowired
  private ValueSetComposeSupportR5 composeSupport;

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /** The mark latest runner. */
  @Autowired
  private MarkLatestRunner markLatestRunner;

  /** The LOINC LL/LG value set helper (Regenstrief mode). */
  @Autowired
  private LoincValueSetHelper loincValueSetHelper;

  /**
   * Gets the value set.
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @return the value set
   * @throws Exception the exception
   */
  @Read(version = true)
  public ValueSet getValueSet(final HttpServletRequest request, final ServletRequestDetails details,
    @IdParam final IdType id) throws Exception {

    try {
      FhirUtilityR5.notSupportedValueSetReadSearchParams(request);
      if (id != null && id.hasVersionIdPart() && !"1".equals(id.getVersionIdPart())) {
        throw FhirUtilityR5.exception("Value set " + id.getIdPart()
            + " exists but does not have history version " + id.getVersionIdPart(),
            IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
      }
      // 1. LOINC LL/LG first (before any other lookup) so GET ValueSet/LL1162-8
      // always uses this path
      final String idPart = id != null ? id.getIdPart() : null;
      if (idPart != null && loincValueSetHelper.isLllgId(idPart)) {
        final String versionFromId = LoincValueSetHelper.getVersionFromLllgId(idPart);
        final Terminology loinc =
            loincValueSetHelper.findLoincTerminology(searchService, versionFromId);
        if (loinc == null && versionFromId != null) {
          throw FhirUtilityR5.exception("Value set not found = " + idPart, IssueType.NOTFOUND,
              HttpServletResponse.SC_NOT_FOUND);
        }
        if (loinc != null) {
          final String lllgCode = LoincValueSetHelper.getBaseLllgCode(idPart);
          final int memberLimit = 10_000;
          final ResultList<Concept> list =
              loincValueSetHelper.findLllgMembers(searchService, loinc, lllgCode, 0, memberLimit);
          final List<Concept> items = new ArrayList<>(list.getItems());
          loincValueSetHelper.sortDirectLllgMembers(lllgCode, items);
          final LoincValueSetHelper.LllgComposeStructure composeStructure =
              loincValueSetHelper.buildLllgComposeStructure(items);
          logger.info("GET ValueSet/{}: returning compose only (no expansion), members={}", idPart,
              items.size());
          final Concept lllgConcept =
              loincValueSetHelper.findLllgConcept(searchService, loinc, lllgCode);
          final String valueSetId = lllgConcept != null ? lllgConcept.getId() : null;
          return FhirUtilityR5.toR5LllgValueSetWithComposeOnly(loinc, lllgCode, valueSetId,
              composeStructure, lllgConcept);
        }
        logger.info("GET ValueSet/{}: LL/LG path skipped (LOINC terminology not found)", idPart);
      }
      // 2. Check implicit ValueSets
      final ValueSet vs = lookupSupport.findPossibleValueSets(false, id, null, null).stream()
          .filter(s -> s.getId().equals(idPart)).findFirst().orElse(null);
      if (vs != null && vs.getId().endsWith("_entire")) {
        return vs;
      }
      // 2.5 LOINC LL/LG by Concept UUID
      if (idPart != null) {
        final Concept concept = searchService.get(idPart, Concept.class);
        if (concept != null && concept.getCode() != null
            && loincValueSetHelper.isLllgId(concept.getCode())) {
          Terminology loincTerm = TerminologyUtility.getTerminology(searchService,
              concept.getTerminology(), concept.getPublisher(), concept.getVersion());
          if (loincTerm == null) {
            loincTerm = loincValueSetHelper.findLoincTerminology(searchService);
          }
          if (loincTerm != null) {
            final int memberLimit = 10_000;
            final ResultList<Concept> list = loincValueSetHelper.findLllgMembers(searchService,
                loincTerm, concept.getCode(), 0, memberLimit);
            final List<Concept> items = new ArrayList<>(list.getItems());
            loincValueSetHelper.sortDirectLllgMembers(concept.getCode(), items);
            final LoincValueSetHelper.LllgComposeStructure composeStructure =
                loincValueSetHelper.buildLllgComposeStructure(items);
            logger.info("GET ValueSet/{}: returning LL/LG compose by concept UUID, members={}",
                idPart, items.size());
            return FhirUtilityR5.toR5LllgValueSetWithComposeOnly(loincTerm, concept.getCode(),
                concept.getId(), composeStructure, concept);
          }
        }
      }
      // 3. Check explicit subsets
      final Subset subset =
          idPart != null ? FhirUtility.findSubsetByIdOrCode(searchService, idPart) : null;
      if (subset != null) {
        final List<SubsetMember> members = composeSupport.findSubsetMembersForSubset(subset);
        return FhirUtilityR5.toR5ValueSet(subset, members, false, searchService);
      }
      throw FhirUtilityR5.exception("Value set not found = " + (idPart == null ? "null" : idPart),
          IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR5.exception("Failed to get value set", OperationOutcome.IssueType.EXCEPTION,
          HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Find value sets.
   *
   * <pre>
   * Parameters for all resources
   *   used: _id
   *   not used: _content, _filter, _has, _in, _language, _lastUpdated,
   *             _list, _profile, _query, _security, _source, _tag, _text, _type
   * https://hl7.org/fhir/R4/valueset.html (see Search Parameters)
   * The following parameters in the registry are not used
   * &#64;OptionalParam(name="context-quantity") QuantityParam contextQuantity,
   * &#64;OptionalParam(name="context-type") TokenParam contextType,
   * &#64;OptionalParam(name="context-type-quantity") QuantityParam contextTypeQuantity,
   * &#64;OptionalParam(name="context-type-value") CompositeParam contextTypeValue,
   * &#64;OptionalParam(name="expansion") String expansion,
   * &#64;OptionalParam(name="jurisdiction") TokenParam jurisdiction,
   * </pre>
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @param code the code
   * @param date the date
   * @param description the description
   * @param identifier the identifier
   * @param name the name
   * @param publisher the publisher
   * @param reference the compose include system
   * @param status the status
   * @param title the title
   * @param url the url
   * @param version the version
   * @param count the count
   * @param offset the offset
   * @return the list
   * @throws Exception the exception
   */
  @Search
  public Bundle findValueSets(final HttpServletRequest request, final ServletRequestDetails details,
    @OptionalParam(name = "_id") final TokenParam id,
    @OptionalParam(name = "code") final TokenParam code,
    @OptionalParam(name = "date") final DateRangeParam date,
    @OptionalParam(name = "description") final StringParam description,
    @OptionalParam(name = "identifier") final TokenParam identifier,
    @OptionalParam(name = "name") final StringParam name,
    @OptionalParam(name = "publisher") final StringParam publisher,
    @OptionalParam(name = "reference") final UriParam reference,
    @OptionalParam(name = "status") final TokenParam status,
    @OptionalParam(name = "title") final StringParam title,
    @OptionalParam(name = "url") final UriParam url,
    @OptionalParam(name = "version") final StringParam version,
    @Description(shortDefinition = "Number of entries to return") @OptionalParam(
        name = "_count") final NumberParam count,
    @Description(shortDefinition = "Start offset, used when reading a next page") @OptionalParam(
        name = "_offset") final NumberParam offset)
    throws Exception {

    try {

      FhirUtilityR5.notSupportedSearchParams(request);

      // Get possible value sets
      final List<ValueSet> list = lookupSupport.findPossibleValueSets(false, id, code, date,
          description, identifier, name, publisher, title, url, version, reference, status);

      // Bound page size so clients cannot request huge slices of the in-memory
      // list.
      final NumberParam clampedCount = lookupSupport.clampSearchCount(count);
      return FhirUtilityR5.makeBundle(request, list, clampedCount, offset);

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR5.exception("Failed to find value sets",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Expand implicit. See ca.uhn.fhir.jpa.provider.ValueSetOperationProvider
   *
   * @param request the request
   * @param details the details
   * @param valueSet the value set
   * @param url the url
   * @param version the version
   * @param filter the filter
   * @param offset the offset
   * @param count the count
   * @param displayLanguage the display language
   * @param includeDesignations the include designations
   * @param date the expand date
   * @param includeDefinition whether to include compose
   * @param activeOnly whether to include only active codes
   * @param excludeNested whether to exclude nested contains entries
   * @param systemVersion requested code system versions
   * @param forceSystemVersion forced code system versions
   * @param checkSystemVersion check code system versions
   * @param defaultValueSetVersion default ValueSet versions
   * @param useSupplement requested code system supplements
   * @param property requested expansion properties
   * @param designation designation language filters
   * @return the value set
   * @throws Exception the exception
   */
  @Operation(name = "$expand", idempotent = true)
  public ValueSet expandImplicit(final HttpServletRequest request,
    final ServletRequestDetails details,
    // @ResourceParam String rawBody,
    @OperationParam(name = "valueSet", min = 0, max = 1) final ValueSet valueSet,
    @OperationParam(name = "url", min = 0, max = 1, typeName = "uri") final UriType url,
    @OperationParam(name = "valueSetVersion", min = 0, max = 1,
        typeName = "string") final StringType version,
    // @OperationParam(name = "context") String context,
    // @OperationParam(name = "contextDirection") String contextDirection,
    @OperationParam(name = "filter", min = 0, max = 1, typeName = "string") final StringType filter,
    @OperationParam(name = "offset", min = 0, max = 1,
        typeName = "integer") final IntegerType offset,
    @OperationParam(name = "count", min = 0, max = 1, typeName = "integer") final IntegerType count,
    @OperationParam(name = "displayLanguage", min = 0, max = 1,
        typeName = "code") final List<CodeType> displayLanguage,
    @OperationParam(name = "includeDesignations", min = 0, max = 1,
        typeName = "boolean") final BooleanType includeDesignations,
    @OperationParam(name = "date", min = 0, max = 1, typeName = "dateTime") final DateTimeType date,
    @OperationParam(name = "includeDefinition", min = 0, max = 1,
        typeName = "boolean") final BooleanType includeDefinition,
    @OperationParam(name = "activeOnly", min = 0, max = 1,
        typeName = "boolean") final BooleanType activeOnly,
    @OperationParam(name = "excludeNested", min = 0, max = 1,
        typeName = "boolean") final BooleanType excludeNested,
    @OperationParam(name = "system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> systemVersion,
    @OperationParam(name = "force-system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> forceSystemVersion,
    @OperationParam(name = "check-system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> checkSystemVersion,
    @OperationParam(name = "default-valueset-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> defaultValueSetVersion,
    @OperationParam(name = "useSupplement", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> useSupplement,
    @OperationParam(name = "property", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "code") final List<CodeType> property,
    @OperationParam(name = "designation", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "string") final List<StringType> designation)
    throws Exception {

    try {
      if ((url == null || url.isEmpty()) && valueSet == null) {
        throw FhirUtilityR5.exception("Use the 'url' or 'valueSet' parameter.",
            OperationOutcome.IssueType.INVARIANT, HttpServletResponse.SC_BAD_REQUEST);
      }
      final String displayLanguageRaw =
          operationContext.resolveDisplayLanguageRaw(request, displayLanguage);
      final Set<String> languages = operationContext.toDisplayLanguageSet(displayLanguageRaw);
      final Set<String> designationFilter =
          operationContext.toDesignationLanguageFilter(designation);
      ValueSetOperationContextR5.DISPLAY_LANGUAGE_RAW.set(displayLanguageRaw);
      ValueSetOperationContextR5.DESIGNATION_FILTER.set(designationFilter);
      ValueSetOperationContextR5.DESIGNATION_RAW.set(designation);
      ValueSetOperationContextR5.COUNT_PRESENT.set(count != null && count.getValue() != null);
      ValueSetOperationContextR5.OFFSET_PRESENT.set(offset != null && offset.getValue() != null);
      operationContext.setDefaultValueSetVersions(defaultValueSetVersion);
      operationContext.setSystemVersionParams(systemVersion, forceSystemVersion,
          checkSystemVersion);
      try {
        if (valueSet != null) {
          final ValueSet inline = expandSupport.resolveInlineValueSetR5(details, valueSet);
          final ValueSet expanded = expandSupport.expandProvidedValueSetR5(inline, version, filter,
              offset != null ? offset.getValue() : 0, expandSupport.expandCountOrAll(count),
              expandSupport.isActiveOnly(activeOnly), includeDesignations, includeDefinition,
              excludeNested, languages, useSupplement);
          if (expanded != null && expanded.hasExpansion()) {
            expanded.getExpansion().setId(null);
          }
          operationContext.echoDisplayLanguageParameter(expanded, displayLanguageRaw != null
              ? displayLanguageRaw : ValueSetOperationContextR5.DISPLAY_LANGUAGE_RAW.get());
          expandSupport.assertExpansionWithinCostLimit(request, count, expanded);
          return expanded;
        }

        final ValueSet vs = expandSupport.getExpandedValueSet(null, url, version, filter,
            offset != null ? offset.getValue() : 0, expandSupport.expandCountOrAll(count),
            expandSupport.isActiveOnly(activeOnly), activeOnly, languages, includeDesignations,
            expandSupport.toDateRange(date), includeDefinition,
            expandSupport.resolveExpandProperties(details, property), excludeNested, useSupplement);

        if (vs == null) {
          throw FhirUtilityR5.exception("Value set not found = " + url, IssueType.NOTFOUND,
              HttpServletResponse.SC_NOT_FOUND);
        }
        operationContext.echoDisplayLanguageParameter(vs, displayLanguageRaw != null
            ? displayLanguageRaw : ValueSetOperationContextR5.DISPLAY_LANGUAGE_RAW.get());
        operationContext.echoDesignationParameters(vs, designation);
        expandSupport.assertExpansionWithinCostLimit(request, count, vs);
        return vs;
      } finally {
        ValueSetOperationContextR5.DISPLAY_LANGUAGE_RAW.remove();
        ValueSetOperationContextR5.CODE_SYSTEM_LANGUAGE.remove();
        ValueSetOperationContextR5.DESIGNATION_FILTER.remove();
        ValueSetOperationContextR5.COUNT_PRESENT.remove();
        ValueSetOperationContextR5.OFFSET_PRESENT.remove();
        ValueSetOperationContextR5.DESIGNATION_RAW.remove();
        operationContext.clearDefaultValueSetVersions();
        operationContext.clearSystemVersionParams();
      }

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR5.exception("Failed to expand value set",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Expands implicitly using the legacy Java call signature.
   *
   * @param request the request
   * @param details the details
   * @param valueSet the value set
   * @param url the url
   * @param version the version
   * @param filter the filter
   * @param offset the offset
   * @param count the count
   * @param displayLanguage the display language
   * @param includeDesignations whether to include designations
   * @param date the expand date
   * @param includeDefinition whether to include compose
   * @param activeOnly whether to include only active codes
   * @param property requested expansion properties
   * @return the expanded value set
   * @throws Exception the exception
   */
  public ValueSet expandImplicit(final HttpServletRequest request,
    final ServletRequestDetails details, final ValueSet valueSet, final UriType url,
    final StringType version, final StringType filter, final IntegerType offset,
    final IntegerType count, final List<CodeType> displayLanguage,
    final BooleanType includeDesignations, final DateTimeType date,
    final BooleanType includeDefinition, final BooleanType activeOnly,
    final List<CodeType> property) throws Exception {
    return expandImplicit(request, details, valueSet, url, version, filter, offset, count,
        displayLanguage, includeDesignations, date, includeDefinition, activeOnly, null, null, null,
        null, null, null, property, null);
  }

  /**
   * Expand instance. See ca.uhn.fhir.jpa.provider.ValueSetOperationProvider
   *
   * <pre>
   * https://hl7.org/fhir/R4/valueset-operation-expand.html
   * </pre>
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @param valueSet the value set
   * @param url the url
   * @param version the version
   * @param filter the filter
   * @param offset the offset
   * @param count the count
   * @param displayLanguage the display language
   * @param includeDesignations the include designations
   * @param date the expand date
   * @param includeDefinition whether to include compose
   * @param activeOnly whether to include only active codes
   * @param excludeNested whether to exclude nested contains entries
   * @param systemVersion requested code system versions
   * @param forceSystemVersion forced code system versions
   * @param checkSystemVersion check code system versions
   * @param defaultValueSetVersion default ValueSet versions
   * @param useSupplement requested code system supplements
   * @param property requested expansion properties
   * @return the value set
   * @throws Exception the exception
   */
  @Operation(name = "$expand", idempotent = true)
  public ValueSet expandInstance(final HttpServletRequest request,
    final ServletRequestDetails details, @IdParam final IdType id,
    @OperationParam(name = "valueSet", min = 0, max = 1) final ValueSet valueSet,
    @OperationParam(name = "url", min = 0, max = 1, typeName = "uri") final UriType url,
    @OperationParam(name = "valueSetVersion", min = 0, max = 1,
        typeName = "string") final StringType version,
    // @OperationParam(name = "context") String context,
    // @OperationParam(name = "contextDirection") String contextDirection,
    @OperationParam(name = "filter", min = 0, max = 1, typeName = "string") final StringType filter,
    @OperationParam(name = "offset", min = 0, max = 1,
        typeName = "integer") final IntegerType offset,
    @OperationParam(name = "count", min = 0, max = 1, typeName = "integer") final IntegerType count,
    @OperationParam(name = "displayLanguage", min = 0, max = 1,
        typeName = "code") final Set<CodeType> displayLanguage,
    @OperationParam(name = "includeDesignations", min = 0, max = 1,
        typeName = "boolean") final BooleanType includeDesignations,
    @OperationParam(name = "date", min = 0, max = 1, typeName = "dateTime") final DateTimeType date,
    @OperationParam(name = "includeDefinition", min = 0, max = 1,
        typeName = "boolean") final BooleanType includeDefinition,
    @OperationParam(name = "activeOnly", min = 0, max = 1,
        typeName = "boolean") final BooleanType activeOnly,
    @OperationParam(name = "excludeNested", min = 0, max = 1,
        typeName = "boolean") final BooleanType excludeNested,
    @OperationParam(name = "system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> systemVersion,
    @OperationParam(name = "force-system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> forceSystemVersion,
    @OperationParam(name = "check-system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> checkSystemVersion,
    @OperationParam(name = "default-valueset-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> defaultValueSetVersion,
    @OperationParam(name = "useSupplement", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> useSupplement,
    @OperationParam(name = "property", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "code") final List<CodeType> property)
    throws Exception {

    try {

      final String displayLanguageRaw =
          operationContext.resolveDisplayLanguageRaw(request, displayLanguage);
      final Set<String> languages = operationContext.toDisplayLanguageSet(displayLanguageRaw);
      ValueSetOperationContextR5.DISPLAY_LANGUAGE_RAW.set(displayLanguageRaw);
      ValueSetOperationContextR5.COUNT_PRESENT.set(count != null && count.getValue() != null);
      ValueSetOperationContextR5.OFFSET_PRESENT.set(offset != null && offset.getValue() != null);
      operationContext.setDefaultValueSetVersions(defaultValueSetVersion);
      operationContext.setSystemVersionParams(systemVersion, forceSystemVersion,
          checkSystemVersion);
      try {
        final ValueSet vs = expandSupport.getExpandedValueSet(id, null, version, filter,
            offset != null ? offset.getValue() : 0, expandSupport.expandCountOrAll(count),
            expandSupport.isActiveOnly(activeOnly), activeOnly, languages, includeDesignations,
            expandSupport.toDateRange(date), includeDefinition,
            expandSupport.resolveExpandProperties(details, property), excludeNested, useSupplement);

        if (vs == null) {
          throw FhirUtilityR5.exception("Value set not found = " + id.getIdPart(),
              IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
        }
        operationContext.echoDisplayLanguageParameter(vs, displayLanguageRaw != null
            ? displayLanguageRaw : ValueSetOperationContextR5.DISPLAY_LANGUAGE_RAW.get());
        expandSupport.assertExpansionWithinCostLimit(request, count, vs);
        return vs;
      } finally {
        ValueSetOperationContextR5.DISPLAY_LANGUAGE_RAW.remove();
        ValueSetOperationContextR5.COUNT_PRESENT.remove();
        ValueSetOperationContextR5.OFFSET_PRESENT.remove();
        ValueSetOperationContextR5.CODE_SYSTEM_LANGUAGE.remove();
        operationContext.clearDefaultValueSetVersions();
        operationContext.clearSystemVersionParams();
      }

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR5.exception("Failed to expand value set",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Expands an instance using the legacy Java call signature.
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @param valueSet the value set
   * @param url the url
   * @param version the version
   * @param filter the filter
   * @param offset the offset
   * @param count the count
   * @param displayLanguage the display language
   * @param includeDesignations whether to include designations
   * @param date the expand date
   * @param includeDefinition whether to include compose
   * @param activeOnly whether to include only active codes
   * @param property requested expansion properties
   * @return the expanded value set
   * @throws Exception the exception
   */
  public ValueSet expandInstance(final HttpServletRequest request,
    final ServletRequestDetails details, final IdType id, final ValueSet valueSet,
    final UriType url, final StringType version, final StringType filter, final IntegerType offset,
    final IntegerType count, final Set<CodeType> displayLanguage,
    final BooleanType includeDesignations, final DateTimeType date,
    final BooleanType includeDefinition, final BooleanType activeOnly,
    final List<CodeType> property) throws Exception {
    return expandInstance(request, details, id, valueSet, url, version, filter, offset, count,
        displayLanguage, includeDesignations, date, includeDefinition, activeOnly, null, null, null,
        null, null, null, property);
  }

  /**
   * Validate code implicit.
   *
   * <pre>
   * https://hl7.org/fhir/R4/valueset-operation-validate-code.html
   * </pre>
   *
   * @param request the request
   * @param details the details
   * @param url the url
   * @param valueSet the value set
   * @param version the version
   * @param code the code
   * @param system the system
   * @param systemVersion the system version
   * @param display the display
   * @param coding the coding
   * @param codeableConcept the codeable concept
   * @param inferSystem whether to infer the system
   * @param activeOnly whether only active codes are valid
   * @param abstractParam whether abstract codes are allowed
   * @param useSupplement requested code system supplements
   * @param displayLanguage the display language
   * @param lenientDisplayValidation the lenient display validation
   * @param membershipOnly whether membership-only validation applies
   * @param defaultValueSetVersion default ValueSet versions
   * @param systemVersions requested code system versions
   * @param forceSystemVersion forced code system versions
   * @param checkSystemVersion check code system versions
   * @return the parameters
   * @throws Exception the exception
   */
  @Operation(name = "$validate-code", idempotent = true, typeName = "ValueSet",
      returnParameters = {
          @OperationParam(name = "result", min = 1, max = 1, type = BooleanType.class),
          @OperationParam(name = "message", min = 0, max = 1, type = StringType.class),
          @OperationParam(name = "display", min = 0, max = 1, type = StringType.class)
      })
  public Parameters validateCodeImplicit(final HttpServletRequest request,
    final ServletRequestDetails details,
    @OperationParam(name = "url", min = 0, max = 1, typeName = "uri") final UriType url,
    @OperationParam(name = "valueSet", min = 0, max = 1) final ValueSet valueSet,
    @OperationParam(name = "valueSetVersion", min = 0, max = 1,
        typeName = "string") final StringType version,
    @OperationParam(name = "code", min = 0, max = 1, typeName = "code") final CodeType code,
    @OperationParam(name = "system", min = 0, max = 1, typeName = "uri") final UriType system,
    @OperationParam(name = "systemVersion", min = 0, max = 1,
        typeName = "string") final StringType systemVersion,
    @OperationParam(name = "display", min = 0, max = 1,
        typeName = "string") final StringType display,
    @OperationParam(name = "coding", min = 0, max = 1, typeName = "Coding") final Coding coding,
    @OperationParam(name = "codeableConcept", min = 0, max = 1,
        typeName = "CodeableConcept") final CodeableConcept codeableConcept,
    @OperationParam(name = "inferSystem", min = 0, max = 1,
        typeName = "boolean") final BooleanType inferSystem,
    @OperationParam(name = "activeOnly", min = 0, max = 1,
        typeName = "boolean") final BooleanType activeOnly,
    @OperationParam(name = "abstract", min = 0, max = 1,
        typeName = "boolean") final BooleanType abstractParam,
    @OperationParam(name = "useSupplement", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> useSupplement,
    @OperationParam(name = "displayLanguage", min = 0, max = 1,
        typeName = "code") final CodeType displayLanguage,
    @OperationParam(name = "lenient-display-validation", min = 0, max = 1,
        typeName = "boolean") final BooleanType lenientDisplayValidation,
    @OperationParam(name = "valueset-membership-only", min = 0, max = 1,
        typeName = "boolean") final BooleanType membershipOnly,
    @OperationParam(name = "default-valueset-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> defaultValueSetVersion,
    @OperationParam(name = "system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> systemVersions,
    @OperationParam(name = "force-system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> forceSystemVersion,
    @OperationParam(name = "check-system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> checkSystemVersion)
    throws Exception {

    try {

      if ((url == null || url.isEmpty()) && valueSet == null) {
        throw FhirUtilityR5.exception("Use the 'url' or 'valueSet' parameter.",
            OperationOutcome.IssueType.INVARIANT, HttpServletResponse.SC_BAD_REQUEST);
      }
      final String displayLanguageRaw = operationContext.resolveDisplayLanguageRaw(request,
          displayLanguage == null ? null : Collections.singletonList(displayLanguage));
      if (FhirUtility.isInvalidDisplayLanguage(displayLanguageRaw)) {
        throw FhirUtilityR5.txIssue("Invalid displayLanguage: '" + displayLanguageRaw + "'",
            OperationOutcome.IssueType.PROCESSING, "invalid-display",
            HttpServletResponse.SC_BAD_REQUEST, null);
      }
      ValueSetOperationContextR5.DISPLAY_LANGUAGE_RAW.set(displayLanguageRaw);
      ValueSetOperationContextR5.MEMBERSHIP_ONLY.set(Boolean
          .valueOf(membershipOnly != null && Boolean.TRUE.equals(membershipOnly.getValue())));
      operationContext.setDefaultValueSetVersions(defaultValueSetVersion);
      operationContext.setSystemVersionParams(systemVersions, forceSystemVersion,
          checkSystemVersion);
      try {
        final boolean lenient = lenientDisplayValidation != null
            && Boolean.TRUE.equals(lenientDisplayValidation.getValue());
        ValueSetOperationContextR5.LENIENT_DISPLAY.set(Boolean.valueOf(lenient));
        if (valueSet != null) {
          final ValueSet inline = expandSupport.resolveInlineValueSetR5(details, valueSet);
          return validateSupport.validateAgainstProvidedValueSet(inline, code, system,
              systemVersion, display, coding, codeableConcept, useSupplement,
              expandSupport.isActiveOnly(activeOnly), abstractParam);
        }
        if (coding == null && codeableConcept != null && codeableConcept.getCoding() != null
            && codeableConcept.getCoding().size() > 1) {
          return validateSupport.validateCodeableConceptMulti(null, url, version, codeableConcept,
              inferSystem != null && Boolean.TRUE.equals(inferSystem.getValue()), useSupplement,
              expandSupport.isActiveOnly(activeOnly), abstractParam);
        }
        if (codeableConcept != null && code == null && coding == null
            && validateSupport.isCodeableConceptIncomplete(codeableConcept)) {
          return validateSupport.buildCodeableConceptIncompleteParameters(codeableConcept, url,
              version);
        }
        Coding effectiveCoding = coding;
        if (effectiveCoding == null && codeableConcept != null && codeableConcept.hasCoding()
            && !codeableConcept.getCoding().isEmpty()) {
          effectiveCoding = codeableConcept.getCodingFirstRep();
        }
        if (code == null && effectiveCoding == null) {
          throw FhirUtilityR5.txIssue("code", OperationOutcome.IssueType.INVALID, "invalid-data",
              HttpServletResponse.SC_BAD_REQUEST, null);
        }
        if (coding != null && !coding.hasCode() && (code == null || code.isEmpty())) {
          return validateSupport.buildCodingIncompleteParameters(coding);
        }
        FhirUtilityR5.requireExactlyOneOf("code", code, "coding", effectiveCoding);
        final String lcode = FhirUtilityR5.getCode(code, effectiveCoding);
        final UriType lsystem = system != null && !system.isEmpty() ? system
            : (effectiveCoding != null && effectiveCoding.getSystem() != null
                ? new UriType(effectiveCoding.getSystem()) : null);
        // inferSystem applies only to the code parameter, never to
        // Coding/CodeableConcept
        final boolean infer = inferSystem != null && Boolean.TRUE.equals(inferSystem.getValue())
            && coding == null && codeableConcept == null;
        if ((lsystem == null || lsystem.isEmpty()) && !infer && code != null && coding == null
            && codeableConcept == null) {
          throw FhirUtilityR5.txIssue("code", OperationOutcome.IssueType.INVALID, "invalid-data",
              HttpServletResponse.SC_BAD_REQUEST, null);
        }
        final StringType effectiveDisplay =
            display != null ? display : (effectiveCoding != null && effectiveCoding.hasDisplay()
                ? new StringType(effectiveCoding.getDisplay()) : null);
        final Coding validationCoding = validateSupport.buildValidationCoding(effectiveCoding,
            coding, lsystem, lcode, systemVersion);
        return validateSupport.validateCodeHelper(null, url, version, lcode, effectiveDisplay,
            lsystem, codeableConcept, infer, validationCoding, useSupplement,
            expandSupport.isActiveOnly(activeOnly), abstractParam);
      } finally {
        ValueSetOperationContextR5.DISPLAY_LANGUAGE_RAW.remove();
        ValueSetOperationContextR5.LENIENT_DISPLAY.remove();
        ValueSetOperationContextR5.MEMBERSHIP_ONLY.remove();
        operationContext.clearDefaultValueSetVersions();
        operationContext.clearSystemVersionParams();
      }

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR5.exception("Failed to validate value set code",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }

  }

  /**
   * Validate code instance.
   *
   * <pre>
   * https://hl7.org/fhir/R4/valueset-operation-validate-code.html
   * </pre>
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @param uri the uri
   * @param version the version
   * @param code the code
   * @param system the system
   * @param systemVersion the system version
   * @param display the display
   * @param coding the coding
   * @param codeableConcept the codeable concept
   * @param inferSystem whether to infer the system
   * @param activeOnly whether only active codes are valid
   * @param abstractParam whether abstract codes are allowed
   * @param useSupplement requested code system supplements
   * @param displayLanguage the display language
   * @param lenientDisplayValidation the lenient display validation
   * @param defaultValueSetVersion default ValueSet versions
   * @param systemVersions requested code system versions
   * @param forceSystemVersion forced code system versions
   * @param checkSystemVersion check code system versions
   * @return the parameters
   * @throws Exception the exception
   */
  @Operation(name = "$validate-code", idempotent = true, returnParameters = {
      @OperationParam(name = "result", min = 1, max = 1, type = BooleanType.class),
      @OperationParam(name = "message", min = 0, max = 1, type = StringType.class),
      @OperationParam(name = "display", min = 0, max = 1, type = StringType.class)
  })
  public Parameters validateCodeInstance(final HttpServletRequest request,
    final ServletRequestDetails details, @IdParam final IdType id,
    @OperationParam(name = "url", min = 0, max = 1, typeName = "uri") final UriType uri,
    @OperationParam(name = "valueSetVersion", min = 0, max = 1,
        typeName = "string") final StringType version,
    @OperationParam(name = "code", min = 0, max = 1, typeName = "code") final CodeType code,
    @OperationParam(name = "system", min = 0, max = 1, typeName = "uri") final UriType system,
    @OperationParam(name = "systemVersion", min = 0, max = 1,
        typeName = "string") final StringType systemVersion,
    @OperationParam(name = "display", min = 0, max = 1,
        typeName = "string") final StringType display,
    @OperationParam(name = "coding", min = 0, max = 1, typeName = "Coding") final Coding coding,
    @OperationParam(name = "codeableConcept", min = 0, max = 1,
        typeName = "CodeableConcept") final CodeableConcept codeableConcept,
    @OperationParam(name = "inferSystem", min = 0, max = 1,
        typeName = "boolean") final BooleanType inferSystem,
    @OperationParam(name = "activeOnly", min = 0, max = 1,
        typeName = "boolean") final BooleanType activeOnly,
    @OperationParam(name = "abstract", min = 0, max = 1,
        typeName = "boolean") final BooleanType abstractParam,
    @OperationParam(name = "useSupplement", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> useSupplement,
    @OperationParam(name = "displayLanguage", min = 0, max = 1,
        typeName = "code") final CodeType displayLanguage,
    @OperationParam(name = "lenient-display-validation", min = 0, max = 1,
        typeName = "boolean") final BooleanType lenientDisplayValidation,
    @OperationParam(name = "default-valueset-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> defaultValueSetVersion,
    @OperationParam(name = "system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> systemVersions,
    @OperationParam(name = "force-system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> forceSystemVersion,
    @OperationParam(name = "check-system-version", min = 0, max = OperationParam.MAX_UNLIMITED,
        typeName = "canonical") final List<CanonicalType> checkSystemVersion)
    throws Exception {

    try {

      final String displayLanguageRaw = operationContext.resolveDisplayLanguageRaw(request,
          displayLanguage == null ? null : Collections.singletonList(displayLanguage));
      if (FhirUtility.isInvalidDisplayLanguage(displayLanguageRaw)) {
        throw FhirUtilityR5.txIssue("Invalid displayLanguage: '" + displayLanguageRaw + "'",
            OperationOutcome.IssueType.PROCESSING, "invalid-display",
            HttpServletResponse.SC_BAD_REQUEST, null);
      }
      ValueSetOperationContextR5.DISPLAY_LANGUAGE_RAW.set(displayLanguageRaw);
      operationContext.setDefaultValueSetVersions(defaultValueSetVersion);
      operationContext.setSystemVersionParams(systemVersions, forceSystemVersion,
          checkSystemVersion);
      try {
        final boolean lenient = lenientDisplayValidation != null
            && Boolean.TRUE.equals(lenientDisplayValidation.getValue());
        ValueSetOperationContextR5.LENIENT_DISPLAY.set(Boolean.valueOf(lenient));
        if (coding == null && codeableConcept != null && codeableConcept.getCoding() != null
            && codeableConcept.getCoding().size() > 1) {
          return validateSupport.validateCodeableConceptMulti(id, null, version, codeableConcept,
              inferSystem != null && Boolean.TRUE.equals(inferSystem.getValue()), useSupplement,
              expandSupport.isActiveOnly(activeOnly), abstractParam);
        }
        Coding effectiveCoding = coding;
        if (effectiveCoding == null && codeableConcept != null && codeableConcept.hasCoding()
            && !codeableConcept.getCoding().isEmpty()) {
          effectiveCoding = codeableConcept.getCodingFirstRep();
        }
        if (code == null && effectiveCoding == null) {
          throw FhirUtilityR5.txIssue("code", OperationOutcome.IssueType.INVALID, "invalid-data",
              HttpServletResponse.SC_BAD_REQUEST, null);
        }
        FhirUtilityR5.requireExactlyOneOf("code", code, "coding", effectiveCoding);
        final String lcode = FhirUtilityR5.getCode(code, effectiveCoding);
        final UriType lsystem = system != null && !system.isEmpty() ? system
            : (effectiveCoding != null && effectiveCoding.getSystem() != null
                ? new UriType(effectiveCoding.getSystem()) : null);
        final StringType effectiveDisplay =
            display != null ? display : (effectiveCoding != null && effectiveCoding.hasDisplay()
                ? new StringType(effectiveCoding.getDisplay()) : null);
        final Coding validationCoding = validateSupport.buildValidationCoding(effectiveCoding,
            coding, lsystem, lcode, systemVersion);
        return validateSupport.validateCodeHelper(id, null, version, lcode, effectiveDisplay,
            lsystem, codeableConcept,
            inferSystem != null && Boolean.TRUE.equals(inferSystem.getValue()), validationCoding,
            useSupplement, expandSupport.isActiveOnly(activeOnly), abstractParam);
      } finally {
        ValueSetOperationContextR5.DISPLAY_LANGUAGE_RAW.remove();
        ValueSetOperationContextR5.LENIENT_DISPLAY.remove();
        operationContext.clearDefaultValueSetVersions();
        operationContext.clearSystemVersionParams();
      }

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected FHIR error", e);
      throw FhirUtilityR5.exception("Failed to validate value set code",
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * Batch validate-code (ValueSet/$batch-validate-code).
   *
   * @param request the request
   * @param details the details
   * @param input the batch Parameters
   * @return one validation result per request entry
   * @throws Exception the exception
   */
  @Operation(name = "$batch-validate-code", idempotent = true, typeName = "ValueSet")
  public Parameters batchValidateCode(final HttpServletRequest request,
    final ServletRequestDetails details, @ResourceParam final Parameters input) throws Exception {
    final UriType topUrl = validateSupport.batchParamUri(input, "url");
    final StringType topVersion = validateSupport.batchParamString(input, "valueSetVersion");
    final BooleanType topLenient =
        validateSupport.batchParamBoolean(input, "lenient-display-validation");
    final BooleanType topInferSystem = validateSupport.batchParamBoolean(input, "inferSystem");
    final BooleanType topActiveOnly = validateSupport.batchParamBoolean(input, "activeOnly");
    final BooleanType topAbstract = validateSupport.batchParamBoolean(input, "abstract");
    final BooleanType topMembershipOnly =
        validateSupport.batchParamBoolean(input, "valueset-membership-only");
    final CodeType topDisplayLanguage = validateSupport.batchParamCode(input, "displayLanguage");
    final List<CanonicalType> topUseSupplement =
        validateSupport.batchParamCanonicals(input, "useSupplement");
    final Parameters out = new Parameters();
    for (final Parameters entry : validateSupport.batchValidationEntries(input)) {
      out.addParameter().setName("validation")
          .setResource(validateSupport.batchValidateOneValueSet(request, details, topUrl,
              topVersion, topLenient, topInferSystem, topActiveOnly, topAbstract, topMembershipOnly,
              topDisplayLanguage, topUseSupplement, entry));
    }
    return out;
  }

  /**
   * Creates a ValueSet.
   *
   * @param bytes the bytes
   * @return the method outcome (as required by HAPI)
   * @throws Exception if creating fails
   */
  @Create
  @Write
  public MethodOutcome createValueSet(@ResourceParam final byte[] bytes) throws Exception {

    ValueSetLoaderUtil.WRITE_LOCK.lock();
    try {
      logger.info("Create value set R4");

      // Write to a file so we can re-open streams against it
      final File file = File.createTempFile("tmp", ".json");
      FileUtils.writeByteArrayToFile(file, bytes);

      final ValueSet valueSet = ValueSetLoaderUtil.loadValueSet(searchService, file, ValueSet.class,
          new DefaultProgressListener(), false, markLatestRunner);
      FileUtils.delete(file);

      final MethodOutcome out = new MethodOutcome();
      final IdType id = new IdType("ValueSet", valueSet.getId());
      out.setId(id);
      out.setResource(valueSet);
      out.setCreated(true);

      final OperationOutcome outcome = new OperationOutcome();
      outcome.addIssue().setSeverity(OperationOutcome.IssueSeverity.INFORMATION)
          .setCode(OperationOutcome.IssueType.INFORMATIONAL)
          .setDiagnostics("ValueSet created = " + valueSet.getId());
      out.setOperationOutcome(outcome);

      FhirUtility.clearCaches();
      ValueSetExpandCache.clear();
      ValueSetSearchCache.clear();
      return out;

    } catch (final FHIRServerResponseException fe) {
      throw fe;
    } catch (final Exception e) {
      logger.error("Unexpected error creating value set", e);
      throw FhirUtilityR5.exception(e.getMessage(), OperationOutcome.IssueType.EXCEPTION,
          HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    } finally {
      ValueSetLoaderUtil.WRITE_LOCK.unlock();
    }
  }

  /**
   * Updates a ValueSet. Update-as-create is not supported.
   *
   * @param id the id
   * @param bytes the bytes
   * @return the method outcome (as required by HAPI)
   * @throws Exception if updating fails
   */
  @Update
  @Write
  public MethodOutcome updateValueSet(@IdParam final IdType id,
    @ResourceParam final byte[] bytes) throws Exception {

    ValueSetLoaderUtil.WRITE_LOCK.lock();
    try {
      if (id == null || id.getIdPart() == null) {
        throw FhirUtilityR5.exception("Value Set ID required for update", IssueType.INVALID,
            HttpServletResponse.SC_BAD_REQUEST);
      }
      logger.info("Update value set R5 with ID: {}", id.getIdPart());

      final Subset subset = getModifiableSubset(id, "update");
      if (subset == null) {
        throw FhirUtilityR5.exception("Value set not found for id = " + id.getIdPart()
            + " (update-as-create is not supported)", IssueType.NOTSUPPORTED,
            HttpServletResponse.SC_METHOD_NOT_ALLOWED);
      }
      // Reject before removing the existing value set
      ValueSetLoaderUtil.validateUpdate(searchService, bytes, subset.getId(), ValueSet.class);

      final File file = File.createTempFile("tmp", ".json");
      final ValueSet valueSet;
      try {
        FileUtils.writeByteArrayToFile(file, bytes);
        TerminologyUtility.removeSubset(searchService, subset.getId());
        valueSet = ValueSetLoaderUtil.loadValueSet(searchService, file, ValueSet.class,
            new DefaultProgressListener(), false, markLatestRunner, subset.getId());
      } finally {
        FileUtils.delete(file);
        FhirUtility.clearCaches();
        ValueSetExpandCache.clear();
        ValueSetSearchCache.clear();
      }

      final MethodOutcome out = new MethodOutcome();
      out.setId(new IdType("ValueSet", valueSet.getIdPart()));
      out.setResource(valueSet);
      out.setCreated(false);

      final OperationOutcome outcome = new OperationOutcome();
      outcome.addIssue().setSeverity(OperationOutcome.IssueSeverity.INFORMATION)
          .setCode(OperationOutcome.IssueType.INFORMATIONAL)
          .setDiagnostics("ValueSet updated = " + valueSet.getIdPart());
      out.setOperationOutcome(outcome);
      return out;

    } catch (final FHIRServerResponseException fe) {
      throw fe;
    } catch (final Exception e) {
      logger.error("Unexpected error updating value set", e);
      throw FhirUtilityR5.exception(e.getMessage(), OperationOutcome.IssueType.EXCEPTION,
          HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    } finally {
      ValueSetLoaderUtil.WRITE_LOCK.unlock();
    }
  }

  /**
   * Deletes the value set.
   *
   * @param request the request
   * @param details the details
   * @param id the id
   * @throws Exception the exception
   */
  @Delete
  @Write
  public void deleteValueSet(final HttpServletRequest request, final ServletRequestDetails details,
    @IdParam final IdType id) throws Exception {

    ValueSetLoaderUtil.WRITE_LOCK.lock();
    try {
      if (id == null || id.getIdPart() == null) {
        throw FhirUtilityR5.exception("Value Set ID required for delete", IssueType.INVALID,
            HttpServletResponse.SC_BAD_REQUEST);
      }
      logger.info("Delete value set with ID: {}", id.getIdPart());

      final Subset subset = getModifiableSubset(id, "delete");
      if (subset == null) {
        throw FhirUtilityR5.exception("Value set not found for id = " + id.getIdPart(),
            IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
      }

      TerminologyUtility.removeSubset(searchService, subset.getId());
      FhirUtility.clearCaches();
      ValueSetExpandCache.clear();
      ValueSetSearchCache.clear();

    } catch (final FHIRServerResponseException e) {
      throw e;
    } catch (final Exception e) {
      logger.error("Unexpected error deleting value set", e);
      throw FhirUtilityR5.exception("Failed to delete value set: " + e.getMessage(),
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    } finally {
      ValueSetLoaderUtil.WRITE_LOCK.unlock();
    }
  }

  /**
   * Returns the loaded subset for the id, rejecting implicit and LOINC LL/LG value sets.
   *
   * @param id the id
   * @param action the action name used in error messages (e.g. "delete")
   * @return the subset, or null if not found
   * @throws Exception the exception
   */
  private Subset getModifiableSubset(final IdType id, final String action) throws Exception {
    // Check if it's an implicit code system ValueSet (these cannot be modified)
    final ValueSet valueSet = lookupSupport.findPossibleValueSets(false, id, null, null).stream()
        .findFirst().orElse(null);
    if (valueSet != null && valueSet.getId().endsWith("_entire")) {
      throw FhirUtilityR5.exception(
          "Cannot " + action + " implicit value set for code system = " + id.getIdPart(),
          IssueType.NOTSUPPORTED, HttpServletResponse.SC_METHOD_NOT_ALLOWED);
    }
    if (valueSet != null && loincValueSetHelper.isEnabled()
        && (loincValueSetHelper.isLllgValueSetUrl(valueSet.getUrl())
            || loincValueSetHelper.isLllgId(valueSet.getId()))) {
      throw FhirUtilityR5.exception(
          "Cannot " + action + " LOINC LL/LG value set = " + id.getIdPart(),
          IssueType.NOTSUPPORTED, HttpServletResponse.SC_METHOD_NOT_ALLOWED);
    }

    // Check if it's a loaded ValueSet (Subset)
    final Subset subset = searchService.get(id.getIdPart(), Subset.class);
    if (subset != null && subset.getId().endsWith("_entire")) {
      throw FhirUtilityR5.exception(
          "Cannot " + action + " implicit value set for code system = " + id.getIdPart(),
          IssueType.NOTSUPPORTED, HttpServletResponse.SC_METHOD_NOT_ALLOWED);
    }
    return subset;
  }

  /**
   * Gets the resource type.
   *
   * @return the resource type
   */
  @Override
  public Class<ValueSet> getResourceType() {
    return ValueSet.class;
  }

  /**
   * Find possible value sets.
   *
   * @param metaFlag the meta flag
   * @param id the id
   * @param url the url
   * @param version the version
   * @return the list
   * @throws Exception the exception
   */
  public List<ValueSet> findPossibleValueSets(final boolean metaFlag, final IdType id,
    final UriType url, final StringType version) throws Exception {
    return lookupSupport.findPossibleValueSets(metaFlag, id, url, version);
  }

}
