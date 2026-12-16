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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.antlr.v4.runtime.RecognitionException;
import org.apache.commons.lang3.StringUtils;
import org.apache.lucene.search.Query;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.wci.termhub.ecl.EclToLuceneConverter;
import com.wci.termhub.lucene.LuceneDataAccess;
import com.wci.termhub.lucene.LuceneQueryBuilder;
import com.wci.termhub.model.Concept;
import com.wci.termhub.model.ConceptRef;
import com.wci.termhub.model.ConceptRelationship;
import com.wci.termhub.model.ConceptTreePosition;
import com.wci.termhub.model.HasId;
import com.wci.termhub.model.IncludeParam;
import com.wci.termhub.model.Mapping;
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

/**
 * Utility for complex terminology operations (with caching).
 */
public final class TerminologyUtility {

  /** The logger. */
  private static Logger logger = LoggerFactory.getLogger(TerminologyUtility.class);

  /** The converter. */
  private static EclToLuceneConverter converter = new EclToLuceneConverter();

  /**
   * Cross-request cache of resolved {@link Terminology} keyed by
   * terminology|publisher|version|filterUnloaded. Terminology metadata is static per version;
   * invalidated via {@link #clearTerminologyCache()} on index mutations.
   */
  private static final Map<String, Terminology> TERMINOLOGY_CACHE = new ConcurrentHashMap<>();

  /**
   * Instantiates an empty {@link TerminologyUtility}.
   */
  private TerminologyUtility() {
    // n/a
  }

  /**
   * Takes a value like "http://snomed.info/sct", or "SNOMEDCT_US" and it returns an object with
   * abbreviation, publisher, version, and uri set. It attempts to align with currently installed
   * terminologies and if unable returns default values.
   *
   * @param searchService the search service
   * @param value the value
   * @param matchString the match string
   * @return the terminology
   * @throws Exception the exception
   */
  public static TerminologyRef getTerminology(final EntityRepositoryService searchService,
    final String value, final String matchString) throws Exception {

    final TerminologyRef ref = new TerminologyRef();
    final String query = StringUtility.composeQuery("AND",
        StringUtility.composeQuery("OR", StringUtility.escapeKeywordField("abbreviation", value),
            StringUtility.escapeKeywordField("uri", value)));

    final ResultList<Terminology> list =
        searchService.find(new SearchParameters(query, null, null, null, null), Terminology.class);

    // NO matches
    if (list.getItems().isEmpty()) {
      ref.setAbbreviation(value);
      ref.setUri(value);
      // This happens if you do not load the terminology first
      ref.setPublisher("unknown");
      ref.setVersion("unknown");
      // return ref;
    }
    if (list.getItems().size() == 1) {
      final Terminology terminology = list.getItems().get(0);
      ref.setAbbreviation(terminology.getAbbreviation());
      ref.setUri(terminology.getUri());
      ref.setPublisher(terminology.getPublisher());
      ref.setVersion(terminology.getVersion());
    }
    // pick first that matches matchString
    else {
      // Try matching version first
      Terminology terminology = list.getItems().stream()
          .filter(t -> t.getVersion().equals(matchString)).findFirst().orElse(null);
      // if none match, pick the first one
      if (terminology == null) {
        terminology = list.getItems().stream().filter(t -> t.toString().contains(matchString))
            .findFirst().orElse(null);

        if (terminology == null) {
          terminology = list.getItems().get(0);
        } else {
          if (logger.isDebugEnabled()) {
            logger.debug("  found match on terminology string = " + matchString);
          }

        }
      } else {
        if (logger.isDebugEnabled()) {
          logger.debug("  found match on version = " + matchString);
        }
      }
      ref.setAbbreviation(terminology.getAbbreviation());
      ref.setUri(terminology.getUri());
      ref.setPublisher(terminology.getPublisher());
      ref.setVersion(terminology.getVersion());
    }

    return ref;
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

    return getTerminology(searchService, terminology, publisher, version, true);
  }

  /**
   * Gets the terminology.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param publisher the publisher
   * @param version the version
   * @param filterUnloaded the filter unloaded
   * @return the terminology
   * @throws Exception the exception
   */
  public static Terminology getTerminology(final EntityRepositoryService searchService,
    final String terminology, final String publisher, final String version,
    final boolean filterUnloaded) throws Exception {

    final String cacheKey = terminology + "|" + publisher + "|" + version + "|" + filterUnloaded;
    final Terminology cached = TERMINOLOGY_CACHE.get(cacheKey);
    if (cached != null) {
      return cached;
    }

    final String terminologyQuery = getTerminologyAbbrQuery(terminology, publisher, version);
    final SearchParameters searchParameters = new SearchParameters(terminologyQuery, 2, 0);
    searchParameters.setFilterUnloaded(filterUnloaded);
    if (logger.isDebugEnabled()) {
      logger.debug("  terminology query = " + terminologyQuery);
    }
    final ResultList<Terminology> tlist = searchService.find(searchParameters, Terminology.class);

    if (tlist.getItems().isEmpty()) {
      return null;
    }
    if (tlist.getItems().size() > 1) {
      throw new Exception(
          "Too many terminology matches = " + terminology + ", " + publisher + ", " + version);
    }

    final Terminology result = tlist.getItems().get(0);
    // Only cache resolved (non-null) results so a not-yet-loaded terminology is re-queried
    TERMINOLOGY_CACHE.put(cacheKey, result);
    return result;
  }

  /**
   * Clears the cross-request terminology cache. Must be invoked whenever the Terminology index is
   * mutated (load, update, remove, reindex) to avoid returning stale metadata.
   */
  public static void clearTerminologyCache() {
    TERMINOLOGY_CACHE.clear();
  }

  /**
   * Gets the subset.
   *
   * @param searchService the search service
   * @param abbreviation the abbreviation
   * @param publisher the publisher
   * @param version the version
   * @return the subset
   * @throws Exception the exception
   */
  public static Subset getSubset(final EntityRepositoryService searchService,
    final String abbreviation, final String publisher, final String version) throws Exception {

    final ResultList<Subset> tlist = searchService.find(
        new SearchParameters(getTerminologyQuery(abbreviation, publisher, version), 2, 0),
        Subset.class);

    if (tlist.getItems().isEmpty()) {
      return null;
    }
    if (tlist.getItems().size() > 1) {
      throw new Exception(
          "Too many subset matches = " + abbreviation + ", " + publisher + ", " + version);
    }

    return tlist.getItems().get(0);
  }

  /**
   * Gets the mapset.
   *
   * @param searchService the search service
   * @param abbreviation the abbreviation
   * @param publisher the publisher
   * @param version the version
   * @return the mapset
   * @throws Exception the exception
   */
  public static Mapset getMapset(final EntityRepositoryService searchService,
    final String abbreviation, final String publisher, final String version) throws Exception {

    final ResultList<Mapset> tlist = searchService.find(
        new SearchParameters(getTerminologyQuery(abbreviation, publisher, version), 2, 0),
        Mapset.class);

    if (tlist.getItems().isEmpty()) {
      return null;
    }
    if (tlist.getItems().size() > 1) {
      throw new Exception(
          "Too many mapset matches = " + abbreviation + ", " + publisher + ", " + version);
    }

    return tlist.getItems().get(0);
  }

  /**
   * Gets the terminology query.
   *
   * @param terminology the terminology
   * @param publisher the publisher
   * @param version the version
   * @return the terminology query
   */
  public static String getTerminologyQuery(final String terminology, final String publisher,
    final String version) {

    return StringUtility.composeQuery("AND",
        StringUtility.escapeKeywordField("terminology", terminology),
        StringUtility.escapeKeywordField("publisher", publisher),
        StringUtility.escapeKeywordField("version", version));
  }

