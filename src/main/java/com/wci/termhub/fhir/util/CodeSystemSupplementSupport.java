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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import tools.jackson.databind.JsonNode;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ConceptPropertyValueCoding;
import com.wci.termhub.model.Definition;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.SubsetMember;
import com.wci.termhub.model.Term;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.StringUtility;
import com.wci.termhub.util.TerminologyUtility;
import com.wci.termhub.util.ThreadLocalMapper;

/**
 * Resolves and merges FHIR CodeSystem supplements for expand / lookup /
 * validate.
 */
public final class CodeSystemSupplementSupport {

  /** valueset-supplement extension URL. */
  public static final String VALUESET_SUPPLEMENT_EXT =
      "http://hl7.org/fhir/StructureDefinition/valueset-supplement";

  /**
   * Instantiates a new code system supplement support.
   */
  private CodeSystemSupplementSupport() {
    // n/a
  }

  /**
   * Canonical parts: url and optional version.
   */
  public static final class Canonical {
    /** URL. */
    private final String url;

    /** Version (may be null). */
    private final String version;

    /**
     * Instantiates a {@link Canonical}.
     *
     * @param url the url
     * @param version the version
     */
    public Canonical(final String url, final String version) {
      this.url = url;
      this.version = version;
    }

    /**
     * Gets the url.
     *
     * @return the url
     */
    public String getUrl() {
      return url;
    }

    /**
     * Gets the version.
     *
     * @return the version
     */
    public String getVersion() {
      return version;
    }

    /**
     * To echo.
     *
     * @return uri or uri|version
     */
    public String toEcho() {
      if (version == null || version.isEmpty()) {
        return url;
      }
      return url + "|" + version;
    }
  }

  /**
   * Parses a FHIR canonical (url or url|version).
   *
   * @param canonical the canonical
   * @return parts or null
   */
  public static Canonical parseCanonical(final String canonical) {
    if (canonical == null || canonical.isEmpty()) {
      return null;
    }
    final int pipe = canonical.indexOf('|');
    if (pipe < 0) {
      return new Canonical(canonical, null);
    }
    final String url = canonical.substring(0, pipe);
    final String version = canonical.substring(pipe + 1);
    return new Canonical(url, version.isEmpty() ? null : version);
  }

  /**
   * Finds a loaded terminology by canonical URL (and optional version).
   *
   * @param service the service
   * @param canonical the canonical
   * @return terminology or null
   * @throws Exception on error
   */
  public static Terminology findTerminology(final EntityRepositoryService service,
    final String canonical) throws Exception {
    final Canonical parts = parseCanonical(canonical);
    if (parts == null || StringUtility.isEmpty(parts.getUrl())) {
      return null;
    }
    final SearchParameters params = new SearchParameters();
    if (parts.getVersion() == null || parts.getVersion().isEmpty()) {
      params.setQuery("uri:" + StringUtility.escapeQuery(parts.getUrl()));
    } else {
      params.setQuery(
          StringUtility.composeQuery("AND", "uri:" + StringUtility.escapeQuery(parts.getUrl()),
              "version:" + StringUtility.escapeQuery(parts.getVersion())));
    }
    final ResultList<Terminology> list = service.find(params, Terminology.class);
    if (list.getItems().isEmpty()) {
      return null;
    }
    if (parts.getVersion() != null) {
      for (final Terminology t : list.getItems()) {
        if (parts.getVersion().equals(t.getVersion())) {
          return t;
        }
      }
    }
    return list.getItems().get(0);
  }

