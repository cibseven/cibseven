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
import org.cibseven.connect.ai.agent.agentic.AgenticAdHocParseListener;
import org.cibseven.connect.ai.agent.agentic.AgenticTurnRunner;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The element template is what writes the input parameters into a modeled
 * BPMN, and nothing else reads it: a typo in a binding name would silently
 * drop the declared context or documents of every modeled agent task.
 */
public class ElementTemplateBindingTest {

  private static List<JsonNode> properties(String group) throws IOException {
    try (InputStream in = ElementTemplateBindingTest.class
        .getResourceAsStream("/element-templates/cibseven-ai-agent.json")) {
      assertThat(in).as("element template on the classpath").isNotNull();
      JsonNode template = new ObjectMapper().readTree(in);
      List<JsonNode> result = new ArrayList<>();
      template.path("properties").forEach(p -> addIfInGroup(result, p, group));
      template.path("scopes").forEach(scope ->
          scope.path("properties").forEach(p -> addIfInGroup(result, p, group)));
      return result;
    }
  }

  private static void addIfInGroup(List<JsonNode> result, JsonNode property, String group) {
    if (group.equals(property.path("group").asText())) {
      result.add(property);
    }
  }

  private static List<String> bindingNames(List<JsonNode> properties) {
    List<String> names = new ArrayList<>();
    for (JsonNode property : properties) {
      assertThat(property.path("binding").path("type").asText())
          .isEqualTo("camunda:inputParameter");
      names.add(property.path("binding").path("name").asText());
    }
    return names;
  }

  @Test
  public void shouldBindTheContextGroupToTheConnectorsParameterNames() throws IOException {
    assertThat(bindingNames(properties("context"))).containsExactlyInAnyOrder(
        AgentConnector.PARAM_NAME_CONTEXT_VARIABLES,
        AgentConnector.PARAM_NAME_OPTIONAL_CONTEXT_VARIABLES);
  }

  @Test
  public void shouldBindTheDocumentsGroupToTheConnectorsParameterNames() throws IOException {
    assertThat(bindingNames(properties("documents"))).containsExactlyInAnyOrder(
        AgentConnector.PARAM_NAME_DOCUMENTS,
        AgentConnector.PARAM_NAME_DOCUMENT_MIME_TYPES,
        AgentConnector.PARAM_NAME_DOCUMENT_DETAIL_LEVEL);
  }

  /**
   * The answer's JSON Schema and the parsed answer (CIB7-2170), in both templates: a typo would
   * leave every modeled agent answering in text, or its output variable null.
   */
  @Test
  public void shouldBindTheAnswerSchemaAndTheParsedAnswerInBothTemplates() throws IOException {
    for (String file : new String[] {"cibseven-ai-agent.json", "cibseven-ai-agent-adhoc.json"}) {
      JsonNode schema = byLabel(file, "Answer JSON Schema");
      assertThat(schema.path("binding").path("type").asText()).as(file)
          .isEqualTo("camunda:inputParameter");
      assertThat(schema.path("binding").path("name").asText()).as(file)
          .isEqualTo(AgentConnector.PARAM_NAME_RESPONSE_SCHEMA);
      JsonNode output = byLabel(file, "Output variable for the answer as JSON");
      assertThat(output.path("binding").path("type").asText()).as(file)
          .isEqualTo("camunda:outputParameter");
      assertThat(output.path("binding").path("source").asText()).as(file)
          .isEqualTo("${" + AgentConnector.PARAM_NAME_OUTPUT_JSON + "}");
    }
  }

  /**
   * Why a final answer is invalid (CIB7-2170), in the ad hoc template, where it ends the turn with
   * an outcome instead of a BPMN error that carries its message.
   */
  @Test
  public void shouldBindWhyTheAnswerIsInvalidInTheAdHocTemplate() throws IOException {
    JsonNode output = byLabel("cibseven-ai-agent-adhoc.json",
        "Output variable for why the answer is invalid");
    assertThat(output.path("binding").path("type").asText())
        .isEqualTo("camunda:outputParameter");
    assertThat(output.path("binding").path("source").asText())
        .isEqualTo("${" + AgenticTurnRunner.INVALID_RESPONSE_REASON + "}");
  }

  /**
   * What a refused model call does on the task (CIB7-2941): a dropdown of the two values the
   * connector takes, the incident preset, so a task fails on a refusal as before unless the
   * modeller chooses the BPMN error.
   */
  @Test
  public void shouldOfferWhatARefusedModelCallDoes() throws IOException {
    JsonNode field = byLabel("cibseven-ai-agent.json", "On a model refusal");
    assertThat(field.path("type").asText()).isEqualTo("Dropdown");
    assertThat(field.path("binding").path("type").asText()).isEqualTo("camunda:inputParameter");
    assertThat(field.path("binding").path("name").asText())
        .isEqualTo(AgentConnector.PARAM_NAME_ON_MODEL_REFUSAL);
    assertThat(field.path("value").asText()).isEqualTo(AgentConnector.ON_MODEL_REFUSAL_INCIDENT);

    List<String> names = new ArrayList<>();
    List<String> values = new ArrayList<>();
    field.path("choices").forEach(choice -> {
      names.add(choice.path("name").asText());
      values.add(choice.path("value").asText());
    });
    assertThat(names).containsExactly("Incident", "Throw a BPMN error");
    assertThat(values).containsExactly(AgentConnector.ON_MODEL_REFUSAL_INCIDENT,
        AgentConnector.ON_MODEL_REFUSAL_ERROR);
    for (String value : values) {
      // The connector reads each choice back as itself, and refuses none.
      assertThat(new AgentConnectorImpl().createRequest().onModelRefusal(value)
          .getOnModelRefusal()).isEqualTo(value);
    }
  }