  /**
   * Gets the terminology query.
   *
   * @param abbreviation the abbreviation
   * @param publisher the publisher
   * @param version the version
   * @return the terminology query
   */
  public static String getTerminologyAbbrQuery(final String abbreviation, final String publisher,
    final String version) {

    return StringUtility.composeQuery("AND",
        StringUtility.escapeKeywordField("abbreviation", abbreviation),
        StringUtility.escapeKeywordField("publisher", publisher),
        StringUtility.escapeKeywordField("version", version));
  }

  /**
   * Gets the terminology uri query.
   *
   * @param uri the uri
   * @param publisher the publisher
   * @param version the version
   * @return the terminology uri query
   */
  public static String getTerminologyUriQuery(final String uri, final String publisher,
    final String version) {

    return StringUtility.composeQuery("AND", StringUtility.escapeKeywordField("uri", uri),
        StringUtility.escapeKeywordField("publisher", uri),
        StringUtility.escapeKeywordField("version", uri));
  }

  /**
   * Gets the concept.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param code the code
   * @return the concept
   * @throws Exception the exception
   */
  public static Concept getConcept(final EntityRepositoryService searchService,
    final Terminology terminology, final String code) throws Exception {
    return getConcept(searchService, terminology.getAbbreviation(), terminology.getPublisher(),
        terminology.getVersion(), code);
  }

  /**
   * Gets the concept.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param publisher the publisher
   * @param version the version
   * @param code the code
   * @return the concept
   * @throws Exception the exception
   */
  public static Concept getConcept(final EntityRepositoryService searchService,
    final String terminology, final String publisher, final String version, final String code)
    throws Exception {
    final SearchParameters params = new SearchParameters(2, 0);
    final String t = code.startsWith("V-") ? "SRC" : terminology;
    params
        .setQuery(StringUtility.composeQuery("AND", StringUtility.escapeKeywordField("code", code),
            StringUtility.escapeKeywordField("terminology", t),
            StringUtility.escapeKeywordField("publisher", publisher),
            StringUtility.escapeKeywordField("version", version)));

    final ResultList<Concept> list = searchService.find(params, Concept.class);

    if (list.getItems().isEmpty()) {
      return null;
    }
    return list.getItems().get(0);

  }

  /**
   * Gets the concept ref.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param code the code
   * @return the concept ref
   * @throws Exception the exception
   */
  public static Concept getConceptRef(final EntityRepositoryService searchService,
    final Terminology terminology, final String code) throws Exception {
    return getConceptRef(searchService, terminology.getAbbreviation(), terminology.getPublisher(),
        terminology.getVersion(), code);
  }

  /**
   * Returns the concept.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param publisher the publisher
   * @param version the version
   * @param code the code
   * @return the concept
   * @throws Exception the exception
   */
  public static Concept getConceptRef(final EntityRepositoryService searchService,
    final String terminology, final String publisher, final String version, final String code)
    throws Exception {
    final SearchParameters nameParams = new SearchParameters(2, 0);
    final String t = code.startsWith("V-") ? "SRC" : terminology;
    nameParams
        .setQuery(StringUtility.composeQuery("AND", StringUtility.escapeKeywordField("code", code),
            StringUtility.escapeKeywordField("terminology", t),
            StringUtility.escapeKeywordField("publisher", publisher),
            StringUtility.escapeKeywordField("version", version)));
    final ResultList<Concept> list = searchService.findFields(nameParams,
        ModelUtility.asList("id", "name", "code", "terminology", "version", "publisher", "leaf"),
        Concept.class);
    if (list.getItems().isEmpty()) {
      return null;
    }
    return list.getItems().get(0);

  }

  /**
   * Gets the concept name.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param publisher the publisher
   * @param version the version
   * @param code the code
   * @return the concept name
   * @throws Exception the exception
   */
  public static String getConceptName(final EntityRepositoryService searchService,
    final String terminology, final String publisher, final String version, final String code)
    throws Exception {
    final SearchParameters nameParams = new SearchParameters(2, 0);
    final String t = code.startsWith("V-") ? "SRC" : terminology;
    nameParams
        .setQuery(StringUtility.composeQuery("AND", StringUtility.escapeKeywordField("code", code),
            StringUtility.escapeKeywordField("terminology", t),
            StringUtility.escapeKeywordField("publisher", publisher),
            StringUtility.escapeKeywordField("version", version)));

    final ResultList<Concept> list =
        searchService.findFields(nameParams, ModelUtility.asList("name"), Concept.class);
    if (list.getItems().isEmpty()) {
      return null;
    }
    return list.getItems().get(0).getName();

  }

  /**
   * Compute tree.
   *
   * @param searchService the search service
   * @param treePosition the tree position
   * @return the concept tree position
   * @throws Exception the exception
   */
  public static ConceptTreePosition computeTree(final EntityRepositoryService searchService,
    final ConceptTreePosition treePosition) throws Exception {

    ConceptTreePosition tree = null;
    final SearchParameters params = new SearchParameters(2, 0);

    // the current tree variables (ancestor path and local tree)
    // initially top-level
    String partAncPath = "";
    // initially the empty tree
    ConceptTreePosition parentTree = tree;

    final String ancestorPath =
        StringUtils.isEmpty(treePosition.getAncestorPath()) ? "" : treePosition.getAncestorPath();

    // Prepare lucene
    final String fullAncPath = ancestorPath + (StringUtils.isEmpty(ancestorPath) ? "" : "~")
        + treePosition.getConcept().getCode();
    // Iterate over ancestor path
    final StringBuilder finalQuery = new StringBuilder();
    for (final String code : fullAncPath.split("~")) {
      finalQuery.setLength(0);
      finalQuery.append(StringUtility.escapeKeywordField("concept.code", code));
      finalQuery.append(" AND ");
      finalQuery
          .append(StringUtility.escapeKeywordField("terminology", treePosition.getTerminology()));
      finalQuery.append(" AND ");
      finalQuery.append(StringUtility.escapeKeywordField("publisher", treePosition.getPublisher()));
      finalQuery.append(" AND ");
      finalQuery.append(StringUtility.escapeKeywordField("version", treePosition.getVersion()));
      if (partAncPath.isEmpty()) {
        finalQuery.append(" AND ancestorPath:\"\"");
      } else {
        finalQuery.append(" AND ancestorPath:").append(StringUtility.escapeQuery(partAncPath));
      }

      params.setQuery(finalQuery.toString());
      final ResultList<ConceptTreePosition> list =
          searchService.find(params, ConceptTreePosition.class);
      if (list.getItems().isEmpty()) {
        throw new Exception("Unable to find matching tree position for ancestor = " + finalQuery);
      }
      if (list.getItems().size() > 1) {
        throw new Exception("Too many matching tree positions for ancestor = " + finalQuery
            + ". Found " + list.getItems().size() + " matches.");
      }

      final ConceptTreePosition partTree = new ConceptTreePosition(list.getItems().get(0));
      // Set the final return value to the top node
      if (tree == null) {
        tree = partTree;
      }

      if (parentTree != null) {
        parentTree.getChildren().add(partTree);
      }

      // set parent tree to the just constructed
      parentTree = partTree;
      partAncPath += (partAncPath.equals("") ? "" : "~") + code;

    }

    return tree;
  }

  /**
   * Resolve expression.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param expression the expression
   * @return the list
   * @throws Exception the exception
   */
  public static List<String> resolveExpression(final EntityRepositoryService searchService,
    final Terminology terminology, final String expression) throws Exception {
    final Query query = getExpressionQuery(expression);
    return searchService.findAllWithFields(query, ModelUtility.asList("code"), Concept.class)
        .stream().map(c -> c.getCode()).toList();
  }