  /**
   * Finds all loaded, non-supplement terminologies matching a supplement's
   * target canonical (url or url|version).
   *
   * @param service the service
   * @param canonical the CodeSystem.supplements canonical
   * @return matching base terminologies (empty if none)
   * @throws Exception on error
   */
  public static List<Terminology> findBaseTerminologies(final EntityRepositoryService service,
    final String canonical) throws Exception {
    final List<Terminology> result = new ArrayList<>();
    final Canonical parts = parseCanonical(canonical);
    if (parts == null || StringUtility.isEmpty(parts.getUrl())) {
      return result;
    }
    final SearchParameters params = new SearchParameters();
    if (parts.getVersion() == null) {
      params.setQuery("uri:" + StringUtility.escapeQuery(parts.getUrl()));
    } else {
      params.setQuery(
          StringUtility.composeQuery("AND", "uri:" + StringUtility.escapeQuery(parts.getUrl()),
              "version:" + StringUtility.escapeQuery(parts.getVersion())));
    }
    params.setLimit(1000);
    final ResultList<Terminology> list = service.find(params, Terminology.class);
    for (final Terminology terminology : list.getItems()) {
      if (!parts.getUrl().equals(terminology.getUri())) {
        continue;
      }
      if (terminology.getAttributes() != null
          && ("supplement".equals(terminology.getAttributes().get("fhirContent"))
              || "false".equals(terminology.getAttributes().get("loaded")))) {
        continue;
      }
      result.add(terminology);
    }
    return result;
  }

  /**
   * Collects valueset-supplement canonicals from stored Subset extension JSON.
   *
   * @param extensionJson stored fhirExtension JSON array
   * @return ordered unique canonicals
   */
  public static List<String> supplementsFromExtensionJson(final String extensionJson) {
    final List<String> result = new ArrayList<>();
    if (StringUtility.isEmpty(extensionJson)) {
      return result;
    }
    try {
      final JsonNode root = ThreadLocalMapper.get().readTree(extensionJson);
      if (!root.isArray()) {
        return result;
      }
      for (final JsonNode ext : root) {
        if (VALUESET_SUPPLEMENT_EXT.equals(ext.path("url").asString()) && ext.has("valueCanonical")
            && !ext.path("valueCanonical").asString("").isEmpty()) {
          result.add(ext.path("valueCanonical").asString());
        }
      }
    } catch (final Exception e) {
      // ignore malformed
    }
    return result;
  }

  /**
   * Resolves requested supplements; missing or base-version-mismatched ones
   * leave null entries.
   *
   * @param service the service
   * @param requestedCanonicals useSupplement + valueset-supplement + global
   *          lang packs
   * @param baseUri CodeSystem URL being supplemented (may be null to skip
   *          compatibility check)
   * @param baseVersion CodeSystem version being supplemented (may be null)
   * @return ordered terminologies (null where not found / incompatible)
   * @throws Exception on error
   */
  public static List<Terminology> resolveSupplements(final EntityRepositoryService service,
    final List<String> requestedCanonicals, final String baseUri, final String baseVersion)
    throws Exception {
    final List<Terminology> resolved = new ArrayList<>();
    if (requestedCanonicals == null) {
      return resolved;
    }
    // Prefer versioned canonicals over unversioned for the same URL
    final Set<String> versionedUrls = new LinkedHashSet<>();
    for (final String canonical : requestedCanonicals) {
      final Canonical parts = parseCanonical(canonical);
      if (parts != null && parts.getVersion() != null && !parts.getVersion().isEmpty()) {
        versionedUrls.add(parts.getUrl());
      }
    }
    final Set<String> seen = new LinkedHashSet<>();
    for (final String canonical : requestedCanonicals) {
      if (canonical == null || canonical.isEmpty() || !seen.add(canonical)) {
        continue;
      }
      final Canonical parts = parseCanonical(canonical);
      if (parts != null && (parts.getVersion() == null || parts.getVersion().isEmpty())
          && versionedUrls.contains(parts.getUrl())) {
        continue;
      }
      final Terminology found = findTerminology(service, canonical);
      if (found != null && baseUri != null && !supplementsBase(found, baseUri, baseVersion)) {
        resolved.add(null);
      } else {
        resolved.add(found);
      }
    }
    return resolved;
  }

  /**
   * Whether a supplement CodeSystem targets the given base URL/version.
   *
   * @param supplement the supplement terminology
   * @param baseUri base CodeSystem URL
   * @param baseVersion base CodeSystem version (may be null)
   * @return true when compatible
   */
  public static boolean supplementsBase(final Terminology supplement, final String baseUri,
    final String baseVersion) {
    if (supplement == null || baseUri == null || baseUri.isEmpty()) {
      return true;
    }
    if (supplement.getAttributes() == null) {
      return true;
    }
    final String target = supplement.getAttributes().get("fhirSupplements");
    if (target == null || target.isEmpty()) {
      return true;
    }
    final Canonical parts = parseCanonical(target);
    if (parts == null || parts.getUrl() == null || !baseUri.equals(parts.getUrl())) {
      return false;
    }
    if (parts.getVersion() != null && !parts.getVersion().isEmpty() && baseVersion != null
        && !baseVersion.isEmpty() && !parts.getVersion().equals(baseVersion)) {
      return false;
    }
    return true;
  }

