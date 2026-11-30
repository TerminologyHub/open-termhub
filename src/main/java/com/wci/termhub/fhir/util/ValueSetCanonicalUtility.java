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

import com.wci.termhub.util.StringUtility;

/**
 * Version-neutral helpers for ValueSet/CodeSystem canonical URLs and version
 * constraints.
 */
public final class ValueSetCanonicalUtility {

  /**
   * Instantiates a new value set canonical utility.
   */
  private ValueSetCanonicalUtility() {
    // n/a
  }

  /**
   * Builds a canonical uri|version string.
   *
   * @param uri the uri
   * @param version the version
   * @return the canonical
   */
  public static String canonical(final String uri, final String version) {
    return uri == null ? null : uri + (StringUtility.isEmpty(version) ? "" : "|" + version);
  }

  /**
   * Strips the |version suffix from a canonical URL.
   *
   * @param canonical the canonical
   * @return the url without version
   */
  public static String stripCanonicalVersion(final String canonical) {
    if (canonical == null) {
      return null;
    }
    final int pipe = canonical.indexOf('|');
    return pipe < 0 ? canonical : canonical.substring(0, pipe);
  }

  /**
   * Returns the version part of a canonical URL, or null if absent.
   *
   * @param canonical the canonical
   * @return the version part
   */
  public static String canonicalVersionPart(final String canonical) {
    if (canonical == null) {
      return null;
    }
    final int pipe = canonical.indexOf('|');
    if (pipe < 0 || pipe >= canonical.length() - 1) {
      return null;
    }
    return canonical.substring(pipe + 1);
  }

  /**
   * Compares two version strings lexicographically with nulls first.
   *
   * @param left the left version
   * @param right the right version
   * @return compare result
   */
  public static int compareVersions(final String left, final String right) {
    if (left == null) {
      return right == null ? 0 : -1;
    }
    if (right == null) {
      return 1;
    }
    return left.compareTo(right);
  }

  /**
   * Whether a concrete code-system version satisfies a compose/request version
   * constraint. Supports exact match and FHIR semver wildcards such as
   * {@code 1.x.x}.
   *
   * @param constraint the version constraint
   * @param actual the actual version
   * @return true if the actual version matches the constraint
   */
  public static boolean versionMatches(final String constraint, final String actual) {
    if (constraint == null || constraint.isEmpty()) {
      return true;
    }
    if (actual == null) {
      return false;
    }
    if (constraint.equals(actual)) {
      return true;
    }
    if (!constraint.contains("x") && !constraint.contains("X") && !constraint.contains("*")) {
      return false;
    }
    final String[] want = constraint.split("\\.");
    final String[] have = actual.split("\\.");
    final int n = Math.max(want.length, have.length);
    for (int i = 0; i < n; i++) {
      final String w = i < want.length ? want[i] : "x";
      final String h = i < have.length ? have[i] : "0";
      if ("x".equalsIgnoreCase(w) || "*".equals(w)) {
        continue;
      }
      if (!w.equals(h)) {
        return false;
      }
    }
    return true;
  }

  /**
   * Strips fhir_vs ecl/isa/refset suffixes and |version from a ValueSet URL.
   *
   * @param url the url
   * @return the base url
   */
  public static String getBaseUrl(final String url) {
    if (url == null) {
      return null;
    }
    final String withoutVersion = stripCanonicalVersion(url);
    return withoutVersion.replaceFirst("=(ecl|isa|refset)/.+", "");
  }
}