  /**
   * Resolve expression ids.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param expression the expression
   * @return the list
   * @throws Exception the exception
   */
  public static List<String> resolveExpressionIds(final EntityRepositoryService searchService,
    final Terminology terminology, final String expression) throws Exception {
    final Query query = getExpressionQuery(expression);
    return searchService.findAllIds(query, Concept.class);
  }

  /**
   * Gets the ancestor codes.
   *
   * @param searchService the search service
   * @param concept the concept
   * @return the ancestor codes
   * @throws Exception the exception
   */
  public static Set<String> getAncestorCodes(final EntityRepositoryService searchService,
    final Concept concept) throws Exception {
    return concept.getAncestors().stream().map(ConceptRef::getCode).collect(Collectors.toSet());
  }

  /**
   * Gets the parent codes.
   *
   * @param searchService the search service
   * @param concept the concept
   * @return the parent codes
   * @throws Exception the exception
   */
  public static Set<String> getParentCodes(final EntityRepositoryService searchService,
    final Concept concept) throws Exception {
    return concept.getParents().stream().map(ConceptRef::getCode).collect(Collectors.toSet());
  }

  /**
   * Gets the parents.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param concept the concept
   * @return the parents
   * @throws Exception the exception
   */
  public static List<ConceptRef> getParents(final EntityRepositoryService searchService,
    final Terminology terminology, final Concept concept) throws Exception {

    final String termQuery = getTerminologyQuery(terminology.getAbbreviation(),
        terminology.getPublisher(), terminology.getVersion());
    final List<ConceptRelationship> list = searchService.findAll(StringUtility.composeQuery("AND",
        termQuery, StringUtility.escapeKeywordField("from.code", concept.getCode()),
        "hierarchical:true", "active:true"), null, ConceptRelationship.class);

    final Map<String, ConceptRef> byCode = new LinkedHashMap<>();
    for (final ConceptRelationship relationship : list) {
      if (relationship.getHierarchical() == null || !relationship.getHierarchical()) {
        continue;
      }
      final ConceptRef parentRef = relationship.getTo();
      if (parentRef == null || parentRef.getCode() == null) {
        continue;
      }
      byCode.putIfAbsent(parentRef.getCode(), parentRef);
    }
    return List.copyOf(byCode.values());
  }

  /**
   * Populate concept.
   *
   * @param concept the concept
   * @param includeParam the include param
   * @param terminology the terminology
   * @param searchService the search service
   * @throws Exception the exception
   */
  public static void populateConcept(final Concept concept, final IncludeParam includeParam,
    final Terminology terminology, final EntityRepositoryService searchService) throws Exception {

    if (!includeParam.isRelationships() && !concept.getRelationships().isEmpty()) {
      concept.setRelationships(new ArrayList<>());
    }
    if (concept.getChildren().isEmpty() && includeParam.isChildren()) {
      concept.setChildren(TerminologyUtility.getChildren(searchService, terminology, concept));
    }
    if (concept.getDescendants().isEmpty() && includeParam.isDescendants()) {
      concept
          .setDescendants(TerminologyUtility.getDescendants(searchService, terminology, concept));
    }
    if (concept.getParents().isEmpty() && includeParam.isParents()) {
      concept.setParents(TerminologyUtility.getParents(searchService, terminology, concept));
    }

    if (concept.getInverseRelationships().isEmpty() && includeParam.isInverseRelationships()) {
      concept.setInverseRelationships(
          TerminologyUtility.getInverseRelationships(searchService, terminology, concept));
    }
    if (concept.getTreePositions().isEmpty() && includeParam.isTreePositions()) {
      concept.setTreePositions(
          TerminologyUtility.getTreePositions(searchService, terminology, concept));
    }
  }

  /**
   * Gets the children.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param concept the concept
   * @return the children
   * @throws Exception the exception
   */
  public static List<ConceptRef> getChildren(final EntityRepositoryService searchService,
    final Terminology terminology, final Concept concept) throws Exception {

    final String termQuery = getTerminologyQuery(terminology.getAbbreviation(),
        terminology.getPublisher(), terminology.getVersion());
    final List<ConceptRelationship> list = searchService.findAll(StringUtility.composeQuery("AND",
        termQuery, StringUtility.escapeKeywordField("to.code", concept.getCode()),
        "hierarchical:true", "active:true"), null, ConceptRelationship.class);

    final Map<String, ConceptRef> byCode = new LinkedHashMap<>();
    for (final ConceptRelationship relationship : list) {
      if (relationship.getHierarchical() == null || !relationship.getHierarchical()) {
        continue;
      }
      final ConceptRef childRef = relationship.getFrom();
      if (childRef == null || childRef.getCode() == null) {
        continue;
      }
      childRef.setDefined(true);
      byCode.putIfAbsent(childRef.getCode(), childRef);
    }
    return List.copyOf(byCode.values());
  }

  /**
   * Gets the relationships.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param concept the concept
   * @return the relationships
   * @throws Exception the exception
   */
  public static List<ConceptRelationship> getRelationships(
    final EntityRepositoryService searchService, final Terminology terminology,
    final Concept concept) throws Exception {

    final SearchParameters params = new SearchParameters(StringUtility.composeQuery("AND",
        StringUtility.escapeKeywordField("from.code", concept.getCode())), 0, 2000, "", true);

    final ResultList<ConceptRelationship> list =
        searchService.find(params, ConceptRelationship.class);

    return list.getItems();
  }

  /**
   * Gets the inverse relationships.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param concept the concept
   * @return the inverse relationships
   * @throws Exception the exception
   */
  public static List<ConceptRelationship> getInverseRelationships(
    final EntityRepositoryService searchService, final Terminology terminology,
    final Concept concept) throws Exception {

    final SearchParameters params = new SearchParameters(StringUtility.composeQuery("AND",
        StringUtility.escapeKeywordField("to.code", concept.getCode())), 0, 2000, "", true);

    final ResultList<ConceptRelationship> list =
        searchService.find(params, ConceptRelationship.class);

    return list.getItems();
  }

  /**
   * Gets the tree positions.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param concept the concept
   * @return the tree positions
   * @throws Exception the exception
   */
  public static List<ConceptTreePosition> getTreePositions(
    final EntityRepositoryService searchService, final Terminology terminology,
    final Concept concept) throws Exception {

    final SearchParameters params = new SearchParameters(
        StringUtility.composeQuery("AND",
            StringUtility.escapeKeywordField("terminology", terminology.getAbbreviation()),
            StringUtility.escapeKeywordField("concept.code", concept.getCode())),
        0, 2000, "", true);

    final ResultList<ConceptTreePosition> list =
        searchService.find(params, ConceptTreePosition.class);

    return list.getItems();
  }

  /**
   * Gets the descendants.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param concept the concept
   * @return the descendants
   * @throws Exception the exception
   */
  public static List<ConceptRef> getDescendants(final EntityRepositoryService searchService,
    final Terminology terminology, final Concept concept) throws Exception {

    final List<ConceptRef> list = new ArrayList<>();
    final Query expression = getExpressionQuery("<" + concept.getCode());

    final SearchParameters params = new SearchParameters(expression, 0, 2000, "code", null);

    final int ct = 0;
    while (true) {
      final List<Concept> concepts = searchService
          .findFields(params, IncludeParam.getConceptBaseFields(), Concept.class).getItems();
      if (concepts.isEmpty()) {
        break;
      }
      list.addAll(concepts.stream().map(c -> new ConceptRef(c)).toList());

      logger.info("    count = " + ct);

    }
    return list;
  }

  /**
   * Gets the expression query.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param expression the expression
   * @return the expression query
   * @throws Exception the exception
   */
  public static Query getExpressionQuery(final EntityRepositoryService searchService,
    final Terminology terminology, final String expression) throws Exception {
    return getExpressionQuery(expression);
  }