  /**
   * Finds global language-pack supplements for a base CodeSystem and appends
   * their canonicals.
   *
   * @param service the service
   * @param baseUri base CodeSystem URL
   * @param baseVersion base CodeSystem version
   * @param requested mutable list of requested supplement canonicals
   * @throws Exception on error
   */
  public static void addGlobalLangPackCanonicals(final EntityRepositoryService service,
    final String baseUri, final String baseVersion, final List<String> requested) throws Exception {
    addGlobalSupplementCanonicals(service, baseUri, baseVersion, "lang-pack", requested);
  }

  /**
   * Finds global extension-codes supplements for a base CodeSystem and appends
   * their canonicals.
   *
   * @param service the service
   * @param baseUri base CodeSystem URL
   * @param baseVersion base CodeSystem version
   * @param requested mutable list of requested supplement canonicals
   * @throws Exception on error
   */
  public static void addGlobalExtensionCodesCanonicals(final EntityRepositoryService service,
    final String baseUri, final String baseVersion, final List<String> requested) throws Exception {
    addGlobalSupplementCanonicals(service, baseUri, baseVersion, "extension-codes", requested);
  }

  /**
   * Finds global supplements of a given type for a base CodeSystem and appends
   * canonicals.
   *
   * @param service the service
   * @param baseUri base CodeSystem URL
   * @param baseVersion base CodeSystem version
   * @param supplementType codesystem-supplement-type value
   * @param requested mutable list of requested supplement canonicals
   * @throws Exception on error
   */
  public static void addGlobalSupplementCanonicals(final EntityRepositoryService service,
    final String baseUri, final String baseVersion, final String supplementType,
    final List<String> requested) throws Exception {
    if (service == null || baseUri == null || baseUri.isEmpty() || requested == null
        || supplementType == null || supplementType.isEmpty()) {
      return;
    }
    final SearchParameters params = new SearchParameters();
    params.setQuery("attributes.fhirSupplementGlobal:true");
    params.setLimit(1000);
    final ResultList<Terminology> list = service.find(params, Terminology.class);
    if (list == null || list.getItems() == null) {
      return;
    }
    final Set<String> already = new LinkedHashSet<>(requested);
    for (final Terminology pack : list.getItems()) {
      if (pack == null || pack.getAttributes() == null) {
        continue;
      }
      if (!"true".equalsIgnoreCase(pack.getAttributes().get("fhirSupplementGlobal"))) {
        continue;
      }
      if (!supplementType.equals(pack.getAttributes().get("fhirSupplementType"))) {
        continue;
      }
      if (!supplementsBase(pack, baseUri, baseVersion)) {
        continue;
      }
      final String echo = toUsedSupplementEcho(pack);
      if (echo != null && already.add(echo)) {
        requested.add(echo);
      }
    }
  }

  /**
   * Finds all loaded supplements targeting a base CodeSystem.
   *
   * @param service the service
   * @param baseUri base CodeSystem URL
   * @param baseVersion base CodeSystem version
   * @return supplement terminologies (empty if none)
   * @throws Exception on error
   */
  public static List<Terminology> findLoadedSupplements(final EntityRepositoryService service,
    final String baseUri, final String baseVersion) throws Exception {
    final List<Terminology> result = new ArrayList<>();
    if (service == null || baseUri == null || baseUri.isEmpty()) {
      return result;
    }
    final SearchParameters params = new SearchParameters();
    params.setQuery("attributes.fhirContent:supplement");
    params.setLimit(1000);
    final ResultList<Terminology> list = service.find(params, Terminology.class);
    if (list == null || list.getItems() == null) {
      return result;
    }
    for (final Terminology supplement : list.getItems()) {
      if (supplement == null || supplement.getAttributes() == null
          || !"supplement".equals(supplement.getAttributes().get("fhirContent"))
          || StringUtility.isEmpty(supplement.getAttributes().get("fhirSupplements"))
          || "false".equals(supplement.getAttributes().get("loaded"))) {
        continue;
      }
      if (supplementsBase(supplement, baseUri, baseVersion)) {
        result.add(supplement);
      }
    }
    return result;
  }

