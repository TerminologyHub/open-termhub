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

import static org.apache.commons.lang3.StringUtils.isNotBlank;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import com.wci.termhub.algo.MarkLatestRunner;
import com.wci.termhub.algo.ProgressEvent;
import com.wci.termhub.algo.ProgressListener;
import com.wci.termhub.algo.TerminologyCache;
import com.wci.termhub.algo.TreePositionAlgorithm;
import com.wci.termhub.app.ServerModeUtility;
import com.wci.termhub.fhir.rest.r4.FhirUtilityR4;
import com.wci.termhub.fhir.rest.r5.FhirUtilityR5;
import com.wci.termhub.fhir.util.CodeSystemMetadataProperty;
import com.wci.termhub.fhir.util.CodeSystemSupplementSupport;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.fhir.util.LoincConceptPropertyHelper;
import com.wci.termhub.fhir.util.LoincConstants;
import com.wci.termhub.lucene.LuceneDataAccess;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ConceptPropertyValueCoding;
import com.wci.termhub.model.ConceptRef;
import com.wci.termhub.model.ConceptRelationship;
import com.wci.termhub.model.Definition;
import com.wci.termhub.model.MetaModel;
import com.wci.termhub.model.Metadata;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Term;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;

import jakarta.servlet.http.HttpServletResponse;

/**
 * Utility class for loading CodeSystem format JSON files.
 */
public final class CodeSystemLoaderUtil {

  /** The logger. */
  private static final Logger LOGGER = LoggerFactory.getLogger(CodeSystemLoaderUtil.class);

  /** Serializes duplicate checks with terminology creation. */
  private static final Object LOAD_LOCK = new Object();

