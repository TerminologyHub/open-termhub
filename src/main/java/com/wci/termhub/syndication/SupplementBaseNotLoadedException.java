/*
 * Copyright 2026 West Coast Informatics - All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains the property of West Coast Informatics
 * The intellectual and technical concepts contained herein are proprietary to
 * West Coast Informatics and may be covered by U.S. and Foreign Patents, patents in process,
 * and are protected by trade secret or copyright law.  Dissemination of this information
 * or reproduction of this material is strictly forbidden.
 */
package com.wci.termhub.syndication;

/**
 * Signals that a CodeSystem supplement was encountered before the code system it supplements.
 */
public class SupplementBaseNotLoadedException extends Exception {

  /**
   * Instantiates a new supplement base not loaded exception.
   *
   * @param message the message
   */
  public SupplementBaseNotLoadedException(final String message) {
    super(message);
  }
}
