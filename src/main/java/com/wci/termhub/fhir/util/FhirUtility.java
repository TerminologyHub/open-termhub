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

import static java.lang.String.format;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.r5.model.CodeType;
import org.hl7.fhir.r5.model.Coding;
import org.hl7.fhir.r5.model.OperationOutcome;
import org.hl7.fhir.r5.model.OperationOutcome.IssueType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.JsonNode;
import com.wci.termhub.app.ServerModeUtility;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ConceptPropertyValueCoding;
import com.wci.termhub.model.ConceptRef;
import com.wci.termhub.model.ConceptRelationship;
import com.wci.termhub.model.Mapset;
import com.wci.termhub.model.Metadata;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Subset;
import com.wci.termhub.model.SubsetMember;
import com.wci.termhub.model.Term;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.model.TerminologyRef;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.ModelUtility;
import com.wci.termhub.util.StringUtility;
import com.wci.termhub.util.TerminologyUtility;
import com.wci.termhub.util.ThreadLocalMapper;
import com.wci.termhub.util.TimerCache;

import ca.uhn.fhir.rest.param.DateParam;
import ca.uhn.fhir.rest.param.DateRangeParam;
import ca.uhn.fhir.rest.param.StringParam;
import ca.uhn.fhir.rest.param.TokenParam;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Utility for fhir data building.
 */
public final class FhirUtility {

  /** The logger. */
  private static Logger logger = LoggerFactory.getLogger(FhirUtility.class);

  /** Cache TTL: 5 minutes (indefinite when {@code read.only=true}). */
  private static final int CACHE_TTL_MS = 300_000;

  /** Default cache size. */
  private static final int CACHE_SIZE = 1000;

  /** Lock for single-flight cache fills. */
  private static final Object CACHE_FILL_LOCK = new Object();

  /** Cache key for all terminologies list. */
  private static final String LOOKUP_TERMINOLOGIES_KEY = "*";