  /**
   * An output field the template gives no value to start with reaches the model as a
   * {@code camunda:outputParameter} without a name, and the engine refuses to deploy it
   * ("Missing attribute 'name' for outputParameter"). So every output field of every template of
   * the module has a default value.
   */
  @Test
  public void everyOutputFieldHasAValue() throws IOException {
    List<String> withoutValue = new ArrayList<>();
    for (String file : new String[] {"cibseven-ai-agent.json", "cibseven-ai-agent-adhoc.json",
        "cibseven-knowledge-ingestor.json"}) {
      for (JsonNode field : fields(file)) {
        if ("camunda:outputParameter".equals(field.path("binding").path("type").asText())
            && field.path("value").asText().trim().isEmpty()) {
          withoutValue.add(file + ": " + field.path("label").asText());
        }
      }
    }
    assertThat(withoutValue).as("output fields without a value").isEmpty();
  }

  /**
   * The fields of the structured answer (CIB7-2170) keep their texts to what the properties panel
   * shows in full, at most 500 characters, in both templates.
   */
  @Test
  public void theTextsOfTheStructuredAnswerAreShort() throws IOException {
    for (String file : new String[] {"cibseven-ai-agent.json", "cibseven-ai-agent-adhoc.json"}) {
      for (String label : new String[] {"Answer JSON Schema",
          "Output variable for the answer as JSON"}) {
        assertThat(byLabel(file, label).path("description").asText().length())
            .as(file + ": " + label).isLessThanOrEqualTo(500);
      }
    }
    assertThat(byLabel("cibseven-ai-agent-adhoc.json",
        "Output variable for why the answer is invalid").path("description").asText().length())
        .isLessThanOrEqualTo(500);
    assertThat(byLabel("cibseven-ai-agent.json", "Invalid answer caught by")
        .path("description").asText().length()).isLessThanOrEqualTo(500);
  }

  /**
   * Who catches invalidResponse (CIB7-2170): a property of the task, which the deployment reads;
   * the properties panel shows no other way to set it on a templated task.
   */
  @Test
  public void shouldBindWhoCatchesAnInvalidAnswerToTheTasksProperty() throws IOException {
    JsonNode field = byLabel("cibseven-ai-agent.json", "Invalid answer caught by");
    assertThat(field.path("binding").path("type").asText()).isEqualTo("camunda:property");
    assertThat(field.path("binding").path("name").asText())
        .isEqualTo(AgenticAdHocParseListener.INVALID_RESPONSE);
    List<String> values = new ArrayList<>();
    field.path("choices").forEach(choice -> values.add(choice.path("value").asText()));
    assertThat(values).containsExactly("", AgenticAdHocParseListener.CAUGHT_BY_CALLER);
    assertThat(field.path("value").asText()).as("checked in this process by default").isEmpty();
  }

  /**
   * Who catches the codes of a refused model call (CIB7-2941): a property of the task, which the
   * deployment reads, as for invalidResponse.
   */
  @Test
  public void shouldBindWhoCatchesARefusedModelCallToTheTasksProperty() throws IOException {
    JsonNode field = byLabel("cibseven-ai-agent.json", "Model refusal caught by");
    assertThat(field.path("binding").path("type").asText()).isEqualTo("camunda:property");
    assertThat(field.path("binding").path("name").asText())
        .isEqualTo(AgenticAdHocParseListener.MODEL_REFUSAL);
    List<String> values = new ArrayList<>();
    field.path("choices").forEach(choice -> values.add(choice.path("value").asText()));
    assertThat(values).containsExactly("", AgenticAdHocParseListener.CAUGHT_BY_CALLER);
    assertThat(field.path("value").asText()).as("checked in this process by default").isEmpty();
    assertThat(field.path("description").asText().length()).isLessThanOrEqualTo(500);
  }

  private static List<JsonNode> fields(String file) throws IOException {
    try (InputStream in = ElementTemplateBindingTest.class
        .getResourceAsStream("/element-templates/" + file)) {
      assertThat(in).as(file + " on the classpath").isNotNull();
      JsonNode template = new ObjectMapper().readTree(in);
      List<JsonNode> all = new ArrayList<>();
      template.path("properties").forEach(all::add);
      template.path("scopes").forEach(scope -> scope.path("properties").forEach(all::add));
      return all;
    }
  }

  private static JsonNode byLabel(String file, String label) throws IOException {
    try (InputStream in = ElementTemplateBindingTest.class
        .getResourceAsStream("/element-templates/" + file)) {
      assertThat(in).as(file + " on the classpath").isNotNull();
      JsonNode template = new ObjectMapper().readTree(in);
      List<JsonNode> found = new ArrayList<>();
      template.path("properties").forEach(p -> {
        if (label.equals(p.path("label").asText())) {
          found.add(p);
        }
      });
      template.path("scopes").forEach(scope -> scope.path("properties").forEach(p -> {
        if (label.equals(p.path("label").asText())) {
          found.add(p);
        }
      }));
      assertThat(found).as(file + ": " + label).hasSize(1);
      return found.get(0);
    }
  }

  /** Every dropdown choice must be a level the connector accepts. */
  @Test
  public void shouldOfferOnlyDetailLevelsTheConnectorAccepts() throws IOException {
    List<String> values = new ArrayList<>();
    for (JsonNode property : properties("documents")) {
      if (AgentConnector.PARAM_NAME_DOCUMENT_DETAIL_LEVEL
          .equals(property.path("binding").path("name").asText())) {
        property.path("choices").forEach(choice -> values.add(choice.path("value").asText()));
      }
    }
    assertThat(values).isNotEmpty();
    for (String value : values) {
      // Throws for anything the connector would refuse at run time.
      DocumentContentResolver.parseDetailLevel(value);
    }
  }
}
