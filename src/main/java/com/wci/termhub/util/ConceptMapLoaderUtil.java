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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.wci.termhub.algo.MarkLatestRunner;
import com.wci.termhub.algo.ProgressEvent;
import com.wci.termhub.algo.ProgressListener;
import com.wci.termhub.fhir.rest.r4.FhirUtilityR4;
import com.wci.termhub.fhir.rest.r5.FhirUtilityR5;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ConceptRef;
import com.wci.termhub.model.Mapping;
import com.wci.termhub.model.Mapset;
import com.wci.termhub.model.MapsetRef;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.model.TerminologyRef;
import com.wci.termhub.service.EntityRepositoryService;

import jakarta.servlet.http.HttpServletResponse;

/**
 * Utility class for loading ConceptMap format JSON files.
 */
public final class ConceptMapLoaderUtil {

  /** The logger. */
  private static final Logger LOGGER = LoggerFactory.getLogger(ConceptMapLoaderUtil.class);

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
   * Instantiates a new concept map loader.
   */
  private ConceptMapLoaderUtil() {
    // n/a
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
   * Load concept map.
   *
   * @param <T> the generic type
   * @param service the service
   * @param file the file
   * @param type the type
   * @param listener the listener
   * @return the t
   * @throws Exception the exception
   */
  public static <T> T loadConceptMap(final EntityRepositoryService service, final File file,
    final Class<T> type, final ProgressListener listener) throws Exception {
    return loadConceptMap(service, file, type, listener, null, null);
  }

  /**
   * Load concept map.
   *
   * @param <T> the generic type
   * @param service the service
   * @param file the file
   * @param type the type
   * @param listener the listener
   * @param isSyndicated the is syndicated
   * @param markLatestRunner optional runner for mark-latest (null to skip)
   * @return the t
   * @throws Exception the exception
   */
  public static <T> T loadConceptMap(final EntityRepositoryService service, final File file,
    final Class<T> type, final ProgressListener listener, final Boolean isSyndicated,
    final MarkLatestRunner markLatestRunner) throws Exception {
    return indexConceptMap(service, file, type, listener, isSyndicated, markLatestRunner);
  }

  /**
   * Index concept map.
   *
   * @param <T> the generic type
   * @param service the service
   * @param file the file
   * @param type the type
   * @param listener the listener
   * @param isSyndicated the is syndicated
   * @param markLatestRunner the mark latest runner
   * @return the t
   * @throws Exception the exception
   */
  @SuppressWarnings("unchecked")
  private static <T> T indexConceptMap(final EntityRepositoryService service, final File file,
    final Class<T> type, final ProgressListener listener, final Boolean isSyndicated,
    final MarkLatestRunner markLatestRunner) throws Exception {

    SystemReportUtility.logMemory();

    final long startTime = System.currentTimeMillis();

    try {
      // Set listener to 0%
      listener.updateProgress(new ProgressEvent(0));

      // Use JSON as a way to handle both R4 and R5
      final JsonNode conceptMap = getRootWithoutGroups(file);
      final List<Mapping> mappingBatch = new ArrayList<>(DEFAULT_BATCH_SIZE);

      LOGGER.info("Indexing ConceptMap {} = {}", conceptMap.path("title"), conceptMap.path("url"));

      // Basic checks
      // Validate required fields
      if (conceptMap.get("url").isMissingNode()) {
        throw FhirUtilityR4.exception("ConceptMap.url is required", IssueType.INVALID,
            HttpServletResponse.SC_BAD_REQUEST);
      }

      // check for existing (require key fields)
      final String resourceUrl = conceptMap.path("url").asString();
      String abbreviation =
          StringUtility.computeAbbreviation(conceptMap.path("title").asString(), resourceUrl);

      final String publisher = conceptMap.path("publisher").asString();
      final String version = conceptMap.path("version").asString();
      if (abbreviation == null || abbreviation.isEmpty() || publisher == null || publisher.isEmpty()
          || version == null || version.isEmpty()) {
        final List<String> missing = new ArrayList<>();
        if (abbreviation == null || abbreviation.isEmpty()) {
          missing.add("title");
        }
        if (publisher == null || publisher.isEmpty()) {
          missing.add("publisher");
        }
        if (version == null || version.isEmpty()) {
          missing.add("version");
        }
        throw FhirUtilityR4.exception(
            "ConceptMap requires title (or url), publisher, and version for import. Missing: "
                + String.join(", ", missing) + ". url: " + resourceUrl,
            IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
      }
      // Same url+version is a duplicate regardless of how the abbreviation resolves
      if (findMapsetByUri(service, resourceUrl, version) != null) {
        throw FhirUtilityR4.exception(
            "Can not create multiple ConceptMap resources with the same url and version. url: "
                + resourceUrl + ", version: " + version,
            IssueType.INVALID, HttpServletResponse.SC_CONFLICT);
      }
      Mapset mapset = findMapset(service, abbreviation, publisher, version);
      if (mapset != null) {
        abbreviation = StringUtility.resolveAbbreviationClash(abbreviation,
            a -> findMapset(service, a, publisher, version) != null);
        mapset = null;
      }
      if (mapset != null) {
        throw FhirUtilityR4.exception(
            "Can not create multiple ConceptMap resources the same title, publisher,"
                + " and version. title: " + abbreviation + ", publisher: " + publisher
                + ", version: " + version + ", duplicate = " + mapset.getId(),
            IssueType.INVALID, HttpServletResponse.SC_CONFLICT);
      }
      mapset = createMapset(service, conceptMap, abbreviation);

      // Get "source" - either "sourceUri", or "sourceScopeUri", or group.source
      final String sourceRaw;
      if (conceptMap.has("sourceUri")) {
        sourceRaw = conceptMap.get("sourceUri").asString();
      } else if (conceptMap.has("sourceScopeUri")) {
        sourceRaw = conceptMap.get("sourceScopeUri").asString().replaceFirst("\\?fhir_vs$", "")
            .replaceFirst("/vs$", "");
      } else if (conceptMap.has("group") && !conceptMap.get("group").isEmpty()
          && conceptMap.get("group").get(0).has("source")) {
        sourceRaw = conceptMap.get("group").get(0).get("source").asString();
      } else {
        throw FhirUtilityR4.exception("ConceptMap.source is required", IssueType.INVALID,
            HttpServletResponse.SC_BAD_REQUEST);
      }
      final String source = splitCanonical(sourceRaw)[0];
      mapset.getAttributes().put("fhirSourceUri", source);
      if (conceptMap.has("group") && !conceptMap.get("group").isEmpty()
          && conceptMap.get("group").get(0).has("source")) {
        mapset.getAttributes().put("fhirSourceSystem",
            splitCanonical(conceptMap.get("group").get(0).get("source").asString())[0]);
      }

      // Get "target" - either "targetUri", or "targetScopeUri", or group.target
      final String targetRaw;
      if (conceptMap.has("targetUri")) {
        targetRaw = conceptMap.get("targetUri").asString();
      } else if (conceptMap.has("targetScopeUri")) {
        targetRaw = conceptMap.get("targetScopeUri").asString().replaceFirst("\\?fhir_vs$", "")
            .replaceFirst("/vs$", "");
      } else if (conceptMap.has("group") && !conceptMap.get("group").isEmpty()
          && conceptMap.get("group").get(0).has("target")) {
        targetRaw = conceptMap.get("group").get(0).get("target").asString();
      } else {
        throw FhirUtilityR4.exception("ConceptMap.target is required", IssueType.INVALID,
            HttpServletResponse.SC_BAD_REQUEST);
      }
      final String target = splitCanonical(targetRaw)[0];
      mapset.getAttributes().put("fhirTargetUri", target);
      if (conceptMap.has("group") && !conceptMap.get("group").isEmpty()
          && conceptMap.get("group").get(0).has("target")) {
        mapset.getAttributes().put("fhirTargetSystem",
            splitCanonical(conceptMap.get("group").get(0).get("target").asString())[0]);
      }

      if (LOGGER.isDebugEnabled()) {
        LOGGER.debug("Create ConceptMap with source: {} and target:{}", source, target);
      }

      int mappingCount = 0;
      int duplicateMappingCount = 0;
      final Set<String> seenFromToKeys = new HashSet<>();

      int totalCt = conceptMap.get("groupCt").asInt();

      try (final JsonParser parser = ThreadLocalMapper.get().createParser(file)) {

        // You can iterate through the tokens one by one
        while (parser.nextToken() != null) {

          // Get the current token
          final JsonToken token = parser.currentToken();

          // Example: Find the start of a nested JSON array
          if (token == JsonToken.START_ARRAY && "group".equals(parser.currentName())) {

            // Process each object within the array without loading the whole
            // array into memory
            while (parser.nextToken() != JsonToken.END_ARRAY) {

              // Use ObjectMapper to read the sub-object as a JsonNode
              final JsonNode groupNode = parser.readValueAsTree();

              for (final JsonNode elementNode : groupNode.path("element")) {
                final String sourceCode = elementNode.path("code").asString();
                final String sourceName = elementNode.path("display").asString();
                String sourceComment = null;
                if (elementNode.has("extension")) {
                  for (final JsonNode extension : elementNode.get("extension")) {
                    final String url = extension.path("url").asString();
                    if (url != null && url.contains("ConceptMap.group.element.comment")
                        && extension.has("valueString")) {
                      sourceComment = extension.path("valueString").asString();
                    }
                  }
                }

                // Set source concept
                final Concept existingFromConcept =
                    TerminologyUtility.getConcept(service, mapset.getFromTerminology(),
                        mapset.getFromPublisher(), mapset.getFromVersion(), sourceCode);
                ConceptRef fromConcept = null;
                if (existingFromConcept == null) {
                  fromConcept = new ConceptRef();
                  fromConcept.setCode(sourceCode);
                  fromConcept.setName(sourceName);
                  fromConcept.setTerminology(mapset.getFromTerminology());
                  fromConcept.setPublisher(mapset.getFromPublisher());
                  fromConcept.setVersion(mapset.getFromVersion());
                } else {
                  fromConcept = new ConceptRef(existingFromConcept);
                }

                // noMap with targets is TermHub export data; keep the targets
                if (elementNode.path("noMap").asBoolean(false)
                    && elementNode.path("target").isEmpty()) {
                  final Mapping noMap = new Mapping();
                  noMap.setId(UUID.randomUUID().toString());
                  noMap.setActive(true);
                  noMap.setMapset(new MapsetRef(mapset.getCode(), mapset.getAbbreviation(),
                      mapset.getPublisher(), mapset.getVersion()));
                  noMap.setFrom(fromConcept);
                  noMap.setTo(new ConceptRef());
                  noMap.setType("nomap");
                  if (sourceComment != null) {
                    noMap.getAttributes().put("sourceComment", sourceComment);
                  }
                  mappingBatch.add(noMap);
                  mappingCount++;
                  continue;
                }

                for (final JsonNode targetNode : elementNode.path("target")) {

                  final String targetCode =
                      targetNode.has("code") ? targetNode.get("code").asString() : null;
                  final boolean noTarget =
                      targetCode == null || "NOCODE".equals(targetCode);
                  final String targetName = noTarget ? "No target"
                      : (targetNode.has("display") ? targetNode.get("display").asString()
                          : "Unable to determine name");

                  // Create mapping
                  final Mapping mapping = new Mapping();
                  mapping.setId(UUID.randomUUID().toString());
                  mapping.setActive(true);
                  mapping.setMapset(new MapsetRef(mapset.getCode(), mapset.getAbbreviation(),
                      mapset.getPublisher(), mapset.getVersion()));

                  mapping.setFrom(fromConcept);

                  // Set target concept
                  final Concept existingToConcept = noTarget ? null
                      : TerminologyUtility.getConcept(service, mapset.getToTerminology(),
                          mapset.getToPublisher(), mapset.getToVersion(), targetCode);

                  ConceptRef toConcept = null;
                  if (existingToConcept == null) {
                    toConcept = new ConceptRef();
                    toConcept.setCode(targetCode);
                    toConcept.setName(targetName);
                    toConcept.setTerminology(mapset.getToTerminology());
                    toConcept.setPublisher(mapset.getToPublisher());
                    toConcept.setVersion(mapset.getToVersion());
                  } else {
                    toConcept = new ConceptRef(existingToConcept);
                  }
                  mapping.setTo(toConcept);

                  if (targetNode.has("equivalence")) {
                    mapping.setType(targetNode.path("equivalence").asString());
                  } else {
                    mapping.setType(targetNode.path("relationship").asString());
                  }
                  if (sourceComment != null) {
                    mapping.getAttributes().put("sourceComment", sourceComment);
                  }
                  if (targetNode.has("comment")) {
                    mapping.getAttributes().put("targetComment",
                        targetNode.path("comment").asString());
                  }

                  // Set mapping fields from extensions
                  if (targetNode.has("extension")) {
                    for (final JsonNode extension : targetNode.get("extension")) {

                      final String url = extension.path("url").asString();
                      final String valueString = extension.path("valueString").asString();
                      if (!isNotBlank(valueString)) {
                        continue;
                      }

                      if (url.endsWith("concept-map-group")) {
                        mapping.setGroup(valueString);
                      } else if (url.endsWith("concept-map-rule")) {
                        mapping.setRule(valueString);
                      } else if (url.endsWith("concept-map-priority")) {
                        mapping.setPriority(valueString);
                      } else if (url.endsWith("concept-map-advice")) {
                        mapping.getAdvice().add(valueString);
                      }
                    }
                  }

                  final String fromToKey = fromToKey(sourceCode, targetCode);
                  if (!seenFromToKeys.add(fromToKey)) {
                    duplicateMappingCount++;
                    LOGGER.warn(
                        "Duplicate ConceptMap mapping entry: mapset={}, url={}, from={}, to={}",
                        abbreviation, resourceUrl, sourceCode, targetCode);
                  }

                  // Add concept to batch
                  mappingBatch.add(mapping);
                  mappingCount++;
                  if (mappingBatch.size() == DEFAULT_BATCH_SIZE) {
                    service.addBulk(Mapping.class, new ArrayList<>(mappingBatch));
                    mappingBatch.clear();
                    LOGGER.info("  mapping count: {}", mappingCount);
                    // SystemReportUtility.logMemory();

                    // Progress update
                    listener
                        .updateProgress(new ProgressEvent((int) (mappingCount * 1.0 / totalCt)));
                  }

                }
              }

            } // end while

          }
        }
      }

      if (!mappingBatch.isEmpty()) {
        service.addBulk(Mapping.class, new ArrayList<>(mappingBatch));
        LOGGER.info("  mapping count: {}", mappingCount);
      }

      LOGGER.info("  final counts - mapsets: {}, mappings: {}", 1, mappingCount);
      if (duplicateMappingCount > 0) {
        LOGGER.warn(
            "ConceptMap {} (url={}): {} duplicate from-to mapping entries of {} total ({} unique from-to pairs)",
            abbreviation, resourceUrl, duplicateMappingCount, mappingCount, seenFromToKeys.size());
      }
      LOGGER.info("  duration: {} ms", (System.currentTimeMillis() - startTime));

      // Get the mapset again because the tree position computer would've
      // changed it
      mapset = service.get(mapset.getId(), Mapset.class, false);
      // Set loaded to true and save it again
      mapset.getAttributes().put("loaded", "true");
      if (isSyndicated != null && isSyndicated) {
        mapset.getAttributes().put("syndicated", "true");
      }
      // Re-apply group-level FHIR attrs (incl. unmapped) lost across re-fetch
      if (conceptMap.has("group") && conceptMap.get("group").isArray()
          && !conceptMap.get("group").isEmpty()) {
        final JsonNode group0 = conceptMap.get("group").get(0);
        if (group0.has("source")) {
          mapset.getAttributes().put("fhirSourceSystem",
              splitCanonical(group0.get("source").asString())[0]);
        }
        if (group0.has("target")) {
          mapset.getAttributes().put("fhirTargetSystem",
              splitCanonical(group0.get("target").asString())[0]);
        }
        storeUnmappedAttributes(mapset, group0);
      }
      if (conceptMap.has("sourceUri")) {
        mapset.getAttributes().put("fhirSourceUri", conceptMap.get("sourceUri").asString());
      } else if (conceptMap.has("sourceScopeUri")) {
        mapset.getAttributes().put("fhirSourceUri", conceptMap.get("sourceScopeUri").asString()
            .replaceFirst("\\?fhir_vs$", "").replaceFirst("/vs$", ""));
      }
      if (conceptMap.has("targetUri")) {
        mapset.getAttributes().put("fhirTargetUri", conceptMap.get("targetUri").asString());
      } else if (conceptMap.has("targetScopeUri")) {
        mapset.getAttributes().put("fhirTargetUri", conceptMap.get("targetScopeUri").asString()
            .replaceFirst("\\?fhir_vs$", "").replaceFirst("/vs$", ""));
      }
      service.update(Mapset.class, mapset.getId(), mapset);

      // Mark latest terminology/mapset/subset version for this
      // abbreviation/publisher
      if (markLatestRunner != null) {
        markLatestRunner.run(mapset.getAbbreviation(), mapset.getPublisher());
      }

      // Set listener to 100%
      listener.updateProgress(new ProgressEvent(100));

      FhirUtility.clearCaches();

      // R4
      final Terminology contactTerminology =
          FhirUtility.resolveRegenstriefConceptMapContactTerminology(service, mapset);
      if (type == org.hl7.fhir.r4.model.ConceptMap.class) {
        return (T) FhirUtilityR4.toR4(mapset, contactTerminology);
      }
      // else R5
      return (T) FhirUtilityR5.toR5(mapset, contactTerminology);

    } catch (final Exception e) {
      LOGGER.error("Error indexing concept map", e);
      throw e;
    }
  }

  /**
   * Gets the terminology.
   *
   * @param service the service
   * @param abbreviation the abbreviation
   * @param publisher the publisher
   * @param version the version
   * @return the terminology
   * @throws Exception the exception
   */
  private static Mapset findMapset(final EntityRepositoryService service, final String abbreviation,
    final String publisher, final String version) throws Exception {

    final SearchParameters searchParams = new SearchParameters();
    if (abbreviation == null || abbreviation.isEmpty() || publisher == null || publisher.isEmpty()
        || version == null || version.isEmpty()) {
      throw FhirUtilityR4.exception(
          "ConceptMap requires title, publisher, and version for import (missing one or more)",
          IssueType.INVALID, HttpServletResponse.SC_BAD_REQUEST);
    }
    searchParams
        .setQuery(TerminologyUtility.getTerminologyAbbrQuery(abbreviation, publisher, version));
    final ResultList<Mapset> mapset = service.find(searchParams, Mapset.class);

    return (mapset.getItems().isEmpty()) ? null : mapset.getItems().get(0);
  }

  /**
   * Find mapset by canonical ConceptMap URL and version.
   *
   * @param service the service
   * @param uri the ConceptMap.url
   * @param version the version
   * @return matching mapset or null
   * @throws Exception the exception
   */
  private static Mapset findMapsetByUri(final EntityRepositoryService service, final String uri,
    final String version) throws Exception {
    final SearchParameters searchParams = new SearchParameters();
    searchParams.setQuery(StringUtility.composeQuery("AND", "uri:" + StringUtility.escapeQuery(uri),
        "version:" + StringUtility.escapeQuery(version)));
    final ResultList<Mapset> mapset = service.find(searchParams, Mapset.class);
    return (mapset.getItems().isEmpty()) ? null : mapset.getItems().get(0);
  }

  /**
   * Creates the mapset.
   *
   * @param service the service
   * @param root the root
   * @param abbreviation the abbreviation
   * @return the mapset
   * @throws Exception the exception
   */
  private static Mapset createMapset(final EntityRepositoryService service, final JsonNode root,
    final String abbreviation) throws Exception {

    // Validate that this is a CodeSystem resource
    if (!root.has("resourceType") || !"ConceptMap".equals(root.get("resourceType").asString())) {
      throw FhirUtilityR4.exception("Invalid resource type - expected ConceptMap",
          IssueType.INVALID, HttpServletResponse.SC_EXPECTATION_FAILED);
    }

    final Mapset mapset = new Mapset();
    mapset.getAttributes().put("loaded", "false");
    // Convert to internal model
    // The HAPI Plan server @Create method blanks the identifier on sending a
    // code system in. Always create a new identifier.
    mapset.setId(UUID.randomUUID().toString());
    final String originalId = root.path("id").asString();
    if (isNotBlank(originalId)) {
      mapset.getAttributes().put("originalId", originalId);
      idMap.put(originalId, mapset.getId());
    }
    mapset.setActive(true);
    mapset.setName(root.path("name").asString());
    mapset.setActive(root.path("active").asBoolean(true));
    mapset.setAbbreviation(abbreviation);
    final String originalTitle = root.path("title").asString(null);
    if (!StringUtility.isEmpty(originalTitle)) {
      mapset.getAttributes().put("fhirTitle", originalTitle);
    }
    mapset.setDescription(root.path("description").asString());
    mapset.setPublisher(root.path("publisher").asString());
    final String version = root.path("version").asString();
    mapset.setVersion(version);
    // Use date if available, otherwise fall back to meta.lastUpdated
    String dateStr = root.path("date").asString();
    if (dateStr == null || dateStr.isEmpty() || dateStr.length() < 10) {
      dateStr = root.path("meta").path("lastUpdated").asString();
    }
    if (dateStr != null && !dateStr.isEmpty() && dateStr.length() >= 10) {
      mapset.setReleaseDate(dateStr.substring(0, 10));
    }

    // Extract abbreviations from title field
    final String[] titleParts = abbreviation.split("-");
    final String fromAbbreviation = titleParts.length > 0 ? titleParts[0] : null;
    final String toAbbreviation = titleParts.length > 1 ? titleParts[1] : null;

    String fromTerminology = null;
    if (root.has("sourceScopeUri")) {
      fromTerminology = root.path("sourceScopeUri").asString().replaceFirst("\\?fhir_vs$", "")
          .replaceFirst("/vs$", "");
    } else if (root.has("sourceUri")) {
      fromTerminology = root.path("sourceUri").asString();
    } else if (root.has("group") && root.get("group").isArray() && !root.get("group").isEmpty()) {
      fromTerminology = root.path("group").get(0).path("source").asString();
    }

    if (fromTerminology == null) {
      throw FhirUtilityR4.exception("Unable to determine information about the map source",
          IssueType.INVALID, HttpServletResponse.SC_EXPECTATION_FAILED);
    }

    String fromVersionHint = null;
    if (root.has("group") && root.get("group").isArray() && !root.get("group").isEmpty()) {
      final JsonNode group0 = root.path("group").get(0);
      final String sourceVersion = group0.path("sourceVersion").asString(null);
      if (!StringUtility.isEmpty(sourceVersion)) {
        fromVersionHint = sourceVersion;
      } else {
        final String[] sourceParts = splitCanonical(group0.path("source").asString(null));
        fromVersionHint = sourceParts[1];
      }
    }
    final String[] fromCanonical = splitCanonical(fromTerminology);
    fromTerminology = fromCanonical[0];
    if (fromVersionHint == null) {
      fromVersionHint = fromCanonical[1];
    }

    final TerminologyRef fromRef = new TerminologyRef();
    fromRef.setUri(fromTerminology);
    fromRef.setPublisher(root.path("publisher").asString());
    fromRef.setVersion(normalizeVersionHint(fromVersionHint, version));
    fromRef.setAbbreviation(fromAbbreviation);

    LOGGER.info(
        "ConceptMap from resolve: uri={} versionHint={} titleAbbreviation={} before lookup",
        fromTerminology, fromVersionHint, fromAbbreviation);
    final Terminology fromMatch = TerminologyUtility.findByUriAndVersion(service, fromTerminology,
        fromVersionHint, fromAbbreviation);
    if (fromMatch != null) {
      fromRef.setAbbreviation(fromMatch.getAbbreviation());
      fromRef.setVersion(fromMatch.getVersion());
      if (!StringUtility.isEmpty(fromMatch.getPublisher())) {
        fromRef.setPublisher(fromMatch.getPublisher());
      }
      LOGGER.info("ConceptMap from resolve: matched abbreviation={} version={}",
          fromMatch.getAbbreviation(), fromMatch.getVersion());
    } else {
      LOGGER.info("ConceptMap from resolve: no match, keeping titleAbbreviation={} version={}",
          fromRef.getAbbreviation(), fromRef.getVersion());
    }

    String toTerminology = null;
    if (root.has("group") && root.get("group").isArray() && !root.get("group").isEmpty()) {
      toTerminology = root.path("group").get(0).path("target").asString();
    } else if (root.has("targetScopeUri")) {
      toTerminology = root.path("targetScopeUri").asString().replaceFirst("\\?fhir_vs$", "")
          .replaceFirst("/vs$", "");
    } else if (root.has("targetUri")) {
      toTerminology = root.path("targetUri").asString();
    }

    if (toTerminology == null) {
      throw FhirUtilityR4.exception("Unable to determine information about the map target",
          IssueType.INVALID, HttpServletResponse.SC_EXPECTATION_FAILED);
    }

    String toVersionHint = null;
    if (root.has("group") && root.get("group").isArray() && !root.get("group").isEmpty()) {
      final JsonNode group0 = root.path("group").get(0);
      final String targetVersion = group0.path("targetVersion").asString(null);
      if (!StringUtility.isEmpty(targetVersion)) {
        toVersionHint = targetVersion;
      } else {
        final String[] targetParts = splitCanonical(group0.path("target").asString(null));
        toVersionHint = targetParts[1];
      }
    }
    final String[] toCanonical = splitCanonical(toTerminology);
    toTerminology = toCanonical[0];
    if (toVersionHint == null) {
      toVersionHint = toCanonical[1];
    }

    final TerminologyRef toRef = new TerminologyRef();
    toRef.setUri(toTerminology);
    toRef.setPublisher(root.path("publisher").asString());
    toRef.setVersion(normalizeVersionHint(toVersionHint, version));
    toRef.setAbbreviation(toAbbreviation);

    final Terminology toMatch = TerminologyUtility.findByUriAndVersion(service, toTerminology,
        toVersionHint, toAbbreviation);
    if (toMatch != null) {
      toRef.setAbbreviation(toMatch.getAbbreviation());
      toRef.setVersion(toMatch.getVersion());
      if (!StringUtility.isEmpty(toMatch.getPublisher())) {
        toRef.setPublisher(toMatch.getPublisher());
      }
    }

    mapset.setFromTerminology(fromRef.getAbbreviation());
    mapset.setFromPublisher(fromRef.getPublisher());
    mapset.setFromVersion(fromRef.getVersion());
    mapset.getAttributes().put("fhirSourceUri", fromRef.getUri());

    mapset.setToTerminology(toRef.getAbbreviation());
    mapset.setToPublisher(toRef.getPublisher());
    mapset.setToVersion(toRef.getVersion());
    mapset.getAttributes().put("fhirTargetUri", toRef.getUri());

    LOGGER.info(
        "ConceptMap mapset from/to: fromTerminology={} fromVersion={} toTerminology={} toVersion={}",
        mapset.getFromTerminology(), mapset.getFromVersion(), mapset.getToTerminology(),
        mapset.getToVersion());

    final JsonNode identifiersNode = root.get("identifier");
    final String identifierCode = FhirIdentifierUtil.firstValue(identifiersNode);
    mapset.setCode(StringUtility.isEmpty(identifierCode) ? mapset.getId() : identifierCode);

    final String storedIdentifiers = FhirIdentifierUtil.normalizeForStorage(identifiersNode,
        mapset.getAttributes().get("fhirSourceUri"));
    if (storedIdentifiers != null) {
      mapset.getAttributes().put(FhirIdentifierUtil.ATTR_FHIR_IDENTIFIER, storedIdentifiers);
    }

    if (root.has("contact") && root.get("contact").isArray()) {
      mapset.getAttributes().put("fhirContact", root.get("contact").toString());
    }
    if (!root.path("copyright").isMissingNode() && !root.path("copyright").asString().isEmpty()) {
      mapset.getAttributes().put("copyright", root.path("copyright").asString());
    }

    // Store the original URIs in attributes
    mapset.setUri(root.path("url").asString());

    // LOGGER.info(" terminology URIs: source={}, target={}",
    // mapset.getFromTerminology(),
    // mapset.getToTerminology());

    // LOGGER.info("ConceptMapLoaderUtil: mapset: {}", mapset);
    service.add(Mapset.class, mapset);
    return mapset;
  }

  /**
   * Identity key for a from-to mapping pair.
   *
   * @param fromCode the source code
   * @param toCode the target code
   * @return the key
   */
  private static String fromToKey(final String fromCode, final String toCode) {
    return fromCode + '\0' + (toCode != null ? toCode : "");
  }

  /**
   * Splits a FHIR Canonical {@code uri|version} into uri and version. When there is no pipe, version
   * is null.
   *
   * @param value the canonical or plain URI
   * @return array of [uri, version]; uri may be null if value is null
   */
  private static String[] splitCanonical(final String value) {
    if (value == null) {
      return new String[] {
          null, null
      };
    }
    final int pipe = value.indexOf('|');
    if (pipe < 0) {
      return new String[] {
          value, null
      };
    }
    final String uri = value.substring(0, pipe);
    final String ver = pipe + 1 < value.length() ? value.substring(pipe + 1) : null;
    return new String[] {
        uri, StringUtility.isEmpty(ver) ? null : ver
    };
  }

  /**
   * Uses the version hint when present (SNOMED URI versions stripped to the trailing segment),
   * otherwise the ConceptMap resource version.
   *
   * @param versionHint the group source/target version
   * @param fallback the ConceptMap.version
   * @return the version to store when no Terminology match is found
   */
  private static String normalizeVersionHint(final String versionHint, final String fallback) {
    if (StringUtility.isEmpty(versionHint)) {
      return fallback;
    }
    if (versionHint.contains("/")) {
      return versionHint.replaceFirst(".*/", "");
    }
    return versionHint;
  }

  /**
   * Gets the root without groups.
   *
   * @param file the file
   * @return the root without groups
   * @throws Exception the exception
   */
  @SuppressWarnings({
      "resource"
  })
  private static JsonNode getRootWithoutGroups(final File file) throws Exception {

    int groupCt = 0;

    // Use try-with-resources to ensure the parser is closed
    try (final JsonParser parser = ThreadLocalMapper.get().createParser(file)) {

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

        if ("group".equals(fieldName)) {
          // // We found the large array. The next token should be START_ARRAY.
          // // The skipChildren() method is the key to low memory usage.
          // if (parser.currentToken() == JsonToken.START_ARRAY) {
          // parser.skipChildren();
          // }
          // // Do nothing with the skipped data; it's just gone.

          // Check if the value is the expected START_ARRAY
          if (parser.currentToken() == JsonToken.START_ARRAY) {

            // Iterate only through the tokens within the array
            // The loop breaks when END_ARRAY is encountered
            while (parser.nextToken() != JsonToken.END_ARRAY) {

              // Check for the start of a new object.
              // Each START_OBJECT token marks a new array entry.
              if (parser.currentToken() == JsonToken.START_OBJECT) {
                groupCt++;

                // Keep the first group but skip the others. We need it for source/target info
                if (groupCt == 1) {
                  final JsonNode node = parser.readValueAsTree();
                  final JsonNode groupsNode = ThreadLocalMapper.get().createArrayNode();
                  ((ArrayNode) groupsNode).add(node);
                  ((ObjectNode) newRoot).set("group", groupsNode);
                }
                // Skip other children of the current object.
                else {
                  parser.skipChildren();
                }
              }
            }
          }

        } else {
          // For all other fields, read the entire value as a JsonNode
          // and add it to our new root object.
          final JsonNode node = parser.readValueAsTree();
          ((ObjectNode) newRoot).set(fieldName, node);
        }
      }

      // Add the groupCt;
      ((ObjectNode) newRoot).put("groupCt", groupCt);
      return newRoot;
    }
  }

  /**
   * Persists ConceptMap.group.unmapped onto mapset attributes for $translate.
   *
   * @param mapset the mapset
   * @param groupNode the group node
   */
  private static void storeUnmappedAttributes(final Mapset mapset, final JsonNode groupNode) {
    if (mapset == null || groupNode == null || !groupNode.has("unmapped")) {
      return;
    }
    final JsonNode unmapped = groupNode.get("unmapped");
    if (unmapped.has("mode") && !unmapped.get("mode").asString().isEmpty()) {
      mapset.getAttributes().put("fhirUnmappedMode", unmapped.get("mode").asString());
    }
    if (unmapped.has("code") && !unmapped.get("code").asString().isEmpty()) {
      mapset.getAttributes().put("fhirUnmappedCode", unmapped.get("code").asString());
    }
    if (unmapped.has("display") && !unmapped.get("display").asString().isEmpty()) {
      mapset.getAttributes().put("fhirUnmappedDisplay", unmapped.get("display").asString());
    }
    String relationship = null;
    if (unmapped.has("relationship") && !unmapped.get("relationship").asString().isEmpty()) {
      relationship = unmapped.get("relationship").asString();
    } else if (unmapped.has("equivalence") && !unmapped.get("equivalence").asString().isEmpty()) {
      relationship = unmapped.get("equivalence").asString();
    } else if (unmapped.has("extension")) {
      for (final JsonNode extension : unmapped.get("extension")) {
        final String url = extension.path("url").asString();
        if (url != null && url.contains("ConceptMap.group.unmapped.relationship")
            && extension.has("valueCode")) {
          relationship = extension.path("valueCode").asString();
          break;
        }
      }
    }
    if (relationship != null && !relationship.isEmpty()) {
      mapset.getAttributes().put("fhirUnmappedRelationship", relationship);
    }
    // R5 otherMap / R4 url
    if (unmapped.has("otherMap") && !unmapped.get("otherMap").asString().isEmpty()) {
      mapset.getAttributes().put("fhirUnmappedOtherMap", unmapped.get("otherMap").asString());
    } else if (unmapped.has("url") && !unmapped.get("url").asString().isEmpty()) {
      mapset.getAttributes().put("fhirUnmappedOtherMap", unmapped.get("url").asString());
    }
  }

}