  /**
   * Appends canonicals of all loaded supplements targeting a base CodeSystem.
   *
   * @param service the service
   * @param baseUri base CodeSystem URL
   * @param baseVersion base CodeSystem version
   * @param requested mutable list of requested supplement canonicals
   * @throws Exception on error
   */
  public static void addLoadedSupplementCanonicals(final EntityRepositoryService service,
    final String baseUri, final String baseVersion, final List<String> requested) throws Exception {
    if (requested == null) {
      return;
    }
    final Set<String> already = new LinkedHashSet<>(requested);
    for (final Terminology supplement : findLoadedSupplements(service, baseUri, baseVersion)) {
      final String echo = toUsedSupplementEcho(supplement);
      if (echo != null && already.add(echo)) {
        requested.add(echo);
      }
    }
  }

  /**
   * Returns the concept with designations, properties and attributes from all
   * loaded supplements of its terminology merged in.
   *
   * @param service the service
   * @param terminology the base terminology
   * @param concept the base concept
   * @return merged concept, or {@code concept} when no supplement applies
   * @throws Exception on error
   */
  public static Concept applyLoadedSupplements(final EntityRepositoryService service,
    final Terminology terminology, final Concept concept) throws Exception {
    if (terminology == null || concept == null || concept.getCode() == null) {
      return concept;
    }
    Concept merged = concept;
    for (final Terminology supplement : findLoadedSupplements(service, terminology.getUri(),
        terminology.getVersion())) {
      final Concept overlay = TerminologyUtility.getConcept(service, supplement, concept.getCode());
      if (overlay != null) {
        merged = mergeConcept(merged, overlay, toUsedSupplementEcho(supplement));
      }
    }
    return merged;
  }

  /**
   * Default display for a code in a reserved code space, or null if not
   * reserved.
   *
   * @param terminology base terminology
   * @param code the code
   * @return default display or null
   */
  public static String reservedCodeDefaultDisplay(final Terminology terminology,
    final String code) {
    if (terminology == null || terminology.getAttributes() == null || code == null) {
      return null;
    }
    final String spaces = terminology.getAttributes().get("fhirReservedCodeSpaces");
    if (spaces == null || spaces.isEmpty()) {
      return null;
    }
    for (final String line : spaces.split("\n")) {
      if (line == null || line.isEmpty()) {
        continue;
      }
      final int tab = line.indexOf('\t');
      final String pattern = tab < 0 ? line : line.substring(0, tab);
      final String display = tab < 0 ? "User-assigned" : line.substring(tab + 1);
      try {
        if (code.matches(pattern)) {
          return display == null || display.isEmpty() ? "User-assigned" : display;
        }
      } catch (final Exception e) {
        // invalid pattern — skip
      }
    }
    return null;
  }

  /**
   * Whether the terminology defines any reserved code spaces.
   *
   * @param terminology the terminology
   * @return true when reserved spaces are configured
   */
  public static boolean hasReservedCodeSpaces(final Terminology terminology) {
    return terminology != null && terminology.getAttributes() != null
        && terminology.getAttributes().get("fhirReservedCodeSpaces") != null
        && !terminology.getAttributes().get("fhirReservedCodeSpaces").isEmpty();
  }

  /**
   * Builds a synthetic concept for a reserved/extension code.
   *
   * @param code the code
   * @param display display name
   * @param terminology base terminology
   * @return concept
   */
  public static Concept syntheticReservedConcept(final String code, final String display,
    final Terminology terminology) {
    final Concept concept = new Concept();
    concept.setCode(code);
    concept.setName(display == null || display.isEmpty() ? "User-assigned" : display);
    concept.setActive(true);
    if (terminology != null) {
      concept.setTerminology(terminology.getAbbreviation());
      concept.setPublisher(terminology.getPublisher());
      concept.setVersion(terminology.getVersion());
    }
    return concept;
  }

