/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.fhir.util;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.apache.commons.io.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import com.wci.termhub.EnablePostLoadComputations;
import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.algo.MarkLatestRunner;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.CodeSystemLoaderUtil;
import com.wci.termhub.util.ConceptMapLoaderUtil;
import com.wci.termhub.util.ThreadLocalMapper;
import com.wci.termhub.util.ValueSetLoaderUtil;

import ca.uhn.fhir.context.FhirContext;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Loads terminology resources supplied through the {@code tx-resource}
 * operation parameter.
 */
@Component
public class TxResourceLoader {

  /** The logger. */
  private static final Logger LOGGER = LoggerFactory.getLogger(TxResourceLoader.class);

  /** The R4 FHIR context. */
  private static final FhirContext FHIR_CONTEXT_R4 = FhirContext.forR4Cached();

  /** The R5 FHIR context. */
  private static final FhirContext FHIR_CONTEXT_R5 = FhirContext.forR5Cached();

  /** The entity repository service. */
  private final EntityRepositoryService searchService;

  /** The post-load computation configuration. */
  private final EnablePostLoadComputations enablePostLoadComputations;

  /** The mark latest runner. */
  private final MarkLatestRunner markLatestRunner;

  /**
   * Instantiates a terminology resource loader.
   *
   * @param searchService the entity repository service
   * @param enablePostLoadComputations the post-load computation configuration
   * @param markLatestRunner the mark latest runner
   */
  public TxResourceLoader(final EntityRepositoryService searchService,
      final EnablePostLoadComputations enablePostLoadComputations,
      final MarkLatestRunner markLatestRunner) {
    this.searchService = searchService;
    this.enablePostLoadComputations = enablePostLoadComputations;
    this.markLatestRunner = markLatestRunner;
  }

  /**
   * Loads R4 terminology resources from raw JSON (preserves filter ops HAPI R4
   * drops).
   *
   * @param resourceJsons serialized FHIR resources
   * @throws Exception if loading fails
   */
  public void loadR4Raw(final List<byte[]> resourceJsons) throws Exception {
    final List<byte[]> ordered = new ArrayList<>(resourceJsons);
    ordered.sort(Comparator.comparing(TxResourceLoader::isSupplement));
    for (final byte[] bytes : ordered) {
      final String type = readResourceType(bytes);
      if ("CodeSystem".equals(type)) {
        load(bytes, org.hl7.fhir.r4.model.CodeSystem.class);
      } else if ("ValueSet".equals(type)) {
        load(bytes, org.hl7.fhir.r4.model.ValueSet.class);
      } else if ("ConceptMap".equals(type)) {
        load(bytes, org.hl7.fhir.r4.model.ConceptMap.class);
      } else {
        LOGGER.debug("Skipping unsupported tx-resource type: {}", type);
      }
    }
  }

  /**
   * Loads R4 terminology resources.
   *
   * @param resources the resources
   * @throws Exception if loading fails
   */
  public void loadR4(final List<org.hl7.fhir.r4.model.Resource> resources) throws Exception {
    final List<org.hl7.fhir.r4.model.Resource> ordered = new ArrayList<>(resources);
    ordered.sort(Comparator.comparing(r -> r instanceof org.hl7.fhir.r4.model.CodeSystem cs
        && cs.getContent() == org.hl7.fhir.r4.model.CodeSystem.CodeSystemContentMode.SUPPLEMENT));
    for (final org.hl7.fhir.r4.model.Resource resource : ordered) {
      if (resource instanceof org.hl7.fhir.r4.model.CodeSystem) {
        loadR4(resource, org.hl7.fhir.r4.model.CodeSystem.class);
      } else if (resource instanceof org.hl7.fhir.r4.model.ValueSet) {
        loadR4(resource, org.hl7.fhir.r4.model.ValueSet.class);
      } else if (resource instanceof org.hl7.fhir.r4.model.ConceptMap) {
        loadR4(resource, org.hl7.fhir.r4.model.ConceptMap.class);
      } else {
        LOGGER.debug("Skipping unsupported tx-resource type: {}", resource.fhirType());
      }
    }
  }

  /**
   * Reads {@code resourceType} from serialized JSON.
   *
   * @param bytes the JSON
   * @return resource type or null
   * @throws Exception on parse error
   */
  private static String readResourceType(final byte[] bytes) throws Exception {
    return ThreadLocalMapper.get().readTree(bytes).path("resourceType").asString(null);
  }

  /**
   * Whether serialized JSON is a CodeSystem supplement.
   *
   * @param bytes the JSON
   * @return true for a supplement, false otherwise (including unparseable JSON)
   */
  private static boolean isSupplement(final byte[] bytes) {
    try {
      final JsonNode root = ThreadLocalMapper.get().readTree(bytes);
      return "CodeSystem".equals(root.path("resourceType").asString(null))
          && "supplement".equals(root.path("content").asString(null));
    } catch (final Exception e) {
      return false;
    }
  }

