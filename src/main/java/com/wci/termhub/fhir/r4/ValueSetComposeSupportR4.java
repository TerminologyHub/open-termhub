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

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.apache.commons.io.FileUtils;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.UriType;
import org.hl7.fhir.r4.model.ValueSet;
import org.hl7.fhir.r4.model.ValueSet.ConceptReferenceComponent;
import org.hl7.fhir.r4.model.ValueSet.ConceptSetComponent;
import org.hl7.fhir.r4.model.ValueSet.ConceptSetFilterComponent;
import org.hl7.fhir.r4.model.ValueSet.ValueSetComposeComponent;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionComponent;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionContainsComponent;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionParameterComponent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.fhir.rest.r4.FhirUtilityR4;
import com.wci.termhub.fhir.util.CodeSystemSupplementSupport;
import com.wci.termhub.fhir.util.FHIRServerResponseException;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.fhir.util.ValueSetCanonicalUtility;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.SearchParameters;
import com.wci.termhub.model.Subset;
import com.wci.termhub.model.SubsetMember;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.model.TerminologyRef;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.StringUtility;
import com.wci.termhub.util.TerminologyUtility;
import com.wci.termhub.util.ThreadLocalMapper;
import com.wci.termhub.util.ValueSetLoaderUtil;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.param.UriParam;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Compose membership, version pinning, imports, and circular-ref helpers for
 * ValueSet operations.
 */
@Component
public class ValueSetComposeSupportR4 {

  /** The logger. */
  private static Logger logger = LoggerFactory.getLogger(ValueSetComposeSupportR4.class);

  /** The operation context. */
  @Autowired
  private ValueSetOperationContextR4 operationContext;

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /** The expand support. */
  @Autowired
  private ObjectProvider<ValueSetExpandSupportR4> expandSupport;

  /** The validate support. */
  @Autowired
  private ObjectProvider<ValueSetValidateSupportR4> validateSupport;

  /**
   * Compose expansion boolean.
   *
   * @param valueSet the value set
   * @param name the name
   * @return the optional
   */
  public Optional<Boolean> composeExpansionBoolean(final ValueSet valueSet, final String name) {
    if (valueSet == null || !valueSet.hasCompose()) {
      return Optional.empty();
    }
    for (final Extension extension : valueSet.getCompose().getExtension()) {
      if (!"http://hl7.org/fhir/StructureDefinition/valueset-expansion-parameter"
          .equals(extension.getUrl())) {
        continue;
      }
      final Extension nameExtension = extension.getExtensionByUrl("name");
      final Extension valueExtension = extension.getExtensionByUrl("value");
      if (nameExtension != null && valueExtension != null && nameExtension.getValue() != null
          && name.equals(nameExtension.getValue().primitiveValue())
          && valueExtension.getValue() != null) {
        return Optional.of(Boolean.valueOf(valueExtension.getValue().primitiveValue()));
      }
    }
    return Optional.empty();
  }

  /**
   * Checks for versioned whole system exclude.
   *
   * @param valueSet the value set
   * @return true, if successful
   */
  public boolean hasVersionedWholeSystemExclude(final ValueSet valueSet) {
    if (valueSet == null || !valueSet.hasCompose()) {
      return false;
    }
    return valueSet.getCompose().getExclude().stream()
        .anyMatch(exclude -> exclude.hasSystem() && exclude.hasVersion() && !exclude.hasConcept()
            && !exclude.hasFilter() && !exclude.hasValueSet());
  }

  /**
   * All includes versioned.
   *
   * @param valueSet the value set
   * @return true, if successful
   */
  public boolean allIncludesVersioned(final ValueSet valueSet) {
    return valueSet != null && valueSet.hasCompose() && valueSet.getCompose().hasInclude()
        && valueSet.getCompose().getInclude().stream().allMatch(ConceptSetComponent::hasVersion);
  }

