/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One FHIR CodeSystem concept {@code property} with {@code valueCoding} (code + optional
 * display). LOINC (and others) may repeat the same property {@code code}; this type preserves order
 * and duplicates without encoding them into {@link Concept#getAttributes()} keys.
 */
@JsonInclude(Include.NON_EMPTY)
@Schema(description = "FHIR valueCoding for a CodeSystem concept property")
public class ConceptPropertyValueCoding {

  /** FHIR property code (JSON {@code code}). */
  @Field(type = FieldType.Keyword)
  private String propertyCode;

  /** valueCoding.system, when present. */
  @Field(type = FieldType.Keyword)
  private String valueSystem;

  /** valueCoding.version, when present. */
  @Field(type = FieldType.Keyword)
  private String valueVersion;

  /** valueCoding.code. */
  @Field(type = FieldType.Keyword)
  private String valueCode;

  /** valueCoding.display, when present. */
  @Field(type = FieldType.Text)
  private String valueDisplay;

  /**
   * LOINC AnswerListLinkType extension (EXAMPLE, NORMATIVE, …) when present on the source property.
   */
  @Field(type = FieldType.Keyword)
  private String answerListLinkType;

  /**
   * LOINC ApplicableContext extension (e.g. panel code) when present on the source property.
   */
  @Field(type = FieldType.Keyword)
  private String applicableContext;

  /**
   * Instantiates an empty {@link ConceptPropertyValueCoding}.
   */
  public ConceptPropertyValueCoding() {
    // n/a
  }

  /**
   * Instantiates a new concept property value coding.
   *
   * @param propertyCode FHIR property code
   * @param valueCode valueCoding code
   * @param valueDisplay valueCoding display or null
   */
  public ConceptPropertyValueCoding(final String propertyCode, final String valueCode,
    final String valueDisplay) {
    this.propertyCode = propertyCode;
    this.valueCode = valueCode;
    this.valueDisplay = valueDisplay;
  }

  /**
   * Gets the property code.
   *
   * @return the property code
   */
  public String getPropertyCode() {
    return propertyCode;
  }

  /**
   * Sets the property code.
   *
   * @param propertyCode the new property code
   */
  public void setPropertyCode(final String propertyCode) {
    this.propertyCode = propertyCode;
  }

  /**
   * Gets the value system.
   *
   * @return the value system
   */
  public String getValueSystem() {
    return valueSystem;
  }

  /**
   * Sets the value system.
   *
   * @param valueSystem the new value system
   */
  public void setValueSystem(final String valueSystem) {
    this.valueSystem = valueSystem;
  }

  /**
   * Gets the value version.
   *
   * @return the value version
   */
  public String getValueVersion() {
    return valueVersion;
  }

  /**
   * Sets the value version.
   *
   * @param valueVersion the new value version
   */
  public void setValueVersion(final String valueVersion) {
    this.valueVersion = valueVersion;
  }

  /**
   * Gets the value code.
   *
   * @return the value code
   */
  public String getValueCode() {
    return valueCode;
  }

  /**
   * Sets the value code.
   *
   * @param valueCode the new value code
   */
  public void setValueCode(final String valueCode) {
    this.valueCode = valueCode;
  }

  /**
   * Gets the value display.
   *
   * @return the value display
   */
  public String getValueDisplay() {
    return valueDisplay;
  }

  /**
   * Sets the value display.
   *
   * @param valueDisplay the new value display
   */
  public void setValueDisplay(final String valueDisplay) {
    this.valueDisplay = valueDisplay;
  }

  /**
   * Gets the answer list link type.
   *
   * @return the answer list link type
   */
  public String getAnswerListLinkType() {
    return answerListLinkType;
  }

  /**
   * Sets the answer list link type.
   *
   * @param answerListLinkType the new answer list link type
   */
  public void setAnswerListLinkType(final String answerListLinkType) {
    this.answerListLinkType = answerListLinkType;
  }

  /**
   * Gets the applicable context.
   *
   * @return the applicable context
   */
  public String getApplicableContext() {
    return applicableContext;
  }

  /**
   * Sets the applicable context.
   *
   * @param applicableContext the new applicable context
   */
  public void setApplicableContext(final String applicableContext) {
    this.applicableContext = applicableContext;
  }
}
