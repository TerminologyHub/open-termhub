package com.wci.termhub.util.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.util.List;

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
import com.wci.termhub.model.SubsetMember;
import com.wci.termhub.service.EntityRepositoryService;
import com.wci.termhub.test.AbstractServerTest;
import com.wci.termhub.util.CodeSystemLoaderUtil;
import com.wci.termhub.util.ValueSetLoaderUtil;

import ca.uhn.fhir.context.FhirContext;

/**
 * R4 ValueSet child-of filter must produce direct-child members despite HAPI R4 enum gaps.
 */
@ExtendWith(SpringExtension.class)
@SpringBootTest(webEnvironment = WebEnvironment.NONE)
@ActiveProfiles("test")
@TestPropertySource(locations = "classpath:application-test.properties", properties = {
    "lucene.index.directory=build/index/lucene-valueset-child-of-test",
    "server.mode=default"
})
public class ValueSetChildOfFilterParseUnitTest extends AbstractServerTest {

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
  public void childOfFilterLoadsDirectChildrenOnly() throws Exception {
    CodeSystemLoaderUtil.loadCodeSystem(searchService,
        new ClassPathResource("data/ecosystem/codesystem-simple.json").getFile(), false,
        CodeSystem.class, new DefaultProgressListener());
    final ValueSet vs = ValueSetLoaderUtil.loadValueSet(searchService,
        new ClassPathResource("data/ecosystem/valueset-filter-child-of.json").getFile(),
        ValueSet.class, new DefaultProgressListener());
    assertNotNull(vs);

    final List<SubsetMember> members = searchService.findAll("subset.code:" + vs.getId(), null,
        SubsetMember.class);
    assertEquals(2, members.size(), "child-of code2 should yield code2a and code2b");
    assertTrue(members.stream().anyMatch(m -> "code2a".equals(m.getCode())));
    assertTrue(members.stream().anyMatch(m -> "code2b".equals(m.getCode())));
  }

  @Test
  public void childOfR4CrossVersionExtensionLoadsDirectChildren() throws Exception {
    CodeSystemLoaderUtil.loadCodeSystem(searchService,
        new ClassPathResource("data/ecosystem/codesystem-simple.json").getFile(), false,
        CodeSystem.class, new DefaultProgressListener());
    final ValueSet vs = ValueSetLoaderUtil.loadValueSet(searchService,
        new ClassPathResource("data/ecosystem/valueset-filter-child-of-r4-ext.json").getFile(),
        ValueSet.class, new DefaultProgressListener());
    assertNotNull(vs);

    final List<SubsetMember> members = searchService.findAll("subset.code:" + vs.getId(), null,
        SubsetMember.class);
    assertEquals(2, members.size(),
        "R4 _op extension child-of code2 should yield code2a and code2b");
    assertTrue(members.stream().anyMatch(m -> "code2a".equals(m.getCode())));
    assertTrue(members.stream().anyMatch(m -> "code2b".equals(m.getCode())));
  }

  @Test
  public void hapiR4RejectsChildOfWithoutSanitize() throws Exception {
    final byte[] bytes = Files.readAllBytes(
        new ClassPathResource("data/ecosystem/valueset-filter-child-of.json").getFile().toPath());
    boolean threw = false;
    try {
      FhirContext.forR4Cached().newJsonParser().parseResource(ValueSet.class, new String(bytes));
    } catch (final Exception e) {
      threw = true;
    }
    assertTrue(threw, "HAPI R4 should reject child-of without sanitization");
  }
}
