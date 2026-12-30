/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.util;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.apache.commons.io.FileUtils;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.JsonNode;

import com.wci.termhub.algo.MarkLatestRunner;
import com.wci.termhub.algo.ProgressEvent;
import com.wci.termhub.algo.ProgressListener;
import com.wci.termhub.fhir.rest.r4.FhirUtilityR4;
import com.wci.termhub.fhir.rest.r5.FhirUtilityR5;
import com.wci.termhub.fhir.util.CodeSystemSupplementSupport;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ConceptRef;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Subset;
import com.wci.termhub.model.SubsetMember;
import com.wci.termhub.model.SubsetRef;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.model.TerminologyRef;
import com.wci.termhub.service.EntityRepositoryService;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Value set loader utility.
 */
public final class ValueSetLoaderUtil {

  /** The Constant logger. */
  private static final Logger LOGGER = LoggerFactory.getLogger(ValueSetLoaderUtil.class);

  /** The id map. Used by QA to map from test files to internal ids. */
  private static Map<String, String> idMap =
      new LinkedHashMap<String, String>(101 * 4 / 3, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, String> eldest) {
          return size() > 100;
        }
      };

  /** The value set write lock. */
  public static final ReentrantLock WRITE_LOCK = new ReentrantLock();

  /** The Constant contextR4. */
  private static final FhirContext FHIR_CONTEXT_R4 = FhirContext.forR4();

  /** The Constant contextR5. */
  private static final FhirContext FHIR_CONTEXT_R5 = FhirContext.forR5();

  /** Log and progress updates at this member interval during ValueSet indexing. */
  private static final int VALUESET_MEMBER_PROGRESS_LOG_INTERVAL = 500;

  /** Flush staged Concept.subset back-reference updates after this many distinct concepts. */
  private static final int CONCEPT_SUBSET_FLUSH_SIZE = 500;

  /** Regex shape with a quantified group containing another quantifier. */
  private static final Pattern NESTED_REGEX_QUANTIFIER =
      Pattern.compile("\\([^)]*[+*][^)]*\\)[+*{]");

  /**
   * Instantiates a new subset loader util.
   */
  private ValueSetLoaderUtil() {
    // Utility class
  }

  /**
   * Map original id.
   *
   * @param originalId the original id
   * @return the string
   */
  public static String mapOriginalId(final String originalId) {
    return idMap.get(originalId);
  }

  /**
   * Loads a FHIR ValueSet (R4 or R5) from JSON, maps to Subset/SubsetMember, and persists.
   *
   * @param <T> the generic type
   * @param service the repository service
   * @param file the file
   * @param type the type
   * @param listener the listener
   * @return the Subset id
   * @throws Exception on error
   */
  public static <T> T loadValueSet(final EntityRepositoryService service, final File file,
    final Class<T> type, final ProgressListener listener) throws Exception {
    return loadValueSet(service, file, type, listener, false, null);
  }

  /**
   * Loads a FHIR ValueSet (R4 or R5) from JSON, maps to Subset/SubsetMember,
   * and persists.
   *
   * @param <T> the generic type
   * @param service the repository service
   * @param file the file
   * @param type the type
   * @param listener the listener
   * @param isSyndicated the is syndicated
   * @param markLatestRunner optional runner for mark-latest (null to skip)
   * @return the Subset id
   * @throws Exception on error
   */
  public static <T> T loadValueSet(final EntityRepositoryService service, final File file,
    final Class<T> type, final ProgressListener listener, final Boolean isSyndicated,
    final MarkLatestRunner markLatestRunner) throws Exception {
    return loadValueSet(service, file, type, listener, isSyndicated, markLatestRunner, null);
  }

  /**
   * Loads a FHIR ValueSet (R4 or R5) from JSON, maps to Subset/SubsetMember,
   * and persists under the specified id.
   *
   * @param <T> the generic type
   * @param service the repository service
   * @param file the file
   * @param type the type
   * @param listener the listener
   * @param isSyndicated the is syndicated
   * @param markLatestRunner optional runner for mark-latest (null to skip)
   * @param forcedId the Subset id to use (null to generate one)
   * @return the Subset id
   * @throws Exception on error
   */
  @SuppressWarnings("unchecked")
  public static <T> T loadValueSet(final EntityRepositoryService service, final File file,
    final Class<T> type, final ProgressListener listener, final Boolean isSyndicated,
    final MarkLatestRunner markLatestRunner, final String forcedId) throws Exception {

    LOGGER.info("Loading Subset from JSON, isR5={}", type == org.hl7.fhir.r5.model.ValueSet.class);

    if (type == org.hl7.fhir.r4.model.ValueSet.class) {
      final String json = FileUtils.readFileToString(file, "UTF-8");
      final JsonNode originalRoot = ThreadLocalMapper.get().readTree(json);
      // HAPI R4 FilterOperator lacks child-of; sanitize so parse succeeds, then use Jackson ops
      final IParser parser = FHIR_CONTEXT_R4.newJsonParser();
      final org.hl7.fhir.r4.model.ValueSet vs = parser.parseResource(
          org.hl7.fhir.r4.model.ValueSet.class, sanitizeUnknownR4FilterOps(json));
      return (T) indexValueSetR4(service, vs, originalRoot, listener, isSyndicated,
          markLatestRunner, forcedId);
    }
    final String jsonR5 = FileUtils.readFileToString(file, "UTF-8");
    final JsonNode originalRootR5 = ThreadLocalMapper.get().readTree(jsonR5);
    final IParser parser = FHIR_CONTEXT_R5.newJsonParser();
    final org.hl7.fhir.r5.model.ValueSet vs =
        parser.parseResource(org.hl7.fhir.r5.model.ValueSet.class, jsonR5);
    return (T) indexValueSetR5(service, vs, originalRootR5, listener, isSyndicated,
        markLatestRunner, forcedId);
  }

  /**
   * Persist value set R4.
   *
   * @param service the service
   * @param valueSet the value set
   * @param originalRoot original JSON (preserves filter ops HAPI R4 drops, e.g. child-of)
   * @param listener the listener
   * @param isSyndicated the is syndicated
   * @param markLatestRunner the mark latest runner
   * @param forcedId the Subset id to use (null to generate one)
   * @return the value set
   * @throws Exception the exception
   */
  private static org.hl7.fhir.r4.model.ValueSet indexValueSetR4(
    final EntityRepositoryService service, final org.hl7.fhir.r4.model.ValueSet valueSet,
    final JsonNode originalRoot, final ProgressListener listener, final Boolean isSyndicated,
    final MarkLatestRunner markLatestRunner, final String forcedId) throws Exception {

    SystemReportUtility.logMemory();

    final long startTime = System.currentTimeMillis();

    try {
      // Set listener to 0%
      listener.updateProgress(new ProgressEvent(0));

      LOGGER.info("Indexing ValueSet R4 {} = {}", valueSet.getTitle(), valueSet.getUrl());
      // Basic checks
      // Validate required fields
      if (valueSet.getUrl() == null) {
        throw FhirUtilityR4.exception("ValueSet.url is required", IssueType.INVALID,
            HttpServletResponse.SC_BAD_REQUEST);
      }

      // Abbreviation computed from title; URL only if title empty (product convention for subset queries)
      String abbreviation =
          StringUtility.computeAbbreviation(valueSet.getTitle(), valueSet.getUrl());
      final String publisherRaw = valueSet.getPublisher();
      injectVersionFromCodeSystemR4(service, valueSet, publisherRaw);
      // Ecosystem fixtures often omit publisher/version; synthesize Subset keys only
      final String publisher =
          StringUtility.isEmpty(publisherRaw) ? "unknown" : publisherRaw;
      final String version =
          StringUtility.isEmpty(valueSet.getVersion()) ? "0" : valueSet.getVersion();
      if (abbreviation == null || abbreviation.isEmpty()) {
        throw FhirUtilityR4.exception(
            "ValueSet requires title (or url), publisher, and version for import (missing one or more)",
            IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
      }
      checkUrlVersionAvailable(service, valueSet.getUrl(), version, null);
      Subset subset = findSubset(service, abbreviation, publisher, version);
      if (subset != null) {
        // Same title, different URL. Pick an unused abbreviation.
        abbreviation = StringUtility.resolveAbbreviationClash(abbreviation,
            a -> findSubset(service, a, publisher, version) != null);
      }

      subset = new Subset();
      subset.getAttributes().put("loaded", "false");
      final String id = StringUtility.isEmpty(forcedId) ? UUID.randomUUID().toString() : forcedId;
      final String originalId = valueSet.getIdElement().getIdPart();
      if (!StringUtility.isEmpty(originalId)) {
        subset.getAttributes().put("originalId", originalId);
        idMap.put(originalId, id);
      }
      subset.setId(id);
      subset.setActive(true);
      subset.setUri(valueSet.getUrl());

      final String identifierCode = FhirIdentifierUtil.firstValueR4(valueSet.getIdentifier());
      subset.setCode(StringUtility.isEmpty(identifierCode) ? subset.getId() : identifierCode);

      if (valueSet.hasDate()) {
        subset.setReleaseDate(DateUtility.DATE_YYYY_MM_DD_DASH.format(valueSet.getDate()));
      }

      subset.setDescription(valueSet.getDescription());
      subset.setName(valueSet.getName());
      subset.setLoaded(true);

      subset.setAbbreviation(abbreviation);
      subset.setPublisher(publisher);
      subset.setVersion(version);
      if (!StringUtility.isEmpty(valueSet.getTitle())) {
        subset.getAttributes().put("fhirTitle", valueSet.getTitle());
      }
      if (StringUtility.isEmpty(publisherRaw)) {
        subset.getAttributes().put("fhirSyntheticPublisher", "true");
      }
      if (StringUtility.isEmpty(valueSet.getVersion())) {
        subset.getAttributes().put("fhirSyntheticVersion", "true");
      }

      // Set fromTerminology from first compose.include.system if present
      if (valueSet.hasCompose() && valueSet.getCompose().hasInclude()
          && !valueSet.getCompose().getInclude().isEmpty()) {
        final org.hl7.fhir.r4.model.ValueSet.ConceptSetComponent include =
            valueSet.getCompose().getIncludeFirstRep();
        if (include.hasSystem() && include.getSystem() != null && !include.getSystem().isEmpty()) {

          final TerminologyRef fromRef = resolveTerminologyRef(service, include.getSystem(),
              publisher, include.hasVersion() ? include.getVersion() : null, abbreviation);
          subset.setFromTerminology(fromRef.getAbbreviation());
          subset.setFromPublisher(fromRef.getPublisher());
          subset.setFromVersion(fromRef.getVersion());
          // Save the URI that goes with the from stuff.
          subset.getAttributes().put("fhirIncludesUri", fromRef.getUri());
        }
      }

      storeValueSetIdentifiers(subset, valueSet.getIdentifier());

      // Store experimental in attributes if present
      if (valueSet.hasExperimental()) {
        if (subset.getAttributes() == null) {
          subset.setAttributes(new HashMap<>());
        }
        subset.getAttributes().put(Subset.Attributes.fhirExperimental.name(),
            Boolean.toString(valueSet.getExperimental()));
      }
      if (valueSet.hasCopyright() && !StringUtility.isEmpty(valueSet.getCopyright())) {
        subset.getAttributes().put("copyright", valueSet.getCopyright());
      }
      storeValueSetContactR4(subset, valueSet);
      storeValueSetStatusR4(subset, valueSet, originalRoot);
      if (originalRoot != null && originalRoot.has("language")
          && !originalRoot.path("language").asString("").isEmpty()) {
        subset.getAttributes().put("fhirLanguage", originalRoot.path("language").asString());
      } else if (valueSet.hasLanguage()) {
        subset.getAttributes().put("fhirLanguage", valueSet.getLanguage());
      }
      storeValueSetUseContextR4(subset, valueSet);
      storeValueSetComposeR4(subset, valueSet, originalRoot);
      storeValueSetExtensionR4(subset, valueSet, originalRoot);

      subset.setCategory("ValueSet");
      service.add(Subset.class, subset);

      final SubsetRef subsetRef = new SubsetRef(subset.getCode(), subset.getAbbreviation(),
          subset.getPublisher(), subset.getVersion());
      final List<SubsetMember> members = new ArrayList<>();
      subsetRef.setCode(subset.getCode());
      final Map<String, Concept> pendingConceptSubsetUpdates = new HashMap<>();
      final int memberTotalEstimateR4 = estimateValueSetMemberCountR4(valueSet);
      int memberProcessedR4 = 0;
      // Compose.include
      if (valueSet.hasCompose()) {
        int includeIndex = 0;
        for (final org.hl7.fhir.r4.model.ValueSet.ConceptSetComponent includes : valueSet
            .getCompose().getInclude()) {

          if (includes.getSystem() == null) {
            // valueSet-only includes are resolved at expand/validate time
            if (includes.hasValueSet() && !includes.getValueSet().isEmpty()) {
              includeIndex++;
              continue;
            }
            throw FhirUtilityR4.exception("Unable to determine system of value set",
                IssueType.INVALID, HttpServletResponse.SC_EXPECTATION_FAILED);
          }

          // Do not fall back to ValueSet.version as a CodeSystem version pin
          final TerminologyRef ref = resolveTerminologyRef(service, includes.getSystem(),
              subset.getPublisher(),
              includes.hasVersion() ? includes.getVersion() : null, abbreviation);

          final boolean hasConcepts = includes.hasConcept() && !includes.getConcept().isEmpty();
          final boolean hasFilters = includes.hasFilter() && !includes.getFilter().isEmpty();
          final JsonNode originalInclude = originalIncludeNode(originalRoot, includeIndex);
          includeIndex++;
          if (hasFilters && hasConcepts) {
            for (final org.hl7.fhir.r4.model.ValueSet.ConceptReferenceComponent c : includes
                .getConcept()) {
              if (c.getCode() == null) {
                LOGGER.warn("    Value set includes component reference without a code = " + c);
                continue;
              }
              final Concept existingConcept = TerminologyUtility.getConcept(service,
                  ref.getAbbreviation(), ref.getPublisher(), ref.getVersion(), c.getCode());
              if (existingConcept == null
                  || !matchesFiltersR4(existingConcept, includes.getFilter())) {
                continue;
              }
              addSubsetMember(service, pendingConceptSubsetUpdates, members, subsetRef, ref,
                  existingConcept, c.getCode());
              memberProcessedR4++;
              logValueSetMemberProgress(listener, memberProcessedR4, memberTotalEstimateR4);
            }
          } else if (hasConcepts) {
            for (final org.hl7.fhir.r4.model.ValueSet.ConceptReferenceComponent c : includes
                .getConcept()) {

              if (c.getCode() == null) {
                LOGGER.warn("    Value set includes component reference without a code = " + c);
                continue;
              }

              final Concept existingConcept = TerminologyUtility.getConcept(service,
                  ref.getAbbreviation(), ref.getPublisher(), ref.getVersion(), c.getCode());
              // Skip unknown codes when the CodeSystem is indexed (e.g. enum-bad codeX).
              // Stub only for FHIR-core / reserved spaces / systems not in the index.
              if (existingConcept == null) {
                final Terminology terminology = findTerminologyForSystem(service,
                    includes.getSystem(), ref.getPublisher(), ref.getVersion());
                final boolean stubOk = terminology == null
                    || isKnownFhirCoreSystem(includes.getSystem())
                    || CodeSystemSupplementSupport.reservedCodeDefaultDisplay(terminology,
                        c.getCode()) != null;
                if (!stubOk) {
                  continue;
                }
              }
              addSubsetMember(service, pendingConceptSubsetUpdates, members, subsetRef, ref,
                  existingConcept, c.getCode());
              if (existingConcept == null) {
                final SubsetMember last = members.get(members.size() - 1);
                last.setName(c.hasDisplay() ? c.getDisplay()
                    : fhirCoreDisplay(includes.getSystem(), c.getCode()));
                last.setCodeActive(true);
              }
              memberProcessedR4++;
              logValueSetMemberProgress(listener, memberProcessedR4, memberTotalEstimateR4);
            }
          } else if (hasFilters) {
            List<Concept> matching =
                findConceptsMatchingFiltersFromJson(service, ref, originalInclude);
            if (matching == null) {
              matching = findConceptsMatchingFiltersR4(service, ref, includes.getFilter());
            }
            for (final Concept existingConcept : matching) {
              addSubsetMember(service, pendingConceptSubsetUpdates, members, subsetRef, ref,
                  existingConcept, existingConcept.getCode());
              memberProcessedR4++;
              logValueSetMemberProgress(listener, memberProcessedR4, memberTotalEstimateR4);
            }
          } else {
            final List<Concept> allConcepts =
                findConceptsMatchingFiltersR4(service, ref, includes.getFilter());
            if (allConcepts.isEmpty() && isKnownFhirCoreSystem(includes.getSystem())) {
              for (final String code : fhirCoreCodesForSystem(includes.getSystem())) {
                addSubsetMember(service, pendingConceptSubsetUpdates, members, subsetRef, ref,
                    null, code);
                final SubsetMember last = members.get(members.size() - 1);
                last.setName(fhirCoreDisplay(includes.getSystem(), code));
                last.setCodeActive(true);
                memberProcessedR4++;
                logValueSetMemberProgress(listener, memberProcessedR4, memberTotalEstimateR4);
              }
            } else {
              for (final Concept existingConcept : allConcepts) {
                addSubsetMember(service, pendingConceptSubsetUpdates, members, subsetRef, ref,
                    existingConcept, existingConcept.getCode());
                memberProcessedR4++;
                logValueSetMemberProgress(listener, memberProcessedR4, memberTotalEstimateR4);
              }
            }
          }
        }
        applyComposeConceptExtensions(members, originalRoot);
        applyComposeExcludesR4(service, members, valueSet);
      }
      // Expansion.contains
      if (valueSet.hasExpansion()) {

        final Map<String, TerminologyRef> map = new HashMap<>();

        for (final org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionContainsComponent c : valueSet
            .getExpansion().getContains()) {

          if (c.getSystem() == null) {
            LOGGER.warn("    Value set includes expansion entry without a system = " + c);
            continue;
          }
          if (c.getCode() == null) {
            LOGGER.warn("    Value set includes expansion entry without a code = " + c);
            continue;
          }

          if (!map.containsKey(c.getSystem())) {
            map.put(c.getSystem(), resolveTerminologyRef(service, c.getSystem(),
                subset.getPublisher(), null, abbreviation));
          }
          final TerminologyRef ref = map.get(c.getSystem());

          final Concept existingConcept = TerminologyUtility.getConcept(service,
              ref.getAbbreviation(), ref.getPublisher(), ref.getVersion(), c.getCode());

          final SubsetMember m = new SubsetMember();
          m.setId(UUID.randomUUID().toString());
          m.setActive(true);
          m.setTerminology(ref.getAbbreviation());
          m.setPublisher(ref.getPublisher());
          m.setVersion(ref.getVersion());
          m.setCode(c.getCode());
          m.setName(
              existingConcept == null ? "Unable to determine name" : existingConcept.getName());
          m.setSubset(subsetRef);
          members.add(m);

          // Add subsetRef to the concept corresponding to this
          if (existingConcept != null) {
            accumulateConceptSubsetMaybeFlush(service, pendingConceptSubsetUpdates,
                existingConcept, subsetRef);
          }
          memberProcessedR4++;
          logValueSetMemberProgress(listener, memberProcessedR4, memberTotalEstimateR4);

        }
      }
      flushConceptSubsetUpdates(service, pendingConceptSubsetUpdates);
      if (!members.isEmpty()) {
        service.addBulk(SubsetMember.class, new ArrayList<>(members));
      }

      LOGGER.info("  member count: {}", members.size());
      LOGGER.info("  duration: {} ms", (System.currentTimeMillis() - startTime));

      // Get the subset again because the tree position computer would've
      // changed it
      subset = service.get(subset.getId(), Subset.class, false);
      // Set loaded to true and save it again
      subset.getAttributes().put("loaded", "true");
      if (isSyndicated != null && isSyndicated) {
        subset.getAttributes().put("syndicated", "true");
      }
      service.update(Subset.class, subset.getId(), subset);

      // Mark latest terminology/mapset/subset version for this
      // abbreviation/publisher
      if (markLatestRunner != null) {
        markLatestRunner.run(subset.getAbbreviation(), subset.getPublisher());
      }

      // Set listener to 100%
      listener.updateProgress(new ProgressEvent(100));

      FhirUtility.clearCaches();
      return FhirUtilityR4.toR4ValueSet(subset, null, false, service);

    } catch (final Exception e) {
      LOGGER.error("Error indexing value set", e);
      throw e;
    }
  }

  /**
   * Index value set R 5.
   *
   * @param service the service
   * @param valueSet the value set
   * @param originalRoot the original root
   * @param listener the listener
   * @param isSyndicated the is syndicated
   * @param markLatestRunner the mark latest runner
   * @param forcedId the Subset id to use (null to generate one)
   * @return the org.hl 7 .fhir.r 5 .model. value set
   * @throws Exception the exception
   */
  private static org.hl7.fhir.r5.model.ValueSet indexValueSetR5(
    final EntityRepositoryService service, final org.hl7.fhir.r5.model.ValueSet valueSet,
    final JsonNode originalRoot, final ProgressListener listener, final Boolean isSyndicated,
    final MarkLatestRunner markLatestRunner, final String forcedId) throws Exception {

    SystemReportUtility.logMemory();

    final long startTime = System.currentTimeMillis();

    try {
      listener.updateProgress(new ProgressEvent(0));

      LOGGER.info("Indexing ValueSet R5 {} = {}", valueSet.getTitle(), valueSet.getUrl());
      // Basic checks
      // Validate required fields
      if (valueSet.getUrl() == null) {
        throw FhirUtilityR4.exception("ValueSet.url is required", IssueType.INVALID,
            HttpServletResponse.SC_BAD_REQUEST);
      }

      // Abbreviation computed from title; URL only if title empty (product convention for subset queries)
      String abbreviation =
          StringUtility.computeAbbreviation(valueSet.getTitle(), valueSet.getUrl());
      final String publisherRaw = valueSet.getPublisher();
      injectVersionFromCodeSystemR5(service, valueSet, publisherRaw);
      // Ecosystem fixtures often omit publisher/version; synthesize Subset keys only
      final String publisher =
          StringUtility.isEmpty(publisherRaw) ? "unknown" : publisherRaw;
      final String version =
          StringUtility.isEmpty(valueSet.getVersion()) ? "0" : valueSet.getVersion();
      if (abbreviation == null || abbreviation.isEmpty()) {
        throw FhirUtilityR4.exception(
            "ValueSet requires title (or url), publisher, and version for import (missing one or more)",
            IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
      }
      checkUrlVersionAvailable(service, valueSet.getUrl(), version, null);
      Subset subset = findSubset(service, abbreviation, publisher, version);
      if (subset != null) {
        // Same title, different URL. Pick an unused abbreviation.
        abbreviation = StringUtility.resolveAbbreviationClash(abbreviation,
            a -> findSubset(service, a, publisher, version) != null);
      }

      subset = new Subset();
      subset.getAttributes().put("loaded", "false");
      final String id = StringUtility.isEmpty(forcedId) ? UUID.randomUUID().toString() : forcedId;
      final String originalId = valueSet.getIdElement().getIdPart();
      if (!StringUtility.isEmpty(originalId)) {
        idMap.put(originalId, id);
        subset.getAttributes().put("originalId", originalId);
      }
      subset.setId(id);
      subset.setActive(true);
      subset.setUri(valueSet.getUrl());

      final String identifierCode = FhirIdentifierUtil.firstValueR5(valueSet.getIdentifier());
      subset.setCode(StringUtility.isEmpty(identifierCode) ? subset.getId() : identifierCode);

      if (valueSet.hasDate()) {
        subset.setReleaseDate(DateUtility.DATE_YYYY_MM_DD_DASH.format(valueSet.getDate()));
      }

      subset.setDescription(valueSet.getDescription());
      subset.setName(valueSet.getName());
      subset.setLoaded(true);

      subset.setAbbreviation(abbreviation);
      subset.setPublisher(publisher);
      subset.setVersion(version);
      if (!StringUtility.isEmpty(valueSet.getTitle())) {
        subset.getAttributes().put("fhirTitle", valueSet.getTitle());
      }
      if (StringUtility.isEmpty(publisherRaw)) {
        subset.getAttributes().put("fhirSyntheticPublisher", "true");
      }
      if (StringUtility.isEmpty(valueSet.getVersion())) {
        subset.getAttributes().put("fhirSyntheticVersion", "true");
      }

      // Set fromTerminology from first compose.include.system if present
      if (valueSet.hasCompose() && valueSet.getCompose().hasInclude()
          && !valueSet.getCompose().getInclude().isEmpty()) {
        final org.hl7.fhir.r5.model.ValueSet.ConceptSetComponent include =
            valueSet.getCompose().getIncludeFirstRep();
        if (include.hasSystem() && include.getSystem() != null && !include.getSystem().isEmpty()) {

          final TerminologyRef fromRef = resolveTerminologyRef(service, include.getSystem(),
              publisher, include.hasVersion() ? include.getVersion() : null, abbreviation);
          subset.setFromTerminology(fromRef.getAbbreviation());
          subset.setFromPublisher(fromRef.getPublisher());
          subset.setFromVersion(fromRef.getVersion());
          // Save the URI that goes with the from stuff.
          subset.getAttributes().put("fhirIncludesUri", fromRef.getUri());
        }
      }

      storeValueSetIdentifiersR5(subset, valueSet.getIdentifier());

      // Store experimental in attributes if present
      if (valueSet.hasExperimental()) {
        if (subset.getAttributes() == null) {
          subset.setAttributes(new HashMap<>());
        }
        subset.getAttributes().put(Subset.Attributes.fhirExperimental.name(),
            Boolean.toString(valueSet.getExperimental()));
      }
      if (valueSet.hasCopyright() && !StringUtility.isEmpty(valueSet.getCopyright())) {
        subset.getAttributes().put("copyright", valueSet.getCopyright());
      }
      storeValueSetContactR5(subset, valueSet);
      storeValueSetStatusR5(subset, valueSet, originalRoot);
      if (originalRoot != null && originalRoot.has("language")
          && !originalRoot.path("language").asString("").isEmpty()) {
        subset.getAttributes().put("fhirLanguage", originalRoot.path("language").asString());
      } else if (valueSet.hasLanguage()) {
        subset.getAttributes().put("fhirLanguage", valueSet.getLanguage());
      }
      storeValueSetUseContextR5(subset, valueSet);
      storeValueSetComposeR5(subset, valueSet, originalRoot);
      storeValueSetExtensionR5(subset, valueSet, originalRoot);

      subset.setCategory("ValueSet");
      service.add(Subset.class, subset);

      final SubsetRef subsetRef = new SubsetRef(subset.getCode(), subset.getAbbreviation(),
          subset.getPublisher(), subset.getVersion());
      final List<SubsetMember> members = new ArrayList<>();
      subsetRef.setCode(subset.getCode());
      final Map<String, Concept> pendingConceptSubsetUpdatesR5 = new HashMap<>();
      final int memberTotalEstimateR5 = estimateValueSetMemberCountR5(valueSet);
      int memberProcessedR5 = 0;
      // Compose.include
      if (valueSet.hasCompose()) {
        for (final org.hl7.fhir.r5.model.ValueSet.ConceptSetComponent includes : valueSet
            .getCompose().getInclude()) {

          if (includes.getSystem() == null) {
            // valueSet-only includes are resolved at expand/validate time
            if (includes.hasValueSet() && !includes.getValueSet().isEmpty()) {
              continue;
            }
            throw FhirUtilityR4.exception("Unable to determine system of value set",
                IssueType.INVALID, HttpServletResponse.SC_EXPECTATION_FAILED);
          }

          // Do not fall back to ValueSet.version as a CodeSystem version pin
          final TerminologyRef ref = resolveTerminologyRef(service, includes.getSystem(),
              subset.getPublisher(),
              includes.hasVersion() ? includes.getVersion() : null, abbreviation);

          final boolean hasConcepts = includes.hasConcept() && !includes.getConcept().isEmpty();
          final boolean hasFilters = includes.hasFilter() && !includes.getFilter().isEmpty();
          if (hasFilters && hasConcepts) {
            for (final org.hl7.fhir.r5.model.ValueSet.ConceptReferenceComponent c : includes
                .getConcept()) {
              if (c.getCode() == null) {
                LOGGER.warn("    Value set includes component reference without a code = " + c);
                continue;
              }
              final Concept existingConcept = TerminologyUtility.getConcept(service,
                  ref.getAbbreviation(), ref.getPublisher(), ref.getVersion(), c.getCode());
              if (existingConcept == null
                  || !matchesFiltersR5(existingConcept, includes.getFilter())) {
                continue;
              }
              addSubsetMember(service, pendingConceptSubsetUpdatesR5, members, subsetRef, ref,
                  existingConcept, c.getCode());
              memberProcessedR5++;
              logValueSetMemberProgress(listener, memberProcessedR5, memberTotalEstimateR5);
            }
          } else if (hasConcepts) {
            for (final org.hl7.fhir.r5.model.ValueSet.ConceptReferenceComponent c : includes
                .getConcept()) {

              if (c.getCode() == null) {
                LOGGER.warn("    Value set includes component reference without a code = " + c);
                continue;
              }

              final Concept existingConcept = TerminologyUtility.getConcept(service,
                  ref.getAbbreviation(), ref.getPublisher(), ref.getVersion(), c.getCode());
              // Skip unknown codes when the CodeSystem is indexed (e.g. enum-bad codeX).
              // Stub only for FHIR-core / reserved spaces / systems not in the index.
              if (existingConcept == null) {
                final Terminology terminology = findTerminologyForSystem(service,
                    includes.getSystem(), ref.getPublisher(), ref.getVersion());
                final boolean stubOk = terminology == null
                    || isKnownFhirCoreSystem(includes.getSystem())
                    || CodeSystemSupplementSupport.reservedCodeDefaultDisplay(terminology,
                        c.getCode()) != null;
                if (!stubOk) {
                  continue;
                }
              }
              addSubsetMember(service, pendingConceptSubsetUpdatesR5, members, subsetRef, ref,
                  existingConcept, c.getCode());
              if (existingConcept == null) {
                final SubsetMember last = members.get(members.size() - 1);
                last.setName(c.hasDisplay() ? c.getDisplay()
                    : fhirCoreDisplay(includes.getSystem(), c.getCode()));
                last.setCodeActive(true);
              }
              memberProcessedR5++;
              logValueSetMemberProgress(listener, memberProcessedR5, memberTotalEstimateR5);
            }
          } else if (hasFilters) {
            final List<Concept> matching = findConceptsMatchingFiltersR5(service, ref,
                includes.getFilter());
            for (final Concept existingConcept : matching) {
              addSubsetMember(service, pendingConceptSubsetUpdatesR5, members, subsetRef, ref,
                  existingConcept, existingConcept.getCode());
              memberProcessedR5++;
              logValueSetMemberProgress(listener, memberProcessedR5, memberTotalEstimateR5);
            }
          } else {
            final List<Concept> allConcepts =
                findConceptsMatchingFiltersR5(service, ref, includes.getFilter());
            if (allConcepts.isEmpty() && isKnownFhirCoreSystem(includes.getSystem())) {
              for (final String code : fhirCoreCodesForSystem(includes.getSystem())) {
                addSubsetMember(service, pendingConceptSubsetUpdatesR5, members, subsetRef, ref,
                    null, code);
                final SubsetMember last = members.get(members.size() - 1);
                last.setName(fhirCoreDisplay(includes.getSystem(), code));
                last.setCodeActive(true);
                memberProcessedR5++;
                logValueSetMemberProgress(listener, memberProcessedR5, memberTotalEstimateR5);
              }
            } else {
              for (final Concept existingConcept : allConcepts) {
                addSubsetMember(service, pendingConceptSubsetUpdatesR5, members, subsetRef, ref,
                    existingConcept, existingConcept.getCode());
                memberProcessedR5++;
                logValueSetMemberProgress(listener, memberProcessedR5, memberTotalEstimateR5);
              }
            }
          }
        }
        applyComposeConceptExtensions(members, originalRoot);
        applyComposeExcludesR5(service, members, valueSet);
      }
      // Expansion.contains
      if (valueSet.hasExpansion()) {

        final Map<String, TerminologyRef> map = new HashMap<>();

        for (final org.hl7.fhir.r5.model.ValueSet.ValueSetExpansionContainsComponent c : valueSet
            .getExpansion().getContains()) {

          if (c.getSystem() == null) {
            LOGGER.warn("    Value set includes expansion entry without a system = " + c);
            continue;
          }

          if (!map.containsKey(c.getSystem())) {
            map.put(c.getSystem(), resolveTerminologyRef(service, c.getSystem(),
                subset.getPublisher(), null, abbreviation));
          }
          final TerminologyRef ref = map.get(c.getSystem());

          final Concept existingConcept = TerminologyUtility.getConcept(service,
              ref.getAbbreviation(), ref.getPublisher(), ref.getVersion(), c.getCode());

          final SubsetMember subsetMember = new SubsetMember();
          subsetMember.setId(UUID.randomUUID().toString());
          subsetMember.setActive(true);
          subsetMember.setTerminology(ref.getAbbreviation());
          subsetMember.setPublisher(ref.getPublisher());
          subsetMember.setVersion(ref.getVersion());
          subsetMember.setCode(c.getCode());
          subsetMember.setName(
              existingConcept == null ? "Unable to determine name" : existingConcept.getName());
          subsetMember.setSubset(subsetRef);
          members.add(subsetMember);

          // Add subsetRef to the concept corresponding to this
          if (existingConcept != null) {
            accumulateConceptSubsetMaybeFlush(service, pendingConceptSubsetUpdatesR5,
                existingConcept, subsetRef);
          }
          memberProcessedR5++;
          logValueSetMemberProgress(listener, memberProcessedR5, memberTotalEstimateR5);

        }
      }
      flushConceptSubsetUpdates(service, pendingConceptSubsetUpdatesR5);
      if (!members.isEmpty()) {
        service.addBulk(SubsetMember.class, new ArrayList<>(members));
      }

      LOGGER.info("  member count: {}", members.size());
      LOGGER.info("  duration: {} ms", (System.currentTimeMillis() - startTime));

      // Get the subset again because the tree position computer would've
      // changed it
      subset = service.get(subset.getId(), Subset.class, false);
      // Set loaded to true and save it again
      subset.getAttributes().put("loaded", "true");
      if (isSyndicated != null && isSyndicated) {
        subset.getAttributes().put("syndicated", "true");
      }
      service.update(Subset.class, subset.getId(), subset);

      // Mark latest terminology/mapset/subset version for this
      // abbreviation/publisher
      if (markLatestRunner != null) {
        markLatestRunner.run(subset.getAbbreviation(), subset.getPublisher());
      }

      // Set listener to 100%
      listener.updateProgress(new ProgressEvent(100));

      FhirUtility.clearCaches();
      return FhirUtilityR5.toR5ValueSet(subset, null, false, service);

    } catch (final Exception e) {
      LOGGER.error("Error indexing value set", e);
      throw e;
    }

  }

  /**
   * Estimate value set member count R 4.
   *
   * @param valueSet the value set
   * @return the int
   */
  private static int estimateValueSetMemberCountR4(
      final org.hl7.fhir.r4.model.ValueSet valueSet) {
    int n = 0;
    if (valueSet.hasCompose()) {
      for (final org.hl7.fhir.r4.model.ValueSet.ConceptSetComponent inc : valueSet.getCompose()
          .getInclude()) {
        if (inc.getConcept() != null) {
          n += inc.getConcept().size();
        }
      }
    }
    if (valueSet.hasExpansion()) {
      n += valueSet.getExpansion().getContains().size();
    }
    return n;
  }

  /**
   * Estimate value set member count R 5.
   *
   * @param valueSet the value set
   * @return the int
   */
  private static int estimateValueSetMemberCountR5(
      final org.hl7.fhir.r5.model.ValueSet valueSet) {
    int n = 0;
    if (valueSet.hasCompose()) {
      for (final org.hl7.fhir.r5.model.ValueSet.ConceptSetComponent inc : valueSet.getCompose()
          .getInclude()) {
        if (inc.getConcept() != null) {
          n += inc.getConcept().size();
        }
      }
    }
    if (valueSet.hasExpansion()) {
      n += valueSet.getExpansion().getContains().size();
    }
    return n;
  }

  /**
   * Log value set member progress.
   *
   * @param listener the listener
   * @param processed the processed
   * @param totalEstimate the total estimate
   */
  private static void logValueSetMemberProgress(final ProgressListener listener,
      final int processed, final int totalEstimate) {
    final boolean milestone = processed % VALUESET_MEMBER_PROGRESS_LOG_INTERVAL == 0;
    final boolean atEnd = totalEstimate > 0 && processed == totalEstimate;
    if (!milestone && !atEnd) {
      return;
    }
    if (totalEstimate > 0) {
      LOGGER.info("  ValueSet members processed: {}/{}", processed, totalEstimate);
      listener.updateProgress(new ProgressEvent(
          1 + (int) (98.0 * Math.min(processed, totalEstimate) / totalEstimate)));
    } else {
      LOGGER.info("  ValueSet members processed: {}", processed);
    }
  }

  /**
 * Apply compose excludes R 4.
 *
 * @param service the service
 * @param members the members
 * @param valueSet the value set
 */
private static void applyComposeExcludesR4(final EntityRepositoryService service,
    final List<SubsetMember> members, final org.hl7.fhir.r4.model.ValueSet valueSet) {
    if (members == null || members.isEmpty() || valueSet == null || !valueSet.hasCompose()
        || !valueSet.getCompose().hasExclude()) {
      return;
    }
    for (final org.hl7.fhir.r4.model.ValueSet.ConceptSetComponent exclude : valueSet.getCompose()
        .getExclude()) {
      if ((!exclude.hasConcept() || exclude.getConcept().isEmpty())
          && (!exclude.hasFilter() || exclude.getFilter().isEmpty())
          && (!exclude.hasValueSet() || exclude.getValueSet().isEmpty())
          && exclude.hasSystem()) {
        final String excludedVersion = exclude.hasVersion() ? exclude.getVersion() : null;
        if (!valueSetExpansionBooleanR4(valueSet) && excludedVersion != null) {
          members.removeIf(m -> excludedVersion.equals(m.getVersion()));
        } else {
          final Set<String> codes =
              findCodesForExclude(service, exclude.getSystem(), excludedVersion);
          members.removeIf(m -> codes.contains(m.getCode()));
        }
        continue;
      }
      if (service != null && exclude.hasFilter() && !exclude.getFilter().isEmpty()
          && exclude.hasSystem()) {
        try {
          final TerminologyRef ref = resolveTerminologyRef(service, exclude.getSystem(), null,
              exclude.hasVersion() ? exclude.getVersion() : null, null);
          if (ref.getAbbreviation() != null) {
            final List<Concept> matching =
                findConceptsMatchingFiltersR4(service, ref, exclude.getFilter());
            final Set<String> filterCodes = new HashSet<>();
            for (final Concept concept : matching) {
              if (concept.getCode() != null) {
                filterCodes.add(concept.getCode());
              }
            }
            final String excludedVersion = exclude.hasVersion() ? exclude.getVersion() : null;
            members.removeIf(m -> m.getCode() != null && filterCodes.contains(m.getCode())
                && (excludedVersion == null || excludedVersion.equals(m.getVersion())));
          }
        } catch (final Exception e) {
          LOGGER.warn("Failed to apply compose.exclude.filter for system={}", exclude.getSystem(),
              e);
        }
      }
      final Set<String> conceptCodes = new HashSet<>();
      if (exclude.hasConcept()) {
        for (final org.hl7.fhir.r4.model.ValueSet.ConceptReferenceComponent c : exclude
            .getConcept()) {
          if (c.getCode() != null) {
            conceptCodes.add(c.getCode());
          }
        }
      }
      final Set<String> valueSetCodes = new HashSet<>();
      if (service != null && exclude.hasValueSet()) {
        for (final org.hl7.fhir.r4.model.CanonicalType vsRef : exclude.getValueSet()) {
          if (vsRef == null || vsRef.getValue() == null) {
            continue;
          }
          final String vsUrl = vsRef.getValue().contains("|")
              ? vsRef.getValue().substring(0, vsRef.getValue().indexOf('|')) : vsRef.getValue();
          try {
            final Subset other = findSubsetByUri(service, vsUrl, "*");
            if (other == null) {
              continue;
            }
            final String memberQuery = StringUtility.composeQuery("AND",
                StringUtility.escapeKeywordField("subset.abbreviation", other.getAbbreviation()),
                StringUtility.escapeKeywordField("subset.publisher", other.getPublisher()),
                StringUtility.escapeKeywordField("subset.version", other.getVersion()),
                StringUtility.escapeKeywordField("subset.code", other.getCode()));
            final List<SubsetMember> linked = service.findAll(memberQuery, null, SubsetMember.class);
            for (final SubsetMember m : linked) {
              if (m.getCode() != null) {
                valueSetCodes.add(m.getCode());
              }
            }
          } catch (final Exception e) {
            LOGGER.warn("Failed to resolve exclude.valueSet={}", vsUrl, e);
          }
        }
      }
      final Set<String> excludedCodes = new HashSet<>();
      if (!conceptCodes.isEmpty() && !valueSetCodes.isEmpty()) {
        // Intersection when both concept and valueSet constrain the exclude
        for (final String code : conceptCodes) {
          if (valueSetCodes.contains(code)) {
            excludedCodes.add(code);
          }
        }
      } else {
        excludedCodes.addAll(conceptCodes);
        excludedCodes.addAll(valueSetCodes);
      }
      final String excludedVersion = exclude.hasVersion() ? exclude.getVersion() : null;
      members.removeIf(m -> m.getCode() != null && excludedCodes.contains(m.getCode())
          && (excludedVersion == null || excludedVersion.equals(m.getVersion())));
    }
  }

  /**
   * Remove members matched by compose.exclude (concept enumerations).
   *
   * @param service the repository service
   * @param members mutable member list
   * @param valueSet the value set
   */
  private static void applyComposeExcludesR5(final EntityRepositoryService service,
    final List<SubsetMember> members,
    final org.hl7.fhir.r5.model.ValueSet valueSet) {
    if (members == null || members.isEmpty() || valueSet == null || !valueSet.hasCompose()
        || !valueSet.getCompose().hasExclude()) {
      return;
    }
    for (final org.hl7.fhir.r5.model.ValueSet.ConceptSetComponent exclude : valueSet.getCompose()
        .getExclude()) {
      if ((!exclude.hasConcept() || exclude.getConcept().isEmpty())
          && (!exclude.hasFilter() || exclude.getFilter().isEmpty())
          && (!exclude.hasValueSet() || exclude.getValueSet().isEmpty())
          && exclude.hasSystem()) {
        final String excludedVersion = exclude.hasVersion() ? exclude.getVersion() : null;
        if (!valueSetExpansionBooleanR5(valueSet) && excludedVersion != null) {
          members.removeIf(m -> excludedVersion.equals(m.getVersion()));
        } else {
          final Set<String> codes =
              findCodesForExclude(service, exclude.getSystem(), excludedVersion);
          members.removeIf(m -> codes.contains(m.getCode()));
        }
        continue;
      }
      if (service != null && exclude.hasFilter() && !exclude.getFilter().isEmpty()
          && exclude.hasSystem()) {
        try {
          final TerminologyRef ref = resolveTerminologyRef(service, exclude.getSystem(), null,
              exclude.hasVersion() ? exclude.getVersion() : null, null);
          if (ref.getAbbreviation() != null) {
            final List<Concept> matching =
                findConceptsMatchingFiltersR5(service, ref, exclude.getFilter());
            final Set<String> filterCodes = new HashSet<>();
            for (final Concept concept : matching) {
              if (concept.getCode() != null) {
                filterCodes.add(concept.getCode());
              }
            }
            final String excludedVersion = exclude.hasVersion() ? exclude.getVersion() : null;
            members.removeIf(m -> m.getCode() != null && filterCodes.contains(m.getCode())
                && (excludedVersion == null || excludedVersion.equals(m.getVersion())));
          }
        } catch (final Exception e) {
          LOGGER.warn("Failed to apply compose.exclude.filter for system={}", exclude.getSystem(),
              e);
        }
      }
      final Set<String> conceptCodes = new HashSet<>();
      if (exclude.hasConcept()) {
        for (final org.hl7.fhir.r5.model.ValueSet.ConceptReferenceComponent c : exclude
            .getConcept()) {
          if (c.getCode() != null) {
            conceptCodes.add(c.getCode());
          }
        }
      }
      final Set<String> valueSetCodes = new HashSet<>();
      if (service != null && exclude.hasValueSet()) {
        for (final org.hl7.fhir.r5.model.CanonicalType vsRef : exclude.getValueSet()) {
          if (vsRef == null || vsRef.getValue() == null) {
            continue;
          }
          final String vsUrl = vsRef.getValue().contains("|")
              ? vsRef.getValue().substring(0, vsRef.getValue().indexOf('|')) : vsRef.getValue();
          try {
            final Subset other = findSubsetByUri(service, vsUrl, "*");
            if (other == null) {
              continue;
            }
            final String memberQuery = StringUtility.composeQuery("AND",
                StringUtility.escapeKeywordField("subset.abbreviation", other.getAbbreviation()),
                StringUtility.escapeKeywordField("subset.publisher", other.getPublisher()),
                StringUtility.escapeKeywordField("subset.version", other.getVersion()),
                StringUtility.escapeKeywordField("subset.code", other.getCode()));
            final List<SubsetMember> linked = service.findAll(memberQuery, null, SubsetMember.class);
            for (final SubsetMember m : linked) {
              if (m.getCode() != null) {
                valueSetCodes.add(m.getCode());
              }
            }
          } catch (final Exception e) {
            LOGGER.warn("Failed to resolve exclude.valueSet={}", vsUrl, e);
          }
        }
      }
      final Set<String> excludedCodes = new HashSet<>();
      if (!conceptCodes.isEmpty() && !valueSetCodes.isEmpty()) {
        for (final String code : conceptCodes) {
          if (valueSetCodes.contains(code)) {
            excludedCodes.add(code);
          }
        }
      } else {
        excludedCodes.addAll(conceptCodes);
        excludedCodes.addAll(valueSetCodes);
      }
      if (excludedCodes.isEmpty()) {
        continue;
      }
      final String excludedVersion = exclude.hasVersion() ? exclude.getVersion() : null;
      members.removeIf(m -> m.getCode() != null && excludedCodes.contains(m.getCode())
          && (excludedVersion == null || excludedVersion.equals(m.getVersion())));
    }
  }

  /**
   * Find codes for exclude.
   *
   * @param service the service
   * @param system the system
   * @param version the version
   * @return the sets the
   */
  private static Set<String> findCodesForExclude(final EntityRepositoryService service,
    final String system, final String version) {
    if (service == null) {
      return Set.of();
    }
    try {
      final Terminology terminology = findTerminologyForSystem(service, system, null, version);
      if (terminology == null) {
        return Set.of();
      }
      final List<Concept> concepts = service.findAll(TerminologyUtility.getTerminologyQuery(
          terminology.getAbbreviation(), terminology.getPublisher(), terminology.getVersion()),
          null, Concept.class);
      final Set<String> codes = new HashSet<>();
      for (final Concept concept : concepts) {
        codes.add(concept.getCode());
      }
      return codes;
    } catch (final Exception e) {
      LOGGER.warn("Failed to resolve compose.exclude system {}|{}", system, version, e);
      return Set.of();
    }
  }

  /**
   * Value set expansion boolean R 4.
   *
   * @param valueSet the value set
   * @return true, if successful
   */
  private static boolean valueSetExpansionBooleanR4(
    final org.hl7.fhir.r4.model.ValueSet valueSet) {
    for (final org.hl7.fhir.r4.model.Extension extension : valueSet.getCompose().getExtension()) {
      if ("http://hl7.org/fhir/StructureDefinition/valueset-expansion-parameter"
          .equals(extension.getUrl())
          && extension.getExtensionByUrl("name") != null
          && "versionsMatch".equals(
              extension.getExtensionByUrl("name").getValue().primitiveValue())) {
        return Boolean.parseBoolean(
            extension.getExtensionByUrl("value").getValue().primitiveValue());
      }
    }
    return true;
  }

  /**
   * Value set expansion boolean R 5.
   *
   * @param valueSet the value set
   * @return true, if successful
   */
  private static boolean valueSetExpansionBooleanR5(
    final org.hl7.fhir.r5.model.ValueSet valueSet) {
    for (final org.hl7.fhir.r5.model.Extension extension : valueSet.getCompose().getExtension()) {
      if ("http://hl7.org/fhir/StructureDefinition/valueset-expansion-parameter"
          .equals(extension.getUrl())
          && extension.getExtensionByUrl("name") != null
          && "versionsMatch".equals(
              extension.getExtensionByUrl("name").getValue().primitiveValue())) {
        return Boolean.parseBoolean(
            extension.getExtensionByUrl("value").getValue().primitiveValue());
      }
    }
    return true;
  }

  /**
   * Find subset.
   *
   * @param service the service
   * @param abbreviation the abbreviation
   * @param publisher the publisher
   * @param version the version
   * @return the subset
   * @throws Exception the exception
   */
  private static Subset findSubset(final EntityRepositoryService service, final String abbreviation,
    final String publisher, final String version) throws Exception {

    final SearchParameters searchParams = new SearchParameters();
    final String versionForQuery = (version == null || version.isEmpty()) ? "*" : version;
    searchParams.setQuery(
        TerminologyUtility.getTerminologyAbbrQuery(abbreviation, publisher, versionForQuery));
    final ResultList<Subset> subset = service.find(searchParams, Subset.class);

    return (subset.getItems().isEmpty()) ? null : subset.getItems().get(0);
  }

  /**
   * Validates a ValueSet update body before the existing value set is removed.
   *
   * @param <T> the generic type
   * @param service the service
   * @param bytes the ValueSet JSON
   * @param id the id of the value set being updated
   * @param type the ValueSet type (R4 or R5)
   * @throws Exception if the body cannot be parsed, its id does not match, its url is missing, its
   *           version cannot be determined, an include has no system, or its url and version
   *           belong to another value set
   */
  public static <T> void validateUpdate(final EntityRepositoryService service, final byte[] bytes,
    final String id, final Class<T> type) throws Exception {
    final String json = new String(bytes, StandardCharsets.UTF_8);
    final JsonNode root;
    try {
      root = ThreadLocalMapper.get().readTree(json);
    } catch (final Exception e) {
      throw FhirUtilityR4.exception("Unable to parse ValueSet JSON: " + e.getMessage(),
          IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
    }
    final String bodyId = getText(root, "id");
    if (!StringUtility.isEmpty(bodyId) && !bodyId.equals(id)) {
      throw FhirUtilityR4.exception("ValueSet.id = " + bodyId + " does not match URL id = " + id,
          IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
    }
    final String url = getText(root, "url");
    if (StringUtility.isEmpty(url)) {
      throw FhirUtilityR4.exception("ValueSet.url is required", IssueType.INVALID,
          HttpServletResponse.SC_BAD_REQUEST);
    }
    final String version = type == org.hl7.fhir.r4.model.ValueSet.class
        ? validateUpdateR4(service, json) : validateUpdateR5(service, json);
    checkUrlVersionAvailable(service, url, StringUtility.isEmpty(version) ? "0" : version, id);
  }

  /**
   * Parses an R4 ValueSet update body and applies the loader's pre-load checks.
   *
   * @param service the service
   * @param json the ValueSet JSON
   * @return the version the loader would store (possibly injected), or null
   * @throws Exception if the body cannot be parsed, its version cannot be determined, or an
   *           include has no system
   */
  private static String validateUpdateR4(final EntityRepositoryService service, final String json)
    throws Exception {
    final org.hl7.fhir.r4.model.ValueSet valueSet;
    try {
      valueSet = FHIR_CONTEXT_R4.newJsonParser().parseResource(
          org.hl7.fhir.r4.model.ValueSet.class, sanitizeUnknownR4FilterOps(json));
    } catch (final Exception e) {
      throw FhirUtilityR4.exception("Unable to parse ValueSet: " + e.getMessage(),
          IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
    }
    injectVersionFromCodeSystemR4(service, valueSet, valueSet.getPublisher());
    for (final org.hl7.fhir.r4.model.ValueSet.ConceptSetComponent include : valueSet.getCompose()
        .getInclude()) {
      if (include.getSystem() == null && include.getValueSet().isEmpty()) {
        throw FhirUtilityR4.exception("Unable to determine system of value set",
            IssueType.INVALID, HttpServletResponse.SC_EXPECTATION_FAILED);
      }
    }
    return valueSet.getVersion();
  }

  /**
   * Parses an R5 ValueSet update body and applies the loader's pre-load checks.
   *
   * @param service the service
   * @param json the ValueSet JSON
   * @return the version the loader would store (possibly injected), or null
   * @throws Exception if the body cannot be parsed, its version cannot be determined, or an
   *           include has no system
   */
  private static String validateUpdateR5(final EntityRepositoryService service, final String json)
    throws Exception {
    final org.hl7.fhir.r5.model.ValueSet valueSet;
    try {
      valueSet =
          FHIR_CONTEXT_R5.newJsonParser().parseResource(org.hl7.fhir.r5.model.ValueSet.class, json);
    } catch (final Exception e) {
      throw FhirUtilityR4.exception("Unable to parse ValueSet: " + e.getMessage(),
          IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
    }
    injectVersionFromCodeSystemR5(service, valueSet, valueSet.getPublisher());
    for (final org.hl7.fhir.r5.model.ValueSet.ConceptSetComponent include : valueSet.getCompose()
        .getInclude()) {
      if (include.getSystem() == null && include.getValueSet().isEmpty()) {
        throw FhirUtilityR4.exception("Unable to determine system of value set",
            IssueType.INVALID, HttpServletResponse.SC_EXPECTATION_FAILED);
      }
    }
    return valueSet.getVersion();
  }

  /**
   * Returns the text of a top-level JSON field.
   *
   * @param root the root
   * @param name the field name
   * @return the text, or null if absent
   */
  private static String getText(final JsonNode root, final String name) {
    return root.hasNonNull(name) ? root.get(name).asString() : null;
  }

  /**
   * Rejects a url and version already used by a value set other than the allowed one.
   *
   * @param service the service
   * @param url the ValueSet.url
   * @param version the version
   * @param allowedId the id that may already hold the url and version (null for none)
   * @throws Exception if another value set holds the url and version
   */
  private static void checkUrlVersionAvailable(final EntityRepositoryService service,
    final String url, final String version, final String allowedId) throws Exception {
    final Subset subset = findSubsetByUri(service, url, version);
    if (subset != null && !subset.getId().equals(allowedId)) {
      throw FhirUtilityR4.exception(
          "Can not create multiple ValueSet resources with the same url and version. url: " + url
              + ", version: " + version + ", duplicate = " + subset.getId(),
          IssueType.INVALID, HttpServletResponse.SC_CONFLICT);
    }
  }

  /**
   * Find subset by canonical ValueSet URL and version.
   *
   * @param service the service
   * @param uri the ValueSet.url
   * @param version the version
   * @return matching subset or null
   * @throws Exception the exception
   */
  private static Subset findSubsetByUri(final EntityRepositoryService service, final String uri,
    final String version) throws Exception {
    if (StringUtility.isEmpty(uri)) {
      return null;
    }
    final SearchParameters searchParams = new SearchParameters();
    if (version == null || version.isEmpty() || "*".equals(version)) {
      searchParams.setQuery("uri:" + StringUtility.escapeQuery(uri));
    } else {
      searchParams.setQuery(StringUtility.composeQuery("AND",
          "uri:" + StringUtility.escapeQuery(uri),
          "version:" + StringUtility.escapeQuery(version)));
    }
    final ResultList<Subset> subset = service.find(searchParams, Subset.class);
    return (subset.getItems().isEmpty()) ? null : subset.getItems().get(0);
  }

  /**
   * Store normalized FHIR identifiers on a subset loaded from R4.
   *
   * @param subset the subset
   * @param identifiers the identifiers
   */
  private static void storeValueSetIdentifiers(final Subset subset,
    final List<org.hl7.fhir.r4.model.Identifier> identifiers) {
    final String stored = FhirIdentifierUtil.fromR4Identifiers(identifiers,
        subset.getAttributes().get("fhirIncludesUri"));
    if (stored != null) {
      subset.getAttributes().put(Subset.Attributes.fhirIdentifier.name(), stored);
    }
  }

  /**
   * Store normalized FHIR identifiers on a subset loaded from R5.
   *
   * @param subset the subset
   * @param identifiers the identifiers
   */
  private static void storeValueSetIdentifiersR5(final Subset subset,
    final List<org.hl7.fhir.r5.model.Identifier> identifiers) {
    final String stored = FhirIdentifierUtil.fromR5Identifiers(identifiers,
        subset.getAttributes().get("fhirIncludesUri"));
    if (stored != null) {
      subset.getAttributes().put(Subset.Attributes.fhirIdentifier.name(), stored);
    }
  }

  /**
   * Store FHIR contact details on a subset loaded from R4.
   *
   * @param subset the subset
   * @param valueSet the value set
   */
  private static void storeValueSetContactR4(final Subset subset,
    final org.hl7.fhir.r4.model.ValueSet valueSet) {
    if (valueSet.hasContact() && !valueSet.getContact().isEmpty()) {
      subset.getAttributes().put("fhirContact",
          encodeContactArrayR4(valueSet.getContact()));
    }
  }

  /**
   * Store FHIR contact details on a subset loaded from R5.
   *
   * @param subset the subset
   * @param valueSet the value set
   */
  private static void storeValueSetContactR5(final Subset subset,
    final org.hl7.fhir.r5.model.ValueSet valueSet) {
    if (valueSet.hasContact() && !valueSet.getContact().isEmpty()) {
      subset.getAttributes().put("fhirContact",
          encodeContactArrayR5(valueSet.getContact()));
    }
  }

  /**
   * Encode R4 contact details as a JSON array string.
   *
   * @param contacts the contacts
   * @return JSON array string
   */
  private static String encodeContactArrayR4(
    final List<org.hl7.fhir.r4.model.ContactDetail> contacts) {
    final IParser parser = FHIR_CONTEXT_R4.newJsonParser();
    final StringBuilder json = new StringBuilder("[");
    for (int i = 0; i < contacts.size(); i++) {
      if (i > 0) {
        json.append(',');
      }
      json.append(parser.encodeToString(contacts.get(i)));
    }
    json.append(']');
    return json.toString();
  }

  /**
   * Encode R5 contact details as a JSON array string.
   *
   * @param contacts the contacts
   * @return JSON array string
   */
  private static String encodeContactArrayR5(
    final List<org.hl7.fhir.r5.model.ContactDetail> contacts) {
    final IParser parser = FHIR_CONTEXT_R5.newJsonParser();
    final StringBuilder json = new StringBuilder("[");
    for (int i = 0; i < contacts.size(); i++) {
      if (i > 0) {
        json.append(',');
      }
      json.append(parser.encodeToString(contacts.get(i)));
    }
    json.append(']');
    return json.toString();
  }

  /**
   * If ValueSet.version is missing, set it from the loaded CodeSystem for compose.include.system.
   *
   * @param service the service
   * @param valueSet the value set
   * @param publisher the publisher
   * @throws Exception the exception
   */
  private static void injectVersionFromCodeSystemR4(final EntityRepositoryService service,
    final org.hl7.fhir.r4.model.ValueSet valueSet, final String publisher) throws Exception {
    if (!StringUtility.isEmpty(valueSet.getVersion())) {
      return;
    }
    final String systemUri = firstIncludeSystemR4(valueSet);
    if (StringUtility.isEmpty(systemUri)) {
      return;
    }
    final Terminology terminology = findTerminologyForSystem(service, systemUri, publisher, null);
    if (terminology == null) {
      // FHIR-core systems are expanded without a loaded CodeSystem / ValueSet.version
      if (isKnownFhirCoreSystem(systemUri)) {
        return;
      }
      throw FhirUtilityR4.exception(
          "ValueSet.version is required, or a CodeSystem must be loaded for compose.include.system",
          IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
    }
    // Ecosystem fixtures often omit CodeSystem.version; leave ValueSet.version empty then
    if (StringUtility.isEmpty(terminology.getVersion())) {
      LOGGER.info("  CodeSystem {} has no version; leaving ValueSet.version empty", systemUri);
      return;
    }
    LOGGER.info("  Injecting ValueSet.version={} from CodeSystem {}", terminology.getVersion(),
        systemUri);
    valueSet.setVersion(terminology.getVersion());
  }

  /**
   * Whether the system is a FHIR-core CodeSystem known to expand without local load.
   *
   * @param systemUri code system URI
   * @return true if core
   */
  private static boolean isKnownFhirCoreSystem(final String systemUri) {
    return "http://hl7.org/fhir/administrative-gender".equals(systemUri)
        || "http://hl7.org/fhir/publication-status".equals(systemUri)
        || (systemUri != null && systemUri.startsWith("http://hl7.org/fhir/")
            && !systemUri.contains("test"));
  }

  /**
   * Fhir core codes for system.
   *
   * @param systemUri the system uri
   * @return the list
   */
  private static List<String> fhirCoreCodesForSystem(final String systemUri) {
    if ("http://hl7.org/fhir/administrative-gender".equals(systemUri)) {
      return List.of("male", "female", "other", "unknown");
    }
    if ("http://hl7.org/fhir/publication-status".equals(systemUri)) {
      return List.of("draft", "active", "retired", "unknown");
    }
    return List.of();
  }

  /**
   * Fhir core display.
   *
   * @param systemUri the system uri
   * @param code the code
   * @return the string
   */
  private static String fhirCoreDisplay(final String systemUri, final String code) {
    if (code == null) {
      return null;
    }
    try {
      if ("http://hl7.org/fhir/administrative-gender".equals(systemUri)) {
        return org.hl7.fhir.r4.model.Enumerations.AdministrativeGender.fromCode(code).getDisplay();
      }
      if ("http://hl7.org/fhir/publication-status".equals(systemUri)) {
        return org.hl7.fhir.r4.model.Enumerations.PublicationStatus.fromCode(code).getDisplay();
      }
    } catch (final Exception e) {
      // fall through
    }
    return code;
  }

  /**
   * If ValueSet.version is missing, set it from the loaded CodeSystem for compose.include.system.
   *
   * @param service the service
   * @param valueSet the value set
   * @param publisher the publisher
   * @throws Exception the exception
   */
  private static void injectVersionFromCodeSystemR5(final EntityRepositoryService service,
    final org.hl7.fhir.r5.model.ValueSet valueSet, final String publisher) throws Exception {
    if (!StringUtility.isEmpty(valueSet.getVersion())) {
      return;
    }
    final String systemUri = firstIncludeSystemR5(valueSet);
    if (StringUtility.isEmpty(systemUri)) {
      return;
    }
    final Terminology terminology = findTerminologyForSystem(service, systemUri, publisher, null);
    if (terminology == null) {
      if (isKnownFhirCoreSystem(systemUri)) {
        return;
      }
      throw FhirUtilityR4.exception(
          "ValueSet.version is required, or a CodeSystem must be loaded for compose.include.system",
          IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
    }
    // Ecosystem fixtures often omit CodeSystem.version; leave ValueSet.version empty then
    if (StringUtility.isEmpty(terminology.getVersion())) {
      LOGGER.info("  CodeSystem {} has no version; leaving ValueSet.version empty", systemUri);
      return;
    }
    LOGGER.info("  Injecting ValueSet.version={} from CodeSystem {}", terminology.getVersion(),
        systemUri);
    valueSet.setVersion(terminology.getVersion());
  }

  /**
   * First include system R4.
   *
   * @param valueSet the value set
   * @return the string
   */
  private static String firstIncludeSystemR4(final org.hl7.fhir.r4.model.ValueSet valueSet) {
    if (valueSet == null || !valueSet.hasCompose() || !valueSet.getCompose().hasInclude()) {
      return null;
    }
    final org.hl7.fhir.r4.model.ValueSet.ConceptSetComponent include =
        valueSet.getCompose().getIncludeFirstRep();
    return include.hasSystem() ? include.getSystem() : null;
  }

  /**
   * First include system R5.
   *
   * @param valueSet the value set
   * @return the string
   */
  private static String firstIncludeSystemR5(final org.hl7.fhir.r5.model.ValueSet valueSet) {
    if (valueSet == null || !valueSet.hasCompose() || !valueSet.getCompose().hasInclude()) {
      return null;
    }
    final org.hl7.fhir.r5.model.ValueSet.ConceptSetComponent include =
        valueSet.getCompose().getIncludeFirstRep();
    return include.hasSystem() ? include.getSystem() : null;
  }

  /**
   * Resolve terminology ref from the loaded CodeSystem when present.
   *
   * @param service the service
   * @param systemUri the system uri
   * @param publisher the publisher
   * @param version the version
   * @param abbreviationFallback the abbreviation fallback
   * @return the terminology ref
   */
  private static TerminologyRef resolveTerminologyRef(final EntityRepositoryService service,
    final String systemUri, final String publisher, final String version,
    final String abbreviationFallback) {
    final TerminologyRef ref = new TerminologyRef();
    ref.setUri(systemUri);
    final Terminology terminology =
        findTerminologyForSystem(service, systemUri, publisher, version);
    if (terminology != null) {
      ref.setAbbreviation(terminology.getAbbreviation());
      ref.setPublisher(terminology.getPublisher());
      ref.setVersion(terminology.getVersion());
      return ref;
    }
    String abbreviation = abbreviationFallback;
    if (!StringUtility.isEmpty(abbreviationFallback) && abbreviationFallback.contains("-")) {
      abbreviation = abbreviationFallback.split("-")[0];
    }
    ref.setAbbreviation(abbreviation);
    ref.setPublisher(publisher);
    ref.setVersion(version);
    return ref;
  }

  /**
   * Find terminology for system URI, matching {@code version} or {@code attributes.fhirVersion}
   * when present so shared URIs (e.g. SNOMEDCT vs SNOMEDCT_US) are not conflated. Falls back to the
   * most recent {@code releaseDate} when version is missing or unmatched.
   *
   * @param service the service
   * @param systemUri the system uri
   * @param publisher the publisher (unused; retained for call-site compatibility)
   * @param version the version
   * @return the terminology
   */
  private static Terminology findTerminologyForSystem(final EntityRepositoryService service,
    final String systemUri, final String publisher, final String version) {
    if (StringUtility.isEmpty(systemUri)) {
      return null;
    }
    try {
      return TerminologyUtility.findByUriAndVersion(service, systemUri, version);
    } catch (final Exception e) {
      LOGGER.warn("Failed to lookup terminology for URI {} (publisher={}): {}", systemUri,
          publisher, e.getMessage());
      return null;
    }
  }

  /**
   * Store value set status R 4.
   *
   * @param subset the subset
   * @param valueSet the value set
   * @param originalRoot the original root
  */
  private static void storeValueSetStatusR4(final Subset subset,
    final org.hl7.fhir.r4.model.ValueSet valueSet, final JsonNode originalRoot) {
    // Prefer original JSON so HAPI default ACTIVE is not persisted when fixture omitted status
    if (originalRoot != null && originalRoot.has("status")
        && !originalRoot.path("status").asString("").isEmpty()) {
      subset.getAttributes().put(Subset.Attributes.fhirStatus.name(),
          originalRoot.path("status").asString());
      subset.setActive("active".equalsIgnoreCase(originalRoot.path("status").asString()));
      return;
    }
    if (originalRoot != null) {
      return;
    }
    if (valueSet.hasStatus() && valueSet.getStatus() != null) {
      subset.getAttributes().put(Subset.Attributes.fhirStatus.name(),
          valueSet.getStatus().toCode());
      subset.setActive(
          org.hl7.fhir.r4.model.Enumerations.PublicationStatus.ACTIVE == valueSet.getStatus());
    }
  }

  /**
   * Store value set status R 5.
   *
   * @param subset the subset
   * @param valueSet the value set
   * @param originalRoot the original root
  */
  private static void storeValueSetStatusR5(final Subset subset,
    final org.hl7.fhir.r5.model.ValueSet valueSet, final JsonNode originalRoot) {
    if (originalRoot != null && originalRoot.has("status")
        && !originalRoot.path("status").asString("").isEmpty()) {
      subset.getAttributes().put(Subset.Attributes.fhirStatus.name(),
          originalRoot.path("status").asString());
      subset.setActive("active".equalsIgnoreCase(originalRoot.path("status").asString()));
      return;
    }
    if (originalRoot != null) {
      return;
    }
    if (valueSet.hasStatus() && valueSet.getStatus() != null) {
      subset.getAttributes().put(Subset.Attributes.fhirStatus.name(),
          valueSet.getStatus().toCode());
      subset.setActive(
          org.hl7.fhir.r5.model.Enumerations.PublicationStatus.ACTIVE == valueSet.getStatus());
    }
  }

  /**
   * Store FHIR useContext JSON.
   *
   * @param subset the subset
   * @param valueSet the value set
   */
  private static void storeValueSetUseContextR4(final Subset subset,
    final org.hl7.fhir.r4.model.ValueSet valueSet) {
    final String json = extractResourceFieldR4(valueSet, "useContext");
    if (json != null) {
      subset.getAttributes().put(Subset.Attributes.fhirUseContext.name(), json);
    }
  }

  /**
   * Store FHIR useContext JSON.
   *
   * @param subset the subset
   * @param valueSet the value set
   */
  private static void storeValueSetUseContextR5(final Subset subset,
    final org.hl7.fhir.r5.model.ValueSet valueSet) {
    final String json = extractResourceFieldR5(valueSet, "useContext");
    if (json != null) {
      subset.getAttributes().put(Subset.Attributes.fhirUseContext.name(), json);
    }
  }

  /**
   * Store original FHIR compose JSON (prefer raw JSON so missing filter values and
   * modifierExtensions survive HAPI round-trip).
   *
   * @param subset the subset
   * @param valueSet the value set
   * @param originalRoot original resource JSON
   */
  private static void storeValueSetComposeR4(final Subset subset,
    final org.hl7.fhir.r4.model.ValueSet valueSet, final JsonNode originalRoot) {
    if (originalRoot != null && originalRoot.has("compose") && !originalRoot.get("compose").isNull()) {
      try {
        subset.getAttributes().put(Subset.Attributes.fhirCompose.name(),
            ThreadLocalMapper.get().writeValueAsString(originalRoot.get("compose")));
        return;
      } catch (final Exception e) {
        LOGGER.warn("Failed to store original ValueSet.compose JSON", e);
      }
    }
    final String json = extractResourceFieldR4(valueSet, "compose");
    if (json != null) {
      subset.getAttributes().put(Subset.Attributes.fhirCompose.name(), json);
    }
  }

  /**
   * Store original FHIR compose JSON (prefer raw JSON so missing filter values and
   * modifierExtensions survive HAPI round-trip).
   *
   * @param subset the subset
   * @param valueSet the value set
   * @param originalRoot original resource JSON
   */
  private static void storeValueSetComposeR5(final Subset subset,
    final org.hl7.fhir.r5.model.ValueSet valueSet, final JsonNode originalRoot) {
    if (originalRoot != null && originalRoot.has("compose") && !originalRoot.get("compose").isNull()) {
      try {
        subset.getAttributes().put(Subset.Attributes.fhirCompose.name(),
            ThreadLocalMapper.get().writeValueAsString(originalRoot.get("compose")));
        return;
      } catch (final Exception e) {
        LOGGER.warn("Failed to store original ValueSet.compose JSON", e);
      }
    }
    final String json = extractResourceFieldR5(valueSet, "compose");
    if (json != null) {
      subset.getAttributes().put(Subset.Attributes.fhirCompose.name(), json);
    }
  }

  /**
   * Store original FHIR extension JSON array.
   *
   * @param subset the subset
   * @param valueSet the value set
   * @param originalRoot original resource JSON
   */
  private static void storeValueSetExtensionR4(final Subset subset,
    final org.hl7.fhir.r4.model.ValueSet valueSet, final JsonNode originalRoot) {
    if (originalRoot != null && originalRoot.has("extension")
        && originalRoot.get("extension").isArray()) {
      try {
        subset.getAttributes().put(Subset.Attributes.fhirExtension.name(),
            ThreadLocalMapper.get().writeValueAsString(originalRoot.get("extension")));
        return;
      } catch (final Exception e) {
        LOGGER.warn("Failed to store original ValueSet.extension JSON", e);
      }
    }
    final String json = extractResourceFieldR4(valueSet, "extension");
    if (json != null) {
      subset.getAttributes().put(Subset.Attributes.fhirExtension.name(), json);
    }
  }

  /**
   * Store original FHIR extension JSON array.
   *
   * @param subset the subset
   * @param valueSet the value set
   * @param originalRoot original resource JSON
   */
  private static void storeValueSetExtensionR5(final Subset subset,
    final org.hl7.fhir.r5.model.ValueSet valueSet, final JsonNode originalRoot) {
    if (originalRoot != null && originalRoot.has("extension")
        && originalRoot.get("extension").isArray()) {
      try {
        subset.getAttributes().put(Subset.Attributes.fhirExtension.name(),
            ThreadLocalMapper.get().writeValueAsString(originalRoot.get("extension")));
        return;
      } catch (final Exception e) {
        LOGGER.warn("Failed to store original ValueSet.extension JSON", e);
      }
    }
    final String json = extractResourceFieldR5(valueSet, "extension");
    if (json != null) {
      subset.getAttributes().put(Subset.Attributes.fhirExtension.name(), json);
    }
  }

  /**
   * Extract a top-level JSON field from an encoded R4 ValueSet.
   *
   * @param valueSet the value set
   * @param field the field
   * @return the string
   */
  private static String extractResourceFieldR4(final org.hl7.fhir.r4.model.ValueSet valueSet,
    final String field) {
    try {
      final String encoded = FHIR_CONTEXT_R4.newJsonParser().encodeResourceToString(valueSet);
      final JsonNode node = ThreadLocalMapper.get().readTree(encoded).get(field);
      return node == null || node.isNull() ? null : node.toString();
    } catch (final Exception e) {
      LOGGER.warn("Failed to store ValueSet.{}", field, e);
      return null;
    }
  }

  /**
   * Extract a top-level JSON field from an encoded R5 ValueSet.
   *
   * @param valueSet the value set
   * @param field the field
   * @return the string
   */
  private static String extractResourceFieldR5(final org.hl7.fhir.r5.model.ValueSet valueSet,
    final String field) {
    try {
      final String encoded = FHIR_CONTEXT_R5.newJsonParser().encodeResourceToString(valueSet);
      final JsonNode node = ThreadLocalMapper.get().readTree(encoded).get(field);
      return node == null || node.isNull() ? null : node.toString();
    } catch (final Exception e) {
      LOGGER.warn("Failed to store ValueSet.{}", field, e);
      return null;
    }
  }

  /**
   * Apply stored FHIR metadata (status, useContext, compose) onto an R4 ValueSet.
   *
   * @param valueSet the value set
   * @param subset the subset
   */
  public static void applyStoredMetadataR4(final org.hl7.fhir.r4.model.ValueSet valueSet,
    final Subset subset) {
    if (valueSet == null || subset == null || subset.getAttributes() == null) {
      return;
    }
    final Map<String, String> attrs = subset.getAttributes();
    final String status = attrs.get(Subset.Attributes.fhirStatus.name());
    if (!StringUtility.isEmpty(status)) {
      try {
        valueSet.setStatus(org.hl7.fhir.r4.model.Enumerations.PublicationStatus.fromCode(status));
      } catch (final Exception e) {
        LOGGER.warn("Failed to restore ValueSet.status={}", status, e);
      }
    }
    applyStoredFieldR4(valueSet, attrs.get(Subset.Attributes.fhirUseContext.name()), "useContext");
    applyStoredFieldR4(valueSet, attrs.get(Subset.Attributes.fhirCompose.name()), "compose");
    applyStoredFieldR4(valueSet, attrs.get(Subset.Attributes.fhirExtension.name()), "extension");
    final String language = attrs.get("fhirLanguage");
    if (!StringUtility.isEmpty(language)) {
      valueSet.setLanguage(language);
    }
  }

  /**
   * Apply stored FHIR metadata (status, useContext, compose) onto an R5 ValueSet.
   *
   * @param valueSet the value set
   * @param subset the subset
   */
  public static void applyStoredMetadataR5(final org.hl7.fhir.r5.model.ValueSet valueSet,
    final Subset subset) {
    if (valueSet == null || subset == null || subset.getAttributes() == null) {
      return;
    }
    final Map<String, String> attrs = subset.getAttributes();
    final String status = attrs.get(Subset.Attributes.fhirStatus.name());
    if (!StringUtility.isEmpty(status)) {
      try {
        valueSet.setStatus(org.hl7.fhir.r5.model.Enumerations.PublicationStatus.fromCode(status));
      } catch (final Exception e) {
        LOGGER.warn("Failed to restore ValueSet.status={}", status, e);
      }
    }
    applyStoredFieldR5(valueSet, attrs.get(Subset.Attributes.fhirUseContext.name()), "useContext");
    applyStoredFieldR5(valueSet, attrs.get(Subset.Attributes.fhirCompose.name()), "compose");
    applyStoredFieldR5(valueSet, attrs.get(Subset.Attributes.fhirExtension.name()), "extension");
    final String language = attrs.get("fhirLanguage");
    if (!StringUtility.isEmpty(language)) {
      valueSet.setLanguage(language);
    }
  }

  /**
   * Apply stored field R4.
   *
   * @param valueSet the value set
   * @param json the json
   * @param field the field
   */
  private static void applyStoredFieldR4(final org.hl7.fhir.r4.model.ValueSet valueSet,
    final String json, final String field) {
    if (StringUtility.isEmpty(json)) {
      return;
    }
    try {
      final org.hl7.fhir.r4.model.ValueSet wrapper = FHIR_CONTEXT_R4.newJsonParser()
          .parseResource(org.hl7.fhir.r4.model.ValueSet.class,
              "{\"resourceType\":\"ValueSet\",\"" + field + "\":" + json + "}");
      if ("compose".equals(field) && wrapper.hasCompose()) {
        valueSet.setCompose(wrapper.getCompose());
      } else if ("useContext".equals(field) && wrapper.hasUseContext()) {
        valueSet.setUseContext(wrapper.getUseContext());
      } else if ("extension".equals(field) && wrapper.hasExtension()) {
        valueSet.setExtension(wrapper.getExtension());
      }
    } catch (final Exception e) {
      LOGGER.warn("Failed to restore ValueSet.{}", field, e);
    }
  }

  /**
   * Apply stored field R5.
   *
   * @param valueSet the value set
   * @param json the json
   * @param field the field
   */
  private static void applyStoredFieldR5(final org.hl7.fhir.r5.model.ValueSet valueSet,
    final String json, final String field) {
    if (StringUtility.isEmpty(json)) {
      return;
    }
    try {
      final org.hl7.fhir.r5.model.ValueSet wrapper = FHIR_CONTEXT_R5.newJsonParser()
          .parseResource(org.hl7.fhir.r5.model.ValueSet.class,
              "{\"resourceType\":\"ValueSet\",\"" + field + "\":" + json + "}");
      if ("compose".equals(field) && wrapper.hasCompose()) {
        valueSet.setCompose(wrapper.getCompose());
      } else if ("useContext".equals(field) && wrapper.hasUseContext()) {
        valueSet.setUseContext(wrapper.getUseContext());
      } else if ("extension".equals(field) && wrapper.hasExtension()) {
        valueSet.setExtension(wrapper.getExtension());
      }
    } catch (final Exception e) {
      LOGGER.warn("Failed to restore ValueSet.{}", field, e);
    }
  }

  /**
   * Add a subset member and optional concept back-reference.
   *
   * @param service the service
   * @param pending the pending
   * @param members the members
   * @param subsetRef the subset ref
   * @param ref the terminology ref
   * @param existingConcept the existing concept
   * @param code the code
   * @throws Exception the exception
   */
  private static void addSubsetMember(final EntityRepositoryService service,
    final Map<String, Concept> pending, final List<SubsetMember> members,
    final SubsetRef subsetRef, final TerminologyRef ref, final Concept existingConcept,
    final String code) throws Exception {
    final SubsetMember m = new SubsetMember();
    m.setId(UUID.randomUUID().toString());
    m.setActive(true);
    m.setTerminology(ref.getAbbreviation());
    m.setPublisher(ref.getPublisher());
    m.setVersion(ref.getVersion());
    m.setCode(code);
    m.setName(existingConcept == null ? "Unable to determine name" : existingConcept.getName());
    if (existingConcept != null) {
      m.setCodeActive(existingConcept.getActive());
      for (final String property : List.of("status", "notSelectable", "fhirNotSelectable", "order",
          "fhirRenderingStyle", "fhirRenderingXhtml", "fhirLabel", "fhirItemWeight")) {
        if (existingConcept.getAttributes().containsKey(property)) {
          m.getAttributes().put(property, existingConcept.getAttributes().get(property));
        }
      }
    }
    m.setSubset(subsetRef);
    members.add(m);
    if (existingConcept != null) {
      accumulateConceptSubsetMaybeFlush(service, pending, existingConcept, subsetRef);
    }
  }

  /**
   * Applies concept-level deprecation extensions from the original compose JSON.
   *
   * @param members subset members
   * @param originalRoot original ValueSet JSON
   */
  private static void applyComposeConceptExtensions(final List<SubsetMember> members,
    final JsonNode originalRoot) {
    if (members == null || members.isEmpty() || originalRoot == null) {
      return;
    }
    final JsonNode includes = originalRoot.path("compose").path("include");
    if (!includes.isArray()) {
      return;
    }
    final Map<String, SubsetMember> membersByCode = new HashMap<>();
    for (final SubsetMember member : members) {
      membersByCode.put(member.getCode(), member);
    }
    for (final JsonNode include : includes) {
      for (final JsonNode concept : include.path("concept")) {
        final SubsetMember member = membersByCode.get(concept.path("code").asString(null));
        if (member == null) {
          continue;
        }
        for (final JsonNode extension : concept.path("extension")) {
          final String url = extension.path("url").asString("");
          if (url.endsWith("/valueset-deprecated")
              && (extension.path("valueBoolean").asBoolean(false)
                  || "true".equalsIgnoreCase(extension.path("valueCode").asString()))) {
            member.getAttributes().put("fhirValuesetDeprecated", "true");
            if (!extension.has("valueBoolean")
                && "true".equalsIgnoreCase(extension.path("valueCode").asString())) {
              member.getAttributes().put("fhirValuesetDeprecatedAsCode", "true");
            }
          } else if (url.endsWith("/structuredefinition-standards-status")
              && extension.has("valueCode")) {
            member.getAttributes().put("fhirStandardsStatus", extension.path("valueCode").asString());
          } else if (url.endsWith("/valueset-label") && extension.has("valueString")) {
            member.getAttributes().put("fhirLabel", extension.path("valueString").asString());
          } else if (url.endsWith("/valueset-conceptOrder") || url.endsWith("/conceptOrder")) {
            if (extension.has("valueInteger")) {
              member.getAttributes().put("order", extension.path("valueInteger").asString());
            } else if (extension.has("valueDecimal")) {
              member.getAttributes().put("order", extension.path("valueDecimal").asString());
            }
          } else if (url.endsWith("/itemWeight")) {
            if (extension.has("valueDecimal")) {
              member.getAttributes().put("fhirItemWeight",
                  extension.path("valueDecimal").asString());
            } else if (extension.has("valueInteger")) {
              member.getAttributes().put("fhirItemWeight",
                  extension.path("valueInteger").asString());
            }
          } else if (url.endsWith("/rendering-style") && extension.has("valueString")) {
            member.getAttributes().put("fhirRenderingStyle",
                extension.path("valueString").asString());
          } else if (url.endsWith("/rendering-xhtml") && extension.has("valueString")) {
            member.getAttributes().put("fhirRenderingXhtml",
                extension.path("valueString").asString());
          } else if (url.endsWith("/valueset-concept-definition")
              && extension.has("valueString")) {
            member.getAttributes().put("fhirValuesetConceptDefinition",
                extension.path("valueString").asString());
          }
        }
      }
    }
  }

  /**
   * Find concepts matching R4 compose filters (= and regex).
   *
   * @param service the service
   * @param ref the ref
   * @param filters the filters
   * @return the list
   * @throws Exception the exception
   */
  private static List<Concept> findConceptsMatchingFiltersR4(final EntityRepositoryService service,
    final TerminologyRef ref,
    final List<org.hl7.fhir.r4.model.ValueSet.ConceptSetFilterComponent> filters)
    throws Exception {
    if (filters == null || filters.isEmpty()) {
      return service.findAll(TerminologyUtility.getTerminologyQuery(ref.getAbbreviation(),
          ref.getPublisher(), ref.getVersion()), null, Concept.class);
    }
    List<Concept> current = null;
    final List<org.hl7.fhir.r4.model.ValueSet.ConceptSetFilterComponent> propertyFilters =
        new ArrayList<>();
    for (final org.hl7.fhir.r4.model.ValueSet.ConceptSetFilterComponent filter : filters) {
      final String op = filter.getOp() == null ? null : filter.getOp().toCode();
      final List<Concept> hierarchical =
          findConceptsForHierarchyOrNotInFilter(service, ref, filter.getProperty(), op,
              filter.getValue());
      if (hierarchical != null) {
        current = intersectConceptsByCode(current, hierarchical);
      } else if ("=".equals(op) || "regex".equals(op) || "in".equals(op)
          || "not-in".equals(op)) {
        propertyFilters.add(filter);
      } else {
        LOGGER.warn("Skipping ValueSet compose.filter.op={} (only =, regex, is-a, child-of, "
            + "descendent-of, not-in are evaluated)", op);
        return List.of();
      }
    }
    if (current == null) {
      // Load all base concepts — properties may live only on CodeSystem supplements
      current = service.findAll(TerminologyUtility.getTerminologyQuery(ref.getAbbreviation(),
          ref.getPublisher(), ref.getVersion()), null, Concept.class);
    }
    if (propertyFilters.isEmpty()) {
      return current;
    }
    final Map<String, Concept> supplementByCode =
        loadSupplementOverlaysForFilters(service, ref);
    final List<Concept> matched = new ArrayList<>();
    for (final Concept concept : current) {
      final Concept forMatch = supplementByCode.isEmpty() ? concept
          : com.wci.termhub.fhir.util.CodeSystemSupplementSupport.mergeConcept(concept,
              supplementByCode.get(concept.getCode()));
      if (matchesFiltersR4(forMatch, propertyFilters)) {
        matched.add(concept);
      }
    }
    return matched;
  }

  /**
   * Find concepts matching R5 compose filters (= and regex).
   *
   * @param service the service
   * @param ref the ref
   * @param filters the filters
   * @return the list
   * @throws Exception the exception
   */
  private static List<Concept> findConceptsMatchingFiltersR5(final EntityRepositoryService service,
    final TerminologyRef ref,
    final List<org.hl7.fhir.r5.model.ValueSet.ConceptSetFilterComponent> filters)
    throws Exception {
    if (filters == null || filters.isEmpty()) {
      return service.findAll(TerminologyUtility.getTerminologyQuery(ref.getAbbreviation(),
          ref.getPublisher(), ref.getVersion()), null, Concept.class);
    }
    List<Concept> current = null;
    final List<org.hl7.fhir.r5.model.ValueSet.ConceptSetFilterComponent> propertyFilters =
        new ArrayList<>();
    for (final org.hl7.fhir.r5.model.ValueSet.ConceptSetFilterComponent filter : filters) {
      final String op = filter.getOp() == null ? null : filter.getOp().toCode();
      final List<Concept> hierarchical =
          findConceptsForHierarchyOrNotInFilter(service, ref, filter.getProperty(), op,
              filter.getValue());
      if (hierarchical != null) {
        current = intersectConceptsByCode(current, hierarchical);
      } else if ("=".equals(op) || "regex".equals(op) || "in".equals(op)
          || "not-in".equals(op)) {
        propertyFilters.add(filter);
      } else {
        LOGGER.warn("Skipping ValueSet compose.filter.op={} (only =, regex, is-a, child-of, "
            + "descendent-of, not-in are evaluated)", op);
        return List.of();
      }
    }
    if (current == null) {
      // Load all base concepts — properties may live only on CodeSystem supplements
      current = service.findAll(TerminologyUtility.getTerminologyQuery(ref.getAbbreviation(),
          ref.getPublisher(), ref.getVersion()), null, Concept.class);
    }
    if (propertyFilters.isEmpty()) {
      return current;
    }
    final Map<String, Concept> supplementByCode =
        loadSupplementOverlaysForFilters(service, ref);
    final List<Concept> matched = new ArrayList<>();
    for (final Concept concept : current) {
      final Concept forMatch = supplementByCode.isEmpty() ? concept
          : com.wci.termhub.fhir.util.CodeSystemSupplementSupport.mergeConcept(concept,
              supplementByCode.get(concept.getCode()));
      if (matchesFiltersR5(forMatch, propertyFilters)) {
        matched.add(concept);
      }
    }
    return matched;
  }

  /**
   * Resolves is-a / child-of / descendent-of / not-in compose filters.
   *
   * @param json the json
   * @return matching concepts, or null when op is not a hierarchy/not-in filter
   */
  /**
   * Rewrites filter ops that HAPI R4 FilterOperator rejects so the resource can be parsed.
   *
   * @param json the raw ValueSet JSON
   * @return JSON safe for HAPI R4 parse
   */
  private static String sanitizeUnknownR4FilterOps(final String json) {
    return json.replace("\"child-of\"", "\"=\"").replace("\"descendent-of\"", "\"=\"");
  }

  /**
   * Include node from original JSON by index.
   *
   * @param root the ValueSet JSON root
   * @param includeIndex zero-based include index
   * @return include node or null
   */
  private static JsonNode originalIncludeNode(final JsonNode root, final int includeIndex) {
    if (root == null || !root.has("compose") || !root.get("compose").has("include")) {
      return null;
    }
    final JsonNode includes = root.get("compose").get("include");
    if (!includes.isArray() || includeIndex < 0 || includeIndex >= includes.size()) {
      return null;
    }
    return includes.get(includeIndex);
  }

  /**
   * Resolves filters from original JSON (preserves child-of and related ops).
   *
   * @param service the repository
   * @param ref terminology ref
   * @param includeNode original include JSON
   * @return matching concepts, or null to fall back to HAPI filters
   * @throws Exception the exception
   */
  private static List<Concept> findConceptsMatchingFiltersFromJson(
    final EntityRepositoryService service, final TerminologyRef ref, final JsonNode includeNode)
    throws Exception {
    if (includeNode == null || !includeNode.has("filter") || !includeNode.get("filter").isArray()
        || includeNode.get("filter").isEmpty()) {
      return null;
    }
    List<Concept> current = null;
    final List<JsonNode> propertyFilters = new ArrayList<>();
    boolean sawSupported = false;
    for (final JsonNode filter : includeNode.get("filter")) {
      final String op = resolveFilterOpFromJson(filter);
      final String value = filter.path("value").asString(null);
      final List<Concept> hierarchical =
          findConceptsForHierarchyOrNotInFilter(service, ref,
              filter.path("property").asString(null), op, value);
      if (hierarchical != null) {
        sawSupported = true;
        current = intersectConceptsByCode(current, hierarchical);
      } else if ("=".equals(op) || "regex".equals(op) || "in".equals(op)
          || "not-in".equals(op)) {
        sawSupported = true;
        propertyFilters.add(filter);
      } else {
        LOGGER.warn("Skipping ValueSet compose.filter.op={} from JSON (unsupported)", op);
        return List.of();
      }
    }
    if (!sawSupported) {
      return null;
    }
    if (current == null) {
      current = service.findAll(TerminologyUtility.getTerminologyQuery(ref.getAbbreviation(),
          ref.getPublisher(), ref.getVersion()), null, Concept.class);
    }
    if (propertyFilters.isEmpty()) {
      return current;
    }
    final Map<String, Concept> supplementByCode =
        loadSupplementOverlaysForFilters(service, ref);
    final List<Concept> matched = new ArrayList<>();
    for (final Concept concept : current) {
      final Concept forMatch = supplementByCode.isEmpty() ? concept
          : com.wci.termhub.fhir.util.CodeSystemSupplementSupport.mergeConcept(concept,
              supplementByCode.get(concept.getCode()));
      boolean ok = true;
      for (final JsonNode filter : propertyFilters) {
        if (!matchesFilter(forMatch, filter.path("property").asString(null),
            resolveFilterOpFromJson(filter), filter.path("value").asString(null))) {
          ok = false;
          break;
        }
      }
      if (ok) {
        matched.add(concept);
      }
    }
    return matched;
  }

  /**
   * Intersect concept lists by code (null {@code left} means take {@code right}).
   *
   * @param left prior concepts or null
   * @param right next concepts
   * @return intersection
   */
  private static List<Concept> intersectConceptsByCode(final List<Concept> left,
    final List<Concept> right) {
    if (left == null) {
      return right;
    }
    if (right == null || right.isEmpty() || left.isEmpty()) {
      return List.of();
    }
    final Set<String> codes = new HashSet<>();
    for (final Concept c : right) {
      if (c.getCode() != null) {
        codes.add(c.getCode());
      }
    }
    final List<Concept> keep = new ArrayList<>();
    for (final Concept c : left) {
      if (c.getCode() != null && codes.contains(c.getCode())) {
        keep.add(c);
      }
    }
    return keep;
  }

  /**
   * Reads compose filter op from JSON, including R5→R4 cross-version {@code _op} extensions.
   *
   * @param filter the filter JSON node
   * @return filter op code, or null
   */
  private static String resolveFilterOpFromJson(final JsonNode filter) {
    if (filter == null || filter.isNull()) {
      return null;
    }
    final String op = filter.path("op").asString(null);
    if (op != null && !op.isEmpty()) {
      return op;
    }
    final JsonNode extensions = filter.path("_op").path("extension");
    if (extensions.isArray()) {
      for (final JsonNode ext : extensions) {
        final String url = ext.path("url").asString("");
        if (url.contains("ValueSet.compose.include.filter.op")) {
          final String code = ext.path("valueCode").asString(null);
          if (code != null && !code.isEmpty()) {
            return code;
          }
        }
      }
    }
    return null;
  }

  /**
   * Find concepts for hierarchy or not in filter.
   *
   * @param service the service
   * @param ref the ref
   * @param property the property
   * @param op the op
   * @param value the value
   * @return the list
   * @throws Exception the exception
   */
  private static List<Concept> findConceptsForHierarchyOrNotInFilter(
    final EntityRepositoryService service, final TerminologyRef ref, final String property,
    final String op, final String value) throws Exception {
    if ("is-a".equals(op) || "descendent-of".equals(op) || "child-of".equals(op)) {
      return findConceptsByHierarchy(service, ref, op, value);
    }
    if ("is-not-a".equals(op) && isConceptIdentityProperty(property)) {
      return findConceptsIsNotA(service, ref, value);
    }
    if ("not-in".equals(op) && isConceptIdentityProperty(property)) {
      return findConceptsNotIn(service, ref, value);
    }
    return null;
  }

  /**
   * Concepts for is-a (self+descendants), descendent-of (descendants only), child-of (direct
   * children).
   *
   * @param service the repository
   * @param ref terminology ref
   * @param op filter op
   * @param rootCode focus code
   * @return matching concepts
   * @throws Exception the exception
   */
  private static List<Concept> findConceptsByHierarchy(final EntityRepositoryService service,
    final TerminologyRef ref, final String op, final String rootCode) throws Exception {
    if (StringUtility.isEmpty(rootCode)) {
      return List.of();
    }
    final Concept root = TerminologyUtility.getConcept(service, ref.getAbbreviation(),
        ref.getPublisher(), ref.getVersion(), rootCode);
    if (root == null) {
      return List.of();
    }
    final List<Concept> result = new ArrayList<>();
    if ("is-a".equals(op)) {
      result.add(root);
    }
    if ("child-of".equals(op)) {
      if (root.getChildren() != null) {
        for (final ConceptRef child : root.getChildren()) {
          final Concept concept = TerminologyUtility.getConcept(service, ref.getAbbreviation(),
              ref.getPublisher(), ref.getVersion(), child.getCode());
          if (concept != null) {
            result.add(concept);
          }
        }
      }
      return result;
    }
    if (root.getDescendants() != null) {
      for (final ConceptRef descendant : root.getDescendants()) {
        final Concept concept = TerminologyUtility.getConcept(service, ref.getAbbreviation(),
            ref.getPublisher(), ref.getVersion(), descendant.getCode());
        if (concept != null) {
          result.add(concept);
        }
      }
    }
    return result;
  }

  /**
   * All terminology concepts except the named code and its descendants (is-not-a).
   *
   * @param service the repository
   * @param ref terminology ref
   * @param rootCode focus code
   * @return matching concepts
   * @throws Exception the exception
   */
  private static List<Concept> findConceptsIsNotA(final EntityRepositoryService service,
    final TerminologyRef ref, final String rootCode) throws Exception {
    final Set<String> excluded = new HashSet<>();
    if (!StringUtility.isEmpty(rootCode)) {
      excluded.add(rootCode);
      final Concept root = TerminologyUtility.getConcept(service, ref.getAbbreviation(),
          ref.getPublisher(), ref.getVersion(), rootCode);
      if (root != null && root.getDescendants() != null) {
        for (final ConceptRef descendant : root.getDescendants()) {
          if (descendant != null && descendant.getCode() != null) {
            excluded.add(descendant.getCode());
          }
        }
      }
    }
    final String query = TerminologyUtility.getTerminologyQuery(ref.getAbbreviation(),
        ref.getPublisher(), ref.getVersion());
    final List<Concept> all = service.findAll(query, null, Concept.class);
    final List<Concept> matched = new ArrayList<>();
    for (final Concept concept : all) {
      if (concept.getCode() != null && !excluded.contains(concept.getCode())) {
        matched.add(concept);
      }
    }
    return matched;
  }

  /**
   * All terminology concepts whose code is not in the comma-separated exclusion list.
   *
   * @param service the repository
   * @param ref terminology ref
   * @param excludedCsv comma-separated codes
   * @return matching concepts
   * @throws Exception the exception
   */
  private static List<Concept> findConceptsNotIn(final EntityRepositoryService service,
    final TerminologyRef ref, final String excludedCsv) throws Exception {
    final Set<String> excluded = new HashSet<>();
    if (!StringUtility.isEmpty(excludedCsv)) {
      for (final String code : excludedCsv.split(",")) {
        final String trimmed = code.trim();
        if (!trimmed.isEmpty()) {
          excluded.add(trimmed);
        }
      }
    }
    final String query = TerminologyUtility.getTerminologyQuery(ref.getAbbreviation(),
        ref.getPublisher(), ref.getVersion());
    final List<Concept> all = service.findAll(query, null, Concept.class);
    final List<Concept> matched = new ArrayList<>();
    for (final Concept concept : all) {
      if (concept.getCode() != null && !excluded.contains(concept.getCode())) {
        matched.add(concept);
      }
    }
    return matched;
  }

  /**
   * Matches filters R4.
   *
   * @param concept the concept
   * @param filters the filters
   * @return true, if successful
   */
  private static boolean matchesFiltersR4(final Concept concept,
    final List<org.hl7.fhir.r4.model.ValueSet.ConceptSetFilterComponent> filters) {
    for (final org.hl7.fhir.r4.model.ValueSet.ConceptSetFilterComponent filter : filters) {
      if (!matchesFilter(concept, filter.getProperty(),
          filter.getOp() == null ? null : filter.getOp().toCode(), filter.getValue())) {
        return false;
      }
    }
    return true;
  }

  /**
   * Matches filters R5.
   *
   * @param concept the concept
   * @param filters the filters
   * @return true, if successful
   */
  private static boolean matchesFiltersR5(final Concept concept,
    final List<org.hl7.fhir.r5.model.ValueSet.ConceptSetFilterComponent> filters) {
    for (final org.hl7.fhir.r5.model.ValueSet.ConceptSetFilterComponent filter : filters) {
      if (!matchesFilter(concept, filter.getProperty(),
          filter.getOp() == null ? null : filter.getOp().toCode(), filter.getValue())) {
        return false;
      }
    }
    return true;
  }

  /**
   * Matches a single compose filter against concept attributes.
   *
   * @param concept the concept
   * @param property the property
   * @param op the op
   * @param value the value
   * @return true, if successful
   */
  private static boolean matchesFilter(final Concept concept, final String property,
    final String op, final String value) {
    if (concept == null || StringUtility.isEmpty(property)) {
      return false;
    }
    final List<String> candidates = resolveFilterPropertyValues(concept, property);
    final Set<String> filterValues = new HashSet<>();
    if (value != null) {
      for (final String item : value.split(",")) {
        filterValues.add(item.trim());
      }
    }
    if ("not-in".equals(op)) {
      return candidates.stream().noneMatch(filterValues::contains);
    }
    if (candidates.isEmpty()) {
      return false;
    }
    if ("=".equals(op)) {
      return candidates.stream().anyMatch(v -> v.equals(value));
    }
    if ("in".equals(op)) {
      return candidates.stream().anyMatch(filterValues::contains);
    }
    if ("regex".equals(op)) {
      try {
        final Pattern pattern = Pattern.compile(value);
        return candidates.stream().anyMatch(v -> matchesRegexSafely(pattern, value, v));
      } catch (final PatternSyntaxException e) {
        throw FhirUtilityR4.exception("Invalid ValueSet compose.filter regex: " + value,
            IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
      }
    }
    return false;
  }

  /**
   * Matches a regex without evaluating known catastrophic nested-quantifier shapes. Repeated
   * single-literal expressions are evaluated directly; other unsafe shapes do not match.
   *
   * @param pattern compiled regex
   * @param regex regex source
   * @param candidate candidate value
   * @return whether the candidate matches
   */
  private static boolean matchesRegexSafely(final Pattern pattern, final String regex,
    final String candidate) {
    if (!NESTED_REGEX_QUANTIFIER.matcher(regex).find()) {
      return pattern.matcher(candidate).matches();
    }
    Character literal = null;
    for (int i = 0; i < regex.length(); i++) {
      final char c = regex.charAt(i);
      if (c == '(' || c == ')' || c == '+' || c == '*' || c == '^' || c == '$') {
        continue;
      }
      if (literal != null && literal.charValue() != c) {
        return false;
      }
      literal = c;
    }
    if (literal == null || candidate.isEmpty()) {
      return false;
    }
    final char repeated = literal.charValue();
    return candidate.chars().allMatch(c -> c == repeated);
  }

  /**
   * Whether the filter property is concept identity (code/display) rather than an attribute.
   *
   * @param property filter property code
   * @return true for code or display
   */
  private static boolean isConceptIdentityProperty(final String property) {
    return "code".equals(property) || "concept".equals(property) || "display".equals(property);
  }

  /**
   * Values for a compose filter property (supports repeating attributes).
   *
   * @param concept the concept
   * @param property filter property
   * @return candidate values
   */
  private static List<String> resolveFilterPropertyValues(final Concept concept,
    final String property) {
    if ("code".equals(property) || "concept".equals(property)) {
      return concept.getCode() == null ? List.of() : List.of(concept.getCode());
    }
    if ("display".equals(property)) {
      return concept.getName() == null ? List.of() : List.of(concept.getName());
    }
    final List<String> values = new ArrayList<>();
    if (concept.getAttributes() != null) {
      final String attr = concept.getAttributes().get(property);
      if (attr != null && !attr.isEmpty()) {
        if (attr.indexOf('\u001f') < 0) {
          values.add(attr);
        } else {
          values.addAll(List.of(attr.split("\u001f", -1)));
        }
      }
    }
    if (concept.getFhirPropertyCodings() != null) {
      for (final com.wci.termhub.model.ConceptPropertyValueCoding coding : concept
          .getFhirPropertyCodings()) {
        if (coding != null && property.equals(coding.getPropertyCode())
            && coding.getValueCode() != null && !coding.getValueCode().isEmpty()) {
          values.add(coding.getValueCode());
        }
      }
    }
    return values;
  }

  /**
   * Loads all CodeSystem supplements for the include system so compose filters can match
   * supplement-defined properties.
   *
   * @param service the service
   * @param ref base terminology ref
   * @return code → supplement concept overlay
   */
  private static Map<String, Concept> loadSupplementOverlaysForFilters(
    final EntityRepositoryService service, final TerminologyRef ref) {
    final Map<String, Concept> byCode = new LinkedHashMap<>();
    if (ref == null || ref.getUri() == null) {
      return byCode;
    }
    try {
      final List<Terminology> all = FhirUtility.lookupTerminologies(service);
      final List<Terminology> supplements = new ArrayList<>();
      for (final Terminology terminology : all) {
        if (terminology == null || terminology.getAttributes() == null) {
          continue;
        }
        final String supplementsUri = terminology.getAttributes().get("fhirSupplements");
        if (supplementsUri == null || supplementsUri.isEmpty()) {
          continue;
        }
        final String baseUri = supplementsUri.contains("|")
            ? supplementsUri.substring(0, supplementsUri.indexOf('|')) : supplementsUri;
        if (!ref.getUri().equals(baseUri)) {
          continue;
        }
        supplements.add(terminology);
      }
      if (!supplements.isEmpty()) {
        byCode.putAll(com.wci.termhub.fhir.util.CodeSystemSupplementSupport
            .loadSupplementConceptsByCode(service, supplements));
      }
    } catch (final Exception e) {
      LOGGER.debug("Unable to load supplements for filter matching", e);
    }
    return byCode;
  }

  /**
   * Stage a subset reference against a concept for batched persistence
   * (distinct concept ids keyed in {@code pending} until
   * {@link #flushConceptSubsetUpdates}).
   *
   * @param pending keyed by concept id
   * @param concept terminology concept (typically from
   *          {@link TerminologyUtility#getConcept})
   * @param subsetRef value set subset reference to append on
   *          {@link Concept#getSubsets()}
   */
  private static void accumulateConceptSubset(final Map<String, Concept> pending,
    final Concept concept, final SubsetRef subsetRef) {

    final String conceptId = concept.getId();
    if (conceptId == null || conceptId.isEmpty()) {
      throw new IllegalStateException("Concept id required for subset back-reference indexing");
    }
    final Concept tracked = pending.get(conceptId);
    if (tracked != null) {
      tracked.getSubsets().add(subsetRef);
    } else {
      concept.getSubsets().add(subsetRef);
      pending.put(conceptId, concept);
    }
  }

  /**
   * Persists all staged Concept updates via Lucene bulk update (single commit per invocation).
   *
   * @param service repository
   * @param pending mutated concepts keyed by id
   * @throws Exception the exception
   */
  private static void flushConceptSubsetUpdates(final EntityRepositoryService service,
    final Map<String, Concept> pending) throws Exception {

    if (pending.isEmpty()) {
      return;
    }
    final long t0 = System.currentTimeMillis();
    final int batchSize = pending.size();
    service.updateBulk(Concept.class, new LinkedHashMap<>(pending));
    LOGGER.debug(
        "  Concept subset back-references flushed batchSize={} durationMs={}",
        batchSize,
        System.currentTimeMillis() - t0);
    pending.clear();
  }

  /**
   * Accumulate concept subset maybe flush.
   *
   * @param service the service
   * @param pendingConceptSubsetUpdates the pending concept subset updates
   * @param concept the concept
   * @param subsetRef the subset ref
   * @throws Exception the exception
   */
  private static void accumulateConceptSubsetMaybeFlush(final EntityRepositoryService service,
    final Map<String, Concept> pendingConceptSubsetUpdates,
    final Concept concept, final SubsetRef subsetRef) throws Exception {

    accumulateConceptSubset(pendingConceptSubsetUpdates, concept, subsetRef);
    if (pendingConceptSubsetUpdates.size() >= CONCEPT_SUBSET_FLUSH_SIZE) {
      flushConceptSubsetUpdates(service, pendingConceptSubsetUpdates);
    }
  }
}