  /** The terminologies cache. */
  private static TimerCache<List<Terminology>> terminologyCache =
      new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);

  /** The all-terminologies list cache. */
  private static TimerCache<List<Terminology>> allTerminologiesCache =
      new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);

  /** The mapset cache. */
  private static TimerCache<List<Mapset>> mapsetCache = new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);

  /** The code system uri cache. */
  private static TimerCache<String> codeSystemUriCache = new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);

  /** The display map cache. */
  private static TimerCache<Map<String, String>> displayMapCache =
      new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);

  /** The concept name map cache. */
  private static TimerCache<Map<String, String>> conceptNameMapCache =
      new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);

  /** Search parameters that are invalid on ValueSet GET-by-id. */
  public static final String[] VALUE_SET_READ_SEARCH_PARAMS = new String[] {
      "code", "date", "description", "identifier", "name", "publisher", "reference", "status",
      "title", "url", "version"
  };

  /** system|version -> Terminology for FHIR $lookup resolution. */
  private static TimerCache<Terminology> systemVersionTerminologyCache =
      new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);

  /**
   * Instantiates an empty {@link FhirUtility}.
   */
  private FhirUtility() {
    // n/a
  }

  /**
   * Hierarchical parents from {@code relationships}, at most one
   * {@link ConceptRef} per parent code (first occurrence wins; insertion order
   * preserved). Used for CodeSystem $lookup so duplicate isa/parent edges are
   * not emitted as repeated {@code parent} properties.
   *
   * @param relationships the concept relationships (may be null or empty)
   * @return distinct parents; empty list if none
   */
  public static List<ConceptRef> distinctHierarchicalParents(
    final List<ConceptRelationship> relationships) {
    if (relationships == null || relationships.isEmpty()) {
      return Collections.emptyList();
    }
    final Map<String, ConceptRef> byCode = new LinkedHashMap<>();
    for (final ConceptRelationship relationship : relationships) {
      if (relationship.getHierarchical() == null || !relationship.getHierarchical()) {
        continue;
      }
      final ConceptRef to = relationship.getTo();
      if (to == null || to.getCode() == null) {
        continue;
      }
      byCode.putIfAbsent(to.getCode(), to);
    }
    return List.copyOf(byCode.values());
  }

  /**
   * Lookup terminologies.
   *
   * @param service the search service
   * @return the list
   * @throws Exception the exception
   */
  public static List<Terminology> lookupTerminologies(final EntityRepositoryService service)
    throws Exception {

    List<Terminology> cached = allTerminologiesCache.get(LOOKUP_TERMINOLOGIES_KEY);
    if (cached != null) {
      return cached;
    }
    synchronized (CACHE_FILL_LOCK) {
      cached = allTerminologiesCache.get(LOOKUP_TERMINOLOGIES_KEY);
      if (cached != null) {
        return cached;
      }
      final SearchParameters params = new SearchParameters();
      params.setQuery("*:*");
      params.setLimit(100);

      if (logger.isDebugEnabled()) {
        logger.debug("Looking up terminologies with query: {}", params.getQuery());
      }
      final ResultList<Terminology> terminologies = service.find(params, Terminology.class);
      if (logger.isDebugEnabled()) {
        logger.debug("Found {} terminologies", terminologies.getItems().size());
      }

      for (final Terminology term : terminologies.getItems()) {
        if (logger.isDebugEnabled()) {
          logger.debug("Found terminology: {} ({}), version: {}, publisher: {}", term.getName(),
              term.getAbbreviation(), term.getVersion(), term.getPublisher());
        }
      }

      final List<Terminology> items = List.copyOf(terminologies.getItems());
      allTerminologiesCache.put(LOOKUP_TERMINOLOGIES_KEY, items);
      return items;
    }
  }

  /**
   * Returns a Terminology previously resolved for a code system URL and
   * version, or null.
   *
   * @param system the system URI
   * @param version the version (may be null)
   * @return cached terminology or null
   */
  public static Terminology getCachedTerminologyBySystemVersion(final String system,
    final String version) {
    if (system == null) {
      return null;
    }
    return systemVersionTerminologyCache.get(systemVersionKey(system, version));
  }

  /**
   * Caches a Terminology for a code system URL and version.
   *
   * @param system the system URI
   * @param version the version (may be null)
   * @param terminology the terminology
   */
  public static void putCachedTerminologyBySystemVersion(final String system, final String version,
    final Terminology terminology) {
    if (system == null || terminology == null) {
      return;
    }
    systemVersionTerminologyCache.put(systemVersionKey(system, version), terminology);
  }

  /**
   * Builds system|version cache key.
   *
   * @param system the system
   * @param version the version
   * @return the key
   */
  private static String systemVersionKey(final String system, final String version) {
    return system + "|" + (version == null ? "" : version);
  }

  /**
   * Returns true when the request id matches the resource UUID or the alternate
   * code.
   *
   * @param idPart the FHIR id path or _id search value
   * @param uuid the resource UUID
   * @param code the alternate code (abbreviation, identifier value, etc.)
   * @return true if idPart equals uuid or code
   */
  public static boolean matchesIdOrCode(final String idPart, final String uuid, final String code) {
    if (idPart == null) {
      return false;
    }
    return idPart.equals(uuid) || (code != null && !code.isEmpty() && idPart.equals(code));
  }

  /**
   * Finds a mapset by UUID or {@code code}, preferring the latest version on
   * code match.
   *
   * @param searchService the search service
   * @param idPart the UUID or mapset code
   * @return the mapset or null
   * @throws Exception the exception
   */
  public static Mapset findMapsetByIdOrCode(final EntityRepositoryService searchService,
    final String idPart) throws Exception {
    if (idPart == null || idPart.isEmpty()) {
      return null;
    }
    final Mapset byId = searchService.get(idPart, Mapset.class);
    if (byId != null) {
      return byId;
    }
    final ResultList<Mapset> list = searchService.find(
        new SearchParameters(StringUtility.escapeKeywordField("code", idPart), 0, 50, null, null),
        Mapset.class);
    return pickLatestRef(list.getItems());
  }

  /**
   * Finds a ValueSet subset by UUID or {@code code}, preferring the latest
   * version on code match.
   *
   * @param searchService the search service
   * @param idPart the UUID or subset code
   * @return the subset or null
   * @throws Exception the exception
   */
  public static Subset findSubsetByIdOrCode(final EntityRepositoryService searchService,
    final String idPart) throws Exception {
    if (idPart == null || idPart.isEmpty()) {
      return null;
    }
    final Subset byId = searchService.get(idPart, Subset.class);
    if (byId != null) {
      return byId;
    }
    final String query = StringUtility.composeQuery("AND", "category:ValueSet",
        StringUtility.escapeKeywordField("code", idPart));
    final ResultList<Subset> list =
        searchService.find(new SearchParameters(query, 0, 50, null, null), Subset.class);
    return pickLatestRef(list.getItems());
  }

  /**
   * Picks the candidate marked latest, otherwise the newest releaseDate,
   * otherwise the first.
   *
   * @param <T> terminology ref type
   * @param candidates the candidates
   * @return the latest or first, or null if empty
   */
  private static <T extends TerminologyRef> T pickLatestRef(final List<T> candidates) {
    if (candidates == null || candidates.isEmpty()) {
      return null;
    }
    if (candidates.size() == 1) {
      return candidates.get(0);
    }
    final T markedLatest = candidates.stream().filter(t -> Boolean.TRUE.equals(t.getLatest()))
        .findFirst().orElse(null);
    if (markedLatest != null) {
      return markedLatest;
    }
    return candidates.stream()
        .max(Comparator.comparing(t -> ModelUtility.nvl(t.getReleaseDate(), ""), String::compareTo))
        .orElse(candidates.get(0));
  }

  /**
   * Filters mapsets for ConceptMap $translate.
   *
   * When {@code conceptMapVersion} and {@code sourceVersion} are both omitted,
   * keeps one mapset per map URL with the highest version string. Does not use
   * {@code latest=true} (that flag can be wrong when {@code releaseDate} was
   * missing at mark-latest).
   *
   * @param mapsets candidate mapsets
   * @param url ConceptMap url, or null
   * @param idOrCode instance id or mapset code, or null
   * @param conceptMapVersion ConceptMap version, or null
   * @param system source code system URI, or null
   * @param sourceVersion source code system version, or null
   * @return filtered mapsets
   */
  public static List<Mapset> filterTranslateMapsets(final List<Mapset> mapsets, final String url,
    final String idOrCode, final String conceptMapVersion, final String system,
    final String sourceVersion) {
    if (mapsets == null || mapsets.isEmpty()) {
      return new ArrayList<>();
    }
    final List<Mapset> matching = new ArrayList<>();
    for (final Mapset mapset : mapsets) {
      if (url != null && !url.equals(mapset.getUri())) {
        continue;
      }
      if (idOrCode != null && !matchesIdOrCode(idOrCode, mapset.getId(), mapset.getCode())) {
        continue;
      }
      final String mapVersion = mapsetFhirVersion(mapset);
      if (conceptMapVersion != null && !conceptMapVersion.equals(mapVersion)
          && !conceptMapVersion.equals(mapset.getVersion())) {
        continue;
      }
      if (system != null && !matchesTranslateSourceSystem(mapset, system)) {
        // Legacy mapsets without fhirSourceSystem: keep and filter by mappings
        // later
        final boolean hasGroupSource = mapset.getAttributes() != null
            && !StringUtility.isEmpty(mapset.getAttributes().get("fhirSourceSystem"));
        if (hasGroupSource) {
          continue;
        }
      }
      matching.add(mapset);
    }
    List<Mapset> selected = matching;
    if (sourceVersion != null) {
      final List<Mapset> versionMatched = new ArrayList<>();
      for (final Mapset mapset : matching) {
        if (matchesTranslateSourceVersion(mapset, sourceVersion)) {
          versionMatched.add(mapset);
        }
      }
      if (!versionMatched.isEmpty()) {
        selected = versionMatched;
      }
    }
    if (conceptMapVersion == null && sourceVersion == null) {
      return keepLatestMapsetsPerUri(selected);
    }
    return selected;
  }

  /**
   * Keeps one mapset per URI with the highest version string.
   *
   * @param mapsets the mapsets
   * @return latest mapsets per uri
   */
  public static List<Mapset> keepLatestMapsetsPerUri(final List<Mapset> mapsets) {
    if (mapsets == null || mapsets.isEmpty()) {
      return new ArrayList<>();
    }
    final Map<String, Mapset> byUri = new LinkedHashMap<>();
    for (final Mapset mapset : mapsets) {
      final String key = mapset.getUri() == null ? "" : mapset.getUri();
      final Mapset existing = byUri.get(key);
      if (existing == null || TerminologyUtility.compareVersionStrings(mapset.getVersion(),
          existing.getVersion()) > 0) {
        byUri.put(key, mapset);
      }
    }
    return new ArrayList<>(byUri.values());
  }

  /**
   * ConceptMap version stored on the mapset.
   *
   * @param mapset the mapset
   * @return fhirVersion attribute or mapset version
   */
  public static String mapsetFhirVersion(final Mapset mapset) {
    if (mapset == null) {
      return null;
    }
    if (mapset.getAttributes() != null && mapset.getAttributes().containsKey("fhirVersion")) {
      final String fhirVersion = mapset.getAttributes().get("fhirVersion");
      if (!StringUtility.isEmpty(fhirVersion)) {
        return fhirVersion;
      }
    }
    return mapset.getVersion();
  }

  /**
   * Resolves the code system URI for a $translate match Coding.
   *
   * @param searchService the search service
   * @param concept the from or to concept
   * @param fallbackUri map source or target URI when terminology lookup is
   *          empty
   * @return system URI or null
   * @throws Exception the exception
   */
  public static String resolveTranslateSystemUri(final EntityRepositoryService searchService,
    final ConceptRef concept, final String fallbackUri) throws Exception {
    final String uri = getCodeSystemUri(searchService, concept);
    if (!StringUtility.isEmpty(uri)) {
      return uri;
    }
    return stripFhirVs(fallbackUri);
  }

  /**
   * Whether the mapset source URI matches the $translate system parameter.
   *
   * @param mapset the mapset
   * @param system the system
   * @return true if they match
   */
  private static boolean matchesTranslateSourceSystem(final Mapset mapset, final String system) {
    if (mapset.getAttributes() == null) {
      return false;
    }
    final String systemUri = stripFhirVs(system);
    if (StringUtility.isEmpty(systemUri)) {
      return false;
    }
    final String sourceUri = stripFhirVs(mapset.getAttributes().get("fhirSourceUri"));
    if (!StringUtility.isEmpty(sourceUri) && sourceUri.equals(systemUri)) {
      return true;
    }
    final String sourceSystem = stripFhirVs(mapset.getAttributes().get("fhirSourceSystem"));
    return !StringUtility.isEmpty(sourceSystem) && sourceSystem.equals(systemUri);
  }

  /**
   * Whether a ConceptMap mapset matches a $translate targetSystem (scope or
   * group target).
   *
   * @param mapset the mapset
   * @param targetSystem the target system uri
   * @return true if they match
   */
  public static boolean matchesTranslateTargetSystem(final Mapset mapset,
    final String targetSystem) {
    if (mapset == null || mapset.getAttributes() == null || StringUtility.isEmpty(targetSystem)) {
      return false;
    }
    final String targetUri = stripFhirVs(targetSystem);
    final String scope = stripFhirVs(mapset.getAttributes().get("fhirTargetUri"));
    if (!StringUtility.isEmpty(scope) && (scope.equals(targetUri) || scope.startsWith(targetUri))) {
      return true;
    }
    final String groupTarget = stripFhirVs(mapset.getAttributes().get("fhirTargetSystem"));
    return !StringUtility.isEmpty(groupTarget)
        && (groupTarget.equals(targetUri) || groupTarget.startsWith(targetUri));
  }

  /**
   * Whether the mapset version matches the $translate version parameter.
   *
   * @param mapset the mapset
   * @param sourceVersion the source version
   * @return true if they match
   */
  private static boolean matchesTranslateSourceVersion(final Mapset mapset,
    final String sourceVersion) {
    if (sourceVersion.equals(mapset.getVersion())
        || sourceVersion.equals(mapset.getFromVersion())) {
      return true;
    }
    return sourceVersion.equals(mapsetFhirVersion(mapset));
  }

  /**
   * Finds a Mapset by ConceptMap URL.
   *
   * @param searchService the search service
   * @param url the concept map url
   * @return the mapset or null
   * @throws Exception the exception
   */
  public static Mapset findMapsetByUri(final EntityRepositoryService searchService,
    final String url) throws Exception {
    if (searchService == null || StringUtility.isEmpty(url)) {
      return null;
    }
    final ResultList<Mapset> list = searchService.find(
        new SearchParameters(StringUtility.escapeKeywordField("uri", url), 0, 50, null, null),
        Mapset.class);
    return pickLatestRef(list.getItems());
  }

  /**
   * Whether a source code is within the ConceptMap sourceScope (ValueSet or
   * CodeSystem).
   *
   * @param searchService the search service
   * @param mapset the mapset
   * @param code the source code
   * @return true if in scope (or no distinct ValueSet scope is declared)
   * @throws Exception the exception
   */
  public static boolean isCodeInConceptMapSourceScope(final EntityRepositoryService searchService,
    final Mapset mapset, final String code) throws Exception {
    if (mapset == null || StringUtility.isEmpty(code)) {
      return false;
    }
    if (mapset.getAttributes() == null) {
      return true;
    }
    final String scopeUri = stripFhirVs(mapset.getAttributes().get("fhirSourceUri"));
    final String sourceSystem = stripFhirVs(mapset.getAttributes().get("fhirSourceSystem"));
    if (StringUtility.isEmpty(scopeUri)) {
      return true;
    }
    // Scope is the group source code system (whole system)
    if (!StringUtility.isEmpty(sourceSystem) && scopeUri.equals(sourceSystem)) {
      final Concept concept = TerminologyUtility.getConcept(searchService,
          mapset.getFromTerminology(), mapset.getFromPublisher(), mapset.getFromVersion(), code);
      return concept != null;
    }
    // Scope is a ValueSet URL
    final ResultList<Subset> subsets = searchService.find(
        new SearchParameters(StringUtility.escapeKeywordField("uri", scopeUri), 0, 10, null, null),
        Subset.class);
    if (subsets.getItems() == null || subsets.getItems().isEmpty()) {
      return false;
    }
    final Subset subset = pickLatestRef(subsets.getItems());
    if (subset == null || StringUtility.isEmpty(subset.getCode())) {
      return false;
    }
    final ResultList<SubsetMember> members =
        searchService.find(new SearchParameters(
            StringUtility.composeQuery("AND", StringUtility.escapeKeywordField("code", code),
                StringUtility.escapeKeywordField("subset.code", subset.getCode())),
            0, 1, null, null), SubsetMember.class);
    return members.getItems() != null && !members.getItems().isEmpty();
  }

  /**
   * Whether a target code exists in the map's target code system (complete
   * content).
   *
   * @param searchService the search service
   * @param mapset the mapset
   * @param code the target code
   * @return true if valid or code system unknown/fragment; false if known
   *         complete CS lacks code
   * @throws Exception the exception
   */
  public static boolean isTranslateTargetCodeValid(final EntityRepositoryService searchService,
    final Mapset mapset, final String code) throws Exception {
    if (mapset == null || StringUtility.isEmpty(code) || searchService == null) {
      return true;
    }
    Terminology terminology = null;
    if (mapset.getAttributes() != null
        && !StringUtility.isEmpty(mapset.getAttributes().get("fhirTargetSystem"))) {
      final ResultList<Terminology> byUri = searchService.find(
          new SearchParameters(StringUtility.escapeKeywordField("uri",
              mapset.getAttributes().get("fhirTargetSystem")), 0, 5, null, null),
          Terminology.class);
      terminology = pickLatestRef(byUri.getItems());
    }
    if (terminology == null && !StringUtility.isEmpty(mapset.getToTerminology())) {
      terminology = TerminologyUtility.getTerminology(searchService, mapset.getToTerminology(),
          mapset.getToPublisher(), mapset.getToVersion());
    }
    if (terminology == null) {
      return true;
    }
    // fragment / example / supplement: cannot say the code is absent
    if (terminology.getAttributes() != null) {
      final String content = terminology.getAttributes().get("fhirContent");
      if (content != null && !"complete".equalsIgnoreCase(content)) {
        return true;
      }
    }
    final Concept concept = TerminologyUtility.getConcept(searchService, terminology, code);
    return concept != null;
  }

  /**
   * Strips a trailing "?fhir_vs" or "/vs" from a URI.
   *
   * @param uri the uri
   * @return stripped uri, or null
   */
  private static String stripFhirVs(final String uri) {
    if (uri == null) {
      return null;
    }
    // Replace both implicit value set patterns
    return uri.replaceFirst("\\?fhir_vs$", "").replaceFirst("/vs$", "");
  }

  /**
   * Implicit value set URI for a ConceptMap source or target. Strips a trailing
   * {@code ?fhir_vs} or {@code /vs} so a suffix already stored on the mapset is
   * not appended again. LOINC uses {@code /vs} when
   * {@code server.mode=regenstrief}, and {@code ?fhir_vs} otherwise.
   *
   * @param uri the code system uri
   * @return the implicit value set uri, or null
   */
  public static String toImplicitValueSetUri(final String uri) {
    final String base = stripFhirVs(uri);
    if (base == null) {
      return null;
    }
    final boolean loincVsPath =
        base.contains("loinc.org") && ServerModeUtility.isRegenstriefImportMode();
    final String vsExt = loincVsPath ? "/vs" : "?fhir_vs";
    return base + vsExt;
  }

  /**
   * Gets the code.
   *
   * @param code the code
   * @param coding the coding
   * @return the code
   * @throws Exception the exception
   */
  public static String getCode(final CodeType code, final Coding coding) throws Exception {
    if (code != null) {
      return code.getCode();
    }
    if (coding != null) {
      return coding.getCode();
    }

    return null;

  }

  /**
   * Gets the terminology.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param publisher the publisher
   * @param version the version
   * @return the terminology
   * @throws Exception the exception
   */
  public static Terminology getTerminology(final EntityRepositoryService searchService,
    final String terminology, final String publisher, final String version) throws Exception {

    final String key = publisher + terminology + version;
    final List<Terminology> t = terminologyCache.get(key);
    if (t != null) {
      return t.get(0);
    }
    final ResultList<Terminology> tlist = searchService.find(
        new SearchParameters(
            TerminologyUtility.getTerminologyAbbrQuery(terminology, publisher, version), 2, 0),
        Terminology.class);

    if (tlist.getItems().isEmpty()) {
      return null;
    }
    if (tlist.getItems().size() > 1) {
      throw new Exception(
          "Too many terminology matches = " + terminology + ", " + publisher + ", " + version);
    }
    terminologyCache.put(key, ModelUtility.asList(tlist.getItems().get(0)));
    return tlist.getItems().get(0);
  }

  /**
   * Lookup terminology.
   *
   * @param searchService the search service
   * @param codeSystemUri the code system uri
   * @return the string
   * @throws Exception the exception
   */
  public static String lookupTerminology(final EntityRepositoryService searchService,
    final String codeSystemUri) throws Exception {

    String terminology = codeSystemUriCache.get(codeSystemUri);

    if (terminology != null) {
      return terminology;
    }

    final String query = "uri:" + StringUtility.escapeQuery(codeSystemUri);
    final SearchParameters params = new SearchParameters(query, null, 2000, null, null);
    logger.debug("lookupTerminology: query: {}", query);
    final ResultList<Terminology> tlist = searchService.find(params, Terminology.class);

    if (tlist.getItems().isEmpty()) {
      return null;
    }

    if (tlist.getItems().size() > 1) {
      throw new Exception("Too many terminology matches = " + codeSystemUri);
    }

    terminology = tlist.getItems().get(0).getAbbreviation();

    codeSystemUriCache.put(codeSystemUri, terminology);

    return terminology;

  }

  /**
   * Gets the code system uri.
   *
   * @param searchService the search service
   * @param concept the concept
   * @return the code system uri
   * @throws Exception the exception
   */
  public static String getCodeSystemUri(final EntityRepositoryService searchService,
    final ConceptRef concept) throws Exception {
    final Terminology t = getTerminology(searchService, concept.getTerminology(),
        concept.getPublisher(), concept.getVersion());
    return t == null ? null : t.getUri();
  }

  /**
   * Mutually exclusive.
   *
   * @param param1Name the param 1 name
   * @param param1 the param 1
   * @param param2Name the param 2 name
   * @param param2 the param 2
   */
  public static void mutuallyExclusive(final String param1Name, final Object param1,
    final String param2Name, final Object param2) {
    if (param1 != null && param2 != null) {
      throw exception(format("Use one of '%s' or '%s' parameters.", param1Name, param2Name),
          OperationOutcome.IssueType.INVARIANT, HttpServletResponse.SC_BAD_REQUEST);
    }
  }

  /**
   * Not supported.
   *
   * @param paramName the param name
   * @param obj the obj
   */
  public static void notSupported(final String paramName, final Object obj) {
    notSupported(paramName, obj, null);
  }

  /**
   * Not supported.
   *
   * @param paramName the param name
   * @param obj the obj
   * @param additionalDetail the additional detail
   */
  public static void notSupported(final String paramName, final Object obj,
    final String additionalDetail) {
    if (obj != null) {
      final String message = format("Input parameter '%s' is not supported%s", paramName,
          (additionalDetail == null ? "." : format(" %s", additionalDetail)));
      throw exception(message, OperationOutcome.IssueType.NOTSUPPORTED,
          HttpServletResponse.SC_BAD_REQUEST);
    }
  }

  /**
   * Require exactly one of.
   *
   * @param param1Name the param 1 name
   * @param param1 the param 1
   * @param param2Name the param 2 name
   * @param param2 the param 2
   */
  public static void requireExactlyOneOf(final String param1Name, final Object param1,
    final String param2Name, final Object param2) {
    if (param1 == null && param2 == null) {
      throw exception(
          format("One of '%s' or '%s' parameters must be supplied.", param1Name, param2Name),
          IssueType.INVARIANT, HttpServletResponse.SC_BAD_REQUEST);
    } else {
      mutuallyExclusive(param1Name, param1, param2Name, param2);
    }
  }

  /**
   * Require exactly one of.
   *
   * @param param1Name the param 1 name
   * @param param1 the param 1
   * @param param2Name the param 2 name
   * @param param2 the param 2
   * @param param3Name the param 3 name
   * @param param3 the param 3
   */
  public static void requireExactlyOneOf(final String param1Name, final Object param1,
    final String param2Name, final Object param2, final String param3Name, final Object param3) {
    if (param1 == null && param2 == null && param3 == null) {
      throw exception(
          format("One of '%s' or '%s' or '%s' parameters must be supplied.", param1Name, param2Name,
              param3Name),
          OperationOutcome.IssueType.INVARIANT, HttpServletResponse.SC_BAD_REQUEST);
    } else {
      mutuallyExclusive(param1Name, param1, param2Name, param2);
      mutuallyExclusive(param1Name, param1, param3Name, param3);
      mutuallyExclusive(param2Name, param2, param3Name, param3);
    }
  }

  /**
   * Mutually required.
   *
   * @param param1Name the param 1 name
   * @param param1 the param 1
   * @param param2Name the param 2 name
   * @param param2 the param 2
   */
  public static void mutuallyRequired(final String param1Name, final Object param1,
    final String param2Name, final Object param2) {
    if (param1 != null && param2 == null) {
      throw exception(
          format("Input parameter '%s' can only be used in conjunction with parameter '%s'.",
              param1Name, param2Name),
          IssueType.INVARIANT, HttpServletResponse.SC_BAD_REQUEST);
    }
  }

  /**
   * Mutually required.
   *
   * @param param1Name the param 1 name
   * @param param1 the param 1
   * @param param2Name the param 2 name
   * @param param2 the param 2
   * @param param3Name the param 3 name
   * @param param3 the param 3
   */
  public static void mutuallyRequired(final String param1Name, final Object param1,
    final String param2Name, final Object param2, final String param3Name, final Object param3) {
    if (param1 != null && param2 == null && param3 == null) {
      throw exception(
          format("Use of input parameter '%s' only allowed if '%s' or '%s' is also present.",
              param1Name, param2Name, param3Name),
          IssueType.INVARIANT, HttpServletResponse.SC_BAD_REQUEST);
    }
  }

  /**
   * Recover code.
   *
   * @param code the code
   * @param coding the coding
   * @return the string
   */
  public static String recoverCode(final CodeType code, final Coding coding) {
    if (code == null && coding == null) {
      throw exception("Use either 'code' or 'coding' parameters, not both.",
          OperationOutcome.IssueType.INVARIANT, HttpServletResponse.SC_BAD_REQUEST);
    } else if (code != null) {
      if (code.getCode().contains("|")) {
        throw exception(
            "The 'code' parameter cannot supply a codeSystem. "
                + "Use 'coding' or provide CodeSystem in 'system' parameter.",
            OperationOutcome.IssueType.NOTSUPPORTED, HttpServletResponse.SC_BAD_REQUEST);
      }
      return code.getCode();
    }
    return coding.getCode();
  }

  /**
   * Exception not supported.
   *
   * @param message the message
   * @return the FHIR server response exception
   */
  public static FHIRServerResponseException exceptionNotSupported(final String message) {
    return exception(message, OperationOutcome.IssueType.NOTSUPPORTED,
        HttpServletResponse.SC_NOT_IMPLEMENTED);
  }

  /**
   * Exception.
   *
   * @param message the message
   * @param issueType the issue type
   * @param theStatusCode the the status code
   * @return the FHIR server response exception
   */
  public static FHIRServerResponseException exception(final String message,
    final OperationOutcome.IssueType issueType, final int theStatusCode) {
    return exception(message, issueType, theStatusCode, null);
  }

  /**
   * Exception.
   *
   * @param message the message
   * @param issueType the issue type
   * @param theStatusCode the the status code
   * @param e the e
   * @return the FHIR server response exception
   */
  public static FHIRServerResponseException exception(final String message,
    final OperationOutcome.IssueType issueType, final int theStatusCode, final Throwable e) {
    final OperationOutcome outcome = new OperationOutcome();
    final OperationOutcome.OperationOutcomeIssueComponent component =
        new OperationOutcome.OperationOutcomeIssueComponent();
    component.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    component.setCode(issueType);
    component.setDiagnostics(message);
    outcome.addIssue(component);
    return new FHIRServerResponseException(theStatusCode, message, outcome, e);
  }

  /**
   * Gets the type name.
   *
   * @param obj the obj
   * @return the type name
   */
  @SuppressWarnings("unused")
  private static String getTypeName(final Object obj) {
    if (obj instanceof String) {
      return "valueString";
    } else if (obj instanceof Boolean) {
      return "valueBoolean";
    }
    return null;
  }

  /**
   * Compare string.
   *
   * @param s1 the s 1
   * @param s2 the s 2
   * @return true, if successful
   */
  public static boolean compareString(final StringParam s1, final String s2) {
    // If we've not specified a search term, then we pass through a match
    if (s1 == null || StringUtils.isEmpty(s1.getValue())) {
      return true;
    }

    // If we've specified a search term but the target element is not populated,
    // that's not a
    // match
    if (s2 == null) {
      return false;
    }

    // What sort of matching are we doing? StartsWith by default
    if (s1.isExact()) {
      return s2.equalsIgnoreCase(s1.getValue());
    } else if (s1.isContains()) {
      return s2.toLowerCase().contains(s1.getValue().toLowerCase());
    } else {
      return s2.toLowerCase().startsWith(s1.getValue().toLowerCase());
    }
  }

  /**
   * Compare a FHIR token against an identifier or status code. Empty token
   * matches anything.
   *
   * @param token the token
   * @param system the target system (may be null)
   * @param value the target value (may be null)
   * @return true if the token matches
   */
  public static boolean compareToken(final TokenParam token, final String system,
    final String value) {
    if (token == null) {
      return true;
    }
    final String tokenSystem = token.getSystem();
    final String tokenValue = token.getValue();
    if (StringUtils.isEmpty(tokenSystem) && StringUtils.isEmpty(tokenValue)) {
      return true;
    }
    if (value == null) {
      return false;
    }
    if (!StringUtils.isEmpty(tokenSystem) && !tokenSystem.equals(system)) {
      return false;
    }
    if (!StringUtils.isEmpty(tokenValue) && !tokenValue.equals(value)) {
      return false;
    }
    return true;
  }

  /**
   * Preferred term name for requested languages. Matches {@code localeMap} keys
   * exactly or by language prefix ({@code es} → {@code es-ES}). Prefers
   * {@code true} entries, then any matching locale (LOINC translations are
   * often FSN with preferred=false).
   *
   * @param concept the concept
   * @param languages requested languages (null = use concept name)
   * @return display string
   */
  public static String preferredDisplay(final Concept concept, final Set<String> languages) {
    return preferredDisplay(concept, languages, true, null);
  }

  /**
   * Preferred display for expand/lookup with optional hard-fail (no fallback).
   *
   * @param concept the concept
   * @param languages requested languages (null = use concept name)
   * @param allowFallback when false, return null if no matching designation
   * @return display string or null
   */
  public static String preferredDisplay(final Concept concept, final Set<String> languages,
    final boolean allowFallback) {
    return preferredDisplay(concept, languages, allowFallback, null);
  }

  /**
   * Preferred display for expand/lookup.
   *
   * @param concept the concept
   * @param languages requested languages (null = use concept name)
   * @param allowFallback when false, return null if no matching designation
   * @param codeSystemLanguage CodeSystem.language (concept.display language)
   * @return display string or null
   */
  public static String preferredDisplay(final Concept concept, final Set<String> languages,
    final boolean allowFallback, final String codeSystemLanguage) {
    if (concept == null) {
      return null;
    }
    if (languages == null || languages.isEmpty()) {
      return concept.getName();
    }
    // concept.display is already in the CodeSystem language — prefer it over
    // same-lang synonyms
    if (codeSystemLanguage != null && !codeSystemLanguage.isEmpty()) {
      for (final String requested : languages) {
        if (languageTagMatches(requested, codeSystemLanguage)) {
          return concept.getName();
        }
      }
    }
    if (concept.getTerms() == null) {
      return allowFallback ? concept.getName() : null;
    }
    String langFallback = null;
    String neutralFallback = null;
    for (final Term term : concept.getTerms()) {
      if (term.getName() == null || term.getName().isEmpty()) {
        continue;
      }
      final String matched = matchPreferredLanguage(term, languages);
      if (matched != null) {
        if (Boolean.TRUE.equals(term.getLocaleMap().get(matched))) {
          return term.getName();
        }
        if (langFallback == null) {
          langFallback = term.getName();
        }
        continue;
      }
      if (neutralFallback == null && isLanguageNeutralTerm(term)) {
        neutralFallback = term.getName();
      }
    }
    if (langFallback != null) {
      return langFallback;
    }
    // concept.display outranks language-less designations (those are alternates
    // only)
    if (allowFallback && concept.getName() != null && !concept.getName().isEmpty()) {
      return concept.getName();
    }
    if (neutralFallback != null) {
      return neutralFallback;
    }
    return allowFallback ? concept.getName() : null;
  }

  /**
   * Whether a term has no language (or only empty language tags) and is valid
   * in any language.
   *
   * @param term the term
   * @return true when language-neutral
   */
  public static boolean isLanguageNeutralTerm(final Term term) {
    if (term == null || term.getLocaleMap() == null || term.getLocaleMap().isEmpty()) {
      return true;
    }
    for (final String key : term.getLocaleMap().keySet()) {
      if (key != null && !key.isEmpty()) {
        return false;
      }
    }
    return true;
  }

  /**
   * Reads compose extension valueset-expansion-parameter for displayLanguage.
   *
   * @param composeJson stored fhirCompose JSON
   * @return displayLanguage value or null
   */
  public static String displayLanguageFromCompose(final String composeJson) {
    if (composeJson == null || composeJson.isEmpty()) {
      return null;
    }
    try {
      JsonNode root = ThreadLocalMapper.get().readTree(composeJson);
      JsonNode extensions = root.get("extension");
      if (extensions == null || !extensions.isArray()) {
        return null;
      }
      for (JsonNode ext : extensions) {
        if (ext == null) {
          continue;
        }
        final String url = ext.path("url").asString();
        if (!url.endsWith("valueset-expansion-parameter")) {
          continue;
        }
        String name = null;
        String value = null;
        JsonNode nested = ext.get("extension");
        if (nested != null && nested.isArray()) {
          for (JsonNode part : nested) {
            final String partUrl = part.path("url").asString();
            if ("name".equals(partUrl)) {
              name = part.path("valueCode").asString(part.path("valueString").asString(null));
            } else if ("value".equals(partUrl)) {
              value = part.path("valueCode").asString(part.path("valueString").asString(null));
            }
          }
        }
        if ("displayLanguage".equals(name) && value != null && !value.isEmpty()) {
          return value;
        }
      }
    } catch (final Exception e) {
      return null;
    }
    return null;
  }

  /**
   * Parses displayLanguage / Accept-Language into language tags (strips
   * q-values and {@code *}).
   *
   * @param raw raw header or parameter value
   * @return ordered language tags (may be empty)
   */
  public static List<String> parseLanguageTags(final String raw) {
    final List<String> tags = new ArrayList<>();
    if (raw == null || raw.isEmpty()) {
      return tags;
    }
    for (final String part : raw.split(",")) {
      if (part == null) {
        continue;
      }
      String token = part.trim();
      if (token.isEmpty()) {
        continue;
      }
      final int semi = token.indexOf(';');
      if (semi >= 0) {
        token = token.substring(0, semi).trim();
      }
      if (token.isEmpty() || "*".equals(token)) {
        continue;
      }
      tags.add(token);
    }
    return tags;
  }

  /**
   * Whether a displayLanguage / Accept-Language value is invalid (e.g.
   * {@code -}).
   *
   * @param raw parameter or header value
   * @return true when the server should reject with invalid-display
   */
  public static boolean isInvalidDisplayLanguage(final String raw) {
    if (raw == null) {
      return false;
    }
    final String trimmed = raw.trim();
    if (trimmed.isEmpty()) {
      return false;
    }
    if ("-".equals(trimmed)) {
      return true;
    }
    for (final String tag : parseLanguageTags(trimmed)) {
      if (!isPlausibleLanguageTag(tag)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Plausible BCP-47 language tag (or {@code *}).
   *
   * @param tag language tag
   * @return true if usable
   */
  public static boolean isPlausibleLanguageTag(final String tag) {
    if (tag == null || tag.isEmpty()) {
      return false;
    }
    if ("*".equals(tag)) {
      return true;
    }
    return tag.matches("[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8})*");
  }

  /**
   * Outcome of matching a Coding.display against a concept under
   * displayLanguage.
   */
  public enum DisplayLanguageMatch {
    /**
     * Display matches requested language, or no language constraint applies.
     */
    OK,
    /** Display is valid for another language; informational invalid-display. */
    OK_OTHER_LANG,
    /** Display does not match any designation. */
    MISMATCH
  }

  /**
   * Result of {@link #validateCodingDisplay}.
   */
  public static final class ValidateDisplayResult {
    /** Match outcome. */
    private final DisplayLanguageMatch match;

    /** Display to return in Parameters. */
    private final String responseDisplay;

    /** Message / issue text when not plain OK. */
    private final String messageText;

    /**
     * Instantiates a new validate display result.
     *
     * @param match the match
     * @param responseDisplay the response display
     * @param messageText the message text
     */
    public ValidateDisplayResult(final DisplayLanguageMatch match, final String responseDisplay,
        final String messageText) {
      this.match = match;
      this.responseDisplay = responseDisplay;
      this.messageText = messageText;
    }

    /**
     * Returns the match.
     *
     * @return the match
     */
    public DisplayLanguageMatch getMatch() {
      return match;
    }

    /**
     * Returns the response display.
     *
     * @return the response display
     */
    public String getResponseDisplay() {
      return responseDisplay;
    }

    /**
     * Returns the message text.
     *
     * @return the message text
     */
    public String getMessageText() {
      return messageText;
    }
  }

  /**
   * Validates Coding.display under optional displayLanguage for validate-code.
   *
   * @param concept the concept
   * @param display provided display (may be null)
   * @param languages requested languages (null/empty = unconstrained)
   * @param codeSystemLanguage CodeSystem.language (may be null)
   * @param systemUri coding system URI
   * @param code coding code
   * @return match result with response display and optional message
   */
  public static ValidateDisplayResult validateCodingDisplay(final Concept concept,
    final String display, final Set<String> languages, final String codeSystemLanguage,
    final String systemUri, final String code) {
    if (concept == null) {
      return new ValidateDisplayResult(DisplayLanguageMatch.OK, null, null);
    }
    final String preferred = preferredDisplay(concept, languages, true, codeSystemLanguage);
    if (display == null || display.isEmpty()) {
      return new ValidateDisplayResult(DisplayLanguageMatch.OK, preferred, null);
    }
    final boolean matchesName = display.equals(concept.getName());
    boolean matchesTermUnconstrained = false;
    boolean matchesTermForLanguage = false;
    if (concept.getTerms() != null) {
      for (final Term term : concept.getTerms()) {
        if (term == null || !display.equals(term.getName())) {
          continue;
        }
        matchesTermUnconstrained = true;
        if (languages == null || languages.isEmpty() || isLanguageNeutralTerm(term)
            || matchPreferredLanguage(term, languages) != null) {
          matchesTermForLanguage = true;
        }
      }
    }
    final boolean languageConstrained = languages != null && !languages.isEmpty();
    final boolean matchesAny =
        matchesName || (languageConstrained ? matchesTermForLanguage : matchesTermUnconstrained);
    final String primaryLang = firstLanguageTag(languages);
    final String systemCode =
        (systemUri != null ? systemUri : "") + "#" + (code != null ? code : "");

    if (!matchesAny) {
      // Display matches a designation in another language, and none exist for
      // the requested
      // language(s): informational OK_OTHER_LANG. If valid displays exist for
      // the language,
      // treat as a normal mismatch.
      if (languageConstrained && matchesTermUnconstrained) {
        final List<String> validForLang =
            validDisplaysForLanguage(concept, languages, codeSystemLanguage);
        if (validForLang.isEmpty()) {
          final String infoMessage =
              (primaryLang != null ? primaryLang : "") + "|" + display + "|" + systemCode;
          return new ValidateDisplayResult(DisplayLanguageMatch.OK_OTHER_LANG, preferred,
              infoMessage);
        }
      }
      final String preferredStrict =
          preferredDisplay(concept, languages, false, codeSystemLanguage);
      final String response = preferredStrict != null ? preferredStrict : preferred;
      final String message;
      if (primaryLang != null) {
        final List<String> valid = validDisplaysForLanguage(concept, languages, codeSystemLanguage);
        if (!valid.isEmpty()) {
          final StringBuilder alts = new StringBuilder();
          for (final String v : valid) {
            if (alts.length() > 0) {
              alts.append('|');
            }
            alts.append(v);
          }
          message = display + "|" + alts + "|" + primaryLang + "|" + systemCode;
        } else if (preferredStrict != null) {
          message = display + "|" + primaryLang + "|" + preferredStrict + "|" + systemCode;
        } else {
          message = display + "|" + primaryLang + "|" + preferred + "|" + systemCode;
        }
      } else {
        final StringBuilder alts = new StringBuilder();
        if (concept.getName() != null) {
          alts.append(concept.getName());
        }
        if (concept.getTerms() != null) {
          for (final Term t : concept.getTerms()) {
            if (t.getName() == null || t.getName().equals(concept.getName())) {
              continue;
            }
            if (alts.length() > 0) {
              alts.append('|');
            }
            alts.append(t.getName());
          }
        }
        message = display + "|" + alts + "|" + systemCode + "|en|de";
      }
      return new ValidateDisplayResult(DisplayLanguageMatch.MISMATCH, response, message);
    }

    if (!languageConstrained) {
      return new ValidateDisplayResult(DisplayLanguageMatch.OK, preferred, null);
    }

    if (displayMatchesRequestedLanguage(concept, display, languages, codeSystemLanguage)) {
      return new ValidateDisplayResult(DisplayLanguageMatch.OK, preferred, null);
    }

    // Language-neutral concept.display (no CodeSystem.language): accept without
    // info.
    if (matchesName && (codeSystemLanguage == null || codeSystemLanguage.isEmpty())) {
      return new ValidateDisplayResult(DisplayLanguageMatch.OK, preferred, null);
    }
    // Language-neutral designation: accept for any requested language.
    if (!matchesName && matchesTermForLanguage && concept.getTerms() != null) {
      for (final Term term : concept.getTerms()) {
        if (term != null && display.equals(term.getName()) && isLanguageNeutralTerm(term)) {
          return new ValidateDisplayResult(DisplayLanguageMatch.OK, preferred, null);
        }
      }
    }

    final String infoMessage = primaryLang + "|" + display + "|" + systemCode;
    return new ValidateDisplayResult(DisplayLanguageMatch.OK_OTHER_LANG, preferred, infoMessage);
  }

  /**
   * Displays valid for the requested language(s): matching designations,
   * language-neutral designations, and concept.display when CodeSystem.language
   * matches.
   *
   * @param concept the concept
   * @param languages requested languages
   * @param codeSystemLanguage CodeSystem.language
   * @return ordered unique displays
   */
  public static List<String> validDisplaysForLanguage(final Concept concept,
    final Set<String> languages, final String codeSystemLanguage) {
    final List<String> out = new ArrayList<>();
    if (concept == null) {
      return out;
    }
    final Set<String> seen = new LinkedHashSet<>();
    // Prefer language-neutral / matching designations first (ecosystem message
    // order)
    if (concept.getTerms() != null) {
      for (final Term term : concept.getTerms()) {
        if (term == null || term.getName() == null || term.getName().isEmpty()) {
          continue;
        }
        if (isLanguageNeutralTerm(term) || matchPreferredLanguage(term, languages) != null) {
          if (seen.add(term.getName())) {
            out.add(term.getName());
          }
        }
      }
    }
    if (codeSystemLanguage != null && !codeSystemLanguage.isEmpty() && concept.getName() != null
        && languages != null) {
      for (final String requested : languages) {
        if (languageTagMatches(requested, codeSystemLanguage) && seen.add(concept.getName())) {
          out.add(concept.getName());
          break;
        }
      }
    } else if ((codeSystemLanguage == null || codeSystemLanguage.isEmpty())
        && concept.getName() != null && seen.add(concept.getName())) {
      out.add(concept.getName());
    }
    return out;
  }

  /**
   * Whether the provided display is valid for one of the requested languages.
   *
   * @param concept the concept
   * @param display the display
   * @param languages requested languages
   * @param codeSystemLanguage CodeSystem.language
   * @return true if display is for a requested language
   */
  public static boolean displayMatchesRequestedLanguage(final Concept concept, final String display,
    final Set<String> languages, final String codeSystemLanguage) {
    if (concept == null || display == null || languages == null || languages.isEmpty()) {
      return false;
    }
    if (codeSystemLanguage != null && !codeSystemLanguage.isEmpty()
        && display.equals(concept.getName())) {
      for (final String requested : languages) {
        if (languageTagMatches(requested, codeSystemLanguage)) {
          return true;
        }
      }
    }
    if (concept.getTerms() == null) {
      return false;
    }
    for (final Term term : concept.getTerms()) {
      if (term == null || !display.equals(term.getName())) {
        continue;
      }
      if (isLanguageNeutralTerm(term) || matchPreferredLanguage(term, languages) != null) {
        return true;
      }
    }
    return false;
  }

  /**
   * First language tag from a set (iteration order).
   *
   * @param languages language tags
   * @return first tag or null
   */
  public static String firstLanguageTag(final Set<String> languages) {
    if (languages == null || languages.isEmpty()) {
      return null;
    }
    for (final String tag : languages) {
      if (tag != null && !tag.isEmpty() && !"*".equals(tag)) {
        return tag;
      }
    }
    return null;
  }

  /**
   * Whether {@code *;q=0} (or equivalent) forbids fallback to other languages.
   *
   * @param raw displayLanguage / Accept-Language value
   * @return true when fallback is forbidden
   */
  public static boolean isHardLanguageFail(final String raw) {
    if (raw == null || raw.isEmpty()) {
      return false;
    }
    for (final String part : raw.split(",")) {
      if (part == null) {
        continue;
      }
      final String token = part.trim();
      if (!token.startsWith("*")) {
        continue;
      }
      final int qIdx = token.toLowerCase(java.util.Locale.ROOT).indexOf("q=");
      if (qIdx < 0) {
        continue;
      }
      try {
        final String q = token.substring(qIdx + 2).trim();
        return Double.parseDouble(q) <= 0.0;
      } catch (final NumberFormatException e) {
        return false;
      }
    }
    return false;
  }

  /**
   * Locale from the term that matches requested languages. Exact or prefix
   * ({@code es} / {@code es-ES}). Preferred ({@code true}) wins; otherwise any
   * matching locale.
   *
   * @param term the term
   * @param languages requested languages (may be null)
   * @return matched language or null
   */
  public static String matchPreferredLanguage(final Term term, final Set<String> languages) {
    if (languages == null || languages.isEmpty() || term == null || term.getLocaleMap() == null
        || term.getLocaleMap().isEmpty()) {
      return null;
    }
    String fallback = null;
    for (final String requested : languages) {
      if (requested == null || requested.isEmpty()) {
        continue;
      }
      for (final Map.Entry<String, Boolean> entry : term.getLocaleMap().entrySet()) {
        final String stored = entry.getKey();
        if (!languageTagMatches(requested, stored)) {
          continue;
        }
        if (Boolean.TRUE.equals(entry.getValue())) {
          return stored;
        }
        if (fallback == null) {
          fallback = stored;
        }
      }
    }
    return fallback;
  }

  /**
   * Language tag match: exact, or same primary subtag ({@code es} vs
   * {@code es-ES}).
   *
   * @param requested requested tag
   * @param stored stored tag
   * @return true if they match
   */
  public static boolean languageTagMatches(final String requested, final String stored) {
    if (requested == null || stored == null) {
      return false;
    }
    if (requested.equalsIgnoreCase(stored)) {
      return true;
    }
    final String reqBase = requested.split("-", 2)[0];
    final String storedBase = stored.split("-", 2)[0];
    return reqBase.equalsIgnoreCase(storedBase);
  }

  /**
   * Properties to attach to a ValueSet expansion contains, filtered by
   * requested codes.
   *
   * @param concept the concept
   * @param requested requested property codes (empty/null = none)
   * @param isLoinc whether this is LOINC
   * @param systemUri coding system URI for valueCoding
   * @return ordered properties
   */
  public static List<ExpandProperty> collectExpandProperties(final Concept concept,
    final Set<String> requested, final boolean isLoinc, final String systemUri) {
    return collectExpandProperties(concept, requested, isLoinc, systemUri, null);
  }

  /**
   * Collects expansion contains properties for the requested codes.
   *
   * @param concept concept
   * @param requested requested property codes (may include {@code *})
   * @param isLoinc whether LOINC
   * @param systemUri coding system URI for LOINC valueCoding
   * @param propertyTypes optional map of property code → FHIR type (code,
   *          string, …)
   * @return ordered properties
   */
  public static List<ExpandProperty> collectExpandProperties(final Concept concept,
    final Set<String> requested, final boolean isLoinc, final String systemUri,
    final Map<String, String> propertyTypes) {
    final List<ExpandProperty> result = new ArrayList<>();
    if (concept == null || requested == null || requested.isEmpty()) {
      return result;
    }
    final boolean wildcard = requested.contains("*");
    final Set<String> emitted = new HashSet<>();
    if (concept.getFhirPropertyCodings() != null && !concept.getFhirPropertyCodings().isEmpty()) {
      final List<ConceptPropertyValueCoding> codingRows =
          isLoinc ? LoincConceptPropertyHelper.selectFhirPropertyCodingsForLookup(
              concept.getFhirPropertyCodings()) : concept.getFhirPropertyCodings();
      for (final ConceptPropertyValueCoding entry : codingRows) {
        final String propertyCode = entry.getPropertyCode();
        if (propertyCode == null || (!wildcard && !requested.contains(propertyCode))) {
          continue;
        }
        if (isLoinc && LoincConceptPropertyHelper
            .suppressRelationshipPropertyOnLookupOutput(propertyCode)) {
          continue;
        }
        final String codingSystem =
            entry.getValueSystem() != null ? entry.getValueSystem() : systemUri;
        result.add(new ExpandProperty(propertyCode, null, codingSystem, entry.getValueCode(),
            entry.getValueDisplay(), entry.getValueVersion(), "Coding"));
        emitted.add(propertyCode);
      }
    }
    if ((wildcard || requested.contains("definition")) && !emitted.contains("definition")
        && concept.getDefinitions() != null && !concept.getDefinitions().isEmpty()) {
      final String def = concept.getDefinitions().get(0).getDefinition();
      if (def != null && !def.isEmpty()) {
        result.add(new ExpandProperty("definition", def, null, null, null, null, "string"));
        emitted.add("definition");
      }
    }
    if (concept.getAttributes() != null) {
      // Map stored FHIR extension attributes onto standard property codes
      if ((wildcard || requested.contains("label")) && !emitted.contains("label")) {
        final String label = concept.getAttributes().get("fhirLabel");
        if (label != null && !label.isEmpty()) {
          result.add(new ExpandProperty("label", label, null, null, null, null, "string"));
          emitted.add("label");
        }
      }
      if ((wildcard || requested.contains("weight")) && !emitted.contains("weight")) {
        final String weight = concept.getAttributes().get("fhirItemWeight");
        if (weight != null && !weight.isEmpty()) {
          result.add(new ExpandProperty("weight", weight, null, null, null, null, "decimal"));
          emitted.add("weight");
        }
      }
      for (final Map.Entry<String, String> entry : concept.getAttributes().entrySet()) {
        final String key = entry.getKey();
        if (key == null || key.isEmpty() || key.startsWith("_") || key.startsWith("x-")
            || key.startsWith("fhir") || key.contains(":") || key.endsWith("_display")
            || "originalId".equals(key) || "conceptId".equals(key) || "loaded".equals(key)
            || "active".equals(key) || "description".equals(key) || "copyright".equals(key)) {
          continue;
        }
        if (wildcard && propertyTypes != null && !propertyTypes.isEmpty()
            && !propertyTypes.containsKey(key) && !"status".equals(key) && !"inactive".equals(key)
            && !"notSelectable".equals(key) && !"definition".equals(key) && !"order".equals(key)
            && !"label".equals(key) && !"weight".equals(key)) {
          continue;
        }
        if (!wildcard && !requested.contains(key)) {
          continue;
        }
        if (isLoinc && LoincConceptPropertyHelper.isLoincLookupInternalDisplayKey(key)) {
          continue;
        }
        if (emitted.contains(key)) {
          continue;
        }
        final String raw = entry.getValue();
        if (raw == null || raw.isEmpty()) {
          continue;
        }
        final String type = "definition".equals(key) || "label".equals(key) ? "string"
            : ("order".equals(key) || "weight".equals(key) ? "decimal"
                : (propertyTypes != null ? propertyTypes.getOrDefault(key, "code") : "code"));
        // Repeating CodeSystem.concept.property values are joined with U+001F
        for (final String part : raw.split("\u001f", -1)) {
          if (part.isEmpty()) {
            continue;
          }
          // active status is the default; only emit non-active status on
          // expansion contains
          if ("status".equals(key) && "active".equalsIgnoreCase(part)) {
            continue;
          }
          result.add(new ExpandProperty(key, part, null, null, null, null, type));
        }
        emitted.add(key);
      }
    }
    return result;
  }

  /**
   * One expansion contains property.
   */
  public static final class ExpandProperty {

    /** Property code. */
    private final String code;

    /** String value when not a coding. */
    private final String value;

    /** Coding system. */
    private final String codingSystem;

    /** Coding code. */
    private final String codingCode;

    /** Coding display. */
    private final String codingDisplay;

    /** Coding version. */
    private final String codingVersion;

    /**
     * FHIR property type (code, string, integer, boolean, dateTime, decimal,
     * Coding).
     */
    private final String valueType;

    /**
     * Instantiates an {@link ExpandProperty}.
     *
     * @param code the code
     * @param value the string value
     * @param codingSystem the coding system
     * @param codingCode the coding code
     * @param codingDisplay the coding display
     */
    public ExpandProperty(final String code, final String value, final String codingSystem,
        final String codingCode, final String codingDisplay) {
      this(code, value, codingSystem, codingCode, codingDisplay, null,
          codingCode != null && !codingCode.isEmpty() ? "Coding" : "code");
    }

    /**
     * Instantiates an {@link ExpandProperty}.
     *
     * @param code the code
     * @param value the string value
     * @param codingSystem the coding system
     * @param codingCode the coding code
     * @param codingDisplay the coding display
     * @param codingVersion the coding version
     * @param valueType FHIR property type
     */
    public ExpandProperty(final String code, final String value, final String codingSystem,
        final String codingCode, final String codingDisplay, final String codingVersion,
        final String valueType) {
      this.code = code;
      this.value = value;
      this.codingSystem = codingSystem;
      this.codingCode = codingCode;
      this.codingDisplay = codingDisplay;
      this.codingVersion = codingVersion;
      this.valueType = valueType == null || valueType.isEmpty() ? "code" : valueType;
    }

    /**
     * Returns the code.
     *
     * @return the code
     */
    public String getCode() {
      return code;
    }

    /**
     * Returns the value.
     *
     * @return the value
     */
    public String getValue() {
      return value;
    }

    /**
     * Returns the coding system.
     *
     * @return the coding system
     */
    public String getCodingSystem() {
      return codingSystem;
    }

    /**
     * Returns the coding code.
     *
     * @return the coding code
     */
    public String getCodingCode() {
      return codingCode;
    }

    /**
     * Returns the coding display.
     *
     * @return the coding display
     */
    public String getCodingDisplay() {
      return codingDisplay;
    }

    /**
     * Returns the coding version.
     *
     * @return the coding version
     */
    public String getCodingVersion() {
      return codingVersion;
    }

    /**
     * Returns the FHIR value type.
     *
     * @return the value type
     */
    public String getValueType() {
      return valueType;
    }

    /**
     * Whether this property is a coding.
     *
     * @return true if coding
     */
    public boolean isCoding() {
      return "Coding".equalsIgnoreCase(valueType)
          || (codingCode != null && !codingCode.isEmpty() && value == null);
    }
  }

  /**
   * Compare date range.
   *
   * @param d1 the d 1
   * @param d2 the d 2
   * @return true, if successful
   */
  public static boolean compareDateRange(final DateRangeParam d1, final Date d2) {

    // If we've not specified a search term, then we pass through a match
    if (d1 == null) {
      return true;
    }

    // If we've specified a search term but the target element is not populated,
    // that's not a
    // match
    if (d2 == null) {
      return false;
    }

    // Check that date is in range
    return compareDate(d1.getLowerBound(), d2) && compareDate(d1.getUpperBound(), d2);
  }

  /**
   * Compare date.
   *
   * @param d1 the d 1
   * @param d2 the d 2
   * @return true, if successful
   */
  public static boolean compareDate(final DateParam d1, final Date d2) {

    // If we've not specified a search term, then we pass through a match
    if (d1 == null) {
      return true;
    }

    // If we've specified a search term but the target element is not populated,
    // that's not a
    // match
    if (d2 == null) {
      return false;
    }

    // NO prefix is equals
    if (d1.getPrefix() == null) {
      return d1.getValue().equals(d2);
    }
    switch (d1.getPrefix()) {
      case APPROXIMATE: {
        return d1.getValue().equals(d2);
      }
      case ENDS_BEFORE: {
        // doesn't really make sense for a single date
        return d2.compareTo(d1.getValue()) < 0;
      }
      case EQUAL: {
        return d1.getValue().equals(d2);
      }
      case GREATERTHAN: {
        return d2.compareTo(d1.getValue()) > 0;
      }
      case GREATERTHAN_OR_EQUALS: {
        return d2.compareTo(d1.getValue()) >= 0;
      }
      case LESSTHAN: {
        return d2.compareTo(d1.getValue()) < 0;
      }
      case LESSTHAN_OR_EQUALS: {
        return d2.compareTo(d1.getValue()) <= 0;
      }
      case NOT_EQUAL: {
        return !d1.getValue().equals(d2);
      }
      case STARTS_AFTER: {
        // doesn't really make sense for a single date
        return d2.compareTo(d1.getValue()) > 0;
      }
      default:
        break;
    }
    return false;
  }

  /**
   * Compare date.
   *
   * @param d1 the d 1
   * @param d2 the d 2
   * @return true, if successful
   */
  public static boolean compareDate(final DateRangeParam d1, final Date d2) {

    // If we've not specified a search term, then we pass through a match
    if (d1 == null) {
      return true;
    }

    // If we've specified a search term but the target element is not populated,
    // that's not a
    // match
    if (d2 == null) {
      return false;
    }

    // Lower bound
    final DateParam lower = d1.getLowerBound();
    boolean lowerFlag = true;
    // NO prefix is equals
    if (lower == null) {
      lowerFlag = true;
    } else {
      switch (lower.getPrefix()) {
        case APPROXIMATE: {
          return Math.abs(lower.getValue().getTime() - d2.getTime()) < 5000;
        }
        case ENDS_BEFORE: {
          return d2.compareTo(lower.getValue()) < 0;
        }
        case EQUAL: {
          return lower.getValue().equals(d2);
        }
        case GREATERTHAN: {
          return d2.compareTo(lower.getValue()) > 0;
        }
        case GREATERTHAN_OR_EQUALS: {
          return d2.compareTo(lower.getValue()) >= 0;
        }
        case LESSTHAN: {
          return d2.compareTo(lower.getValue()) < 0;
        }
        case LESSTHAN_OR_EQUALS: {
          return d2.compareTo(lower.getValue()) <= 0;
        }
        case NOT_EQUAL: {
          return !lower.getValue().equals(d2);
        }
        case STARTS_AFTER: {
          return d2.compareTo(lower.getValue()) > 0;
        }
        default:
          break;
      }
    }

    // Upper bound
    final DateParam upper = d1.getUpperBound();
    boolean upperFlag = true;
    // NO prefix is equals
    if (upper == null) {
      upperFlag = true;
    } else {
      switch (upper.getPrefix()) {
        case APPROXIMATE: {
          return Math.abs(upper.getValue().getTime() - d2.getTime()) < 5000;
        }
        case ENDS_BEFORE: {
          return d2.compareTo(upper.getValue()) < 0;
        }
        case EQUAL: {
          return upper.getValue().equals(d2);
        }
        case GREATERTHAN: {
          return d2.compareTo(upper.getValue()) > 0;
        }
        case GREATERTHAN_OR_EQUALS: {
          return d2.compareTo(upper.getValue()) >= 0;
        }
        case LESSTHAN: {
          return d2.compareTo(upper.getValue()) < 0;
        }
        case LESSTHAN_OR_EQUALS: {
          return d2.compareTo(upper.getValue()) <= 0;
        }
        case NOT_EQUAL: {
          return !upper.getValue().equals(d2);
        }
        case STARTS_AFTER: {
          return d2.compareTo(upper.getValue()) > 0;
        }
        default:
          break;
      }
    }
    return lowerFlag && upperFlag;
  }

  /**
   * Gets the display map.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @return the display map
   * @throws Exception the exception
   */
  public static Map<String, String> getDisplayMap(final EntityRepositoryService searchService,
    final Terminology terminology) throws Exception {

    final String key =
        terminology.getAbbreviation() + terminology.getPublisher() + terminology.getVersion();

    Map<String, String> map = displayMapCache.get(key);
    if (map != null) {
      return map;
    }
    synchronized (CACHE_FILL_LOCK) {
      map = displayMapCache.get(key);
      if (map != null) {
        return map;
      }
      map = loadDisplayMap(searchService, terminology.getAbbreviation(), terminology.getPublisher(),
          terminology.getVersion());
      displayMapCache.put(key, map);
      return map;
    }
  }

  /**
   * Gets the concept name map (name -> code) and code map (code -> code) for
   * property lookups. Returns a map that allows lookup by both concept name and
   * concept code.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @return the concept map (name -> code, code -> code)
   * @throws Exception the exception
   */
  public static Map<String, String> getConceptNameMap(final EntityRepositoryService searchService,
    final Terminology terminology) throws Exception {

    final String key =
        terminology.getAbbreviation() + terminology.getPublisher() + terminology.getVersion();

    Map<String, String> nameMap = conceptNameMapCache.get(key);
    if (nameMap != null) {
      return nameMap;
    }
    synchronized (CACHE_FILL_LOCK) {
      nameMap = conceptNameMapCache.get(key);
      if (nameMap != null) {
        return nameMap;
      }
      nameMap = new HashMap<>();
      final SearchParameters params = new SearchParameters(
          StringUtility.composeQuery("AND", "active:true",
              StringUtility.escapeKeywordField("terminology", terminology.getAbbreviation()),
              StringUtility.escapeKeywordField("version", terminology.getVersion()),
              StringUtility.escapeKeywordField("publisher", terminology.getPublisher())),
          null, 10000, null, null);
      final ResultList<Concept> concepts =
          searchService.findFields(params, ModelUtility.asList("code", "name"), Concept.class);
      for (final Concept concept : concepts.getItems()) {
        if (concept.getCode() != null) {
          nameMap.put(concept.getCode(), concept.getCode());
          if (concept.getName() != null) {
            nameMap.put(concept.getName(), concept.getCode());
          }
        }
      }
      conceptNameMapCache.put(key, nameMap);
      return nameMap;
    }
  }

  /**
   * Gets the display map.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param publisher the publisher
   * @param version the version
   * @return the display map
   * @throws Exception the exception
   */
  public static Map<String, String> getDisplayMap(final EntityRepositoryService searchService,
    final String terminology, final String publisher, final String version) throws Exception {

    final String key = terminology + publisher + version;

    Map<String, String> map = displayMapCache.get(key);
    if (map != null) {
      return map;
    }
    synchronized (CACHE_FILL_LOCK) {
      map = displayMapCache.get(key);
      if (map != null) {
        return map;
      }
      map = loadDisplayMap(searchService, terminology, publisher, version);
      displayMapCache.put(key, map);
      return map;
    }
  }

  /**
   * Loads display map metadata scoped to terminology when possible.
   *
   * @param searchService the search service
   * @param terminology the abbreviation
   * @param publisher the publisher
   * @param version the version
   * @return code -> name map
   * @throws Exception the exception
   */
  private static Map<String, String> loadDisplayMap(final EntityRepositoryService searchService,
    final String terminology, final String publisher, final String version) throws Exception {

    final Map<String, String> map = new HashMap<>();
    final String modelClause = "((model:concept AND field:attribute) OR "
        + "(model:relationship AND field:additionalType) OR (model:term AND field:type))";
    final String query = StringUtility.composeQuery("AND", "active:true",
        StringUtility.escapeKeywordField("terminology", terminology),
        StringUtility.escapeKeywordField("publisher", publisher),
        StringUtility.escapeKeywordField("version", version), modelClause);
    for (final Metadata metadata : searchService.findAll(query, null, Metadata.class)) {
      map.put(metadata.getCode(), metadata.getName());
    }
    return map;
  }

  /**
   * Gets the normal form.
   *
   * @param concept the concept
   * @param relationships the relationships
   * @param displayMap the display map
   * @param terse the terse
   * @return the normal form
   * @throws IOException Signals that an I/O exception has occurred.
   */
  public static String getNormalForm(final Concept concept,
    final List<ConceptRelationship> relationships, final Map<String, String> displayMap,
    final boolean terse) throws IOException {

    final boolean defined = concept.getDefined();
    final StringBuilder builder = new StringBuilder(defined ? "===" : "<<<");
    if (!terse) {
      builder.append(" ");
    }

    final Map<String, String> terms = terse ? null : new HashMap<>(displayMap);
    final Map<String, List<ConceptRelationship>> groupMap = new HashMap<>();
    for (final ConceptRelationship rel : relationships) {
      if (terms != null && rel.getTo() != null) {
        terms.put(rel.getTo().getCode(), rel.getTo().getName());
      }
      if (rel.getHierarchical() != null && rel.getHierarchical()) {
        continue;
      }
      if (!groupMap.containsKey(rel.getGroup())) {
        groupMap.put(rel.getGroup(), new ArrayList<>());
      }
      groupMap.get(rel.getGroup()).add(rel);
    }
    for (final String parentCode : relationships.stream()
        .filter(r -> r.getHierarchical() != null && r.getHierarchical())
        .map(r -> r.getTo().getCode()).collect(Collectors.toList())) {
      builder.append(getCode(parentCode, terms));
      builder.append(",");
    }
    builder.deleteCharAt(builder.length() - 1);

    if (!groupMap.isEmpty()) {
      builder.append(":");

      for (final Map.Entry<String, List<ConceptRelationship>> group : groupMap.entrySet()) {
        if (!group.getKey().equals("0") && !group.getKey().isEmpty()) {
          builder.append("{");
        }
        for (final ConceptRelationship relationship : group.getValue()) {
          builder.append(getCode(relationship.getAdditionalType().toString(), terms));
          builder.append("=");
          if (relationship.getToValue() != null) {
            builder.append(relationship.getToValue());
          } else {
            builder.append(getCode(relationship.getTo().getCode(), terms));
          }
          builder.append(",");
        }
        builder.deleteCharAt(builder.length() - 1);
        if (!group.getKey().equals("0") && !group.getKey().isEmpty()) {
          builder.append("}");
        }
        builder.append(",");
      }
      builder.deleteCharAt(builder.length() - 1);
    }

    return builder.toString();
  }

  /**
   * Lookup mapsets.
   *
   * @param searchService the search service
   * @return the list
   * @throws Exception the exception
   */
  public static List<Mapset> lookupMapsets(final EntityRepositoryService searchService)
    throws Exception {

    // final String query = "active:true";
    final String query = "*:*";
    List<Mapset> mapsets = mapsetCache.get(query);

    if (mapsets == null) {
      // then do a find on the query
      final SearchParameters params = new SearchParameters(query, null, 2000, null, null);
      final ResultList<Mapset> results = searchService.find(params, Mapset.class);
      mapsets = results.getItems();

      // HOW MANY?
      if (logger.isDebugEnabled()) {
        logger.debug("Found {} mapsets", mapsets.size());
      }
      for (final Mapset mapset : mapsets) {
        if (logger.isDebugEnabled()) {
          logger.debug("Mapset: {}", mapset);
        }
      }

      // then sort the results (just use the natural terminology sort order)
      Collections.sort(mapsets);
      mapsetCache.put(query, mapsets);
    }
    return mapsets;
  }

  /**
   * Resolves the terminology whose contact should appear on a ConceptMap when
   * {@code server.mode=regenstrief}: always the loaded LOINC terminology (same
   * as CodeSystem and ValueSet), not the map source or target.
   *
   * @param searchService the search service
   * @param mapset unused; kept for call-site compatibility
   * @return LOINC terminology for contact, or null when not loaded
   * @throws Exception the exception
   */
  public static Terminology resolveRegenstriefConceptMapContactTerminology(
    final EntityRepositoryService searchService, final Mapset mapset) throws Exception {
    if (searchService == null) {
      return null;
    }
    return findLoincTerminology(searchService);
  }

  /**
   * Finds LOINC terminology (any version) for Regenstrief FHIR contact and
   * LL/LG resolution. Prefers LOINC + Regenstrief Institute; falls back to any
   * terminology whose URI contains {@code loinc.org}.
   *
   * @param searchService the search service
   * @return LOINC terminology or null
   */
  public static Terminology findLoincTerminology(final EntityRepositoryService searchService) {
    try {
      Terminology term = TerminologyUtility.getLatestTerminologyVersion(searchService,
          LoincConstants.LOINC_SYSTEM, LoincConstants.LOINC_PUBLISHER);
      if (term != null) {
        return term;
      }
      term = TerminologyUtility.getLatestTerminologyVersion(searchService,
          LoincConstants.LOINC_SYSTEM, LoincConstants.LOINC_PUBLISHER_ALT);
      if (term != null) {
        return term;
      }
      term = TerminologyUtility.getLatestTerminologyVersion(searchService,
          LoincConstants.LOINC_SYSTEM_ALT, null);
      if (term != null && term.getUri() != null && isLoincUri(term.getUri())) {
        return term;
      }
      final SearchParameters params = new SearchParameters(
          StringUtility.escapeKeywordField("abbreviation", LoincConstants.LOINC_SYSTEM), 50, 0);
      ResultList<Terminology> list = searchService.find(params, Terminology.class);
      List<Terminology> loincTerms = list.getItems().stream()
          .filter(t -> t.getUri() != null && isLoincUri(t.getUri())).toList();
      if (loincTerms.isEmpty()) {
        final SearchParameters lncParams = new SearchParameters(
            StringUtility.escapeKeywordField("abbreviation", LoincConstants.LOINC_SYSTEM_ALT), 50,
            0);
        list = searchService.find(lncParams, Terminology.class);
        loincTerms = list.getItems().stream()
            .filter(t -> t.getUri() != null && isLoincUri(t.getUri())).toList();
      }
      if (loincTerms.isEmpty()) {
        return null;
      }
      return TerminologyUtility.getLatestTerminology(loincTerms);
    } catch (final Exception e) {
      if (logger.isDebugEnabled()) {
        logger.debug("LOINC terminology not found: {}", e.getMessage());
      }
      return null;
    }
  }

  /**
   * Finds LOINC terminology for the given CodeSystem version, or the latest
   * when version is blank.
   *
   * @param searchService the search service
   * @param version LOINC release version (e.g. 2.78), or null/blank for latest
   * @return LOINC terminology or null
   */
  public static Terminology findLoincTerminology(final EntityRepositoryService searchService,
    final String version) {
    if (version == null || version.isBlank()) {
      return findLoincTerminology(searchService);
    }
    try {
      Terminology term = TerminologyUtility.getTerminology(searchService,
          LoincConstants.LOINC_SYSTEM, LoincConstants.LOINC_PUBLISHER, version);
      if (term != null) {
        return term;
      }
      term = TerminologyUtility.getTerminology(searchService, LoincConstants.LOINC_SYSTEM,
          LoincConstants.LOINC_PUBLISHER_ALT, version);
      if (term != null) {
        return term;
      }
      term = TerminologyUtility.getTerminology(searchService, LoincConstants.LOINC_SYSTEM_ALT,
          LoincConstants.LOINC_PUBLISHER, version);
      if (term != null && term.getUri() != null && isLoincUri(term.getUri())) {
        return term;
      }
      term = TerminologyUtility.getTerminology(searchService, LoincConstants.LOINC_SYSTEM_ALT,
          LoincConstants.LOINC_PUBLISHER_ALT, version);
      if (term != null && term.getUri() != null && isLoincUri(term.getUri())) {
        return term;
      }
      final SearchParameters params = new SearchParameters(StringUtility.composeQuery("AND",
          StringUtility.escapeKeywordField("abbreviation", LoincConstants.LOINC_SYSTEM),
          StringUtility.escapeKeywordField("version", version)), 50, 0);
      ResultList<Terminology> list = searchService.find(params, Terminology.class);
      List<Terminology> loincTerms = list.getItems().stream()
          .filter(t -> t.getUri() != null && isLoincUri(t.getUri())).toList();
      if (loincTerms.isEmpty()) {
        final SearchParameters lncParams = new SearchParameters(StringUtility.composeQuery("AND",
            StringUtility.escapeKeywordField("abbreviation", LoincConstants.LOINC_SYSTEM_ALT),
            StringUtility.escapeKeywordField("version", version)), 50, 0);
        list = searchService.find(lncParams, Terminology.class);
        loincTerms = list.getItems().stream()
            .filter(t -> t.getUri() != null && isLoincUri(t.getUri())).toList();
      }
      if (loincTerms.isEmpty()) {
        return null;
      }
      return loincTerms.get(0);
    } catch (final Exception e) {
      if (logger.isDebugEnabled()) {
        logger.debug("LOINC terminology version {} not found: {}", version, e.getMessage());
      }
      return null;
    }
  }

  /**
   * True when the URI is the LOINC code system or a LOINC sub-path.
   *
   * @param uri the URI
   * @return true for LOINC URIs
   */
  private static boolean isLoincUri(final String uri) {
    if (uri == null) {
      return false;
    }
    final String normalized = uri.toLowerCase(Locale.ROOT);
    return normalized.equals(LoincConstants.LOINC_URI)
        || normalized.startsWith(LoincConstants.LOINC_URI + "/")
        || normalized.equals("https://loinc.org") || normalized.startsWith("https://loinc.org/");
  }

  /**
   * Gets the code.
   *
   * @param code the code
   * @param terms the terms
   * @return the code
   */
  private static String getCode(final String code, final Map<String, String> terms) {
    if (terms != null) {
      return format("%s|%s|", code, terms.get(code));
    } else {
      return code;
    }
  }

  /**
   * Clear caches. Used only for testing and after terminology load/delete.
   */
  public static void clearCaches() {
    terminologyCache = new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);
    allTerminologiesCache = new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);
    mapsetCache = new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);
    codeSystemUriCache = new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);
    displayMapCache = new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);
    conceptNameMapCache = new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);
    systemVersionTerminologyCache = new TimerCache<>(CACHE_SIZE, CACHE_TTL_MS);
    CodeSystemLookupCache.clear();
    ValueSetExpandCache.clear();
    ValueSetSearchCache.clear();
    ConceptMapGetCache.clear();
    QuestionnaireSearchHelper.clearCaches();
  }
}
