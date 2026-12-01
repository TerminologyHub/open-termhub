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

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.UriType;
import org.hl7.fhir.r4.model.ValueSet;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionComponent;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionParameterComponent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.wci.termhub.fhir.rest.r4.FhirUtilityR4;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.fhir.util.ValueSetCanonicalUtility;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Request-scoped ThreadLocal state for ValueSet expand/validate operations.
 */
@Component
public class ValueSetOperationContextR4 {

  /** The logger. */
  @SuppressWarnings("unused")
  private static Logger logger = LoggerFactory.getLogger(ValueSetOperationContextR4.class);

  /** Request-scoped displayLanguage raw value (param or Accept-Language). */
  static final ThreadLocal<String> DISPLAY_LANGUAGE_RAW = new ThreadLocal<>();

  /** When true, validate ValueSet membership only (skip CS/display checks). */
  static final ThreadLocal<Boolean> MEMBERSHIP_ONLY = new ThreadLocal<>();

  /**
   * When false, display mismatches are errors; otherwise warnings with
   * result=true.
   */
  static final ThreadLocal<Boolean> LENIENT_DISPLAY = new ThreadLocal<>();

  /**
   * Request-scoped CodeSystem.language for preferred display / designations.
   */
  static final ThreadLocal<String> CODE_SYSTEM_LANGUAGE = new ThreadLocal<>();

  /** Request-scoped designation language filter (from designation param). */
  static final ThreadLocal<Set<String>> DESIGNATION_FILTER = new ThreadLocal<>();

  /** Request-scoped raw designation parameters for echoing. */
  static final ThreadLocal<List<StringType>> DESIGNATION_RAW = new ThreadLocal<>();

  /** Request-scoped default-valueset-version map (url -> version). */
  static final ThreadLocal<Map<String, String>> DEFAULT_VALUESET_VERSION =
      ThreadLocal.withInitial(LinkedHashMap::new);

  /** Request-scoped raw default-valueset-version parameters for echoing. */
  static final ThreadLocal<List<CanonicalType>> DEFAULT_VALUESET_VERSION_RAW = new ThreadLocal<>();

  /** Request-scoped system-version defaults (uri -> version constraint). */
  static final ThreadLocal<Map<String, String>> SYSTEM_VERSION =
      ThreadLocal.withInitial(LinkedHashMap::new);

  /**
   * Request-scoped force-system-version overrides (uri -> version constraint).
   */
  static final ThreadLocal<Map<String, String>> FORCE_SYSTEM_VERSION =
      ThreadLocal.withInitial(LinkedHashMap::new);

  /**
   * Request-scoped check-system-version constraints (uri -> version
   * constraint).
   */
  static final ThreadLocal<Map<String, String>> CHECK_SYSTEM_VERSION =
      ThreadLocal.withInitial(LinkedHashMap::new);

  /** Raw system-version params for expansion echoing. */
  static final ThreadLocal<List<CanonicalType>> SYSTEM_VERSION_RAW = new ThreadLocal<>();

  /** Raw force-system-version params for expansion echoing. */
  static final ThreadLocal<List<CanonicalType>> FORCE_SYSTEM_VERSION_RAW = new ThreadLocal<>();

  /** Raw check-system-version params for expansion echoing. */
  static final ThreadLocal<List<CanonicalType>> CHECK_SYSTEM_VERSION_RAW = new ThreadLocal<>();

  /**
   * Whether system-version/check were applied to a versionless include this
   * request.
   */
  static final ThreadLocal<Boolean> SYSTEM_VERSION_DEFAULTS_APPLIED =
      ThreadLocal.withInitial(() -> Boolean.FALSE);

  /** True when the client sent an expand count parameter. */
  static final ThreadLocal<Boolean> COUNT_PRESENT = new ThreadLocal<>();

  /** True when the client sent an expand offset parameter. */
  static final ThreadLocal<Boolean> OFFSET_PRESENT = new ThreadLocal<>();

  /**
   * Instantiates a new value set operation context.
   */
  public ValueSetOperationContextR4() {
    // n/a
  }

  /**
   * Should echo expand count.
   *
   * @param count the count
   * @return true, if successful
   */
  public boolean shouldEchoExpandCount(final int count) {
    // Echo whenever the client sent count (including 100 / 2000).
    if (Boolean.TRUE.equals(COUNT_PRESENT.get())) {
      return true;
    }
    // Legacy paths without the flag: skip defaults / "all"
    return count != 100 && count != Integer.MAX_VALUE && count != 2000;
  }

