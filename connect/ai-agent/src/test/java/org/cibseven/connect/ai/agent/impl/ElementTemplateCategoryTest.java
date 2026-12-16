/*
 * Copyright CIB software GmbH and/or licensed to CIB software GmbH
 * under one or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information regarding copyright
 * ownership. CIB software licenses this file to you under the Apache License,
 * Version 2.0; you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.cibseven.connect.ai.agent.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * How a process developer finds the templates of this module in a modeler's template chooser: a
 * chooser that groups templates by their category lists them under "CIB seven", and a search
 * matches the template's name and description, so the description says what the template does.
 * Every template in the module's folder is read, so a new one is checked as well.
 */
public class ElementTemplateCategoryTest {

  private static List<String> templates() throws IOException {
    URL folder = ElementTemplateCategoryTest.class.getResource("/element-templates");
    assertThat(folder).as("the element template folder").isNotNull();
    try (Stream<Path> files = Files.list(Paths.get(folder.toURI()))) {
      return files.map(file -> file.getFileName().toString())
          .filter(name -> name.endsWith(".json"))
          .sorted()
          .collect(Collectors.toList());
    } catch (URISyntaxException e) {
      throw new IOException(e);
    }
  }

  private static JsonNode read(String file) throws IOException {
    try (InputStream in = ElementTemplateCategoryTest.class
        .getResourceAsStream("/element-templates/" + file)) {
      return new ObjectMapper().readTree(in);
    }
  }

  @Test
  public void everyTemplateIsInTheCibSevenCategory() throws IOException {
    List<String> templates = templates();
    assertThat(templates).contains("cibseven-ai-agent.json", "cibseven-ai-agent-adhoc.json",
        "cibseven-knowledge-ingestor.json");

    for (String file : templates) {
      JsonNode category = read(file).path("category");
      assertThat(category.path("id").asText()).as(file).isEqualTo("cibseven");
      assertThat(category.path("name").asText()).as(file).isEqualTo("CIB seven");
    }
  }

  /**
   * A modeler that reads the template's documentationRef shows a link to its page in the manual
   * next to the template's name. Each template links the page that describes it, so a new template
   * fails here until its page is named. The HTTP and SOAP connector templates (their own modules)
   * have no link: their pages in the manual describe the connectors, not the templates.
   */
  @Test
  public void everyTemplateLinksItsPageInTheManual() throws IOException {
    Map<String, String> pages = Map.of(
        "cibseven-ai-agent-adhoc.json", "user-guide/process-engine/agentic-ad-hoc-subprocess/",
        "cibseven-ai-agent.json", "reference/connect/ai-agent-connector/configuring-the-agent/",
        "cibseven-knowledge-ingestor.json", "reference/connect/ai-agent-connector/rag/");

    for (String file : templates()) {
      assertThat(pages).as("the page of " + file).containsKey(file);
      assertThat(read(file).path("documentationRef").asText()).as(file)
          .isEqualTo("https://docs.cibseven.org/manual/latest/" + pages.get(file));
    }
  }

  @Test
  public void noDescriptionOnlyNamesTheConnector() throws IOException {
    for (String file : templates()) {
      assertThat(read(file).path("description").asText()).as(file)
          .isNotBlank()
          .doesNotStartWith("Element template for");
    }
  }
}