  /** The id map. Used by QA to map from test files to internal ids. */
  private static Map<String, String> idMap =
      new LinkedHashMap<String, String>(101 * 4 / 3, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, String> eldest) {
          return size() > 100;
        }
      };

  /** The Constant BATCH_SIZE. */
  private static final int DEFAULT_BATCH_SIZE = 10000;

  /**
   * Instantiates a new code system loader util.
   */
  private CodeSystemLoaderUtil() {
    // Prevent instantiation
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
   * Load concepts from CodeSystem format JSON.
   *
   * @param <T> the generic type
   * @param service the service
   * @param file the file
   * @param enablePostLoadComputations whether to compute tree positions
   * @param type the type
   * @param listener the listener
   * @return the string
   * @throws Exception the exception
   */
  public static <T> T loadCodeSystem(final EntityRepositoryService service, final File file,
    final boolean enablePostLoadComputations, final Class<T> type, final ProgressListener listener)
    throws Exception {

    return loadCodeSystem(service, file, enablePostLoadComputations, type, listener, null, null);
  }

  /**
   * Load concepts from CodeSystem format JSON.
   *
   * @param <T> the generic type
   * @param service the service
   * @param file the file
   * @param enablePostLoadComputations whether to compute tree positions
   * @param type the type
   * @param listener the listener
   * @param isSyndicated the is syndicated
   * @param markLatestRunner optional runner for mark-latest (null to skip)
   * @return the string
   * @throws Exception the exception
   */
  public static <T> T loadCodeSystem(final EntityRepositoryService service, final File file,
    final boolean enablePostLoadComputations, final Class<T> type, final ProgressListener listener,
    final Boolean isSyndicated, final MarkLatestRunner markLatestRunner) throws Exception {

    return indexCodeSystem(service, file, enablePostLoadComputations, type, listener, isSyndicated,
        markLatestRunner);
  }

  /**
   * Index concepts from CodeSystem format JSON.
   *
   * @param <T> the generic type
   * @param service the service
   * @param file the file
   * @param enablePostLoadComputations whether to compute tree positions
   * @param type the type
   * @param listener the listener
   * @param isSyndicated the is syndicated
   * @param markLatestRunner the mark latest runner
   * @return the string
   * @throws Exception the exception
   */
  @SuppressWarnings("unchecked")
  private static <T> T indexCodeSystem(final EntityRepositoryService service, final File file,
    final boolean enablePostLoadComputations, final Class<T> type, final ProgressListener listener,
    final Boolean isSyndicated, final MarkLatestRunner markLatestRunner) throws Exception {

    SystemReportUtility.logMemory();

    final long startTime = System.currentTimeMillis();
    final List<Concept> conceptBatch = new ArrayList<>(DEFAULT_BATCH_SIZE);
    final List<ConceptRelationship> relationshipBatch = new ArrayList<>(DEFAULT_BATCH_SIZE);
    final List<Term> termBatch = new ArrayList<>(DEFAULT_BATCH_SIZE);
    final TerminologyCache terminologyCache = new TerminologyCache();

    final JsonNode jsonContent = getRootWithoutConcepts(file);
    registerHierarchyPropertyCodes(jsonContent, terminologyCache);

    try {

      // Set listener to 0%
      listener.updateProgress(new ProgressEvent(0));
      final int progressDenominator = enablePostLoadComputations ? 50 : 100;
      final float progressScale = 100.0f * progressDenominator / 100.0f;

      LOGGER.info("Indexing CodeSystem {} = {}", jsonContent.path("title"),
          jsonContent.path("url"));
      if (LOGGER.isDebugEnabled()) {
        LOGGER.debug("  batch size: {}, limit: {}", DEFAULT_BATCH_SIZE);
      }

      // Basic checks
      // Validate required fields
      final JsonNode urlNode = jsonContent.get("url");
      if (urlNode == null || urlNode.isMissingNode()) {
        throw FhirUtilityR4.exception("CodeSystem.url is required", IssueType.INVALID,
            HttpServletResponse.SC_BAD_REQUEST);
      }

      // Abbreviation computed from title (LNC, SNOMEDCT_US pass through); URL only if title empty
      final String url = jsonContent.path("url").asString();
      String abbreviation =
          StringUtility.computeAbbreviation(jsonContent.path("title").asString(), url);
      final String publisher = jsonContent.path("publisher").asString();
      final String version = jsonContent.path("version").asString();
      if ("supplement".equals(jsonContent.path("content").asString(null))) {
        validateSupplementBase(service, jsonContent.path("supplements").asString(null));
      }
      Terminology terminology = null;
      synchronized (LOAD_LOCK) {
        // Same url+version with a different abbreviation is allowed (SNOMED CT vs
        // SNOMEDCT_US share http://snomed.info/sct; syndication may rewrite version to the date).
        // A clash suffix (_2, _3) still means this url+version was already loaded.
        for (final Terminology existing : findTerminologiesByUri(service, url, version)) {
          if (isReloadOfSameCodeSystem(abbreviation, existing.getAbbreviation())) {
            throw FhirUtilityR4.exception(
                "Can not create multiple CodeSystem resources with the same url and version. url: "
                    + url + ", version: " + version + ", duplicate = " + existing.getId(),
                IssueType.INVALID, HttpServletResponse.SC_CONFLICT);
          }
        }
        terminology = findTerminology(service, abbreviation, publisher, version);

        if (terminology != null) {
          if (url.equals(terminology.getUri())) {
            throw FhirUtilityR4.exception(
                "Can not create multiple CodeSystem resources with the same url and version. url: "
                    + url + ", version: " + version + ", duplicate = " + terminology.getId(),
                IssueType.INVALID, HttpServletResponse.SC_CONFLICT);
          }
          // Same title, different URL (e.g. lang-ende vs lang-ende-N). Pick an unused abbreviation.
          abbreviation = StringUtility.resolveAbbreviationClash(abbreviation,
              a -> findTerminology(service, a, publisher, version) != null);
        }

        // Create the terminology
        terminology =
            createTerminology(service, jsonContent, enablePostLoadComputations, abbreviation);
      }

      // Extract metadata from root
      final List<Metadata> metadataList = createMetadata(terminology, jsonContent);
      if (metadataList != null && !metadataList.isEmpty()) {
        for (final Metadata metadata : metadataList) {
          service.add(Metadata.class, metadata);
        }
      }

      if (metadataList == null) {
        throw FhirUtilityR4.exception("Unexpected null metadata list", IssueType.INVALID,
            HttpServletResponse.SC_EXPECTATION_FAILED);
      }

      int conceptCount = 0;
      int relationshipCount = 0;
      int termCount = 0;
      LOGGER.info("  initialize terminology cache");
      try (JsonParser parser = ThreadLocalMapper.get().createParser(file)) {

        // You can iterate through the tokens one by one
        while (parser.nextToken() != null) {

          // Get the current token
          final JsonToken token = parser.currentToken();

          // Example: Find the start of a nested JSON array
          if (token == JsonToken.START_ARRAY && "concept".equals(parser.currentName())) {

            // Process each object within the array without loading the whole
            // array into memory
            while (parser.nextToken() != JsonToken.END_ARRAY) {

              // Use ObjectMapper to read the sub-object as a JsonNode
              final JsonNode conceptNode = parser.readValueAsTree();
              conceptCount += cacheConcept(conceptNode, terminologyCache);

            }
          }
        }
      }

      final int totalConceptCount = conceptCount;
      conceptCount = 0;

      LOGGER.info("  index concepts");
      try (JsonParser parser = ThreadLocalMapper.get().createParser(file)) {

        // You can iterate through the tokens one by one
        while (parser.nextToken() != null) {

          // Get the current token
          final JsonToken token = parser.currentToken();

          // Example: Find the start of a nested JSON array
          if (token == JsonToken.START_ARRAY && "concept".equals(parser.currentName())) {

            // Process each object within the array without loading the whole
            // array into memory
            while (parser.nextToken() != JsonToken.END_ARRAY) {

              // Use ObjectMapper to read the sub-object as a JsonNode
              final JsonNode conceptNode = parser.readValueAsTree();
              for (final JsonNode flattenedConceptNode : flattenConcepts(conceptNode)) {

                final Concept concept = createConcept(flattenedConceptNode, terminology,
                    terminologyCache, enablePostLoadComputations);
                computeParentsChildren(concept, terminologyCache);
                final JsonNode relationships = flattenedConceptNode.path("property");
                final List<ConceptRelationship> conceptRelationships =
                    createRelationships(relationships, concept, terminology, terminologyCache);
                relationshipBatch.addAll(conceptRelationships);
                relationshipCount++;

                // we should not duplicate the data
                // concept.getRelationships().addAll(conceptRelationships);

                if (relationshipBatch.size() == DEFAULT_BATCH_SIZE) {
                  service.addBulk(ConceptRelationship.class, new ArrayList<>(relationshipBatch));
                  relationshipBatch.clear();
                  LOGGER.info("  relationships count: {}", relationshipCount);
                }

                // Process terms (only when enabled)
                if (enablePostLoadComputations) {
                  for (final Term term : concept.getTerms()) {
                    termBatch.add(term);
                    termCount++;
                    if (termBatch.size() == DEFAULT_BATCH_SIZE) {
                      service.addBulk(Term.class, new ArrayList<>(termBatch));
                      termBatch.clear();
                      LOGGER.info("  terms count: {}", termCount);
                    }
                  }
                }

                // this should never happen
                if ((concept.getCode() == null) || (concept.getName() == null)) {
                  throw FhirUtilityR4.exception("Concept code is unexpectedly null = " + concept,
                      IssueType.INVALID, HttpServletResponse.SC_EXPECTATION_FAILED);

                }

                // Add concept to batch
                conceptBatch.add(concept);
                conceptCount++;
                if (conceptBatch.size() == DEFAULT_BATCH_SIZE) {
                  service.addBulk(Concept.class, new ArrayList<>(conceptBatch));
                  conceptBatch.clear();
                  LOGGER.info("  concept count: {}", conceptCount);
                  SystemReportUtility.logMemory();

                  // Progress update
                  listener.updateProgress(new ProgressEvent(
                      (int) ((conceptCount * 1.0 / totalConceptCount) * progressScale)));
                }
              }
            }
          }
        }
      } // end concepts loop

      if (!relationshipBatch.isEmpty()) {
        service.addBulk(ConceptRelationship.class, new ArrayList<>(relationshipBatch));
        LOGGER.info("  relationships count: {}", relationshipCount);
      }
      if (enablePostLoadComputations && !termBatch.isEmpty()) {
        service.addBulk(Term.class, new ArrayList<>(termBatch));
        LOGGER.info("  terms count: {}", termCount);
      }
      if (!conceptBatch.isEmpty()) {
        service.addBulk(Concept.class, new ArrayList<>(conceptBatch));
        LOGGER.info("  concept count: {}", conceptCount);
      }

      // Progress update
      listener.updateProgress(
          new ProgressEvent((int) ((conceptCount * 1.0 / totalConceptCount) * progressScale)));
      LOGGER.info("  final counts - concepts: {}, relationships: {}, terms: {}, time: {}",
          conceptCount, relationshipCount, termCount, (System.currentTimeMillis() - startTime));

      // Free up some memory
      relationshipBatch.clear();
      termBatch.clear();

      // compute tree positions if required
      if (enablePostLoadComputations) {

        // Set listener to 51%
        listener.updateProgress(new ProgressEvent(51));

        final ProgressListener listener2 = new ProgressListener() {

          /**
           * Update progress.
           *
           * @param event the event
           */
          @Override
          public void updateProgress(final ProgressEvent event) {
            // Take the event progress and rescale it for here
            int progress = 50 + (int) (event.getProgress() * progressScale);
            listener.updateProgress(new ProgressEvent(progress));
          }
        };

        computeConceptTreePositions(service, terminology, listener2);
      }
      LOGGER.info("  duration: {} ms", (System.currentTimeMillis() - startTime));
      SystemReportUtility.logMemory();

      // Get the terminology again because the tree position computer would've
      // changed it
      terminology = service.get(terminology.getId(), Terminology.class, false);
      // Set loaded to true and save it again
      terminology.getAttributes().put("loaded", "true");
      if (isSyndicated != null && isSyndicated) {
        terminology.getAttributes().put("syndicated", "true");
      }
      service.update(Terminology.class, terminology.getId(), terminology);

      // Mark latest terminology/mapset/subset version for this
      // abbreviation/publisher
      if (markLatestRunner != null) {
        markLatestRunner.run(terminology.getAbbreviation(), terminology.getPublisher());
      }

      // Set listener to 100%
      listener.updateProgress(new ProgressEvent(100));

      // Terminology list / $lookup caches must not keep pre-load entries
      FhirUtility.clearCaches();

      // R4
      if (type == org.hl7.fhir.r4.model.CodeSystem.class) {
        return (T) FhirUtilityR4.toR4(terminology);
      }
      // else R5
      return (T) FhirUtilityR5.toR5(terminology);

    } catch (final Exception e) {
      LOGGER.error("Error indexing code system.", e);
      throw e;
    }
  }

  /**
   * Validates that a supplement's target code system URL is loaded.
   *
   * @param service the service
   * @param supplements the CodeSystem.supplements canonical
   * @throws Exception if the target URL is missing, not loaded, or ambiguous
   */
  private static void validateSupplementBase(final EntityRepositoryService service,
    final String supplements) throws Exception {
    if (StringUtility.isEmpty(supplements)) {
      throw FhirUtilityR4.exception(
          "CodeSystem.supplements is required when CodeSystem.content is supplement",
          IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
    }
    final List<Terminology> bases =
        CodeSystemSupplementSupport.findBaseTerminologies(service, supplements);
    if (bases.isEmpty()) {
      // A pinned version that is not loaded still succeeds when another version of the URL is.
      final CodeSystemSupplementSupport.Canonical parts =
          CodeSystemSupplementSupport.parseCanonical(supplements);
      if (parts != null && !StringUtility.isEmpty(parts.getVersion())
          && !CodeSystemSupplementSupport.findBaseTerminologies(service, parts.getUrl()).isEmpty()) {
        return;
      }
      throw FhirUtilityR4.exception("Supplemented code system not loaded: " + supplements,
          IssueType.NOTFOUND, HttpServletResponse.SC_EXPECTATION_FAILED);
    }
    if (bases.size() > 1) {
      throw FhirUtilityR4.exception("Ambiguous supplemented code system: " + bases.size()
          + " versions loaded for " + supplements, IssueType.INVALID,
          HttpServletResponse.SC_EXPECTATION_FAILED);
    }
  }

  /**
   * Whether a stored abbreviation is this CodeSystem: the computed value or a clash suffix.
   *
   * @param computed the abbreviation computed from the incoming title
   * @param stored the abbreviation already stored for the same url and version
   * @return true when this is a reload of the same CodeSystem
   */
  private static boolean isReloadOfSameCodeSystem(final String computed, final String stored) {
    if (computed == null || stored == null) {
      return false;
    }
    if (computed.equals(stored)) {
      return true;
    }
    final String prefix = computed + "_";
    if (!stored.startsWith(prefix) || stored.length() == prefix.length()) {
      return false;
    }
    for (int i = prefix.length(); i < stored.length(); i++) {
      if (!Character.isDigit(stored.charAt(i))) {
        return false;
      }
    }
    return true;
  }

  /**
   * Gets the terminology, including an in-progress load.
   *
   * @param service the service
   * @param abbreviation the abbreviation
   * @param publisher the publisher
   * @param version the version
   * @return the terminology
   * @throws Exception the exception
   */
  private static Terminology findTerminology(final EntityRepositoryService service,
    final String abbreviation, final String publisher, final String version) throws Exception {

    String versionToLookup = version;
    // For SNOMED, set the terminology version to just the base version at the
    // end of the URL
    if (abbreviation.contains("SNOMED") && version.contains("/")) {
      versionToLookup = version.replaceFirst(".*/", "");
    }

    final SearchParameters searchParams = new SearchParameters();
    searchParams.setQuery(
        TerminologyUtility.getTerminologyAbbrQuery(abbreviation, publisher, versionToLookup));
    searchParams.setFilterUnloaded(false);
    final ResultList<Terminology> terminology = service.find(searchParams, Terminology.class);

    return (terminology.getItems().isEmpty()) ? null : terminology.getItems().get(0);
  }

  /**
   * Find terminologies by CodeSystem URL and version, including in-progress loads.
   *
   * @param service the service
   * @param uri the CodeSystem.url
   * @param version the version
   * @return matching terminologies (empty if none)
   * @throws Exception the exception
   */
  private static List<Terminology> findTerminologiesByUri(final EntityRepositoryService service,
    final String uri, final String version) throws Exception {
    if (StringUtility.isEmpty(uri)) {
      return List.of();
    }
    final String versionToLookup = version;
    final SearchParameters searchParams = new SearchParameters();
    // Do not use version:* — escapeQuery turns * into a literal and misses versionless CS rows
    if (versionToLookup == null || versionToLookup.isEmpty() || "*".equals(versionToLookup)) {
      searchParams.setQuery("uri:" + StringUtility.escapeQuery(uri));
    } else {
      searchParams.setQuery(StringUtility.composeQuery("AND",
          "uri:" + StringUtility.escapeQuery(uri),
          "attributes.fhirVersion:" + StringUtility.escapeQuery(versionToLookup)));
    }
    searchParams.setLimit(1000);
    searchParams.setFilterUnloaded(false);
    final ResultList<Terminology> list = service.find(searchParams, Terminology.class);
    return list.getItems();
  }

  /**
   * Creates the terminology.
   *
   * @param service the service
   * @param root the root
   * @param enablePostLoadComputations the compute tree positions
   * @param abbreviationOverride optional abbreviation override (null to derive)
   * @return the terminology
   * @throws Exception the exception
   */
  private static Terminology createTerminology(final EntityRepositoryService service,
    final JsonNode root, final boolean enablePostLoadComputations,
    final String abbreviationOverride) throws Exception {

    // Validate that this is a CodeSystem resource
    if (!root.has("resourceType") || !"CodeSystem".equals(root.get("resourceType").asString())) {
      throw FhirUtilityR4.exception("Invalid resource type - expected CodeSystem",
          IssueType.INVALID, HttpServletResponse.SC_EXPECTATION_FAILED);
    }

    final Terminology terminology = new Terminology();
    final Map<String, String> attributes = new HashMap<>();

    // The HAPI Plan server @Create method blanks the identifier on sending a
    // code system in. Always create a new identifier.
    terminology.setId(UUID.randomUUID().toString());
    attributes.put("loaded", "false");

    // Set "originalId" if provided
    final String originalId = root.path("id").asString();
    if (isNotBlank(originalId)) {
      attributes.put("originalId", originalId);
      idMap.put(originalId, terminology.getId());
    }

    terminology.setActive(true);
    terminology.setUri(root.path("url").asString());
    terminology.setName(root.path("name").asString());
    // Prefer title abbreviation (product convention: LNC, SNOMEDCT_US, …); URL only if title empty
    String abbreviation = abbreviationOverride;
    if (StringUtility.isEmpty(abbreviation)) {
      abbreviation =
          StringUtility.computeAbbreviation(root.path("title").asString(), terminology.getUri());
    }
    terminology.setAbbreviation(abbreviation);
    final String contentMode = root.path("content").asString(null);
    if (!StringUtility.isEmpty(contentMode)) {
      attributes.put("fhirContent", contentMode);
    }
    final String supplements = root.path("supplements").asString(null);
    if (!StringUtility.isEmpty(supplements)) {
      attributes.put("fhirSupplements", supplements);
    }
    final String originalTitle = root.path("title").asString(null);
    if (!StringUtility.isEmpty(originalTitle)) {
      attributes.put("fhirTitle", originalTitle);
    }
    terminology.setPublisher(root.path("publisher").asString());
    terminology.setVersion(root.path("version").asString());
    for (final JsonNode property : root.path("property")) {
      if ("http://hl7.org/fhir/concept-properties#notSelectable"
          .equals(property.path("uri").asString())) {
        attributes.put("fhirNotSelectablePropertyCode", property.path("code").asString());
      }
    }
    // For SNOMED, set the terminology version to just the base version at the
    // end of the URL
    if (terminology.getUri().contains("snomed") && terminology.getVersion().contains("/")) {
      terminology.setVersion(terminology.getVersion().replaceFirst(".*/", ""));
    }
    // Store the full date string with timezone information
    final String fullDateString = root.path("date").asString();
    terminology.setReleaseDate(fullDateString);
    terminology.setFamily(terminology.getAbbreviation());
    terminology.setConceptCt(root.path("count").asLong(0));

    // Set terminology attributes
    final JsonNode properties = root.path("property");
    for (final JsonNode property : properties) {
      final String code = property.path("code").asString();
      if (code != null && !code.isEmpty()) {
        if (property.has("type") && !property.path("type").asString("").isEmpty()) {
          attributes.put("fhirPropType:" + code, property.path("type").asString());
        }
        if (property.has("uri") && !property.path("uri").asString("").isEmpty()) {
          attributes.put("fhirPropUri:" + code, property.path("uri").asString());
        }
      }
      final String uri = property.path("uri").asString();
      // [ https:, , terminologyhub.com, model, terminology, attributes,
      // autocomplete ]
      if (uri == null || uri.isEmpty() || !uri.contains("terminology/attributes")) {
        continue;
      }
      attributes.put(property.path("code").asString(), property.path("description").asString());
    }
    if (!root.path("description").isMissingNode()) {
      attributes.put("description", root.path("description").asString());
    }
    if (!root.path("copyright").isMissingNode()) {
      attributes.put("copyright", root.path("copyright").asString());
    }
    if (root.has("identifier") && root.get("identifier").isArray()) {
      attributes.put("fhirIdentifier", root.get("identifier").toString());
    }
    if (!root.path("valueSet").isMissingNode()) {
      attributes.put("valueSet", root.path("valueSet").asString());
    }
    if (root.has("contact") && root.get("contact").isArray()) {
      attributes.put("fhirContact", root.get("contact").toString());
    }
    if (!root.path("caseSensitive").isMissingNode()) {
      attributes.put("caseSensitive", Boolean.toString(root.path("caseSensitive").asBoolean()));
    }
    if (!root.path("versionNeeded").isMissingNode()) {
      attributes.put("versionNeeded", Boolean.toString(root.path("versionNeeded").asBoolean()));
    }
    if (!root.path("compositional").isMissingNode()) {
      attributes.put("fhirCompositional", Boolean.toString(root.path("compositional").asBoolean()));
    }
    if (root.has("experimental")) {
      attributes.put("experimental", Boolean.toString(root.path("experimental").asBoolean()));
    }
    if (root.has("status")) {
      attributes.put("fhirStatus", root.path("status").asString());
    }
    if (root.has("language") && !root.path("language").asString("").isEmpty()) {
      attributes.put("fhirLanguage", root.path("language").asString());
    }
    final StringBuilder reservedSpaces = new StringBuilder();
    for (final JsonNode extension : root.path("extension")) {
      final String extUrl = extension.path("url").asString("");
      if (extUrl.endsWith("/structuredefinition-standards-status")
          && extension.has("valueCode")) {
        attributes.put("standards-status", extension.path("valueCode").asString());
      } else if (extUrl.endsWith("/codesystem-supplement-type") && extension.has("valueCode")) {
        attributes.put("fhirSupplementType", extension.path("valueCode").asString());
      } else if (extUrl.endsWith("/codesystem-supplement-global")
          && extension.has("valueBoolean")) {
        attributes.put("fhirSupplementGlobal",
            Boolean.toString(extension.path("valueBoolean").asBoolean()));
      } else if (extUrl.endsWith("/codesystem-reservedCodeSpace")) {
        String pattern = null;
        String defaultDisplay = "User-assigned";
        final JsonNode nested = extension.get("extension");
        if (nested != null && nested.isArray()) {
          for (final JsonNode nest : nested) {
            final String nestUrl = nest.path("url").asString("");
            if ("reservedCodeSpace".equals(nestUrl) || nestUrl.endsWith("/reservedCodeSpace")) {
              pattern = nest.path("valueString").asString(null);
            } else if ("default-display".equals(nestUrl) || nestUrl.endsWith("/default-display")) {
              final String dd = nest.path("valueString").asString(null);
              if (dd != null && !dd.isEmpty()) {
                defaultDisplay = dd;
              }
            }
          }
        }
        if (pattern != null && !pattern.isEmpty()) {
          if (reservedSpaces.length() > 0) {
            reservedSpaces.append('\n');
          }
          reservedSpaces.append(pattern).append('\t').append(defaultDisplay);
        }
      }
    }
    if (reservedSpaces.length() > 0) {
      attributes.put("fhirReservedCodeSpaces", reservedSpaces.toString());
    }
    attributes.put("fhirVersion", root.path("version").asString());
    attributes.put(Terminology.Attributes.treePositions.property(),
        Boolean.toString(enablePostLoadComputations));
    terminology.setAttributes(attributes);

    if (LOGGER.isDebugEnabled()) {
      LOGGER.debug("CodeSystemLoaderUtil: terminology: {}", terminology);
    }
    service.add(Terminology.class, terminology);

    LOGGER.info("Created terminology: {}, publisher: {}, version: {}, id: {}",
        terminology.getAbbreviation(), terminology.getPublisher(), terminology.getVersion(),
        terminology.getId());
    LuceneDataAccess.clearReaderForClass(Terminology.class);
    return terminology;
  }

  /**
   * Creates the metadata.
   *
   * @param terminology the terminology
   * @param root the root
   * @return the metadata
   */
  private static List<Metadata> createMetadata(final Terminology terminology, final JsonNode root) {
    if (LOGGER.isDebugEnabled()) {
      LOGGER.debug("Create metadata");
    }

    final List<Metadata> metadataList = new ArrayList<>();

    final JsonNode properties = root.path("property");
    for (final JsonNode property : properties) {

      // {"code":"morphologic abnormality",
      // "uri":"https://terminologyhub.com/model/concept/semanticType/
      // MorphologicAbnormality","type":"string"}

      final String uri = property.path("uri").asString();
      if (StringUtility.isEmpty(uri) || !uri.contains("/")) {
        continue;
      }
      final String[] uriParts = FieldedStringTokenizer.split(uri, "/");

      if (uriParts.length < 4) {
        continue;
      }

      // e.g. modelType is "concept"
      final String modelType = uriParts[uriParts.length - 3];

      // Avoid creating metadata for "terminology" things
      if ("terminology".equals(modelType)) {
        continue;
      }

      final String code = property.path("code").asString();
      final String description = property.path("description").asString();
      final String fieldType = uriParts[uriParts.length - 2];
      final String fhirType = property.path("type").asString();

      try {

        final Metadata metadata = new Metadata();
        metadata.setId(UUID.randomUUID().toString());
        metadata.setCode(code);
        metadata.setName(description);
        metadata.setActive(true);
        metadata.setPublisher(terminology.getPublisher());
        metadata.setTerminology(terminology.getAbbreviation());
        metadata.setVersion(terminology.getVersion());
        metadata.setModel(MetaModel.Model.valueOf(modelType));
        metadata.setField(MetaModel.Field.valueOf(fieldType));
        if (!fhirType.isEmpty()) {
          metadata.getAttributes().put("fhirPropertyType", fhirType);
        }
        metadataList.add(metadata);
        if (LOGGER.isDebugEnabled()) {
          LOGGER.debug("    ADD metadata = {}", metadata.toString());
        }

      } catch (final IllegalArgumentException e) {
        LOGGER.warn(
            "Skipping metadata due to invalid model or field type: model={}, field={}, code={}, name={}",
            modelType, fieldType, code, description);
      }
    }

    return metadataList;
  }

  /**
   * Creates the concept.
   *
   * @param conceptNode the concept node
   * @param terminology the terminology
   * @param cache the cache
   * @param enablePostLoadComputations the enable post load computations
   * @return the concept
   * @throws Exception the exception
   */
  private static Concept createConcept(final JsonNode conceptNode, final Terminology terminology,
    final TerminologyCache cache, final boolean enablePostLoadComputations) throws Exception {

    final Concept concept = new Concept();

    final String id = UUID.randomUUID().toString();
    if (conceptNode.has("id")) {
      concept.getAttributes().put("originalId", conceptNode.path("id").asString());
    }

    concept.setId(id);
    concept.setCode(conceptNode.path("code").asString());
    concept.setTerminology(terminology.getAbbreviation());
    concept.setVersion(terminology.getVersion());
    concept.setPublisher(terminology.getPublisher());
    concept.setActive(cache.isActive(concept.getCode()));
    concept.setDefined(cache.getDefined(concept.getCode()));
    concept.setLeaf(cache.isLeaf(concept.getCode()));
    concept.setName(cache.getConceptName(concept.getCode()));
    concept.setNormName(StringUtility.normalize(concept.getName()));
    concept.setStemName(StringUtility.normalizeWithStemming(concept.getName()));

    // Set concept ID if different from code
    final String conceptId = conceptNode.path("conceptId").asString(null);
    if (conceptId != null && !conceptId.equals(concept.getCode())) {
      concept.getAttributes().put("conceptId", conceptId);
    }

    final List<Term> terms = createTerms(terminology, concept, conceptNode);
    concept.getTerms().addAll(terms);

    final List<Definition> definitions = createDefinitions(terminology, concept, conceptNode);
    concept.getDefinitions().addAll(definitions);

    applyConceptExtensions(concept, conceptNode);

    // Process common properties
    final JsonNode properties = conceptNode.path("property");
    for (final JsonNode property : properties) {
      final String code = property.path("code").asString();
      String value = null;

      if (property.has("valueString")) {
        value = property.path("valueString").asString();
      } else if (property.has("valueBoolean")) {
        value = property.path("valueBoolean").asString();
      } else if (property.has("valueInteger")) {
        value = property.path("valueInteger").asString();
      } else if (property.has("valueDecimal")) {
        value = property.path("valueDecimal").asString();
      } else if (property.has("valueDateTime")) {
        value = property.path("valueDateTime").asString();
      } else if (property.has("valueDate")) {
        value = property.path("valueDate").asString();
      }

      // Handle * properties with valueCoding
      // Store the valueCoding code and display in attributes for later use
      // Primary properties (system, property, etc.) are stored once (duplicates ignored).
      // Other valueCoding rows keep duplicate property codes in fhirPropertyCodings (not Map keys).
      if (property.has("valueCoding")) {
        final JsonNode valueCoding = property.path("valueCoding");
        if (valueCoding.has("code")) {
          final String codingCode = valueCoding.path("code").asString();
          // Primary properties that should only be stored once
          final boolean isPrimary = "system".equals(code) || "property".equals(code)
              || "component".equals(code) || "class".equals(code)
              || "method_typ".equals(code) || "scale_typ".equals(code)
              || "time_aspct".equals(code);
          if (isPrimary) {
            // Skip if already exists (duplicate primary property)
            if (concept.getAttributes().containsKey(code)) {
              continue;
            }
            // Store primary property without index
            concept.getAttributes().put(code, codingCode);
            if (valueCoding.has("display")) {
              final String display = valueCoding.path("display").asString();
              concept.getAttributes().put(code + "_display", display);
            }
          } else {
            final ConceptPropertyValueCoding entry = new ConceptPropertyValueCoding();
            entry.setPropertyCode(code);
            entry.setValueCode(codingCode);
            if (valueCoding.has("system") && !valueCoding.path("system").asString("").isEmpty()) {
              entry.setValueSystem(valueCoding.path("system").asString());
            }
            if (valueCoding.has("version") && !valueCoding.path("version").asString("").isEmpty()) {
              entry.setValueVersion(valueCoding.path("version").asString());
            }
            if (valueCoding.has("display")) {
              entry.setValueDisplay(valueCoding.path("display").asString());
            }
            if (property.has("extension")) {
              for (final JsonNode ext : property.get("extension")) {
                final String url = ext.path("url").asString(null);
                if (url == null || !ext.has("valueString")) {
                  continue;
                }
                final String extValue = ext.path("valueString").asString(null);
                if (extValue == null || extValue.isBlank()) {
                  continue;
                }
                if (url.endsWith("/AnswerListLinkType")
                    || LoincConceptPropertyHelper.EXT_ANSWER_LIST_LINK_TYPE.equals(url)) {
                  entry.setAnswerListLinkType(extValue);
                } else if (url.endsWith("/ApplicableContext")
                    || LoincConceptPropertyHelper.EXT_APPLICABLE_CONTEXT.equals(url)) {
                  entry.setApplicableContext(extValue);
                }
              }
            }
            concept.getFhirPropertyCodings().add(entry);
          }
        }
        continue;
      }

      // Regenstrief mode: concept semanticType is not indexed (CodeSystem property defs unchanged)
      if ("semanticType".equals(code)) {
        if (value != null && !ServerModeUtility.isRegenstriefImportMode()) {
          concept.getSemanticTypes().add(value);
          concept.getAttributes().put(code, value);
        }
        continue;
      }
      else if ("status".equals(code)) {
        if (property.has("valueCode")) {
          final String statusCode = property.path("valueCode").asString();
          // Only FHIR concept-properties#status values drive Concept.active
          if (isFhirConceptStatusCode(statusCode)
              && !"deprecated".equalsIgnoreCase(statusCode)) {
            concept.setActive("active".equalsIgnoreCase(statusCode));
          }
          // Regenstrief LOINC uses uppercase STATUS; suppress lowercase status only for LOINC
          if (!suppressLoincStatusAttribute(terminology)) {
            concept.getAttributes().put("status", statusCode);
          }
        } else if (value != null) {
          if (isFhirConceptStatusCode(value)) {
            concept.setActive("active".equalsIgnoreCase(value));
          } else if (Boolean.parseBoolean(value) || "false".equalsIgnoreCase(value)) {
            concept.setActive(Boolean.parseBoolean(value));
          }
          if (!suppressLoincStatusAttribute(terminology)) {
            concept.getAttributes().put("status", value);
          }
        }
      }
      else if ("inactive".equals(code)) {
        // FHIR concept-properties#inactive → Concept.active + status=inactive for expand
        if (Boolean.parseBoolean(value)) {
          concept.setActive(false);
          if (!concept.getAttributes().containsKey("status")) {
            concept.getAttributes().put("status", "inactive");
          }
        }
        concept.getAttributes().put("inactive", value == null ? "true" : value);
      }
      else if ("active".equals(code)) {
        // active flag already set from cacheConcept
        if (value != null) {
          concept.getAttributes().put("active", value);
        }
      }
      else if (code.equals(terminology.getAttributes().get("fhirNotSelectablePropertyCode"))
          || ("notSelectable".equals(code)
              && !terminology.getAttributes().containsKey("fhirPropUri:notSelectable"))) {
        concept.getAttributes().put(code, value);
        concept.getAttributes().put("fhirNotSelectable", value);
      }
      // redirect defined
      else if ("sufficientlyDefined".equals(code)) {
        // already handled by cacheConcept
        continue;
        // concept.setDefined(Boolean.valueOf(value));
      }
      // Hack to handle defined if not set for SNOMED
      else if ("definitionStatusId".equals(code)) {
        // Set defined status based on definitionStatusId
        // 900000000000073002 = Defined (true), 900000000000074008 = Primitive
        // (false)
        concept.setDefined("900000000000073002".equals(value));
        concept.getAttributes().put(code, value);
      }
      // anything that has a value other than "valueCode" or "valueCoding" is a property
      else if (!property.has("valueCode") && !property.has("valueCoding")) {
        concept.getAttributes().put(code, value);
      }
      else if (property.has("valueCode")) {
        final String newVal = property.path("valueCode").asString();
        final String existing = concept.getAttributes().get(code);
        if (existing == null || existing.isEmpty()) {
          concept.getAttributes().put(code, newVal);
        } else if (!existing.equals(newVal)) {
          // Preserve repeating CodeSystem.concept.property values (filter matches any)
          final String sep = "\u001f";
          if (!(sep + existing + sep).contains(sep + newVal + sep)) {
            concept.getAttributes().put(code, existing + sep + newVal);
          }
        }
      }

    }

    return concept;
  }

  /**
   * Stores FHIR concept extensions used by expand/lookup (order, status, rendering).
   *
   * @param concept the concept
   * @param conceptNode the concept JSON
   */
  private static void applyConceptExtensions(final Concept concept, final JsonNode conceptNode) {
    if (concept == null || conceptNode == null || !conceptNode.has("extension")) {
      return;
    }
    for (final JsonNode extension : conceptNode.get("extension")) {
      final String url = extension.path("url").asString(null);
      if (url == null || url.isEmpty()) {
        continue;
      }
      if (url.endsWith("/codesystem-conceptOrder") || url.endsWith("/conceptOrder")) {
        if (extension.has("valueInteger")) {
          concept.getAttributes().put("order", extension.path("valueInteger").asString());
        } else if (extension.has("valueDecimal")) {
          concept.getAttributes().put("order", extension.path("valueDecimal").asString());
        }
      } else if (url.endsWith("/structuredefinition-standards-status")) {
        final String status = extension.path("valueCode").asString(null);
        if (status != null && !status.isEmpty()) {
          concept.getAttributes().put("status", status);
          // deprecated is still an active code with a status property; retired/inactive are not
          if ("retired".equalsIgnoreCase(status) || "inactive".equalsIgnoreCase(status)) {
            concept.setActive(false);
          }
        }
      } else if (url.endsWith("/rendering-style") && extension.has("valueString")) {
        concept.getAttributes().put("fhirRenderingStyle", extension.path("valueString").asString());
      } else if (url.endsWith("/rendering-xhtml") && extension.has("valueString")) {
        concept.getAttributes().put("fhirRenderingXhtml", extension.path("valueString").asString());
      } else if (url.endsWith("/codesystem-label") && extension.has("valueString")) {
        concept.getAttributes().put("fhirLabel", extension.path("valueString").asString());
      } else if (url.endsWith("/itemWeight")) {
        if (extension.has("valueDecimal")) {
          concept.getAttributes().put("fhirItemWeight", extension.path("valueDecimal").asString());
        } else if (extension.has("valueInteger")) {
          concept.getAttributes().put("fhirItemWeight", extension.path("valueInteger").asString());
        }
      }
    }
  }

  /**
   * Compute parents children.
   *
   * @param concept the concept
   * @param cache the terminology cache
   * @throws Exception the exception
   */
  private static void computeParentsChildren(final Concept concept, final TerminologyCache cache)
    throws Exception {

    if (cache.getParents(concept.getCode()) != null) {
      final Set<String> parents = cache.getParents(concept.getCode());

      for (final String parentCode : parents) {
        final ConceptRef parent = new ConceptRef();
        parent.setCode(parentCode);
        parent.setName(cache.getConceptName(parentCode));
        parent.setPublisher(concept.getPublisher());
        parent.setTerminology(concept.getTerminology());
        parent.setVersion(concept.getVersion());
        parent.setDefined(cache.getDefined(parentCode));
        parent.setLeaf(cache.isLeaf(parentCode));
        concept.getParents().add(parent);
      }
    }
    if (cache.getChildren(concept.getCode()) != null) {

      for (final String childCode : cache.getChildren(concept.getCode())) {
        final ConceptRef child = new ConceptRef();
        child.setCode(childCode);
        child.setName(cache.getConceptName(childCode));
        child.setPublisher(concept.getPublisher());
        child.setTerminology(concept.getTerminology());
        child.setVersion(concept.getVersion());
        child.setDefined(cache.getDefined(childCode));
        child.setLeaf(cache.isLeaf(childCode));
        concept.getChildren().add(child);
      }
    }
    concept.setLeaf(cache.isLeaf(concept.getCode()));

    if (cache.getAncestors(concept.getCode()) != null) {
      for (final Map.Entry<String, Integer> ancestorCode : cache
          .getAncestorsWithDepth(concept.getCode()).entrySet()) {
        final ConceptRef ancestor = new ConceptRef();
        ancestor.setLocal(null);
        ancestor.setCode(ancestorCode.getKey());
        ancestor.setName(cache.getConceptName(ancestorCode.getKey()));
        // TBD: Do these need to be set here?
        // ancestor.setPublisher(concept.getPublisher());
        // ancestor.setTerminology(concept.getTerminology());
        // ancestor.setVersion(concept.getVersion());
        ancestor.setDefined(cache.getDefined(ancestorCode.getKey()));
        ancestor.setLeaf(cache.isLeaf(ancestorCode.getKey()));
        ancestor.setLevel(ancestorCode.getValue());
        concept.getAncestors().add(ancestor);
      }
      // Sort by level+name
      concept.setAncestors(concept.getAncestors().stream().sorted((a, b) -> {
        final int l1 = 100 + a.getLevel();
        final String k1 = l1 + a.getName();
        final int l2 = 100 + b.getLevel();
        final String k2 = l2 + b.getName();
        return k1.compareTo(k2);
      }).collect(Collectors.toList()));

    }

    final Map<String, ConceptRef> descendants = cache.getDescendantsWithDepth(concept.getCode());

    for (final Map.Entry<String, ConceptRef> entry : descendants.entrySet().stream()
        .sorted((a, b) -> {
          final ConceptRef aa = a.getValue();
          final int l1 = 100 + aa.getLevel();
          final String k1 = l1 + aa.getName();
          final ConceptRef bb = b.getValue();
          final int l2 = 100 + bb.getLevel();
          final String k2 = l2 + bb.getName();
          return k1.compareTo(k2);
        }).collect(Collectors.toList())) {
      final ConceptRef descendant = entry.getValue();
      // TBD: Do these need to be set here?
      // descendant.setPublisher(concept.getPublisher());
      // descendant.setTerminology(concept.getTerminology());
      // descendant.setVersion(concept.getVersion());
      concept.getDescendants().add(descendant);
    }
  }

  /**
   * Cache concept.
   *
   * @param conceptNode the concept node
   * @param cache the cache
   * @return the number of cached concepts
   * @throws Exception the exception
   */
  private static int cacheConcept(final JsonNode conceptNode, final TerminologyCache cache)
    throws Exception {

    // active/defined/name/par/chd

    final Concept concept = new Concept();
    concept.setCode(conceptNode.path("code").asString());
    concept.setName(conceptNode.path("display").asString());
    // FHIR default: active unless a property overrides
    concept.setActive(true);
    // Process common properties
    final JsonNode properties = conceptNode.path("property");
    for (final JsonNode property : properties) {
      final String code = property.path("code").asString();
      String value = null;

      if (property.has("valueString")) {
        value = property.path("valueString").asString();
      } else if (property.has("valueBoolean")) {
        value = property.path("valueBoolean").asString();
      }

      // redirect active
      if ("active".equals(code)) {
        concept.setActive(Boolean.valueOf(value));
      }
      // FHIR concept-properties#inactive
      else if ("inactive".equals(code) && Boolean.parseBoolean(value)) {
        concept.setActive(false);
        concept.getAttributes().put("status", "inactive");
        concept.getAttributes().put("inactive", value);
      }
      // FHIR standard status (valueCode active/inactive) drives concept active flag
      else if ("status".equals(code) && property.has("valueCode")) {
        final String statusCode = property.path("valueCode").asString();
        if (isFhirConceptStatusCode(statusCode)) {
          // deprecated stays active for ValueSet activeOnly (inactive/retired only)
          if (!"deprecated".equalsIgnoreCase(statusCode)) {
            concept.setActive("active".equalsIgnoreCase(statusCode));
          }
        }
        concept.getAttributes().put("status", statusCode);
      }
      // redirect defined
      else if ("sufficientlyDefined".equals(code)) {
        concept.setDefined(Boolean.valueOf(value));
      }
      // Need hack for defined for now
      else if ("definitionStatusId".equals(code)) {
        // Set defined status based on definitionStatusId
        // 900000000000073002 = Defined (true), 900000000000074008 = Primitive
        // (false)
        concept.setDefined("900000000000073002".equals(value));
        concept.getAttributes().put(code, value);
      }
      // Cache parent/child relationship here (code "parent"/"child" or CS property URI #parent/#child)
      else if (cache.isParentPropertyCode(code)) {
        if (property.has("valueCoding") && property.get("valueCoding").has("code")) {
          cache.addParChd(property.get("valueCoding").get("code").asString(),
              conceptNode.path("code").asString());
        } else if (property.has("valueCode")) {
          cache.addParChd(property.get("valueCode").asString(), conceptNode.path("code").asString());
        }
      } else if (cache.isChildPropertyCode(code)) {
        if (property.has("valueCoding") && property.get("valueCoding").has("code")) {
          cache.addParChd(conceptNode.path("code").asString(),
              property.get("valueCoding").get("code").asString());
        } else if (property.has("valueCode")) {
          cache.addParChd(conceptNode.path("code").asString(), property.get("valueCode").asString());
        }
      }
      // LOINC panel membership: relationship to LG code means concept is a panel member
      else if ("relationship".equals(code)) {
        if (property.has("valueCoding") && property.get("valueCoding").has("code")) {
          final String toCode = property.get("valueCoding").get("code").asString();
          if (toCode.startsWith("LG")) {
            cache.addParChd(toCode, conceptNode.path("code").asString());
          }
        }
      }
    }
    cache.addConcept(concept);
    int count = 1;
    for (final JsonNode childNode : conceptNode.path("concept")) {
      cache.addParChd(concept.getCode(), childNode.path("code").asString());
      count += cacheConcept(childNode, cache);
    }
    return count;
  }

  /**
   * Flattens a FHIR concept tree.
   *
   * @param conceptNode the root concept node
   * @return the concepts in depth-first order
   */
  private static List<JsonNode> flattenConcepts(final JsonNode conceptNode) {
    final List<JsonNode> concepts = new ArrayList<>();
    concepts.add(conceptNode);
    for (final JsonNode childNode : conceptNode.path("concept")) {
      concepts.addAll(flattenConcepts(childNode));
    }
    return concepts;
  }

  /**
   * Whether a status property value is a FHIR concept-properties#status code that drives
   * {@link Concept#setActive(Boolean)}.
   *
   * @param statusCode the status code
   * @return true for active/inactive/retired/deprecated
   */
  private static boolean isFhirConceptStatusCode(final String statusCode) {
    if (statusCode == null || statusCode.isEmpty()) {
      return false;
    }
    return "active".equalsIgnoreCase(statusCode) || "inactive".equalsIgnoreCase(statusCode)
        || "retired".equalsIgnoreCase(statusCode) || "deprecated".equalsIgnoreCase(statusCode);
  }

  /**
   * Whether to omit lowercase FHIR {@code status} on concept attributes (Regenstrief LOINC only).
   *
   * @param terminology the terminology being loaded
   * @return true when Regenstrief mode is loading a LOINC terminology
   */
  private static boolean suppressLoincStatusAttribute(final Terminology terminology) {
    if (!ServerModeUtility.isRegenstriefImportMode() || terminology == null) {
      return false;
    }
    final String uri = terminology.getUri();
    return uri != null && uri.contains(LoincConstants.LOINC_URI);
  }

  /**
   * Creates the relationships.
   *
   * @param relationshipArrayNode the relationship array node
   * @param concept the concept
   * @param terminology the terminology
   * @param terminologyCache the terminology cache
   * @return the list
   * @throws Exception the exception
   */
  private static List<ConceptRelationship> createRelationships(final JsonNode relationshipArrayNode,
    final Concept concept, final Terminology terminology, final TerminologyCache terminologyCache)
    throws Exception {

    final List<ConceptRelationship> relationships = new ArrayList<>();

    // Process relationships
    for (final JsonNode propertyNode : relationshipArrayNode) {

      // The standard FHIR "status" property has a valueCode but is not a relationship
      if (propertyNode.has("code") && propertyNode.get("code").asString().equals("status")) {
        continue;
      }
      // If the value is not "valueCode" or "valueCoding", skip - not a relationship
      if (!propertyNode.has("valueCode") && !propertyNode.has("valueCoding")) {
        continue;
      }

      final String propertyType =
          propertyNode.has("code") ? propertyNode.path("code").asString() : "";

      if (terminologyCache.isParentPropertyCode(propertyType)
          || terminologyCache.isChildPropertyCode(propertyType)) {
        final ConceptRelationship relationship =
            createRelationship(propertyNode, concept, terminology, terminologyCache);
        // Track parent-child relationship using thread-safe collections
        final JsonNode valueCoding = propertyNode.path("valueCoding");
        final JsonNode valueCode = propertyNode.path("valueCode");
        final String relatedCode;
        if (!valueCoding.isMissingNode() && valueCoding.has("code")) {
          relatedCode = valueCoding.path("code").asString();
        } else if (!valueCode.isMissingNode()) {
          relatedCode = valueCode.asString();
        } else {
          relatedCode = null;
        }
        if (relatedCode != null) {
          if (terminologyCache.isParentPropertyCode(propertyType)) {
            terminologyCache.addParChd(relatedCode, concept.getCode());
          } else {
            terminologyCache.addParChd(concept.getCode(), relatedCode);
          }
        } else {
          throw FhirUtilityR4.exception(
              "Unexpected inability to determine hierarchy code = " + propertyNode,
              IssueType.INVALID, HttpServletResponse.SC_EXPECTATION_FAILED);
        }

        relationships.add(relationship);
      }

      // Handle all other relationships
      else {
        final ConceptRelationship relationship =
            createRelationship(propertyNode, concept, terminology, terminologyCache);

        relationships.add(relationship);
      }

    }
    return relationships;
  }

  /**
   * Registers CodeSystem.property codes whose URI is the standard parent/child hierarchy URI
   * (e.g. {@code subsumedBy} with {@code concept-properties#parent}).
   *
   * @param root the CodeSystem root
   * @param cache the terminology cache
   */
  private static void registerHierarchyPropertyCodes(final JsonNode root,
    final TerminologyCache cache) {
    if (root == null || cache == null) {
      return;
    }
    for (final JsonNode property : root.path("property")) {
      final String code = property.path("code").asString(null);
      final String uri = property.path("uri").asString("");
      if (code == null || code.isEmpty()) {
        continue;
      }
      if (CodeSystemMetadataProperty.FHIR_CONCEPT_PROPERTY_URI_PARENT.equals(uri)) {
        cache.addParentPropertyCode(code);
      } else if (CodeSystemMetadataProperty.FHIR_CONCEPT_PROPERTY_URI_CHILD.equals(uri)) {
        cache.addChildPropertyCode(code);
      }
    }
  }

  /**
   * Creates the terms.
   *
   * @param terminology the terminology
   * @param concept the concept
   * @param conceptNode the concept node
   * @return the list
   */
  private static List<Term> createTerms(final Terminology terminology, final Concept concept,
    final JsonNode conceptNode) {

    final List<Term> terms = new ArrayList<>();
    final JsonNode designations = conceptNode.path("designation");

    for (final JsonNode designation : designations) {
      final Term term = createBaseTerm(terminology, concept, designation, conceptNode);
      final PreferredTermConfig ptConfig =
          PreferredTermConfig.findByAbbreviation(terminology.getAbbreviation());

      if (ptConfig != null) {
        final String language = designation.path("language").asString();
        final boolean isPriority = ptConfig.getPreferredTermCode().equals(term.getType());
        term.getLocaleMap().put(language, isPriority);

        // Use preferred term designation as concept name
        if (ptConfig.getPreferredTermCode().equals(term.getType())) {
          if (concept.getName() == null || "SNOMEDCT".equals(ptConfig.getAbbreviation())
              || "SNOMEDCT_US".equals(ptConfig.getAbbreviation())) {
            concept.setName(term.getName());
          }
        }
      }

      terms.add(term);
    }

    return terms;
  }

  /**
   * Creates the definitions.
   *
   * @param terminology the terminology
   * @param concept the concept
   * @param conceptNode the concept node
   * @return the list
   */
  private static List<Definition> createDefinitions(final Terminology terminology,
    final Concept concept, final JsonNode conceptNode) {

    final List<Definition> definitions = new ArrayList<>();
    final JsonNode definitionNode = conceptNode.path("definition");

    if (definitionNode.isMissingNode()) {
      return definitions; // Empty list if no definition
    }

    final Definition definition = new Definition();
    definition.setId(UUID.randomUUID().toString());
    definition.setActive(true);
    definition.setDefinition(definitionNode.asString());

    // Set terminology metadata
    definition.setTerminology(terminology.getAbbreviation());
    definition.setVersion(terminology.getVersion());
    definition.setPublisher(terminology.getPublisher());

    // Set default language
    definition.getLocaleMap().put("en", true);

    definitions.add(definition);
    return definitions;
  }

  /**
   * Creates the base term with common properties.
   *
   * @param terminology the terminology
   * @param concept the concept
   * @param designation the designation
   * @param conceptNode the concept node
   * @return the term
   */
  private static Term createBaseTerm(final Terminology terminology, final Concept concept,
    final JsonNode designation, final JsonNode conceptNode) {

    final Term term = new Term();
    term.setId(UUID.randomUUID().toString());
    term.setActive(true);
    term.setName(designation.path("value").asString());
    term.setNormName(StringUtility.normalize(term.getName()));
    term.setStemName(StringUtility.normalizeWithStemming(term.getName()));

    // Safely set term type with null checks
    if (designation.has("use") && designation.path("use").has("code")) {
      term.setType(designation.path("use").path("code").asString());

      // Store designation.use.system and display in term attributes for FHIR output
      final JsonNode useNode = designation.path("use");
      if (useNode.has("system")) {
        term.getAttributes().put("designationUseSystem", useNode.path("system").asString());
      }
      if (useNode.has("display")) {
        term.getAttributes().put("designationUseDisplay", useNode.path("display").asString());
      }
    } else {
      // Default to PT (Preferred Term) if no type is specified
      term.setType("PT");
      LOGGER.warn("Missing term type for designation, defaulting to PT for concept: {}",
          concept.getCode());
    }

    term.setTerminology(terminology.getAbbreviation());
    term.setVersion(terminology.getVersion());
    term.setPublisher(terminology.getPublisher());
    term.setCode(concept.getCode());
    term.setConceptId(concept.getCode());

    final String language = designation.path("language").asString();
    term.getLocaleMap().put(language, false);

    final JsonNode designationExtensions = designation.path("extension");
    if (designationExtensions.isArray()) {
      for (final JsonNode dext : designationExtensions) {
        final String durl = dext.path("url").asString("");
        if (durl.endsWith("/coding-sctdescid") && dext.has("valueId")) {
          term.getAttributes().put("sctdescid", dext.path("valueId").asString());
        } else if (durl.endsWith("/structuredefinition-standards-status")
            && dext.has("valueCode")) {
          term.getAttributes().put("standardsStatus", dext.path("valueCode").asString());
        }
      }
    }

    // Set component ID if available
    final String componentId = designation.path("id").asString(null);
    if (componentId != null) {
      term.setComponentId(componentId);
    }

    // Set term attributes from concept properties
    // Extract caseSignificanceId and moduleId from concept properties
    final JsonNode properties = conceptNode.path("property");
    for (final JsonNode property : properties) {
      final String code = property.path("code").asString();
      if ("caseSignificanceId".equals(code) && property.has("valueString")) {
        term.getAttributes().put("caseSignificanceId", property.path("valueString").asString());
      } else if ("moduleId".equals(code) && property.has("valueString")) {
        term.getAttributes().put("moduleId", property.path("valueString").asString());
      }
    }

    // Set default values if not found in concept properties
    if (!term.getAttributes().containsKey("caseSignificanceId")) {
      term.getAttributes().put("caseSignificanceId", "900000000000448009");
    }
    if (!term.getAttributes().containsKey("moduleId")) {
      term.getAttributes().put("moduleId", "900000000000207008");
    }

    return term;
  }

  /**
   * Creates a relationship (either ISA or other).
   *
   * @param relationshipNode the relationship node
   * @param fromConcept the from concept
   * @param terminology the terminology
   * @param terminologyCache the terminology cache
   * @return the concept relationship
   * @throws Exception the exception
   */
  private static ConceptRelationship createRelationship(final JsonNode relationshipNode,
    final Concept fromConcept, final Terminology terminology,
    final TerminologyCache terminologyCache) throws Exception {

    final ConceptRelationship relationship = new ConceptRelationship();
    relationship.setId(UUID.randomUUID().toString());
    relationship.setActive(true);
    relationship.setTerminology(terminology.getAbbreviation());
    relationship.setVersion(terminology.getVersion());
    relationship.setPublisher(terminology.getPublisher());

    // Get type
    final String relationshipType = relationshipNode.get("code").asString();

    relationship.setType("relationship");
    relationship.setAdditionalType(relationshipType);
    relationship.setHierarchical(false);

    if ("parent".equals(relationshipType)) {
      relationship.setType("isa");
      relationship.setHierarchical(true);
      // TODO: magic value
      if (relationship.getTerminology().startsWith("SNOMEDCT")) {
        relationship.setAdditionalType("116680003");
      }
    }

    // Process extensions to get additionalType, group, and historical flag
    boolean isHistorical = false;
    final JsonNode extensions = relationshipNode.path("extension");
    if (!extensions.isMissingNode()) {
      for (final JsonNode extension : extensions) {
        final String url = extension.path("url").asString();
        if (url.endsWith("/additionalType")) {
          // Support "valueCode"
          if (extension.has("valueCode")) {
            relationship.setAdditionalType(extension.get("valueCode").asString());
          }
          // Support "valueCoding"
          else if (extension.has("valueCoding")) {
            final JsonNode valueCoding = extension.path("valueCoding");
            if (!valueCoding.isMissingNode() && valueCoding.has("code")) {
              relationship.setAdditionalType(valueCoding.path("code").asString());
            } else if (!valueCoding.isMissingNode() && valueCoding.has("display")) {
              relationship.setAdditionalType(valueCoding.path("display").asString());
            }
          }
          // otherwise fail
          else {
            throw new Exception("Unexpected missing valueCode/valueCoding for additional type");
          }
        } else if (url.endsWith("/group")) {
          relationship.setGroup(extension.path("valueString").asString());
        } else if (url.endsWith("/historical")) {
          // Check for historical relationship extension
          final JsonNode valueBoolean = extension.path("valueBoolean");
          if (!valueBoolean.isMissingNode() && valueBoolean.asBoolean()) {
            isHistorical = true;
          }
        } else if (url.contains("/relationship/attribute/")) {
          final String attrName = url.substring(url.lastIndexOf('/') + 1);
          if (extension.has("valueString")) {
            final String attrValue = extension.path("valueString").asString();
            if ("SEQUENCE".equals(attrName)) {
              relationship.getAttributes().put(LoincConstants.ATTR_SEQUENCE, attrValue);
            } else if ("ID".equals(attrName)) {
              relationship.getAttributes().put(LoincConstants.ATTR_REL_ID, attrValue);
            } else if ("ParentID".equals(attrName) || "ParentId".equals(attrName)
                || "ParentFormLinkId".equals(attrName)) {
              relationship.getAttributes().put(LoincConstants.ATTR_PARENT_FORM_LINK_ID, attrValue);
            } else if ("Cardinality".equals(attrName) || "CARDINALITY".equals(attrName)
                || "QuestionCardinality".equals(attrName)) {
              relationship.getAttributes().put(LoincConstants.ATTR_CARDINALITY, attrValue);
              if ("QuestionCardinality".equals(attrName)) {
                relationship.getAttributes().put(LoincConstants.ATTR_QUESTION_CARDINALITY, attrValue);
              }
            } else if ("ObservationRequiredInPanel".equals(attrName)) {
              relationship.getAttributes().put(LoincConstants.ATTR_OBSERVATION_REQUIRED_IN_PANEL,
                  attrValue);
            } else if ("AnswerListIdOverride".equals(attrName)) {
              relationship.getAttributes().put(LoincConstants.ATTR_ANSWER_LIST_ID_OVERRIDE,
                  attrValue);
            } else {
              relationship.getAttributes().put(attrName, attrValue);
            }
          }
        }
      }
    }

    final ConceptRef fromRef = terminologyCache.newConceptRef(fromConcept.getCode(),
        terminology.getPublisher(), terminology.getAbbreviation(), terminology.getVersion());
    relationship.setFrom(fromRef);

    // Set target concept reference from valueCoding (R4) or valueCode (R5)
    String relatedCode = null;
    final JsonNode valueCoding = relationshipNode.path("valueCoding");
    final JsonNode valueCode = relationshipNode.path("valueCode");
    if (!valueCoding.isMissingNode() && valueCoding.has("code")) {
      relatedCode = valueCoding.path("code").asString();
    } else if (!valueCode.isMissingNode()) {
      relatedCode = valueCode.asString();
    }
    if (relatedCode != null) {
      final ConceptRef toRef = terminologyCache.newConceptRef(relatedCode,
          terminology.getPublisher(), terminology.getAbbreviation(), terminology.getVersion());
      relationship.setTo(toRef);
    } else {
      throw FhirUtilityR4.exception(
          "Unexpected 'relationship' property without valueCoding or valueCode = "
              + fromConcept.getCode() + ", " + relationshipNode,
          IssueType.INVALID, HttpServletResponse.SC_EXPECTATION_FAILED);
    }

    // Set additional attributes
    relationship.setHistorical(isHistorical);
    relationship.setAsserted(true);
    // Set defining to null and comment out current logic per requirements
    relationship.setDefining(null);

    // Call addHistoricalRel if this is a historical relationship
    if (isHistorical && relationship.getTo() != null) {
      try {
        terminologyCache.addHistoricalRel(fromConcept.getCode(), relationship.getTo().getCode(),
            relationship.getType());
      } catch (final Exception e) {
        LOGGER.warn("Failed to add historical relationship: {}", e.getMessage());
      }
    }

    return relationship;
  }

  /**
   * Compute concept tree positions.
   *
   * @param service the service
   * @param terminology the terminology
   * @param listener the listener
   * @throws Exception the exception
   */
  private static void computeConceptTreePositions(final EntityRepositoryService service,
    final Terminology terminology, final ProgressListener listener) throws Exception {

    LOGGER.info(
        "  Computing concept tree positions for terminology: {}, publisher: {}, version: {}",
        terminology.getAbbreviation(), terminology.getPublisher(), terminology.getVersion());

    final TreePositionAlgorithm treepos = new TreePositionAlgorithm(service);
    treepos.addProgressListener(listener);
    treepos.setTerminology(terminology.getAbbreviation());
    treepos.setPublisher(terminology.getPublisher());
    treepos.setVersion(terminology.getVersion());
    treepos.checkPreconditions();
    treepos.compute();

  }

  /**
   * Gets the root without concepts.
   *
   * @param file the file
   * @return the root without concepts
   * @throws Exception the exception
   */
  @SuppressWarnings("resource")
  private static JsonNode getRootWithoutConcepts(final File file) throws Exception {

    // Use try-with-resources to ensure the parser is closed
    try (JsonParser parser = ThreadLocalMapper.get().createParser(file)) {

      // The first token should be the start of the root object: {
      if (parser.nextToken() != JsonToken.START_OBJECT) {
        throw new IOException("Expected start of object at the root of the file.");
      }

      // Create a node to build the new JSON tree, skipping the concepts array
      final JsonNode newRoot = ThreadLocalMapper.get().createObjectNode();

      while (parser.nextToken() != JsonToken.END_OBJECT) {
        final String fieldName = parser.currentName();

        // Advance the parser past the field name
        parser.nextToken();

        if ("concept".equals(fieldName)) {
          // We found the large array. The next token should be START_ARRAY.
          // The skipChildren() method is the key to low memory usage.
          if (parser.currentToken() == JsonToken.START_ARRAY) {
            parser.skipChildren();
          }
          // Do nothing with the skipped data; it's just gone.
        } else {
          // For all other fields, read the entire value as a JsonNode
          // and add it to our new root object.
          final JsonNode node = parser.readValueAsTree();
          ((ObjectNode) newRoot).set(fieldName, node);
        }
      }

      return newRoot;
    }
  }
}