  /**
   * Should echo expand offset.
   *
   * @param offset the offset
   * @return true, if successful
   */
  public boolean shouldEchoExpandOffset(final int offset) {
    return Boolean.TRUE.equals(OFFSET_PRESENT.get()) || offset != 0;
  }

  /**
   * Resolve display language raw.
   *
   * @param request the request
   * @param displayLanguage the display language
   * @return the string
   */
  public String resolveDisplayLanguageRaw(final HttpServletRequest request,
    final List<CodeType> displayLanguage) {
    if (displayLanguage != null && !displayLanguage.isEmpty()) {
      return displayLanguage.stream().filter(c -> c != null && c.getValue() != null)
          .map(CodeType::getValue).collect(Collectors.joining(","));
    }
    if (request == null) {
      return null;
    }
    final String accept = request.getHeader("Accept-Language");
    return accept == null || accept.isEmpty() ? null : accept;
  }

  /**
   * Resolve display language raw.
   *
   * @param request the request
   * @param displayLanguage the display language
   * @return the string
   */
  public String resolveDisplayLanguageRaw(final HttpServletRequest request,
    final Set<CodeType> displayLanguage) {
    if (displayLanguage != null && !displayLanguage.isEmpty()) {
      return displayLanguage.stream().filter(c -> c != null && c.getValue() != null)
          .map(CodeType::getValue).collect(Collectors.joining(","));
    }
    if (request == null) {
      return null;
    }
    final String accept = request.getHeader("Accept-Language");
    return accept == null || accept.isEmpty() ? null : accept;
  }

  /**
   * To display language set.
   *
   * @param raw the raw
   * @return the sets the
   */
  public Set<String> toDisplayLanguageSet(final String raw) {
    if (raw == null || raw.isEmpty()) {
      return null;
    }
    final List<String> tags = FhirUtility.parseLanguageTags(raw);
    return tags.isEmpty() ? null : new LinkedHashSet<>(tags);
  }

  /**
   * Sets the default value set versions.
   *
   * @param defaults the new default value set versions
   */
  public void setDefaultValueSetVersions(final List<CanonicalType> defaults) {
    final Map<String, String> map = new LinkedHashMap<>();
    if (defaults != null) {
      for (final CanonicalType canonical : defaults) {
        if (canonical == null || canonical.getValue() == null || canonical.getValue().isEmpty()) {
          continue;
        }
        final String value = canonical.getValue();
        final int pipe = value.indexOf('|');
        if (pipe > 0 && pipe < value.length() - 1) {
          map.put(value.substring(0, pipe), value.substring(pipe + 1));
        }
      }
    }
    DEFAULT_VALUESET_VERSION.set(map);
    DEFAULT_VALUESET_VERSION_RAW.set(defaults);
  }

  /**
   * Clear default value set versions.
   */
  public void clearDefaultValueSetVersions() {
    DEFAULT_VALUESET_VERSION.remove();
    DEFAULT_VALUESET_VERSION_RAW.remove();
  }

  /**
   * Sets the system version params.
   *
   * @param systemVersion the system version
   * @param forceSystemVersion the force system version
   * @param checkSystemVersion the check system version
   */
  public void setSystemVersionParams(final List<CanonicalType> systemVersion,
    final List<CanonicalType> forceSystemVersion, final List<CanonicalType> checkSystemVersion) {
    SYSTEM_VERSION.set(parseSystemVersionMap(systemVersion));
    FORCE_SYSTEM_VERSION.set(parseSystemVersionMap(forceSystemVersion));
    CHECK_SYSTEM_VERSION.set(parseSystemVersionMap(checkSystemVersion));
    SYSTEM_VERSION_RAW.set(systemVersion);
    FORCE_SYSTEM_VERSION_RAW.set(forceSystemVersion);
    CHECK_SYSTEM_VERSION_RAW.set(checkSystemVersion);
  }

  /**
   * Clear system version params.
   */
  public void clearSystemVersionParams() {
    SYSTEM_VERSION.remove();
    FORCE_SYSTEM_VERSION.remove();
    CHECK_SYSTEM_VERSION.remove();
    SYSTEM_VERSION_RAW.remove();
    FORCE_SYSTEM_VERSION_RAW.remove();
    CHECK_SYSTEM_VERSION_RAW.remove();
    SYSTEM_VERSION_DEFAULTS_APPLIED.remove();
  }

  /**
   * Checks for system version params.
   *
   * @return true, if successful
   */
  public boolean hasSystemVersionParams() {
    return !mapEmpty(SYSTEM_VERSION.get()) || !mapEmpty(FORCE_SYSTEM_VERSION.get())
        || !mapEmpty(CHECK_SYSTEM_VERSION.get());
  }