  /**
   * Gets the ecl query.
   *
   * @param expression the expression
   * @return the ecl query
   * @throws Exception the exception
   */
  public static Query getExpressionQuery(final String expression) throws Exception {

    if ((expression == null) || expression.isEmpty()) {
      return null;
    }

    if (isStyExpression(expression)) {
      final String clause = getStyClause(expression);
      return LuceneQueryBuilder.parse(clause, Concept.class);
    }

    final Query clause = getExpressionClause(expression);
    return clause;
  }

  /**
   * Checks if is sty expression.
   *
   * @param expr the expr
   * @return true, if is sty expression
   */
  public static boolean isStyExpression(final String expr) {
    for (final String part : expr.split("( OR |;)")) {
      // logger.info("PART = " + part);
      if (part.trim().startsWith("\"") && part.trim().endsWith("\"")) {
        continue;
      }
      // NO semantic types have consecutive letters
      // NOTE: should check against actual STY values (cache them in a map, etc)
      if (part.matches(".*[A-Z][A-Z].*") || !part.matches("^\\s*[a-zA-Z][a-z][a-zA-Z\\/ ,\\d;]+")) {
        return false;
      }
      // NOTE: later we can support hierarchical search of STYs
      // expr.matches("^(<|<<|>)\\s*[a-zA-Z][a-z][a-zA-Z\\/ ,\\d;]+");
    }
    return true;
  }

  /**
   * Gets the sty clause.
   *
   * @param expression the expression
   * @return the sty clause
   */
  public static String getStyClause(final String expression) {

    final List<String> tags = new ArrayList<>();
    // split on "OR" or on ";"
    for (final String tag : expression.trim()
        .split(expression.contains(";") ? ";" : "\\s*OR\\s*")) {
      tags.add(tag.trim());
    }

    final List<String> clauses =
        tags.stream()
            .map(s -> ((s.startsWith("\"") && s.endsWith("\"") || s.contains(" "))
                ? ("semanticTypes:\"" + s.replace("\"", "") + "\"") : "semanticTypes:" + s))
            .toList();

    return clauses.size() == 1 ? clauses.get(0) : StringUtility.composeQuery("OR", clauses);
  }

  /**
   * Remove codes that are descendants of other codes in the list.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param codes the list of codes
   * @return the list of non-descendant codes
   * @throws Exception the exception
   */
  public static List<String> removeDescendants(final EntityRepositoryService searchService,
    final Terminology terminology, final List<String> codes) throws Exception {

    if (codes == null || codes.isEmpty()) {
      return new ArrayList<>();
    }

    // 1. Get all concepts to retrieve their ancestors
    // Use a set for fast lookup of input codes
    final Set<String> codeSet = new HashSet<>(codes);
    final List<String> distinctCodes = new ArrayList<>(codeSet);
    final Map<String, Set<String>> codeToAncestors = new HashMap<>();

    // Fetch concepts in batches if necessary, but assuming reasonable size (e.g. < 1000)
    // for this context. If size is large, performance will degrade legitimately.
    if (!distinctCodes.isEmpty()) {
      // Chunking to avoid too-long queries
      int partitionSize = 500;
      for (int i = 0; i < distinctCodes.size(); i += partitionSize) {
        List<String> chunk = distinctCodes.subList(i,
            Math.min(distinctCodes.size(), i + partitionSize));

        String query = StringUtility.composeQuery("AND",
            TerminologyUtility.getTerminologyQuery(terminology.getAbbreviation(),
                terminology.getPublisher(), terminology.getVersion()),
            "code:(" + String.join(" OR ",
                chunk.stream().map(StringUtility::escapeQuery).toList()) + ")");

        // Fetch just code and ancestors
        SearchParameters params = new SearchParameters(query, 0, chunk.size(), null, null);
        ResultList<Concept> results = searchService.find(params, Concept.class);

        for (Concept c : results.getItems()) {
          Set<String> ancestors = c.getAncestors().stream().map(ConceptRef::getCode)
              .collect(Collectors.toSet());
          codeToAncestors.put(c.getCode(), ancestors);
        }
      }
    }

    // Filter
    // Keep a code if none of its ancestors are in the 'codes' list.
    List<String> result = new ArrayList<>();
    for (String code : codes) {
      Set<String> ancestors = codeToAncestors.get(code);
      // If concept not found, keep it (cannot determine if descendant)
      if (ancestors == null) {
        result.add(code);
        continue;
      }

      boolean isDescendant = false;
      for (String ancestor : ancestors) {
        if (codeSet.contains(ancestor)) {
          isDescendant = true;
          break;
        }
      }

      if (!isDescendant) {
        result.add(code);
      }
    }

    return result;
  }

  /**
   * Gets the expression query.
   *
   * @param expr the expr
   * @return the expression query
   * @throws Exception the exception
   */
  private static Query getExpressionClause(final String expr) throws Exception {
    if (expr == null || expr.isEmpty()) {
      return null;
    }

    Query luceneQuery;
    try {
      luceneQuery = converter.parse(expr);

    } catch (final RecognitionException e) {
      logger.error("  expr = " + expr, e);
      throw new LocalException("Expression cannot be parsed, must reference an id", e);
    } catch (final NullPointerException e) {
      throw new LocalException("Expression cannot be parsed", e);
    } catch (final Exception e) {
      throw new LocalException(e.getMessage(), e);
    }
    return luceneQuery;
  }

  /**
   * Count tree positions.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param publisher the publisher
   * @param version the version
   * @return the long
   * @throws Exception the exception
   */
  public static long countTreePositions(final EntityRepositoryService searchService,
    final String terminology, final String publisher, final String version) throws Exception {

    final SearchParameters params = new SearchParameters(2, 0);
    params.setQuery(StringUtility.composeQuery("AND",
        StringUtility.escapeKeywordField("terminology", terminology),
        StringUtility.escapeKeywordField("publisher", publisher),
        StringUtility.escapeKeywordField("version", version)));

    final ResultList<ConceptTreePosition> result =
        searchService.find(params, ConceptTreePosition.class);
    return result.getTotal();
  }

  /**
   * To diagram model.
   *
   * @param concept the concept
   * @param metadata the metadata
   * @return the string
   */
  public static String toDiagramModel(final Concept concept, final List<Metadata> metadata) {

    // concept
    final ObjectMapper objectMapper = ThreadLocalMapper.get();
    final JsonNode rootNode = objectMapper.createObjectNode();
    final ObjectNode conceptNode = objectMapper.createObjectNode();
    conceptNode.put("conceptId", concept.getCode());
    final ObjectNode fsnNode = objectMapper.createObjectNode();
    fsnNode.put("term", concept.getName());
    conceptNode.set("fsn", fsnNode);
    conceptNode.put("definitionStatus",
        (concept.getDefined() != null && concept.getDefined()) ? "FULLY_DEFINIED" : "PRIMITIVE");

    // descriptions
    conceptNode.set("descriptions", createDescriptionsNode(concept));

    // relationships
    conceptNode.set("relationships", createRelationshipsNode(concept, metadata));

    ((ObjectNode) rootNode).set("concept", conceptNode);
    return rootNode.toString();

  }

  /**
   * Creates the description node.
   *
   * @param concept the concept
   * @return the array node
   */
  private static ArrayNode createDescriptionsNode(final Concept concept) {

    final ObjectMapper objectMapper = ThreadLocalMapper.get();
    final ArrayNode descArray = objectMapper.createArrayNode();
    for (final Term term : concept.getTerms()) {
      if (term.getActive()) {
        final ObjectNode descNode = objectMapper.createObjectNode();
        descNode.put("term", term.getName());
        descNode.put("typeId", term.getType());
        descArray.add(descNode);
      }
    }
    return descArray;
  }