  /**
   * Compose has hierarchy filter.
   *
   * @param vs the vs
   * @return true, if successful
   */
  public boolean composeHasHierarchyFilter(final ValueSet vs) {
    for (final ConceptSetComponent include : vs.getCompose().getInclude()) {
      for (final ConceptSetFilterComponent filter : include.getFilter()) {
        final String op = filter.getOp() == null ? null : filter.getOp().toCode();
        if ("is-a".equals(op) || "descendent-of".equals(op) || "child-of".equals(op)
            || "is-not-a".equals(op)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Whether compose uses system/filter includes that carry CodeSystem
   * hierarchy.
   *
   * @param vs the value set
   * @return true if nesting may apply
   */
  public boolean composeSupportsHierarchy(final ValueSet vs) {
    if (vs == null || !vs.hasCompose() || !vs.getCompose().hasInclude()) {
      return false;
    }
    for (final ConceptSetComponent include : vs.getCompose().getInclude()) {
      // Whole-system includes expand the CS tree and may be nested
      if (include.hasSystem() && !include.hasConcept() && !include.hasValueSet()
          && (!include.hasFilter() || include.getFilter().isEmpty())) {
        return true;
      }
      if (!include.hasFilter() || include.getFilter().isEmpty()) {
        continue;
      }
      for (final ConceptSetFilterComponent filter : include.getFilter()) {
        final String op = filter.getOp() == null ? null : filter.getOp().toCode();
        if ("is-a".equals(op) || "descendent-of".equals(op) || "child-of".equals(op)
            || "is-not-a".equals(op)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Whether a subset member is inactive for activeOnly / compose.inactive
   * filtering.
   *
   * @param member the member
   * @return true if inactive
   */
  public boolean isInactiveSubsetMember(final SubsetMember member) {
    if (member.getAttributes() != null) {
      final String status = member.getAttributes().get("status");
      // deprecated remains eligible under activeOnly (FHIR activeOnly =
      // inactive/retired)
      if ("deprecated".equalsIgnoreCase(status)) {
        return false;
      }
      if ("retired".equalsIgnoreCase(status) || "inactive".equalsIgnoreCase(status)) {
        return true;
      }
    }
    return Boolean.FALSE.equals(member.getCodeActive());
  }

  /**
   * Compose code system versions.
   *
   * @param subset the subset
   * @param systemUri the system uri
   * @return the sets the
   */
  public Set<String> composeCodeSystemVersions(final Subset subset, final String systemUri) {
    final Set<String> versions = new HashSet<>();
    if (subset == null || subset.getAttributes() == null) {
      return versions;
    }
    final String composeJson = subset.getAttributes().get(Subset.Attributes.fhirCompose.name());
    if (StringUtility.isEmpty(composeJson)) {
      return versions;
    }
    try {
      final JsonNode compose = ThreadLocalMapper.get().readTree(composeJson);
      for (final String section : List.of("include", "exclude")) {
        for (final JsonNode item : compose.path(section)) {
          if (systemUri.equals(item.path("system").asString()) && item.hasNonNull("version")) {
            versions.add(item.get("version").asString());
          }
        }
      }
    } catch (final Exception e) {
      return versions;
    }
    return versions;
  }

  /**
   * Echo used value sets from compose.
   *
   * @param expansion the expansion
   * @param loadedSubset the loaded subset
   */
  public void echoUsedValueSetsFromCompose(final ValueSetExpansionComponent expansion,
    final Subset loadedSubset) {
    if (loadedSubset == null || loadedSubset.getAttributes() == null) {
      return;
    }
    final String composeJson =
        loadedSubset.getAttributes().get(Subset.Attributes.fhirCompose.name());
    if (StringUtility.isEmpty(composeJson)) {
      return;
    }
    try {
      final JsonNode compose = ThreadLocalMapper.get().readTree(composeJson);
      final Set<String> seen = new LinkedHashSet<>();
      for (final String section : List.of("include", "exclude")) {
        final JsonNode arr = compose.path(section);
        if (!arr.isArray()) {
          continue;
        }
        for (final JsonNode item : arr) {
          final JsonNode valueSets = item.path("valueSet");
          if (!valueSets.isArray()) {
            continue;
          }
          for (final JsonNode vsRef : valueSets) {
            final String raw = vsRef.asString(null);
            if (raw == null || raw.isEmpty() || raw.startsWith("#")) {
              continue;
            }
            String echo = raw;
            if (!echo.contains("|")) {
              final String pinned = operationContext.lookupDefaultValueSetVersion(echo);
              if (pinned != null && !pinned.isEmpty()) {
                echo = echo + "|" + pinned;
              } else if (echo.startsWith("http://hl7.org/fhir/ValueSet/administrative-gender")) {
                echo = echo
                    + resolveFhirCoreVersionSuffix("http://hl7.org/fhir/administrative-gender");
              } else {
                final String version = resolveLoadedValueSetVersion(echo);
                if (version != null && !version.isEmpty() && !"0".equals(version)) {
                  echo = echo + "|" + version;
                }
              }
            }
            if (seen.add(echo)) {
              expansion.addParameter(new ValueSetExpansionParameterComponent()
                  .setName("used-valueset").setValue(new UriType(echo)));
            }
          }
        }
      }
    } catch (final Exception e) {
      // ignore malformed compose
    }
  }

  /**
   * Resolve loaded value set version.
   *
   * @param url the url
   * @return the string
   */
  public String resolveLoadedValueSetVersion(final String url) {
    try {
      final List<Subset> matches = findLoadedValueSetSubsets(null, new UriParam(url));
      if (matches == null || matches.isEmpty()) {
        return null;
      }
      return matches.stream()
          .max(Comparator
              .comparing((final Subset s) -> s.getVersion() == null ? "" : s.getVersion()))
          .map(Subset::getVersion).orElse(null);
    } catch (final Exception e) {
      return null;
    }
  }

  /**
   * Checks for imported value set.
   *
   * @param valueSet the value set
   * @return true, if successful
   */
  public boolean hasImportedValueSet(final ValueSet valueSet) {
    if (valueSet == null || !valueSet.hasCompose()) {
      return false;
    }
    return valueSet.getCompose().getInclude().stream()
        .anyMatch(include -> include.hasValueSet() && !include.getValueSet().isEmpty());
  }

  /**
   * First unresolved compose.include.valueSet canonical, or null when all
   * resolve.
   *
   * @param valueSet the value set view
   * @return missing canonical or null
   */
  public String findUnresolvedImportCanonical(final ValueSet valueSet) {
    if (valueSet == null || !valueSet.hasCompose()) {
      return null;
    }
    final Set<String> seen = new HashSet<>();
    return findUnresolvedImportCanonical(valueSet, seen);
  }

  /**
   * Find unresolved import canonical.
   *
   * @param valueSet the value set
   * @param seen the seen
   * @return the string
   */
  public String findUnresolvedImportCanonical(final ValueSet valueSet, final Set<String> seen) {
    if (valueSet == null || !valueSet.hasCompose()) {
      return null;
    }
    for (final ConceptSetComponent include : valueSet.getCompose().getInclude()) {
      if (include == null || !include.hasValueSet()) {
        continue;
      }
      for (final CanonicalType canonical : include.getValueSet()) {
        if (canonical == null || canonical.getValue() == null || canonical.getValue().isEmpty()) {
          continue;
        }
        final String key = operationContext.applyDefaultValueSetVersion(canonical.getValue());
        if (!seen.add(key)) {
          continue;
        }
        final Subset nested = findSubsetByCanonical(key);
        if (nested == null) {
          return key;
        }
        try {
          final ValueSet nestedView = FhirUtilityR4.toR4ValueSet(nested,
              new ArrayList<SubsetMember>(), false, searchService);
          final String deeper = findUnresolvedImportCanonical(nestedView, seen);
          if (deeper != null) {
            return deeper;
          }
        } catch (final Exception e) {
          return key;
        }
      }
    }
    return null;
  }

  /**
   * Checks if is code in imported value sets.
   *
   * @param valueSet the value set
   * @param systemUri the system uri
   * @param code the code
   * @param caseSensitive the case sensitive
   * @param seen the seen
   * @return true, if is code in imported value sets
   */
  public boolean isCodeInImportedValueSets(final ValueSet valueSet, final String systemUri,
    final String code, final boolean caseSensitive, final Set<String> seen) {
    if (valueSet == null || !valueSet.hasCompose() || code == null) {
      return false;
    }
    for (final ConceptSetComponent include : valueSet.getCompose().getInclude()) {
      if (include == null || !include.hasValueSet()) {
        continue;
      }
      for (final CanonicalType canonical : include.getValueSet()) {
        if (canonical == null || canonical.getValue() == null || canonical.getValue().isEmpty()) {
          continue;
        }
        final String key = operationContext.applyDefaultValueSetVersion(canonical.getValue());
        if (!seen.add(key)) {
          continue;
        }
        final Subset nested = findSubsetByCanonical(key);
        if (nested == null) {
          continue;
        }
        try {
          for (final SubsetMember member : findSubsetMembersForSubset(nested)) {
            if (member.getCode() == null) {
              continue;
            }
            final boolean codeMatch = caseSensitive ? member.getCode().equals(code)
                : member.getCode().equalsIgnoreCase(code);
            if (!codeMatch) {
              continue;
            }
            if (systemUri == null || systemUri.isEmpty()) {
              return true;
            }
            final String memberSystem =
                member.getAttributes() == null ? null : member.getAttributes().get("fhirSystem");
            if (memberSystem == null || memberSystem.isEmpty() || systemUri.equals(memberSystem)
                || (nested.getAttributes() != null
                    && systemUri.equals(nested.getAttributes().get("fhirIncludesUri")))) {
              return true;
            }
          }
          final ValueSet nestedView = FhirUtilityR4.toR4ValueSet(nested,
              new ArrayList<SubsetMember>(), false, searchService);
          if (hasImportedValueSet(nestedView)
              && isCodeInImportedValueSets(nestedView, systemUri, code, caseSensitive, seen)) {
            return true;
          }
        } catch (final Exception e) {
          logger.debug("Unable to resolve imported ValueSet membership for {}", key, e);
        }
      }
    }
    return false;
  }

  /**
   * Find terminology by canonical.
   *
   * @param canonical the canonical
   * @return the terminology
   */
  public Terminology findTerminologyByCanonical(final String canonical) {
    if (canonical == null) {
      return null;
    }
    final String[] parts = canonical.split("\\|", 2);
    try {
      for (final Terminology terminology : FhirUtility.lookupTerminologies(searchService)) {
        if (parts[0].equals(terminology.getUri())
            && (parts.length == 1 || parts[1].equals(terminology.getVersion()))) {
          return terminology;
        }
      }
    } catch (final Exception e) {
      logger.debug("Unable to resolve CodeSystem {}", canonical, e);
    }
    return null;
  }

  /**
   * Find subset by canonical.
   *
   * @param canonical the canonical
   * @return the subset
   */
  public Subset findSubsetByCanonical(final String canonical) {
    if (canonical == null) {
      return null;
    }
    final String[] parts = canonical.split("\\|", 2);
    try {
      final List<Subset> matches = new ArrayList<>();
      for (final Subset subset : findLoadedValueSetSubsets(null, new UriParam(parts[0]))) {
        if (parts.length == 1 || parts[1].equals(subset.getVersion())) {
          matches.add(subset);
        }
      }
      if (matches.isEmpty()) {
        return null;
      }
      if (parts.length > 1 || matches.size() == 1) {
        return matches.get(0);
      }
      // versionless: prefer highest version string
      return matches.stream()
          .max(Comparator
              .comparing((final Subset s) -> s.getVersion() == null ? "" : s.getVersion()))
          .orElse(matches.get(0));
    } catch (final Exception e) {
      logger.debug("Unable to resolve ValueSet {}", canonical, e);
    }
    return null;
  }

  /**
   * Resolves the compose/expansion system URI for a loaded subset.
   *
   * @param subset the subset
   * @param terminology the terminology
   * @return system URI
   */
  public String resolveLoadedSubsetSystemUri(final Subset subset, final Terminology terminology) {
    if (subset.getAttributes() != null) {
      final String includesUri = subset.getAttributes().get("fhirIncludesUri");
      if (includesUri != null && !includesUri.isEmpty()) {
        return includesUri;
      }
      final String composeJson = subset.getAttributes().get(Subset.Attributes.fhirCompose.name());
      if (!StringUtility.isEmpty(composeJson)) {
        try {
          final JsonNode compose = ThreadLocalMapper.get().readTree(composeJson);
          for (final JsonNode include : compose.path("include")) {
            final String system = include.path("system").asString(null);
            if (system != null && !system.isEmpty()) {
              return system;
            }
          }
        } catch (final Exception e) {
          // ignore malformed compose
        }
      }
    }
    return terminology == null ? null : terminology.getUri();
  }

  /**
   * Recursively collects concepts for an inline ValueSet compose (contained +
   * remote imports).
   *
   * @param root outermost ValueSet (for contained resolution)
   * @param current ValueSet being expanded
   * @param contained contained ValueSets by id
   * @param members collected concepts keyed by system|code
   * @param usedValueSets used-valueset URIs
   * @param usedCodeSystems used-codesystem URIs
   * @param stack cycle detection stack of ValueSet keys
   * @param activeOnly whether to skip inactive
   * @throws Exception on error / circular reference
   */
  public void collectComposeMembers(final ValueSet root, final ValueSet current,
    final Map<String, ValueSet> contained, final LinkedHashMap<String, Concept> members,
    final LinkedHashSet<String> usedValueSets, final LinkedHashSet<String> usedCodeSystems,
    final LinkedHashSet<String> stack, final boolean activeOnly) throws Exception {
    final String key = current.getId() != null ? current.getId() : (current.getUrl() != null
        ? current.getUrl() : Integer.toHexString(System.identityHashCode(current)));
    if (stack.contains(key)) {
      throw FhirUtilityR4.txIssue("Circular ValueSet reference involving " + key,
          IssueType.PROCESSING, "vs-invalid", HttpServletResponse.SC_BAD_REQUEST, null);
    }
    stack.add(key);
    final boolean versionsMatch = composeVersionsMatch(root);
    if (!current.hasCompose()) {
      stack.remove(key);
      return;
    }
    for (final ConceptSetComponent include : current.getCompose().getInclude()) {
      if (include.hasValueSet()) {
        // Ecosystem tests treat multiple valueSet refs in one include as
        // intersection
        final List<LinkedHashMap<String, Concept>> sets = new ArrayList<>();
        for (final CanonicalType vsRef : include.getValueSet()) {
          final String ref = vsRef.getValue();
          if (ref == null) {
            continue;
          }
          final LinkedHashMap<String, Concept> one = new LinkedHashMap<>();
          if (ref.startsWith("#")) {
            final ValueSet nested = contained.get(ref.substring(1));
            if (nested == null) {
              throw FhirUtilityR4.exception("Contained ValueSet not found = " + ref,
                  IssueType.NOTFOUND, HttpServletResponse.SC_BAD_REQUEST);
            }
            collectComposeMembers(root, nested, contained, one, usedValueSets, usedCodeSystems,
                stack, activeOnly);
          } else {
            final String url = ref.contains("|") ? ref.substring(0, ref.indexOf('|')) : ref;
            String vsVer = ref.contains("|") ? ref.substring(ref.indexOf('|') + 1) : null;
            final boolean pinnedByDefault;
            if (vsVer == null || vsVer.isEmpty()) {
              final String pinned = operationContext.lookupDefaultValueSetVersion(url);
              pinnedByDefault = pinned != null && !pinned.isEmpty();
              vsVer = pinned;
            } else {
              pinnedByDefault = false;
            }
            ValueSet loaded = null;
            try {
              loaded = expandSupport.getObject().getExpandedValueSet(null, new UriType(url),
                  vsVer == null || vsVer.isEmpty() ? null : new StringType(vsVer), null, 0, 10000,
                  activeOnly, null, null, null, null, null, null, new BooleanType(true));
            } catch (final FHIRServerResponseException e) {
              if (pinnedByDefault) {
                throw FhirUtilityR4.txIssue(vsVer, IssueType.NOTFOUND, "not-found",
                    HttpServletResponse.SC_BAD_REQUEST, null);
              }
              if (validateSupport.getObject().isFatalTxIssue(e)) {
                throw e;
              }
              loaded = null;
            }
            if (loaded != null && loaded.hasExpansion()) {
              final String used =
                  loaded.getUrl() + (loaded.getVersion() == null || loaded.getVersion().isEmpty()
                      ? "" : "|" + loaded.getVersion());
              usedValueSets.add(used);
              for (final ValueSetExpansionContainsComponent c : loaded.getExpansion()
                  .getContains()) {
                addInlineContainsMember(one, usedCodeSystems, c, activeOnly);
              }
            } else {
              final boolean addedCore =
                  addFhirCoreValueSetMembers(url, one, usedCodeSystems, usedValueSets);
              if (!addedCore) {
                if (pinnedByDefault) {
                  throw FhirUtilityR4.txIssue(vsVer, IssueType.NOTFOUND, "not-found",
                      HttpServletResponse.SC_BAD_REQUEST, null);
                }
                throw FhirUtilityR4.exception("Value set not found = " + ref, IssueType.NOTFOUND,
                    HttpServletResponse.SC_BAD_REQUEST);
              }
            }
          }
          sets.add(one);
        }
        if (!sets.isEmpty()) {
          LinkedHashMap<String, Concept> intersect = sets.get(0);
          for (int i = 1; i < sets.size(); i++) {
            final LinkedHashMap<String, Concept> next = sets.get(i);
            final Set<String> nextBases = new HashSet<>();
            for (final Concept c : next.values()) {
              final String bk = composeBaseKey(c);
              if (bk != null) {
                nextBases.add(bk);
              }
            }
            final LinkedHashMap<String, Concept> keep = new LinkedHashMap<>();
            for (final Map.Entry<String, Concept> e : intersect.entrySet()) {
              final String bk = composeBaseKey(e.getValue());
              if (bk != null && nextBases.contains(bk)) {
                keep.put(e.getKey(), e.getValue());
              }
            }
            intersect = keep;
          }
          for (final Map.Entry<String, Concept> e : intersect.entrySet()) {
            putComposeMember(members, e.getKey(), e.getValue(), versionsMatch);
          }
        }
      }
      if (include.hasSystem()) {
        final String system = include.getSystem();
        if (include.hasConcept()) {
          final String conceptIncludeVersion = operationContext.effectiveComposeSystemVersion(
              system, include.hasVersion() ? include.getVersion() : null);
          for (final ConceptReferenceComponent cref : include.getConcept()) {
            Concept concept = null;
            boolean csResolved = false;
            try {
              final TerminologyRef ref = resolveTerminologyForSystem(system, conceptIncludeVersion);
              if (ref != null) {
                csResolved = true;
                operationContext.assertCheckSystemVersion(system, ref.getVersion());
                concept = TerminologyUtility.getConcept(searchService, ref.getAbbreviation(),
                    ref.getPublisher(), ref.getVersion(), cref.getCode());
                if (concept != null) {
                  if (ref.getVersion() != null) {
                    concept.setVersion(ref.getVersion());
                    concept.getAttributes().put("_expandVersion", ref.getVersion());
                  }
                  concept.getAttributes().put("_expandSystem", system);
                  usedCodeSystems
                      .add(system + (ref.getVersion() == null ? "" : "|" + ref.getVersion()));
                }
              }
            } catch (final FHIRServerResponseException e) {
              throw e;
            } catch (final Exception e) {
              // enumerated concepts may not have a loaded CodeSystem
            }
            if (concept == null) {
              Terminology reservedTerminology = null;
              for (final Terminology t : FhirUtility.lookupTerminologies(searchService)) {
                if (system.equals(t.getUri())) {
                  reservedTerminology = t;
                  break;
                }
              }
              final String reservedDisplay =
                  reservedTerminology == null ? null : CodeSystemSupplementSupport
                      .reservedCodeDefaultDisplay(reservedTerminology, cref.getCode());
              if (reservedDisplay != null) {
                concept = CodeSystemSupplementSupport.syntheticReservedConcept(cref.getCode(),
                    cref.getDisplay() != null ? cref.getDisplay() : reservedDisplay,
                    reservedTerminology);
                concept.getAttributes().put("fhirReservedUndefined", "true");
                final String ver = reservedTerminology.getVersion();
                usedCodeSystems.add(system + (ver == null || ver.isEmpty() ? "" : "|" + ver));
              } else {
                if (csResolved) {
                  // code unknown in a resolved CodeSystem version: not a member
                  // (no stub)
                  continue;
                }
                concept = new Concept();
                concept.setCode(cref.getCode());
                if (cref.getDisplay() != null) {
                  concept.setName(cref.getDisplay());
                } else {
                  final String coreDisplay = resolveFhirCoreDisplay(system, cref.getCode());
                  if (coreDisplay != null) {
                    concept.setName(coreDisplay);
                  }
                }
                concept.setActive(true);
                usedCodeSystems.add(system + resolveFhirCoreVersionSuffix(system));
              }
              concept.getAttributes().put("_expandSystem", system);
            } else {
              concept.getAttributes().put("_expandSystem", system);
            }
            if (activeOnly && Boolean.FALSE.equals(concept.getActive())) {
              continue;
            }
            putComposeMember(members,
                composeMemberKey(system, concept.getVersion(), cref.getCode(), versionsMatch),
                concept, versionsMatch);
          }
        } else if (include.hasFilter()) {
          // Always echo used-codesystem even when the filter matches no codes
          final String filterVersion = operationContext.effectiveComposeSystemVersion(system,
              include.hasVersion() ? include.getVersion() : null);
          final TerminologyRef filterRef = resolveTerminologyForSystem(system, filterVersion);
          if (filterRef != null) {
            usedCodeSystems
                .add(system + (filterRef.getVersion() == null || filterRef.getVersion().isEmpty()
                    ? "" : "|" + filterRef.getVersion()));
          } else {
            usedCodeSystems.add(system + resolveFhirCoreVersionSuffix(system));
          }
          final ValueSet wrapper = new ValueSet();
          wrapper.setUrl("urn:uuid:inline-filter");
          wrapper.setStatus(Enumerations.PublicationStatus.ACTIVE);
          wrapper.getCompose().addInclude(include);
          // Persist briefly via loader path is heavy; expand by loading as
          // Subset
          final File tmp = File.createTempFile("inline-vs", ".json");
          try {
            FileUtils.write(tmp,
                FhirContext.forR4Cached().newJsonParser().encodeResourceToString(wrapper), "UTF-8");
            final ValueSet indexed = ValueSetLoaderUtil.loadValueSet(searchService, tmp,
                ValueSet.class, new DefaultProgressListener());
            final Subset subset = searchService.get(indexed.getId(), Subset.class);
            final List<SubsetMember> subsetMembers = findSubsetMembersForSubset(subset);
            for (final SubsetMember m : subsetMembers) {
              final Concept concept = TerminologyUtility.getConcept(searchService,
                  m.getTerminology(), m.getPublisher(), m.getVersion(), m.getCode());
              if (concept == null) {
                continue;
              }
              if (activeOnly && Boolean.FALSE.equals(concept.getActive())) {
                continue;
              }
              usedCodeSystems.add(system + "|" + m.getVersion());
              putComposeMember(members,
                  composeMemberKey(system, m.getVersion(), m.getCode(), versionsMatch), concept,
                  versionsMatch);
            }
          } finally {
            FileUtils.deleteQuietly(tmp);
          }
        } else {
          // include all concepts of system (honor compose.include.version /
          // wildcards → latest match)
          final String includeVersion = operationContext.effectiveComposeSystemVersion(system,
              include.hasVersion() ? include.getVersion() : null);
          final TerminologyRef ref = resolveTerminologyForSystem(system, includeVersion);
          if (ref != null) {
            operationContext.assertCheckSystemVersion(system, ref.getVersion());
            usedCodeSystems.add(system + (ref.getVersion() == null || ref.getVersion().isEmpty()
                ? "" : "|" + ref.getVersion()));
            final List<Concept> all =
                searchService.findAll(TerminologyUtility.getTerminologyQuery(ref.getAbbreviation(),
                    ref.getPublisher(), ref.getVersion()), null, Concept.class);
            for (final Concept concept : all) {
              if (activeOnly && Boolean.FALSE.equals(concept.getActive())) {
                continue;
              }
              if (ref.getVersion() != null) {
                concept.setVersion(ref.getVersion());
                concept.getAttributes().put("_expandVersion", ref.getVersion());
              }
              concept.getAttributes().put("_expandSystem", system);
              putComposeMember(members,
                  composeMemberKey(system, ref.getVersion(), concept.getCode(), versionsMatch),
                  concept, versionsMatch);
            }
          } else if (includeVersion != null && !includeVersion.isEmpty()) {
            throw unknownCodeSystemVersionExpand(system, includeVersion);
          } else {
            addFhirCoreSystemMembers(system, members, usedCodeSystems);
          }
        }
      }
    }
    // Apply compose.exclude after includes
    if (current.getCompose().hasExclude()) {
      final Set<String> removeKeys = new HashSet<>();
      for (final ConceptSetComponent exclude : current.getCompose().getExclude()) {
        final LinkedHashMap<String, Concept> excluded = new LinkedHashMap<>();
        final LinkedHashSet<String> ignoredCs = new LinkedHashSet<>();
        final LinkedHashSet<String> ignoredVs = new LinkedHashSet<>();
        if (exclude.hasValueSet()) {
          for (final CanonicalType vsRef : exclude.getValueSet()) {
            final String ref = vsRef.getValue();
            if (ref == null) {
              continue;
            }
            if (ref.startsWith("#")) {
              final ValueSet nested = contained.get(ref.substring(1));
              if (nested != null) {
                collectComposeMembers(root, nested, contained, excluded, ignoredVs, ignoredCs,
                    new LinkedHashSet<>(stack), activeOnly);
              }
            } else {
              final String url = ref.contains("|") ? ref.substring(0, ref.indexOf('|')) : ref;
              String vsVer = ref.contains("|") ? ref.substring(ref.indexOf('|') + 1) : null;
              if (vsVer == null || vsVer.isEmpty()) {
                vsVer = operationContext.lookupDefaultValueSetVersion(url);
              }
              if (!addFhirCoreValueSetMembers(url, excluded, ignoredCs, ignoredVs)) {
                try {
                  final ValueSet loaded = expandSupport.getObject().getExpandedValueSet(null,
                      new UriType(url),
                      vsVer == null || vsVer.isEmpty() ? null : new StringType(vsVer), null, 0,
                      10000, activeOnly, null, null, null, null, null, null, new BooleanType(true));
                  if (loaded != null && loaded.hasExpansion()) {
                    for (final ValueSetExpansionContainsComponent c : loaded.getExpansion()
                        .getContains()) {
                      addInlineContainsMember(excluded, ignoredCs, c, activeOnly);
                    }
                  }
                } catch (final Exception e) {
                  // ignore missing exclude VS
                }
              }
            }
          }
        }
        if (exclude.hasSystem()) {
          final String system = exclude.getSystem();
          if (exclude.hasConcept() && !exclude.getConcept().isEmpty()) {
            for (final ConceptReferenceComponent cref : exclude.getConcept()) {
              if (cref.getCode() != null) {
                excluded.put(
                    composeMemberKey(system, exclude.getVersion(), cref.getCode(), versionsMatch),
                    new Concept());
              }
            }
          } else if (exclude.hasFilter() && !exclude.getFilter().isEmpty()) {
            final ValueSet wrapper = new ValueSet();
            wrapper.setUrl("urn:uuid:" + java.util.UUID.randomUUID());
            wrapper.setStatus(Enumerations.PublicationStatus.ACTIVE);
            wrapper.getCompose().addInclude(exclude);
            final File tmp = File.createTempFile("inline-exclude-vs", ".json");
            try {
              FileUtils.write(tmp,
                  FhirContext.forR4Cached().newJsonParser().encodeResourceToString(wrapper),
                  "UTF-8");
              final ValueSet indexed = ValueSetLoaderUtil.loadValueSet(searchService, tmp,
                  ValueSet.class, new DefaultProgressListener());
              final Subset subset = searchService.get(indexed.getId(), Subset.class);
              final List<SubsetMember> subsetMembers = findSubsetMembersForSubset(subset);
              for (final SubsetMember m : subsetMembers) {
                final Concept concept = TerminologyUtility.getConcept(searchService,
                    m.getTerminology(), m.getPublisher(), m.getVersion(), m.getCode());
                if (concept == null) {
                  continue;
                }
                excluded.put(composeMemberKey(system, exclude.hasVersion() ? m.getVersion() : null,
                    m.getCode(), versionsMatch), concept);
              }
            } finally {
              FileUtils.deleteQuietly(tmp);
            }
          } else {
            addFhirCoreSystemMembers(system, excluded, ignoredCs);
            final TerminologyRef ref = resolveTerminologyForSystem(system,
                exclude.hasVersion() ? exclude.getVersion() : null);
            if (ref != null) {
              if (exclude.hasVersion()) {
                usedCodeSystems.add(system + (ref.getVersion() == null || ref.getVersion().isEmpty()
                    ? "" : "|" + ref.getVersion()));
              }
              final List<Concept> all = searchService.findAll(TerminologyUtility
                  .getTerminologyQuery(ref.getAbbreviation(), ref.getPublisher(), ref.getVersion()),
                  null, Concept.class);
              for (final Concept concept : all) {
                excluded
                    .put(composeMemberKey(system, exclude.hasVersion() ? ref.getVersion() : null,
                        concept.getCode(), versionsMatch), concept);
              }
            }
          }
        }
        removeKeys.addAll(excluded.keySet());
      }
      members.entrySet().removeIf(e -> removeKeys.contains(e.getKey())
          || removeKeys.contains(composeBaseKey(e.getValue())));
    }
    stack.remove(key);
  }

  /**
   * versionsMatch semantics (same as the loaded-subset path): explicit compose
   * expansion parameter, else implied by a versioned whole-system exclude.
   *
   * @param vs the value set
   * @return true if versionsMatch applies
   */
  public boolean composeVersionsMatch(final ValueSet vs) {
    final Optional<Boolean> requested = composeExpansionBoolean(vs, "versionsMatch");
    return requested.filter(Boolean::booleanValue).isPresent()
        || (requested.isEmpty() && hasVersionedWholeSystemExclude(vs));
  }

  /**
   * Compose member key.
   *
   * @param system the system
   * @param version the version
   * @param code the code
   * @param versionsMatch the versions match
   * @return the string
   */
  private String composeMemberKey(final String system, final String version, final String code,
    final boolean versionsMatch) {
    return versionsMatch || version == null || version.isEmpty() ? system + "|" + code
        : system + "|" + version + "|" + code;
  }

  /**
   * Compose base key.
   *
   * @param concept the concept
   * @return the string
   */
  private String composeBaseKey(final Concept concept) {
    final String system = concept == null || concept.getAttributes() == null ? null
        : concept.getAttributes().get("_expandSystem");
    return system == null || concept.getCode() == null ? null : system + "|" + concept.getCode();
  }

  /**
   * Adds a member; with versionsMatch the higher version wins for the same
   * system|code.
   *
   * @param members the members map
   * @param key the member key
   * @param concept the concept
   * @param versionsMatch whether versionsMatch applies
   */
  private void putComposeMember(final LinkedHashMap<String, Concept> members, final String key,
    final Concept concept, final boolean versionsMatch) {
    final Concept previous = members.get(key);
    if (previous == null || (versionsMatch && ValueSetCanonicalUtility
        .compareVersions(concept.getVersion(), previous.getVersion()) > 0)) {
      members.put(key, concept);
    }
  }

  /**
   * Adds the fhir core value set members.
   *
   * @param url the url
   * @param members the members
   * @param usedCodeSystems the used code systems
   * @param usedValueSets the used value sets
   * @return true, if successful
   */
  private boolean addFhirCoreValueSetMembers(final String url,
    final LinkedHashMap<String, Concept> members, final LinkedHashSet<String> usedCodeSystems,
    final LinkedHashSet<String> usedValueSets) {
    if ("http://hl7.org/fhir/ValueSet/administrative-gender".equals(url)) {
      final String system = "http://hl7.org/fhir/administrative-gender";
      addFhirCoreSystemMembers(system, members, usedCodeSystems);
      usedValueSets.add(url + "|4.0.1");
      return true;
    }
    return false;
  }

  /**
   * Adds the fhir core system members.
   *
   * @param system the system
   * @param members the members
   * @param usedCodeSystems the used code systems
   */
  private void addFhirCoreSystemMembers(final String system,
    final LinkedHashMap<String, Concept> members, final LinkedHashSet<String> usedCodeSystems) {
    final List<String> codes = fhirCoreCodes(system);
    if (codes.isEmpty()) {
      return;
    }
    usedCodeSystems.add(system + resolveFhirCoreVersionSuffix(system));
    for (final String code : codes) {
      final Concept concept = new Concept();
      concept.setCode(code);
      concept.setName(resolveFhirCoreDisplay(system, code));
      concept.setActive(true);
      concept.getAttributes().put("_expandSystem", system);
      members.putIfAbsent(system + "|" + code, concept);
    }
  }

  /**
   * Fhir core codes.
   *
   * @param system the system
   * @return the list
   */
  private List<String> fhirCoreCodes(final String system) {
    if ("http://hl7.org/fhir/administrative-gender".equals(system)) {
      return List.of("male", "female", "other", "unknown");
    }
    if ("http://hl7.org/fhir/publication-status".equals(system)) {
      return List.of("draft", "active", "retired", "unknown");
    }
    return List.of();
  }

  /**
   * Adds the inline contains member.
   *
   * @param members the members
   * @param usedCodeSystems the used code systems
   * @param c the c
   * @param activeOnly the active only
   * @throws Exception the exception
   */
  private void addInlineContainsMember(final LinkedHashMap<String, Concept> members,
    final LinkedHashSet<String> usedCodeSystems, final ValueSetExpansionContainsComponent c,
    final boolean activeOnly) throws Exception {
    if (c.getCode() == null || c.getSystem() == null) {
      return;
    }
    Concept concept = null;
    final TerminologyRef ref = resolveTerminologyForSystem(c.getSystem());
    if (ref != null) {
      concept = TerminologyUtility.getConcept(searchService, ref.getAbbreviation(),
          ref.getPublisher(), ref.getVersion(), c.getCode());
      usedCodeSystems.add(c.getSystem() + "|" + ref.getVersion());
    }
    if (concept == null) {
      concept = new Concept();
      concept.setCode(c.getCode());
      if (c.getDisplay() != null) {
        concept.setName(c.getDisplay());
      } else {
        final String coreDisplay = resolveFhirCoreDisplay(c.getSystem(), c.getCode());
        if (coreDisplay != null) {
          concept.setName(coreDisplay);
        }
      }
      concept.getAttributes().put("_expandSystem", c.getSystem());
      concept.setActive(!Boolean.TRUE.equals(c.getInactive()));
      usedCodeSystems.add(c.getSystem() + resolveFhirCoreVersionSuffix(c.getSystem()));
    } else {
      concept.getAttributes().put("_expandSystem", c.getSystem());
    }
    if (activeOnly && Boolean.FALSE.equals(concept.getActive())) {
      return;
    }
    members.putIfAbsent(c.getSystem() + "|" + c.getCode(), concept);
  }

  /**
   * Resolve terminology for system.
   *
   * @param system the system
   * @return the terminology ref
   * @throws Exception the exception
   */
  public TerminologyRef resolveTerminologyForSystem(final String system) throws Exception {
    return resolveTerminologyForSystem(system, null);
  }

  /**
   * Resolve terminology for system.
   *
   * @param system the system
   * @param version the version
   * @return the terminology ref
   * @throws Exception the exception
   */
  public TerminologyRef resolveTerminologyForSystem(final String system, final String version)
    throws Exception {
    if (system == null) {
      return null;
    }
    final List<Terminology> all = FhirUtility.lookupTerminologies(searchService);
    TerminologyRef best = null;
    for (final Terminology t : all) {
      if (!system.equals(t.getUri())) {
        continue;
      }
      if (version != null && !version.isEmpty()
          && !ValueSetCanonicalUtility.versionMatches(version, t.getVersion())) {
        continue;
      }
      final TerminologyRef ref = new TerminologyRef();
      ref.setAbbreviation(t.getAbbreviation());
      ref.setPublisher(t.getPublisher());
      ref.setVersion(t.getVersion());
      ref.setUri(t.getUri());
      if (best == null
          || ValueSetCanonicalUtility.compareVersions(ref.getVersion(), best.getVersion()) > 0) {
        best = ref;
      }
    }
    return best;
  }

  /**
   * Should expand via compose.
   *
   * @param vs the vs
   * @return true, if successful
   * @throws Exception the exception
   */
  public boolean shouldExpandViaCompose(final ValueSet vs) throws Exception {
    if (operationContext.hasSystemVersionParams()) {
      return true;
    }
    if (vs == null || !vs.hasCompose()) {
      return false;
    }
    for (final ConceptSetComponent include : vs.getCompose().getInclude()) {
      if (include == null || !include.hasSystem()) {
        continue;
      }
      if (include.hasVersion()) {
        return true;
      }
      if (countTerminologyVersions(include.getSystem()) > 1) {
        return true;
      }
    }
    return false;
  }

  /**
   * Count terminology versions.
   *
   * @param system the system
   * @return the int
   * @throws Exception the exception
   */
  public int countTerminologyVersions(final String system) throws Exception {
    if (system == null) {
      return 0;
    }
    int count = 0;
    for (final Terminology t : FhirUtility.lookupTerminologies(searchService)) {
      if (system.equals(t.getUri())) {
        count++;
      }
    }
    return count;
  }

  /**
   * List terminology versions.
   *
   * @param system the system
   * @return the list
   * @throws Exception the exception
   */
  public List<String> listTerminologyVersions(final String system) throws Exception {
    final List<String> versions = new ArrayList<>();
    if (system == null) {
      return versions;
    }
    for (final Terminology t : FhirUtility.lookupTerminologies(searchService)) {
      if (system.equals(t.getUri()) && t.getVersion() != null) {
        versions.add(t.getVersion());
      }
    }
    versions.sort(Comparator.naturalOrder());
    return versions;
  }

  /**
   * Format valid versions.
   *
   * @param versions the versions
   * @return the string
   */
  public String formatValidVersions(final List<String> versions) {
    if (versions == null || versions.isEmpty()) {
      return "";
    }
    if (versions.size() == 1) {
      return versions.get(0);
    }
    return String.join(" or ", versions);
  }

  /**
   * Unknown code system version expand.
   *
   * @param system the system
   * @param version the version
   * @return the FHIR server response exception
   * @throws Exception the exception
   */
  private FHIRServerResponseException unknownCodeSystemVersionExpand(final String system,
    final String version) throws Exception {
    final List<String> versions = listTerminologyVersions(system);
    final String valid = formatValidVersions(versions);
    final String message = "A definition for CodeSystem '" + system + "' version '" + version
        + "' could not be found, so the value set cannot be expanded"
        + (valid.isEmpty() ? "" : ". Valid versions: " + valid);
    return FhirUtilityR4.txIssue(message, IssueType.NOTFOUND, "not-found",
        HttpServletResponse.SC_BAD_REQUEST, null);
  }

  /**
   * Compose include version.
   *
   * @param valueSet the value set
   * @param systemUri the system uri
   * @return the string
   */
  public String composeIncludeVersion(final ValueSet valueSet, final String systemUri) {
    return composeIncludeVersion(valueSet, systemUri, null);
  }

  /**
   * Single compose include version pin for a system, or null when versionless /
   * multi-version. Multi-version whole-system includes are not a pin: validate
   * must accept any included version.
   *
   * @param valueSet the value set
   * @param systemUri code system URI
   * @param code optional code for enumerated includes
   * @return pin version or null
   */
  public String composeIncludeVersion(final ValueSet valueSet, final String systemUri,
    final String code) {
    if (valueSet == null || !valueSet.hasCompose() || systemUri == null) {
      return null;
    }
    String wholeSystemVersion = null;
    boolean multipleWholeSystemVersions = false;
    for (final ConceptSetComponent include : valueSet.getCompose().getInclude()) {
      if (!systemUri.equals(include.getSystem()) || !include.hasVersion()) {
        continue;
      }
      if (include.hasConcept() && code != null) {
        for (final ConceptReferenceComponent cref : include.getConcept()) {
          if (code.equals(cref.getCode())) {
            return include.getVersion();
          }
        }
        continue;
      }
      if (!include.hasConcept() && !include.hasFilter() && !include.hasValueSet()) {
        if (wholeSystemVersion == null) {
          wholeSystemVersion = include.getVersion();
        } else if (!wholeSystemVersion.equals(include.getVersion())) {
          multipleWholeSystemVersions = true;
        }
      }
    }
    return multipleWholeSystemVersions ? null : wholeSystemVersion;
  }

  /**
   * Versioned whole-system / filterless include versions for a system
   * (deduped).
   *
   * @param valueSet the value set
   * @param systemUri code system URI
   * @return include versions in compose order
   */
  public List<String> composeIncludeVersions(final ValueSet valueSet, final String systemUri) {
    final List<String> versions = new ArrayList<>();
    if (valueSet == null || !valueSet.hasCompose() || systemUri == null) {
      return versions;
    }
    for (final ConceptSetComponent include : valueSet.getCompose().getInclude()) {
      if (!systemUri.equals(include.getSystem()) || !include.hasVersion()) {
        continue;
      }
      if (include.hasConcept() || include.hasFilter() || include.hasValueSet()) {
        continue;
      }
      if (!versions.contains(include.getVersion())) {
        versions.add(include.getVersion());
      }
    }
    return versions;
  }

  /**
   * Select member version.
   *
   * @param system the system
   * @param code the code
   * @param display the display
   * @param coding the coding
   * @param members the members
   * @return the string
   * @throws Exception the exception
   */
  public String selectMemberVersion(final String system, final String code,
    final StringType display, final Coding coding, final List<SubsetMember> members)
    throws Exception {
    if (coding != null && coding.hasVersion()) {
      return coding.getVersion();
    }
    final java.util.SortedSet<String> versions = new java.util.TreeSet<>(Comparator.reverseOrder());
    for (final SubsetMember member : members) {
      if (member.getCode() != null && member.getCode().equals(code)
          && member.getVersion() != null) {
        versions.add(member.getVersion());
      }
    }
    if (display != null && display.getValue() != null) {
      for (final String candidate : versions) {
        final TerminologyRef ref = resolveTerminologyForSystem(system, candidate);
        if (ref == null) {
          continue;
        }
        final Concept concept = TerminologyUtility.getConcept(searchService, ref.getAbbreviation(),
            ref.getPublisher(), ref.getVersion(), code);
        if (concept != null && (display.getValue().equals(concept.getName())
            || concept.getTerms().stream().anyMatch(t -> display.getValue().equals(t.getName())))) {
          return candidate;
        }
      }
    }
    return versions.isEmpty() ? null : versions.first();
  }

  /**
   * Prefer the highest compose include version that contains the code; else the
   * highest include version (for unknown-code diagnostics against multi-version
   * value sets).
   *
   * @param valueSet the value set
   * @param systemUri code system URI
   * @param code the code
   * @return preferred version or null when compose has no versioned
   *         whole-system includes
   * @throws Exception on lookup error
   */
  public String selectPreferredComposeVersion(final ValueSet valueSet, final String systemUri,
    final String code) throws Exception {
    final List<String> includeVersions = composeIncludeVersions(valueSet, systemUri);
    if (includeVersions.isEmpty()) {
      return null;
    }
    includeVersions.sort(Comparator.reverseOrder());
    if (code != null) {
      for (final String candidate : includeVersions) {
        final TerminologyRef ref = resolveTerminologyForSystem(systemUri, candidate);
        if (ref == null) {
          continue;
        }
        final Concept concept = TerminologyUtility.getConcept(searchService, ref.getAbbreviation(),
            ref.getPublisher(), ref.getVersion(), code);
        if (concept != null) {
          return candidate;
        }
      }
    }
    return includeVersions.get(0);
  }

  /**
   * Under versionsMatch, a versioned whole-system exclude removes the code from
   * every include version when the code exists in the excluded CodeSystem
   * version.
   *
   * @param valueSet the value set
   * @param systemUri code system URI
   * @param code the code
   * @return true when versionsMatch exclude removes the code
   * @throws Exception on lookup error
   */
  public boolean isExcludedByVersionsMatchWholeSystem(final ValueSet valueSet,
    final String systemUri, final String code) throws Exception {
    if (valueSet == null || !valueSet.hasCompose() || systemUri == null || code == null
        || !composeVersionsMatch(valueSet)) {
      return false;
    }
    for (final ConceptSetComponent exclude : valueSet.getCompose().getExclude()) {
      if (!systemUri.equals(exclude.getSystem()) || !exclude.hasVersion() || exclude.hasConcept()
          || exclude.hasFilter() || exclude.hasValueSet()) {
        continue;
      }
      final TerminologyRef ref = resolveTerminologyForSystem(systemUri, exclude.getVersion());
      if (ref == null) {
        continue;
      }
      final Concept concept = TerminologyUtility.getConcept(searchService, ref.getAbbreviation(),
          ref.getPublisher(), ref.getVersion(), code);
      if (concept != null) {
        return true;
      }
    }
    return false;
  }

  /**
   * Display for common FHIR core code systems when not loaded in the index.
   *
   * @param system code system URI
   * @param code concept code
   * @return display or null
   */
  public String resolveFhirCoreDisplay(final String system, final String code) {
    if (system == null || code == null) {
      return null;
    }
    if ("http://hl7.org/fhir/administrative-gender".equals(system)) {
      try {
        return org.hl7.fhir.r4.model.Enumerations.AdministrativeGender.fromCode(code).getDisplay();
      } catch (final Exception e) {
        return null;
      }
    }
    if ("http://hl7.org/fhir/publication-status".equals(system)) {
      try {
        return org.hl7.fhir.r4.model.Enumerations.PublicationStatus.fromCode(code).getDisplay();
      } catch (final Exception e) {
        return null;
      }
    }
    return null;
  }

  /**
   * Version suffix ({@code |version}) for FHIR core systems when not indexed.
   *
   * @param system code system URI
   * @return version suffix including leading pipe, or empty
   */
  public String resolveFhirCoreVersionSuffix(final String system) {
    if ("http://hl7.org/fhir/administrative-gender".equals(system)
        || "http://hl7.org/fhir/publication-status".equals(system)) {
      return "|4.0.1";
    }
    return "";
  }

  /**
   * Meta tag code.
   *
   * @param vs the vs
   * @param system the system
   * @return the string
   */
  public String metaTagCode(final ValueSet vs, final String system) {
    if (vs == null || vs.getMeta() == null || vs.getMeta().getTag() == null || system == null) {
      return null;
    }
    for (final Coding coding : vs.getMeta().getTag()) {
      if (coding != null && system.equals(coding.getSystem()) && coding.getCode() != null
          && !coding.getCode().isEmpty()) {
        return coding.getCode();
      }
    }
    return null;
  }

  /**
   * Loads ValueSet subsets for findPossibleValueSets. Uses direct get/search
   * when id or url is provided so expand-by-id does not scan every loaded
   * ValueSet.
   *
   * @param id the id filter
   * @param url the url filter
   * @return matching subsets (may be empty)
   * @throws Exception the exception
   */
  public List<Subset> findLoadedValueSetSubsets(final TokenParam id, final UriParam url)
    throws Exception {
    if (id != null && id.getValue() != null) {
      final Subset subset = FhirUtility.findSubsetByIdOrCode(searchService, id.getValue());
      if (subset != null && "ValueSet".equals(subset.getCategory())) {
        return List.of(subset);
      }
      return List.of();
    }
    if (url != null && url.getValue() != null) {
      final String base = ValueSetCanonicalUtility.stripCanonicalVersion(url.getValue());
      final String query = StringUtility.composeQuery("AND", "category:ValueSet",
          "uri:" + StringUtility.escapeQuery(base));
      return searchService.find(new SearchParameters(query, 0, 100, null, null), Subset.class)
          .getItems();
    }
    final SearchParameters subsetParams = new SearchParameters();
    subsetParams.getFilters().put("category", "ValueSet");
    return searchService.findAll(subsetParams, Subset.class).getItems();
  }

  /**
   * Subset members for this subset (abbreviation + publisher + version on
   * nested subset ref).
   *
   * @param subset the subset
   * @return members, possibly empty
   * @throws Exception the exception
   */
  public List<SubsetMember> findSubsetMembersForSubset(final Subset subset) throws Exception {
    if (subset == null) {
      return new ArrayList<>();
    }
    // Load members via paged findAll.
    final String subsetMemberQuery = StringUtility.composeQuery("AND",
        StringUtility.escapeKeywordField("subset.abbreviation", subset.getAbbreviation()),
        StringUtility.escapeKeywordField("subset.publisher", subset.getPublisher()),
        StringUtility.escapeKeywordField("subset.version", subset.getVersion()),
        StringUtility.escapeKeywordField("subset.code", subset.getCode()));
    return searchService.findAll(subsetMemberQuery, null, SubsetMember.class);
  }

  /**
   * Applies compose.exclude.valueSet constraints that could not be resolved at
   * load time (e.g. sibling tx-resource ValueSets loaded after this one).
   *
   * @param members current members
   * @param subset loaded subset
   * @return filtered members
   * @throws Exception the exception
   */
  public List<SubsetMember> applyLoadedComposeValueSetExcludes(final List<SubsetMember> members,
    final Subset subset) throws Exception {
    if (members == null || members.isEmpty() || subset == null || subset.getAttributes() == null) {
      return members;
    }
    final String composeJson = subset.getAttributes().get(Subset.Attributes.fhirCompose.name());
    if (StringUtility.isEmpty(composeJson)) {
      return members;
    }
    final Set<String> excluded = new HashSet<>();
    try {
      final JsonNode compose = ThreadLocalMapper.get().readTree(composeJson);
      final JsonNode excludes = compose.path("exclude");
      if (!excludes.isArray()) {
        return members;
      }
      for (final JsonNode exclude : excludes) {
        final JsonNode valueSets = exclude.path("valueSet");
        if (valueSets.isArray()) {
          for (final JsonNode vsRef : valueSets) {
            final String raw = vsRef.asString(null);
            if (raw == null || raw.isEmpty() || raw.startsWith("#")) {
              continue;
            }
            final String vsUrl = raw.contains("|") ? raw.substring(0, raw.indexOf('|')) : raw;
            final ResultList<Subset> found = searchService.find(
                new SearchParameters("uri:" + StringUtility.escapeQuery(vsUrl), 0, 5, null, null),
                Subset.class);
            for (final Subset other : found.getItems()) {
              for (final SubsetMember m : findSubsetMembersForSubset(other)) {
                if (m.getCode() != null) {
                  excluded.add(m.getCode());
                }
              }
            }
          }
        }
        final JsonNode filters = exclude.path("filter");
        if (filters.isArray() && !filters.isEmpty()) {
          for (final SubsetMember m : members) {
            if (m.getCode() == null || excluded.contains(m.getCode())) {
              continue;
            }
            final Concept concept = TerminologyUtility.getConcept(searchService, m.getTerminology(),
                m.getPublisher(), m.getVersion(), m.getCode());
            if (concept == null) {
              continue;
            }
            boolean match = true;
            for (final JsonNode filter : filters) {
              if (!matchesLoadedExcludeFilter(concept, filter)) {
                match = false;
                break;
              }
            }
            if (match) {
              excluded.add(m.getCode());
            }
          }
        }
      }
    } catch (final Exception e) {
      logger.warn("Failed to apply compose.exclude for subset {}", subset.getUri(), e);
      return members;
    }
    if (excluded.isEmpty()) {
      return members;
    }
    final List<SubsetMember> kept = new ArrayList<>();
    for (final SubsetMember m : members) {
      if (m.getCode() == null || !excluded.contains(m.getCode())) {
        kept.add(m);
      }
    }
    return kept;
  }

  /**
   * Matches loaded exclude filter.
   *
   * @param concept the concept
   * @param filter the filter
   * @return true, if successful
   */
  private boolean matchesLoadedExcludeFilter(final Concept concept, final JsonNode filter) {
    if (concept == null || filter == null || filter.isMissingNode()) {
      return false;
    }
    final String property = filter.path("property").asString(null);
    final String op = filter.path("op").asString(null);
    final String value = filter.path("value").asString(null);
    if (property == null || value == null || !"=".equals(op)) {
      return false;
    }
    if ("notSelectable".equals(property)) {
      return Boolean.parseBoolean(value) == validateSupport.getObject().isNotSelectable(concept);
    }
    if (concept.getAttributes() == null) {
      return false;
    }
    final String attr = concept.getAttributes().get(property);
    return value.equals(attr);
  }

  /**
   * Sets the compose from loaded subset.
   *
   * @param vs the vs
   * @param subset the subset
   * @param members the members
   * @param systemFallback the system fallback
   */
  public void setComposeFromLoadedSubset(final ValueSet vs, final Subset subset,
    final List<SubsetMember> members, final String systemFallback) {
    ValueSetLoaderUtil.applyStoredMetadataR4(vs, subset);
    if (vs.hasCompose() && vs.getCompose().hasInclude()) {
      return;
    }
    String includesUri =
        subset.getAttributes() != null ? subset.getAttributes().get("fhirIncludesUri") : null;
    if (includesUri == null || includesUri.isEmpty()) {
      includesUri = systemFallback;
    }
    if (includesUri == null || includesUri.isEmpty()) {
      return;
    }
    final ValueSetComposeComponent compose = new ValueSetComposeComponent();
    final ConceptSetComponent include = new ConceptSetComponent();
    include.setSystem(includesUri);
    for (final SubsetMember member : members) {
      if (member.getCode() == null || (member.getCodeActive() != null && !member.getCodeActive())) {
        continue;
      }
      final ConceptReferenceComponent concept =
          new ConceptReferenceComponent().setCode(member.getCode());
      if (member.getName() != null) {
        concept.setDisplay(member.getName());
      }
      include.addConcept(concept);
    }
    if (!include.getConcept().isEmpty()) {
      compose.addInclude(include);
      vs.setCompose(compose);
    }
  }

  /**
   * Compose includes whole system.
   *
   * @param valueSet the value set
   * @param systemUri the system uri
   * @return true, if successful
   */
  public boolean composeIncludesWholeSystem(final ValueSet valueSet, final String systemUri) {
    if (valueSet == null || !valueSet.hasCompose()) {
      return false;
    }
    for (final ConceptSetComponent include : valueSet.getCompose().getInclude()) {
      if (systemUri.equals(include.getSystem()) && !include.hasConcept() && !include.hasFilter()
          && !include.hasValueSet()) {
        return true;
      }
    }
    return false;
  }

  /**
   * Compose includes whole system from subset.
   *
   * @param subset the subset
   * @param systemUri the system uri
   * @return true, if successful
   */
  public boolean composeIncludesWholeSystemFromSubset(final Subset subset, final String systemUri) {
    if (subset == null || subset.getAttributes() == null || systemUri == null) {
      return false;
    }
    final String composeJson = subset.getAttributes().get(Subset.Attributes.fhirCompose.name());
    if (StringUtility.isEmpty(composeJson)) {
      final String includes = subset.getAttributes().get("fhirIncludesUri");
      return includes != null && includes.contains(systemUri);
    }
    try {
      final JsonNode compose = ThreadLocalMapper.get().readTree(composeJson);
      for (final JsonNode include : compose.path("include")) {
        if (systemUri.equals(include.path("system").asString()) && !include.has("concept")
            && !include.has("filter") && !include.has("valueSet")) {
          return true;
        }
      }
    } catch (final Exception e) {
      return false;
    }
    return false;
  }

  /**
   * Compose lists concept.
   *
   * @param valueSet the value set
   * @param systemUri the system uri
   * @param code the code
   * @param caseSensitive the case sensitive
   * @return true, if successful
   */
  public boolean composeListsConcept(final ValueSet valueSet, final String systemUri,
    final String code, final boolean caseSensitive) {
    return composeConceptDisplay(valueSet, systemUri, code, caseSensitive) != null;
  }

  /**
   * Returns the compose.concept display for a listed code, or null if not
   * listed.
   *
   * @param valueSet the value set
   * @param systemUri the system uri
   * @param code the code
   * @param caseSensitive whether code compare is case sensitive
   * @return display text, empty string when listed without display, or null
   *         when not listed
   */
  public String composeConceptDisplay(final ValueSet valueSet, final String systemUri,
    final String code, final boolean caseSensitive) {
    if (valueSet == null || !valueSet.hasCompose() || systemUri == null || code == null) {
      return null;
    }
    for (final ConceptSetComponent include : valueSet.getCompose().getInclude()) {
      if (!systemUri.equals(include.getSystem()) || !include.hasConcept()) {
        continue;
      }
      for (final ConceptReferenceComponent cref : include.getConcept()) {
        if (cref.getCode() == null) {
          continue;
        }
        if (caseSensitive ? code.equals(cref.getCode()) : code.equalsIgnoreCase(cref.getCode())) {
          return cref.hasDisplay() ? cref.getDisplay() : "";
        }
      }
    }
    return null;
  }

  /**
   * Compose has filter for system.
   *
   * @param valueSet the value set
   * @param systemUri the system uri
   * @return true, if successful
   */
  public boolean composeHasFilterForSystem(final ValueSet valueSet, final String systemUri) {
    if (valueSet == null || !valueSet.hasCompose() || systemUri == null) {
      return false;
    }
    for (final ConceptSetComponent include : valueSet.getCompose().getInclude()) {
      if (systemUri.equals(include.getSystem()) && include.hasFilter()) {
        return true;
      }
    }
    return false;
  }

  /**
   * Compose excludes inactive.
   *
   * @param subset the subset
   * @return true, if successful
   */
  public boolean composeExcludesInactive(final Subset subset) {
    if (subset == null || subset.getAttributes() == null) {
      return false;
    }
    final String composeJson = subset.getAttributes().get(Subset.Attributes.fhirCompose.name());
    if (StringUtility.isEmpty(composeJson)) {
      return false;
    }
    try {
      final JsonNode compose = ThreadLocalMapper.get().readTree(composeJson);
      if (!compose.has("inactive")) {
        return false;
      }
      return !compose.path("inactive").asBoolean(true);
    } catch (final Exception e) {
      return false;
    }
  }

  /**
   * Reject ValueSet compose that cannot be processed (missing filter value,
   * unknown modifierExtension).
   *
   * @param vs the value set
   */
  public void assertComposeProcessable(final ValueSet vs) {
    if (vs == null || !vs.hasCompose() || !vs.getCompose().hasInclude()) {
      return;
    }
    final String vsLabel = (vs.getUrl() == null ? "" : vs.getUrl())
        + (vs.getVersion() == null || vs.getVersion().isEmpty() ? "" : "|" + vs.getVersion());
    int includeIndex = 0;
    for (final ConceptSetComponent include : vs.getCompose().getInclude()) {
      if (include.hasFilter()) {
        int filterIndex = 0;
        for (final ConceptSetFilterComponent filter : include.getFilter()) {
          final String path =
              "ValueSet.compose.include[" + includeIndex + "].filter[" + filterIndex + "]";
          if (filter.hasModifierExtension()) {
            for (final Extension ext : filter.getModifierExtension()) {
              final String url = ext.getUrl();
              throw FhirUtilityR4.txIssue(
                  "The value set " + vsLabel + " can't be processed: " + path
                      + " has a modifier extension that isn't understood (" + url + ")",
                  OperationOutcome.IssueType.BUSINESSRULE, "vs-invalid",
                  HttpServletResponse.SC_BAD_REQUEST, path, path);
            }
          }
          final boolean missingValue =
              !filter.hasValue() || filter.getValue() == null || filter.getValue().isEmpty();
          if (missingValue) {
            final String system = include.hasSystem() ? include.getSystem() : "";
            final String property = filter.hasProperty() ? filter.getProperty() : "";
            final String op = filter.getOp() == null ? "" : filter.getOp().toCode();
            throw FhirUtilityR4.txIssue(
                "The system " + system + " filter with property = " + property + ", op = " + op
                    + " has no value",
                OperationOutcome.IssueType.INVALID, "vs-invalid",
                HttpServletResponse.SC_BAD_REQUEST, path, path);
          }
          filterIndex++;
        }
      }
      includeIndex++;
    }
  }

  /**
   * Collect compose.include.system URIs, following nested valueSet references
   * once.
   *
   * @param vs the value set
   * @return ordered unique systems
   * @throws Exception the exception
   */
  public List<String> collectIncludeSystems(final ValueSet vs) throws Exception {
    final LinkedHashSet<String> systems = new LinkedHashSet<>();
    collectIncludeSystems(vs, systems, new HashSet<>());
    return new ArrayList<>(systems);
  }

  /**
   * Assert no circular value set references.
   *
   * @param valueSet the value set
   * @throws Exception the exception
   */
  public void assertNoCircularValueSetReferences(final ValueSet valueSet) throws Exception {
    final LinkedHashSet<String> stack = new LinkedHashSet<>();
    final Set<String> processed = new HashSet<>();
    if (valueSet != null && valueSet.getUrl() != null && !valueSet.getUrl().isEmpty()) {
      assertNoCircularValueSetUrl(valueSet.getUrl(), null, stack, processed);
      return;
    }
    assertNoCircularValueSetReferences(valueSet, stack, processed);
  }

  /**
   * Assert no circular value set url.
   *
   * @param url the url
   * @param version the version
   * @param stack the stack
   * @param processed the processed
   * @throws Exception the exception
   */
  private void assertNoCircularValueSetUrl(final String url, final String version,
    final LinkedHashSet<String> stack, final Set<String> processed) throws Exception {
    if (url == null || url.isEmpty()) {
      return;
    }
    if (stack.contains(url)) {
      throw FhirUtilityR4.txIssue("Circular ValueSet reference involving " + url,
          IssueType.PROCESSING, "vs-invalid", HttpServletResponse.SC_BAD_REQUEST, null);
    }
    if (!processed.add(url)) {
      return;
    }
    stack.add(url);
    for (final Subset subset : findLoadedValueSetSubsets(null, new UriParam(url))) {
      if (version != null && !version.equals(subset.getVersion())) {
        continue;
      }
      final List<String[]> refs = extractValueSetRefsFromSubset(subset);
      if (refs.isEmpty()) {
        final ValueSet nested =
            FhirUtilityR4.toR4ValueSet(subset, new ArrayList<SubsetMember>(), false, searchService);
        if (nested != null && nested.hasCompose()) {
          final List<ConceptSetComponent> components = new ArrayList<>();
          components.addAll(nested.getCompose().getInclude());
          components.addAll(nested.getCompose().getExclude());
          for (final ConceptSetComponent component : components) {
            for (final CanonicalType canonical : component.getValueSet()) {
              if (canonical == null || canonical.getValue() == null
                  || canonical.getValue().startsWith("#")) {
                continue;
              }
              final String reference = canonical.getValue();
              final int separator = reference.indexOf('|');
              refs.add(new String[] {
                  separator < 0 ? reference : reference.substring(0, separator),
                  separator < 0 ? null : reference.substring(separator + 1)
              });
            }
          }
        }
      }
      for (final String[] ref : refs) {
        assertNoCircularValueSetUrl(ref[0], ref[1], stack, processed);
      }
      break;
    }
    stack.remove(url);
  }

  /**
   * Extract value set refs from subset.
   *
   * @param subset the subset
   * @return the list
   */
  private List<String[]> extractValueSetRefsFromSubset(final Subset subset) {
    final List<String[]> refs = new ArrayList<>();
    if (subset == null || subset.getAttributes() == null) {
      return refs;
    }
    final String composeJson = subset.getAttributes().get(Subset.Attributes.fhirCompose.name());
    if (StringUtility.isEmpty(composeJson)) {
      return refs;
    }
    try {
      final JsonNode root = ThreadLocalMapper.get().readTree(composeJson);
      for (final String section : List.of("include", "exclude")) {
        final JsonNode nodes = root.get(section);
        if (nodes == null || !nodes.isArray()) {
          continue;
        }
        for (final JsonNode node : nodes) {
          final JsonNode valueSets = node.get("valueSet");
          if (valueSets == null || !valueSets.isArray()) {
            continue;
          }
          for (final JsonNode valueSet : valueSets) {
            if (valueSet == null || !valueSet.isString()) {
              continue;
            }
            final String reference = valueSet.asString();
            if (reference.isEmpty() || reference.startsWith("#")) {
              continue;
            }
            final int separator = reference.indexOf('|');
            final String referenceUrl =
                separator < 0 ? reference : reference.substring(0, separator);
            final String referenceVersion =
                separator < 0 ? null : reference.substring(separator + 1);
            refs.add(new String[] {
                referenceUrl, referenceVersion
            });
          }
        }
      }
    } catch (final Exception e) {
      // ignore malformed stored compose
    }
    return refs;
  }

  /**
   * Assert no circular value set references.
   *
   * @param valueSet the value set
   * @param stack the stack
   * @param processed the processed
   * @throws Exception the exception
   */
  public void assertNoCircularValueSetReferences(final ValueSet valueSet,
    final LinkedHashSet<String> stack, final Set<String> processed) throws Exception {
    if (valueSet == null || !valueSet.hasCompose()) {
      return;
    }
    final String key = valueSet.getUrl() != null ? valueSet.getUrl() : valueSet.getId();
    if (key != null && stack.contains(key)) {
      throw FhirUtilityR4.txIssue("Circular ValueSet reference involving " + key,
          IssueType.PROCESSING, "vs-invalid", HttpServletResponse.SC_BAD_REQUEST, null);
    }
    if (key != null && !processed.add(key)) {
      return;
    }
    if (key != null) {
      stack.add(key);
    }
    final List<ConceptSetComponent> references = new ArrayList<>();
    references.addAll(valueSet.getCompose().getInclude());
    references.addAll(valueSet.getCompose().getExclude());
    for (final ConceptSetComponent component : references) {
      for (final CanonicalType canonical : component.getValueSet()) {
        if (canonical == null || canonical.getValue() == null
            || canonical.getValue().startsWith("#")) {
          continue;
        }
        final String reference = canonical.getValue();
        final int separator = reference.indexOf('|');
        final String referenceUrl = separator < 0 ? reference : reference.substring(0, separator);
        final String referenceVersion = separator < 0 ? null : reference.substring(separator + 1);
        assertNoCircularValueSetUrl(referenceUrl, referenceVersion, stack, processed);
      }
    }
    if (key != null) {
      stack.remove(key);
    }
  }

  /**
   * Collect include systems.
   *
   * @param vs the vs
   * @param systems the systems
   * @param visited the visited
   * @throws Exception the exception
   */
  public void collectIncludeSystems(final ValueSet vs, final LinkedHashSet<String> systems,
    final Set<String> visited) throws Exception {
    if (vs == null || !vs.hasCompose()) {
      return;
    }
    final String key = vs.getUrl() != null ? vs.getUrl() : vs.getId();
    if (key != null && !visited.add(key)) {
      return;
    }
    for (final ConceptSetComponent include : vs.getCompose().getInclude()) {
      if (include.hasSystem() && include.getSystem() != null && !include.getSystem().isEmpty()) {
        systems.add(include.getSystem());
      }
      if (include.hasValueSet()) {
        for (final CanonicalType ref : include.getValueSet()) {
          if (ref == null || ref.getValue() == null || ref.getValue().startsWith("#")) {
            continue;
          }
          String refUrl = ref.getValue();
          if (refUrl.contains("|")) {
            refUrl = refUrl.substring(0, refUrl.indexOf('|'));
          }
          final List<Subset> nested = findLoadedValueSetSubsets(null, new UriParam(refUrl));
          if (nested.isEmpty()) {
            continue;
          }
          final ValueSet nestedVs = FhirUtilityR4.toR4ValueSet(nested.get(0),
              new ArrayList<SubsetMember>(), false, searchService);
          collectIncludeSystems(nestedVs, systems, visited);
        }
      }
    }
  }

  /**
   * Checks if is known value set uri.
   *
   * @param uri the uri
   * @return true, if is known value set uri
   */
  public boolean isKnownValueSetUri(final String uri) {
    if (uri == null || uri.isEmpty()) {
      return false;
    }
    try {
      return !findLoadedValueSetSubsets(null, new UriParam(uri)).isEmpty();
    } catch (final Exception e) {
      return false;
    }
  }

  /**
   * Resolve loaded value set version.
   *
   * @param url the url
   * @param version the version
   * @return the string
   * @throws Exception the exception
   */
  public String resolveLoadedValueSetVersion(final UriType url, final StringType version)
    throws Exception {
    if (version != null && version.getValue() != null && !version.getValue().isEmpty()) {
      return version.getValue();
    }
    if (url == null || url.getValue() == null) {
      return "";
    }
    final List<Subset> subsets = findLoadedValueSetSubsets(null, new UriParam(url.getValue()));
    if (!subsets.isEmpty() && subsets.get(0).getVersion() != null) {
      return subsets.get(0).getVersion();
    }
    return "";
  }

}