  /**
   * Map empty.
   *
   * @param map the map
   * @return true, if successful
   */
  public boolean mapEmpty(final Map<String, String> map) {
    return map == null || map.isEmpty();
  }

  /**
   * System version params cache key.
   *
   * @return the string
   */
  public String systemVersionParamsCacheKey() {
    return "sysVer=" + mapCacheKey(SYSTEM_VERSION.get()) + "|forceSysVer="
        + mapCacheKey(FORCE_SYSTEM_VERSION.get()) + "|checkSysVer="
        + mapCacheKey(CHECK_SYSTEM_VERSION.get());
  }

  /**
   * Map cache key.
   *
   * @param map the map
   * @return the string
   */
  private String mapCacheKey(final Map<String, String> map) {
    if (map == null || map.isEmpty()) {
      return "";
    }
    return map.entrySet().stream().map(e -> e.getKey() + "|" + e.getValue())
        .collect(Collectors.joining(","));
  }

  /**
   * Parses the system version map.
   *
   * @param values the values
   * @return the map
   */
  private Map<String, String> parseSystemVersionMap(final List<CanonicalType> values) {
    final Map<String, String> map = new LinkedHashMap<>();
    if (values == null) {
      return map;
    }
    for (final CanonicalType value : values) {
      if (value == null || value.getValue() == null || value.getValue().isEmpty()) {
        continue;
      }
      final String raw = value.getValue();
      final int pipe = raw.indexOf('|');
      if (pipe > 0 && pipe < raw.length() - 1) {
        map.put(raw.substring(0, pipe), raw.substring(pipe + 1));
      }
    }
    return map;
  }

  /**
   * Echo system version parameters.
   *
   * @param expansion the expansion
   */
  public void echoSystemVersionParameters(final ValueSetExpansionComponent expansion) {
    if (expansion == null) {
      return;
    }
    final boolean defaultsApplied = Boolean.TRUE.equals(SYSTEM_VERSION_DEFAULTS_APPLIED.get());
    if (defaultsApplied) {
      echoCanonicalList(expansion, "system-version", SYSTEM_VERSION_RAW.get());
      echoCanonicalList(expansion, "check-system-version", CHECK_SYSTEM_VERSION_RAW.get());
    }
    echoCanonicalList(expansion, "force-system-version", FORCE_SYSTEM_VERSION_RAW.get());
  }

  /**
   * Echo canonical list.
   *
   * @param expansion the expansion
   * @param name the name
   * @param values the values
   */
  private void echoCanonicalList(final ValueSetExpansionComponent expansion, final String name,
    final List<CanonicalType> values) {
    if (values == null) {
      return;
    }
    for (final CanonicalType value : values) {
      if (value == null || value.getValue() == null || value.getValue().isEmpty()) {
        continue;
      }
      expansion.addParameter(new ValueSetExpansionParameterComponent().setName(name)
          .setValue(new UriType(value.getValue())));
    }
  }

  /**
   * Normalize used code system.
   *
   * @param used the used
   * @return the string
   */
  public String normalizeUsedCodeSystem(final String used) {
    if (used == null) {
      return null;
    }
    final int pipe = used.indexOf('|');
    if (pipe < 0) {
      return used;
    }
    final String version = used.substring(pipe + 1);
    if (version.isEmpty() || "null".equals(version)) {
      return used.substring(0, pipe);
    }
    return used;
  }

  /**
   * Effective compose system version.
   *
   * @param system the system
   * @param includeVersion the include version
   * @return the string
   */
  public String effectiveComposeSystemVersion(final String system, final String includeVersion) {
    if (system == null) {
      return includeVersion;
    }
    final Map<String, String> force = FORCE_SYSTEM_VERSION.get();
    if (force != null && force.containsKey(system)) {
      return force.get(system);
    }
    if (includeVersion != null && !includeVersion.isEmpty()) {
      return includeVersion;
    }
    final Map<String, String> defaults = SYSTEM_VERSION.get();
    if (defaults != null && defaults.containsKey(system)) {
      SYSTEM_VERSION_DEFAULTS_APPLIED.set(Boolean.TRUE);
      return defaults.get(system);
    }
    // Versionless include: check-system-version also selects the CS version to
    // expand
    final Map<String, String> check = CHECK_SYSTEM_VERSION.get();
    if (check != null && check.containsKey(system)) {
      SYSTEM_VERSION_DEFAULTS_APPLIED.set(Boolean.TRUE);
      return check.get(system);
    }
    return null;
  }

