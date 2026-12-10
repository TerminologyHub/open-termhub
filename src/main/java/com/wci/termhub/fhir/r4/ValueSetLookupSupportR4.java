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

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.UriType;
import org.hl7.fhir.r4.model.ValueSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.wci.termhub.fhir.rest.r4.FhirUtilityR4;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.fhir.util.LoincValueSetHelper;
import com.wci.termhub.fhir.util.ValueSetCanonicalUtility;
import com.wci.termhub.fhir.util.ValueSetSearchCache;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ResultList;
import com.wci.termhub.model.Subset;
import com.wci.termhub.model.SubsetMember;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.TerminologyUtility;

import ca.uhn.fhir.context.FhirVersionEnum;
import ca.uhn.fhir.rest.param.DateRangeParam;
import ca.uhn.fhir.rest.param.NumberParam;
import ca.uhn.fhir.rest.param.StringParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.param.UriParam;

/**
 * ValueSet search/read candidate discovery support.
 */
@Component
public class ValueSetLookupSupportR4 {

  /** The logger. */
  private static Logger logger = LoggerFactory.getLogger(ValueSetLookupSupportR4.class);

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /** The LOINC LL/LG value set helper. */
  @Autowired
  private LoincValueSetHelper loincValueSetHelper;

  /** The expand support. */
  @Autowired
  private ObjectProvider<ValueSetExpandSupportR4> expandSupport;

  /** The compose support. */
  @Autowired
  private ValueSetComposeSupportR4 composeSupport;

  /**
   * Find possible value sets.
   *
   * @param metaFlag the meta flag
   * @param id the id
   * @param url the url
   * @param version the version
   * @return the list
   * @throws Exception the exception
   */
  public List<ValueSet> findPossibleValueSets(final boolean metaFlag, final IdType id,
    final UriType url, final StringType version) throws Exception {
    return findPossibleValueSets(metaFlag, id, url, version, null);
  }

  /**
   * Find possible value sets.
   *
   * @param metaFlag the meta flag
   * @param id the id
   * @param url the url
   * @param version the version
   * @param date the date
   * @return the list
   * @throws Exception the exception
   */
  public List<ValueSet> findPossibleValueSets(final boolean metaFlag, final IdType id,
    final UriType url, final StringType version, final DateRangeParam date) throws Exception {
    final TokenParam idParam = id == null ? null : new TokenParam(id.getIdPart());
    final UriParam urlParam = url == null ? null : new UriParam(url.getValue());
    final StringParam versionParam = version == null ? null : new StringParam(version.getValue());
    return findPossibleValueSets(metaFlag, idParam, null, date, null, null, null, null, null,
        urlParam, versionParam, null, null);
  }