  /**
   * Echo string for a resolved supplement terminology.
   *
   * @param terminology the terminology
   * @return uri|version
   */
  public static String toUsedSupplementEcho(final Terminology terminology) {
    if (terminology == null || terminology.getUri() == null) {
      return null;
    }
    final String version = terminology.getVersion();
    if (version == null || version.isEmpty()) {
      return terminology.getUri();
    }
    return terminology.getUri() + "|" + version;
  }

  /**
   * Loads supplement concepts keyed by code.
   *
   * @param service the service
   * @param supplements resolved supplements
   * @return code → merged supplement concept overlays (later supplements win)
   * @throws Exception on error
   */
  public static Map<String, Concept> loadSupplementConceptsByCode(
    final EntityRepositoryService service, final List<Terminology> supplements) throws Exception {
    final Map<String, Concept> byCode = new LinkedHashMap<>();
    if (supplements == null) {
      return byCode;
    }
    for (final Terminology supplement : supplements) {
      if (supplement == null) {
        continue;
      }
      final List<Concept> concepts =
          service.findAll(TerminologyUtility.getTerminologyQuery(supplement.getAbbreviation(),
              supplement.getPublisher(), supplement.getVersion()), null, Concept.class);
      final String echo = toUsedSupplementEcho(supplement);
      for (final Concept concept : concepts) {
        if (concept.getCode() == null) {
          continue;
        }
        final Concept existing = byCode.get(concept.getCode());
        if (existing == null) {
          byCode.put(concept.getCode(), concept);
        } else {
          byCode.put(concept.getCode(), mergeConcept(existing, concept, echo));
        }
      }
    }
    return byCode;
  }

  /**
   * Returns a copy of {@code base} with supplement attributes/terms/properties
   * merged in.
   *
   * @param base base concept
   * @param supplement overlay (may be null)
   * @return merged concept
   */
  public static Concept mergeConcept(final Concept base, final Concept supplement) {
    return mergeConcept(base, supplement, null);
  }

  /**
   * Returns a copy of {@code base} with supplement attributes/terms/properties
   * merged in.
   *
   * @param base base concept
   * @param supplement overlay (may be null)
   * @param supplementEcho used-supplement canonical to stamp on designations
   * @return merged concept
   */
  public static Concept mergeConcept(final Concept base, final Concept supplement,
    final String supplementEcho) {
    if (base == null) {
      return null;
    }
    if (supplement == null) {
      return base;
    }
    // Concept copy/setName normalize and reject null names (common for
    // designation-only supplements)
    final boolean blankBaseName = base.getName() == null || base.getName().isEmpty();
    if (blankBaseName && base.getName() == null) {
      base.setName("");
    }
    // blankBaseName: leave empty string on copy; Concept.setName(null) NPEs
    final Concept merged = new Concept(base);
    if (supplement.getAttributes() != null) {
      for (final Map.Entry<String, String> entry : supplement.getAttributes().entrySet()) {
        final String key = entry.getKey();
        if (key == null || key.isEmpty() || "originalId".equals(key) || "conceptId".equals(key)
            || "loaded".equals(key)) {
          continue;
        }
        if (entry.getValue() != null && !entry.getValue().isEmpty()) {
          merged.getAttributes().put(key, entry.getValue());
        }
      }
    }
    // Supplement concept.display is a valid alternate display (often
    // language-neutral)
    if (supplement.getName() != null && !supplement.getName().isEmpty()) {
      final boolean baseHadName =
          !blankBaseName && merged.getName() != null && !merged.getName().isEmpty();
      final boolean reservedUndefined =
          "true".equals(merged.getAttributes().get("fhirReservedUndefined"));
      if (!baseHadName || reservedUndefined) {
        merged.setName(supplement.getName());
        if (supplementEcho != null && !supplementEcho.isEmpty()) {
          merged.getAttributes().put("supplementSource", supplementEcho);
        }
        if (reservedUndefined) {
          merged.getAttributes().remove("fhirReservedUndefined");
        }
      } else if (!supplement.getName().equals(merged.getName())) {
        // Supplement concept.display without a language is language-neutral
        // (not en-preferred)
        final Term displayTerm = new Term();
        displayTerm.setName(supplement.getName());
        displayTerm.setType("synonym");
        displayTerm.setLocaleMap(new LinkedHashMap<>());
        if (supplementEcho != null && !supplementEcho.isEmpty()) {
          displayTerm.getAttributes().put("supplementSource", supplementEcho);
        }
        merged.getTerms().add(displayTerm);
      } else if (supplementEcho != null && !supplementEcho.isEmpty()
          && (merged.getAttributes().get("supplementSource") == null
              || merged.getAttributes().get("supplementSource").isEmpty())) {
        // Preferred display originates from the supplement (e.g. reserved
        // extension code)
        merged.getAttributes().put("supplementSource", supplementEcho);
      }
    }
    if (supplement.getTerms() != null && !supplement.getTerms().isEmpty()) {
      for (final Term term : supplement.getTerms()) {
        final Term copy = new Term(term);
        if (copy.getLocaleMap() == null) {
          copy.setLocaleMap(new LinkedHashMap<>());
        }
        if (supplementEcho != null && !supplementEcho.isEmpty()) {
          copy.getAttributes().put("supplementSource", supplementEcho);
        }
        merged.getTerms().add(copy);
      }
    }
    if (supplement.getFhirPropertyCodings() != null) {
      for (final ConceptPropertyValueCoding coding : supplement.getFhirPropertyCodings()) {
        merged.getFhirPropertyCodings().add(coding);
      }
    }
    if (supplement.getDefinitions() != null && !supplement.getDefinitions().isEmpty()
        && (merged.getDefinitions() == null || merged.getDefinitions().isEmpty())) {
      for (final Definition def : supplement.getDefinitions()) {
        merged.getDefinitions().add(def);
      }
    }
    return merged;
  }