  /**
   * Assert check system version.
   *
   * @param system the system
   * @param actualVersion the actual version
   */
  public void assertCheckSystemVersion(final String system, final String actualVersion) {
    if (system == null || actualVersion == null) {
      return;
    }
    final Map<String, String> check = CHECK_SYSTEM_VERSION.get();
    if (check == null || !check.containsKey(system)) {
      return;
    }
    final String required = check.get(system);
    if (!ValueSetCanonicalUtility.versionMatches(required, actualVersion)) {
      throw FhirUtilityR4.txIssue(
          "The version '" + actualVersion + "' is not allowed for system '" + system
              + "': required to be '" + required + "' by a version-check parameter",
          IssueType.EXCEPTION, "version-error", HttpServletResponse.SC_BAD_REQUEST, null);
    }
  }

  /**
   * Lookup default value set version.
   *
   * @param url the url
   * @return the string
   */
  public String lookupDefaultValueSetVersion(final String url) {
    if (url == null || url.isEmpty()) {
      return null;
    }
    final Map<String, String> defaults = DEFAULT_VALUESET_VERSION.get();
    if (defaults == null || defaults.isEmpty()) {
      return null;
    }
    return defaults.get(url);
  }

  /**
   * Apply default value set version.
   *
   * @param canonical the canonical
   * @return the string
   */
  public String applyDefaultValueSetVersion(final String canonical) {
    if (canonical == null || canonical.isEmpty() || canonical.contains("|")
        || canonical.startsWith("#")) {
      return canonical;
    }
    final String pinned = lookupDefaultValueSetVersion(canonical);
    if (pinned == null || pinned.isEmpty()) {
      return canonical;
    }
    return canonical + "|" + pinned;
  }

  /**
   * Default value set version cache key.
   *
   * @return the string
   */
  public String defaultValueSetVersionCacheKey() {
    final Map<String, String> defaults = DEFAULT_VALUESET_VERSION.get();
    if (defaults == null || defaults.isEmpty()) {
      return "";
    }
    return defaults.entrySet().stream().map(e -> e.getKey() + "|" + e.getValue())
        .collect(Collectors.joining(","));
  }

  /**
   * Echo default value set version parameters.
   *
   * @param expansion the expansion
   */
  public void echoDefaultValueSetVersionParameters(final ValueSetExpansionComponent expansion) {
    if (expansion == null) {
      return;
    }
    final List<CanonicalType> raw = DEFAULT_VALUESET_VERSION_RAW.get();
    if (raw == null) {
      return;
    }
    for (final CanonicalType canonical : raw) {
      if (canonical == null || canonical.getValue() == null || canonical.getValue().isEmpty()) {
        continue;
      }
      expansion.addParameter(new ValueSetExpansionParameterComponent()
          .setName("default-valueset-version").setValue(new UriType(canonical.getValue())));
    }
  }

  /**
   * Echo display language parameter.
   *
   * @param vs the vs
   * @param raw the raw
   */
  public void echoDisplayLanguageParameter(final ValueSet vs, final String raw) {
    if (vs == null || !vs.hasExpansion() || raw == null || raw.isEmpty()) {
      return;
    }
    final boolean present = vs.getExpansion().getParameter().stream()
        .anyMatch(p -> p != null && "displayLanguage".equals(p.getName()));
    if (present) {
      return;
    }
    vs.getExpansion().getParameter().add(0, new ValueSetExpansionParameterComponent()
        .setName("displayLanguage").setValue(new CodeType(raw)));
  }

  /**
   * To designation language filter.
   *
   * @param designation the designation
   * @return the sets the
   */
  public Set<String> toDesignationLanguageFilter(final List<StringType> designation) {
    if (designation == null || designation.isEmpty()) {
      return null;
    }
    final Set<String> langs = new LinkedHashSet<>();
    for (final StringType value : designation) {
      if (value == null || value.getValue() == null) {
        continue;
      }
      final String raw = value.getValue();
      // urn:ietf:bcp:47|es or bare es
      final int sep = raw.lastIndexOf('|');
      final String tag = sep >= 0 ? raw.substring(sep + 1) : raw;
      if (!tag.isEmpty()) {
        langs.add(tag);
      }
    }
    return langs.isEmpty() ? null : langs;
  }

  /**
   * Echo designation parameters.
   *
   * @param vs the vs
   * @param designation the designation
   */
  public void echoDesignationParameters(final ValueSet vs, final List<StringType> designation) {
    if (vs == null || !vs.hasExpansion() || designation == null) {
      return;
    }
    int index = 0;
    for (final StringType value : designation) {
      if (value == null || value.getValue() == null || value.getValue().isEmpty()) {
        continue;
      }
      vs.getExpansion().getParameter().add(index++, new ValueSetExpansionParameterComponent()
          .setName("designation").setValue(new StringType(value.getValue())));
    }
  }

}