  /**
   * Creates the relationship node.
   *
   * @param concept the concept
   * @param metadata the metadata
   * @return the array node
   */
  private static ArrayNode createRelationshipsNode(final Concept concept,
    final List<Metadata> metadata) {

    final ObjectMapper objectMapper = ThreadLocalMapper.get();
    final ArrayNode relArray = objectMapper.createArrayNode();
    for (final ConceptRelationship rel : concept.getRelationships().stream().sorted((a, b) -> {
      final String ha = "" + a.getHierarchical() + (a.getAdditionalType().equals("isa"));
      final String hb = "" + b.getHierarchical() + (b.getAdditionalType().equals("isa"));
      if (ha.equals(hb)) {
        final String ca = (a.getToValue() == null ? a.getTo().getCode() : a.getToValue());
        final String cb = (b.getToValue() == null ? b.getTo().getCode() : b.getToValue());
        return ca.compareTo(cb);
      } else {
        return hb.compareTo(ha);
      }
    }).toList()) {

      // Use same algorithm as ECL to determine for non-SNOMED relationships
      // whether
      // to use
      final boolean skipRel = !concept.getTerminology().startsWith("SNOMED")
          && !(rel.getHierarchical() != null && rel.getHierarchical())
          && TreePositionUtility.excludeRelationshipFromGraph(rel.getAdditionalType());

      if (!skipRel && rel.getActive()) {
        final String type = ((rel.getHierarchical() != null && rel.getHierarchical())
            || rel.getAdditionalType().equals("isa")) ? "116680003" : rel.getAdditionalType();
        final ObjectNode relNode = objectMapper.createObjectNode();
        relNode.put("active", true);
        relNode.put("typeId", type);
        // Don't group if not snomed
        if (rel.getGroup() != null && !rel.getGroup().isEmpty()) {
          relNode.put("groupId", Integer.parseInt(rel.getGroup()));
        } else {
          relNode.put("groupId", 0);
        }

        // Type Node
        String typeFsn = type;
        final ObjectNode fsnTypeNode = objectMapper.createObjectNode();
        for (final Metadata m : metadata) {
          if (m.getCode().equals(type)) {
            typeFsn = m.getName();
            continue;
          }
        }
        fsnTypeNode.put("term", typeFsn);
        final ObjectNode typeNode = objectMapper.createObjectNode();
        // 116680003 is a "magic value" for parents
        typeNode.put("conceptId", type);
        typeNode.set("fsn", fsnTypeNode);
        relNode.set("type", typeNode);

        // Target Node
        final ObjectNode fsnNode = objectMapper.createObjectNode();
        final ObjectNode targetNode = objectMapper.createObjectNode();
        if (rel.getTo() != null) {
          targetNode.put("conceptId", rel.getTo().getCode());
          if (rel.getTo().getDefined() != null) {
            targetNode.put("definitionStatus",
                rel.getTo().getDefined() ? "FULLY_DEFINED" : "PRIMITIVE");
          } else {
            targetNode.put("definitionStatus", "PRIMITIVE");
          }
          // targetNode.put("definitionStatus",
          // rel.getTo().getDefined() ? "FULLY_DEFINED" : "PRIMITIVE");
          fsnNode.put("term", rel.getTo().getName());
          targetNode.set("fsn", fsnNode);
        } else {
          targetNode.put("conceptId", rel.getToValue());
          fsnNode.put("term", "");
          targetNode.set("fsn", fsnNode);
        }

        relNode.set("target", targetNode);

        relArray.add(relNode);
      }
    }
    return relArray;
  }

  /**
   * Fix expression query.
   *
   * @param query the query
   * @return the string
   * @throws Exception the exception
   */
  public static String fixExpressionQuery(final String query) throws Exception {
    String luceneQuery = query;
    // logger.info("QUERY = " + query);

    // Handle embedded paired clauses with AND, OR or AND NOT
    // e.g. ( (260769002 OR 312412007) AND NOT (373545003 OR 373244000) )
    while (true) {
      boolean found = false;
      final Pattern p =
          Pattern.compile("\\(\\s+\\(([^\\)]+)\\)\\s+(AND|OR|AND NOT)\\s*\\(([^\\)]+)\\)\\s*\\)");
      final Matcher m = p.matcher(luceneQuery);
      while (m.find()) {
        // logger.info("MATCH1 = " + m.group(0));
        final String first = m.group(1);
        if (first.contains(" AND ") || first.contains(" NOT ") || first.contains("ecl:")) {
          continue;
        }
        final String second = m.group(3);
        if (second.contains(" AND ") || second.contains(" NOT ") || second.contains("ecl:")) {
          continue;
        }
        found = true;
        final String conj = m.group(2);

        final StringBuilder repl = new StringBuilder();
        repl.append("( ");
        final Set<String> firstSet = new HashSet<>(Set.of(first.split(" OR ")));
        final Set<String> secondSet = Set.of(second.split(" OR "));
        if (conj.equals("AND")) {
          // Intersection
          firstSet.retainAll(secondSet);
        } else if (conj.equals("OR")) {
          // Union
          firstSet.addAll(secondSet);
        } else if (conj.equals("AND NOT")) {
          // Difference
          firstSet.removeAll(secondSet);
        }
        final Set<String> merge = firstSet;
        if (merge.isEmpty()) {
          repl.append("null");
        } else {
          repl.append(String.join(" OR ", merge.stream().sorted().toList()));
        }
        repl.append(" )");
        luceneQuery = luceneQuery.substring(0, m.start()) + repl + luceneQuery.substring(m.end());
        // logger.info(" FIX = " + luceneQuery);

        break;
      }
      if (!found) {
        break;
      }
    }

    // Handle "null=*"
    // Handle "null= ( (407481006 OR 407478001) AND (446397006 OR 447573005) )"
    while (true) {
      boolean found = false;
      final Pattern p = Pattern.compile("null=\\s*\\*");
      final Matcher m = p.matcher(luceneQuery);
      while (m.find()) {
        luceneQuery =
            luceneQuery.substring(0, m.start()) + "ecl:null=null" + luceneQuery.substring(m.end());
        // luceneQuery = luceneQuery.replaceFirst(Pattern.quote(m.group(0)),
        // "ecl:null=null");
        found = true;
        break;
      }
      if (!found) {
        break;
      }
    }

    // Identify "left hand side" and "right hand side" of an equals
    // Handle "ecl:246075003=(418165002 OR 373545003 )" =>
    // "(ecl:246075003=418165002
    // OR
    // ecl:246075003=373545003)"
    // Handle "(288556008 OR 726633004)=725894000" => "(ecl:288556008=725894000
    // OR
    // ecl:726633004=725894000)"
    // Handle "(288556008 OR 726633004)= ( (407481006 OR 407478001) OR
    // ecl:70296001
    // )"
    // Handle "(288556008 OR 726633004)= ( (407481006 OR 407478001) OR null )"
    // Handle "(288556008 OR 726633004)= ( (407481006 OR 407478001 ) OR
    // (417793006
    // OR 417771001)
    // )"
    // Handle "(288556008 OR 726633004)= ( (407481006 OR 407478001) AND NOT
    // ecl:407477006)"
    // Handle "null= ( 407481006 OR 407478001 )"
    final String leftHandSide = "(ecl:[A-Z0-9][^=\\(]+|\\([^\\)]+\\)|null)";
    // Patterns like (...) or ( ... ( ... ) ... ( ...) ... ) or "726633004" (no
    // spaces or
    // equals)
    final String rightHandSide =
        "(\\([^(]+\\)|\\(([^(]*\\([^\\(]+\\)[^(]*)+[^(]*\\)|[^\\s=\\(\\)]+)";

    // require a space before the pattern because this is for attribute
    // restriction
    // it will
    // always
    // have one
    while (true) {
      boolean found = false;
      final Pattern p = Pattern.compile(" " + leftHandSide + "\\s*=\\s*" + rightHandSide);
      // logger.info("QUERY = " + luceneQuery);
      final Matcher m = p.matcher(luceneQuery);
      while (m.find()) {
        // Either LHS or RHS must have a parens or there is nothing to
        // distribute
        if (!m.group(0).contains("(")) {
          continue;
        }
        // logger.info("MATCH2 = " + m.group(0) + ", " + m.groupCount());
        // Get left hand side match, strip parents and split on "OR"
        final String left = m.group(1);
        // logger.info(" LEFT = " + left);
        // skip if unbalanced parns in left
        if (StringUtils.countMatches(left, "(") != StringUtils.countMatches(left, ")")) {
          // logger.info(" SKIP = unbalanced parens");
          continue;
        }
        final List<String> lhs = Arrays.asList(left.split("OR")).stream()
            .map(s -> s.replaceAll("[\\(\\)]", "").replaceFirst("ecl:", "").trim())
            .collect(Collectors.toList());
        // left has AND or NOT, fail
        if (left.contains(" AND ") || left.contains(" NOT ")) {
          throw new Exception(
              "Unexpected AND or NOT in left hand side of expression " + left + ", " + query);
        }

        // Get right-hand side and strip down to simple codes
        // logger.info(" RIGHT = " + m.group(2) + ", " + (m.group(2) == null));
        final String right = m.group(2).replaceAll("ecl:", "");
        final StringBuilder rewrite = new StringBuilder();
        int i = 0;

        // Go through the expression on the right hand side
        // and replace each code with lhs=$code
        // Identify codes including word boundaries
        final String code = "\\b((ecl\\:)?[A-Z0-9][^ =\\(\\)]+|null)\\b";
        final Pattern p2 = Pattern.compile(code);
        final Matcher m2 = p2.matcher(right);
        while (m2.find()) {
          // skip boolean operators that "look like codes"
          // skip if next char is =
          if (m2.group(0).matches("(OR|AND|NOT)")
              || (right.length() < m2.end() && right.charAt(m2.end()) == '=')) {
            continue;
          }
          // logger.info(" CODE = " + m2.group(0));
          final StringBuilder repl = new StringBuilder();
          if (lhs.size() > 1 && !right.startsWith("(")) {
            repl.append("(");
          }
          for (final String l : lhs) {
            // LHS only supports or logic, so we can assume OR here
            if (repl.length() > 1) {
              repl.append(" OR ");
            }
            repl.append("ecl:").append(l).append("=").append(m2.group(0));
          }
          if (lhs.size() > 1 && !right.startsWith("(")) {
            repl.append(")");
          }
          // logger.info(" REPL '" + m2.group(0) + "' = " + repl);

          // Append from last index to start of this group, then replacement,
          // reset index
          rewrite.append(right.substring(i, m2.start()));
          rewrite.append(repl);
          i = m2.end();
          // right = right.replaceFirst("\\b" + Pattern.quote(m2.group(0)) +
          // "\\b",
          // repl.toString());
          found = true;
        }

        rewrite.append(right.substring(i, right.length()));

        if (found) {
          // logger.info(" GROUP = " + m.start() + ", " + m.end() + ", " +
          // m.group(0));
          // logger.info(" PRE = " + luceneQuery.substring(0, m.start()));
          // logger.info(" REWRITE = " + rewrite);
          // logger.info(" POST = " + luceneQuery.substring(m.end()));
          luceneQuery =
              luceneQuery.substring(0, m.start()) + " " + rewrite + luceneQuery.substring(m.end());
          // luceneQuery =
          // luceneQuery.substring(0, m.start()) + " " + rewrite +
          // luceneQuery.substring(m.end());
          // luceneQuery = luceneQuery.replaceFirst(Pattern.quote(m.group(0)), "
          // " +
          // right);
          // logger.info(" FIX2 = " + luceneQuery);
          break;
        }

      }
      if (!found) {
        break;
      }
    }
    return luceneQuery;
  }

