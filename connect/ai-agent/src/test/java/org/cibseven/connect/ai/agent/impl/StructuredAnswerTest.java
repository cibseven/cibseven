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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.ai.agent.AgentRequest;
import org.junit.jupiter.api.Test;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.JsonRawSchema;

/** The format of the agent's answer: read from the request, sent to the model, parsed (CIB7-2170). */
public class StructuredAnswerTest {

  private static final String SCHEMA = "{\"type\": \"object\","
      + " \"properties\": {\"decision\": {\"enum\": [\"approve\", \"reject\"]},"
      + " \"items\": {\"type\": \"array\", \"items\": {\"$ref\": \"#/$defs/item\"}}},"
      + " \"required\": [\"decision\"],"
      + " \"$defs\": {\"item\": {\"type\": \"object\", \"properties\":"
      + " {\"amount\": {\"type\": \"number\", \"minimum\": 0}}, \"required\": [\"amount\"]}}}";

  private static AgentRequest request(String format, Object schema, String name) {
    AgentRequestImpl request = new AgentRequestImpl(new AgentConnectorImpl());
    request.setRequestParameter(AgentConnector.PARAM_NAME_RESPONSE_FORMAT, format);
    request.setRequestParameter(AgentConnector.PARAM_NAME_RESPONSE_SCHEMA, schema);
    request.setRequestParameter(AgentConnector.PARAM_NAME_RESPONSE_SCHEMA_NAME, name);
    return request;
  }

  private static StructuredAnswer json(String schema) {
    return StructuredAnswer.of(request("json", schema, null));
  }

  // ── reading the request ────────────────────────────────────────────────────

  @Test
  public void withoutTheParameterTheAnswerIsText() {
    StructuredAnswer format = StructuredAnswer.of(request(null, null, null));

    assertThat(format.isJson()).isFalse();
    assertThat(format.instruction()).isEmpty();
    ChatRequest chat = ChatRequest.builder().messages(UserMessage.from("hi")).build();
    assertThat(format.applyTo(chat)).isSameAs(chat);
  }

  @Test
  public void theFormatIsReadTrimmedAndInAnyCase() {
    assertThat(StructuredAnswer.of(request(" JSON ", null, null)).isJson()).isTrue();
    assertThat(StructuredAnswer.of(request("", null, null)).isJson()).isFalse();
  }

  @Test
  public void anUnknownFormatIsRefused() {
    assertThatThrownBy(() -> StructuredAnswer.of(request("xml", null, null)))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("Unknown responseFormat 'xml'");
  }

  @Test
  public void aSchemaWithTheTextFormatIsRefused() {
    assertThatThrownBy(() -> StructuredAnswer.of(request("text", SCHEMA, null)))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("'responseSchema' is set, but 'responseFormat' is 'text'");
  }

  @Test
  public void aSchemaThatIsNoObjectIsRefused() {
    assertThatThrownBy(() -> json("true"))
        .isInstanceOf(AgentConnectorException.class).hasMessageContaining("must be a JSON object");
    assertThatThrownBy(() -> json("{\"type\": "))
        .isInstanceOf(AgentConnectorException.class).hasMessageContaining("is not valid JSON");
  }

  @Test
  public void aSchemaNameOpenAiWouldRefuseIsRefused() {
    assertThatThrownBy(() -> StructuredAnswer.of(request("json", SCHEMA, "my schema")))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("Invalid responseSchemaName 'my schema'");
  }

