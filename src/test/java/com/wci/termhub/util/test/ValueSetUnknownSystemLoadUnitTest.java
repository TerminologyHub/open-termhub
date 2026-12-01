package com.wci.termhub.util.test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;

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
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.test.AbstractServerTest;
import com.wci.termhub.util.CodeSystemLoaderUtil;
import com.wci.termhub.util.ValueSetLoaderUtil;

/**
 * ValueSets that reference unknown systems or valueSet-only includes must load.
 */
@ExtendWith(SpringExtension.class)
@SpringBootTest(webEnvironment = WebEnvironment.NONE)
@ActiveProfiles("test")
@TestPropertySource(locations = "classpath:application-test.properties", properties = {
    "lucene.index.directory=build/index/lucene-valueset-unknown-system-test",
    "server.mode=default"
})
public class ValueSetUnknownSystemLoadUnitTest extends AbstractServerTest {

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
  public void unknownSystemAndValueSetOnlyIncludeLoad() throws Exception {
    CodeSystemLoaderUtil.loadCodeSystem(searchService,
        new ClassPathResource("data/ecosystem/codesystem-simple.json").getFile(), false,
        CodeSystem.class, new DefaultProgressListener());

    final Path unknown = Files.createTempFile("vs-unknown", ".json");
    Files.writeString(unknown, """
        {
          "resourceType": "ValueSet",
          "id": "unknown-system",
          "url": "http://hl7.org/fhir/test/ValueSet/unknown-system",
          "version": "5.0.0",
          "status": "active",
          "compose": {
            "include": [{ "system": "http://hl7.org/fhir/test/CodeSystem/simpleX" }]
          }
        }
        """);
    final ValueSet vs1 = assertDoesNotThrow(() -> ValueSetLoaderUtil.loadValueSet(searchService,
        unknown.toFile(), ValueSet.class, new DefaultProgressListener()));
    assertNotNull(vs1);

    final Path simpleAll = Files.createTempFile("vs-simple-all", ".json");
    Files.writeString(simpleAll, """
        {
          "resourceType": "ValueSet",
          "id": "simple-all",
          "url": "http://hl7.org/fhir/test/ValueSet/simple-all",
          "version": "5.0.0",
          "status": "active",
          "compose": {
            "include": [{ "system": "http://hl7.org/fhir/test/CodeSystem/simple" }]
          }
        }
        """);
    assertDoesNotThrow(() -> ValueSetLoaderUtil.loadValueSet(searchService, simpleAll.toFile(),
        ValueSet.class, new DefaultProgressListener()));

    final Path importVs = Files.createTempFile("vs-import", ".json");
    Files.writeString(importVs, """
        {
          "resourceType": "ValueSet",
          "id": "infer-unknown-system-import",
          "url": "http://hl7.org/fhir/test/ValueSet/infer-unknown-system-import",
          "version": "5.0.0",
          "status": "active",
          "compose": {
            "include": [
              { "valueSet": ["http://hl7.org/fhir/test/ValueSet/simple-all"] },
              { "system": "http://hl7.org/fhir/test/CodeSystem/simpleX" }
            ]
          }
        }
        """);
    final ValueSet vs2 = assertDoesNotThrow(() -> ValueSetLoaderUtil.loadValueSet(searchService,
        importVs.toFile(), ValueSet.class, new DefaultProgressListener()));
    assertNotNull(vs2);
  }
}
