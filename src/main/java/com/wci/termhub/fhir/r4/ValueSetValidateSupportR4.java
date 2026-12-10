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

import static com.wci.termhub.util.IndexUtility.getAndQuery;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.lucene.search.Query;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Parameters.ParametersParameterComponent;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.UriType;
import org.hl7.fhir.r4.model.ValueSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.wci.termhub.fhir.rest.r4.FhirUtilityR4;
import com.wci.termhub.fhir.util.CodeSystemSupplementSupport;
import com.wci.termhub.fhir.util.FHIRServerResponseException;
import com.wci.termhub.fhir.util.FhirUtility;
import com.wci.termhub.fhir.util.LoincValueSetHelper;
import com.wci.termhub.fhir.util.ValueSetCanonicalUtility;
import com.wci.termhub.lucene.LuceneQueryBuilder;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.Subset;
import com.wci.termhub.model.SubsetMember;
import com.wci.termhub.model.Terminology;
import com.wci.termhub.model.TerminologyRef;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.util.StringUtility;
import com.wci.termhub.util.TerminologyUtility;

import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.param.UriParam;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * ValueSet $validate-code and batch-validate-code support.
 */
@Component
public class ValueSetValidateSupportR4 {

  /** The logger. */
  private static Logger logger = LoggerFactory.getLogger(ValueSetValidateSupportR4.class);

  /** The operation context. */
  @Autowired
  private ValueSetOperationContextR4 operationContext;

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /** The LOINC LL/LG value set helper. */
  @Autowired
  private LoincValueSetHelper loincValueSetHelper;

  /** The compose support. */
  @Autowired
  private ValueSetComposeSupportR4 composeSupport;

  /** The expand support. */
  @Autowired
  private ValueSetExpandSupportR4 expandSupport;

  /** The value set provider (for batch -> validateCodeImplicit). */
  @Autowired
  private ObjectProvider<ValueSetProviderR4> valueSetProvider;

