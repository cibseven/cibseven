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

import java.io.InputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.erosb.jsonsKema.JsonParser;
import com.github.erosb.jsonsKema.PrepopulatedSchemaClient;
import com.github.erosb.jsonsKema.Schema;
import com.github.erosb.jsonsKema.SchemaClient;
import com.github.erosb.jsonsKema.SchemaLoader;
import com.github.erosb.jsonsKema.SchemaLoaderConfig;
import com.github.erosb.jsonsKema.ValidationFailure;
import com.github.erosb.jsonsKema.Validator;

import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.JsonRawSchema;
import dev.langchain4j.model.chat.request.json.JsonSchema;

import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.ai.agent.AgentConnectorConstants;
import org.cibseven.connect.ai.agent.AgentRequest;

/**
 * The format the agent answers in (CIB7-2170): text, as always, or, with a {@code responseSchema},
 * JSON checked against that schema.
 *
 * <p>Read from the request once, before the model is asked, so a schema that cannot be used fails
 * the activity rather than a model call later. With a schema it goes to the model with every call
 * of the invocation ({@link #applyTo}), and the final answer is parsed and checked
 * ({@link #parse}). JSON comes with a schema only: Anthropic and Bedrock take no JSON format
 * without one, and an answer without one gives the process no fields it can rely on.
 *
 * <p>The schema is checked by json-sKema, on JSON Schema draft 2020-12, the only dialect it knows.
 * It needs no Jackson, so it cannot clash with another module's validator on another Jackson. It
 * loads nothing from elsewhere: a {@code $ref} reaches the schema itself and the meta-schemas
 * json-sKema ships, not the network, the class path nor a file. Its own default client would
 * load all three.
 */
final class StructuredAnswer {

  /** The answer is text, as without the parameter. */
  static final StructuredAnswer TEXT = new StructuredAnswer(null, null);

  /** A Markdown code fence around the whole answer, which some models add despite being told. */
  private static final Pattern FENCED =
      Pattern.compile("^```[a-zA-Z]*\\s*\\n(.*)\\n\\s*```$", Pattern.DOTALL);

  /** How much of a bad answer goes into a message: enough to recognise it, not the whole text. */
  static final int ANSWER_EXCERPT_CHARS = 200;

  /** How many of the schema's complaints a message names. */
  private static final int ERRORS_SHOWN = 5;

  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  /** The dialect json-sKema checks; a schema may name it in {@code $schema}, or no dialect. */
  static final String DIALECT = "https://json-schema.org/draft/2020-12/schema";

  /** Loads nothing: a document the schema refers to that is not a meta-schema is refused. */
  private static final SchemaClient LOADS_NOTHING = new SchemaClient() {
    @Override
    public InputStream get(URI uri) {
      throw new IllegalArgumentException("a $ref to another document is not loaded: " + uri);
    }
  };

  /** The meta-schemas of draft 2020-12, which json-sKema ships, the only documents it may read. */
  private static final SchemaClient META_SCHEMAS_ONLY =
      new PrepopulatedSchemaClient(LOADS_NOTHING, Collections.<URI, String>emptyMap());

  private final String schemaText;
  private final Schema schema;

  private StructuredAnswer(String schemaText, Schema schema) {
    this.schemaText = schemaText;
    this.schema = schema;
  }

