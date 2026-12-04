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

  private static AgentRequest request(Object schema) {
    AgentRequestImpl request = new AgentRequestImpl(new AgentConnectorImpl());
    request.setRequestParameter(AgentConnector.PARAM_NAME_RESPONSE_SCHEMA, schema);
    return request;
  }

  private static StructuredAnswer json(String schema) {
    return StructuredAnswer.of(request(schema));
  }

  // ── reading the request ────────────────────────────────────────────────────

  @Test
  public void withoutTheParameterTheAnswerIsText() {
    StructuredAnswer format = StructuredAnswer.of(request(null));

    assertThat(format.isJson()).isFalse();
    assertThat(format.instruction()).isEmpty();
    ChatRequest chat = ChatRequest.builder().messages(UserMessage.from("hi")).build();
    assertThat(format.applyTo(chat)).isSameAs(chat);
  }

  @Test
  public void aBlankSchemaMeansText() {
    assertThat(json("").isJson()).isFalse();
    assertThat(json(" \t ").isJson()).isFalse();
  }

  @Test
  public void aSchemaThatIsNoObjectIsRefused() {
    assertThatThrownBy(() -> json("true"))
        .isInstanceOf(AgentConnectorException.class).hasMessageContaining("must be a JSON object");
    assertThatThrownBy(() -> json("{\"type\": "))
        .isInstanceOf(AgentConnectorException.class).hasMessageContaining("is not valid JSON");
  }

  /** A schema may be given as a map, e.g. a camunda:map; it is written as JSON. */
  @Test
  public void aSchemaGivenAsAMapIsTaken() throws Exception {
    Map<String, Object> schema = new LinkedHashMap<String, Object>();
    schema.put("type", "object");
    schema.put("required", Collections.singletonList("decision"));
    StructuredAnswer format = StructuredAnswer.of(request(schema));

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
    assertThatThrownBy(() -> json("{\"$ref\": \"classpath://logback-test.xml\"}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("cannot be used as a JSON Schema")
        .hasMessageContaining("not loaded");
    assertThatThrownBy(() -> json("{\"$ref\": \"file:///etc/hosts\"}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("not loaded");
  }

  /** Draft 2020-12 is the dialect; a schema may name it, and one that names another is refused. */
  @Test
  public void onlyDraft202012IsTaken() throws Exception {
    for (String dialect : Arrays.asList("https://json-schema.org/draft/2020-12/schema",
        "https://json-schema.org/draft/2020-12/schema#")) {
      StructuredAnswer named = json("{\"$schema\": \"" + dialect + "\","
          + " \"type\": \"object\", \"required\": [\"decision\"]}");
      assertThatThrownBy(() -> named.parse("{}")).as(dialect)
          .isInstanceOf(StructuredAnswer.InvalidAnswer.class);
    }

    assertThatThrownBy(() -> json("{\"$schema\": \"http://json-schema.org/draft-07/schema#\"}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("only JSON Schema draft 2020-12 is supported");
  }

  /** A schema that is JSON but no schema fails at once, not at the first answer. */
  @Test
  public void aSchemaWithAWrongKeywordValueIsRefused() {
    assertThatThrownBy(() -> json("{\"type\": 5}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("cannot be used as a JSON Schema");
  }

  // ── what the model gets ────────────────────────────────────────────────────

  @Test
  public void theSchemaGoesToTheModelAsStructuredOutput() {
    StructuredAnswer format = json(SCHEMA);

    ChatRequest chat = format.applyTo(
        ChatRequest.builder().messages(UserMessage.from("hi")).build());

    assertThat(chat.responseFormat().type()).isEqualTo(ResponseFormatType.JSON);
    assertThat(chat.responseFormat().jsonSchema().name()).isEqualTo("response");
    assertThat(((JsonRawSchema) chat.responseFormat().jsonSchema().rootElement()).schema())
        .contains("\"decision\"");
    assertThat(chat.messages()).hasSize(1);
    assertThat(format.instruction()).contains("JSON").contains("\"$defs\"");
  }

  /** The model gets the schema without $schema, which some providers refuse; it is checked with. */
  @Test
  public void theModelGetsTheSchemaWithoutItsDialect() throws Exception {
    StructuredAnswer format = json("{\"$schema\": \"" + StructuredAnswer.DIALECT + "#\","
        + " \"type\": \"object\", \"required\": [\"decision\"]}");

    ChatRequest chat = format.applyTo(
        ChatRequest.builder().messages(UserMessage.from("hi")).build());

    assertThat(((JsonRawSchema) chat.responseFormat().jsonSchema().rootElement()).schema())
        .doesNotContain("$schema").contains("\"required\"");
    assertThat(format.instruction()).doesNotContain("$schema");
    assertThat(catchInvalid(format, "{}").getMessage()).contains("required");
  }

  /** A $ref that leads back to itself is refused before the model is asked. */
  @Test
  public void aSchemaWhoseRefLeadsBackToItselfIsRefused() {
    assertThatThrownBy(() -> json("{\"$ref\": \"#/$defs/a\", \"$defs\": {"
        + "\"a\": {\"$ref\": \"#/$defs/b\"}, \"b\": {\"$ref\": \"#/$defs/a\"}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("leads back to itself");
  }

  /**
   * One the check reaches only inside the answer makes the answer invalid, no incident. json-sKema
   * fails on it with a StackOverflowError or, depending on what it checked before, an
   * IllegalStateException; either is an invalid answer.
   */
  @Test
  public void aRefCycleInsideTheAnswerMakesItInvalid() {
    StructuredAnswer format = json("{\"type\": \"object\","
        + " \"properties\": {\"x\": {\"$ref\": \"#/$defs/a\"}}, \"$defs\": {"
        + "\"a\": {\"$ref\": \"#/$defs/b\"}, \"b\": {\"$ref\": \"#/$defs/a\"}}}");

    assertThat(catchInvalid(format, "{\"x\": 1}").reason())
        .contains("cannot be checked against the JSON Schema");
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
  public void fencesOfEveryShapeAreLeftOut() throws Exception {
    for (String answer : Arrays.asList(
        "```json\n{\"decision\": \"reject\"}\n```",
        "```json\n{\"decision\": \"reject\"}```",
        "```json {\"decision\": \"reject\"}```",
        "``` json\n{\"decision\": \"reject\"}\n```",
        "```\n{\"decision\": \"reject\"}\n```",
        "```{\"decision\": \"reject\"}```",
        "```json\r\n{\"decision\": \"reject\"}\r\n```",
        "```json{\"decision\": \"reject\"}```",
        "```JSON  {\"decision\": \"reject\"}  ```")) {
      assertThat(((Map<?, ?>) json(SCHEMA).parse(answer)).get("decision"))
          .as(answer).isEqualTo("reject");
    }
  }

  /** A fence that is never closed costs no backtracking over a long answer. */
  @Test
  public void anOpenFenceOverALongAnswerIsQuick() {
    StringBuilder answer = new StringBuilder("```");
    for (int i = 0; i < 50000; i++) {
      answer.append(' ');
    }
    answer.append("x");

    org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),
        () -> catchInvalid(json(SCHEMA), answer.toString()));
  }

  /** A key given twice is no answer the schema can check, whichever value would count. */
  @Test
  public void aKeyGivenTwiceIsNoValidJson() {
    assertThatThrownBy(() -> json(SCHEMA).parse("{\"decision\": \"approve\", \"decision\": 1}"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class)
        .hasMessageContaining("not valid JSON");
  }

  /** JSON null gives the process nothing to read, even where the schema would allow it. */
  @Test
  public void anAnswerOfNullIsInvalid() {
    assertThatThrownBy(() -> json("{}").parse("null"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class)
        .hasMessageContaining("JSON null");
  }

  /** A number too large for a Double would be infinite, which no JSON holds. */
  @Test
  public void aNumberTooLargeForADoubleIsInvalid() {
    StructuredAnswer.InvalidAnswer invalid =
        catchInvalid(json(SCHEMA), "{\"decision\": \"approve\", \"items\": [{\"amount\": 1e999}]}");

    assertThat(invalid.reason()).contains("too large").contains("#/items/0/amount");
  }

  /** The reason for the log names where and which keyword, not the values: they may be data. */
  @Test
  public void theReasonNamesNoValuesOfTheAnswer() {
    StructuredAnswer.InvalidAnswer invalid = catchInvalid(json(SCHEMA), "{\"decision\": \"secret-x\"}");

    assertThat(invalid.reason()).contains("#/decision: enum").doesNotContain("secret-x");
    assertThat(invalid.getMessage()).contains("secret-x");

    StructuredAnswer.InvalidAnswer noJson = catchInvalid(json(SCHEMA), "{\"decision\": secret-y}");
    assertThat(noJson.reason()).contains("not valid JSON").contains("line 1")
        .doesNotContain("secret-y");
    assertThat(noJson.getMessage()).contains("secret-y");
  }

  /** A cut text never ends in half a surrogate pair, and fits. */
  @Test
  public void aCutTextKeepsSurrogatePairsWhole() {
    String text = "ab\uD83D\uDE00cdef";

    String cut = StructuredAnswer.cut(text, 6);

    assertThat(cut).isEqualTo("ab...");
    assertThat(StructuredAnswer.cut(text, 7)).isEqualTo("ab\uD83D\uDE00...");
    assertThat(StructuredAnswer.excerpt("x" + repeat("\uD83D\uDE00", 150)))
        .doesNotContain("\uD83D...");
  }

  private static String repeat(String text, int times) {
    StringBuilder result = new StringBuilder();
    for (int i = 0; i < times; i++) {
      result.append(text);
    }
    return result.toString();
  }

  /** The message fits a String variable on every database, the reason alone goes to the log. */
  @Test
  public void theMessageIsCutAndItsReasonHoldsNoAnswer() {
    StringBuilder values = new StringBuilder();
    for (int i = 0; i < 400; i++) {
      values.append(i == 0 ? "" : ", ").append("\"value-").append(i).append('"');
    }
    StructuredAnswer format = json("{\"type\": \"object\", \"properties\": {"
        + "\"a\": {\"enum\": [" + values + "]}, \"b\": {\"enum\": [" + values + "]}}}");

    StructuredAnswer.InvalidAnswer invalid = catchInvalid(format, "{\"a\": 1, \"b\": 2}");

    assertThat(invalid.getMessage().length()).isLessThanOrEqualTo(StructuredAnswer.MESSAGE_CHARS);
    assertThat(invalid.getMessage()).contains("Answer: {\"a\": 1, \"b\": 2}");
    assertThat(invalid.reason()).doesNotContain("Answer: ").doesNotContain("{\"a\": 1");
  }

  private static StructuredAnswer.InvalidAnswer catchInvalid(StructuredAnswer format,
      String answer) {
    try {
      format.parse(answer);
    } catch (StructuredAnswer.InvalidAnswer e) {
      return e;
    }
    throw new AssertionError("no InvalidAnswer for " + answer);
  }

  @Test
  public void anAnswerThatDoesNotMatchNamesWhatIsWrong() {
    assertThatThrownBy(() -> json(SCHEMA).parse(
        "{\"decision\": \"maybe\", \"items\": [{\"amount\": -1}, {}]}"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class)
        .hasMessageContaining("does not match the JSON Schema")
        .hasMessageContaining("#/decision: ")
        .hasMessageContaining("#/items/0/amount: -1 is lower than minimum 0")
        .hasMessageContaining("#/items/1: required properties are missing: amount")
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

  /** A schema may allow an array at the root; the validator takes it, whatever a provider does. */
  @Test
  public void aSchemaForAnArrayTakesAnArray() throws Exception {
    assertThat(json("{\"type\": \"array\"}").parse("[1, 2]")).isEqualTo(Arrays.asList(1, 2));
  }

  @Test
  public void aLongAnswerIsCutInTheMessage() {
    StringBuilder answer = new StringBuilder("no json ");
    while (answer.length() < 1000) {
      answer.append("blah ");
    }

    assertThatThrownBy(() -> json(SCHEMA).parse(answer.toString()))
        .hasMessageContaining("... (" + answer.toString().trim().length() + " characters)");
  }
}