  /**
   * Find closest by release date.
   *
   * @param searchService the search service
   * @param abbreviation the abbreviation
   * @param publisher the publisher
   * @param date the date
   * @return the terminology
   * @throws Exception the exception
   */
  public static Terminology findClosestByReleaseDate(final EntityRepositoryService searchService,
    final String abbreviation, final String publisher, final Date date) throws Exception {
    final ResultList<Terminology> list = searchService.find(
        new SearchParameters(StringUtility.composeQuery("AND",
            StringUtility.escapeKeywordField("abbreviation", abbreviation),
            StringUtility.escapeKeywordField("publisher", publisher)), 100_000, 0),
        Terminology.class);
    Date maxDate = null;
    Terminology closest = null;
    for (final Terminology terminology : list.getItems()) {
      // Parse the full date string with timezone information
      final String releaseDate = terminology.getReleaseDate();
      final Date date2;
      if (releaseDate != null && releaseDate.contains("T")) {
        // Full ISO 8601 date string with timezone
        date2 = Date.from(java.time.Instant.parse(releaseDate));
      } else {
        // Fallback to date-only format
        date2 = DateUtility.DATE_YYYY_MM_DD_DASH.parse(releaseDate);
      }
      // If this is before AND no max or greater than max
      if (date2.compareTo(date) < 0 && (maxDate == null || date2.compareTo(maxDate) > 0)) {
        maxDate = date2;
        closest = terminology;
      }
    }
    return closest;
  }

  /**
   * Gets the latest version for a given terminology and publisher.
   *
   * @param searchService the search service
   * @param terminology the terminology abbreviation
   * @param publisher the publisher
   * @return the latest terminology version, or null if none found
   * @throws Exception the exception
   */
  public static String getLatestVersion(final EntityRepositoryService searchService,
    final String terminology, final String publisher) throws Exception {

    final Terminology latestTerminology =
        getLatestTerminologyVersion(searchService, terminology, publisher);

    if (latestTerminology == null) {
      return null;
    }

    return latestTerminology.getVersion();
  }

  /**
   * Gets the latest version for a given terminology and publisher.
   *
   * @param searchService the search service
   * @param terminology the terminology abbreviation
   * @param publisher the publisher
   * @return the latest terminology version, or null if none found
   * @throws Exception the exception
   */
  public static Terminology getLatestTerminologyVersion(final EntityRepositoryService searchService,
    final String terminology, final String publisher) throws Exception {

    final String baseQuery = StringUtility.composeQuery("AND",
        StringUtility.escapeKeywordField("abbreviation", terminology),
        StringUtility.escapeKeywordField("publisher", publisher));
    final ResultList<Terminology> marked = searchService.find(
        new SearchParameters(StringUtility.composeQuery("AND", baseQuery, "latest:true"), 1, 0),
        Terminology.class);
    if (!marked.getItems().isEmpty()) {
      return marked.getItems().get(0);
    }

    final ResultList<Terminology> list =
        searchService.find(new SearchParameters(baseQuery, 100000, 0), Terminology.class);

    if (list.getItems().isEmpty()) {
      return null;
    }

    if (list.getItems().size() == 1) {
      return list.getItems().get(0);
    }
    return list.getItems().stream()
        .max((a, b) -> compareVersionStrings(a.getVersion(), b.getVersion()))
        .orElse(list.getItems().get(0));
  }