  /**
   * The format the request asks for: text without a schema, JSON with one.
   *
   * @throws AgentConnectorException for a schema that is no JSON object, or no schema the
   *     validator can read
   */
  static StructuredAnswer of(AgentRequest request) {
    String schemaText = request.getResponseSchema();
    if (schemaText == null || schemaText.trim().isEmpty()) {
      return TEXT;
    }
    JsonNode schemaNode;
    try {
      schemaNode = JSON.readTree(schemaText);
    } catch (JsonProcessingException e) {
      throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
          + "' is not valid JSON: " + e.getOriginalMessage(), e);
    }
    if (schemaNode == null || !schemaNode.isObject()) {
      // The providers take an object only, and a boolean schema says nothing about the answer.
      throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
          + "' must be a JSON object, a JSON Schema.");
    }
    JsonNode dialect = schemaNode.get("$schema");
    if (dialect != null && !DIALECT.equals(dialect.asText().replaceAll("#$", ""))) {
      throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
          + "' names the dialect " + dialect + ": only JSON Schema draft 2020-12 is supported."
          + " Leave '$schema' out, or name " + DIALECT + ".");
    }
    String text = schemaNode.toString();
    Schema schema;
    try {
      // References are resolved here, so a schema that cannot be used fails now, not at the
      // first answer.
      schema = new SchemaLoader(new JsonParser(text).parse(),
          new SchemaLoaderConfig(META_SCHEMAS_ONLY)).load();
    } catch (RuntimeException e) {
      throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
          + "' cannot be used as a JSON Schema: " + e.getMessage(), e);
    }
    return new StructuredAnswer(text, schema);
  }

  boolean isJson() {
    return this != TEXT;
  }

  /**
   * Asks the model for JSON on every call of the invocation, after tool results as well: the schema
   * as the provider's structured output. Not strict: OpenAI's strict mode refuses a schema that
   * does not list every property as required and forbid all others, so the answer is checked here
   * instead.
   */
  ChatRequest applyTo(ChatRequest request) {
    if (!isJson()) {
      return request;
    }
    ResponseFormat format = ResponseFormat.builder()
        .type(ResponseFormatType.JSON)
        .jsonSchema(JsonSchema.builder()
            .name(AgentConnectorConstants.RESPONSE_SCHEMA_NAME)
            .rootElement(JsonRawSchema.from(schemaText))
            .build())
        .build();
    ChatRequestParameters parameters = request.parameters().overrideWith(
        ChatRequestParameters.builder().responseFormat(format).build());
    return request.toBuilder().parameters(parameters).build();
  }

  /**
   * What the system prompt says about the format: an endpoint that ignores the response format
   * learns the schema from here. Appended after templating, so braces in the schema stay as they
   * are.
   */
  String instruction() {
    if (!isJson()) {
      return "";
    }
    return "Give your final answer as JSON only, without any text or Markdown around it. It must"
        + " match this JSON Schema:\n" + schemaText;
  }

  /**
   * The answer as a value the process can read: {@code Map}, {@code List}, {@code String},
   * number, {@code Boolean} or {@code null}, nested as in the JSON. A Markdown code fence around
   * the whole answer is left out.
   *
   * @throws InvalidAnswer when the answer is no JSON, or does not match the schema
   */
  Object parse(String answer) throws InvalidAnswer {
    if (answer == null || answer.trim().isEmpty()) {
      throw new InvalidAnswer("The agent gave no answer, where JSON was asked for.");
    }
    String json = answer.trim();
    Matcher fenced = FENCED.matcher(json);
    if (fenced.matches()) {
      json = fenced.group(1).trim();
    }
    JsonNode node;
    try {
      node = JSON.readTree(json);
    } catch (JsonProcessingException e) {
      throw new InvalidAnswer("The agent's answer is not valid JSON (" + e.getOriginalMessage()
          + "): " + excerpt(answer));
    }
    ValidationFailure failure;
    try {
      failure = Validator.forSchema(schema).validate(new JsonParser(json).parse());
    } catch (RuntimeException e) {
      // JSON that Jackson read and json-sKema does not; not expected, but no incident either.
      throw new InvalidAnswer("The agent's answer cannot be checked against the JSON Schema ("
          + e.getMessage() + "): " + excerpt(answer));
    }
    if (failure != null) {
      List<String> errors = new ArrayList<String>();
      collectErrors(failure, errors);
      StringBuilder message = new StringBuilder(
          "The agent's answer does not match the JSON Schema:");
      for (int i = 0; i < errors.size(); i++) {
        if (i == ERRORS_SHOWN) {
          message.append(" (and ").append(errors.size() - i).append(" more)");
          break;
        }
        message.append(i == 0 ? " " : "; ").append(errors.get(i));
      }
      throw new InvalidAnswer(message.append(". Answer: ").append(excerpt(answer)).toString());
    }
    return JSON.convertValue(node, Object.class);
  }

  /**
   * What is wrong, each where in the answer: the failures that have no causes of their own, as
   * {@code #/items/0/amount: -1 is lower than minimum 0}.
   */
  private static void collectErrors(ValidationFailure failure, List<String> errors) {
    if (failure.getCauses().isEmpty()) {
      errors.add(failure.getInstance().getLocation().getPointer() + ": " + failure.getMessage());
      return;
    }
    for (ValidationFailure cause : failure.getCauses()) {
      collectErrors(cause, errors);
    }
  }

  /** The start of an answer, for a message. */
  static String excerpt(String answer) {
    String flat = answer.trim();
    return (flat.length() <= ANSWER_EXCERPT_CHARS)
        ? flat
        : flat.substring(0, ANSWER_EXCERPT_CHARS) + "... (" + flat.length() + " characters)";
  }

  /** An answer that is no JSON, or none that matches the schema; the message says which. */
  static final class InvalidAnswer extends Exception {

    private static final long serialVersionUID = 1L;

    InvalidAnswer(String message) {
      super(message);
    }
  }
}
