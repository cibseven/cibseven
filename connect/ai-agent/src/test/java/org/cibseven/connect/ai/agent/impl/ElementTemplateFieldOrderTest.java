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

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The order of the connector's fields in the two agent templates. A modeler that does not split the
 * connector's fields by their group shows them as one list in the order of the template, so the
 * fields a process developer fills in first come first: Agent name, Message, Instruction and
 * Model; the RAG database and the audit come last. A modeler that does split them shows the
 * groups in the order of the template's groups, Input and Agent first.
 */
public class ElementTemplateFieldOrderTest {

  private static final List<String> RAG = List.of("pgHost", "pgPort", "pgDatabase", "pgUser",
      "pgPassword", "pgTable", "maxRagResults", "minRagScore", "embeddingDimension",
      "embeddingModelName");

  private static final List<String> AUDIT = List.of("persistChatLog", "${outputAiMeta}");

  private static JsonNode read(String file) throws IOException {
    try (InputStream in = ElementTemplateFieldOrderTest.class
        .getResourceAsStream("/element-templates/" + file)) {
      assertThat(in).as(file + " on the classpath").isNotNull();
      return new ObjectMapper().readTree(in);
    }
  }

  /** The connector's visible fields in the template's order, each by its parameter or source. */
  private static List<String> connectorFields(String file) throws IOException {
    List<String> fields = new ArrayList<>();
    read(file).path("scopes").get(0).path("properties").forEach(p -> {
      if ("Hidden".equals(p.path("type").asText())) {
        return;
      }
      JsonNode binding = p.path("binding");
      fields.add(binding.has("name") ? binding.path("name").asText()
          : binding.path("source").asText());
    });
    return fields;
  }

  @ParameterizedTest
  @ValueSource(strings = {"cibseven-ai-agent.json", "cibseven-ai-agent-adhoc.json"})
  public void theAgentNameTheTaskTheInstructionAndTheModelComeFirst(String file) throws IOException {
    assertThat(connectorFields(file)).as(file)
        .startsWith("agentName", "message", "instruction", "model");
  }

  @ParameterizedTest
  @ValueSource(strings = {"cibseven-ai-agent.json", "cibseven-ai-agent-adhoc.json"})
  public void theRagDatabaseAndTheAuditComeLast(String file) throws IOException {
    List<String> fields = connectorFields(file);
    List<String> tail = new ArrayList<>(RAG);
    tail.addAll(AUDIT);

    assertThat(fields.subList(fields.size() - tail.size(), fields.size())).as(file)
        .containsExactlyElementsOf(tail);
  }

  /** Moving fields must not leave one twice: the modeler would write the parameter twice. */
  @ParameterizedTest
  @ValueSource(strings = {"cibseven-ai-agent.json", "cibseven-ai-agent-adhoc.json"})
  public void noFieldAppearsTwice(String file) throws IOException {
    assertThat(connectorFields(file)).as(file).doesNotHaveDuplicates();
  }

  @ParameterizedTest
  @ValueSource(strings = {"cibseven-ai-agent.json", "cibseven-ai-agent-adhoc.json"})
  public void theInputAndTheAgentGroupsComeFirst(String file) throws IOException {
    List<String> groups = new ArrayList<>();
    read(file).path("groups").forEach(g -> groups.add(g.path("id").asText()));

    assertThat(groups).as(file).startsWith("input", "agent");
  }
}