  /**
   * Compares version strings (e.g. 2.78 vs 2.81). Returns negative if a &lt; b, positive if a &gt; b,
   * 0 if equal. Handles null and non-numeric segments.
   *
   * @param a the a
   * @param b the b
   * @return the int
   */
  public static int compareVersionStrings(final String a, final String b) {
    if (a == null && b == null) {
      return 0;
    }
    if (a == null) {
      return -1;
    }
    if (b == null) {
      return 1;
    }
    final String[] aParts = a.split("\\.");
    final String[] bParts = b.split("\\.");
    for (int i = 0; i < Math.max(aParts.length, bParts.length); i++) {
      final int aVal = i < aParts.length ? parseVersionSegment(aParts[i]) : 0;
      final int bVal = i < bParts.length ? parseVersionSegment(bParts[i]) : 0;
      if (aVal != bVal) {
        return Integer.compare(aVal, bVal);
      }
    }
    return 0;
  }

  /**
   * Parses the version segment.
   *
   * @param s the s
   * @return the int
   */
  private static int parseVersionSegment(final String s) {
    if (s == null || s.isEmpty()) {
      return 0;
    }
    try {
      return Integer.parseInt(s.replaceAll("[^0-9].*", ""));
    } catch (final NumberFormatException e) {
      return 0;
    }
  }

  /**
   * Given a list of {@link Terminology} instances (typically multiple versions of the same
   * terminology/publisher), returns the one with the most recent {@code releaseDate}. If no
   * parseable release dates are found, the first entry in the list is returned.
   *
   * @param candidates the candidate terminologies
   * @return the latest terminology or {@code null} if the list is null/empty
   */
  public static Terminology getLatestTerminology(final List<Terminology> candidates) {
    if (candidates == null || candidates.isEmpty()) {
      return null;
    }
    if (candidates.size() == 1) {
      return candidates.get(0);
    }
    final Terminology markedLatest =
        candidates.stream().filter(t -> Boolean.TRUE.equals(t.getLatest())).findFirst().orElse(null);
    if (markedLatest != null) {
      return markedLatest;
    }
    return candidates.stream()
        .max((a, b) -> compareVersionStrings(a.getVersion(), b.getVersion()))
        .orElse(candidates.get(0));
  }

  /**
   * Finds a terminology by FHIR system URI, preferring a match on {@code version} or
   * {@code attributes.fhirVersion}.
   *
   * @param service the service
   * @param uri the CodeSystem / system URI
   * @param versionHint the version or attributes.fhirVersion to match (may be null)
   * @return the matching terminology, or null if none found
   * @throws Exception the exception
   */
  public static Terminology findByUriAndVersion(final EntityRepositoryService service,
    final String uri, final String versionHint) throws Exception {
    return findByUriAndVersion(service, uri, versionHint, null);
  }

  /**
   * Finds a terminology by FHIR system URI, preferring a match on {@code version} or
   * {@code attributes.fhirVersion}. When multiple terminologies share the same URI (e.g. SNOMEDCT
   * and SNOMEDCT_US), a version hint disambiguates via the full FHIR version string stored in
   * {@code attributes.fhirVersion}. If the version hint is missing or unmatched, prefers a
   * candidate whose abbreviation matches {@code abbreviationHint} (e.g. ConceptMap title).
   * Otherwise returns the candidate with the most recent {@code releaseDate}.
   *
   * @param service the service
   * @param uri the CodeSystem / system URI
   * @param versionHint the version or attributes.fhirVersion to match (may be null)
   * @param abbreviationHint preferred abbreviation when version cannot disambiguate (may be null)
   * @return the matching terminology, or null if none found
   * @throws Exception the exception
   */
  public static Terminology findByUriAndVersion(final EntityRepositoryService service,
    final String uri, final String versionHint, final String abbreviationHint) throws Exception {
    if (StringUtility.isEmpty(uri)) {
      return null;
    }
    final SearchParameters params =
        new SearchParameters("uri:" + StringUtility.escapeQuery(uri), null, 100, null, null);
    final ResultList<Terminology> results = service.find(params, Terminology.class);
    if (results == null || results.getItems() == null || results.getItems().isEmpty()) {
      logger.info("findByUriAndVersion: no Terminology for uri={} versionHint={}", uri,
          versionHint);
      return null;
    }
    final List<Terminology> items = results.getItems();
    logger.info(
        "findByUriAndVersion: uri={} versionHint={} abbreviationHint={} candidates={}", uri,
        versionHint, abbreviationHint, items.size());
    for (final Terminology candidate : items) {
      final Map<String, String> attributes = candidate.getAttributes();
      final String fhirVersion = attributes != null ? attributes.get("fhirVersion") : null;
      logger.info(
          "findByUriAndVersion: candidate abbreviation={} version={} fhirVersion={} releaseDate={}",
          candidate.getAbbreviation(), candidate.getVersion(), fhirVersion,
          candidate.getReleaseDate());
    }
    if (!StringUtility.isEmpty(versionHint)) {
      for (final Terminology candidate : items) {
        if (versionHint.equals(candidate.getVersion())) {
          logger.info("findByUriAndVersion: matched version field -> {}",
              candidate.getAbbreviation());
          return candidate;
        }
        final Map<String, String> attributes = candidate.getAttributes();
        if (attributes != null && versionHint.equals(attributes.get("fhirVersion"))) {
          logger.info("findByUriAndVersion: matched attributes.fhirVersion -> {}",
              candidate.getAbbreviation());
          return candidate;
        }
      }
      logger.info("findByUriAndVersion: no version/fhirVersion match for hint={}", versionHint);
    } else {
      logger.info("findByUriAndVersion: versionHint empty");
    }
    if (!StringUtility.isEmpty(abbreviationHint)) {
      for (final Terminology candidate : items) {
        if (abbreviationHint.equals(candidate.getAbbreviation())) {
          logger.info("findByUriAndVersion: matched abbreviationHint -> {}",
              candidate.getAbbreviation());
          return candidate;
        }
      }
      logger.info("findByUriAndVersion: no abbreviation match for hint={}", abbreviationHint);
    }
    final Terminology latest = getLatestTerminologyByReleaseDate(items);
    logger.info("findByUriAndVersion: releaseDate fallback -> {}",
        latest != null ? latest.getAbbreviation() : null);
    return latest;
  }

  /**
   * Returns the candidate with the most recent parseable {@code releaseDate}. Falls back to
   * {@link #getLatestTerminology(List)} when no dates can be parsed.
   *
   * @param candidates the candidates
   * @return the latest by release date, or null if empty
   */
  public static Terminology getLatestTerminologyByReleaseDate(final List<Terminology> candidates) {
    if (candidates == null || candidates.isEmpty()) {
      return null;
    }
    if (candidates.size() == 1) {
      return candidates.get(0);
    }
    Terminology best = null;
    Date bestDate = null;
    for (final Terminology candidate : candidates) {
      final Date date = parseReleaseDate(candidate.getReleaseDate());
      if (date == null) {
        continue;
      }
      if (bestDate == null || date.compareTo(bestDate) > 0) {
        bestDate = date;
        best = candidate;
      }
    }
    if (best != null) {
      return best;
    }
    return getLatestTerminology(candidates);
  }

  /**
   * Parses a terminology releaseDate string (ISO-8601 with timezone or yyyy-MM-dd).
   *
   * @param releaseDate the release date
   * @return the date, or null if missing/unparseable
   */
  private static Date parseReleaseDate(final String releaseDate) {
    if (StringUtility.isEmpty(releaseDate)) {
      return null;
    }
    try {
      if (releaseDate.contains("T")) {
        return Date.from(java.time.Instant.parse(releaseDate));
      }
      final String day = releaseDate.substring(0, Math.min(10, releaseDate.length()));
      return DateUtility.DATE_YYYY_MM_DD_DASH.parse(day);
    } catch (final Exception e) {
      return null;
    }
  }

