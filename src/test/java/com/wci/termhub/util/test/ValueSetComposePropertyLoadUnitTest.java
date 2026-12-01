package com.wci.termhub.util.test;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.ValueSet;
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
import com.wci.termhub.model.Subset;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.test.AbstractServerTest;
import com.wci.termhub.util.CodeSystemLoaderUtil;
import com.wci.termhub.util.ValueSetLoaderUtil;

@ExtendWith(SpringExtension.class)
@SpringBootTest(webEnvironment = WebEnvironment.NONE)
@ActiveProfiles("test")
@TestPropertySource(locations = "classpath:application-test.properties", properties = {
    "lucene.index.directory=build/index/lucene-valueset-compose-property-test",
    "server.mode=default"
})
public class ValueSetComposePropertyLoadUnitTest extends AbstractServerTest {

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
  public void storesComposePropertyWildcard() throws Exception {
    CodeSystemLoaderUtil.loadCodeSystem(searchService,
        new ClassPathResource("data/ecosystem/codesystem-simple.json").getFile(), false,
        CodeSystem.class, new DefaultProgressListener());
    final Path vsFile = Files.createTempFile("vs-prop", ".json");
    Files.writeString(vsFile, """
        {
          "resourceType": "ValueSet",
          "url": "http://hl7.org/fhir/test/ValueSet/prop-test",
          "version": "1.0.0",
          "name": "PropTest",
          "title": "Prop Test",
          "status": "active",
          "publisher": "FHIR Project",
          "compose": {
            "include": [{ "system": "http://hl7.org/fhir/test/CodeSystem/simple" }],
            "property": ["*"]
          }
        }
        """);
    final ValueSet vs = ValueSetLoaderUtil.loadValueSet(searchService, vsFile.toFile(),
        ValueSet.class, new DefaultProgressListener());
    final Subset subset = searchService.get(vs.getId(), Subset.class);
    final String compose = subset.getAttributes().get(Subset.Attributes.fhirCompose.name());
    assertTrue(compose != null && (compose.contains("\"property\"")
        || compose.contains("extension-ValueSet.compose.property")), compose);
    assertTrue(compose.contains("*"), compose);
  }

  @Test
  public void storesComposePropertyBackportExtension() throws Exception {
    CodeSystemLoaderUtil.loadCodeSystem(searchService,
        new ClassPathResource("data/ecosystem/codesystem-simple.json").getFile(), false,
        CodeSystem.class, new DefaultProgressListener());
    final Path vsFile = Files.createTempFile("vs-prop-ext", ".json");
    Files.writeString(vsFile, """
        {
          "resourceType": "ValueSet",
          "url": "http://hl7.org/fhir/test/ValueSet/prop-ext-test",
          "version": "1.0.0",
          "name": "PropExtTest",
          "title": "Prop Ext Test",
          "status": "active",
          "publisher": "FHIR Project",
          "compose": {
            "include": [{ "system": "http://hl7.org/fhir/test/CodeSystem/simple" }],
            "extension": [{
              "url": "http://hl7.org/fhir/5.0/StructureDefinition/extension-ValueSet.compose.property",
              "valueString": "*"
            }]
          }
        }
        """);
    final ValueSet vs = ValueSetLoaderUtil.loadValueSet(searchService, vsFile.toFile(),
        ValueSet.class, new DefaultProgressListener());
    final Subset subset = searchService.get(vs.getId(), Subset.class);
    final String compose = subset.getAttributes().get(Subset.Attributes.fhirCompose.name());
    assertTrue(compose != null && compose.contains("extension-ValueSet.compose.property"), compose);
    assertTrue(compose.contains("*"), compose);
  }
}
