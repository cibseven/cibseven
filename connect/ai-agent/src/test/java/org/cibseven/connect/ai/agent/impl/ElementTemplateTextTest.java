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
import java.util.ArrayList;
import java.util.List;

import org.cibseven.connect.ai.agent.AgentConnector;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The texts of the AI agent task's element template are read in the properties panel, under each
 * field, by whoever models the process. They say what to enter, the default and the one thing that
 * goes wrong; the details belong in the documentation, where a long hint used to repeat them.
 */
public class ElementTemplateTextTest {

  /** The most characters a field's text may have: a few sentences the panel shows in full. */
  protected static final int MAX_DESCRIPTION = 500;

  private static JsonNode template() throws IOException {
    try (InputStream in = ElementTemplateTextTest.class
        .getResourceAsStream("/element-templates/cibseven-ai-agent.json")) {
      assertThat(in).as("element template on the classpath").isNotNull();
      return new ObjectMapper().readTree(in);
    }
  }

  private static List<JsonNode> fields(JsonNode template) {
    List<JsonNode> all = new ArrayList<>();
    template.path("properties").forEach(all::add);
    template.path("scopes").forEach(scope -> scope.path("properties").forEach(all::add));
    return all;
  }

  @Test
  public void everyFieldsTextIsShort() throws IOException {
    List<String> tooLong = new ArrayList<>();
    for (JsonNode field : fields(template())) {
      int length = field.path("description").asText().length();
      if (length > MAX_DESCRIPTION) {
        tooLong.add(field.path("label").asText() + " (" + length + ")");
      }
    }
    assertThat(tooLong).as("fields whose text is longer than " + MAX_DESCRIPTION + " characters")
        .isEmpty();
  }

  /**
   * A PDF is sent as the file part of the chat request, which not every OpenAI-compatible endpoint
   * accepts: the text of Documents says so instead of promising that a PDF always reaches the model.
   */
  @Test
  public void theDocumentsTextSaysNotEveryProviderTakesAPdf() throws IOException {
    JsonNode documents = null;
    for (JsonNode field : fields(template())) {
      if (AgentConnector.PARAM_NAME_DOCUMENTS.equals(field.path("binding").path("name").asText())) {
        documents = field;
      }
    }
    assertThat(documents).as("the Documents field").isNotNull();
    assertThat(documents.path("description").asText()).contains("Not every provider takes a PDF");
  }
}