  /**
   * Applies ValueSet compose.include.concept overlays (label, order, weight,
   * rendering, deprecated, concept-definition, designations) onto a concept
   * copy.
   *
   * @param concept base or already-merged concept
   * @param composeJson stored fhirCompose JSON
   * @return concept with overlays; also fills {@code containsExtensions}
   *         out-param style via return attributes using reserved keys
   */
  public static Concept applyComposeConceptOverlays(final Concept concept,
    final String composeJson) {
    if (concept == null || concept.getCode() == null || StringUtility.isEmpty(composeJson)) {
      return concept;
    }
    try {
      final JsonNode compose = ThreadLocalMapper.get().readTree(composeJson);
      final JsonNode includes = compose.path("include");
      if (!includes.isArray()) {
        return concept;
      }
      JsonNode match = null;
      for (final JsonNode include : includes) {
        final JsonNode concepts = include.path("concept");
        if (!concepts.isArray()) {
          continue;
        }
        for (final JsonNode c : concepts) {
          if (concept.getCode().equals(c.path("code").asString())) {
            match = c;
            break;
          }
        }
        if (match != null) {
          break;
        }
      }
      if (match == null) {
        return concept;
      }
      final Concept overlaid = new Concept(concept);
      final JsonNode extensions = match.path("extension");
      if (extensions.isArray()) {
        for (final JsonNode ext : extensions) {
          final String url = ext.path("url").asString("");
          if (url.endsWith("/valueset-label") && ext.has("valueString")) {
            overlaid.getAttributes().put("fhirLabel", ext.path("valueString").asString());
          } else if (url.endsWith("/valueset-conceptOrder") || url.endsWith("/conceptOrder")) {
            if (ext.has("valueInteger")) {
              overlaid.getAttributes().put("order", ext.path("valueInteger").asString());
            } else if (ext.has("valueDecimal")) {
              overlaid.getAttributes().put("order", ext.path("valueDecimal").asString());
            }
          } else if (url.endsWith("/itemWeight")) {
            if (ext.has("valueDecimal")) {
              overlaid.getAttributes().put("fhirItemWeight", ext.path("valueDecimal").asString());
            } else if (ext.has("valueInteger")) {
              overlaid.getAttributes().put("fhirItemWeight", ext.path("valueInteger").asString());
            }
          } else if (url.endsWith("/rendering-style") && ext.has("valueString")) {
            overlaid.getAttributes().put("fhirRenderingStyle", ext.path("valueString").asString());
          } else if (url.endsWith("/rendering-xhtml") && ext.has("valueString")) {
            overlaid.getAttributes().put("fhirRenderingXhtml", ext.path("valueString").asString());
          } else if (url.endsWith("/valueset-deprecated")
              && (ext.path("valueBoolean").asBoolean(false)
                  || "true".equalsIgnoreCase(ext.path("valueCode").asString()))) {
            overlaid.getAttributes().put("fhirValuesetDeprecated", "true");
            if (!ext.has("valueBoolean")) {
              overlaid.getAttributes().put("fhirValuesetDeprecatedAsCode", "true");
            }
          } else if (url.endsWith("/structuredefinition-standards-status")
              && ext.has("valueCode")) {
            overlaid.getAttributes().put("fhirStandardsStatus", ext.path("valueCode").asString());
          } else if (url.endsWith("/valueset-concept-definition") && ext.has("valueString")) {
            overlaid.getAttributes().put("fhirValuesetConceptDefinition",
                ext.path("valueString").asString());
          }
        }
      }
      final JsonNode designations = match.path("designation");
      if (designations.isArray()) {
        for (final JsonNode d : designations) {
          final Term term = new Term();
          term.setName(d.path("value").asString());
          term.setActive(true);
          final String language = d.path("language").asString(null);
          if (language != null && !language.isEmpty()) {
            term.getLocaleMap().put(language, true);
          }
          if (d.has("use") && d.path("use").has("code")) {
            term.setType(d.path("use").path("code").asString());
          } else {
            term.setType("synonym");
          }
          final JsonNode dexts = d.path("extension");
          if (dexts.isArray()) {
            for (final JsonNode dext : dexts) {
              final String durl = dext.path("url").asString("");
              if (durl.endsWith("/coding-sctdescid") && dext.has("valueId")) {
                term.getAttributes().put("sctdescid", dext.path("valueId").asString());
              } else if (durl.endsWith("/structuredefinition-standards-status")
                  && dext.has("valueCode")) {
                term.getAttributes().put("standardsStatus", dext.path("valueCode").asString());
              }
            }
          }
          overlaid.getTerms().add(term);
        }
      }
      return overlaid;
    } catch (final Exception e) {
      return concept;
    }
  }