  /**
   * Find possible value sets.
   *
   * @param metaFlag the meta flag
   * @param id the id
   * @param code the code
   * @param date the date
   * @param description the description
   * @param identifier the identifier
   * @param name the name
   * @param publisher the publisher
   * @param title the title
   * @param url the url
   * @param version the version
   * @param reference the compose include system
   * @param status the status
   * @return the list
   * @throws Exception the exception
   */
  @SuppressWarnings({"null", "checkstyle:ParameterNumber"})
  public List<ValueSet> findPossibleValueSets(final boolean metaFlag, final TokenParam id,
    final TokenParam code, final DateRangeParam date, final StringParam description,
    final TokenParam identifier, final StringParam name, final StringParam publisher,
    final StringParam title, final UriParam url, final StringParam version,
    final UriParam reference, final TokenParam status) throws Exception {

    final List<ValueSet> list = new ArrayList<>();
    // For now (until we have real value sets)
    // Look up implicit value sets for code systems
    final List<Terminology> allTerminologies = FhirUtility.lookupTerminologies(searchService);
    for (final Terminology terminology : allTerminologies) {
      final ValueSet vs = FhirUtilityR4.toR4ValueSet(terminology, metaFlag);

      // Skip non-matching
      if ((id != null && !id.getValue().equals(vs.getId())) || (url != null
          && !ValueSetCanonicalUtility.getBaseUrl(url.getValue()).equals(vs.getUrl()))) {
        continue;
      }

      if (date != null && !FhirUtility.compareDate(date, vs.getDate())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP date mismatch = {}", vs.getDate());
        }
        continue;
      }
      if (description != null && !FhirUtility.compareString(description, vs.getDescription())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP description mismatch = {}", vs.getDescription());
        }
        continue;
      }
      if (name != null && !FhirUtility.compareString(name, vs.getName())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP name mismatch = {}", vs.getName());
        }
        continue;
      }
      if (publisher != null && !FhirUtility.compareString(publisher, vs.getPublisher())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP publisher mismatch = {}", vs.getPublisher());
        }
        continue;
      }
      if (title != null && !FhirUtility.compareString(title, vs.getTitle())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP title mismatch = {}", vs.getTitle());
        }
        continue;
      }
      if (version != null && !FhirUtility.compareString(version, vs.getVersion())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP version mismatch = {}", vs.getVersion());
        }
        continue;
      }
      if (!FhirUtilityR4.matchesIdentifier(identifier, vs)
          || !FhirUtilityR4.matchesStatus(status, vs)
          || !FhirUtilityR4.matchesReference(reference, vs, terminology.getUri())) {
        continue;
      }

      if (code != null && code.getValue() != null
          && loincValueSetHelper.isLllgId(code.getValue())) {
        continue;
      }
      if (code != null
          && TerminologyUtility.getConcept(searchService, terminology, code.getValue()) == null) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP code mismatch = {}",
              terminology.getAbbreviation() + " " + code.getValue());
        }
        continue;
      }

      list.add(vs);
    }

    // --- Add loaded ValueSets (Subset/SubsetMember) ---
    // Prefer direct id/url lookup; avoid findAll of every ValueSet subset.
    final Set<String> memberSubsetKeys = expandSupport.getObject().findSubsetKeysByMemberCode(code);
    final List<Subset> subsets = composeSupport.findLoadedValueSetSubsets(id, url);
    for (final Subset subset : subsets) {
      final ValueSet set = FhirUtilityR4.toR4ValueSet(subset, new ArrayList<SubsetMember>(0),
          metaFlag, searchService);
      // Apply the same filtering as above
      if ((id != null && !FhirUtility.matchesIdOrCode(id.getValue(), set.getId(), subset.getCode()))
          || (url != null && !ValueSetCanonicalUtility.stripCanonicalVersion(url.getValue())
              .equals(set.getUrl()))) {
        continue;
      }
      if (date != null && !FhirUtility.compareDate(date, set.getDate())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP date mismatch = {}", set.getDate());
        }
        continue;
      }
      if (description != null && !FhirUtility.compareString(description, set.getDescription())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP description mismatch = {}", set.getDescription());
        }
        continue;
      }
      if (name != null && !FhirUtility.compareString(name, set.getName())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP name mismatch = {}", set.getName());
        }
        continue;
      }
      if (publisher != null && !FhirUtility.compareString(publisher, set.getPublisher())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP publisher mismatch = {}", set.getPublisher());
        }
        continue;
      }
      if (title != null && !FhirUtility.compareString(title, set.getTitle())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP title mismatch = {}", set.getTitle());
        }
        continue;
      }
      if (version != null && !FhirUtility.compareString(version, set.getVersion())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP version mismatch = {}", set.getVersion());
        }
        continue;
      }
      final String includesUri =
          subset.getAttributes() == null ? null : subset.getAttributes().get("fhirIncludesUri");
      if (!FhirUtilityR4.matchesIdentifier(identifier, set)
          || !FhirUtilityR4.matchesStatus(status, set)
          || !FhirUtilityR4.matchesReference(reference, set, includesUri)) {
        continue;
      }
      if (memberSubsetKeys != null && !memberSubsetKeys.contains(subset.getId())
          && !memberSubsetKeys.contains(subset.getCode())
          && !memberSubsetKeys.contains(set.getId())) {
        continue;
      }
      list.add(set);
    }

    // --- LOINC LL/LG value sets (Regenstrief mode) ---
    // Run when enabled or when search params indicate an LL/LG request (so
    // ?code=LG51018-6-2.81
    // returns the value set even if server.mode is not regenstrief).
    final boolean lllgRequested =
        (url != null && loincValueSetHelper.isLllgValueSetUrl(url.getValue()))
            || (id != null && id.getValue() != null && loincValueSetHelper.isLllgId(id.getValue()))
            || (code != null && code.getValue() != null
                && loincValueSetHelper.isLllgId(code.getValue()));
    if (loincValueSetHelper.isEnabled() || lllgRequested) {
      final Terminology loinc = loincValueSetHelper.findLoincTerminology(searchService);
      if (loinc != null) {
        String lllgId = null;
        if (url != null && loincValueSetHelper.isLllgValueSetUrl(url.getValue())) {
          lllgId = loincValueSetHelper.parseIdFromUrl(url.getValue());
        }
        if (lllgId == null && id != null && loincValueSetHelper.isLllgId(id.getValue())) {
          lllgId = id.getValue();
        }
        if (lllgId == null && code != null && code.getValue() != null
            && loincValueSetHelper.isLllgId(code.getValue())) {
          lllgId = code.getValue();
        }
        if (lllgId != null) {
          final Terminology loincForLllg =
              resolveLoincForLllg(lllgId, version, loinc, allTerminologies);
          if (loincForLllg != null) {
            final String lllgCode = LoincValueSetHelper.getBaseLllgCode(lllgId);
            final Concept lllgConcept =
                loincValueSetHelper.findLllgConcept(searchService, loincForLllg, lllgCode);
            final String valueSetId = lllgConcept != null ? lllgConcept.getId() : null;
            final ValueSet lllgVs =
                FhirUtilityR4.toR4LllgValueSet(loincForLllg, lllgCode, valueSetId, metaFlag);
            FhirUtilityR4.applyAnswerListOid(lllgVs, lllgConcept);
            FhirUtilityR4.applyLllgConceptName(lllgVs, lllgConcept);
            final boolean idUrlMatch =
                (id == null || FhirUtilityR4.matchesLllgValueSetId(id.getValue(), lllgVs))
                    && (url == null
                        || loincValueSetHelper.matchesLllgUrl(url.getValue(), lllgVs.getUrl()));
            final boolean dateMatch =
                date == null || FhirUtility.compareDate(date, lllgVs.getDate());
            final boolean versionMatch =
                version == null || FhirUtility.compareString(version, lllgVs.getVersion());
            final boolean nameMatch =
                name == null || FhirUtility.compareString(name, lllgVs.getName());
            final boolean publisherMatch =
                publisher == null || FhirUtility.compareString(publisher, lllgVs.getPublisher());
            final boolean titleMatch =
                title == null || FhirUtility.compareString(title, lllgVs.getTitle());
            final boolean descriptionMatch = description == null
                || FhirUtility.compareString(description, lllgVs.getDescription());
            final boolean identifierMatch = FhirUtilityR4.matchesIdentifier(identifier, lllgVs);
            final boolean statusMatch = FhirUtilityR4.matchesStatus(status, lllgVs);
            final boolean referenceMatch =
                FhirUtilityR4.matchesReference(reference, lllgVs, loincForLllg.getUri());
            final boolean codeMatch = code == null || code.getValue() == null
                || loincValueSetHelper.isLllgId(code.getValue()) || loincValueSetHelper
                    .hasLllgMember(searchService, loincForLllg, lllgId, code.getValue());
            if (idUrlMatch && dateMatch && versionMatch && nameMatch && publisherMatch && titleMatch
                && descriptionMatch && identifierMatch && statusMatch && referenceMatch
                && codeMatch) {
              list.add(lllgVs);
            }
          }
        } else if (id != null && id.getValue() != null && loincValueSetHelper.isEnabled()) {
          // Targeted by resource id: direct Concept get for LL/LG.
          final Concept concept = searchService.get(id.getValue(), Concept.class);
          if (concept != null && concept.getCode() != null
              && loincValueSetHelper.isLllgId(concept.getCode())) {
            Terminology loincTerm = TerminologyUtility.getTerminology(searchService,
                concept.getTerminology(), concept.getPublisher(), concept.getVersion());
            if (loincTerm == null) {
              loincTerm = loinc;
            }
            if (version != null && !version.isEmpty()
                && (loincTerm == null || !version.getValue().equals(loincTerm.getVersion()))) {
              final String requestedVersion = version.getValue();
              loincTerm = allTerminologies.stream()
                  .filter(t -> t.getUri() != null && t.getUri().contains("loinc.org"))
                  .filter(t -> requestedVersion.equals(t.getVersion())).findFirst().orElse(null);
            }
            if (loincTerm != null) {
              final ValueSet lgVs =
                  FhirUtilityR4.toR4LllgValueSetFromConcept(loincTerm, concept, metaFlag);
              final boolean versionMatch =
                  version == null || FhirUtility.compareString(version, lgVs.getVersion());
              final boolean extraMatch = FhirUtilityR4.matchesIdentifier(identifier, lgVs)
                  && FhirUtilityR4.matchesStatus(status, lgVs)
                  && FhirUtilityR4.matchesReference(reference, lgVs, loincTerm.getUri())
                  && (code == null || code.getValue() == null
                      || loincValueSetHelper.isLllgId(code.getValue())
                      || loincValueSetHelper.hasLllgMember(searchService, loincTerm,
                          concept.getCode(), code.getValue()));
              if (versionMatch && extraMatch) {
                list.add(lgVs);
              }
            }
          }
        } else if (loincValueSetHelper.isEnabled() && id == null && url == null && (code == null
            || code.getValue() == null || loincValueSetHelper.isLllgId(code.getValue()))) {
          // General listing only: enumerate LL/LG concepts when not targeting
          // id/url.
          // Cache + SingleFlight so concurrent unfiltered searches do not each
          // reload all LL/LG.
          final List<Terminology> loincTerminologies = allTerminologies.stream()
              .filter(t -> t.getUri() != null && t.getUri().contains("loinc.org")).toList();
          for (final Terminology loincTerm : loincTerminologies) {
            if (version != null && !FhirUtility.compareString(version, loincTerm.getVersion())) {
              continue;
            }
            final String terminologyKey = loincTerm.getId() != null ? loincTerm.getId()
                : TerminologyUtility.getTerminologyQuery(loincTerm.getAbbreviation(),
                    loincTerm.getPublisher(), loincTerm.getVersion());
            final String shellsKey =
                ValueSetSearchCache.buildKey(FhirVersionEnum.R4, terminologyKey, metaFlag);
            final List<ValueSet> shells = ValueSetSearchCache.getOrLoadR4(shellsKey, () -> {
              final ResultList<Concept> lllgConcepts =
                  loincValueSetHelper.findAllLllgConcepts(searchService, loincTerm, 100_000, 0);
              final List<ValueSet> built = new ArrayList<>(lllgConcepts.getItems().size());
              for (final Concept concept : lllgConcepts.getItems()) {
                if (!loincValueSetHelper.isLllgId(concept.getCode())) {
                  continue;
                }
                built.add(FhirUtilityR4.toR4LllgValueSetFromConcept(loincTerm, concept, metaFlag));
              }
              return built;
            });
            for (final ValueSet lgVs : shells) {
              final boolean idUrlMatch =
                  (id == null || FhirUtilityR4.matchesLllgValueSetId(id.getValue(), lgVs))
                      && (url == null || url.getValue().equals(lgVs.getUrl()));
              final boolean dateMatch =
                  date == null || FhirUtility.compareDate(date, lgVs.getDate());
              final boolean versionMatch =
                  version == null || FhirUtility.compareString(version, lgVs.getVersion());
              final boolean nameMatch =
                  name == null || FhirUtility.compareString(name, lgVs.getName());
              final boolean publisherMatch =
                  publisher == null || FhirUtility.compareString(publisher, lgVs.getPublisher());
              final boolean titleMatch =
                  title == null || FhirUtility.compareString(title, lgVs.getTitle());
              final boolean descriptionMatch = description == null
                  || FhirUtility.compareString(description, lgVs.getDescription());
              if (idUrlMatch && dateMatch && versionMatch && nameMatch && publisherMatch
                  && titleMatch && descriptionMatch
                  && FhirUtilityR4.matchesIdentifier(identifier, lgVs)
                  && FhirUtilityR4.matchesStatus(status, lgVs)
                  && FhirUtilityR4.matchesReference(reference, lgVs, loincTerm.getUri())) {
                list.add(lgVs);
              }
            }
          }
        }
      }
    }

    return list;

  }

  /**
   * Clamps FHIR _count for ValueSet search (max 100).
   *
   * @param count the requested count
   * @return clamped count, or null if count was null
   */
  public NumberParam clampSearchCount(final NumberParam count) {
    if (count == null || count.getValue() == null) {
      return count;
    }
    final int requested = count.getValue().intValue();
    if (requested <= 100) {
      return count;
    }
    return new NumberParam(100);
  }

  /**
   * Resolves LOINC terminology for a targeted LL/LG lookup. Version comes from
   * the search/expand param, or from an LG id suffix (e.g. LG51018-6-2.81).
   *
   * @param lllgId the LL/LG id, possibly versioned
   * @param version the search or valueSetVersion param
   * @param latestLoinc latest LOINC terminology
   * @param allTerminologies loaded terminologies
   * @return the terminology, or null if the version is not loaded or conflicts
   */
  private Terminology resolveLoincForLllg(final String lllgId, final StringParam version,
    final Terminology latestLoinc, final List<Terminology> allTerminologies) {
    final String versionFromId = LoincValueSetHelper.getVersionFromLllgId(lllgId);
    final String versionParam = version != null && !version.isEmpty() ? version.getValue() : null;
    if (versionFromId != null && versionParam != null && !versionFromId.equals(versionParam)) {
      return null;
    }
    final String requestedVersion = versionParam != null ? versionParam : versionFromId;
    if (requestedVersion == null) {
      return latestLoinc;
    }
    return allTerminologies.stream()
        .filter(t -> t.getUri() != null && t.getUri().contains("loinc.org"))
        .filter(t -> requestedVersion.equals(t.getVersion())).findFirst().orElse(null);
  }

  /**
   * Resolves LOINC terminology for an LL/LG ValueSet from meta tags or resource
   * fields.
   *
   * @param vs the value set
   * @return the terminology, or null if not found
   * @throws Exception the exception
   */
  public Terminology resolveLllgTerminology(final ValueSet vs) throws Exception {
    if (vs.getMeta() != null) {
      final String fromTerminology =
          vs.getMeta().getTag().stream().filter(t -> "fromTerminology".equals(t.getSystem()))
              .map(t -> t.getCode()).findFirst().orElse(null);
      final String fromPublisher =
          vs.getMeta().getTag().stream().filter(t -> "fromPublisher".equals(t.getSystem()))
              .map(t -> t.getCode()).findFirst().orElse(null);
      final String fromVersion =
          vs.getMeta().getTag().stream().filter(t -> "fromVersion".equals(t.getSystem()))
              .map(t -> t.getCode()).findFirst().orElse(null);
      if (fromTerminology != null && fromPublisher != null && fromVersion != null) {
        final Terminology fromMeta = TerminologyUtility.getTerminology(searchService,
            fromTerminology, fromPublisher, fromVersion);
        if (fromMeta != null) {
          return fromMeta;
        }
      }
    }
    if (vs.getPublisher() != null && vs.getVersion() != null) {
      final Terminology loinc = loincValueSetHelper.findLoincTerminology(searchService);
      if (loinc != null) {
        final Terminology fromFields = TerminologyUtility.getTerminology(searchService,
            loinc.getAbbreviation(), vs.getPublisher(), vs.getVersion());
        if (fromFields != null) {
          return fromFields;
        }
      }
    }
    return loincValueSetHelper.findLoincTerminology(searchService);
  }

}