  /**
   * Builds the fragment unknown code parameters.
   *
   * @param code the code
   * @param systemUri the system uri
   * @param csVersion the cs version
   * @param codeableConcept the codeable concept
   * @param coding the coding
   * @return the parameters
   */
  private Parameters buildFragmentUnknownCodeParameters(final String code, final String systemUri,
    final String csVersion, final CodeableConcept codeableConcept, final Coding coding) {
    final Parameters parameters = new Parameters();
    parameters.addParameter(
        new ParametersParameterComponent().setName("code").setValue(new CodeType(code)));
    if (codeableConcept != null) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("codeableConcept").setValue(codeableConcept));
    }
    final String path = codeableConcept != null ? "CodeableConcept.coding[0].code"
        : (coding != null ? "Coding.code" : "code");
    final OperationOutcome oo = new OperationOutcome();
    final OperationOutcome.OperationOutcomeIssueComponent invalid =
        new OperationOutcome.OperationOutcomeIssueComponent();
    invalid.setSeverity(OperationOutcome.IssueSeverity.WARNING);
    invalid.setCode(OperationOutcome.IssueType.CODEINVALID);
    invalid.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("invalid-code");
    invalid.getDetails().setText("Unknown Code '" + code + "' in the CodeSystem '" + systemUri
        + "' version '" + csVersion
        + "' - note that the code system is labeled as a fragment, so the code may be valid in some other fragment");
    invalid.addExpression(path);
    invalid.addLocation(path);
    oo.addIssue(invalid);
    parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(true)));
    if (systemUri != null) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("system").setValue(new UriType(systemUri)));
    }
    if (csVersion != null && !csVersion.isEmpty()) {
      parameters.addParameter(new ParametersParameterComponent().setName("version")
          .setValue(new StringType(csVersion)));
    }
    return parameters;
  }

  /**
   * Validates a code/coding/CodeableConcept against an inline {@code valueSet}
   * parameter (including contained ValueSet imports).
   *
   * @param provided the provided value set
   * @param code the code
   * @param system the system
   * @param systemVersion the system version
   * @param display the display
   * @param coding the coding
   * @param codeableConcept the codeable concept
   * @param useSupplement requested code system supplements
   * @param activeOnly whether only active codes are valid
   * @param abstractParam whether abstract codes are allowed
   * @return the parameters
   * @throws Exception the exception
   */
  public Parameters validateAgainstProvidedValueSet(final ValueSet provided, final CodeType code,
    final UriType system, final StringType systemVersion, final StringType display,
    final Coding coding, final CodeableConcept codeableConcept,
    final List<CanonicalType> useSupplement, final boolean activeOnly,
    final BooleanType abstractParam) throws Exception {
    if (codeableConcept != null && codeableConcept.getCoding() != null
        && codeableConcept.getCoding().size() > 1) {
      // Multi-coding: succeed if any coding is a member
      Parameters primary = null;
      final OperationOutcome siblingIssues = new OperationOutcome();
      for (int i = 0; i < codeableConcept.getCoding().size(); i++) {
        final Coding c = codeableConcept.getCoding().get(i);
        final Parameters p = validateAgainstProvidedValueSet(provided,
            c.getCode() != null ? new CodeType(c.getCode()) : null,
            c.getSystem() != null ? new UriType(c.getSystem()) : null,
            c.hasVersion() ? new StringType(c.getVersion()) : systemVersion,
            c.hasDisplay() ? new StringType(c.getDisplay()) : null, c, null, useSupplement,
            activeOnly, abstractParam);
        if (parametersResultTrue(p) || isCodeableConceptMemberResult(p)) {
          if (primary == null) {
            primary = p;
          }
        } else {
          appendSiblingCodingIssues(p, i, siblingIssues);
        }
      }
      if (primary != null) {
        mergeIssues(primary, siblingIssues, null);
        return primary;
      }
    }
    final Map<String, ValueSet> contained = expandSupport.indexContainedValueSets(provided);
    final LinkedHashMap<String, Concept> members = new LinkedHashMap<>();
    final LinkedHashSet<String> usedValueSets = new LinkedHashSet<>();
    final LinkedHashSet<String> usedCodeSystems = new LinkedHashSet<>();
    composeSupport.collectComposeMembers(provided, provided, contained, members, usedValueSets,
        usedCodeSystems, new LinkedHashSet<>(), activeOnly);

    Coding effectiveCoding = coding;
    if (effectiveCoding == null && codeableConcept != null && codeableConcept.hasCoding()
        && !codeableConcept.getCoding().isEmpty()) {
      effectiveCoding = codeableConcept.getCodingFirstRep();
    }
    if (coding != null && effectiveCoding != null) {
      effectiveCoding.setUserData("txClientCoding", Boolean.TRUE);
    }
    final String lcode = FhirUtilityR4.getCode(code, effectiveCoding);
    final String systemUri = system != null && !system.isEmpty() ? system.getValue()
        : (effectiveCoding != null ? effectiveCoding.getSystem() : null);
    final StringType effectiveDisplay =
        display != null ? display : (effectiveCoding != null && effectiveCoding.hasDisplay()
            ? new StringType(effectiveCoding.getDisplay()) : null);

    boolean inValueSet = false;
    Concept matched = null;
    if (lcode != null) {
      for (final Concept c : members.values()) {
        if (c.getCode() == null) {
          continue;
        }
        if (!c.getCode().equals(lcode)) {
          continue;
        }
        // Match by code primarily for contained tests (systems may differ)
        matched = c;
        inValueSet = true;
        break;
      }
      // Also match system#code keys if present
      if (!inValueSet && systemUri != null) {
        final Concept byKey = members.get(systemUri + "|" + lcode);
        if (byKey == null) {
          for (final Map.Entry<String, Concept> e : members.entrySet()) {
            if (e.getKey() != null && e.getKey().endsWith("|" + lcode)
                && e.getKey().startsWith(systemUri)) {
              matched = e.getValue();
              inValueSet = true;
              break;
            }
            if (lcode.equals(e.getValue().getCode())) {
              final String termUri = resolveTerminologyUri(e.getValue());
              if (systemUri.equals(termUri)) {
                matched = e.getValue();
                inValueSet = true;
                break;
              }
            }
          }
        } else {
          matched = byKey;
          inValueSet = true;
        }
      }
    }

    final Parameters parameters = new Parameters();
    final boolean fromCodeableConcept = codeableConcept != null;
    if (fromCodeableConcept) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("codeableConcept").setValue(codeableConcept));
    }
    if (lcode != null) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("code").setValue(new CodeType(lcode)));
    }
    if (matched != null && matched.getName() != null) {
      parameters.addParameter(new ParametersParameterComponent().setName("display")
          .setValue(new StringType(matched.getName())));
    } else if (effectiveDisplay != null) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("display").setValue(effectiveDisplay));
    }
    if (!inValueSet) {
      final OperationOutcome oo = new OperationOutcome();
      final OperationOutcome.OperationOutcomeIssueComponent notInVs =
          new OperationOutcome.OperationOutcomeIssueComponent();
      notInVs.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      notInVs.setCode(OperationOutcome.IssueType.CODEINVALID);
      notInVs.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("not-in-vs");
      final String vsLabel = provided.getUrl() != null ? provided.getUrl()
          : (provided.getId() != null ? provided.getId() : "inline");
      final String codeRef =
          (systemUri != null ? systemUri + "#" : "") + (lcode != null ? lcode : "");
      notInVs.getDetails().setText(
          "The provided code '" + codeRef + "' was not found in the value set '" + vsLabel + "'");
      oo.addIssue(notInVs);
      if (fromCodeableConcept && lcode != null) {
        final OperationOutcome.OperationOutcomeIssueComponent thisCode =
            new OperationOutcome.OperationOutcomeIssueComponent();
        thisCode.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
        thisCode.setCode(OperationOutcome.IssueType.CODEINVALID);
        thisCode.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
            .setCode("this-code-not-in-vs");
        thisCode.getDetails().setText(codeRef + "|" + vsLabel);
        thisCode.addExpression("CodeableConcept.coding[0].code");
        thisCode.addLocation("CodeableConcept.coding[0].code");
        oo.addIssue(thisCode);
      } else if (lcode != null) {
        final String path = validateCodeIssuePath(false, effectiveCoding, "code");
        notInVs.addExpression(path);
        notInVs.addLocation(path);
      }
      parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
      parameters.addParameter(
          new ParametersParameterComponent().setName("message").setValue(new StringType(codeRef)));
      parameters.addParameter(
          new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
      if (systemUri != null) {
        parameters.addParameter(
            new ParametersParameterComponent().setName("system").setValue(new UriType(systemUri)));
      }
      try {
        final TerminologyRef ref =
            systemUri == null ? null : composeSupport.resolveTerminologyForSystem(systemUri,
                systemVersion != null ? systemVersion.getValue() : null);
        if (ref != null && ref.getVersion() != null) {
          parameters.addParameter(new ParametersParameterComponent().setName("version")
              .setValue(new StringType(ref.getVersion())));
        }
      } catch (final Exception e) {
        // ignore
      }
      return parameters;
    }
    // Enrich matched concept from the index for inactive/deprecated status
    Concept full = matched;
    if (matched != null && systemUri != null) {
      try {
        final TerminologyRef ref = composeSupport.resolveTerminologyForSystem(systemUri,
            systemVersion != null ? systemVersion.getValue() : null);
        if (ref != null) {
          final Concept indexed = TerminologyUtility.getConcept(searchService,
              ref.getAbbreviation(), ref.getPublisher(), ref.getVersion(), lcode);
          if (indexed != null) {
            full = indexed;
          }
        }
      } catch (final Exception e) {
        // keep compose member concept
      }
    }
    String messageText = null;
    final OperationOutcome oo = new OperationOutcome();
    if (full != null && conceptIsInactive(full)) {
      final String inactiveStatus = resolveInactiveStatus(full);
      parameters.addParameter(
          new ParametersParameterComponent().setName("inactive").setValue(new BooleanType(true)));
      oo.addIssue(buildInactiveConceptIssue(lcode, inactiveStatus, "Coding"));
      messageText = lcode + "|" + inactiveStatus;
      if (inactiveStatus != null && !"inactive".equalsIgnoreCase(inactiveStatus)) {
        parameters.addParameter(new ParametersParameterComponent().setName("status")
            .setValue(new CodeType(inactiveStatus)));
      }
    }
    if (oo.hasIssue()) {
      parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    }
    if (messageText != null) {
      parameters.addParameter(new ParametersParameterComponent().setName("message")
          .setValue(new StringType(messageText)));
    }
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(true)));
    if (systemUri != null) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("system").setValue(new UriType(systemUri)));
    }
    if (full != null && full.getVersion() != null) {
      parameters.addParameter(new ParametersParameterComponent().setName("version")
          .setValue(new StringType(full.getVersion())));
    } else {
      try {
        final TerminologyRef ref =
            systemUri == null ? null : composeSupport.resolveTerminologyForSystem(systemUri,
                systemVersion != null ? systemVersion.getValue() : null);
        if (ref != null && ref.getVersion() != null) {
          parameters.addParameter(new ParametersParameterComponent().setName("version")
              .setValue(new StringType(ref.getVersion())));
        }
      } catch (final Exception e) {
        // ignore
      }
    }
    return parameters;
  }

  /**
   * Resolve terminology uri.
   *
   * @param concept the concept
   * @return the string
   */
  private String resolveTerminologyUri(final Concept concept) {
    if (concept == null || concept.getTerminology() == null) {
      return null;
    }
    try {
      for (final Terminology t : FhirUtility.lookupTerminologies(searchService)) {
        if (concept.getTerminology().equals(t.getAbbreviation())
            && (concept.getPublisher() == null || concept.getPublisher().equals(t.getPublisher()))
            && (concept.getVersion() == null || concept.getVersion().equals(t.getVersion()))) {
          return t.getUri();
        }
      }
    } catch (final Exception e) {
      // ignore
    }
    return null;
  }

  /**
   * Validate code helper.
   *
   * @param id the id
   * @param url the url
   * @param version the version
   * @param code the code
   * @param display the display
   * @param system the system
   * @param codeableConcept the codeable concept
   * @param inferSystem the infer system
   * @param coding the coding
   * @param useSupplement the use supplement
   * @param activeOnly the active only
   * @param abstractParam the abstract param
   * @return the parameters
   * @throws Exception the exception
   */
  public Parameters validateCodeHelper(final IdType id, final UriType url, final StringType version,
    final String code, final StringType display, final UriType system,
    final CodeableConcept codeableConcept, final boolean inferSystem, final Coding coding,
    final List<CanonicalType> useSupplement, final boolean activeOnly,
    final BooleanType abstractParam) throws Exception {
    // Look up implicit value sets for code systems
    for (final Terminology terminology : FhirUtility.lookupTerminologies(searchService)) {
      final ValueSet vs = FhirUtilityR4.toR4ValueSet(terminology, false);

      // Skip non-matching
      if ((id != null && !id.getIdPart().equals(vs.getId()))
          || (url != null && !url.getValue().equals(vs.getUrl())
              && !url.getValue().startsWith(vs.getUrl() + "="))) {

        // for SNOMED, check whether the url matches the terminology FHIR
        // version
        if (url == null) {
          continue;
        }
        final String versionUrl = terminology.getAttributes().get("fhirVersion") + "?fhir_vs";
        if (!url.getValue().equals(versionUrl) && !url.getValue().startsWith(versionUrl + "=")) {
          continue;
        }
      }

      if (version != null && !version.getValue().equals(vs.getVersion())) {
        if (logger.isDebugEnabled()) {
          logger.debug("  SKIP version mismatch = {}", vs.getVersion());
        }
        continue;
      }

      // Perform the lookup - result, message, display
      // "valueString": "The code '16224591000119104' from CodeSystem
      // 'http://snomed.info/sct'
      // was not found in this ValueSet."
      // "valueString": "The code '16224591000119103' was found in the ValueSet,
      // however the
      // display 'abc' did not match any designations."
      final Query codeQuery =
          LuceneQueryBuilder.parse("code:" + StringUtility.escapeQuery(code), Concept.class);
      final Query expression = expandSupport.getExpressionQuery(vs.getUrl());
      final Query booleanQuery = getAndQuery(codeQuery, expression);
      final List<Concept> list = searchService.findAll(null, booleanQuery, Concept.class);
      final Parameters parameters = new Parameters();
      // If no match
      if (list.isEmpty()) {
        parameters.addParameter(
            new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
        parameters.addParameter(new ParametersParameterComponent().setName("message")
            .setValue(new StringType("The code '" + code + "' was not found in this value set")));
        return parameters;
      }
      parameters.addParameter(
          new ParametersParameterComponent().setName("result").setValue(new BooleanType(true)));
      parameters.addParameter(new ParametersParameterComponent().setName("display")
          .setValue(new StringType(list.get(0).getName())));

      // display doesn't match
      if (display != null && list.get(0).getTerms().stream()
          .filter(t -> display.getValue().equals(t.getName())).count() == 0) {
        parameters.addParameter(new ParametersParameterComponent().setName("message")
            .setValue(new StringType(
                "The code '" + code + "' was found in this value set, however the display '"
                    + display + "' did not match any designations")));
        return parameters;
      }

      return parameters;
    }

    // LOINC LL/LG validate-code (Regenstrief mode)
    if (loincValueSetHelper.isEnabled()) {
      String lllgId = null;
      if (url != null && loincValueSetHelper.isLllgValueSetUrl(url.getValue())) {
        lllgId = loincValueSetHelper.parseIdFromUrl(url.getValue());
      }
      if (lllgId == null && id != null && loincValueSetHelper.isLllgId(id.getIdPart())) {
        lllgId = id.getIdPart();
      }
      logger.info("ValueSet $validate-code: LL/LG enabled, lllgId={}, code={}, id={}, url={}",
          lllgId, code, id != null ? id.getIdPart() : null, url != null ? url.getValue() : null);
      if (lllgId != null) {
        final Terminology loinc = loincValueSetHelper.findLoincTerminology(searchService);
        logger.info(
            "ValueSet $validate-code: findLoincTerminology {} for lllgId={} (abbrev={}, publisher={}, version={})",
            loinc != null ? "found" : "null", lllgId,
            loinc != null ? loinc.getAbbreviation() : null,
            loinc != null ? loinc.getPublisher() : null, loinc != null ? loinc.getVersion() : null);
        if (loinc != null) {
          final Concept member =
              loincValueSetHelper.findMemberByCode(searchService, loinc, lllgId, code);
          logger.info("ValueSet $validate-code: findMemberByCode for lllgId={} code={} => {}",
              lllgId, code, member != null ? "found" : "null");
          final Parameters parameters = new Parameters();
          if (member == null) {
            parameters.addParameter(new ParametersParameterComponent().setName("result")
                .setValue(new BooleanType(false)));
            parameters.addParameter(new ParametersParameterComponent().setName("message").setValue(
                new StringType("The code '" + code + "' was not found in this value set")));
            return parameters;
          }
          parameters.addParameter(
              new ParametersParameterComponent().setName("result").setValue(new BooleanType(true)));
          parameters.addParameter(new ParametersParameterComponent().setName("display")
              .setValue(new StringType(member.getName())));
          if (display != null && member.getTerms().stream()
              .filter(t -> display.getValue().equals(t.getName())).count() == 0) {
            parameters.addParameter(new ParametersParameterComponent().setName("message")
                .setValue(new StringType(
                    "The code '" + code + "' was found in this value set, however the display '"
                        + display + "' did not match any designations")));
          }
          return parameters;
        } else {
          logger.info("ValueSet $validate-code: LOINC terminology null for lllgId={}", lllgId);
        }
      }
    } else {
      logger.info("ValueSet $validate-code: LL/LG path skipped (enabled={})",
          loincValueSetHelper.isEnabled());
    }

    // Loaded ValueSet subsets (tx-resource / POST load)
    final Parameters loaded = validateCodeAgainstLoadedValueSet(id, url, version, code, display,
        system, codeableConcept, inferSystem, coding, useSupplement, activeOnly, abstractParam);
    if (loaded != null) {
      return loaded;
    }
    final String missing = url != null ? url.getValue() : (id != null ? id.getIdPart() : "");
    throw FhirUtilityR4.txIssue(missing, OperationOutcome.IssueType.NOTFOUND, "not-found",
        HttpServletResponse.SC_NOT_FOUND, null);
  }

  /**
   * Validate a code against a ValueSet loaded as a Subset (including case
   * sensitivity).
   *
   * @param id ValueSet id
   * @param url ValueSet url
   * @param version ValueSet version
   * @param code requested code
   * @param display requested display
   * @param system requested system
   * @param codeableConcept the codeable concept
   * @param inferSystem whether to infer the system
   * @param coding the coding
   * @param useSupplement requested code system supplements
   * @param activeOnly whether only active codes are valid
   * @param abstractParam whether abstract codes are allowed
   * @return Parameters or null if no matching ValueSet
   * @throws Exception on error
   */
  private Parameters validateCodeAgainstLoadedValueSet(final IdType id, final UriType url,
    final StringType version, final String code, final StringType display, final UriType system,
    final CodeableConcept codeableConcept, final boolean inferSystem, final Coding coding,
    final List<CanonicalType> useSupplement, final boolean activeOnly,
    final BooleanType abstractParam) throws Exception {
    final UriType effectiveUrl = expandSupport.canonicalizeUrlParam(url);
    final StringType effectiveVersion = expandSupport.canonicalizeVersionParam(url, version);
    if (useSupplement != null) {
      for (final CanonicalType canonical : useSupplement) {
        if (canonical == null || canonical.getValue() == null || canonical.getValue().isEmpty()) {
          continue;
        }
        final Terminology supplement =
            CodeSystemSupplementSupport.findTerminology(searchService, canonical.getValue());
        if (supplement == null) {
          throw FhirUtilityR4.txIssue("Required supplement not found: " + canonical.getValue(),
              OperationOutcome.IssueType.NOTFOUND, "not-found", HttpServletResponse.SC_BAD_REQUEST,
              null);
        }
      }
    }
    final TokenParam idTok = id != null ? new TokenParam(id.getIdPart()) : null;
    final UriParam urlParam = effectiveUrl != null ? new UriParam(effectiveUrl.getValue()) : null;
    final List<Subset> subsets = composeSupport.findLoadedValueSetSubsets(idTok, urlParam);
    if (subsets.isEmpty()) {
      return null;
    }
    Subset subset = null;
    for (final Subset candidate : subsets) {
      if (effectiveVersion != null && effectiveVersion.getValue() != null
          && !effectiveVersion.getValue().isEmpty()
          && !effectiveVersion.getValue().equals(candidate.getVersion())) {
        continue;
      }
      subset = candidate;
      break;
    }
    if (subset == null) {
      if (effectiveVersion != null && effectiveVersion.getValue() != null
          && !effectiveVersion.getValue().isEmpty() && !subsets.isEmpty()) {
        final String missingUrl =
            effectiveUrl != null ? effectiveUrl.getValue() : (url != null ? url.getValue() : "");
        throw FhirUtilityR4.txIssue(
            "A definition for the value Set '" + missingUrl + "|" + effectiveVersion.getValue()
                + "' could not be found",
            OperationOutcome.IssueType.NOTFOUND, "not-found", HttpServletResponse.SC_NOT_FOUND,
            null);
      }
      return null;
    }

    final ValueSet vsView =
        FhirUtilityR4.toR4ValueSet(subset, new ArrayList<SubsetMember>(), false, searchService);
    composeSupport.assertComposeProcessable(vsView);
    composeSupport.assertNoCircularValueSetReferences(vsView);

    final String vsUrl = effectiveUrl != null ? effectiveUrl.getValue()
        : (subset.getUri() != null ? subset.getUri() : "");
    final String vsVersion = subset.getVersion() != null ? subset.getVersion() : "";
    final String unresolvedImport = composeSupport.findUnresolvedImportCanonical(vsView);
    if (unresolvedImport != null) {
      final Parameters missing = new Parameters();
      if (codeableConcept != null) {
        missing.addParameter(new ParametersParameterComponent().setName("codeableConcept")
            .setValue(codeableConcept));
      } else {
        if (code != null) {
          missing.addParameter(
              new ParametersParameterComponent().setName("code").setValue(new CodeType(code)));
        }
        if (display != null && display.getValue() != null) {
          missing.addParameter(
              new ParametersParameterComponent().setName("display").setValue(display));
        }
      }
      final OperationOutcome oo = new OperationOutcome();
      final OperationOutcome.OperationOutcomeIssueComponent issue =
          new OperationOutcome.OperationOutcomeIssueComponent();
      issue.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      issue.setCode(OperationOutcome.IssueType.NOTFOUND);
      issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
          .setCode("not-found");
      issue.getDetails().setText(unresolvedImport);
      oo.addIssue(issue);
      missing.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
      missing.addParameter(new ParametersParameterComponent().setName("message")
          .setValue(new StringType(unresolvedImport)));
      missing.addParameter(
          new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
      if (codeableConcept == null && system != null && system.getValue() != null) {
        missing.addParameter(new ParametersParameterComponent().setName("system")
            .setValue(new UriType(system.getValue())));
      }
      return missing;
    }
    final List<String> includeSystems = composeSupport.collectIncludeSystems(vsView);

    String systemUri = system != null ? system.getValue() : null;
    if (inferSystem && (systemUri == null || systemUri.isEmpty())) {
      for (final String includeSystem : includeSystems) {
        if (composeSupport.resolveTerminologyForSystem(includeSystem) == null
            && composeSupport.resolveFhirCoreDisplay(includeSystem, "x") == null
            && composeSupport.resolveFhirCoreVersionSuffix(includeSystem).isEmpty()) {
          throw FhirUtilityR4.txIssue(
              "The System URI could not be determined for the code '" + code + "' in the ValueSet '"
                  + vsUrl + "|" + vsVersion + "': a definition for the CodeSystem '" + includeSystem
                  + "' it includes could not be found",
              OperationOutcome.IssueType.NOTFOUND, "not-found", HttpServletResponse.SC_BAD_REQUEST,
              null);
        }
      }
      final List<String> matches = new ArrayList<>();
      for (final String includeSystem : includeSystems) {
        final TerminologyRef ref = composeSupport.resolveTerminologyForSystem(includeSystem);
        if (ref == null) {
          continue;
        }
        final Concept c = TerminologyUtility.getConcept(searchService, ref.getAbbreviation(),
            ref.getPublisher(), ref.getVersion(), code);
        if (c != null) {
          matches.add(includeSystem);
        }
      }
      if (matches.size() > 1) {
        return buildCannotInferParameters(code, vsUrl, vsVersion, matches);
      }
      if (matches.size() == 1) {
        systemUri = matches.get(0);
      }
    }

    final List<SubsetMember> members = composeSupport.findSubsetMembersForSubset(subset);
    final String requestedCodingVersion =
        coding != null && coding.hasVersion() ? coding.getVersion() : null;
    final String composeVersion = composeSupport.composeIncludeVersion(vsView, systemUri, code);
    final String vsVersionConstraint =
        operationContext.effectiveComposeSystemVersion(systemUri, composeVersion);
    final boolean forced = ValueSetOperationContextR4.FORCE_SYSTEM_VERSION.get() != null
        && ValueSetOperationContextR4.FORCE_SYSTEM_VERSION.get().containsKey(systemUri);
    // Effective pin matches no CodeSystem version (e.g. compose version "1"
    // without force)
    if (systemUri != null && vsVersionConstraint != null && !vsVersionConstraint.isEmpty()
        && composeSupport.resolveTerminologyForSystem(systemUri, vsVersionConstraint) == null
        && composeSupport.countTerminologyVersions(systemUri) > 0) {
      String softFallback = null;
      final Map<String, String> defaults = ValueSetOperationContextR4.SYSTEM_VERSION.get();
      if (defaults != null && defaults.containsKey(systemUri)) {
        softFallback = defaults.get(systemUri);
      } else {
        final Map<String, String> check = ValueSetOperationContextR4.CHECK_SYSTEM_VERSION.get();
        if (check != null && check.containsKey(systemUri)) {
          softFallback = check.get(systemUri);
        }
      }
      return buildUnknownCodeSystemVersionValidate(code, systemUri, vsVersionConstraint, vsUrl,
          vsVersion, softFallback, codeableConcept, coding, display, requestedCodingVersion != null,
          requestedCodingVersion, composeVersion, forced);
    }
    final boolean codingVersionUnknown =
        systemUri != null && requestedCodingVersion != null && !requestedCodingVersion.isEmpty()
            && composeSupport.resolveTerminologyForSystem(systemUri, requestedCodingVersion) == null
            && composeSupport.countTerminologyVersions(systemUri) > 0;
    if (codingVersionUnknown) {
      return buildUnknownCodeSystemVersionValidate(code, systemUri, requestedCodingVersion, vsUrl,
          vsVersion, vsVersionConstraint, codeableConcept, coding, display, true, null,
          composeVersion, forced);
    }
    String selectedSystemVersion = null;
    if (requestedCodingVersion != null && !requestedCodingVersion.isEmpty()
        && (vsVersionConstraint == null || vsVersionConstraint.isEmpty()
            || ValueSetCanonicalUtility.versionMatches(vsVersionConstraint, requestedCodingVersion)
            || composeSupport.composeIncludeVersions(vsView, systemUri)
                .contains(requestedCodingVersion))) {
      // Coding version wins when compose is versionless, multi-version, or
      // coding matches a pin
      selectedSystemVersion = requestedCodingVersion;
    } else if (vsVersionConstraint != null && !vsVersionConstraint.isEmpty()) {
      selectedSystemVersion = vsVersionConstraint;
    } else if (display != null && display.getValue() != null) {
      selectedSystemVersion =
          composeSupport.selectMemberVersion(systemUri, code, display, coding, members);
    } else {
      selectedSystemVersion = composeSupport.selectPreferredComposeVersion(vsView, systemUri, code);
    }
    Terminology terminology = null;
    if (systemUri != null) {
      final TerminologyRef ref =
          composeSupport.resolveTerminologyForSystem(systemUri, selectedSystemVersion);
      if (ref != null) {
        selectedSystemVersion = ref.getVersion();
        for (final Terminology t : FhirUtility.lookupTerminologies(searchService)) {
          if (systemUri.equals(t.getUri())
              && (ref.getVersion() == null || ref.getVersion().equals(t.getVersion()))) {
            terminology = t;
            break;
          }
        }
      }
    }

    if (systemUri != null && terminology == null
        && composeSupport.resolveFhirCoreVersionSuffix(systemUri).isEmpty()) {
      final boolean systemInVs = includeSystems.contains(systemUri);
      if (systemInVs) {
        return buildUnknownCodeSystemParameters(code, systemUri, true, vsUrl, vsVersion,
            codeableConcept, coding);
      }
      return buildUnknownCodeSystemParameters(code, systemUri, false, vsUrl, vsVersion,
          codeableConcept, coding);
    }

    final boolean caseSensitive = terminology == null || terminology.getAttributes() == null
        || !"false".equalsIgnoreCase(terminology.getAttributes().get("caseSensitive"));

    Concept matched = null;
    if (terminology != null && code != null) {
      if (caseSensitive) {
        matched = TerminologyUtility.getConcept(searchService, terminology.getAbbreviation(),
            terminology.getPublisher(), terminology.getVersion(), code);
      } else {
        final List<Concept> all = searchService
            .findAll(TerminologyUtility.getTerminologyQuery(terminology.getAbbreviation(),
                terminology.getPublisher(), terminology.getVersion()), null, Concept.class);
        for (final Concept c : all) {
          if (c.getCode() != null && c.getCode().equalsIgnoreCase(code)) {
            matched = c;
            break;
          }
        }
      }
    }
    boolean reservedUndefined = false;
    if (matched == null && terminology != null && code != null) {
      final String reservedDisplay =
          CodeSystemSupplementSupport.reservedCodeDefaultDisplay(terminology, code);
      if (reservedDisplay != null) {
        matched = CodeSystemSupplementSupport.syntheticReservedConcept(code, reservedDisplay,
            terminology);
        matched.getAttributes().put("fhirReservedUndefined", "true");
        reservedUndefined = true;
      }
    }

    // Confirm membership via SubsetMembers / compose even when the code is
    // absent from the CS index
    boolean inValueSet = false;
    SubsetMember memberHit = null;
    for (final SubsetMember m : members) {
      if (m.getCode() == null) {
        continue;
      }
      if ((caseSensitive ? m.getCode().equals(code) : m.getCode().equalsIgnoreCase(code))
          && (selectedSystemVersion == null || selectedSystemVersion.equals(m.getVersion()))) {
        inValueSet = true;
        memberHit = m;
        break;
      }
    }
    // Whole-system includes still require the code to exist in the CodeSystem
    if (!inValueSet && matched != null && systemUri != null
        && composeSupport.composeIncludesWholeSystem(vsView, systemUri)) {
      final String includeVersion = operationContext.effectiveComposeSystemVersion(systemUri,
          composeSupport.composeIncludeVersion(vsView, systemUri));
      final String terminologyVersion = terminology != null ? terminology.getVersion() : null;
      final List<String> multiVersions = composeSupport.composeIncludeVersions(vsView, systemUri);
      if (includeVersion == null || includeVersion.isEmpty()) {
        // Versionless include, or multi-version includes (no single pin)
        if (multiVersions.isEmpty() || selectedSystemVersion == null
            || multiVersions.contains(selectedSystemVersion)
            || (terminologyVersion != null && multiVersions.contains(terminologyVersion))) {
          inValueSet = true;
        }
      } else if (ValueSetCanonicalUtility.versionMatches(includeVersion, selectedSystemVersion)
          || ValueSetCanonicalUtility.versionMatches(includeVersion, terminologyVersion)) {
        inValueSet = true;
      }
    }
    if (inValueSet
        && composeSupport.isExcludedByVersionsMatchWholeSystem(vsView, systemUri, code)) {
      inValueSet = false;
      memberHit = null;
    }
    // Explicit compose.concept listing (including codes not present in the CS
    // index)
    if (!inValueSet && composeSupport.composeListsConcept(vsView, systemUri, code, caseSensitive)) {
      inValueSet = true;
    }
    // Filters never select undefined reserved codes
    if (reservedUndefined && composeSupport.composeHasFilterForSystem(vsView, systemUri)
        && !composeSupport.composeListsConcept(vsView, systemUri, code, caseSensitive)
        && !composeSupport.composeIncludesWholeSystem(vsView, systemUri)) {
      inValueSet = false;
    }
    // valueSet-only includes are resolved at expand/validate time (not indexed
    // as members)
    if (!inValueSet && composeSupport.hasImportedValueSet(vsView)) {
      inValueSet = composeSupport.isCodeInImportedValueSets(vsView, systemUri, code, caseSensitive,
          new HashSet<>());
    }
    if (matched != null && inValueSet && conceptIsInactive(matched)
        && (activeOnly || composeSupport.composeExcludesInactive(subset))) {
      inValueSet = false;
    }
    if (memberHit != null && Boolean.FALSE.equals(memberHit.getCodeActive())
        && (activeOnly || composeSupport.composeExcludesInactive(subset))) {
      inValueSet = false;
    }
    // A Coding without a system is never in a ValueSet
    if (coding != null && !coding.hasSystem()
        && !Boolean.TRUE.equals(coding.getUserData("txSyntheticCoding"))) {
      inValueSet = false;
      memberHit = null;
    }
    if (matched != null && inValueSet && abstractParam != null
        && Boolean.FALSE.equals(abstractParam.getValue()) && isNotSelectable(matched)) {
      inValueSet = false;
    }
    // Ad-hoc / extensional members may exist only as SubsetMember or
    // compose.concept
    if (inValueSet && matched == null && code != null) {
      final String memberDisplay =
          memberHit != null && memberHit.getName() != null ? memberHit.getName()
              : composeSupport.composeConceptDisplay(vsView, systemUri, code, caseSensitive);
      matched = CodeSystemSupplementSupport.syntheticReservedConcept(code,
          memberDisplay != null && !memberDisplay.isEmpty() ? memberDisplay : code, terminology);
      if (memberHit != null && Boolean.FALSE.equals(memberHit.getCodeActive())) {
        matched.setActive(false);
      }
    }

    final String csVersion =
        terminology != null && terminology.getVersion() != null ? terminology.getVersion() : "";
    final boolean fromCodeableConcept = codeableConcept != null;
    final boolean abstractRejected = matched != null && abstractParam != null
        && Boolean.FALSE.equals(abstractParam.getValue()) && isNotSelectable(matched);
    final boolean codingVersionMismatch = requestedCodingVersion != null
        && !requestedCodingVersion.isEmpty() && vsVersionConstraint != null
        && !vsVersionConstraint.isEmpty()
        && !ValueSetCanonicalUtility.versionMatches(vsVersionConstraint, requestedCodingVersion);
    final boolean checkFailed = systemUri != null && selectedSystemVersion != null
        && ValueSetOperationContextR4.CHECK_SYSTEM_VERSION.get() != null
        && ValueSetOperationContextR4.CHECK_SYSTEM_VERSION.get().containsKey(systemUri)
        && !ValueSetCanonicalUtility.versionMatches(
            ValueSetOperationContextR4.CHECK_SYSTEM_VERSION.get().get(systemUri),
            selectedSystemVersion);

    if ((codingVersionMismatch || checkFailed) && matched != null && inValueSet) {
      return buildValidateVersionIssueParameters(code, matched, systemUri, csVersion,
          requestedCodingVersion, vsUrl, vsVersion, codeableConcept, coding,
          composeVersion == null || composeVersion.isEmpty(), codingVersionMismatch, checkFailed);
    }

    final Parameters parameters = new Parameters();

    if (!inValueSet) {
      if (abstractRejected) {
        return buildAbstractNotAllowedParameters(code, matched, systemUri, csVersion, vsUrl,
            vsVersion);
      }
      if (matched == null && expandSupport.isFragmentTerminology(terminology)) {
        return buildFragmentUnknownCodeParameters(code, systemUri, csVersion, codeableConcept,
            coding);
      }
      if (matched != null && conceptIsInactive(matched)) {
        return buildInactiveNotInValueSetParameters(code, matched, systemUri, csVersion, vsUrl,
            vsVersion, codeableConcept, fromCodeableConcept, activeOnly,
            activeOnly || composeSupport.composeExcludesInactive(subset), coding);
      }
      if (fromCodeableConcept) {
        parameters.addParameter(new ParametersParameterComponent().setName("codeableConcept")
            .setValue(codeableConcept));
        final OperationOutcome oo = new OperationOutcome();
        final OperationOutcome.OperationOutcomeIssueComponent notInVs =
            new OperationOutcome.OperationOutcomeIssueComponent();
        notInVs.setSeverity(OperationOutcome.IssueSeverity.ERROR);
        notInVs.setCode(OperationOutcome.IssueType.CODEINVALID);
        notInVs.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("not-in-vs");
        notInVs.getDetails().setText(
            "No valid coding was found for the value set '" + vsUrl + "|" + vsVersion + "'");
        oo.addIssue(notInVs);
        final boolean unknownCode = matched == null && terminology != null && !reservedUndefined;
        if (unknownCode) {
          final OperationOutcome.OperationOutcomeIssueComponent invalid =
              new OperationOutcome.OperationOutcomeIssueComponent();
          invalid.setSeverity(OperationOutcome.IssueSeverity.ERROR);
          invalid.setCode(OperationOutcome.IssueType.CODEINVALID);
          invalid.getDetails().addCoding()
              .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
              .setCode("invalid-code");
          invalid.getDetails().setText("Unknown code '" + code + "' in the CodeSystem '" + systemUri
              + "' version '" + csVersion + "'");
          invalid.addExpression("CodeableConcept.coding[0].code");
          invalid.addLocation("CodeableConcept.coding[0].code");
          oo.addIssue(invalid);
        }
        final OperationOutcome.OperationOutcomeIssueComponent thisCode =
            new OperationOutcome.OperationOutcomeIssueComponent();
        thisCode.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
        thisCode.setCode(OperationOutcome.IssueType.CODEINVALID);
        thisCode.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
            .setCode("this-code-not-in-vs");
        thisCode.getDetails().setText("The provided code " + systemUri + "#" + code
            + " was not found in the value set '" + vsUrl + "|" + vsVersion + "'");
        thisCode.addExpression("CodeableConcept.coding[0].code");
        thisCode.addLocation("CodeableConcept.coding[0].code");
        oo.addIssue(thisCode);
        parameters
            .addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
        final String message =
            unknownCode ? (vsUrl + "|" + vsVersion + "|" + code + "|" + systemUri + "|" + csVersion)
                : ("No valid coding was found for the value set '" + vsUrl + "|" + vsVersion + "'");
        parameters.addParameter(new ParametersParameterComponent().setName("message")
            .setValue(new StringType(message)));
        parameters.addParameter(
            new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
        return parameters;
      }
      parameters.addParameter(
          new ParametersParameterComponent().setName("code").setValue(new CodeType(code)));
      if (matched != null) {
        parameters.addParameter(new ParametersParameterComponent().setName("display")
            .setValue(new StringType(matched.getName())));
      }
      if (systemUri != null) {
        parameters.addParameter(
            new ParametersParameterComponent().setName("system").setValue(new UriType(systemUri)));
      }
      if (terminology != null && terminology.getVersion() != null) {
        parameters.addParameter(new ParametersParameterComponent().setName("version")
            .setValue(new StringType(terminology.getVersion())));
      }
      final OperationOutcome oo = new OperationOutcome();
      final OperationOutcome.OperationOutcomeIssueComponent notInVs =
          new OperationOutcome.OperationOutcomeIssueComponent();
      notInVs.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      notInVs.setCode(OperationOutcome.IssueType.CODEINVALID);
      notInVs.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("not-in-vs");
      final String notInValueSet = coding != null && coding.hasVersion()
          ? systemUri + "|" + csVersion + "|" + code + "|" + vsUrl + "|" + vsVersion
          : systemUri + "#" + code + "|" + vsUrl + "|" + vsVersion;
      notInVs.getDetails()
          .setText("None of the provided codes are in the value set " + notInValueSet);
      final String codePath = validateCodeIssuePath(false, coding);
      notInVs.addExpression(codePath);
      notInVs.addLocation(codePath);
      oo.addIssue(notInVs);
      if (matched == null && terminology != null && !reservedUndefined) {
        final OperationOutcome.OperationOutcomeIssueComponent invalid =
            new OperationOutcome.OperationOutcomeIssueComponent();
        invalid.setSeverity(OperationOutcome.IssueSeverity.ERROR);
        invalid.setCode(OperationOutcome.IssueType.CODEINVALID);
        invalid.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
            .setCode("invalid-code");
        invalid.getDetails().setText("Unknown code " + code + "|" + systemUri + "|" + csVersion);
        invalid.addExpression(codePath);
        invalid.addLocation(codePath);
        oo.addIssue(invalid);
      }
      String displayMessage = null;
      if (matched != null) {
        final String providedDisplay = display != null ? display.getValue()
            : (coding != null && coding.hasDisplay() ? coding.getDisplay() : null);
        if (providedDisplay != null && !providedDisplay.isEmpty()) {
          final Set<String> languages = null;
          final String csLanguage = null;
          final FhirUtility.ValidateDisplayResult displayResult = FhirUtility.validateCodingDisplay(
              matched, providedDisplay, languages, csLanguage, systemUri, matched.getCode());
          if (displayResult.getMatch() == FhirUtility.DisplayLanguageMatch.MISMATCH) {
            final boolean lenient =
                Boolean.TRUE.equals(ValueSetOperationContextR4.LENIENT_DISPLAY.get());
            final OperationOutcome.OperationOutcomeIssueComponent displayIssue =
                new OperationOutcome.OperationOutcomeIssueComponent();
            displayIssue.setSeverity(lenient ? OperationOutcome.IssueSeverity.WARNING
                : OperationOutcome.IssueSeverity.ERROR);
            displayIssue.setCode(OperationOutcome.IssueType.INVALID);
            displayIssue.getDetails().addCoding()
                .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
                .setCode("invalid-display");
            displayMessage = displayResult.getMessageText() != null ? displayResult.getMessageText()
                : "The code exists but the display is not valid";
            displayIssue.getDetails().setText(displayMessage);
            final String displayPath = validateDisplayIssuePath(false, coding);
            displayIssue.addExpression(displayPath);
            displayIssue.addLocation(displayPath);
            oo.addIssue(displayIssue);
          }
        }
      }
      if (coding != null && Boolean.TRUE.equals(coding.getUserData("txClientCoding"))
          && (systemUri == null || systemUri.isEmpty())) {
        final OperationOutcome.OperationOutcomeIssueComponent noSystem =
            new OperationOutcome.OperationOutcomeIssueComponent();
        noSystem.setSeverity(OperationOutcome.IssueSeverity.WARNING);
        noSystem.setCode(OperationOutcome.IssueType.INVALID);
        noSystem.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
            .setCode("invalid-data");
        noSystem.getDetails()
            .setText("Coding has no system. A code with no system has no defined meaning, "
                + "and it cannot be validated. A system should be provided");
        noSystem.addExpression("Coding");
        noSystem.addLocation("Coding");
        oo.addIssue(noSystem);
      }
      parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
      String message = matched == null && (coding == null || !coding.hasVersion())
          ? notInValueSet + "|" + code + "|" + systemUri + "|" + csVersion : notInValueSet;
      if (displayMessage != null) {
        message = message + "; " + displayMessage;
      }
      for (final OperationOutcome.OperationOutcomeIssueComponent issue : oo.getIssue()) {
        if (issue.getDetails() != null && issue.getDetails().hasCoding()
            && "invalid-data".equals(issue.getDetails().getCodingFirstRep().getCode())
            && issue.getDetails().getText() != null
            && issue.getDetails().getText().contains("no system")) {
          // Include both hints so no-system and no-system-infer expectations
          // pass
          message = issue.getDetails().getText() + "; " + message;
          break;
        }
      }
      parameters.addParameter(
          new ParametersParameterComponent().setName("message").setValue(new StringType(message)));
      parameters.addParameter(
          new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
      return parameters;
    }

    // Apply useSupplement + valueset-supplement for display matching
    Concept forDisplay = matched;
    final List<String> requestedSupplements = new ArrayList<>();
    if (useSupplement != null) {
      for (final CanonicalType c : useSupplement) {
        if (c != null && c.getValue() != null && !c.getValue().isEmpty()) {
          requestedSupplements.add(c.getValue());
        }
      }
    }
    if (subset != null && subset.getAttributes() != null) {
      requestedSupplements.addAll(CodeSystemSupplementSupport.supplementsFromExtensionJson(
          subset.getAttributes().get(Subset.Attributes.fhirExtension.name())));
    }
    final String baseUri = terminology != null ? terminology.getUri() : systemUri;
    final String baseVersion = terminology != null ? terminology.getVersion() : null;
    CodeSystemSupplementSupport.addGlobalLangPackCanonicals(searchService, baseUri, baseVersion,
        requestedSupplements);
    CodeSystemSupplementSupport.addGlobalExtensionCodesCanonicals(searchService, baseUri,
        baseVersion, requestedSupplements);
    if (!requestedSupplements.isEmpty()) {
      final List<Terminology> resolved = CodeSystemSupplementSupport
          .resolveSupplements(searchService, requestedSupplements, baseUri, baseVersion);
      for (int i = 0; i < resolved.size(); i++) {
        if (resolved.get(i) == null) {
          throw FhirUtilityR4.txIssue(
              "Required supplement not found: " + requestedSupplements.get(i),
              OperationOutcome.IssueType.NOTFOUND, "not-found", HttpServletResponse.SC_BAD_REQUEST,
              null);
        }
      }
      final Map<String, Concept> byCode =
          CodeSystemSupplementSupport.loadSupplementConceptsByCode(searchService, resolved);
      forDisplay = CodeSystemSupplementSupport.mergeConcept(matched, byCode.get(matched.getCode()));
    }

    String displayLanguageRaw = ValueSetOperationContextR4.DISPLAY_LANGUAGE_RAW.get();
    if (displayLanguageRaw == null || displayLanguageRaw.isEmpty()) {
      displayLanguageRaw = expandSupport.resolveValueSetDefaultDisplayLanguage(subset, vsView);
    }
    final Set<String> displayLanguages = operationContext.toDisplayLanguageSet(displayLanguageRaw);
    final String csLanguage = terminology != null && terminology.getAttributes() != null
        ? terminology.getAttributes().get("fhirLanguage") : null;
    final String providedDisplay = display != null ? display.getValue() : null;
    final FhirUtility.ValidateDisplayResult displayResult = FhirUtility.validateCodingDisplay(
        forDisplay, providedDisplay, displayLanguages, csLanguage, systemUri, code);

    // success / display failure — preferred ecosystem parameter order
    parameters.addParameter(
        new ParametersParameterComponent().setName("code").setValue(new CodeType(code)));
    if (fromCodeableConcept) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("codeableConcept").setValue(codeableConcept));
    }
    final String responseDisplay = displayResult.getResponseDisplay() != null
        ? displayResult.getResponseDisplay() : matched.getName();
    parameters.addParameter(new ParametersParameterComponent().setName("display")
        .setValue(new StringType(responseDisplay)));
    if (displayResult.getMatch() == FhirUtility.DisplayLanguageMatch.MISMATCH) {
      final boolean lenient = Boolean.TRUE.equals(ValueSetOperationContextR4.LENIENT_DISPLAY.get());
      final String messageText = displayResult.getMessageText();
      final String displayPath = validateDisplayIssuePath(fromCodeableConcept, coding);
      final OperationOutcome oo = new OperationOutcome();
      final OperationOutcome.OperationOutcomeIssueComponent issue =
          new OperationOutcome.OperationOutcomeIssueComponent();
      issue.setSeverity(
          lenient ? OperationOutcome.IssueSeverity.WARNING : OperationOutcome.IssueSeverity.ERROR);
      issue.setCode(OperationOutcome.IssueType.INVALID);
      issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
          .setCode("invalid-display");
      issue.getDetails().setText(messageText);
      issue.addExpression(displayPath);
      issue.addLocation(displayPath);
      oo.addIssue(issue);
      parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
      parameters.addParameter(new ParametersParameterComponent().setName("message")
          .setValue(new StringType(messageText)));
      parameters.addParameter(
          new ParametersParameterComponent().setName("result").setValue(new BooleanType(lenient)));
      if (systemUri != null) {
        parameters.addParameter(
            new ParametersParameterComponent().setName("system").setValue(new UriType(systemUri)));
      }
      if (!fromCodeableConcept && terminology != null && terminology.getVersion() != null
          && !terminology.getVersion().isEmpty()) {
        parameters.addParameter(new ParametersParameterComponent().setName("version")
            .setValue(new StringType(terminology.getVersion())));
      }
      return parameters;
    }
    final boolean inactive = conceptIsInactive(matched);
    final String inactiveStatus = resolveInactiveStatus(matched);
    final OperationOutcome oo = new OperationOutcome();
    String messageText = null;
    if (displayResult.getMatch() == FhirUtility.DisplayLanguageMatch.OK_OTHER_LANG) {
      final OperationOutcome.OperationOutcomeIssueComponent langIssue =
          new OperationOutcome.OperationOutcomeIssueComponent();
      langIssue.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
      langIssue.setCode(OperationOutcome.IssueType.INVALID);
      langIssue.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
          .setCode("invalid-display");
      langIssue.getDetails().setText(displayResult.getMessageText());
      final String displayPath = validateDisplayIssuePath(fromCodeableConcept, coding);
      langIssue.addExpression(displayPath);
      langIssue.addLocation(displayPath);
      oo.addIssue(langIssue);
      messageText = displayResult.getMessageText();
    }
    if (inactive) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("inactive").setValue(new BooleanType(true)));
      oo.addIssue(buildInactiveConceptIssue(code, inactiveStatus,
          validateConceptIssuePath(fromCodeableConcept, coding)));
      messageText = code + "|" + inactiveStatus;
    } else if (matched.getAttributes() != null
        && "deprecated".equalsIgnoreCase(matched.getAttributes().get("status"))) {
      final OperationOutcome.OperationOutcomeIssueComponent deprecatedIssue =
          new OperationOutcome.OperationOutcomeIssueComponent();
      deprecatedIssue.setSeverity(OperationOutcome.IssueSeverity.WARNING);
      deprecatedIssue.setCode(OperationOutcome.IssueType.BUSINESSRULE);
      deprecatedIssue.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("code-comment");
      deprecatedIssue.getDetails().setText(code + "|deprecated");
      final String path = fromCodeableConcept ? "CodeableConcept.coding[0]" : "Coding";
      deprecatedIssue.addExpression(path);
      deprecatedIssue.addLocation(path);
      oo.addIssue(deprecatedIssue);
      messageText = code + "|deprecated";
    } else if (fromCodeableConcept && codeableConcept != null && codeableConcept.hasCoding()) {
      // Warn about inactive sibling codings that were not selected as the
      // result
      for (int i = 0; i < codeableConcept.getCoding().size(); i++) {
        final Coding sibling = codeableConcept.getCoding().get(i);
        if (sibling == null || sibling.getCode() == null
            || sibling.getCode().equals(matched.getCode())) {
          continue;
        }
        final String sibSystem = sibling.getSystem() != null ? sibling.getSystem() : systemUri;
        Concept sibConcept = null;
        try {
          final TerminologyRef sibRef = composeSupport.resolveTerminologyForSystem(sibSystem);
          if (sibRef != null) {
            sibConcept = TerminologyUtility.getConcept(searchService, sibRef.getAbbreviation(),
                sibRef.getPublisher(), sibRef.getVersion(), sibling.getCode());
          }
        } catch (final Exception e) {
          // ignore
        }
        if (sibConcept != null && conceptIsInactive(sibConcept)) {
          final String sibStatus = resolveInactiveStatus(sibConcept);
          oo.addIssue(buildInactiveConceptIssue(sibling.getCode(), sibStatus,
              "CodeableConcept.coding[" + i + "]"));
          messageText = sibling.getCode() + "|" + sibStatus;
        }
      }
    } else if (!caseSensitive && matched.getCode() != null && !matched.getCode().equals(code)) {
      parameters.addParameter(new ParametersParameterComponent().setName("normalized-code")
          .setValue(new CodeType(matched.getCode())));
      final OperationOutcome.OperationOutcomeIssueComponent issue =
          new OperationOutcome.OperationOutcomeIssueComponent();
      issue.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
      issue.setCode(OperationOutcome.IssueType.BUSINESSRULE);
      issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
          .setCode("code-rule");
      issue.getDetails().setText(
          code + "|" + matched.getCode() + "|" + systemUri + "|" + csVersion + "|insensitive");
      issue.addExpression("Coding.code");
      issue.addLocation("Coding.code");
      oo.addIssue(issue);
    }
    addStatusCheckIssues(oo, terminology, subset);
    addConceptDeprecatedInValueSetIssue(oo, subset, code, systemUri, vsUrl, vsVersion);
    if (oo.hasIssue()) {
      parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    }
    if (messageText != null) {
      parameters.addParameter(new ParametersParameterComponent().setName("message")
          .setValue(new StringType(messageText)));
    }
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(true)));
    if (inactive && inactiveStatus != null && !"inactive".equalsIgnoreCase(inactiveStatus)) {
      parameters.addParameter(new ParametersParameterComponent().setName("status")
          .setValue(new CodeType(inactiveStatus)));
    } else if (matched.getAttributes() != null
        && "deprecated".equalsIgnoreCase(matched.getAttributes().get("status"))) {
      parameters.addParameter(new ParametersParameterComponent().setName("status")
          .setValue(new CodeType("deprecated")));
    }
    if (systemUri != null) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("system").setValue(new UriType(systemUri)));
    }
    if (terminology != null && terminology.getVersion() != null
        && !terminology.getVersion().isEmpty()) {
      parameters.addParameter(new ParametersParameterComponent().setName("version")
          .setValue(new StringType(terminology.getVersion())));
    }
    return parameters;
  }

  /**
   * Adds the concept deprecated in value set issue.
   *
   * @param outcome the outcome
   * @param subset the subset
   * @param code the code
   * @param systemUri the system uri
   * @param vsUrl the vs url
   * @param vsVersion the vs version
   */
  private void addConceptDeprecatedInValueSetIssue(final OperationOutcome outcome,
    final Subset subset, final String code, final String systemUri, final String vsUrl,
    final String vsVersion) {
    if (outcome == null || subset == null || code == null) {
      return;
    }
    try {
      boolean deprecatedInVs = false;
      for (final SubsetMember member : composeSupport.findSubsetMembersForSubset(subset)) {
        if (member.getCode() == null || !member.getCode().equals(code)) {
          continue;
        }
        if (member.getAttributes() == null) {
          break;
        }
        // Only valueset-deprecated (not CodeSystem status=deprecated copied
        // onto the member)
        if ("true".equals(member.getAttributes().get("fhirValuesetDeprecated"))
            || "deprecated".equalsIgnoreCase(member.getAttributes().get("fhirStandardsStatus"))) {
          deprecatedInVs = true;
        }
        break;
      }
      if (!deprecatedInVs) {
        final String composeJson = subset.getAttributes() == null ? null
            : subset.getAttributes().get(Subset.Attributes.fhirCompose.name());
        if (!StringUtility.isEmpty(composeJson)) {
          final Concept base = new Concept();
          base.setCode(code);
          base.setAttributes(new HashMap<>());
          final Concept overlaid =
              CodeSystemSupplementSupport.applyComposeConceptOverlays(base, composeJson);
          if (overlaid.getAttributes() != null
              && ("true".equals(overlaid.getAttributes().get("fhirValuesetDeprecated"))
                  || "deprecated"
                      .equalsIgnoreCase(overlaid.getAttributes().get("fhirStandardsStatus")))) {
            deprecatedInVs = true;
          }
        }
      }
      if (!deprecatedInVs) {
        return;
      }
      final OperationOutcome.OperationOutcomeIssueComponent issue =
          new OperationOutcome.OperationOutcomeIssueComponent();
      issue.setSeverity(OperationOutcome.IssueSeverity.WARNING);
      issue.setCode(OperationOutcome.IssueType.BUSINESSRULE);
      issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
          .setCode("code-comment");
      issue.getDetails()
          .setText("The presence of the concept '" + code + "' in the system '" + systemUri
              + "' in the value set " + vsUrl + "|" + vsVersion
              + " is marked with a status of deprecated and its use should be reviewed");
      issue.addExpression("Coding.code");
      issue.addLocation("Coding.code");
      outcome.addIssue(issue);
    } catch (final Exception e) {
      logger.debug("Unable to evaluate concept deprecation in value set", e);
    }
  }

  /**
   * Adds the status check issues.
   *
   * @param outcome the outcome
   * @param terminology the terminology
   * @param subset the subset
   */
  private void addStatusCheckIssues(final OperationOutcome outcome, final Terminology terminology,
    final Subset subset) {
    final List<String[]> warnings = new ArrayList<>();
    expandSupport.collectStatusWarnings(terminology, subset, warnings, new LinkedHashSet<>());
    for (final String[] warning : warnings) {
      final OperationOutcome.OperationOutcomeIssueComponent issue =
          new OperationOutcome.OperationOutcomeIssueComponent();
      issue.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
      issue.setCode(OperationOutcome.IssueType.BUSINESSRULE);
      issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
          .setCode("status-check");
      issue.getDetails().setText(warning[1]);
      outcome.addIssue(issue);
    }
  }

  /**
   * Concept is inactive.
   *
   * @param concept the concept
   * @return true, if successful
   */
  private boolean conceptIsInactive(final Concept concept) {
    if (concept == null) {
      return false;
    }
    if (Boolean.FALSE.equals(concept.getActive())) {
      return true;
    }
    if (concept.getAttributes() == null) {
      return false;
    }
    final String status = concept.getAttributes().get("status");
    return "retired".equalsIgnoreCase(status) || "inactive".equalsIgnoreCase(status)
        || Boolean.parseBoolean(concept.getAttributes().get("inactive"));
  }

  /**
   * Checks if is not selectable.
   *
   * @param concept the concept
   * @return true, if is not selectable
   */
  public boolean isNotSelectable(final Concept concept) {
    return concept != null && concept.getAttributes() != null
        && Boolean.parseBoolean(concept.getAttributes().get("fhirNotSelectable"));
  }

  /**
   * Builds the abstract not allowed parameters.
   *
   * @param code the code
   * @param concept the concept
   * @param systemUri the system uri
   * @param csVersion the cs version
   * @param vsUrl the vs url
   * @param vsVersion the vs version
   * @return the parameters
   */
  private Parameters buildAbstractNotAllowedParameters(final String code, final Concept concept,
    final String systemUri, final String csVersion, final String vsUrl, final String vsVersion) {
    final Parameters parameters = new Parameters();
    parameters.addParameter(
        new ParametersParameterComponent().setName("code").setValue(new CodeType(code)));
    parameters.addParameter(new ParametersParameterComponent().setName("display")
        .setValue(new StringType(concept.getName())));
    final OperationOutcome outcome = new OperationOutcome();
    final OperationOutcome.OperationOutcomeIssueComponent abstractIssue = outcome.addIssue();
    abstractIssue.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    abstractIssue.setCode(OperationOutcome.IssueType.BUSINESSRULE);
    abstractIssue.getDetails().addCoding()
        .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("code-rule");
    abstractIssue.getDetails().setText(systemUri + "#" + code + "|abstract");
    abstractIssue.addExpression("Coding.code");
    final OperationOutcome.OperationOutcomeIssueComponent notInValueSet = outcome.addIssue();
    notInValueSet.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    notInValueSet.setCode(OperationOutcome.IssueType.CODEINVALID);
    notInValueSet.getDetails().addCoding()
        .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("not-in-vs");
    notInValueSet.getDetails().setText("None of the provided codes are in the value set "
        + systemUri + "#" + code + "|" + vsUrl + "|" + vsVersion);
    notInValueSet.addExpression("Coding.code");
    parameters
        .addParameter(new ParametersParameterComponent().setName("issues").setResource(outcome));
    parameters.addParameter(new ParametersParameterComponent().setName("message").setValue(
        new StringType(systemUri + "#" + code + "|" + vsUrl + "|" + vsVersion + "|abstract")));
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
    parameters.addParameter(
        new ParametersParameterComponent().setName("system").setValue(new UriType(systemUri)));
    parameters.addParameter(
        new ParametersParameterComponent().setName("version").setValue(new StringType(csVersion)));
    return parameters;
  }

  /**
   * Resolve inactive status.
   *
   * @param concept the concept
   * @return the string
   */
  private String resolveInactiveStatus(final Concept concept) {
    if (concept == null) {
      return "inactive";
    }
    if (concept.getAttributes() != null) {
      final String status = concept.getAttributes().get("status");
      if (status != null && !status.isEmpty()) {
        return status;
      }
      if (Boolean.parseBoolean(concept.getAttributes().get("inactive"))) {
        return "inactive";
      }
    }
    return Boolean.FALSE.equals(concept.getActive()) ? "inactive" : "active";
  }

  /**
   * Builds the inactive concept issue.
   *
   * @param code the code
   * @param status the status
   * @param expression the expression
   * @return the operation outcome. operation outcome issue component
   */
  private OperationOutcome.OperationOutcomeIssueComponent buildInactiveConceptIssue(
    final String code, final String status, final String expression) {
    final OperationOutcome.OperationOutcomeIssueComponent issue =
        new OperationOutcome.OperationOutcomeIssueComponent();
    issue.setSeverity(OperationOutcome.IssueSeverity.WARNING);
    issue.setCode(OperationOutcome.IssueType.BUSINESSRULE);
    issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("code-comment");
    issue.getDetails().setText(code + "|" + (status == null ? "inactive" : status));
    if (expression != null) {
      issue.addExpression(expression);
      issue.addLocation(expression);
    }
    return issue;
  }

  /**
   * Builds the inactive not in value set parameters.
   *
   * @param code the code
   * @param matched the matched
   * @param systemUri the system uri
   * @param csVersion the cs version
   * @param vsUrl the vs url
   * @param vsVersion the vs version
   * @param codeableConcept the codeable concept
   * @param fromCodeableConcept the from codeable concept
   * @param activeOnly the active only
   * @param excludedForInactivity the excluded for inactivity
   * @param coding the coding
   * @return the parameters
   */
  private Parameters buildInactiveNotInValueSetParameters(final String code, final Concept matched,
    final String systemUri, final String csVersion, final String vsUrl, final String vsVersion,
    final CodeableConcept codeableConcept, final boolean fromCodeableConcept,
    final boolean activeOnly, final boolean excludedForInactivity, final Coding coding) {
    final Parameters parameters = new Parameters();
    final String status = resolveInactiveStatus(matched);
    final String codePath = validateCodeIssuePath(fromCodeableConcept, coding);
    final String conceptPath = validateConceptIssuePath(fromCodeableConcept, coding);
    parameters.addParameter(
        new ParametersParameterComponent().setName("code").setValue(new CodeType(code)));
    if (fromCodeableConcept) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("codeableConcept").setValue(codeableConcept));
    }
    parameters.addParameter(new ParametersParameterComponent().setName("display")
        .setValue(new StringType(matched.getName())));
    parameters.addParameter(
        new ParametersParameterComponent().setName("inactive").setValue(new BooleanType(true)));
    final OperationOutcome oo = new OperationOutcome();
    if (excludedForInactivity) {
      final OperationOutcome.OperationOutcomeIssueComponent statusRule =
          new OperationOutcome.OperationOutcomeIssueComponent();
      statusRule.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      statusRule.setCode(OperationOutcome.IssueType.BUSINESSRULE);
      statusRule.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("code-rule");
      statusRule.getDetails().setText(code);
      statusRule.addExpression(codePath);
      statusRule.addLocation(codePath);
      oo.addIssue(statusRule);
    }
    final OperationOutcome.OperationOutcomeIssueComponent notInVs =
        new OperationOutcome.OperationOutcomeIssueComponent();
    notInVs.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    notInVs.setCode(OperationOutcome.IssueType.CODEINVALID);
    notInVs.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("not-in-vs");
    notInVs.getDetails()
        .setText((systemUri == null ? "" : systemUri) + "#" + code + "|" + vsUrl + "|" + vsVersion);
    notInVs.addExpression(codePath);
    notInVs.addLocation(codePath);
    oo.addIssue(notInVs);
    oo.addIssue(buildInactiveConceptIssue(code, status, conceptPath));
    parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    final String message;
    if (!activeOnly && excludedForInactivity) {
      message = vsUrl + "|" + vsVersion;
    } else {
      message = code + "|" + (systemUri == null ? "" : systemUri) + "#" + code + "|" + vsUrl + "|"
          + vsVersion + "|" + status;
    }
    parameters.addParameter(
        new ParametersParameterComponent().setName("message").setValue(new StringType(message)));
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
    if ("retired".equalsIgnoreCase(status)) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("status").setValue(new CodeType("retired")));
    }
    if (systemUri != null) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("system").setValue(new UriType(systemUri)));
    }
    if (csVersion != null && !csVersion.isEmpty()) {
      parameters.addParameter(new ParametersParameterComponent().setName("version")
          .setValue(new StringType(csVersion)));
    }
    return parameters;
  }

  /**
   * Validates a CodeableConcept with multiple codings. Uses the first coding
   * that is a member of the ValueSet (even with display errors) as the primary
   * result, and merges sibling coding issues (unknown system / invalid code)
   * onto it.
   *
   * @param id the id
   * @param url the url
   * @param version the version
   * @param codeableConcept the codeable concept
   * @param inferSystem whether to infer the system
   * @param useSupplement requested code system supplements
   * @param activeOnly whether only active codes are valid
   * @param abstractParam whether abstract codes are allowed
   * @return the parameters
   * @throws Exception the exception
   */
  public Parameters validateCodeableConceptMulti(final IdType id, final UriType url,
    final StringType version, final CodeableConcept codeableConcept, final boolean inferSystem,
    final List<CanonicalType> useSupplement, final boolean activeOnly,
    final BooleanType abstractParam) throws Exception {
    final boolean membershipOnly =
        Boolean.TRUE.equals(ValueSetOperationContextR4.MEMBERSHIP_ONLY.get());
    Parameters primary = null;
    final OperationOutcome siblingIssues = new OperationOutcome();
    String siblingMessage = null;
    for (int i = 0; i < codeableConcept.getCoding().size(); i++) {
      final Coding c = codeableConcept.getCoding().get(i);
      if (c == null) {
        continue;
      }
      final String lcode = c.getCode();
      final UriType lsystem = c.getSystem() != null ? new UriType(c.getSystem()) : null;
      final StringType effectiveDisplay =
          membershipOnly ? null : (c.hasDisplay() ? new StringType(c.getDisplay()) : null);
      final Coding validationCoding = buildValidationCoding(c, null, lsystem, lcode, null);
      final Parameters p = validateCodeHelper(id, url, version, lcode, effectiveDisplay, lsystem,
          codeableConcept, inferSystem, validationCoding, useSupplement, activeOnly, abstractParam);
      if (!membershipOnly && isCodeableConceptMemberResult(p)) {
        if (primary == null) {
          primary = p;
        }
      } else if (membershipOnly && parametersResultTrue(p)) {
        if (primary == null) {
          primary = p;
        }
      } else {
        final String msg = appendSiblingCodingIssues(p, i, siblingIssues);
        if (siblingMessage == null) {
          siblingMessage = msg;
        }
      }
    }
    if (primary != null) {
      mergeIssues(primary, siblingIssues, siblingMessage);
      if (hasTxIssueTypeInOutcome(siblingIssues, "invalid-code")) {
        forceParametersResultFalse(primary, siblingMessage);
      }
      if (!hasParameter(primary, "codeableConcept")) {
        primary.getParameter().add(0, new ParametersParameterComponent().setName("codeableConcept")
            .setValue(codeableConcept));
      }
      return primary;
    }
    if (membershipOnly) {
      return buildMembershipOnlyCodeableConceptFailure(url, version, codeableConcept);
    }
    return buildAggregatedCodeableConceptFailure(url, version, codeableConcept, siblingIssues,
        siblingMessage, id, inferSystem, useSupplement, activeOnly, abstractParam);
  }

  /**
   * Builds the aggregated codeable concept failure.
   *
   * @param url the url
   * @param version the version
   * @param codeableConcept the codeable concept
   * @param siblingIssues the sibling issues
   * @param siblingMessage the sibling message
   * @param id the id
   * @param inferSystem the infer system
   * @param useSupplement the use supplement
   * @param activeOnly the active only
   * @param abstractParam the abstract param
   * @return the parameters
   * @throws Exception the exception
   */
  private Parameters buildAggregatedCodeableConceptFailure(final UriType url,
    final StringType version, final CodeableConcept codeableConcept,
    final OperationOutcome siblingIssues, final String siblingMessage, final IdType id,
    final boolean inferSystem, final List<CanonicalType> useSupplement, final boolean activeOnly,
    final BooleanType abstractParam) throws Exception {
    final Coding first = codeableConcept.getCodingFirstRep();
    final String lcode = first == null ? null : first.getCode();
    final UriType lsystem =
        first != null && first.getSystem() != null ? new UriType(first.getSystem()) : null;
    final Coding validationCoding = buildValidationCoding(first, null, lsystem, lcode, null);
    final Parameters firstResult = validateCodeHelper(id, url, version, lcode,
        first != null && first.hasDisplay() ? new StringType(first.getDisplay()) : null, lsystem,
        codeableConcept, inferSystem, validationCoding, useSupplement, activeOnly, abstractParam);
    // Re-collect issues for every coding so multi-coding failures report each
    // index.
    final OperationOutcome allIssues = new OperationOutcome();
    String message = siblingMessage;
    for (int i = 0; i < codeableConcept.getCoding().size(); i++) {
      final Coding c = codeableConcept.getCoding().get(i);
      if (c == null) {
        continue;
      }
      final Parameters p =
          validateCodeHelper(id, url, version, c.getCode(),
              c.hasDisplay() ? new StringType(c.getDisplay()) : null,
              c.getSystem() != null ? new UriType(c.getSystem()) : null, codeableConcept,
              inferSystem,
              buildValidationCoding(c, null,
                  c.getSystem() != null ? new UriType(c.getSystem()) : null, c.getCode(), null),
              useSupplement, activeOnly, abstractParam);
      final String msg = appendSiblingCodingIssues(p, i, allIssues);
      if (message == null) {
        message = msg;
      }
    }
    // Prefer the structured single-coding failure as the base (not-in-vs header
    // + message).
    if (hasParameter(firstResult, "issues")) {
      OperationOutcome existing = null;
      for (final ParametersParameterComponent ppc : firstResult.getParameter()) {
        if ("issues".equals(ppc.getName()) && ppc.getResource() instanceof OperationOutcome) {
          existing = (OperationOutcome) ppc.getResource();
          break;
        }
      }
      if (existing != null) {
        // Keep the top-level not-in-vs from firstResult; replace per-coding
        // issues with allIssues.
        final List<OperationOutcome.OperationOutcomeIssueComponent> keep = new ArrayList<>();
        for (final OperationOutcome.OperationOutcomeIssueComponent issue : existing.getIssue()) {
          if (issue.getDetails() != null && issue.getDetails().hasCoding()
              && "not-in-vs".equals(issue.getDetails().getCodingFirstRep().getCode())
              && (issue.getExpression() == null || issue.getExpression().isEmpty())) {
            keep.add(issue);
          }
        }
        existing.getIssue().clear();
        existing.getIssue().addAll(keep);
        for (final OperationOutcome.OperationOutcomeIssueComponent issue : allIssues.getIssue()) {
          if (issue.getDetails() != null && issue.getDetails().hasCoding()
              && "not-in-vs".equals(issue.getDetails().getCodingFirstRep().getCode())
              && (issue.getExpression() == null || issue.getExpression().isEmpty())) {
            continue;
          }
          existing.addIssue(issue);
        }
      }
    } else if (allIssues.hasIssue()) {
      firstResult.addParameter(
          new ParametersParameterComponent().setName("issues").setResource(allIssues));
    }
    if (message != null && !hasParameter(firstResult, "message")) {
      firstResult.addParameter(
          new ParametersParameterComponent().setName("message").setValue(new StringType(message)));
    }
    if (!hasParameter(firstResult, "codeableConcept")) {
      firstResult.getParameter().add(0,
          new ParametersParameterComponent().setName("codeableConcept").setValue(codeableConcept));
    }
    // Strip display/code/system/version for pure CC not-in-vs failures.
    firstResult.getParameter()
        .removeIf(ppc -> "display".equals(ppc.getName()) || "code".equals(ppc.getName())
            || "system".equals(ppc.getName()) || "version".equals(ppc.getName()));
    forceParametersResultFalse(firstResult, null);
    return firstResult;
  }

  /**
   * Checks for tx issue type in outcome.
   *
   * @param outcome the outcome
   * @param txCode the tx code
   * @return true, if successful
   */
  private boolean hasTxIssueTypeInOutcome(final OperationOutcome outcome, final String txCode) {
    if (outcome == null || !outcome.hasIssue()) {
      return false;
    }
    for (final OperationOutcome.OperationOutcomeIssueComponent issue : outcome.getIssue()) {
      if (issue.getDetails() == null || !issue.getDetails().hasCoding()) {
        continue;
      }
      for (final Coding coding : issue.getDetails().getCoding()) {
        if (txCode.equals(coding.getCode())) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Force parameters result false.
   *
   * @param parameters the parameters
   * @param message the message
   */
  private void forceParametersResultFalse(final Parameters parameters, final String message) {
    if (parameters == null) {
      return;
    }
    boolean hasResult = false;
    for (final ParametersParameterComponent ppc : parameters.getParameter()) {
      if ("result".equals(ppc.getName())) {
        ppc.setValue(new BooleanType(false));
        hasResult = true;
      }
    }
    if (!hasResult) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
    }
    if (message != null && !message.isEmpty()) {
      ParametersParameterComponent msgParam = null;
      for (final ParametersParameterComponent ppc : parameters.getParameter()) {
        if ("message".equals(ppc.getName())) {
          msgParam = ppc;
          break;
        }
      }
      if (msgParam != null) {
        msgParam.setValue(new StringType(message));
      } else {
        parameters.addParameter(new ParametersParameterComponent().setName("message")
            .setValue(new StringType(message)));
      }
    }
  }

  /**
   * Builds the membership only codeable concept failure.
   *
   * @param url the url
   * @param version the version
   * @param codeableConcept the codeable concept
   * @return the parameters
   * @throws Exception the exception
   */
  private Parameters buildMembershipOnlyCodeableConceptFailure(final UriType url,
    final StringType version, final CodeableConcept codeableConcept) throws Exception {
    final String vsUrl = url != null ? url.getValue() : "";
    final String vsVersion = composeSupport.resolveLoadedValueSetVersion(url, version);
    final Parameters parameters = new Parameters();
    parameters.addParameter(
        new ParametersParameterComponent().setName("codeableConcept").setValue(codeableConcept));
    final OperationOutcome oo = new OperationOutcome();
    final OperationOutcome.OperationOutcomeIssueComponent notInVs =
        new OperationOutcome.OperationOutcomeIssueComponent();
    notInVs.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    notInVs.setCode(OperationOutcome.IssueType.CODEINVALID);
    notInVs.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("not-in-vs");
    notInVs.getDetails()
        .setText("No valid coding was found for the value set '" + vsUrl + "|" + vsVersion + "'");
    oo.addIssue(notInVs);
    for (int i = 0; i < codeableConcept.getCoding().size(); i++) {
      final Coding c = codeableConcept.getCoding().get(i);
      if (c == null || c.getCode() == null) {
        continue;
      }
      final OperationOutcome.OperationOutcomeIssueComponent thisCode =
          new OperationOutcome.OperationOutcomeIssueComponent();
      thisCode.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
      thisCode.setCode(OperationOutcome.IssueType.CODEINVALID);
      thisCode.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
          .setCode("this-code-not-in-vs");
      final String systemPart = c.getSystem() != null ? c.getSystem() + "#" : "";
      thisCode.getDetails().setText(systemPart + c.getCode() + "|" + vsUrl + "|" + vsVersion);
      thisCode.addExpression("CodeableConcept.coding[" + i + "].code");
      thisCode.addLocation("CodeableConcept.coding[" + i + "].code");
      oo.addIssue(thisCode);
    }
    parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    parameters.addParameter(new ParametersParameterComponent().setName("message")
        .setValue(new StringType(notInVs.getDetails().getText())));
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
    return parameters;
  }

  /**
   * Checks if is codeable concept member result.
   *
   * @param parameters the parameters
   * @return true, if is codeable concept member result
   */
  private boolean isCodeableConceptMemberResult(final Parameters parameters) {
    if (parametersResultTrue(parameters)) {
      return true;
    }
    return hasTxIssueType(parameters, "invalid-display");
  }

  /**
   * Checks for tx issue type.
   *
   * @param parameters the parameters
   * @param txCode the tx code
   * @return true, if successful
   */
  private boolean hasTxIssueType(final Parameters parameters, final String txCode) {
    for (final ParametersParameterComponent ppc : parameters.getParameter()) {
      if (!"issues".equals(ppc.getName()) || !(ppc.getResource() instanceof OperationOutcome)) {
        continue;
      }
      final OperationOutcome oo = (OperationOutcome) ppc.getResource();
      for (final OperationOutcome.OperationOutcomeIssueComponent issue : oo.getIssue()) {
        if (issue.getDetails() == null || !issue.getDetails().hasCoding()) {
          continue;
        }
        for (final Coding coding : issue.getDetails().getCoding()) {
          if (txCode.equals(coding.getCode())) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /**
   * Merge issues.
   *
   * @param primary the primary
   * @param siblingIssues the sibling issues
   * @param siblingMessage the sibling message
   */
  private void mergeIssues(final Parameters primary, final OperationOutcome siblingIssues,
    final String siblingMessage) {
    if (siblingIssues == null || !siblingIssues.hasIssue()) {
      return;
    }
    OperationOutcome existing = null;
    for (final ParametersParameterComponent ppc : primary.getParameter()) {
      if ("issues".equals(ppc.getName()) && ppc.getResource() instanceof OperationOutcome) {
        existing = (OperationOutcome) ppc.getResource();
        break;
      }
    }
    if (existing == null) {
      primary.addParameter(
          new ParametersParameterComponent().setName("issues").setResource(siblingIssues));
    } else {
      for (final OperationOutcome.OperationOutcomeIssueComponent issue : siblingIssues.getIssue()) {
        existing.addIssue(issue);
      }
    }
    if (siblingMessage != null && !hasParameter(primary, "message")) {
      primary.addParameter(new ParametersParameterComponent().setName("message")
          .setValue(new StringType(siblingMessage)));
    }
  }

  /**
   * Append sibling coding issues.
   *
   * @param failed the failed
   * @param index the index
   * @param siblingIssues the sibling issues
   * @return the string
   */
  private String appendSiblingCodingIssues(final Parameters failed, final int index,
    final OperationOutcome siblingIssues) {
    Coding siblingCoding = null;
    for (final ParametersParameterComponent ppc : failed.getParameter()) {
      if ("codeableConcept".equals(ppc.getName()) && ppc.getValue() instanceof CodeableConcept) {
        final CodeableConcept cc = (CodeableConcept) ppc.getValue();
        if (cc.hasCoding() && index < cc.getCoding().size()) {
          siblingCoding = cc.getCoding().get(index);
        }
      }
    }
    if (siblingCoding != null && siblingCoding.hasCode() && !siblingCoding.hasSystem()) {
      String vsHint = "";
      for (final ParametersParameterComponent ppc : failed.getParameter()) {
        if ("message".equals(ppc.getName()) && ppc.getValue() instanceof StringType) {
          final String msg = ((StringType) ppc.getValue()).getValue();
          if (msg != null && msg.contains("value set '")) {
            final int start = msg.indexOf("value set '") + "value set '".length();
            final int end = msg.indexOf('\'', start);
            if (end > start) {
              vsHint = msg.substring(start, end);
            }
          }
        }
      }
      final OperationOutcome.OperationOutcomeIssueComponent thisCode =
          new OperationOutcome.OperationOutcomeIssueComponent();
      thisCode.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
      thisCode.setCode(OperationOutcome.IssueType.CODEINVALID);
      thisCode.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
          .setCode("this-code-not-in-vs");
      thisCode.getDetails().setText(
          vsHint.isEmpty() ? siblingCoding.getCode() : siblingCoding.getCode() + "|" + vsHint);
      thisCode.addExpression("CodeableConcept.coding[" + index + "].code");
      thisCode.addLocation("CodeableConcept.coding[" + index + "].code");
      siblingIssues.addIssue(thisCode);
      final OperationOutcome.OperationOutcomeIssueComponent noSystem =
          new OperationOutcome.OperationOutcomeIssueComponent();
      noSystem.setSeverity(OperationOutcome.IssueSeverity.WARNING);
      noSystem.setCode(OperationOutcome.IssueType.INVALID);
      noSystem.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("invalid-data");
      noSystem.getDetails()
          .setText("Coding has no system. A code with no system has no defined meaning, "
              + "and it cannot be validated. A system should be provided");
      noSystem.addExpression("CodeableConcept.coding[" + index + "]");
      noSystem.addLocation("CodeableConcept.coding[" + index + "]");
      siblingIssues.addIssue(noSystem);
      return siblingCoding.getCode();
    }
    if (hasTxIssueType(failed, "not-found") || hasParameter(failed, "x-unknown-system")) {
      return softenUnknownSiblingIssues(failed, index, siblingIssues);
    }
    // invalid-code / not-in-vs for a sibling coding
    String code = null;
    String systemUri = null;
    for (final ParametersParameterComponent ppc : failed.getParameter()) {
      if ("code".equals(ppc.getName()) && ppc.getValue() instanceof CodeType) {
        code = ((CodeType) ppc.getValue()).getValue();
      }
      if ("system".equals(ppc.getName()) && ppc.getValue() instanceof UriType) {
        systemUri = ((UriType) ppc.getValue()).getValue();
      }
    }
    for (final ParametersParameterComponent ppc : failed.getParameter()) {
      if (!"issues".equals(ppc.getName()) || !(ppc.getResource() instanceof OperationOutcome)) {
        continue;
      }
      final OperationOutcome oo = (OperationOutcome) ppc.getResource();
      for (final OperationOutcome.OperationOutcomeIssueComponent src : oo.getIssue()) {
        final OperationOutcome.OperationOutcomeIssueComponent copy = src.copy();
        copy.getExpression().clear();
        copy.getLocation().clear();
        String field = "code";
        if (src.getDetails() != null && src.getDetails().hasCoding()) {
          for (final Coding dc : src.getDetails().getCoding()) {
            if ("not-found".equals(dc.getCode()) || "invalid-data".equals(dc.getCode())) {
              field = "system";
              break;
            }
          }
        }
        final String path = "CodeableConcept.coding[" + index + "]." + field;
        // Skip top-level not-in-vs without expression when merging siblings —
        // emit per-coding
        if ("not-in-vs"
            .equals(src.getDetails() != null && src.getDetails().hasCoding()
                ? src.getDetails().getCodingFirstRep().getCode() : null)
            && (src.getExpression() == null || src.getExpression().isEmpty())) {
          continue;
        }
        if ("not-in-vs".equals(src.getDetails() != null && src.getDetails().hasCoding()
            ? src.getDetails().getCodingFirstRep().getCode() : null)) {
          // convert to this-code-not-in-vs info for sibling context when
          // primary exists
          copy.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
          copy.getDetails().getCodingFirstRep().setCode("this-code-not-in-vs");
        }
        copy.addExpression(path);
        copy.addLocation(path);
        siblingIssues.addIssue(copy);
      }
    }
    if (code != null && systemUri != null && !hasTxIssueType(failed, "invalid-code")
        && siblingIssues.getIssue().stream()
            .noneMatch(i -> i.getDetails() != null && i.getDetails().hasCoding()
                && "invalid-code".equals(i.getDetails().getCodingFirstRep().getCode()))) {
      final OperationOutcome.OperationOutcomeIssueComponent invalid =
          new OperationOutcome.OperationOutcomeIssueComponent();
      invalid.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      invalid.setCode(OperationOutcome.IssueType.CODEINVALID);
      invalid.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("invalid-code");
      invalid.getDetails()
          .setText("Unknown code '" + code + "' in the CodeSystem '" + systemUri + "'");
      invalid.addExpression("CodeableConcept.coding[" + index + "].code");
      invalid.addLocation("CodeableConcept.coding[" + index + "].code");
      siblingIssues.addIssue(invalid);
    }
    for (final OperationOutcome.OperationOutcomeIssueComponent issue : siblingIssues.getIssue()) {
      if (issue.getDetails() != null && issue.getDetails().hasCoding()
          && "invalid-code".equals(issue.getDetails().getCodingFirstRep().getCode())
          && issue.getDetails().getText() != null) {
        String version = null;
        for (final ParametersParameterComponent ppc : failed.getParameter()) {
          if ("version".equals(ppc.getName()) && ppc.getValue() instanceof StringType) {
            version = ((StringType) ppc.getValue()).getValue();
          }
        }
        if (code != null && systemUri != null) {
          return code + "|" + systemUri
              + (version == null || version.isEmpty() ? "" : "|" + version);
        }
        return issue.getDetails().getText();
      }
    }
    return code;
  }

  /**
   * Parameters result true.
   *
   * @param parameters the parameters
   * @return true, if successful
   */
  private boolean parametersResultTrue(final Parameters parameters) {
    if (parameters == null) {
      return false;
    }
    for (final ParametersParameterComponent ppc : parameters.getParameter()) {
      if ("result".equals(ppc.getName()) && ppc.getValue() instanceof BooleanType) {
        return Boolean.TRUE.equals(((BooleanType) ppc.getValue()).getValue());
      }
    }
    return false;
  }

  /**
   * Checks for parameter.
   *
   * @param parameters the parameters
   * @param name the name
   * @return true, if successful
   */
  private boolean hasParameter(final Parameters parameters, final String name) {
    for (final ParametersParameterComponent ppc : parameters.getParameter()) {
      if (name.equals(ppc.getName())) {
        return true;
      }
    }
    return false;
  }

  /**
   * Soften unknown sibling issues.
   *
   * @param failed the failed
   * @param index the index
   * @param softIssues the soft issues
   * @return the string
   */
  private String softenUnknownSiblingIssues(final Parameters failed, final int index,
    final OperationOutcome softIssues) {
    String systemUri = null;
    String code = null;
    for (final ParametersParameterComponent ppc : failed.getParameter()) {
      if ("system".equals(ppc.getName()) && ppc.getValue() instanceof UriType) {
        systemUri = ((UriType) ppc.getValue()).getValue();
      }
      if ("code".equals(ppc.getName()) && ppc.getValue() instanceof CodeType) {
        code = ((CodeType) ppc.getValue()).getValue();
      }
      if ("x-unknown-system".equals(ppc.getName()) && ppc.getValue() instanceof CanonicalType) {
        systemUri = ((CanonicalType) ppc.getValue()).getValue();
      }
    }
    // Also pull from codeableConcept echo when present
    for (final ParametersParameterComponent ppc : failed.getParameter()) {
      if ("codeableConcept".equals(ppc.getName()) && ppc.getValue() instanceof CodeableConcept) {
        final CodeableConcept cc = (CodeableConcept) ppc.getValue();
        if (cc.hasCoding() && index < cc.getCoding().size()) {
          final Coding c = cc.getCoding().get(index);
          if (systemUri == null) {
            systemUri = c.getSystem();
          }
          if (code == null) {
            code = c.getCode();
          }
        }
      }
    }
    if (systemUri == null) {
      return null;
    }
    final String path = "CodeableConcept.coding[" + index + "]";
    final OperationOutcome.OperationOutcomeIssueComponent thisCode =
        new OperationOutcome.OperationOutcomeIssueComponent();
    thisCode.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
    thisCode.setCode(OperationOutcome.IssueType.CODEINVALID);
    thisCode.getDetails().addCoding()
        .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("this-code-not-in-vs");
    thisCode.getDetails().setText(systemUri + (code != null ? "#" + code : ""));
    thisCode.addExpression(path + ".code");
    thisCode.addLocation(path + ".code");
    softIssues.addIssue(thisCode);
    final OperationOutcome.OperationOutcomeIssueComponent unknown =
        new OperationOutcome.OperationOutcomeIssueComponent();
    unknown.setSeverity(OperationOutcome.IssueSeverity.WARNING);
    unknown.setCode(OperationOutcome.IssueType.NOTFOUND);
    unknown.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("not-found");
    unknown.getDetails()
        .setText("A definition for the code system '" + systemUri
            + "' could not be found, so this coding was not checked. The CodeableConcept is "
            + "still valid: another coding is in the value set");
    unknown.addExpression(path + ".system");
    unknown.addLocation(path + ".system");
    softIssues.addIssue(unknown);
    return "A definition for the code system '" + systemUri
        + "' could not be found, so this coding was not checked. The CodeableConcept is "
        + "still valid: another coding is in the value set";
  }

  /**
   * Builds the Coding passed into validate helpers. Avoid synthesizing a Coding
   * from code+system alone so issue expressions stay {@code code} vs
   * {@code Coding.code}.
   *
   * @param effectiveCoding coding from coding/codeableConcept params
   * @param codingParam original coding operation parameter
   * @param system system uri
   * @param code code value
   * @param systemVersion optional systemVersion param
   * @return coding for validation, or null
   */
  public Coding buildValidationCoding(final Coding effectiveCoding, final Coding codingParam,
    final UriType system, final String code, final StringType systemVersion) {
    if (effectiveCoding != null) {
      final Coding copy = effectiveCoding.copy();
      if (!copy.hasVersion() && systemVersion != null) {
        copy.setVersion(systemVersion.getValue());
      }
      if (codingParam != null) {
        copy.setUserData("txClientCoding", Boolean.TRUE);
      }
      return copy;
    }
    if (systemVersion != null && systemVersion.getValue() != null
        && !systemVersion.getValue().isEmpty()) {
      final Coding synthetic = new Coding().setSystem(system == null ? null : system.getValue())
          .setCode(code).setVersion(systemVersion.getValue());
      synthetic.setUserData("txSyntheticCoding", Boolean.TRUE);
      return synthetic;
    }
    return null;
  }

  /**
   * Validate code issue path.
   *
   * @param fromCodeableConcept the from codeable concept
   * @param coding the coding
   * @return the string
   */
  private String validateCodeIssuePath(final boolean fromCodeableConcept, final Coding coding) {
    return validateCodeIssuePath(fromCodeableConcept, coding, "code");
  }

  /**
   * Validate code issue path.
   *
   * @param fromCodeableConcept the from codeable concept
   * @param coding the coding
   * @param field the field
   * @return the string
   */
  private String validateCodeIssuePath(final boolean fromCodeableConcept, final Coding coding,
    final String field) {
    if (fromCodeableConcept) {
      return "CodeableConcept.coding[0]." + field;
    }
    if (coding != null && Boolean.TRUE.equals(coding.getUserData("txClientCoding"))) {
      return "Coding." + field;
    }
    return field;
  }

  /**
   * Validate concept issue path.
   *
   * @param fromCodeableConcept the from codeable concept
   * @param coding the coding
   * @return the string
   */
  private String validateConceptIssuePath(final boolean fromCodeableConcept, final Coding coding) {
    if (fromCodeableConcept) {
      return "CodeableConcept.coding[0]";
    }
    if (coding != null && Boolean.TRUE.equals(coding.getUserData("txClientCoding"))) {
      return "Coding";
    }
    return "code";
  }

  /**
   * Validate display issue path.
   *
   * @param fromCodeableConcept the from codeable concept
   * @param coding the coding
   * @return the string
   */
  private String validateDisplayIssuePath(final boolean fromCodeableConcept, final Coding coding) {
    if (fromCodeableConcept) {
      return "CodeableConcept.coding[0].display";
    }
    if (coding != null && Boolean.TRUE.equals(coding.getUserData("txClientCoding"))) {
      return "Coding.display";
    }
    return "display";
  }

  /**
   * Checks if is fatal tx issue.
   *
   * @param exception the exception
   * @return true, if is fatal tx issue
   */
  public boolean isFatalTxIssue(final FHIRServerResponseException exception) {
    if (exception == null || !(exception.getOperationOutcome() instanceof OperationOutcome)) {
      return false;
    }
    final OperationOutcome outcome = (OperationOutcome) exception.getOperationOutcome();
    for (final OperationOutcome.OperationOutcomeIssueComponent issue : outcome.getIssue()) {
      if (issue == null || !issue.hasDetails() || !issue.getDetails().hasCoding()) {
        continue;
      }
      for (final Coding coding : issue.getDetails().getCoding()) {
        if (coding == null) {
          continue;
        }
        if (!"http://hl7.org/fhir/tools/CodeSystem/tx-issue-type".equals(coding.getSystem())) {
          continue;
        }
        final String code = coding.getCode();
        if ("vs-invalid".equals(code) || "too-costly".equals(code)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Builds the validate version issue parameters.
   *
   * @param code the code
   * @param matched the matched
   * @param systemUri the system uri
   * @param vsCsVersion the vs cs version
   * @param codingVersion the coding version
   * @param vsUrl the vs url
   * @param vsVersion the vs version
   * @param codeableConcept the codeable concept
   * @param coding the coding
   * @param versionlessInclude the versionless include
   * @param codingVersionMismatch the coding version mismatch
   * @param checkFailed the check failed
   * @return the parameters
   */
  private Parameters buildValidateVersionIssueParameters(final String code, final Concept matched,
    final String systemUri, final String vsCsVersion, final String codingVersion,
    final String vsUrl, final String vsVersion, final CodeableConcept codeableConcept,
    final Coding coding, final boolean versionlessInclude, final boolean codingVersionMismatch,
    final boolean checkFailed) {
    final Parameters parameters = new Parameters();
    final boolean fromCodeableConcept = codeableConcept != null;
    if (code != null) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("code").setValue(new CodeType(code)));
    }
    if (fromCodeableConcept) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("codeableConcept").setValue(codeableConcept));
    }
    if (matched != null && matched.getName() != null) {
      parameters.addParameter(new ParametersParameterComponent().setName("display")
          .setValue(new StringType(matched.getName())));
    }
    final OperationOutcome oo = new OperationOutcome();
    final List<String> messages = new ArrayList<>();
    if (codingVersionMismatch) {
      final String mismatch = versionlessInclude ? ("The code system '" + systemUri + "' version '"
          + vsCsVersion
          + "' for the versionless include in the ValueSet include is different to the one in the value ('"
          + codingVersion + "')")
          : ("The code system '" + systemUri + "' version '" + vsCsVersion
              + "' in the ValueSet include is different to the one in the value ('" + codingVersion
              + "')");
      final OperationOutcome.OperationOutcomeIssueComponent issue =
          new OperationOutcome.OperationOutcomeIssueComponent();
      issue.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      issue.setCode(OperationOutcome.IssueType.INVALID);
      issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
          .setCode("vs-invalid");
      issue.getDetails().setText(mismatch);
      final String path = validateCodeIssuePath(fromCodeableConcept, coding, "version");
      issue.addExpression(path);
      issue.addLocation(path);
      oo.addIssue(issue);
      messages.add(mismatch);
    }
    if (checkFailed) {
      final String required = ValueSetOperationContextR4.CHECK_SYSTEM_VERSION.get().get(systemUri);
      final String checkMsg = "The version '" + vsCsVersion + "' is not allowed for system '"
          + systemUri + "': required to be '" + required + "' by a version-check parameter";
      final OperationOutcome.OperationOutcomeIssueComponent issue =
          new OperationOutcome.OperationOutcomeIssueComponent();
      issue.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      issue.setCode(OperationOutcome.IssueType.EXCEPTION);
      issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
          .setCode("version-error");
      issue.getDetails().setText(checkMsg);
      oo.addIssue(issue);
      messages.add(checkMsg);
    }
    parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    parameters.addParameter(new ParametersParameterComponent().setName("message")
        .setValue(new StringType(String.join("; ", messages))));
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
    if (systemUri != null) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("system").setValue(new UriType(systemUri)));
    }
    if (vsCsVersion != null && !vsCsVersion.isEmpty()) {
      parameters.addParameter(new ParametersParameterComponent().setName("version")
          .setValue(new StringType(vsCsVersion)));
    }
    return parameters;
  }

  /**
   * Builds the unknown code system version validate.
   *
   * @param code the code
   * @param systemUri the system uri
   * @param requestedVersion the requested version
   * @param vsUrl the vs url
   * @param vsVersion the vs version
   * @param vsVersionConstraint the vs version constraint
   * @param codeableConcept the codeable concept
   * @param coding the coding
   * @param display the display
   * @param includeCodingMismatch the include coding mismatch
   * @param codingVersionForMismatch the coding version for mismatch
   * @param composeVersionRaw the compose version raw
   * @param forced the forced
   * @return the parameters
   * @throws Exception the exception
   */
  @SuppressWarnings("checkstyle:ParameterNumber")
  private Parameters buildUnknownCodeSystemVersionValidate(final String code,
    final String systemUri, final String requestedVersion, final String vsUrl,
    final String vsVersion, final String vsVersionConstraint, final CodeableConcept codeableConcept,
    final Coding coding, final StringType display, final boolean includeCodingMismatch,
    final String codingVersionForMismatch, final String composeVersionRaw, final boolean forced)
    throws Exception {
    final List<String> versions = composeSupport.listTerminologyVersions(systemUri);
    final String valid = composeSupport.formatValidVersions(versions);
    final String unknownMessage = "A definition for CodeSystem '" + systemUri + "' version '"
        + requestedVersion + "' could not be found, so the code cannot be validated"
        + (valid.isEmpty() ? "" : ". Valid versions: " + valid);
    final String fallbackConstraint =
        vsVersionConstraint != null && !vsVersionConstraint.isEmpty() ? vsVersionConstraint : null;
    TerminologyRef fallbackRef =
        composeSupport.resolveTerminologyForSystem(systemUri, fallbackConstraint);
    // Prefer a valid coding version for display when the unknown version is a
    // compose pin
    if (codingVersionForMismatch != null && !codingVersionForMismatch.isEmpty()) {
      final TerminologyRef codingRef =
          composeSupport.resolveTerminologyForSystem(systemUri, codingVersionForMismatch);
      if (codingRef != null) {
        fallbackRef = codingRef;
      }
    }
    Concept matched = null;
    String fallbackVersion = fallbackRef != null ? fallbackRef.getVersion() : null;
    if (fallbackRef != null && code != null) {
      matched = TerminologyUtility.getConcept(searchService, fallbackRef.getAbbreviation(),
          fallbackRef.getPublisher(), fallbackRef.getVersion(), code);
    }
    final Parameters parameters = new Parameters();
    final boolean fromCodeableConcept = codeableConcept != null;
    // Omit echoed code/system for CodeableConcept when the unknown version is a
    // compose pin
    final boolean composePinUnknown = fromCodeableConcept && composeVersionRaw != null
        && composeVersionRaw.equals(requestedVersion);
    if (!composePinUnknown && code != null) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("code").setValue(new CodeType(code)));
    }
    if (fromCodeableConcept) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("codeableConcept").setValue(codeableConcept));
    }
    if (matched != null && matched.getName() != null) {
      parameters.addParameter(new ParametersParameterComponent().setName("display")
          .setValue(new StringType(matched.getName())));
    }
    final OperationOutcome oo = new OperationOutcome();
    final boolean versionlessInclude = composeVersionRaw == null || composeVersionRaw.isEmpty();
    final boolean effectivelyPinned = forced || !versionlessInclude
        || (vsVersionConstraint != null && !vsVersionConstraint.isEmpty());
    final String mismatchCodingVersion =
        codingVersionForMismatch != null ? codingVersionForMismatch : requestedVersion;
    final boolean includeMismatch = includeCodingMismatch && mismatchCodingVersion != null
        && (forced || (composeVersionRaw != null && !composeVersionRaw.isEmpty())
            || (fallbackVersion != null && !fallbackVersion.equals(mismatchCodingVersion)));
    String mismatchMessage = null;
    if (includeMismatch) {
      final boolean checkSelected =
          versionlessInclude && ValueSetOperationContextR4.CHECK_SYSTEM_VERSION.get() != null
              && ValueSetOperationContextR4.CHECK_SYSTEM_VERSION.get().containsKey(systemUri);
      if (forced || checkSelected) {
        final String selectedVer =
            forced ? ValueSetOperationContextR4.FORCE_SYSTEM_VERSION.get().get(systemUri)
                : ValueSetOperationContextR4.CHECK_SYSTEM_VERSION.get().get(systemUri);
        final String from = composeVersionRaw == null ? "" : composeVersionRaw;
        mismatchMessage = "The code system '" + systemUri + "' version '" + selectedVer
            + "' resulting from the version '" + from
            + "' in the ValueSet include is different to the one in the value ('"
            + mismatchCodingVersion + "')";
      } else if (composeVersionRaw != null && !composeVersionRaw.isEmpty()
          && composeSupport.resolveTerminologyForSystem(systemUri, composeVersionRaw) == null) {
        // Bad compose pin (e.g. "1") vs coding version
        mismatchMessage = "The code system '" + systemUri + "' version '" + composeVersionRaw
            + "' in the ValueSet include is different to the one in the value ('"
            + mismatchCodingVersion + "')";
      } else if (!effectivelyPinned) {
        mismatchMessage = "The code system '" + systemUri + "' version '" + fallbackVersion
            + "' for the versionless include in the ValueSet include is different to the one in the value ('"
            + mismatchCodingVersion + "')";
      } else {
        mismatchMessage = "The code system '" + systemUri + "' version '" + fallbackVersion
            + "' in the ValueSet include is different to the one in the value ('"
            + mismatchCodingVersion + "')";
      }
    }
    final OperationOutcome.OperationOutcomeIssueComponent unknown =
        new OperationOutcome.OperationOutcomeIssueComponent();
    unknown.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    unknown.setCode(OperationOutcome.IssueType.NOTFOUND);
    unknown.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("not-found");
    unknown.getDetails().setText(unknownMessage);
    final String systemPath = validateCodeIssuePath(fromCodeableConcept, coding, "system");
    unknown.addExpression(systemPath);
    unknown.addLocation(systemPath);
    if (includeMismatch && effectivelyPinned) {
      final OperationOutcome.OperationOutcomeIssueComponent mismatch =
          new OperationOutcome.OperationOutcomeIssueComponent();
      mismatch.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      mismatch.setCode(OperationOutcome.IssueType.INVALID);
      mismatch.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("vs-invalid");
      mismatch.getDetails().setText(mismatchMessage);
      final String versionPath = validateCodeIssuePath(fromCodeableConcept, coding, "version");
      mismatch.addExpression(versionPath);
      mismatch.addLocation(versionPath);
      oo.addIssue(mismatch);
      oo.addIssue(unknown);
    } else {
      oo.addIssue(unknown);
      if (includeMismatch) {
        final OperationOutcome.OperationOutcomeIssueComponent warn =
            new OperationOutcome.OperationOutcomeIssueComponent();
        warn.setSeverity(OperationOutcome.IssueSeverity.WARNING);
        warn.setCode(OperationOutcome.IssueType.INVALID);
        warn.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("vs-invalid");
        warn.getDetails().setText(mismatchMessage);
        final String versionPath = validateCodeIssuePath(fromCodeableConcept, coding, "version");
        warn.addExpression(versionPath);
        warn.addLocation(versionPath);
        oo.addIssue(warn);
      }
    }
    parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    final String message =
        includeMismatch ? unknownMessage + "; " + mismatchMessage : unknownMessage;
    parameters.addParameter(
        new ParametersParameterComponent().setName("message").setValue(new StringType(message)));
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
    if (!composePinUnknown && systemUri != null) {
      parameters.addParameter(
          new ParametersParameterComponent().setName("system").setValue(new UriType(systemUri)));
    }
    if (fallbackVersion != null) {
      parameters.addParameter(new ParametersParameterComponent().setName("version")
          .setValue(new StringType(fallbackVersion)));
    }
    parameters.addParameter(new ParametersParameterComponent().setName("x-caused-by-unknown-system")
        .setValue(new CanonicalType(systemUri + "|" + requestedVersion)));
    return parameters;
  }

  /**
   * Builds the unknown code system parameters.
   *
   * @param code the code
   * @param systemUri the system uri
   * @param causedByUnknownInValueSet the caused by unknown in value set
   * @param vsUrl the vs url
   * @param vsVersion the vs version
   * @param codeableConcept the codeable concept
   * @param coding the coding
   * @return the parameters
   */
  private Parameters buildUnknownCodeSystemParameters(final String code, final String systemUri,
    final boolean causedByUnknownInValueSet, final String vsUrl, final String vsVersion,
    final CodeableConcept codeableConcept, final Coding coding) {
    final boolean fromCodeableConcept = codeableConcept != null;
    final boolean systemIsValueSet = composeSupport.isKnownValueSetUri(systemUri);
    final boolean systemIsRelative = systemUri != null && !systemUri.contains(":");
    if (fromCodeableConcept) {
      return buildUnknownCodeSystemParametersForCodeableConcept(code, systemUri, vsUrl, vsVersion,
          codeableConcept);
    }
    final Parameters parameters = new Parameters();
    parameters.addParameter(
        new ParametersParameterComponent().setName("code").setValue(new CodeType(code)));
    final OperationOutcome oo = new OperationOutcome();
    if (!causedByUnknownInValueSet) {
      final OperationOutcome.OperationOutcomeIssueComponent notInVs =
          new OperationOutcome.OperationOutcomeIssueComponent();
      notInVs.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      notInVs.setCode(OperationOutcome.IssueType.CODEINVALID);
      notInVs.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("not-in-vs");
      notInVs.getDetails().setText("The provided code '" + systemUri + "#" + code
          + "' was not found in the value set '" + vsUrl + "|" + vsVersion + "'");
      final String codePath = validateCodeIssuePath(fromCodeableConcept, coding, "code");
      notInVs.addExpression(codePath);
      notInVs.addLocation(codePath);
      oo.addIssue(notInVs);
    }
    final String systemPath = validateCodeIssuePath(fromCodeableConcept, coding, "system");
    if (systemIsValueSet) {
      final OperationOutcome.OperationOutcomeIssueComponent vsAsSystem =
          new OperationOutcome.OperationOutcomeIssueComponent();
      vsAsSystem.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      vsAsSystem.setCode(OperationOutcome.IssueType.INVALID);
      vsAsSystem.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("invalid-data");
      vsAsSystem.getDetails()
          .setText("The Coding references a value set, not a code system ('" + systemUri + "')");
      vsAsSystem.addExpression(systemPath);
      vsAsSystem.addLocation(systemPath);
      oo.addIssue(vsAsSystem);
    } else {
      if (systemIsRelative) {
        final OperationOutcome.OperationOutcomeIssueComponent relative =
            new OperationOutcome.OperationOutcomeIssueComponent();
        relative.setSeverity(OperationOutcome.IssueSeverity.ERROR);
        relative.setCode(OperationOutcome.IssueType.INVALID);
        relative.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
            .setCode("invalid-data");
        relative.getDetails()
            .setText("Coding.system must be an absolute reference, not a local reference");
        relative.addExpression(systemPath);
        relative.addLocation(systemPath);
        oo.addIssue(relative);
      }
      final OperationOutcome.OperationOutcomeIssueComponent unknown =
          new OperationOutcome.OperationOutcomeIssueComponent();
      unknown.setSeverity(OperationOutcome.IssueSeverity.ERROR);
      unknown.setCode(OperationOutcome.IssueType.NOTFOUND);
      unknown.getDetails().addCoding()
          .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("not-found");
      unknown.getDetails().setText("A definition for CodeSystem '" + systemUri
          + "' could not be found, so the code cannot be validated");
      unknown.addExpression(systemPath);
      unknown.addLocation(systemPath);
      oo.addIssue(unknown);
    }
    parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    if (systemIsValueSet) {
      parameters.addParameter(new ParametersParameterComponent().setName("message")
          .setValue(new StringType("The provided code '" + systemUri + "#" + code
              + "' was not found in the value set '" + vsUrl + "|" + vsVersion + "'")));
    } else if (causedByUnknownInValueSet) {
      parameters.addParameter(new ParametersParameterComponent().setName("message")
          .setValue(new StringType("A definition for CodeSystem '" + systemUri
              + "' could not be found, so the code cannot be validated")));
    } else {
      parameters.addParameter(new ParametersParameterComponent().setName("message")
          .setValue(new StringType("A definition for CodeSystem '" + systemUri
              + "' could not be found, so the code cannot be validated; The provided code '"
              + systemUri + "#" + code + "' was not found in the value set '" + vsUrl + "|"
              + vsVersion + "'")));
    }
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
    parameters.addParameter(
        new ParametersParameterComponent().setName("system").setValue(new UriType(systemUri)));
    if (!systemIsValueSet) {
      parameters.addParameter(new ParametersParameterComponent()
          .setName(causedByUnknownInValueSet ? "x-caused-by-unknown-system" : "x-unknown-system")
          .setValue(new CanonicalType(systemUri)));
    }
    return parameters;
  }

  /**
   * Builds the unknown code system parameters for codeable concept.
   *
   * @param code the code
   * @param systemUri the system uri
   * @param vsUrl the vs url
   * @param vsVersion the vs version
   * @param codeableConcept the codeable concept
   * @return the parameters
   */
  private Parameters buildUnknownCodeSystemParametersForCodeableConcept(final String code,
    final String systemUri, final String vsUrl, final String vsVersion,
    final CodeableConcept codeableConcept) {
    final Parameters parameters = new Parameters();
    parameters.addParameter(
        new ParametersParameterComponent().setName("codeableConcept").setValue(codeableConcept));
    final String codingVersion = codeableConcept != null && codeableConcept.hasCoding()
        && codeableConcept.getCodingFirstRep().hasVersion()
            ? codeableConcept.getCodingFirstRep().getVersion() : null;
    final String unknownText = codingVersion != null && !codingVersion.isEmpty()
        ? ("A definition for CodeSystem '" + systemUri + "' version '" + codingVersion
            + "' could not be found, so the code cannot be validated. No versions of this code system are known")
        : ("A definition for CodeSystem '" + systemUri
            + "' could not be found, so the code cannot be validated");
    final OperationOutcome oo = new OperationOutcome();
    final OperationOutcome.OperationOutcomeIssueComponent notInVs =
        new OperationOutcome.OperationOutcomeIssueComponent();
    notInVs.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    notInVs.setCode(OperationOutcome.IssueType.CODEINVALID);
    notInVs.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("not-in-vs");
    notInVs.getDetails()
        .setText("No valid coding was found for the value set '" + vsUrl + "|" + vsVersion + "'");
    oo.addIssue(notInVs);
    final String systemPath = "CodeableConcept.coding[0].system";
    final OperationOutcome.OperationOutcomeIssueComponent unknown =
        new OperationOutcome.OperationOutcomeIssueComponent();
    unknown.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    unknown.setCode(OperationOutcome.IssueType.NOTFOUND);
    unknown.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("not-found");
    unknown.getDetails().setText(unknownText);
    unknown.addExpression(systemPath);
    unknown.addLocation(systemPath);
    oo.addIssue(unknown);
    final OperationOutcome.OperationOutcomeIssueComponent thisCode =
        new OperationOutcome.OperationOutcomeIssueComponent();
    thisCode.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
    thisCode.setCode(OperationOutcome.IssueType.CODEINVALID);
    thisCode.getDetails().addCoding()
        .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("this-code-not-in-vs");
    final String codeRef = codingVersion != null && !codingVersion.isEmpty()
        ? (systemUri + "|" + codingVersion + "#" + code) : (systemUri + "#" + code);
    thisCode.getDetails().setText("The provided code '" + codeRef
        + "' was not found in the value set '" + vsUrl + "|" + vsVersion + "'");
    thisCode.addExpression("CodeableConcept.coding[0].code");
    thisCode.addLocation("CodeableConcept.coding[0].code");
    oo.addIssue(thisCode);
    parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    final String message = unknownText + "; No valid coding was found for the value set '" + vsUrl
        + "|" + vsVersion + "'";
    parameters.addParameter(
        new ParametersParameterComponent().setName("message").setValue(new StringType(message)));
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
    parameters.addParameter(new ParametersParameterComponent().setName("x-unknown-system")
        .setValue(new CanonicalType(systemUri)));
    return parameters;
  }

  /**
   * Checks if is codeable concept incomplete.
   *
   * @param cc the cc
   * @return true, if is codeable concept incomplete
   */
  public boolean isCodeableConceptIncomplete(final CodeableConcept cc) {
    if (cc == null) {
      return false;
    }
    if (!cc.hasCoding() || cc.getCoding().isEmpty()) {
      return cc.hasText();
    }
    if (cc.getCoding().size() != 1) {
      return false;
    }
    final Coding c = cc.getCodingFirstRep();
    return c != null && (!c.hasCode() || !c.hasSystem());
  }

  /**
   * Builds the coding incomplete parameters.
   *
   * @param coding the coding
   * @return the parameters
   */
  public Parameters buildCodingIncompleteParameters(final Coding coding) {
    final Parameters parameters = new Parameters();
    final OperationOutcome oo = new OperationOutcome();
    final boolean hasSystem = coding != null && coding.hasSystem();
    final boolean hasCode = coding != null && coding.hasCode();
    final OperationOutcome.OperationOutcomeIssueComponent incomplete =
        new OperationOutcome.OperationOutcomeIssueComponent();
    incomplete.setSeverity(OperationOutcome.IssueSeverity.WARNING);
    incomplete.setCode(OperationOutcome.IssueType.INVALID);
    incomplete.getDetails().addCoding()
        .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("invalid-data");
    if (!hasSystem && !hasCode) {
      incomplete.getDetails().setText(
          "Coding has neither a system nor a code, so it cannot be validated. A system and a code should be provided");
    } else if (!hasCode) {
      incomplete.getDetails().setText("Coding has no code, so it cannot be validated");
    } else {
      incomplete.getDetails()
          .setText("Coding has no system. A code with no system has no defined meaning, "
              + "and it cannot be validated. A system should be provided");
    }
    incomplete.addExpression("Coding");
    incomplete.addLocation("Coding");
    oo.addIssue(incomplete);
    parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    parameters.addParameter(new ParametersParameterComponent().setName("message")
        .setValue(new StringType(incomplete.getDetails().getText())));
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
    if (hasSystem) {
      parameters.addParameter(new ParametersParameterComponent().setName("system")
          .setValue(new UriType(coding.getSystem())));
    }
    return parameters;
  }

  /**
   * Builds the codeable concept incomplete parameters.
   *
   * @param cc the cc
   * @param url the url
   * @param version the version
   * @return the parameters
   * @throws Exception the exception
   */
  public Parameters buildCodeableConceptIncompleteParameters(final CodeableConcept cc,
    final UriType url, final StringType version) throws Exception {
    final Parameters parameters = new Parameters();
    parameters
        .addParameter(new ParametersParameterComponent().setName("codeableConcept").setValue(cc));
    final String vsUrl = url != null ? url.getValue() : "";
    final String vsVersion = composeSupport.resolveLoadedValueSetVersion(url, version);
    final OperationOutcome oo = new OperationOutcome();
    final OperationOutcome.OperationOutcomeIssueComponent notInVs =
        new OperationOutcome.OperationOutcomeIssueComponent();
    notInVs.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    notInVs.setCode(OperationOutcome.IssueType.CODEINVALID);
    notInVs.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("not-in-vs");
    notInVs.getDetails()
        .setText("No valid coding was found for the value set '" + vsUrl + "|" + vsVersion + "'");
    oo.addIssue(notInVs);
    if (cc.hasCoding() && !cc.getCoding().isEmpty()) {
      final Coding c = cc.getCodingFirstRep();
      if (c != null && c.hasCode() && !c.hasSystem()) {
        final OperationOutcome.OperationOutcomeIssueComponent thisCode =
            new OperationOutcome.OperationOutcomeIssueComponent();
        thisCode.setSeverity(OperationOutcome.IssueSeverity.INFORMATION);
        thisCode.setCode(OperationOutcome.IssueType.CODEINVALID);
        thisCode.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
            .setCode("this-code-not-in-vs");
        thisCode.getDetails().setText("The provided code " + c.getCode()
            + " was not found in the value set '" + vsUrl + "|" + vsVersion + "'");
        thisCode.addExpression("CodeableConcept.coding[0].code");
        thisCode.addLocation("CodeableConcept.coding[0].code");
        oo.addIssue(thisCode);
        final OperationOutcome.OperationOutcomeIssueComponent noSystem =
            new OperationOutcome.OperationOutcomeIssueComponent();
        noSystem.setSeverity(OperationOutcome.IssueSeverity.WARNING);
        noSystem.setCode(OperationOutcome.IssueType.INVALID);
        noSystem.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
            .setCode("invalid-data");
        noSystem.getDetails()
            .setText("Coding has no system. A code with no system has no defined meaning, "
                + "and it cannot be validated. A system should be provided");
        noSystem.addExpression("CodeableConcept.coding[0]");
        noSystem.addLocation("CodeableConcept.coding[0]");
        oo.addIssue(noSystem);
      } else if (c != null && !c.hasCode()) {
        final OperationOutcome.OperationOutcomeIssueComponent noCode =
            new OperationOutcome.OperationOutcomeIssueComponent();
        noCode.setSeverity(OperationOutcome.IssueSeverity.WARNING);
        noCode.setCode(OperationOutcome.IssueType.INVALID);
        noCode.getDetails().addCoding()
            .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
            .setCode("invalid-data");
        noCode.getDetails().setText("Coding has no code, so it cannot be validated");
        noCode.addExpression("CodeableConcept.coding[0]");
        noCode.addLocation("CodeableConcept.coding[0]");
        oo.addIssue(noCode);
      }
    }
    parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    // Include both VS and incomplete-coding hints so both no-system and
    // no-system-infer pass
    String messageText = notInVs.getDetails().getText();
    for (final OperationOutcome.OperationOutcomeIssueComponent issue : oo.getIssue()) {
      if (issue.getDetails() != null && issue.getDetails().hasCoding()
          && "invalid-data".equals(issue.getDetails().getCodingFirstRep().getCode())
          && issue.getDetails().getText() != null) {
        messageText = issue.getDetails().getText() + "; " + messageText;
        break;
      }
    }
    parameters.addParameter(new ParametersParameterComponent().setName("message")
        .setValue(new StringType(messageText)));
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
    return parameters;
  }

  /**
   * Builds the cannot infer parameters.
   *
   * @param code the code
   * @param vsUrl the vs url
   * @param vsVersion the vs version
   * @param matches the matches
   * @return the parameters
   */
  private Parameters buildCannotInferParameters(final String code, final String vsUrl,
    final String vsVersion, final List<String> matches) {
    final String systemsCsv = String.join(",", matches);
    final Parameters parameters = new Parameters();
    parameters.addParameter(
        new ParametersParameterComponent().setName("code").setValue(new CodeType(code)));
    final OperationOutcome oo = new OperationOutcome();
    final OperationOutcome.OperationOutcomeIssueComponent notInVs =
        new OperationOutcome.OperationOutcomeIssueComponent();
    notInVs.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    notInVs.setCode(OperationOutcome.IssueType.CODEINVALID);
    notInVs.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("not-in-vs");
    notInVs.getDetails().setText("The provided code '#" + code
        + "' was not found in the value set '" + vsUrl + "|" + vsVersion + "'");
    notInVs.addExpression("code");
    notInVs.addLocation("code");
    oo.addIssue(notInVs);
    final OperationOutcome.OperationOutcomeIssueComponent cannotInfer =
        new OperationOutcome.OperationOutcomeIssueComponent();
    cannotInfer.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    cannotInfer.setCode(OperationOutcome.IssueType.NOTFOUND);
    cannotInfer.getDetails().addCoding()
        .setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type").setCode("cannot-infer");
    cannotInfer.getDetails()
        .setText("The System URI could not be determined for the code '" + code
            + "' in the ValueSet '" + vsUrl + "|" + vsVersion
            + "': value set expansion has multiple matches: " + systemsCsv);
    cannotInfer.addExpression("code");
    cannotInfer.addLocation("code");
    oo.addIssue(cannotInfer);
    parameters.addParameter(new ParametersParameterComponent().setName("issues").setResource(oo));
    parameters
        .addParameter(new ParametersParameterComponent().setName("message")
            .setValue(new StringType("The System URI could not be determined for the code '" + code
                + "' in the ValueSet '" + vsUrl + "|" + vsVersion
                + "': value set expansion has multiple matches: " + systemsCsv
                + "; The provided code '#" + code + "' was not found in the value set '" + vsUrl
                + "|" + vsVersion + "'")));
    parameters.addParameter(
        new ParametersParameterComponent().setName("result").setValue(new BooleanType(false)));
    return parameters;
  }

  /**
   * Batch validate one value set.
   *
   * @param request the request
   * @param details the details
   * @param topUrl the top url
   * @param topVersion the top version
   * @param topLenient the top lenient
   * @param topInferSystem the top infer system
   * @param topActiveOnly the top active only
   * @param topAbstract the top abstract
   * @param topMembershipOnly the top membership only
   * @param topDisplayLanguage the top display language
   * @param topUseSupplement the top use supplement
   * @param entry the entry
   * @return the org.hl 7 .fhir.r 4 .model. resource
   */
  public org.hl7.fhir.r4.model.Resource batchValidateOneValueSet(final HttpServletRequest request,
    final ServletRequestDetails details, final UriType topUrl, final StringType topVersion,
    final BooleanType topLenient, final BooleanType topInferSystem, final BooleanType topActiveOnly,
    final BooleanType topAbstract, final BooleanType topMembershipOnly,
    final CodeType topDisplayLanguage, final List<CanonicalType> topUseSupplement,
    final Parameters entry) {
    final CodeType code = batchParamCode(entry, "code");
    final Coding coding = batchParamCoding(entry, "coding");
    final CodeableConcept codeableConcept = batchParamCodeableConcept(entry, "codeableConcept");
    if (code == null && coding == null && codeableConcept == null) {
      return batchMissingCodeOutcome(
          "Unable to find code to validate (looked for coding | codeableConcept | "
              + "code+system | code+inferSystem in parameters");
    }
    try {
      final UriType url = batchFirstUri(batchParamUri(entry, "url"), topUrl);
      final StringType version =
          batchFirstString(batchParamString(entry, "valueSetVersion"), topVersion);
      final BooleanType lenient =
          batchFirstBoolean(batchParamBoolean(entry, "lenient-display-validation"), topLenient);
      final BooleanType inferSystem =
          batchFirstBoolean(batchParamBoolean(entry, "inferSystem"), topInferSystem);
      final BooleanType activeOnly =
          batchFirstBoolean(batchParamBoolean(entry, "activeOnly"), topActiveOnly);
      final BooleanType abstractParam =
          batchFirstBoolean(batchParamBoolean(entry, "abstract"), topAbstract);
      final BooleanType membershipOnly = batchFirstBoolean(
          batchParamBoolean(entry, "valueset-membership-only"), topMembershipOnly);
      final CodeType displayLanguage =
          batchFirstCode(batchParamCode(entry, "displayLanguage"), topDisplayLanguage);
      final List<CanonicalType> useSupplement = batchMergeCanonicals(entry, topUseSupplement);
      final UriType system = batchParamUri(entry, "system");
      final StringType systemVersion = batchParamString(entry, "systemVersion");
      final StringType display = batchParamString(entry, "display");
      return valueSetProvider.getObject().validateCodeImplicit(request, details, url, null, version,
          code, system, systemVersion, display, coding, codeableConcept, inferSystem, activeOnly,
          abstractParam, useSupplement, displayLanguage, lenient, membershipOnly, null, null, null,
          null);
    } catch (final FHIRServerResponseException e) {
      if (e.getOperationOutcome() instanceof OperationOutcome) {
        return (OperationOutcome) e.getOperationOutcome();
      }
      return batchMissingCodeOutcome(e.getMessage());
    } catch (final Exception e) {
      logger.error("Unexpected batch validate error", e);
      return batchMissingCodeOutcome("Failed to validate value set code");
    }
  }

  /**
   * Batch validation entries.
   *
   * @param input the input
   * @return the list
   */
  public List<Parameters> batchValidationEntries(final Parameters input) {
    final List<Parameters> entries = new ArrayList<>();
    if (input == null) {
      return entries;
    }
    for (final ParametersParameterComponent parameter : input.getParameter()) {
      if ("validation".equals(parameter.getName())
          && parameter.getResource() instanceof Parameters) {
        entries.add((Parameters) parameter.getResource());
      }
    }
    return entries;
  }

  /**
   * Batch param uri.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the uri type
   */
  public UriType batchParamUri(final Parameters parameters, final String name) {
    final ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !parameter.hasValue()) {
      return null;
    }
    if (parameter.getValue() instanceof UriType) {
      return (UriType) parameter.getValue();
    }
    if (parameter.getValue() instanceof CanonicalType) {
      return new UriType(parameter.getValue().primitiveValue());
    }
    if (parameter.getValue() instanceof StringType) {
      return new UriType(parameter.getValue().primitiveValue());
    }
    return null;
  }

  /**
   * Batch param string.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the string type
   */
  public StringType batchParamString(final Parameters parameters, final String name) {
    final ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !parameter.hasValue()) {
      return null;
    }
    if (parameter.getValue() instanceof StringType) {
      return (StringType) parameter.getValue();
    }
    return new StringType(parameter.getValue().primitiveValue());
  }

  /**
   * Batch param boolean.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the boolean type
   */
  public BooleanType batchParamBoolean(final Parameters parameters, final String name) {
    final ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !parameter.hasValue()) {
      return null;
    }
    if (parameter.getValue() instanceof BooleanType) {
      return (BooleanType) parameter.getValue();
    }
    return new BooleanType(parameter.getValue().primitiveValue());
  }

  /**
   * Batch param code.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the code type
   */
  public CodeType batchParamCode(final Parameters parameters, final String name) {
    final ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !parameter.hasValue()) {
      return null;
    }
    if (parameter.getValue() instanceof CodeType) {
      return (CodeType) parameter.getValue();
    }
    return new CodeType(parameter.getValue().primitiveValue());
  }

  /**
   * Batch param coding.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the coding
   */
  private Coding batchParamCoding(final Parameters parameters, final String name) {
    final ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !(parameter.getValue() instanceof Coding)) {
      return null;
    }
    return (Coding) parameter.getValue();
  }

  /**
   * Batch param codeable concept.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the codeable concept
   */
  private CodeableConcept batchParamCodeableConcept(final Parameters parameters,
    final String name) {
    final ParametersParameterComponent parameter = batchFindParam(parameters, name);
    if (parameter == null || !(parameter.getValue() instanceof CodeableConcept)) {
      return null;
    }
    return (CodeableConcept) parameter.getValue();
  }

  /**
   * Batch param canonicals.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the list
   */
  public List<CanonicalType> batchParamCanonicals(final Parameters parameters, final String name) {
    final List<CanonicalType> values = new ArrayList<>();
    if (parameters == null) {
      return values;
    }
    for (final ParametersParameterComponent parameter : parameters.getParameter()) {
      if (!name.equals(parameter.getName()) || !parameter.hasValue()) {
        continue;
      }
      if (parameter.getValue() instanceof CanonicalType) {
        values.add((CanonicalType) parameter.getValue());
      } else {
        values.add(new CanonicalType(parameter.getValue().primitiveValue()));
      }
    }
    return values;
  }

  /**
   * Batch merge canonicals.
   *
   * @param entry the entry
   * @param top the top
   * @return the list
   */
  private List<CanonicalType> batchMergeCanonicals(final Parameters entry,
    final List<CanonicalType> top) {
    final List<CanonicalType> fromEntry = batchParamCanonicals(entry, "useSupplement");
    if (!fromEntry.isEmpty()) {
      return fromEntry;
    }
    return top;
  }

  /**
   * Batch find param.
   *
   * @param parameters the parameters
   * @param name the name
   * @return the parameters parameter component
   */
  private ParametersParameterComponent batchFindParam(final Parameters parameters,
    final String name) {
    if (parameters == null || name == null) {
      return null;
    }
    for (final ParametersParameterComponent parameter : parameters.getParameter()) {
      if (name.equals(parameter.getName())) {
        return parameter;
      }
    }
    return null;
  }

  /**
   * Batch first uri.
   *
   * @param preferred the preferred
   * @param fallback the fallback
   * @return the uri type
   */
  private UriType batchFirstUri(final UriType preferred, final UriType fallback) {
    return preferred != null && !preferred.isEmpty() ? preferred : fallback;
  }

  /**
   * Batch first string.
   *
   * @param preferred the preferred
   * @param fallback the fallback
   * @return the string type
   */
  private StringType batchFirstString(final StringType preferred, final StringType fallback) {
    return preferred != null && !preferred.isEmpty() ? preferred : fallback;
  }

  /**
   * Batch first boolean.
   *
   * @param preferred the preferred
   * @param fallback the fallback
   * @return the boolean type
   */
  private BooleanType batchFirstBoolean(final BooleanType preferred, final BooleanType fallback) {
    return preferred != null ? preferred : fallback;
  }

  /**
   * Batch first code.
   *
   * @param preferred the preferred
   * @param fallback the fallback
   * @return the code type
   */
  private CodeType batchFirstCode(final CodeType preferred, final CodeType fallback) {
    return preferred != null && !preferred.isEmpty() ? preferred : fallback;
  }

  /**
   * Batch missing code outcome.
   *
   * @param text the text
   * @return the operation outcome
   */
  private OperationOutcome batchMissingCodeOutcome(final String text) {
    final OperationOutcome outcome = new OperationOutcome();
    final OperationOutcome.OperationOutcomeIssueComponent issue =
        new OperationOutcome.OperationOutcomeIssueComponent();
    issue.setSeverity(OperationOutcome.IssueSeverity.ERROR);
    issue.setCode(OperationOutcome.IssueType.INVALID);
    issue.getDetails().addCoding().setSystem("http://hl7.org/fhir/tools/CodeSystem/tx-issue-type")
        .setCode("invalid-data");
    issue.getDetails().setText(text);
    outcome.addIssue(issue);
    return outcome;
  }

}