  /**
   * Applies ValueSet compose.include.concept overlays onto a subset member's
   * attributes (label, order, weight, rendering, deprecated,
   * concept-definition).
   *
   * @param member subset member
   * @param composeJson stored fhirCompose JSON
   */
  public static void applyComposeOverlaysToMember(final SubsetMember member,
    final String composeJson) {
    if (member == null || member.getCode() == null || StringUtility.isEmpty(composeJson)) {
      return;
    }
    final Concept base = new Concept();
    base.setCode(member.getCode());
    if (member.getAttributes() != null) {
      base.getAttributes().putAll(member.getAttributes());
    }
    final Concept overlaid = applyComposeConceptOverlays(base, composeJson);
    if (overlaid == null || overlaid.getAttributes() == null
        || overlaid.getAttributes().isEmpty()) {
      return;
    }
    if (member.getAttributes() == null) {
      member.setAttributes(new HashMap<>());
    }
    for (final Map.Entry<String, String> entry : overlaid.getAttributes().entrySet()) {
      if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isEmpty()) {
        continue;
      }
      member.getAttributes().put(entry.getKey(), entry.getValue());
    }
  }

  /**
   * Merges property type/uri maps from supplement terminologies into the base
   * maps.
   *
   * @param types mutable types
   * @param uris mutable uris
   * @param supplements supplements
   */
  public static void mergePropertyMetadata(final Map<String, String> types,
    final Map<String, String> uris, final List<Terminology> supplements) {
    if (supplements == null) {
      return;
    }
    for (final Terminology t : supplements) {
      if (t == null || t.getAttributes() == null) {
        continue;
      }
      for (final Map.Entry<String, String> entry : t.getAttributes().entrySet()) {
        final String key = entry.getKey();
        if (key != null && key.startsWith("fhirPropType:") && entry.getValue() != null) {
          types.putIfAbsent(key.substring("fhirPropType:".length()), entry.getValue());
        }
        if (key != null && key.startsWith("fhirPropUri:") && entry.getValue() != null) {
          uris.putIfAbsent(key.substring("fhirPropUri:".length()), entry.getValue());
        }
      }
    }
  }
}