  /**
   * Removes the terminology and related concepts, relationships, etc.
   *
   * @param searchService the search service
   * @param terminology the terminology
   * @param allowedVersions the allowed versions
   * @throws Exception the exception
   */
  public static void removeOtherTerminologyVersions(final EntityRepositoryService searchService,
    final Terminology terminology, final Set<String> allowedVersions) throws Exception {
    if (terminology == null) {
      return;
    }
    final String q = StringUtility.composeQuery("AND",
        "abbreviation:\"" + StringUtility.escapeQuery(terminology.getAbbreviation()) + "\"",
        "publisher:\"" + terminology.getPublisher() + "\"");
    final SearchParameters params = new SearchParameters(q, null, null, null, null);
    final ResultList<Terminology> list = searchService.find(params, Terminology.class);
    for (final Terminology candidate : list.getItems()) {
      if (candidate.getId().equals(terminology.getId())) {
        continue;
      }
      if (allowedVersions != null && allowedVersions.contains(candidate.getVersion())) {
        continue;
      }
      candidate.getAttributes().put("loaded", "false");
      searchService.update(Terminology.class, candidate.getId(), candidate);
      removeTerminology(searchService, candidate.getId());
    }
  }

  /**
   * Removes the other mapset versions.
   *
   * @param searchService the search service
   * @param mapset the mapset
   * @param allowedVersions the allowed versions
   * @throws Exception the exception
   */
  public static void removeOtherMapsetVersions(final EntityRepositoryService searchService,
    final Mapset mapset, final Set<String> allowedVersions) throws Exception {
    if (mapset == null) {
      return;
    }
    final SearchParameters params = new SearchParameters(
        getTerminologyQuery(mapset.getAbbreviation(), mapset.getPublisher(), "*"), null, null, null,
        null);
    final ResultList<Mapset> list = searchService.find(params, Mapset.class);
    for (final Mapset candidate : list.getItems()) {
      if (candidate.getId().equals(mapset.getId())) {
        continue;
      }
      if (allowedVersions != null && allowedVersions.contains(candidate.getVersion())) {
        continue;
      }
      candidate.getAttributes().put("loaded", "false");
      searchService.update(Mapset.class, candidate.getId(), candidate);
      removeMapset(searchService, candidate.getId());
    }
  }

  /**
   * Removes the other subset versions.
   *
   * @param searchService the search service
   * @param subset the subset
   * @param allowedVersions the allowed versions
   * @throws Exception the exception
   */
  public static void removeOtherSubsetVersions(final EntityRepositoryService searchService,
    final Subset subset, final Set<String> allowedVersions) throws Exception {
    if (subset == null) {
      return;
    }
    final SearchParameters params = new SearchParameters(
        getTerminologyQuery(subset.getAbbreviation(), subset.getPublisher(), "*"), null, null, null,
        null);
    final ResultList<Subset> list = searchService.find(params, Subset.class);
    for (final Subset candidate : list.getItems()) {
      if (candidate.getId().equals(subset.getId())) {
        continue;
      }
      if (allowedVersions != null && allowedVersions.contains(candidate.getVersion())) {
        continue;
      }
      candidate.getAttributes().put("loaded", "false");
      searchService.update(Subset.class, candidate.getId(), candidate);
      removeSubset(searchService, candidate.getId());
    }
  }

  /**
   * Removes the terminology and related concepts, relationships, etc.
   *
   * @param searchService the search service
   * @param terminologyId the terminology id
   * @throws Exception the exception
   */
  public static void removeTerminology(final EntityRepositoryService searchService,
    final String terminologyId) throws Exception {

    logger.info("Removing terminology: {}", terminologyId);

    final Terminology terminology = searchService.get(terminologyId, Terminology.class);
    if (terminology == null) {
      throw new Exception("Unable to find terminology with id = " + terminologyId);
    }

    // Set loaded=false before removal so any subsequent logic can still find
    // the
    // entity
    terminology.getAttributes().put("loaded", "false");
    searchService.update(Terminology.class, terminology.getId(), terminology);

    final String query = getTerminologyQuery(terminology.getAbbreviation(),
        terminology.getPublisher(), terminology.getVersion());

    final List<Class<? extends HasId>> classesToDelete = List.of(Concept.class, Term.class,
        ConceptRelationship.class, ConceptTreePosition.class, Metadata.class);
    for (final Class<? extends HasId> clazz : classesToDelete) {
      removeEntity(searchService, query, clazz);
      LuceneDataAccess.clearReaderForClass(clazz);
    }
    // Finally remove the terminology itself
    searchService.remove(terminologyId, Terminology.class);
    LuceneDataAccess.clearReaderForClass(Terminology.class);
  }

  /**
   * Removes the Mapset and related mappings.
   *
   * @param searchService the search service
   * @param mapsetId the mapset id
   * @throws Exception the exception
   */
  public static void removeMapset(final EntityRepositoryService searchService,
    final String mapsetId) throws Exception {

    logger.info("Removing mapset: {}", mapsetId);

    final Mapset mapset = searchService.get(mapsetId, Mapset.class);
    if (mapset == null) {
      throw new Exception("Unable to find mapset with id = " + mapsetId);
    }

    // setting loaded to false before removal
    mapset.getAttributes().put("loaded", "false");
    searchService.update(Mapset.class, mapset.getId(), mapset);

    // Build a valid query against Mapping documents using the embedded mapset
    // fields
    final String query = StringUtility.composeQuery("AND",
        "mapset.abbreviation:" + StringUtility.escapeQuery(mapset.getAbbreviation()),
        "mapset.publisher:" + StringUtility.escapeQuery(mapset.getPublisher()),
        "mapset.version:" + StringUtility.escapeQuery(mapset.getVersion()));
    final List<Class<? extends HasId>> classesToDelete = List.of(Mapping.class);
    for (final Class<? extends HasId> clazz : classesToDelete) {
      removeEntity(searchService, query, clazz);
    }
    // delete the mapset
    searchService.remove(mapsetId, Mapset.class);
  }

  /**
   * Removes the subset and related subset members.
   *
   * @param searchService the search service
   * @param subsetId the subset id
   * @throws Exception the exception
   */
  public static void removeSubset(final EntityRepositoryService searchService,
    final String subsetId) throws Exception {

    logger.info("Removing subset: {}", subsetId);

    final Subset subset = searchService.get(subsetId, Subset.class);
    if (subset == null) {
      throw new Exception("Unable to find subset with id = " + subsetId);
    }

    subset.getAttributes().put("loaded", "false");
    searchService.update(Subset.class, subset.getId(), subset);

    final String query =
        getTerminologyQuery(subset.getAbbreviation(), subset.getPublisher(), subset.getVersion());
    final List<Class<? extends HasId>> classesToDelete = List.of(SubsetMember.class);
    for (final Class<? extends HasId> clazz : classesToDelete) {
      removeEntity(searchService, query, clazz);
    }
    searchService.remove(subsetId, Subset.class);
  }

  /**
   * Removes the class entries.
   *
   * @param searchService the search service
   * @param query the query
   * @param clazz the clazz
   * @throws Exception the exception
   */
  private static void removeEntity(final EntityRepositoryService searchService, final String query,
    final Class<? extends HasId> clazz) throws Exception {

    if (logger.isDebugEnabled()) {
      logger.debug("Removing items from class: {}; query: {}", clazz, query);
    }

    // find the class
    final int batchSize = 5000;
    final SearchParameters params = new SearchParameters(query, 0, batchSize, null, null);

    // Always re-query at offset 0: each removeBulk call shrinks the matching set by
    // batchSize, so the "next" batch is already at offset 0, not offset+batchSize.
    // Advancing the offset here would skip over it, leaving it undeleted.
    while (true) {
      final ResultList<String> ids = searchService.findIds(params, clazz);
      if (ids.getItems().isEmpty()) {
       break;
      }
      searchService.removeBulk(ids.getItems(), clazz);
    }
  }

}
