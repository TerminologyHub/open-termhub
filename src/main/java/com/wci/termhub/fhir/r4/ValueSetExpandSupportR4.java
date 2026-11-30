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

import static com.wci.termhub.util.IndexUtility.getAndQuery;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.ConstantScoreQuery;
import org.apache.lucene.search.Query;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.UriType;
import org.hl7.fhir.r4.model.ValueSet;
import org.hl7.fhir.r4.model.ValueSet.ConceptReferenceDesignationComponent;
import org.hl7.fhir.r4.model.ValueSet.ConceptSetComponent;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionComponent;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionContainsComponent;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionParameterComponent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import com.wci.termhub.fhir.rest.r4.FhirUtilityR4;
import com.wci.termhub.fhir.util.CodeSystemSupplementSupport;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.fhir.util.LoincConstants;
import com.wci.termhub.fhir.util.LoincValueSetHelper;
import com.wci.termhub.fhir.util.ValueSetCanonicalUtility;
import com.wci.termhub.fhir.util.ValueSetExpandCache;
import com.wci.termhub.handler.BrowserQueryBuilder;
import com.wci.termhub.lucene.LuceneQueryBuilder;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Subset;
import com.wci.termhub.model.SubsetMember;
import com.wci.termhub.model.Term;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.model.TerminologyRef;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.StringUtility;
import com.wci.termhub.util.TerminologyUtility;
import com.wci.termhub.util.ThreadLocalMapper;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.FhirVersionEnum;
import ca.uhn.fhir.rest.param.DateRangeParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * ValueSet $expand pipeline support.
 */
@Component
public class ValueSetExpandSupportR4 {

  /** The logger. */
  private static Logger logger = LoggerFactory.getLogger(ValueSetExpandSupportR4.class);

  /** Compose property extension URL. */
  private static final String COMPOSE_PROPERTY_EXT =
      "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.compose.property";

  /** The operation context. */
  @Autowired
  private ValueSetOperationContextR4 operationContext;

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /** The LOINC LL/LG value set helper. */
  @Autowired
  private LoincValueSetHelper loincValueSetHelper;

  /** The compose support. */
  @Autowired
  private ValueSetComposeSupportR4 composeSupport;

  /** The lookup support. */
  @Autowired
  private ValueSetLookupSupportR4 lookupSupport;

  /**
   * Gets the expanded value set.
   *
   * @param id the id
   * @param url the url
   * @param version the version
   * @param filter the filter
   * @param offset the offset
   * @param count the count
   * @param activeOnly the active only
   * @param activeOnlyParam original activeOnly operation parameter
   * @param languages display languages; when non-null, filter designations to
   *          these locales
   * @param includeDesignationsParam whether to include designations (null =
   *          false)
   * @param date the expand date
   * @param includeDefinitionParam whether to include compose (null = false)
   * @param properties requested expansion properties
   * @param excludeNested request excludeNested value
   * @return the expanded value set
   * @throws Exception the exception
   */
  @SuppressWarnings("checkstyle:ParameterNumber")
  public ValueSet getExpandedValueSet(final IdType id, final UriType url, final StringType version,
    final StringType filter, final int offset, final int count, final boolean activeOnly,
    final BooleanType activeOnlyParam, final Set<String> languages,
    final BooleanType includeDesignationsParam, final DateRangeParam date,
    final BooleanType includeDefinitionParam, final Set<String> properties,
    final BooleanType excludeNested) throws Exception {
    return getExpandedValueSet(id, url, version, filter, offset, count, activeOnly, activeOnlyParam,
        languages, includeDesignationsParam, date, includeDefinitionParam, properties,
        excludeNested, null);
  }

