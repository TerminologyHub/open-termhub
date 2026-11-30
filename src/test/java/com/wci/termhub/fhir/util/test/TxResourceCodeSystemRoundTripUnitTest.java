package com.wci.termhub.fhir.util.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import com.wci.termhub.algo.DefaultProgressListener;
import com.wci.termhub.model.Concept;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.test.AbstractServerTest;
import com.wci.termhub.util.CodeSystemLoaderUtil;
import com.wci.termhub.util.TerminologyUtility;

import ca.uhn.fhir.context.FhirContext;

@ExtendWith(SpringExtension.class)
@SpringBootTest(webEnvironment = WebEnvironment.NONE)
@ActiveProfiles("test")
@TestPropertySource(locations = "classpath:application-test.properties", properties = {
    "lucene.index.directory=build/index/lucene-tx-resource-cs-roundtrip",
    "server.mode=default"
})
public class TxResourceCodeSystemRoundTripUnitTest extends AbstractServerTest {

  /** The search service. */
  @Autowired
  private EntityRepositoryService searchService;

  /** Lucene index directory. */
  @Value("${lucene.index.directory}")
  private String indexDirectory;

  @BeforeEach
  public void resetIndex() throws Exception {
    clearAndCreateIndexDirectories(searchService, indexDirectory);
  }

  @Test
  public void parametersNestedCodeSystemKeepsStatusThroughLoad() throws Exception {
    final byte[] original = Files.readAllBytes(
        new ClassPathResource("data/ecosystem/codesystem-simple.json").getFile().toPath());
    final String originalJson = new String(original, StandardCharsets.UTF_8);
    final CodeSystem originalCs = FhirContext.forR4Cached().newJsonParser()
        .parseResource(CodeSystem.class, originalJson);

    final Parameters parameters = new Parameters();
    parameters.addParameter().setName("tx-resource").setResource(originalCs);
    final String parametersJson = FhirContext.forR4Cached().newJsonParser()
        .encodeResourceToString(parameters);

    final Parameters parsed = FhirContext.forR4Cached().newJsonParser()
        .parseResource(Parameters.class, parametersJson);
    Resource resource = null;
    for (final Parameters.ParametersParameterComponent parameter : parsed.getParameter()) {
      if ("tx-resource".equals(parameter.getName()) && parameter.hasResource()) {
        resource = parameter.getResource();
      }
    }
    assertNotNull(resource);
    final String encoded = FhirContext.forR4Cached().newJsonParser()
        .encodeResourceToString(resource);
    assertTrue(encoded.contains("retired"), encoded);

    final java.io.File file = java.io.File.createTempFile("tx-resource-test", ".json");
    Files.write(file.toPath(), encoded.getBytes(StandardCharsets.UTF_8));
    try {
      CodeSystemLoaderUtil.loadCodeSystem(searchService, file, false, CodeSystem.class,
          new DefaultProgressListener());
    } finally {
      Files.deleteIfExists(file.toPath());
    }

    final Concept concept = TerminologyUtility.getConcept(searchService, "Simple Test Code System",
        "FHIR Project", "0.1.0", "code2");
    assertNotNull(concept);
    assertEquals("retired", concept.getAttributes().get("status"));
  }
}