  /**
   * Loads R5 terminology resources.
   *
   * @param resources the resources
   * @throws Exception if loading fails
   */
  public void loadR5(final List<org.hl7.fhir.r5.model.Resource> resources) throws Exception {
    final List<org.hl7.fhir.r5.model.Resource> ordered = new ArrayList<>(resources);
    ordered.sort(Comparator.comparing(r -> r instanceof org.hl7.fhir.r5.model.CodeSystem cs
        && cs.getContent() == org.hl7.fhir.r5.model.Enumerations.CodeSystemContentMode.SUPPLEMENT));
    for (final org.hl7.fhir.r5.model.Resource resource : ordered) {
      if (resource instanceof org.hl7.fhir.r5.model.CodeSystem) {
        loadR5(resource, org.hl7.fhir.r5.model.CodeSystem.class);
      } else if (resource instanceof org.hl7.fhir.r5.model.ValueSet) {
        loadR5(resource, org.hl7.fhir.r5.model.ValueSet.class);
      } else if (resource instanceof org.hl7.fhir.r5.model.ConceptMap) {
        loadR5(resource, org.hl7.fhir.r5.model.ConceptMap.class);
      } else {
        LOGGER.debug("Skipping unsupported tx-resource type: {}", resource.fhirType());
      }
    }
  }

  /**
   * Loads an R4 terminology resource.
   *
   * @param resource the resource
   * @param type the resource type
   * @throws Exception if loading fails
   */
  private void loadR4(final org.hl7.fhir.r4.model.Resource resource, final Class<?> type)
    throws Exception {
    final byte[] bytes = FHIR_CONTEXT_R4.newJsonParser().encodeResourceToString(resource)
        .getBytes(StandardCharsets.UTF_8);
    load(bytes, type);
  }

  /**
   * Loads an R5 terminology resource.
   *
   * @param resource the resource
   * @param type the resource type
   * @throws Exception if loading fails
   */
  private void loadR5(final org.hl7.fhir.r5.model.Resource resource, final Class<?> type)
    throws Exception {
    final byte[] bytes = FHIR_CONTEXT_R5.newJsonParser().encodeResourceToString(resource)
        .getBytes(StandardCharsets.UTF_8);
    load(bytes, type);
  }

  /**
   * Loads a serialized terminology resource.
   *
   * @param bytes the serialized resource
   * @param type the resource type
   * @throws Exception if loading fails
   */
  private void load(final byte[] bytes, final Class<?> type) throws Exception {
    final File file = File.createTempFile("tx-resource", ".json");
    try {
      FileUtils.writeByteArrayToFile(file, bytes);
      try {
        if (type == org.hl7.fhir.r4.model.CodeSystem.class) {
          CodeSystemLoaderUtil.loadCodeSystem(searchService, file,
              enablePostLoadComputations.isEnabled(), org.hl7.fhir.r4.model.CodeSystem.class,
              new DefaultProgressListener(), null, markLatestRunner);
        } else if (type == org.hl7.fhir.r5.model.CodeSystem.class) {
          CodeSystemLoaderUtil.loadCodeSystem(searchService, file,
              enablePostLoadComputations.isEnabled(), org.hl7.fhir.r5.model.CodeSystem.class,
              new DefaultProgressListener(), null, markLatestRunner);
        } else if (type == org.hl7.fhir.r4.model.ValueSet.class) {
          ValueSetLoaderUtil.loadValueSet(searchService, file, org.hl7.fhir.r4.model.ValueSet.class,
              new DefaultProgressListener(), false, markLatestRunner);
        } else if (type == org.hl7.fhir.r5.model.ValueSet.class) {
          ValueSetLoaderUtil.loadValueSet(searchService, file, org.hl7.fhir.r5.model.ValueSet.class,
              new DefaultProgressListener(), false, markLatestRunner);
        } else if (type == org.hl7.fhir.r4.model.ConceptMap.class) {
          ConceptMapLoaderUtil.loadConceptMap(searchService, file,
              org.hl7.fhir.r4.model.ConceptMap.class, new DefaultProgressListener(), null,
              markLatestRunner);
        } else if (type == org.hl7.fhir.r5.model.ConceptMap.class) {
          ConceptMapLoaderUtil.loadConceptMap(searchService, file,
              org.hl7.fhir.r5.model.ConceptMap.class, new DefaultProgressListener(), null,
              markLatestRunner);
        }
      } catch (final FHIRServerResponseException e) {
        if (e.getStatusCode() == HttpServletResponse.SC_CONFLICT) {
          LOGGER.info("Skipping already loaded tx-resource {}: {}", type.getSimpleName(),
              e.getMessage());
          return;
        }
        throw e;
      }
      FhirUtility.clearCaches();
      CodeSystemLookupCache.clear();
    } finally {
      Files.deleteIfExists(file.toPath());
    }
  }
}