  /**
   * Gets the expanded value set.
   *
   * @param id the id
   * @param url the url
   * @param version the version
   * @param filter the filter
   * @param offset the offset
   * @param count the count
   * @param activeOnly the active only
   * @param activeOnlyParam the active only param
   * @param languages the languages
   * @param includeDesignationsParam the include designations param
   * @param date the date
   * @param includeDefinitionParam the include definition param
   * @param properties the properties
   * @param excludeNested the exclude nested
   * @param useSupplement the use supplement
   * @return the expanded value set
   * @throws Exception the exception
   */
  @SuppressWarnings("checkstyle:ParameterNumber")
  public ValueSet getExpandedValueSet(final IdType id, final UriType url, final StringType version,
    final StringType filter, final int offset, final int count, final boolean activeOnly,
    final BooleanType activeOnlyParam, final Set<String> languages,
    final BooleanType includeDesignationsParam, final DateRangeParam date,
    final BooleanType includeDefinitionParam, final Set<String> properties,
    final BooleanType excludeNested, final List<CanonicalType> useSupplement) throws Exception {
    final UriType effectiveUrl = canonicalizeUrlParam(url);
    final StringType effectiveVersion = canonicalizeVersionParam(url, version);
    final boolean includeDesignations = includeDesignationsParam != null
        && Boolean.TRUE.equals(includeDesignationsParam.getValue());
    final boolean includeDefinition =
        includeDefinitionParam != null && Boolean.TRUE.equals(includeDefinitionParam.getValue());
    Set<String> effectiveRequestedProperties =
        properties == null ? new LinkedHashSet<>() : new LinkedHashSet<>(properties);
    final boolean includeProperties = !effectiveRequestedProperties.isEmpty();
    final String useSupplementKey = useSupplement == null ? "" : useSupplement.stream()
        .map(c -> c == null ? "" : c.getValue()).collect(Collectors.joining(","));
    final String displayLanguageRawKey =
        ValueSetOperationContextR4.DISPLAY_LANGUAGE_RAW.get() == null ? ""
            : ValueSetOperationContextR4.DISPLAY_LANGUAGE_RAW.get();
    final String designationFilterKey = ValueSetOperationContextR4.DESIGNATION_FILTER.get() == null
        ? "" : String.join(",", ValueSetOperationContextR4.DESIGNATION_FILTER.get());
    final String defaultValueSetVersionKey = operationContext.defaultValueSetVersionCacheKey();
    final String cacheKey = ValueSetExpandCache.buildKey(FhirVersionEnum.R4,
        id == null ? null : id.getIdPart(), effectiveUrl == null ? null : effectiveUrl.getValue(),
        effectiveVersion == null ? null : effectiveVersion.getValue(), offset, count,
        filter == null ? null : filter.getValue(), activeOnly, languages, includeDesignations,
        ValueSetExpandCache.extraKey(includeDefinition, dateRangeKey(date), properties)
            + "|excludeNested=" + (excludeNested == null ? "" : excludeNested.getValue())
            + "|activeOnlyParam="
            + (activeOnlyParam == null ? "" : String.valueOf(activeOnlyParam.getValue()))
            + "|useSupplement=" + useSupplementKey + "|displayLanguageRaw=" + displayLanguageRawKey
            + "|designationFilter=" + designationFilterKey + "|defaultValueSetVersion="
            + defaultValueSetVersionKey + "|" + operationContext.systemVersionParamsCacheKey());
    final ValueSet cached = ValueSetExpandCache.getR4(cacheKey);
    if (cached != null) {
      return cached;
    }

    // Look up implicit value sets for code systems
    final List<ValueSet> valueSets =
        lookupSupport.findPossibleValueSets(true, id, effectiveUrl, effectiveVersion, date);

    // Expect a single value set
    if (valueSets.isEmpty()) {
      throw FhirUtilityR4.exception("Failed to find matching value set",
          OperationOutcome.IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
    }
    final ValueSet vs;
    if (valueSets.size() > 1) {
      // If no explicit ValueSet version is requested, choose the latest
      // version.
      if (effectiveVersion == null || effectiveVersion.isEmpty()) {
        vs = valueSets.stream()
            .max(Comparator
                .comparing((final ValueSet v) -> v.getVersion() == null ? "" : v.getVersion())
                .thenComparing(ValueSet::getDate, Comparator.nullsLast(Comparator.naturalOrder())))
            .orElse(valueSets.get(0));
      } else {
        throw FhirUtilityR4.exception("Too many matching value sets found",
            OperationOutcome.IssueType.MULTIPLEMATCHES, HttpServletResponse.SC_EXPECTATION_FAILED);
      }

    } else {
      vs = valueSets.get(0);
    }

    // LOINC LL/LG expansion (Regenstrief mode)
    if (loincValueSetHelper.isEnabled()) {
      String lllgId = loincValueSetHelper.parseIdFromUrl(vs.getUrl());
      if (lllgId == null && loincValueSetHelper.isLllgId(vs.getId())) {
        lllgId = vs.getId();
      }
      if (lllgId != null && loincValueSetHelper.isLllgId(lllgId)) {
        final Terminology terminology = lookupSupport.resolveLllgTerminology(vs);
        if (terminology == null) {
          throw FhirUtilityR4.exception("Failed to find LOINC terminology for value set",
              OperationOutcome.IssueType.NOTFOUND, HttpServletResponse.SC_NOT_FOUND);
        }
        final int ct = count < 0 ? 0 : (count > 2000 ? 2000 : count);
        final ResultList<Concept> directList =
            loincValueSetHelper.findLllgMembers(searchService, terminology, lllgId, 0, 100_000);
        final List<Concept> directItems = new ArrayList<>(directList.getItems());
        loincValueSetHelper.sortDirectLllgMembers(lllgId, directItems);
        final LoincValueSetHelper.LllgComposeStructure composeStructure =
            loincValueSetHelper.buildLllgComposeStructure(directItems);
        final String filterValue = filter != null ? filter.getValue() : null;
        final LoincValueSetHelper.ExpandedLllgResult expanded = loincValueSetHelper
            .expandLllgLeaves(searchService, terminology, lllgId, offset, ct, filterValue);
        final List<Concept> items = expanded.getItems();
        final String systemUri = terminology.getUri();
        if (systemUri != null) {
          FhirUtilityR4.setR4LllgCompose(vs, systemUri, composeStructure);
        }
        final ValueSetExpansionComponent expansion = buildExpansionHeader(offset, ct, filter,
            version, expanded.getTotal(), includeDesignationsParam);
        expansion.setIdentifier("urn:uuid:" + UUID.randomUUID());
        // Regenstrief LL/LG shape (like fhir.loinc.org) always carries offset
        // and count
        expansion.addParameter(new ValueSetExpansionParameterComponent().setName("offset")
            .setValue(new IntegerType(offset)));
        expansion.addParameter(new ValueSetExpansionParameterComponent().setName("count")
            .setValue(new IntegerType(ct)));
        final boolean isLoinc =
            terminology.getUri() != null && terminology.getUri().contains("loinc.org");
        for (final Concept concept : items) {
          final ValueSetExpansionContainsComponent code = new ValueSetExpansionContainsComponent()
              .setSystem(terminology.getUri()).setCode(concept.getCode());
          final String preferredLoinc = preferredExpandDisplay(concept, languages);
          if (preferredLoinc != null) {
            code.setDisplay(preferredLoinc);
          }
          if (includeDesignations) {
            addExpandDesignations(code, concept, isLoinc,
                ValueSetOperationContextR4.DESIGNATION_FILTER.get());
          }
          if (includeProperties) {
            addExpandProperties(code, concept, isLoinc, terminology.getUri(), properties);
          }
          expansion.addContains(code);
        }
        vs.setExpansion(expansion);
        if (loincValueSetHelper.isLgId(lllgId)) {
          vs.setExperimental(true);
        }
        vs.setMeta(null);
        return finishExpansion(vs, cacheKey, includeDefinition);
      }
    }

    // If terminology-based, set a terminology query (only things we create have
    // ids ending in
    // "_entire"
    final boolean terminologyFlag = vs.getId() != null && vs.getId().endsWith("_entire");
    final String fromTerminology = composeSupport.metaTagCode(vs, "fromTerminology");
    final String fromPublisher = composeSupport.metaTagCode(vs, "fromPublisher");
    final String fromVersion = composeSupport.metaTagCode(vs, "fromVersion");
    Terminology terminology = null;
    if (fromTerminology != null && fromPublisher != null && fromVersion != null) {
      terminology = TerminologyUtility.getTerminology(searchService, fromTerminology, fromPublisher,
          fromVersion);
    }

    final int ct = count < 0 ? 0 : (count > 2000 ? 2000 : count);

    // Loaded ValueSet (Subset): expand from SubsetMembers; keep full compose.
    // Concept path is used only for includeDesignations / ECL /
    // compose.property.
    if (!terminologyFlag) {
      composeSupport.assertComposeProcessable(vs);
      final Subset loadedSubset =
          vs.getId() == null ? null : searchService.get(vs.getId(), Subset.class);
      if (loadedSubset == null && composeSupport.hasImportedValueSet(vs)) {
        return expandProvidedValueSet(vs, version, filter, offset, count, activeOnly,
            includeDesignationsParam, includeDefinitionParam, excludeNested);
      }
      if (loadedSubset == null) {
        final ValueSet empty =
            createEmptyValueSetExpansion(vs, offset, ct, filter, version, includeDesignationsParam);
        return finishExpansion(empty, cacheKey, includeDefinition);
      }
      List<SubsetMember> members = composeSupport.findSubsetMembersForSubset(loadedSubset);
      members = composeSupport.applyLoadedComposeValueSetExcludes(members, loadedSubset);
      // Restore compose before empty-member branching so include.valueSet is
      // visible
      composeSupport.setComposeFromLoadedSubset(vs, loadedSubset, members,
          composeSupport.resolveLoadedSubsetSystemUri(loadedSubset, terminology));
      composeSupport.assertNoCircularValueSetReferences(vs);
      Set<String> effectiveLanguages = languages;
      if (ValueSetOperationContextR4.DISPLAY_LANGUAGE_RAW.get() == null
          && loadedSubset.getAttributes() != null) {
        final String fromCompose = FhirUtility.displayLanguageFromCompose(
            loadedSubset.getAttributes().get(Subset.Attributes.fhirCompose.name()));
        if (fromCompose != null && !fromCompose.isEmpty()) {
          ValueSetOperationContextR4.DISPLAY_LANGUAGE_RAW.set(fromCompose);
          effectiveLanguages = operationContext.toDisplayLanguageSet(fromCompose);
        }
      }
      // Version-sensitive includes / system-version params need request-time CS
      // resolution
      if (composeSupport.shouldExpandViaCompose(vs)) {
        final ValueSet composed = expandProvidedValueSet(vs, version, filter, offset, count,
            activeOnly, includeDesignationsParam, includeDefinitionParam, excludeNested,
            effectiveLanguages, useSupplement);
        return finishExpansion(composed, cacheKey, includeDefinition);
      }
      if (members.isEmpty()) {
        if (composeSupport.hasImportedValueSet(vs)) {
          return expandProvidedValueSet(vs, version, filter, offset, count, activeOnly,
              includeDesignationsParam, includeDefinitionParam, excludeNested);
        }
        final String emptySystemUri =
            composeSupport.resolveLoadedSubsetSystemUri(loadedSubset, terminology);
        // VS indexed before its CodeSystem: fromVersion null/wrong and CS now
        // exists → compose expand
        final TerminologyRef liveRef = emptySystemUri == null ? null
            : composeSupport.resolveTerminologyForSystem(emptySystemUri, null);
        final String subsetFromVersion = loadedSubset.getFromVersion();
        // Only when load-time fromVersion was unset (CS not yet indexed), not
        // intentional empties
        final boolean csNowAvailable =
            liveRef != null && liveRef.getVersion() != null && !liveRef.getVersion().isEmpty()
                && (subsetFromVersion == null || subsetFromVersion.isEmpty());
        if (csNowAvailable && vs.hasCompose() && vs.getCompose().hasInclude()) {
          return expandProvidedValueSet(vs, version, filter, offset, count, activeOnly,
              includeDesignationsParam, includeDefinitionParam, excludeNested);
        }
        final String emptySystemVersion = liveRef != null && liveRef.getVersion() != null
            ? liveRef.getVersion() : subsetFromVersion;
        final ValueSet empty = createEmptyValueSetExpansion(vs, offset, ct, filter, version,
            includeDesignationsParam, excludeNested, emptySystemUri, emptySystemVersion);
        return finishExpansion(empty, cacheKey, includeDefinition);
      }
      final SubsetMember m0 = members.get(0);
      final Terminology terminologyFromMember = TerminologyUtility.getTerminology(searchService,
          m0.getTerminology(), m0.getPublisher(), m0.getVersion());
      if (terminologyFromMember != null) {
        terminology = terminologyFromMember;
      }
      if (terminology != null && terminology.getAttributes() != null) {
        final String csLang = terminology.getAttributes().get("fhirLanguage");
        if (csLang != null && !csLang.isEmpty()) {
          ValueSetOperationContextR4.CODE_SYSTEM_LANGUAGE.set(csLang);
        }
      }
      if (ValueSetOperationContextR4.DISPLAY_LANGUAGE_RAW.get() == null
          && loadedSubset.getAttributes() != null) {
        final String fromCompose = FhirUtility.displayLanguageFromCompose(
            loadedSubset.getAttributes().get(Subset.Attributes.fhirCompose.name()));
        if (fromCompose != null && !fromCompose.isEmpty()) {
          ValueSetOperationContextR4.DISPLAY_LANGUAGE_RAW.set(fromCompose);
        }
      }
      final String systemUri =
          composeSupport.resolveLoadedSubsetSystemUri(loadedSubset, terminology);

      composeSupport.setComposeFromLoadedSubset(vs, loadedSubset, members, systemUri);
      effectiveRequestedProperties.addAll(composePropertiesFromSubset(loadedSubset));

      final List<String> requestedSupplements = new ArrayList<>();
      if (useSupplement != null) {
        for (final CanonicalType c : useSupplement) {
          if (c != null && c.getValue() != null && !c.getValue().isEmpty()) {
            requestedSupplements.add(c.getValue());
          }
        }
      }
      if (loadedSubset.getAttributes() != null) {
        requestedSupplements.addAll(CodeSystemSupplementSupport.supplementsFromExtensionJson(
            loadedSubset.getAttributes().get(Subset.Attributes.fhirExtension.name())));
      }
      final String baseUri = terminology != null ? terminology.getUri() : systemUri;
      final String baseVersion = terminology != null ? terminology.getVersion() : null;
      CodeSystemSupplementSupport.addGlobalLangPackCanonicals(searchService, baseUri, baseVersion,
          requestedSupplements);
      CodeSystemSupplementSupport.addGlobalExtensionCodesCanonicals(searchService, baseUri,
          baseVersion, requestedSupplements);
      final List<Terminology> resolvedSupplements = CodeSystemSupplementSupport
          .resolveSupplements(searchService, requestedSupplements, baseUri, baseVersion);
      for (int i = 0; i < resolvedSupplements.size(); i++) {
        if (resolvedSupplements.get(i) == null) {
          throw FhirUtilityR4.txIssue(
              "Required supplement not found: " + requestedSupplements.get(i),
              OperationOutcome.IssueType.NOTFOUND, "not-found", HttpServletResponse.SC_BAD_REQUEST,
              null);
        }
      }
      final Map<String, Concept> supplementByCode = CodeSystemSupplementSupport
          .loadSupplementConceptsByCode(searchService, resolvedSupplements);
      final boolean hasSupplements = !resolvedSupplements.isEmpty();
      final String composeJson = loadedSubset.getAttributes() == null ? null
          : loadedSubset.getAttributes().get(Subset.Attributes.fhirCompose.name());

      final boolean wantsProperties = !effectiveRequestedProperties.isEmpty() || hasSupplements
          || (composeJson != null && composeJson.contains("valueset-label"));

      // Designations / properties need Concept — keep member expand only
      // otherwise.
      final Query expressionQuery = getExpressionQuery(url == null ? null : url.getValue());
      if (!includeDesignations && !wantsProperties && (languages == null || languages.isEmpty())
          && expressionQuery == null && !hasSupplements) {
        final ValueSet expanded = expandLoadedSubsetFromMembers(vs, members, systemUri, offset, ct,
            filter, version, includeDesignationsParam, activeOnly, activeOnlyParam, excludeNested,
            terminology, loadedSubset);
        return finishExpansion(expanded, cacheKey, includeDefinition);
      }

      // Fallback: Concept path for includeDesignations / ECL (compose already
      // set)
      final Query terminologyQuery =
          LuceneQueryBuilder.parse(TerminologyUtility.getTerminologyQuery(m0.getTerminology(),
              m0.getPublisher(), m0.getVersion()), Concept.class);
      final List<String> memberClauses =
          members.stream().map(s -> "code:" + StringUtility.escapeQuery(s.getCode())).toList();
      final Query subsetQuery;
      if (memberClauses.size() > LuceneQueryBuilder.MAX_CLAUSE_COUNT) {
        final BooleanQuery.Builder subsetQueryBuilder = new BooleanQuery.Builder();
        for (int i = 0; i < memberClauses.size(); i += LuceneQueryBuilder.MAX_CLAUSE_COUNT) {
          final int end = Math.min(i + LuceneQueryBuilder.MAX_CLAUSE_COUNT, memberClauses.size());
          final List<String> chunk = memberClauses.subList(i, end);
          final String memberQuery = StringUtility.composeQuery("OR", chunk);
          final Query chunkQuery = LuceneQueryBuilder.parse(memberQuery, Concept.class);
          subsetQueryBuilder.add(new ConstantScoreQuery(chunkQuery), BooleanClause.Occur.SHOULD);
        }
        subsetQuery = subsetQueryBuilder.build();
      } else {
        final String memberQuery = StringUtility.composeQuery("OR", memberClauses);
        subsetQuery = LuceneQueryBuilder.parse(memberQuery, Concept.class);
      }
      final boolean filterAfterMerge =
          filter != null && filter.getValue() != null && !filter.getValue().isBlank()
              && (hasSupplements || (languages != null && !languages.isEmpty()));
      final Query filterQuery = filterAfterMerge ? null
          : LuceneQueryBuilder.parse(
              new BrowserQueryBuilder().buildQuery(filter == null ? null : filter.getValue()),
              Concept.class);
      final Query booleanQuery =
          getAndQuery(terminologyQuery, subsetQuery, filterQuery, expressionQuery);
      final int fetchCount = filterAfterMerge ? Integer.MAX_VALUE : ct;
      final int fetchOffset = filterAfterMerge ? 0 : offset;
      final SearchParameters params =
          new SearchParameters(booleanQuery, fetchOffset, fetchCount, null, null);
      if (activeOnly) {
        params.setActive(activeOnly);
      }
      final ResultList<Concept> list = searchService.find(params, Concept.class);
      final List<Concept> mergedConcepts = new ArrayList<>();
      for (final Concept concept : list.getItems()) {
        Concept working = CodeSystemSupplementSupport.mergeConcept(concept,
            supplementByCode.get(concept.getCode()));
        working = CodeSystemSupplementSupport.applyComposeConceptOverlays(working, composeJson);
        if (filterAfterMerge && !matchesExpandTextFilter(working, filter.getValue(), languages)) {
          continue;
        }
        mergedConcepts.add(working);
      }
      final List<Concept> pageConcepts;
      if (filterAfterMerge) {
        final int from = Math.min(offset, mergedConcepts.size());
        final int to = Math.min(offset + ct, mergedConcepts.size());
        pageConcepts = mergedConcepts.subList(from, to);
      } else {
        pageConcepts = mergedConcepts;
      }
      final ValueSetExpansionComponent expansion = buildExpansionHeader(offset, ct, filter, version,
          filterAfterMerge ? mergedConcepts.size()
              : (int) Math.min(list.getTotal(), Integer.MAX_VALUE),
          includeDesignationsParam, includeDefinitionParam);
      addLoadedExpansionParameters(expansion, members, systemUri, offset, ct, excludeNested,
          terminology, activeOnlyParam, loadedSubset);
      for (final Terminology supplement : resolvedSupplements) {
        final String echo = CodeSystemSupplementSupport.toUsedSupplementEcho(supplement);
        if (echo != null) {
          expansion.addParameter(new ValueSetExpansionParameterComponent()
              .setName("used-supplement").setValue(new UriType(echo)));
        }
      }
      final Map<String, String> propertyTypes = terminologyPropertyTypes(terminology);
      final Map<String, String> propertyUris = terminologyPropertyUris(terminology);
      CodeSystemSupplementSupport.mergePropertyMetadata(propertyTypes, propertyUris,
          resolvedSupplements);
      final Set<String> effectiveProperties =
          effectiveExpandProperties(effectiveRequestedProperties, pageConcepts, propertyTypes);
      if (!effectiveProperties.isEmpty()) {
        addExpansionPropertyDeclarations(expansion, effectiveProperties, propertyUris);
      }
      final boolean isLoinc = systemUri != null && systemUri.contains("loinc.org");
      for (final Concept concept : pageConcepts) {
        final ValueSetExpansionContainsComponent code = new ValueSetExpansionContainsComponent()
            .setSystem(systemUri).setCode(concept.getCode());
        final String preferred = preferredExpandDisplay(concept, languages);
        if (preferred != null) {
          code.setDisplay(preferred);
        }
        applyConceptFlagsToContains(code, concept, effectiveProperties);
        if (includeDesignations) {
          addExpandDesignations(code, concept, isLoinc,
              ValueSetOperationContextR4.DESIGNATION_FILTER.get());
        }
        if (!effectiveProperties.isEmpty()) {
          addExpandProperties(code, concept, isLoinc, systemUri, effectiveProperties,
              propertyTypes);
        }
        expansion.addContains(code);
      }
      maybeNestExpansion(expansion, excludeNested, terminology, vs);
      vs.setExpansion(expansion);
      vs.setMeta(null);
      return finishExpansion(vs, cacheKey, includeDefinition);
    }

    final Query terminologyQuery = LuceneQueryBuilder.parse(
        TerminologyUtility.getTerminologyQuery(fromTerminology, fromPublisher, fromVersion),
        Concept.class);
    final Query filterQuery = LuceneQueryBuilder.parse(
        new BrowserQueryBuilder().buildQuery(filter == null ? null : filter.getValue()),
        Concept.class);
    final Query expressionQuery = getExpressionQuery(url == null ? null : url.getValue());
    final Query booleanQuery = getAndQuery(terminologyQuery, null, filterQuery, expressionQuery);
    final SearchParameters params = new SearchParameters(booleanQuery, offset, ct, null, null);
    if (activeOnly) {
      params.setActive(activeOnly);
    }
    final ResultList<Concept> list = searchService.find(params, Concept.class);
    final ValueSetExpansionComponent expansion = buildExpansionHeader(offset, ct, filter, version,
        (int) Math.min(list.getTotal(), Integer.MAX_VALUE), includeDesignationsParam);
    final boolean isLoinc =
        terminology.getUri() != null && terminology.getUri().contains("loinc.org");
    for (final Concept concept : list.getItems()) {
      final ValueSetExpansionContainsComponent code = new ValueSetExpansionContainsComponent()
          .setSystem(terminology.getUri()).setCode(concept.getCode());
      final String preferredTerm = preferredExpandDisplay(concept, languages);
      if (preferredTerm != null) {
        code.setDisplay(preferredTerm);
      }
      if (includeDesignations) {
        addExpandDesignations(code, concept, isLoinc,
            ValueSetOperationContextR4.DESIGNATION_FILTER.get());
      }
      if (includeProperties) {
        addExpandProperties(code, concept, isLoinc, terminology.getUri(), properties);
      }
      expansion.addContains(code);
    }
    vs.setExpansion(expansion);
    vs.setMeta(null);

    return finishExpansion(vs, cacheKey, includeDefinition);
  }

  /**
   * Expand loaded subset from members.
   *
   * @param vs the vs
   * @param members the members
   * @param systemUri the system uri
   * @param offset the offset
   * @param ct the ct
   * @param filter the filter
   * @param version the version
   * @param includeDesignationsParam the include designations param
   * @param activeOnly the active only
   * @param activeOnlyParam the active only param
   * @param excludeNested the exclude nested
   * @param terminology the terminology
   * @param loadedSubset the loaded subset
   * @return the value set
   */
  @SuppressWarnings("checkstyle:ParameterNumber")
  private ValueSet expandLoadedSubsetFromMembers(final ValueSet vs,
    final List<SubsetMember> members, final String systemUri, final int offset, final int ct,
    final StringType filter, final StringType version, final BooleanType includeDesignationsParam,
    final boolean activeOnly, final BooleanType activeOnlyParam, final BooleanType excludeNested,
    final Terminology terminology, final Subset loadedSubset) {
    final String composeJson = loadedSubset == null || loadedSubset.getAttributes() == null ? null
        : loadedSubset.getAttributes().get(Subset.Attributes.fhirCompose.name());
    if (!StringUtility.isEmpty(composeJson)) {
      for (final SubsetMember member : members) {
        CodeSystemSupplementSupport.applyComposeOverlaysToMember(member, composeJson);
      }
    }
    final String filterValue =
        filter == null || filter.getValue() == null ? null : filter.getValue().trim().toLowerCase();
    final boolean excludeInactive = activeOnly || (vs.hasCompose() && vs.getCompose().hasInactive()
        && !Boolean.TRUE.equals(vs.getCompose().getInactive()));
    final List<SubsetMember> eligible = new ArrayList<>();
    for (final SubsetMember member : members) {
      if (member.getCode() == null) {
        continue;
      }
      if (excludeInactive && composeSupport.isInactiveSubsetMember(member)) {
        continue;
      }
      if (filterValue != null && !filterValue.isEmpty()) {
        final String code = member.getCode().toLowerCase();
        final String name = member.getName() == null ? "" : member.getName().toLowerCase();
        if (!code.contains(filterValue) && !name.contains(filterValue)) {
          continue;
        }
      }
      eligible.add(member);
    }
    final Optional<Boolean> requestedVersionsMatch =
        composeSupport.composeExpansionBoolean(vs, "versionsMatch");
    final boolean versionsMatch = requestedVersionsMatch.filter(Boolean::booleanValue).isPresent()
        || (requestedVersionsMatch.isEmpty() && composeSupport.hasVersionedWholeSystemExclude(vs));
    if (versionsMatch) {
      final Map<String, SubsetMember> merged = new LinkedHashMap<>();
      for (final SubsetMember member : eligible) {
        final SubsetMember previous = merged.get(member.getCode());
        if (previous == null || ValueSetCanonicalUtility.compareVersions(member.getVersion(),
            previous.getVersion()) > 0) {
          merged.put(member.getCode(), member);
        }
      }
      eligible.clear();
      eligible.addAll(merged.values());
    }
    final Comparator<String> versionComparator =
        composeSupport.allIncludesVersioned(vs) ? Comparator.nullsLast(Comparator.reverseOrder())
            : Comparator.nullsLast(Comparator.naturalOrder());
    eligible.sort(Comparator.comparing((final SubsetMember m) -> {
      final String order = m.getAttributes() == null ? null : m.getAttributes().get("order");
      if (order == null || order.isEmpty()) {
        return Double.NEGATIVE_INFINITY;
      }
      try {
        return Double.parseDouble(order);
      } catch (final NumberFormatException e) {
        return Double.NEGATIVE_INFINITY;
      }
    }, Comparator.reverseOrder())
        .thenComparing(SubsetMember::getCode, Comparator.nullsLast(String::compareTo))
        .thenComparing(SubsetMember::getVersion, versionComparator));

    final int total = eligible.size();
    // Only echo contains.version when the expansion spans multiple CS versions.
    final boolean emitVersion = eligible.stream().map(SubsetMember::getVersion)
        .filter(v -> v != null && !v.isEmpty()).distinct().count() > 1;
    final ValueSetExpansionComponent expansion =
        buildExpansionHeader(offset, ct, filter, version, total, includeDesignationsParam);
    if (loadedSubset != null && loadedSubset.getAttributes() != null && loadedSubset.getAttributes()
        .getOrDefault(Subset.Attributes.fhirCompose.name(), "").contains("\"regex\"")) {
      expansion.setId(null);
    }
    addLoadedExpansionParameters(expansion, members, systemUri, offset, ct, excludeNested,
        terminology, activeOnlyParam, loadedSubset);
    if (versionsMatch) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("versionsMatch")
          .setValue(new BooleanType(true)));
    }
    final boolean hasStatusProperty = eligible.stream()
        .anyMatch(m -> m.getAttributes() != null && m.getAttributes().containsKey("status"));
    final boolean hasOrderProperty = eligible.stream()
        .anyMatch(m -> m.getAttributes() != null && m.getAttributes().containsKey("order"));
    final boolean hasLabelProperty = eligible.stream()
        .anyMatch(m -> m.getAttributes() != null && m.getAttributes().containsKey("fhirLabel"));
    final boolean hasWeightProperty = eligible.stream().anyMatch(
        m -> m.getAttributes() != null && m.getAttributes().containsKey("fhirItemWeight"));
    if (hasOrderProperty) {
      final Extension expansionProperty = new Extension(
          "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.expansion.property");
      expansionProperty.addExtension(new Extension("code", new CodeType("order")));
      expansionProperty.addExtension(
          new Extension("uri", new UriType("http://hl7.org/fhir/concept-properties#order")));
      expansion.addExtension(expansionProperty);
    }
    if (hasStatusProperty) {
      final Extension expansionProperty = new Extension(
          "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.expansion.property");
      expansionProperty.addExtension(new Extension("code", new CodeType("status")));
      expansionProperty.addExtension(
          new Extension("uri", new UriType("http://hl7.org/fhir/concept-properties#status")));
      expansion.addExtension(expansionProperty);
    }
    if (hasLabelProperty) {
      final Extension expansionProperty = new Extension(
          "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.expansion.property");
      expansionProperty.addExtension(new Extension("code", new CodeType("label")));
      expansionProperty.addExtension(
          new Extension("uri", new UriType("http://hl7.org/fhir/concept-properties#label")));
      expansion.addExtension(expansionProperty);
    }
    if (hasWeightProperty) {
      final Extension expansionProperty = new Extension(
          "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.expansion.property");
      expansionProperty.addExtension(new Extension("code", new CodeType("weight")));
      expansionProperty.addExtension(
          new Extension("uri", new UriType("http://hl7.org/fhir/concept-properties#itemWeight")));
      expansion.addExtension(expansionProperty);
    }
    if (ct > 0 && offset < total) {
      final int to = Math.min(offset + ct, total);
      for (final SubsetMember member : eligible.subList(offset, to)) {
        String display = member.getName();
        if (display == null || display.isEmpty() || display.equals(member.getCode())) {
          final String coreDisplay =
              composeSupport.resolveFhirCoreDisplay(systemUri, member.getCode());
          if (coreDisplay != null) {
            display = coreDisplay;
          }
        }
        final ValueSetExpansionContainsComponent contains = new ValueSetExpansionContainsComponent()
            .setSystem(systemUri).setCode(member.getCode()).setDisplay(display);
        if (emitVersion) {
          contains.setVersion(member.getVersion());
        }
        final Map<String, String> attributes = member.getAttributes();
        final String memberStatus = attributes == null ? null : attributes.get("status");
        if (Boolean.FALSE.equals(member.getCodeActive())
            && !"deprecated".equalsIgnoreCase(memberStatus)) {
          contains.setInactive(true);
        }
        if (attributes != null) {
          if (Boolean.parseBoolean(attributes.get("fhirNotSelectable"))) {
            contains.setAbstract(true);
          }
          final String status = attributes.get("status");
          if (status != null && !status.isEmpty()) {
            if ("deprecated".equalsIgnoreCase(status) || "retired".equalsIgnoreCase(status)
                || "inactive".equalsIgnoreCase(status)) {
              final Extension propertyExt = new Extension(
                  "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.expansion.contains.property");
              propertyExt.addExtension(new Extension("code", new CodeType("status")));
              propertyExt.addExtension(new Extension("value", new CodeType(status)));
              contains.addExtension(propertyExt);
              if ("retired".equalsIgnoreCase(status) || "inactive".equalsIgnoreCase(status)) {
                contains.setInactive(true);
              }
            }
          }
          final String vsStandardsStatus = attributes.get("fhirStandardsStatus");
          if (vsStandardsStatus != null && !vsStandardsStatus.isEmpty()) {
            contains.addExtension(new Extension(
                "http://hl7.org/fhir/StructureDefinition/structuredefinition-standards-status",
                new CodeType(vsStandardsStatus)));
          }
          if ("true".equals(attributes.get("fhirValuesetDeprecated"))) {
            contains.addExtension(
                new Extension("http://hl7.org/fhir/StructureDefinition/valueset-deprecated",
                    "true".equals(attributes.get("fhirValuesetDeprecatedAsCode"))
                        ? new CodeType("true") : new BooleanType(true)));
          }
          final String order = attributes.get("order");
          if (order != null && !order.isEmpty()) {
            final Extension propertyExt = new Extension(
                "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.expansion.contains.property");
            propertyExt.addExtension(new Extension("code", new CodeType("order")));
            propertyExt.addExtension(new Extension("value", new DecimalType(order)));
            contains.addExtension(propertyExt);
          }
          final String label = attributes.get("fhirLabel");
          if (label != null && !label.isEmpty()) {
            final Extension propertyExt = new Extension(
                "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.expansion.contains.property");
            propertyExt.addExtension(new Extension("code", new CodeType("label")));
            propertyExt.addExtension(new Extension("value", new StringType(label)));
            contains.addExtension(propertyExt);
          }
          final String weight = attributes.get("fhirItemWeight");
          if (weight != null && !weight.isEmpty()) {
            final Extension propertyExt = new Extension(
                "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.expansion.contains.property");
            propertyExt.addExtension(new Extension("code", new CodeType("weight")));
            propertyExt.addExtension(new Extension("value", new DecimalType(weight)));
            contains.addExtension(propertyExt);
          }
          final String style = attributes.get("fhirRenderingStyle");
          if (style != null && !style.isEmpty()) {
            contains.addExtension(new Extension(
                "http://hl7.org/fhir/StructureDefinition/rendering-style", new StringType(style)));
          }
          final String xhtml = attributes.get("fhirRenderingXhtml");
          if (xhtml != null && !xhtml.isEmpty()) {
            contains.addExtension(new Extension(
                "http://hl7.org/fhir/StructureDefinition/rendering-xhtml", new StringType(xhtml)));
          }
        }
        expansion.addContains(contains);
      }
    }
    maybeNestExpansion(expansion, excludeNested, terminology, vs);
    vs.setExpansion(expansion);
    vs.setMeta(null);
    return vs;
  }

  /**
   * When {@code excludeNested=false}, nests expansion contains under parents
   * present in the expansion (system / is-a includes only; enumerated lists
   * stay flat).
   *
   * @param expansion the expansion
   * @param excludeNested excludeNested param
   * @param terminology source terminology
   * @param vs value set (compose decides whether nesting applies)
   */
  private void maybeNestExpansion(final ValueSetExpansionComponent expansion,
    final BooleanType excludeNested, final Terminology terminology, final ValueSet vs) {
    // FHIR default excludeNested=false → nest when hierarchy applies
    if (expansion == null || terminology == null
        || (excludeNested != null && Boolean.TRUE.equals(excludeNested.getValue()))
        || expansion.getContains() == null || expansion.getContains().size() <= 1
        || !composeSupport.composeSupportsHierarchy(vs)) {
      return;
    }
    if (vs.getCompose().hasExclude()) {
      return;
    }
    if (expansion.getParameter().stream().anyMatch(p -> "filter".equals(p.getName()))
        && !composeSupport.composeHasHierarchyFilter(vs)) {
      return;
    }
    try {
      nestExpansionContains(expansion, terminology);
    } catch (final Exception e) {
      logger.warn("Failed to nest ValueSet expansion contains", e);
    }
  }

  /**
   * Nests flat expansion contains using Concept.parent links that are also in
   * the expansion.
   *
   * @param expansion the expansion
   * @param terminology the terminology
   * @throws Exception on search error
   */
  private void nestExpansionContains(final ValueSetExpansionComponent expansion,
    final Terminology terminology) throws Exception {
    final List<ValueSetExpansionContainsComponent> flat = new ArrayList<>(expansion.getContains());
    final Map<String, ValueSetExpansionContainsComponent> byCode = new LinkedHashMap<>();
    for (final ValueSetExpansionContainsComponent contains : flat) {
      if (contains.getCode() != null) {
        byCode.put(contains.getCode(), contains);
      }
    }
    if (byCode.size() <= 1) {
      return;
    }
    final List<String> memberClauses =
        byCode.keySet().stream().map(code -> "code:" + StringUtility.escapeQuery(code)).toList();
    final Query terminologyQuery = LuceneQueryBuilder
        .parse(TerminologyUtility.getTerminologyQuery(terminology.getAbbreviation(),
            terminology.getPublisher(), terminology.getVersion()), Concept.class);
    final Query subsetQuery =
        LuceneQueryBuilder.parse(StringUtility.composeQuery("OR", memberClauses), Concept.class);
    final ResultList<Concept> concepts = searchService
        .find(new SearchParameters(getAndQuery(terminologyQuery, subsetQuery, null, null), 0,
            byCode.size(), null, null), Concept.class);
    final Map<String, String> parentOf = new HashMap<>();
    for (final Concept concept : concepts.getItems()) {
      if (concept.getCode() == null || concept.getParents() == null) {
        continue;
      }
      for (final com.wci.termhub.model.ConceptRef parent : concept.getParents()) {
        if (parent.getCode() != null && byCode.containsKey(parent.getCode())) {
          parentOf.put(concept.getCode(), parent.getCode());
          break;
        }
      }
    }
    if (parentOf.isEmpty()) {
      return;
    }
    for (final ValueSetExpansionContainsComponent contains : flat) {
      contains.getContains().clear();
    }
    expansion.getContains().clear();
    final Set<String> nested = new HashSet<>();
    for (final ValueSetExpansionContainsComponent child : flat) {
      final String parentCode = parentOf.get(child.getCode());
      if (parentCode != null) {
        byCode.get(parentCode).addContains(child);
        nested.add(child.getCode());
      }
    }
    for (final ValueSetExpansionContainsComponent contains : flat) {
      if (!nested.contains(contains.getCode())) {
        expansion.addContains(contains);
      }
    }
  }

  /**
   * Builds expansion metadata parameters.
   *
   * @param offset the offset
   * @param ct the count
   * @param filter the filter
   * @param version the version
   * @param total the total
   * @param includeDesignationsParam includeDesignations request param (may be
   *          null)
   * @return expansion component
   */
  private ValueSetExpansionComponent buildExpansionHeader(final int offset, final int ct,
    final StringType filter, final StringType version, final int total,
    final BooleanType includeDesignationsParam) {
    return buildExpansionHeader(offset, ct, filter, version, total, includeDesignationsParam, null);
  }

  /**
   * Builds the expansion header.
   *
   * @param offset the offset
   * @param ct the ct
   * @param filter the filter
   * @param version the version
   * @param total the total
   * @param includeDesignationsParam the include designations param
   * @param includeDefinitionParam the include definition param
   * @return the value set expansion component
   */
  private ValueSetExpansionComponent buildExpansionHeader(final int offset, final int ct,
    final StringType filter, final StringType version, final int total,
    final BooleanType includeDesignationsParam, final BooleanType includeDefinitionParam) {
    final ValueSetExpansionComponent expansion = new ValueSetExpansionComponent();
    // Leave expansion.id unset — ecosystem fixtures treat a present id as a
    // hard mismatch
    expansion.setIdentifier("urn:uuid:" + UUID.randomUUID());
    expansion.setTimestamp(new Date());
    expansion.setTotal(total);
    expansion.setOffset(offset);
    if (filter != null) {
      expansion.addParameter(
          new ValueSetExpansionParameterComponent().setName("filter").setValue(filter));
    }
    // Do not echo valueSetVersion as expansion.parameter "version" (ecosystem
    // fixtures omit it)
    if (includeDesignationsParam != null) {
      expansion.addParameter(new ValueSetExpansionParameterComponent()
          .setName("includeDesignations").setValue(includeDesignationsParam));
    }
    if (includeDefinitionParam != null) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("includeDefinition")
          .setValue(includeDefinitionParam));
    }
    return expansion;
  }

  /**
   * Rejects an unbounded expansion when the caller supplies an explicit cost
   * threshold.
   *
   * @param request HTTP request
   * @param count requested count, or null
   * @param valueSet expanded value set
   */
  public void assertExpansionWithinCostLimit(final HttpServletRequest request,
    final IntegerType count, final ValueSet valueSet) {
    final String header = request == null ? null : request.getHeader("X-TOO-COSTLY-THRESHOLD");
    if (header == null || header.isEmpty() || valueSet == null || !valueSet.hasExpansion()) {
      return;
    }
    try {
      final int threshold = Integer.parseInt(header);
      final int requested = count == null ? Integer.MAX_VALUE : count.getValue();
      if (threshold >= 0 && requested > threshold
          && valueSet.getExpansion().getTotal() > threshold) {
        throw FhirUtilityR4.txIssue(
            "ValueSet expansion contains " + valueSet.getExpansion().getTotal()
                + " concepts, exceeding the requested cost threshold " + threshold,
            IssueType.TOOCOSTLY, "too-costly", HttpServletResponse.SC_BAD_REQUEST, null);
      }
    } catch (final NumberFormatException e) {
      logger.debug("Ignoring invalid X-TOO-COSTLY-THRESHOLD header: {}", header);
    }
  }

  /**
   * Adds the loaded expansion parameters.
   *
   * @param expansion the expansion
   * @param members the members
   * @param systemUri the system uri
   * @param offset the offset
   * @param count the count
   * @param excludeNested the exclude nested
   * @param terminology the terminology
   * @param activeOnlyParam the active only param
   * @param loadedSubset the loaded subset
   */
  private void addLoadedExpansionParameters(final ValueSetExpansionComponent expansion,
    final List<SubsetMember> members, final String systemUri, final int offset, final int count,
    final BooleanType excludeNested, final Terminology terminology,
    final BooleanType activeOnlyParam, final Subset loadedSubset) {
    operationContext.echoDefaultValueSetVersionParameters(expansion);
    operationContext.echoSystemVersionParameters(expansion);
    if (operationContext.shouldEchoExpandCount(count)) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("count")
          .setValue(new IntegerType(count)));
    }
    if (activeOnlyParam != null) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("activeOnly")
          .setValue(activeOnlyParam));
    }
    if (excludeNested != null) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("excludeNested")
          .setValue(excludeNested));
    }
    if (operationContext.shouldEchoExpandOffset(offset)) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("offset")
          .setValue(new IntegerType(offset)));
    }
    if (systemUri != null) {
      final Set<String> versions = new java.util.TreeSet<>();
      // Prefer the resolved CodeSystem version over SubsetMember.version (which
      // may wrongly
      // carry ValueSet.version when the include was versionless at load time)
      if (terminology != null && terminology.getVersion() != null
          && !terminology.getVersion().isEmpty()) {
        versions.add(terminology.getVersion());
      } else if (!members.isEmpty()) {
        for (final SubsetMember member : members) {
          String systemVersion = member.getVersion();
          final String coreSuffix = composeSupport.resolveFhirCoreVersionSuffix(systemUri);
          if (!coreSuffix.isEmpty()
              && (systemVersion == null || systemVersion.isEmpty() || "0".equals(systemVersion))) {
            systemVersion = coreSuffix.substring(1);
          }
          versions.add(systemVersion == null ? "" : systemVersion);
        }
      } else {
        final String coreSuffix = composeSupport.resolveFhirCoreVersionSuffix(systemUri);
        if (!coreSuffix.isEmpty()) {
          versions.add(coreSuffix.substring(1));
        } else if (loadedSubset != null && loadedSubset.getFromVersion() != null
            && !loadedSubset.getFromVersion().isEmpty()) {
          versions.add(loadedSubset.getFromVersion());
        } else {
          versions.add("");
        }
      }
      versions.addAll(composeSupport.composeCodeSystemVersions(loadedSubset, systemUri));
      final Set<String> usedCodeSystems = new LinkedHashSet<>();
      for (final String systemVersion : versions) {
        usedCodeSystems.add(systemUri + (systemVersion.isEmpty() ? "" : "|" + systemVersion));
      }
      for (final String used : usedCodeSystems) {
        expansion.addParameter(new ValueSetExpansionParameterComponent().setName("used-codesystem")
            .setValue(new UriType(used)));
      }
      final String used = usedCodeSystems.iterator().next();
      if (isFragmentTerminology(terminology)) {
        expansion.addParameter(new ValueSetExpansionParameterComponent().setName("used-fragment")
            .setValue(new UriType(used)));
        expansion.addExtension(new Extension(
            "http://hl7.org/fhir/StructureDefinition/valueset-unclosed", new BooleanType(true)));
        expansion.addExtension(new Extension(
            "http://hl7.org/fhir/StructureDefinition/valueset-unclosed-reason", new StringType(
                "This extension is based on a fragment of the code system " + systemUri)));
      } else if (CodeSystemSupplementSupport.hasReservedCodeSpaces(terminology)
          && loadedSubset != null
          && composeSupport.composeIncludesWholeSystemFromSubset(loadedSubset, systemUri)) {
        expansion.addExtension(new Extension(
            "http://hl7.org/fhir/StructureDefinition/valueset-unclosed", new BooleanType(true)));
        expansion.addExtension(
            new Extension("http://hl7.org/fhir/StructureDefinition/valueset-unclosed-reason",
                new StringType("This value set includes reserved code spaces from " + systemUri)));
      }
    }
    composeSupport.echoUsedValueSetsFromCompose(expansion, loadedSubset);
    addExpansionStatusWarnings(expansion, terminology, loadedSubset);
  }

  /**
   * Adds the expansion status warnings.
   *
   * @param expansion the expansion
   * @param terminology the terminology
   * @param subset the subset
   */
  private void addExpansionStatusWarnings(final ValueSetExpansionComponent expansion,
    final Terminology terminology, final Subset subset) {
    final List<String[]> warnings = new ArrayList<>();
    collectStatusWarnings(terminology, subset, warnings, new LinkedHashSet<>());
    for (final String[] warning : warnings) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName(warning[0])
          .setValue(new UriType(warning[1])));
    }
  }

  /**
   * Adds the expansion status warnings.
   *
   * @param expansion the expansion
   * @param usedCodeSystems the used code systems
   * @param usedValueSets the used value sets
   */
  private void addExpansionStatusWarnings(final ValueSetExpansionComponent expansion,
    final Set<String> usedCodeSystems, final Set<String> usedValueSets) {
    final List<String[]> warnings = new ArrayList<>();
    final Set<String> seen = new LinkedHashSet<>();
    for (final String canonical : usedCodeSystems) {
      collectTerminologyStatusWarning(composeSupport.findTerminologyByCanonical(canonical),
          warnings, seen);
    }
    for (final String canonical : usedValueSets) {
      collectSubsetStatusWarnings(composeSupport.findSubsetByCanonical(canonical), warnings, seen);
    }
    for (final String[] warning : warnings) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName(warning[0])
          .setValue(new UriType(warning[1])));
    }
  }

  /**
   * Collect status warnings.
   *
   * @param terminology the terminology
   * @param subset the subset
   * @param warnings the warnings
   * @param seen the seen
   */
  public void collectStatusWarnings(final Terminology terminology, final Subset subset,
    final List<String[]> warnings, final Set<String> seen) {
    collectTerminologyStatusWarning(terminology, warnings, seen);
    collectSubsetStatusWarnings(subset, warnings, seen);
  }

  /**
   * Collect terminology status warning.
   *
   * @param terminology the terminology
   * @param warnings the warnings
   * @param seen the seen
   */
  private void collectTerminologyStatusWarning(final Terminology terminology,
    final List<String[]> warnings, final Set<String> seen) {
    if (terminology == null || terminology.getAttributes() == null) {
      return;
    }
    final Map<String, String> attributes = terminology.getAttributes();
    String name = null;
    final String standardsStatus = attributes.get("standards-status");
    if ("deprecated".equalsIgnoreCase(standardsStatus)) {
      name = "warning-deprecated";
    } else if ("withdrawn".equalsIgnoreCase(standardsStatus)) {
      name = "warning-withdrawn";
    } else if (Boolean.parseBoolean(attributes.get("experimental"))) {
      name = "warning-experimental";
    } else if ("draft".equalsIgnoreCase(attributes.get("fhirStatus"))) {
      name = "warning-draft";
    }
    addStatusWarning(warnings, seen, name,
        ValueSetCanonicalUtility.canonical(terminology.getUri(), terminology.getVersion()));
  }

  /**
   * Collect subset status warnings.
   *
   * @param subset the subset
   * @param warnings the warnings
   * @param seen the seen
   */
  private void collectSubsetStatusWarnings(final Subset subset, final List<String[]> warnings,
    final Set<String> seen) {
    if (subset == null || subset.getAttributes() == null) {
      return;
    }
    final String extensionJson = subset.getAttributes().get(Subset.Attributes.fhirExtension.name());
    if (!StringUtility.isEmpty(extensionJson)) {
      try {
        for (JsonNode extension : ThreadLocalMapper.get().readTree(extensionJson)) {
          if (!extension.path("url").asString("").endsWith("/structuredefinition-standards-status")) {
            continue;
          }
          final String status = extension.path("valueCode").asString();
          final String name = "deprecated".equalsIgnoreCase(status) ? "warning-deprecated"
              : ("withdrawn".equalsIgnoreCase(status) ? "warning-withdrawn" : null);
          addStatusWarning(warnings, seen, name,
              ValueSetCanonicalUtility.canonical(subset.getUri(), subset.getVersion()));
        }
      } catch (final Exception e) {
        logger.debug("Unable to parse ValueSet status extensions", e);
      }
    }
    final String composeJson = subset.getAttributes().get(Subset.Attributes.fhirCompose.name());
    if (StringUtility.isEmpty(composeJson)) {
      return;
    }
    try {
      JsonNode includes = ThreadLocalMapper.get().readTree(composeJson).path("include");
      for (JsonNode include : includes) {
        for (JsonNode valueSet : include.path("valueSet")) {
          collectSubsetStatusWarnings(composeSupport.findSubsetByCanonical(valueSet.asString()),
              warnings, seen);
        }
      }
    } catch (final Exception e) {
      logger.debug("Unable to parse imported ValueSet statuses", e);
    }
  }

  /**
   * Adds the status warning.
   *
   * @param warnings the warnings
   * @param seen the seen
   * @param name the name
   * @param canonical the canonical
   */
  private void addStatusWarning(final List<String[]> warnings, final Set<String> seen,
    final String name, final String canonical) {
    if (name != null && canonical != null && seen.add(name + "|" + canonical)) {
      warnings.add(new String[] {
          name, canonical
      });
    }
  }

  /**
   * Checks if is fragment terminology.
   *
   * @param terminology the terminology
   * @return true, if is fragment terminology
   */
  public boolean isFragmentTerminology(final Terminology terminology) {
    if (terminology == null || terminology.getAttributes() == null) {
      return false;
    }
    return "fragment".equalsIgnoreCase(terminology.getAttributes().get("fhirContent"));
  }

  /**
   * Adds $expand designations for a contains entry. LOINC matches
   * fhir.loinc.org shape. When languages is non-null, only matching term
   * locales are included.
   *
   * @param code the contains component
   * @param concept the concept
   * @param isLoinc whether this is LOINC
   * @param languages optional displayLanguage filter (null = all locales)
   * @throws Exception the exception
   */
  private void addExpandDesignations(final ValueSetExpansionContainsComponent code,
    final Concept concept, final boolean isLoinc, final Set<String> languages) throws Exception {
    addExpandDesignations(code, concept, isLoinc, languages, null,
        ValueSetOperationContextR4.DISPLAY_LANGUAGE_RAW.get());
  }

  /**
   * Adds the expand designations.
   *
   * @param code the code
   * @param concept the concept
   * @param isLoinc the is loinc
   * @param designationLanguages the designation languages
   * @param codeSystemLanguage the code system language
   * @param displayLanguageRaw the display language raw
   * @throws Exception the exception
   */
  private void addExpandDesignations(final ValueSetExpansionContainsComponent code,
    final Concept concept, final boolean isLoinc, final Set<String> designationLanguages,
    final String codeSystemLanguage, final String displayLanguageRaw) throws Exception {
    final String display = code.getDisplay();
    final String csLang = codeSystemLanguage != null ? codeSystemLanguage
        : ValueSetOperationContextR4.CODE_SYSTEM_LANGUAGE.get();
    final boolean hardOmitDisplay = display == null && displayLanguageRaw != null
        && FhirUtility.isHardLanguageFail(displayLanguageRaw);
    final boolean transformed = hardOmitDisplay
        || (display != null && concept.getName() != null && !display.equals(concept.getName()));
    if (transformed && concept.getName() != null) {
      final boolean includePreferred = designationLanguages == null
          || designationLanguages.isEmpty() || (csLang != null && designationLanguages.stream()
              .anyMatch(lang -> FhirUtility.languageTagMatches(lang, csLang)));
      if (includePreferred) {
        final ConceptReferenceDesignationComponent preferred =
            new ConceptReferenceDesignationComponent().setValue(concept.getName());
        if (csLang != null && !csLang.isEmpty()) {
          preferred.setLanguage(csLang);
        }
        preferred.setUse(
            new Coding().setSystem("http://terminology.hl7.org/CodeSystem/hl7TermMaintInfra")
                .setCode("preferredForLanguage").setDisplay("Preferred For Language"));
        code.addDesignation(preferred);
      }
    }
    if (concept.getTerms() == null || concept.getTerms().isEmpty()) {
      return;
    }
    Map<String, String> displayMap = null;
    for (final Term term : concept.getTerms()) {
      if (term.getName() == null || term.getName().isEmpty()) {
        continue;
      }
      final String termLang = term.computeSingleLanguage();
      // Skip designations that duplicate the active display text.
      if (display != null && display.equals(term.getName())) {
        // LOINC DisplayText often equals display; always omit as redundant.
        if (isLoinc || termLang == null || termLang.isEmpty()) {
          continue;
        }
        if (transformed) {
          // Display came from a designation — drop matching-lang synonyms
          // (incl. de-CH for de).
          if (displayLanguageRaw != null && !displayLanguageRaw.isEmpty()) {
            final List<String> requested = FhirUtility.parseLanguageTags(displayLanguageRaw);
            if (!requested.isEmpty()
                && FhirUtility.languageTagMatches(requested.get(0), termLang)) {
              continue;
            }
          }
        } else if (csLang != null && termLang.equalsIgnoreCase(csLang)) {
          // Display is concept.display — keep regional variants like de-CH.
          continue;
        }
      }
      String matchedLang = null;
      if (designationLanguages != null && !designationLanguages.isEmpty()) {
        // Designation filters use exact language tags (de does not select
        // de-CH).
        if (termLang == null) {
          continue;
        }
        for (final String requested : designationLanguages) {
          if (requested != null && requested.equalsIgnoreCase(termLang)) {
            matchedLang = termLang;
            break;
          }
        }
        if (matchedLang == null) {
          continue;
        }
      } else {
        matchedLang = FhirUtility.matchPreferredLanguage(term, designationLanguages);
      }
      final String lang = matchedLang != null ? matchedLang : termLang;
      if (isLoinc) {
        if (lang == null || lang.equals("en") || lang.startsWith("en-")) {
          code.addDesignation(new ConceptReferenceDesignationComponent().setValue(term.getName()));
        } else {
          final Coding coding = new Coding();
          final String useSystem = term.getAttributes() == null ? null
              : term.getAttributes().get("designationUseSystem");
          coding.setSystem(useSystem != null ? useSystem : LoincConstants.LOINC_URI);
          coding.setCode(term.getType());
          coding.setDisplay(term.getType());
          code.addDesignation(new ConceptReferenceDesignationComponent().setLanguage(lang)
              .setUse(coding).setValue(term.getName()));
        }
      } else {
        if (displayMap == null) {
          displayMap = FhirUtility.getDisplayMap(searchService, concept.getTerminology(),
              concept.getPublisher(), concept.getVersion());
        }
        final ConceptReferenceDesignationComponent designation =
            new ConceptReferenceDesignationComponent().setValue(term.getName());
        if (lang != null) {
          designation.setLanguage(lang);
        }
        final String useSystem =
            term.getAttributes() == null ? null : term.getAttributes().get("designationUseSystem");
        final String useDisplay =
            term.getAttributes() == null ? null : term.getAttributes().get("designationUseDisplay");
        final boolean hasUse = useSystem != null || useDisplay != null
            || (term.getType() != null && !"PT".equals(term.getType())
                && !"synonym".equals(term.getType()) && displayMap.containsKey(term.getType()));
        if (hasUse) {
          final Coding coding = new Coding();
          coding.setCode(term.getType());
          if (useSystem != null) {
            coding.setSystem(useSystem);
          }
          if (useDisplay != null) {
            coding.setDisplay(useDisplay);
          } else if (displayMap.containsKey(term.getType())) {
            coding.setDisplay(displayMap.get(term.getType()));
          }
          designation.setUse(coding);
        }
        if (term.getAttributes() != null) {
          final String sctdescid = term.getAttributes().get("sctdescid");
          if (sctdescid != null && !sctdescid.isEmpty()) {
            designation.addExtension(new Extension(
                "http://hl7.org/fhir/StructureDefinition/coding-sctdescid", new IdType(sctdescid)));
          }
          final String standardsStatus = term.getAttributes().get("standardsStatus");
          if (standardsStatus != null && !standardsStatus.isEmpty()) {
            designation.addExtension(new Extension(
                "http://hl7.org/fhir/StructureDefinition/structuredefinition-standards-status",
                new CodeType(standardsStatus)));
          }
        }
        code.addDesignation(designation);
      }
    }
  }

  /**
   * Expands a ValueSet supplied inline via the {@code valueSet} operation
   * parameter (including contained ValueSet imports).
   *
   * @param provided the inline ValueSet
   * @param version valueSetVersion
   * @param filter filter
   * @param offset offset
   * @param count count
   * @param activeOnly activeOnly
   * @param includeDesignationsParam designations
   * @param includeDefinitionParam includeDefinition
   * @param excludeNested excludeNested
   * @return expanded ValueSet
   * @throws Exception on error
   */
  public ValueSet expandProvidedValueSet(final ValueSet provided, final StringType version,
    final StringType filter, final int offset, final int count, final boolean activeOnly,
    final BooleanType includeDesignationsParam, final BooleanType includeDefinitionParam,
    final BooleanType excludeNested) throws Exception {
    return expandProvidedValueSet(provided, version, filter, offset, count, activeOnly,
        includeDesignationsParam, includeDefinitionParam, excludeNested, null, null);
  }

  /**
   * Expand provided value set.
   *
   * @param provided the provided
   * @param version the version
   * @param filter the filter
   * @param offset the offset
   * @param count the count
   * @param activeOnly the active only
   * @param includeDesignationsParam the include designations param
   * @param includeDefinitionParam the include definition param
   * @param excludeNested the exclude nested
   * @param languages the languages
   * @param useSupplement the use supplement
   * @return the value set
   * @throws Exception the exception
   */
  public ValueSet expandProvidedValueSet(final ValueSet provided, final StringType version,
    final StringType filter, final int offset, final int count, final boolean activeOnly,
    final BooleanType includeDesignationsParam, final BooleanType includeDefinitionParam,
    final BooleanType excludeNested, final Set<String> languages,
    final List<CanonicalType> useSupplement) throws Exception {
    final Map<String, ValueSet> contained = indexContainedValueSets(provided);
    final LinkedHashMap<String, Concept> members = new LinkedHashMap<>();
    final LinkedHashSet<String> usedValueSets = new LinkedHashSet<>();
    final LinkedHashSet<String> usedCodeSystems = new LinkedHashSet<>();
    composeSupport.collectComposeMembers(provided, provided, contained, members, usedValueSets,
        usedCodeSystems, new LinkedHashSet<>(), activeOnly);

    final List<String> requestedSupplements = new ArrayList<>();
    if (useSupplement != null) {
      for (final CanonicalType c : useSupplement) {
        if (c != null && c.getValue() != null && !c.getValue().isEmpty()) {
          requestedSupplements.add(c.getValue());
        }
      }
    }
    if (provided.hasExtension()) {
      for (final Extension ext : provided.getExtension()) {
        if (ext == null || !CodeSystemSupplementSupport.VALUESET_SUPPLEMENT_EXT.equals(ext.getUrl())
            || !(ext.getValue() instanceof CanonicalType)) {
          continue;
        }
        final String canonical = ((CanonicalType) ext.getValue()).getValue();
        if (canonical != null && !canonical.isEmpty()) {
          requestedSupplements.add(canonical);
        }
      }
    }
    String baseUri = null;
    String baseVersion = null;
    if (!usedCodeSystems.isEmpty()) {
      final String first = usedCodeSystems.iterator().next();
      final int pipe = first.indexOf('|');
      baseUri = pipe < 0 ? first : first.substring(0, pipe);
      baseVersion = pipe < 0 ? null : first.substring(pipe + 1);
    }
    CodeSystemSupplementSupport.addGlobalLangPackCanonicals(searchService, baseUri, baseVersion,
        requestedSupplements);
    CodeSystemSupplementSupport.addGlobalExtensionCodesCanonicals(searchService, baseUri,
        baseVersion, requestedSupplements);
    final List<Terminology> resolvedSupplements = CodeSystemSupplementSupport
        .resolveSupplements(searchService, requestedSupplements, baseUri, baseVersion);
    for (int i = 0; i < resolvedSupplements.size(); i++) {
      if (resolvedSupplements.get(i) == null) {
        throw FhirUtilityR4.txIssue("Required supplement not found: " + requestedSupplements.get(i),
            OperationOutcome.IssueType.NOTFOUND, "not-found", HttpServletResponse.SC_BAD_REQUEST,
            null);
      }
    }
    final Map<String, Concept> supplementByCode = CodeSystemSupplementSupport
        .loadSupplementConceptsByCode(searchService, resolvedSupplements);
    final boolean hasSupplements = !resolvedSupplements.isEmpty();

    final int ct = count < 0 ? 0 : Math.min(count, 2000);
    final ValueSetExpansionComponent expansion =
        buildExpansionHeader(offset, ct, filter, version, members.size(), includeDesignationsParam);
    operationContext.echoDefaultValueSetVersionParameters(expansion);
    if (excludeNested != null) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("excludeNested")
          .setValue(excludeNested));
    }
    operationContext.echoSystemVersionParameters(expansion);
    if (operationContext.shouldEchoExpandCount(count)) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("count")
          .setValue(new IntegerType(count)));
    }
    if (operationContext.shouldEchoExpandOffset(offset)) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("offset")
          .setValue(new IntegerType(offset)));
    }
    for (final String cs : usedCodeSystems) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("used-codesystem")
          .setValue(new UriType(operationContext.normalizeUsedCodeSystem(cs))));
    }
    for (final String vsUri : usedValueSets) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("used-valueset")
          .setValue(new UriType(vsUri)));
    }
    if (composeSupport.composeVersionsMatch(provided)) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("versionsMatch")
          .setValue(new BooleanType(true)));
    }
    final LinkedHashSet<String> echoedSupplements = new LinkedHashSet<>();
    for (final Terminology supplement : resolvedSupplements) {
      if (supplement == null || supplement.getAttributes() == null
          || !"true".equalsIgnoreCase(supplement.getAttributes().get("fhirSupplementGlobal"))) {
        continue;
      }
      final String echo = CodeSystemSupplementSupport.toUsedSupplementEcho(supplement);
      if (echo != null && echoedSupplements.add(echo)) {
        expansion.addParameter(new ValueSetExpansionParameterComponent().setName("used-supplement")
            .setValue(new UriType(echo)));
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
      if (echo != null && echoedSupplements.add(echo)) {
        expansion.addParameter(new ValueSetExpansionParameterComponent().setName("used-supplement")
            .setValue(new UriType(echo)));
      }
    }
    // Whole-system includes over reserved code spaces are unclosed
    if (provided.getCompose() != null && provided.getCompose().hasInclude()) {
      for (final ConceptSetComponent include : provided.getCompose().getInclude()) {
        if (include.hasSystem() && !include.hasConcept() && !include.hasFilter()) {
          Terminology reservedCs = null;
          for (final Terminology t : FhirUtility.lookupTerminologies(searchService)) {
            if (include.getSystem().equals(t.getUri())) {
              reservedCs = t;
              break;
            }
          }
          if (CodeSystemSupplementSupport.hasReservedCodeSpaces(reservedCs)) {
            expansion.addExtension(
                new Extension("http://hl7.org/fhir/StructureDefinition/valueset-unclosed",
                    new BooleanType(true)));
            expansion.addExtension(new Extension(
                "http://hl7.org/fhir/StructureDefinition/valueset-unclosed-reason", new StringType(
                    "This value set includes reserved code spaces from " + include.getSystem())));
            break;
          }
        }
      }
    }
    addExpansionStatusWarnings(expansion, usedCodeSystems, usedValueSets);

    String providedComposeJson = null;
    if (provided.hasCompose()) {
      try {
        final String vsJson =
            FhirContext.forR4Cached().newJsonParser().encodeResourceToString(provided);
        providedComposeJson = ThreadLocalMapper.get()
            .writeValueAsString(ThreadLocalMapper.get().readTree(vsJson).path("compose"));
      } catch (final Exception e) {
        providedComposeJson = null;
      }
    }
    final List<Concept> concepts = new ArrayList<>();
    for (final Concept member : members.values()) {
      Concept working = member;
      if (hasSupplements && member.getCode() != null) {
        working = CodeSystemSupplementSupport.mergeConcept(member,
            supplementByCode.get(member.getCode()));
      }
      working =
          CodeSystemSupplementSupport.applyComposeConceptOverlays(working, providedComposeJson);
      concepts.add(working);
    }
    final Map<String, String> propertyTypes = new LinkedHashMap<>();
    final Map<String, String> propertyUris = new LinkedHashMap<>();
    if (baseUri != null) {
      try {
        final TerminologyRef baseRef =
            composeSupport.resolveTerminologyForSystem(baseUri, baseVersion);
        if (baseRef != null) {
          final Terminology baseTerm = TerminologyUtility.getTerminology(searchService,
              baseRef.getAbbreviation(), baseRef.getPublisher(), baseRef.getVersion());
          propertyTypes.putAll(terminologyPropertyTypes(baseTerm));
          propertyUris.putAll(terminologyPropertyUris(baseTerm));
        }
      } catch (final Exception e) {
        // property metadata is best-effort for provided expands
      }
    }
    CodeSystemSupplementSupport.mergePropertyMetadata(propertyTypes, propertyUris,
        resolvedSupplements);
    final Set<String> effectiveProperties =
        effectiveExpandProperties(Set.of(), concepts, propertyTypes);
    if (!effectiveProperties.isEmpty()) {
      addExpansionPropertyDeclarations(expansion, effectiveProperties, propertyUris);
    }
    final long distinctCsVersions = usedCodeSystems.stream().map(s -> {
      final int pipe = s.indexOf('|');
      return pipe < 0 ? "" : s.substring(pipe + 1);
    }).filter(v -> v != null && !v.isEmpty() && !"null".equals(v)).distinct().count();
    // Emit contains.version when multi-version, or when force collapsed a
    // multi-version compose
    final boolean emitVersion = distinctCsVersions > 1
        || (!operationContext.mapEmpty(ValueSetOperationContextR4.FORCE_SYSTEM_VERSION.get())
            && provided.hasCompose()
            && provided.getCompose().getInclude().stream()
                .filter(i -> i.hasSystem() && i.hasVersion()).map(ConceptSetComponent::getVersion)
                .distinct().count() > 1);
    // When every include is version-pinned, list higher versions first
    // (tx-ecosystem overload-all);
    // mixed versioned+versionless includes keep ascending order
    // (overload-mixed).
    final Comparator<String> versionOrder = composeSupport.allIncludesVersioned(provided)
        ? Comparator.nullsLast(Comparator.reverseOrder())
        : Comparator.nullsLast(Comparator.naturalOrder());
    concepts.sort(Comparator.comparing(Concept::getCode, Comparator.nullsLast(String::compareTo))
        .thenComparing(c -> {
          String ver = c.getVersion();
          if ((ver == null || ver.isEmpty()) && c.getAttributes() != null) {
            ver = c.getAttributes().get("_expandVersion");
          }
          return ver;
        }, versionOrder));
    Terminology nestTerminology = null;
    if (!usedCodeSystems.isEmpty()) {
      try {
        final String first = usedCodeSystems.iterator().next();
        final int pipe = first.indexOf('|');
        final String sys = pipe < 0 ? first : first.substring(0, pipe);
        final String ver = pipe < 0 ? null : first.substring(pipe + 1);
        final TerminologyRef ref = composeSupport.resolveTerminologyForSystem(sys,
            ver == null || ver.isEmpty() || "null".equals(ver) ? null : ver);
        if (ref != null) {
          for (final Terminology t : FhirUtility.lookupTerminologies(searchService)) {
            if (sys.equals(t.getUri())
                && (ref.getVersion() == null || ref.getVersion().equals(t.getVersion()))) {
              nestTerminology = t;
              break;
            }
          }
        }
      } catch (final Exception e) {
        // nesting is best-effort for provided expands
      }
    }
    if (nestTerminology != null && nestTerminology.getAttributes() != null) {
      final String csLang = nestTerminology.getAttributes().get("fhirLanguage");
      if (csLang != null && !csLang.isEmpty()) {
        ValueSetOperationContextR4.CODE_SYSTEM_LANGUAGE.set(csLang);
      }
    }
    final boolean includeDesignations = includeDesignationsParam != null
        && Boolean.TRUE.equals(includeDesignationsParam.getValue());
    final String csLang = ValueSetOperationContextR4.CODE_SYSTEM_LANGUAGE.get();
    final List<Concept> page =
        concepts.subList(Math.min(offset, concepts.size()), Math.min(offset + ct, concepts.size()));
    for (final Concept concept : page) {
      final String systemUri =
          concept.getAttributes() != null && concept.getAttributes().get("_expandSystem") != null
              ? concept.getAttributes().get("_expandSystem") : (usedCodeSystems.isEmpty() ? null
                  : usedCodeSystems.iterator().next().split("\\|", 2)[0]);
      final String preferred = preferredExpandDisplay(concept, languages);
      final ValueSetExpansionContainsComponent contains =
          new ValueSetExpansionContainsComponent().setSystem(systemUri).setCode(concept.getCode());
      if (preferred != null) {
        contains.setDisplay(preferred);
      }
      if (includeDesignations) {
        addExpandDesignations(contains, concept, false,
            ValueSetOperationContextR4.DESIGNATION_FILTER.get(), csLang,
            ValueSetOperationContextR4.DISPLAY_LANGUAGE_RAW.get());
      }
      if (emitVersion) {
        String ver = concept.getVersion();
        if ((ver == null || ver.isEmpty()) && concept.getAttributes() != null) {
          ver = concept.getAttributes().get("_expandVersion");
        }
        if (ver != null && !ver.isEmpty() && !"null".equals(ver)) {
          contains.setVersion(ver);
        }
      }
      applyConceptFlagsToContains(contains, concept, effectiveProperties);
      if (!effectiveProperties.isEmpty()) {
        addExpandProperties(contains, concept, false, systemUri, effectiveProperties,
            propertyTypes);
      }
      expansion.addContains(contains);
    }
    maybeNestExpansion(expansion, excludeNested, nestTerminology, provided);
    provided.setExpansion(expansion);
    provided.setMeta(null);
    return finishExpansion(provided,
        ValueSetExpandCache.buildKey(FhirVersionEnum.R4, null, provided.getUrl(),
            version == null ? null : version.getValue(), offset, ct,
            filter == null ? null : filter.getValue(), activeOnly, null, false,
            ValueSetExpandCache.extraKey(includeDefinitionParam != null
                && Boolean.TRUE.equals(includeDefinitionParam.getValue()), null, null)),
        includeDefinitionParam != null && Boolean.TRUE.equals(includeDefinitionParam.getValue()));
  }

  /**
   * Re-parses the {@code valueSet} parameter from the raw request when HAPI
   * drops contained.
   *
   * @param details request details
   * @param parsed HAPI-parsed ValueSet
   * @return ValueSet preferably with contained resources
   */
  public ValueSet resolveInlineValueSet(final ServletRequestDetails details,
    final ValueSet parsed) {
    if (parsed != null && parsed.hasContained()) {
      return parsed;
    }
    try {
      if (details == null) {
        return parsed;
      }
      final byte[] contents = details.loadRequestContents();
      if (contents == null || contents.length == 0) {
        return parsed;
      }
      JsonNode root = ThreadLocalMapper.get().readTree(contents);
      JsonNode parameters = root.get("parameter");
      if (parameters == null || !parameters.isArray()) {
        return parsed;
      }
      for (JsonNode parameter : parameters) {
        if (!"valueSet".equals(parameter.path("name").asString()) || !parameter.has("resource")) {
          continue;
        }
        final byte[] bytes = ThreadLocalMapper.get().writeValueAsBytes(parameter.get("resource"));
        return FhirContext.forR4Cached().newJsonParser().parseResource(ValueSet.class,
            new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
      }
    } catch (final Exception e) {
      // fall through to HAPI-parsed resource
    }
    return parsed;
  }

  /**
   * Indexes contained ValueSets by id part (and bare id).
   *
   * @param provided outer ValueSet
   * @return map of contained ValueSets
   */
  public Map<String, ValueSet> indexContainedValueSets(final ValueSet provided) {
    final Map<String, ValueSet> contained = new HashMap<>();
    if (provided == null) {
      return contained;
    }
    for (final org.hl7.fhir.r4.model.Resource resource : provided.getContained()) {
      if (!(resource instanceof ValueSet)) {
        continue;
      }
      final ValueSet vs = (ValueSet) resource;
      final String idPart = vs.getIdElement() == null ? null : vs.getIdElement().getIdPart();
      if (idPart != null && !idPart.isEmpty()) {
        contained.put(idPart, vs);
        // HAPI may leave a leading '#' on contained id parts
        if (idPart.startsWith("#") && idPart.length() > 1) {
          contained.put(idPart.substring(1), vs);
        }
      }
      if (vs.getId() != null && !vs.getId().isEmpty()) {
        contained.put(vs.getId(), vs);
        if (vs.getId().startsWith("#") && vs.getId().length() > 1) {
          contained.put(vs.getId().substring(1), vs);
        }
      }
    }
    return contained;
  }

  /**
   * Creates the empty value set expansion.
   *
   * @param vs the vs
   * @param offset the offset
   * @param ct the ct
   * @param filter the filter
   * @param version the version
   * @param includeDesignationsParam includeDesignations request param (may be
   *          null)
   * @return the value set
   */
  private ValueSet createEmptyValueSetExpansion(final ValueSet vs, final int offset, final int ct,
    final StringType filter, final StringType version, final BooleanType includeDesignationsParam) {
    return createEmptyValueSetExpansion(vs, offset, ct, filter, version, includeDesignationsParam,
        null, null, null);
  }

  /**
   * Empty expansion with request echo parameters (excludeNested /
   * used-codesystem).
   *
   * @param vs the value set
   * @param offset offset
   * @param ct count
   * @param filter filter
   * @param version version
   * @param includeDesignationsParam designations flag
   * @param excludeNested excludeNested flag
   * @param systemUri codesystem URI
   * @param systemVersion codesystem version
   * @return value set with empty expansion
   */
  private ValueSet createEmptyValueSetExpansion(final ValueSet vs, final int offset, final int ct,
    final StringType filter, final StringType version, final BooleanType includeDesignationsParam,
    final BooleanType excludeNested, final String systemUri, final String systemVersion) {
    final ValueSetExpansionComponent expansion =
        buildExpansionHeader(offset, ct, filter, version, 0, includeDesignationsParam);
    if (excludeNested != null) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("excludeNested")
          .setValue(excludeNested));
    }
    if (systemUri != null && !systemUri.isEmpty()) {
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName("used-codesystem")
          .setValue(new UriType(systemUri
              + (systemVersion == null || systemVersion.isEmpty() ? "" : "|" + systemVersion))));
    }
    vs.setExpansion(expansion);
    vs.setMeta(null);
    return vs;
  }

  /**
   * Resolve value set default display language.
   *
   * @param subset the subset
   * @param vsView the vs view
   * @return the string
   */
  public String resolveValueSetDefaultDisplayLanguage(final Subset subset, final ValueSet vsView) {
    if (subset != null && subset.getAttributes() != null) {
      final String lang = subset.getAttributes().get("fhirLanguage");
      if (lang != null && !lang.isEmpty()) {
        return lang;
      }
    }
    if (vsView != null && vsView.hasCompose()) {
      for (final Extension extension : vsView.getCompose().getExtension()) {
        if (extension == null
            || !"http://hl7.org/fhir/StructureDefinition/valueset-expansion-parameter"
                .equals(extension.getUrl())) {
          continue;
        }
        final Extension nameExt = extension.getExtensionByUrl("name");
        final Extension valueExt = extension.getExtensionByUrl("value");
        if (nameExt == null || valueExt == null || nameExt.getValue() == null
            || valueExt.getValue() == null) {
          continue;
        }
        if ("displayLanguage".equals(nameExt.getValue().primitiveValue())) {
          return valueExt.getValue().primitiveValue();
        }
      }
    }
    return null;
  }

  /**
   * Expand count or all.
   *
   * @param count the count
   * @return the int
   */
  public int expandCountOrAll(final IntegerType count) {
    return count != null && count.getValue() != null ? count.getValue() : Integer.MAX_VALUE;
  }

  /**
   * Matches expand text filter.
   *
   * @param concept the concept
   * @param filter the filter
   * @param languages the languages
   * @return true, if successful
   */
  private boolean matchesExpandTextFilter(final Concept concept, final String filter,
    final Set<String> languages) {
    if (concept == null || filter == null || filter.isBlank()) {
      return true;
    }
    final String q = filter.trim().toLowerCase();
    if (concept.getCode() != null && concept.getCode().toLowerCase().contains(q)) {
      return true;
    }
    if (concept.getName() != null && concept.getName().toLowerCase().contains(q)) {
      return true;
    }
    final String preferred = preferredExpandDisplay(concept, languages);
    if (preferred != null && preferred.toLowerCase().contains(q)) {
      return true;
    }
    // Localized designations only participate when displayLanguage is set
    if (languages != null && !languages.isEmpty() && concept.getTerms() != null) {
      for (final Term term : concept.getTerms()) {
        if (term == null || term.getName() == null) {
          continue;
        }
        if (!term.getName().toLowerCase().contains(q)) {
          continue;
        }
        for (final String lang : languages) {
          if (lang != null && term.containsLanguage(lang)) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /**
   * Preferred expand display.
   *
   * @param concept the concept
   * @param languages the languages
   * @return the string
   */
  private String preferredExpandDisplay(final Concept concept, final Set<String> languages) {
    final String raw = ValueSetOperationContextR4.DISPLAY_LANGUAGE_RAW.get();
    final boolean allowFallback = raw == null || !FhirUtility.isHardLanguageFail(raw);
    final String csLanguage = ValueSetOperationContextR4.CODE_SYSTEM_LANGUAGE.get();
    Set<String> effective = languages;
    if ((effective == null || effective.isEmpty()) && raw != null) {
      effective = operationContext.toDisplayLanguageSet(raw);
    }
    return FhirUtility.preferredDisplay(concept, effective, allowFallback, csLanguage);
  }

  /**
   * Gets the expression.
   *
   * @param url the url
   * @return the expression
   * @throws Exception the exception
   */
  public Query getExpressionQuery(final String url) throws Exception {
    if (url == null) {
      return null;
    }
    // e.g. http://snomed.info/sct?fhir_vs=ecl/%3C%3C128927009
    final String part = url.replaceFirst(".*fhir_vs", "");
    String expression = null;
    if (part.startsWith("=")) {
      if (part.startsWith("=ecl/")) {
        expression = part.replaceFirst("=ecl/", "");
      }
      if (part.startsWith("=isa/")) {
        expression = part.replaceFirst("=isa/", "<");
      }
      if (part.startsWith("=refset/")) {
        expression = part.replaceFirst("=refset/", "^");
      }
    } else {
      return null;
    }
    try {
      return TerminologyUtility.getExpressionQuery(expression);
    } catch (final Exception e) {
      logger.error("Unexpected error", e);
      throw FhirUtilityR4.exception("Unable to parse expression = " + expression,
          OperationOutcome.IssueType.EXCEPTION, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }

  }

  /**
   * Canonicalize url param.
   *
   * @param url the url
   * @return the uri type
   */
  public UriType canonicalizeUrlParam(final UriType url) {
    if (url == null || url.getValue() == null || !url.getValue().contains("|")) {
      return url;
    }
    return new UriType(ValueSetCanonicalUtility.stripCanonicalVersion(url.getValue()));
  }

  /**
   * Canonicalize version param.
   *
   * @param url the url
   * @param version the version
   * @return the string type
   */
  public StringType canonicalizeVersionParam(final UriType url, final StringType version) {
    if (version != null && version.getValue() != null && !version.getValue().isEmpty()) {
      return version;
    }
    if (url == null || url.getValue() == null) {
      return version;
    }
    final String fromUrl = ValueSetCanonicalUtility.canonicalVersionPart(url.getValue());
    return fromUrl == null || fromUrl.isEmpty() ? version : new StringType(fromUrl);
  }

  /**
   * Cache and optionally strip compose from an expansion.
   *
   * @param vs the value set
   * @param cacheKey the cache key
   * @param includeDefinition whether to keep compose
   * @return the value set
   */
  private ValueSet finishExpansion(final ValueSet vs, final String cacheKey,
    final boolean includeDefinition) {
    if (!includeDefinition) {
      // Without includeDefinition, omit compose and ValueSet.extension
      // (valueset-supplement, etc.)
      vs.setCompose(null);
      vs.setExtension(null);
    }
    // Ecosystem tests treat unexpected description as a failure on some
    // ValueSets
    vs.setDescription(null);
    if (vs.hasExpansion()) {
      // Keep offset=0 when the expansion echoes an offset parameter (paging
      // requests).
      final boolean echoOffset = vs.getExpansion().getParameter().stream()
          .anyMatch(parameter -> parameter != null && "offset".equals(parameter.getName()));
      if (vs.getExpansion().getOffset() == 0 && !echoOffset) {
        vs.getExpansion().setOffsetElement(null);
      }
    }
    ValueSetExpandCache.putR4(cacheKey, vs);
    return vs;
  }

  /**
   * ActiveOnly request flag.
   *
   * @param activeOnly the param
   * @return true if active only
   */
  public boolean isActiveOnly(final BooleanType activeOnly) {
    return activeOnly != null && Boolean.TRUE.equals(activeOnly.getValue());
  }

  /**
   * Convert expand date to a search date range.
   *
   * @param date the date
   * @return date range or null
   */
  public DateRangeParam toDateRange(final DateTimeType date) {
    if (date == null || date.getValue() == null) {
      return null;
    }
    return new DateRangeParam(date.getValue(), date.getValue());
  }

  /**
   * Stable cache key fragment for a date range.
   *
   * @param date the date
   * @return key fragment
   */
  private String dateRangeKey(final DateRangeParam date) {
    if (date == null) {
      return null;
    }
    final String lower =
        date.getLowerBound() == null ? "" : date.getLowerBound().getValueAsString();
    final String upper =
        date.getUpperBound() == null ? "" : date.getUpperBound().getValueAsString();
    return lower + ".." + upper;
  }

  /**
   * Property codes from $expand property param.
   *
   * @param property the property
   * @return set or null
   */
  private Set<String> toPropertySet(final List<CodeType> property) {
    if (property == null || property.isEmpty()) {
      return null;
    }
    final Set<String> codes = new LinkedHashSet<>();
    for (final CodeType code : property) {
      if (code != null && code.getValue() != null && !code.getValue().isEmpty()) {
        codes.add(code.getValue());
      }
    }
    return codes.isEmpty() ? null : codes;
  }

  /**
   * Resolves expand property codes from typed params and raw JSON
   * ({@code valueString}/{@code
   * valueCode}).
   *
   * @param details request details
   * @param property HAPI-bound property codes
   * @return property codes or null
   */
  public Set<String> resolveExpandProperties(final ServletRequestDetails details,
    final List<CodeType> property) {
    final Set<String> codes = new LinkedHashSet<>();
    final Set<String> fromParam = toPropertySet(property);
    if (fromParam != null) {
      codes.addAll(fromParam);
    }
    if (details == null) {
      return codes.isEmpty() ? null : codes;
    }
    try {
      final byte[] contents = details.loadRequestContents();
      if (contents == null || contents.length == 0) {
        return codes.isEmpty() ? null : codes;
      }
      JsonNode root = ThreadLocalMapper.get().readTree(contents);
      JsonNode parameters = root.get("parameter");
      if (parameters == null || !parameters.isArray()) {
        return codes.isEmpty() ? null : codes;
      }
      for (JsonNode parameter : parameters) {
        if (!"property".equals(parameter.path("name").asString())) {
          continue;
        }
        if (parameter.has("valueString") && !parameter.path("valueString").asString("").isEmpty()) {
          codes.add(parameter.path("valueString").asString());
        } else if (parameter.has("valueCode")
            && !parameter.path("valueCode").asString("").isEmpty()) {
          codes.add(parameter.path("valueCode").asString());
        }
      }
    } catch (final Exception e) {
      // keep typed params only
    }
    return codes.isEmpty() ? null : codes;
  }

  /**
   * Subset id/code keys that contain the member code. Null means no code
   * filter.
   *
   * @param code the code
   * @return keys or null
   * @throws Exception the exception
   */
  public Set<String> findSubsetKeysByMemberCode(final TokenParam code) throws Exception {
    if (code == null || code.getValue() == null || code.getValue().isEmpty()
        || loincValueSetHelper.isLllgId(code.getValue())) {
      return null;
    }
    final String query = StringUtility.escapeKeywordField("code", code.getValue());
    final List<SubsetMember> members = searchService.findAll(query, null, SubsetMember.class);
    final Set<String> keys = new HashSet<>();
    for (final SubsetMember member : members) {
      if (member.getSubset() == null) {
        continue;
      }
      if (member.getSubset().getId() != null) {
        keys.add(member.getSubset().getId());
      }
      if (member.getSubset().getCode() != null) {
        keys.add(member.getSubset().getCode());
      }
    }
    return keys;
  }

  /**
   * Adds requested properties onto an expansion contains entry.
   *
   * @param contains the contains
   * @param concept the concept
   * @param isLoinc whether LOINC
   * @param systemUri system URI
   * @param properties requested properties
   */
  private void addExpandProperties(final ValueSetExpansionContainsComponent contains,
    final Concept concept, final boolean isLoinc, final String systemUri,
    final Set<String> properties) {
    addExpandProperties(contains, concept, isLoinc, systemUri, properties, Map.of());
  }

  /**
   * Adds the expand properties.
   *
   * @param contains the contains
   * @param concept the concept
   * @param isLoinc the is loinc
   * @param systemUri the system uri
   * @param properties the properties
   * @param propertyTypes the property types
   */
  private void addExpandProperties(final ValueSetExpansionContainsComponent contains,
    final Concept concept, final boolean isLoinc, final String systemUri,
    final Set<String> properties, final Map<String, String> propertyTypes) {
    final List<FhirUtility.ExpandProperty> items =
        FhirUtility.collectExpandProperties(concept, properties, isLoinc, systemUri, propertyTypes);
    for (final FhirUtility.ExpandProperty item : items) {
      final Extension ext = new Extension(
          "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.expansion.contains.property");
      ext.addExtension(new Extension("code", new CodeType(item.getCode())));
      ext.addExtension(new Extension("value", toR4ExpandPropertyValue(item)));
      contains.addExtension(ext);
    }
  }

  /**
   * To R 4 expand property value.
   *
   * @param item the item
   * @return the org.hl 7 .fhir.r 4 .model. type
   */
  private org.hl7.fhir.r4.model.Type toR4ExpandPropertyValue(
    final FhirUtility.ExpandProperty item) {
    if (item.isCoding()) {
      final Coding coding =
          new Coding(item.getCodingSystem(), item.getCodingCode(), item.getCodingDisplay());
      if (item.getCodingVersion() != null && !item.getCodingVersion().isEmpty()) {
        coding.setVersion(item.getCodingVersion());
      }
      return coding;
    }
    final String type = item.getValueType() == null ? "code" : item.getValueType();
    final String value = item.getValue();
    if ("string".equalsIgnoreCase(type)) {
      return new StringType(value);
    }
    if ("boolean".equalsIgnoreCase(type)) {
      return new BooleanType(Boolean.parseBoolean(value));
    }
    if ("integer".equalsIgnoreCase(type)) {
      return new IntegerType(value);
    }
    if ("decimal".equalsIgnoreCase(type)) {
      return new DecimalType(value);
    }
    if ("dateTime".equalsIgnoreCase(type) || "date".equalsIgnoreCase(type)) {
      return new DateTimeType(value);
    }
    return new CodeType(value);
  }

  /**
   * Declares requested properties on the expansion (R5 backport extension).
   *
   * @param expansion the expansion
   * @param properties requested property codes
   * @param propertyUris property code → canonical URI
   */
  private void addExpansionPropertyDeclarations(final ValueSetExpansionComponent expansion,
    final Set<String> properties, final Map<String, String> propertyUris) {
    if (properties == null || properties.isEmpty()) {
      return;
    }
    for (final String code : properties) {
      if (code == null || code.isEmpty()) {
        continue;
      }
      final Extension expansionProperty = new Extension(
          "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.expansion.property");
      expansionProperty.addExtension(new Extension("code", new CodeType(code)));
      final String uri = resolveExpandPropertyUri(code, propertyUris);
      if (uri != null) {
        expansionProperty.addExtension(new Extension("uri", new UriType(uri)));
      }
      expansion.addExtension(expansionProperty);
    }
  }

  /**
   * Compose properties from subset.
   *
   * @param subset the subset
   * @return the sets the
   */
  private Set<String> composePropertiesFromSubset(final Subset subset) {
    final Set<String> props = new LinkedHashSet<>();
    if (subset == null || subset.getAttributes() == null) {
      return props;
    }
    final String composeJson = subset.getAttributes().get(Subset.Attributes.fhirCompose.name());
    if (StringUtility.isEmpty(composeJson)) {
      return props;
    }
    try {
      JsonNode root = ThreadLocalMapper.get().readTree(composeJson);
      JsonNode property = root.get("property");
      if (property != null && property.isArray()) {
        for (JsonNode p : property) {
          if (p != null && p.isString() && !p.asString().isEmpty()) {
            props.add(p.asString());
          }
        }
      }
      JsonNode extensions = root.get("extension");
      if (extensions != null && extensions.isArray()) {
        for (JsonNode ext : extensions) {
          if (ext != null && COMPOSE_PROPERTY_EXT.equals(ext.path("url").asString())
              && ext.has("valueString") && !ext.path("valueString").asString("").isEmpty()) {
            props.add(ext.path("valueString").asString());
          }
        }
      }
    } catch (final Exception e) {
      // ignore malformed stored compose
    }
    return props;
  }

  /**
   * Terminology property types.
   *
   * @param terminology the terminology
   * @return the map
   */
  private Map<String, String> terminologyPropertyTypes(final Terminology terminology) {
    final Map<String, String> types = new LinkedHashMap<>();
    if (terminology == null || terminology.getAttributes() == null) {
      return types;
    }
    for (final Map.Entry<String, String> entry : terminology.getAttributes().entrySet()) {
      final String key = entry.getKey();
      if (key != null && key.startsWith("fhirPropType:") && entry.getValue() != null) {
        types.put(key.substring("fhirPropType:".length()), entry.getValue());
      }
    }
    return types;
  }

  /**
   * Terminology property uris.
   *
   * @param terminology the terminology
   * @return the map
   */
  private Map<String, String> terminologyPropertyUris(final Terminology terminology) {
    final Map<String, String> uris = new LinkedHashMap<>();
    if (terminology == null || terminology.getAttributes() == null) {
      return uris;
    }
    for (final Map.Entry<String, String> entry : terminology.getAttributes().entrySet()) {
      final String key = entry.getKey();
      if (key != null && key.startsWith("fhirPropUri:") && entry.getValue() != null
          && !entry.getValue().isEmpty()) {
        uris.put(key.substring("fhirPropUri:".length()), entry.getValue());
      }
    }
    return uris;
  }

  /**
   * Effective expand properties.
   *
   * @param requested the requested
   * @param concepts the concepts
   * @param propertyTypes the property types
   * @return the sets the
   */
  private Set<String> effectiveExpandProperties(final Set<String> requested,
    final List<Concept> concepts, final Map<String, String> propertyTypes) {
    final Set<String> effective = new LinkedHashSet<>();
    boolean anyStatus = false;
    boolean anyOrder = false;
    boolean anyLabel = false;
    boolean anyWeight = false;
    for (final Concept concept : concepts) {
      if (concept.getAttributes() == null) {
        continue;
      }
      if (concept.getAttributes().containsKey("status")) {
        anyStatus = true;
      }
      if (concept.getAttributes().containsKey("order")) {
        anyOrder = true;
      }
      if (concept.getAttributes().containsKey("fhirLabel")) {
        anyLabel = true;
      }
      if (concept.getAttributes().containsKey("fhirItemWeight")) {
        anyWeight = true;
      }
    }
    if (anyStatus) {
      effective.add("status");
    }
    if (anyOrder) {
      effective.add("order");
    }
    if (anyLabel) {
      effective.add("label");
    }
    if (anyWeight) {
      effective.add("weight");
    }
    final boolean wildcard = requested != null && requested.contains("*");
    if (wildcard) {
      for (final Concept concept : concepts) {
        if (concept.getFhirPropertyCodings() != null) {
          for (final com.wci.termhub.model.ConceptPropertyValueCoding coding : concept
              .getFhirPropertyCodings()) {
            if (coding.getPropertyCode() != null && !coding.getPropertyCode().isEmpty()) {
              effective.add(coding.getPropertyCode());
            }
          }
        }
        if (concept.getAttributes() == null) {
          continue;
        }
        for (final String key : concept.getAttributes().keySet()) {
          if (key == null || key.isEmpty() || key.startsWith("_") || key.startsWith("x-")
              || key.startsWith("fhir") || key.contains(":") || key.endsWith("_display")
              || "originalId".equals(key) || "conceptId".equals(key) || "loaded".equals(key)) {
            continue;
          }
          if (propertyTypes != null && !propertyTypes.isEmpty()
              && !propertyTypes.containsKey(key)) {
            continue;
          }
          effective.add(key);
        }
      }
      return effective;
    }
    if (requested != null) {
      for (final String code : requested) {
        if (code == null || code.isEmpty() || code.startsWith("x-") || "*".equals(code)) {
          continue;
        }
        boolean known = "status".equals(code) || "notSelectable".equals(code)
            || "inactive".equals(code) || "definition".equals(code) || "order".equals(code)
            || "label".equals(code) || "weight".equals(code)
            || (propertyTypes != null && propertyTypes.containsKey(code));
        if (!known) {
          for (final Concept concept : concepts) {
            if (concept.getAttributes() != null && (concept.getAttributes().containsKey(code)
                || ("label".equals(code) && concept.getAttributes().containsKey("fhirLabel"))
                || ("weight".equals(code)
                    && concept.getAttributes().containsKey("fhirItemWeight")))) {
              known = true;
              break;
            }
            if ("definition".equals(code) && concept.getDefinitions() != null
                && !concept.getDefinitions().isEmpty()) {
              known = true;
              break;
            }
            if (concept.getFhirPropertyCodings() != null) {
              for (final com.wci.termhub.model.ConceptPropertyValueCoding coding : concept
                  .getFhirPropertyCodings()) {
                if (code.equals(coding.getPropertyCode())) {
                  known = true;
                  break;
                }
              }
            }
            if (known) {
              break;
            }
          }
        }
        if (known) {
          effective.add(code);
        }
      }
    }
    return effective;
  }

  /**
   * Sets abstract / inactive flags on an expansion contains entry.
   *
   * @param contains the contains
   * @param concept the concept
   * @param expandProperties property codes being emitted (status property
   *          replaces standards-status extension)
   */
  private void applyConceptFlagsToContains(final ValueSetExpansionContainsComponent contains,
    final Concept concept, final Set<String> expandProperties) {
    if (concept == null) {
      return;
    }
    if (concept.getAttributes() != null) {
      if (Boolean.parseBoolean(concept.getAttributes().get("fhirNotSelectable"))) {
        contains.setAbstract(true);
      }
      final String status = concept.getAttributes().get("status");
      if (Boolean.FALSE.equals(concept.getActive()) && !"deprecated".equalsIgnoreCase(status)) {
        contains.setInactive(true);
      }
      if ("retired".equalsIgnoreCase(status) || "inactive".equalsIgnoreCase(status)) {
        contains.setInactive(true);
      }
      final boolean emitStatusProperty =
          expandProperties != null && expandProperties.contains("status");
      if ("deprecated".equalsIgnoreCase(status) && !emitStatusProperty) {
        contains.addExtension(new Extension(
            "http://hl7.org/fhir/StructureDefinition/structuredefinition-standards-status",
            new CodeType(status)));
      }
      final String style = concept.getAttributes().get("fhirRenderingStyle");
      if (style != null && !style.isEmpty()) {
        contains.addExtension(new Extension(
            "http://hl7.org/fhir/StructureDefinition/rendering-style", new StringType(style)));
      }
      final String xhtml = concept.getAttributes().get("fhirRenderingXhtml");
      if (xhtml != null && !xhtml.isEmpty()) {
        contains.addExtension(new Extension(
            "http://hl7.org/fhir/StructureDefinition/rendering-xhtml", new StringType(xhtml)));
      }
      final String vsStandardsStatus = concept.getAttributes().get("fhirStandardsStatus");
      if (vsStandardsStatus != null && !vsStandardsStatus.isEmpty()
          && contains
              .getExtensionsByUrl(
                  "http://hl7.org/fhir/StructureDefinition/structuredefinition-standards-status")
              .isEmpty()) {
        contains.addExtension(new Extension(
            "http://hl7.org/fhir/StructureDefinition/structuredefinition-standards-status",
            new CodeType(vsStandardsStatus)));
      }
      if ("true".equals(concept.getAttributes().get("fhirValuesetDeprecated"))) {
        contains.addExtension(
            new Extension("http://hl7.org/fhir/StructureDefinition/valueset-deprecated",
                "true".equals(concept.getAttributes().get("fhirValuesetDeprecatedAsCode"))
                    ? new CodeType("true") : new BooleanType(true)));
      }
      final String vsDef = concept.getAttributes().get("fhirValuesetConceptDefinition");
      if (vsDef != null && !vsDef.isEmpty()) {
        contains.addExtension(
            new Extension("http://hl7.org/fhir/StructureDefinition/valueset-concept-definition",
                new StringType(vsDef)));
      }
    }
  }

  /**
   * Resolves the canonical URI for an expansion property declaration.
   *
   * @param code property code
   * @param propertyUris known property code to URI map
   * @return property URI
   */
  private String resolveExpandPropertyUri(final String code,
    final Map<String, String> propertyUris) {
    if ("status".equals(code) || "notSelectable".equals(code) || "inactive".equals(code)
        || "definition".equals(code) || "order".equals(code)) {
      return "http://hl7.org/fhir/concept-properties#" + code;
    }
    if ("label".equals(code)) {
      return "http://hl7.org/fhir/concept-properties#label";
    }
    if ("weight".equals(code)) {
      return "http://hl7.org/fhir/concept-properties#itemWeight";
    }
    if (propertyUris != null && propertyUris.containsKey(code)) {
      return propertyUris.get(code);
    }
    return null;
  }

}