  /** A schema may be given as a map, e.g. a camunda:map; it is written as JSON. */
  @Test
  public void aSchemaGivenAsAMapIsTaken() throws Exception {
    Map<String, Object> schema = new LinkedHashMap<String, Object>();
    schema.put("type", "object");
    schema.put("required", Collections.singletonList("decision"));
    StructuredAnswer format = StructuredAnswer.of(request("json", schema, null));

    assertThatThrownBy(() -> format.parse("{}"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class);
    assertThat(format.parse("{\"decision\": 1}")).isInstanceOf(Map.class);
  }

  /** A $ref is resolved within the schema; one elsewhere is not loaded, and fails at once. */
  @Test
  public void aRefToAnotherDocumentIsNotLoaded() {
    assertThatThrownBy(() -> json("{\"$ref\": \"https://example.org/schema.json\"}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("cannot be used as a JSON Schema");
    assertThatThrownBy(() -> json("{\"$ref\": \"classpath:logback-test.xml\"}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("cannot be used as a JSON Schema");
  }

  // ── what the model gets ────────────────────────────────────────────────────

  @Test
  public void theSchemaGoesToTheModelAsStructuredOutput() {
    StructuredAnswer format = StructuredAnswer.of(request("json", SCHEMA, "decision"));

    ChatRequest chat = format.applyTo(
        ChatRequest.builder().messages(UserMessage.from("hi")).build());

    assertThat(chat.responseFormat().type()).isEqualTo(ResponseFormatType.JSON);
    assertThat(chat.responseFormat().jsonSchema().name()).isEqualTo("decision");
    assertThat(((JsonRawSchema) chat.responseFormat().jsonSchema().rootElement()).schema())
        .contains("\"decision\"");
    assertThat(chat.messages()).hasSize(1);
    assertThat(format.instruction()).contains("JSON").contains("\"$defs\"");
  }

  @Test
  public void withoutASchemaTheModelIsAskedForJson() {
    ChatRequest chat = json(null).applyTo(
        ChatRequest.builder().messages(UserMessage.from("hi")).build());

    assertThat(chat.responseFormat().type()).isEqualTo(ResponseFormatType.JSON);
    assertThat(chat.responseFormat().jsonSchema()).isNull();
  }

  // ── parsing the answer ─────────────────────────────────────────────────────

  @Test
  public void anAnswerThatMatchesIsParsedIntoMapsAndLists() throws Exception {
    Object value = json(SCHEMA).parse(
        "{\"decision\": \"approve\", \"items\": [{\"amount\": 12.5}, {\"amount\": 3}]}");

    Map<?, ?> map = (Map<?, ?>) value;
    assertThat(map.get("decision")).isEqualTo("approve");
    List<?> items = (List<?>) map.get("items");
    assertThat(((Map<?, ?>) items.get(0)).get("amount")).isEqualTo(12.5);
    assertThat(((Map<?, ?>) items.get(1)).get("amount")).isEqualTo(3);
  }

  @Test
  public void aMarkdownFenceAroundTheAnswerIsLeftOut() throws Exception {
    Object value = json(SCHEMA).parse("```json\n{\"decision\": \"reject\"}\n```");

    assertThat(((Map<?, ?>) value).get("decision")).isEqualTo("reject");
  }

  @Test
  public void anAnswerThatDoesNotMatchNamesWhatIsWrong() {
    assertThatThrownBy(() -> json(SCHEMA).parse(
        "{\"decision\": \"maybe\", \"items\": [{\"amount\": -1}, {}]}"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class)
        .hasMessageContaining("does not match the JSON Schema 'response'")
        .hasMessageContaining("decision")
        .hasMessageContaining("amount")
        .hasMessageContaining("Answer: {\"decision\": \"maybe\"");
  }

  @Test
  public void textAroundTheJsonIsNoJson() {
    for (String answer : Arrays.asList("Here it is: {\"decision\": \"approve\"}",
        "{\"decision\": \"approve\"} Hope that helps.", "", "   ")) {
      assertThatThrownBy(() -> json(SCHEMA).parse(answer))
          .as(answer).isInstanceOf(StructuredAnswer.InvalidAnswer.class);
    }
  }

  /** Without a schema any JSON is taken, an array as well. */
  @Test
  public void withoutASchemaAnyJsonIsTaken() throws Exception {
    assertThat(json(null).parse("[1, 2]")).isEqualTo(Arrays.asList(1, 2));
  }

  @Test
  public void aLongAnswerIsCutInTheMessage() {
    StringBuilder answer = new StringBuilder("no json ");
    while (answer.length() < 1000) {
      answer.append("blah ");
    }

    assertThatThrownBy(() -> json(null).parse(answer.toString()))
        .hasMessageContaining("... (" + answer.toString().trim().length() + " characters)");
  }
}
