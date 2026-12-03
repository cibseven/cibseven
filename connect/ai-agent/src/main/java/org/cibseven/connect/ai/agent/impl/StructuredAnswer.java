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

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.Error;
import com.networknt.schema.ExecutionConfig;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaException;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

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
 * The format the agent answers in (CIB7-2170): text, as always, or JSON, optionally checked
 * against a JSON Schema.
 *
 * <p>Read from the request once, before the model is asked, so a format or schema that cannot be
 * used fails the activity rather than a model call later. For JSON the format goes to the model
 * with every call of the invocation ({@link #applyTo}), and the final answer is parsed and checked
 * ({@link #parse}).
 *
 * <p>The schema is checked by the networknt validator, on the dialect the schema names in
 * {@code $schema}, else draft 2020-12. It loads nothing from elsewhere: a {@code $ref} reaches
 * the schema itself and the dialects' meta-schemas, not the network nor the class path.
 */
final class StructuredAnswer {

  /** The answer is text, as without the parameter. */
  static final StructuredAnswer TEXT = new StructuredAnswer(null, null, null);

  /** What OpenAI accepts as the name of a response schema. */
  private static final Pattern SCHEMA_NAME = Pattern.compile("[a-zA-Z0-9_-]{1,64}");

  /** A Markdown code fence around the whole answer, which some models add despite being told. */
  private static final Pattern FENCED =
      Pattern.compile("^```[a-zA-Z]*\\s*\\n(.*)\\n\\s*```$", Pattern.DOTALL);

  /** How much of a bad answer goes into a message: enough to recognise it, not the whole text. */
  static final int ANSWER_EXCERPT_CHARS = 200;

  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  /** The meta-schemas of the dialects, the only documents a schema may load. */
  private static final SchemaRegistry SCHEMAS = SchemaRegistry.withDefaultDialect(
      SpecificationVersion.DRAFT_2020_12,
      builder -> builder.schemaLoader(loader -> loader.allow(iri -> {
        String location = String.valueOf(iri);
        return location.startsWith("https://json-schema.org/")
            || location.startsWith("http://json-schema.org/");
      })));

  private static final ExecutionConfig MESSAGES_IN_ENGLISH =
      ExecutionConfig.builder().locale(Locale.ENGLISH).build();

  private final String schemaText;
  private final String schemaName;
  private final Schema schema;

  private StructuredAnswer(String schemaText, String schemaName, Schema schema) {
    this.schemaText = schemaText;
    this.schemaName = schemaName;
    this.schema = schema;
  }

  /**
   * The format the request asks for.
   *
   * @throws AgentConnectorException for an unknown format, a schema that is no JSON object or no
   *     schema the validator can read, a schema name OpenAI would refuse, or a schema without JSON
   */
  static StructuredAnswer of(AgentRequest request) {
    String format = request.getResponseFormat();
    String schemaText = request.getResponseSchema();
    boolean hasSchema = schemaText != null && !schemaText.trim().isEmpty();
    if (AgentConnectorConstants.RESPONSE_FORMAT_TEXT.equals(format)) {
      if (hasSchema) {
        throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
            + "' is set, but '" + AgentConnector.PARAM_NAME_RESPONSE_FORMAT + "' is '"
            + format + "'. Set '" + AgentConnector.PARAM_NAME_RESPONSE_FORMAT + "' to '"
            + AgentConnectorConstants.RESPONSE_FORMAT_JSON + "' to have the answer checked"
            + " against the schema.");
      }
      return TEXT;
    }
    if (!AgentConnectorConstants.RESPONSE_FORMAT_JSON.equals(format)) {
      throw new AgentConnectorException("Unknown " + AgentConnector.PARAM_NAME_RESPONSE_FORMAT
          + " '" + format + "'. Allowed: '" + AgentConnectorConstants.RESPONSE_FORMAT_TEXT
          + "' (the default) or '" + AgentConnectorConstants.RESPONSE_FORMAT_JSON + "'.");
    }
    String name = request.getResponseSchemaName();
    if (!SCHEMA_NAME.matcher(name).matches()) {
      throw new AgentConnectorException("Invalid " + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA_NAME
          + " '" + name + "': allowed are 1 to 64 characters of [a-zA-Z0-9_-].");
    }
    if (!hasSchema) {
      return new StructuredAnswer(null, name, null);
    }
    JsonNode schemaNode;
    try {
      schemaNode = JSON.readTree(schemaText);
    } catch (JsonProcessingException e) {
      throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
          + "' is not valid JSON: " + e.getOriginalMessage(), e);
    }
    if (schemaNode == null || !schemaNode.isObject()) {
      // OpenAI takes an object only, and a boolean schema says nothing about the answer.
      throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
          + "' must be a JSON object, a JSON Schema.");
    }
    Schema schema;
    try {
      schema = SCHEMAS.getSchema(schemaNode);
      // References resolve on first use; a schema that cannot be used fails here, not at the
      // first answer.
      schema.initializeValidators();
    } catch (SchemaException | IllegalArgumentException e) {
      throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
          + "' cannot be used as a JSON Schema: " + e.getMessage(), e);
    }
    return new StructuredAnswer(schemaNode.toString(), name, schema);
  }

  boolean isJson() {
    return this != TEXT;
  }

  /**
   * Asks the model for JSON on every call of the invocation, after tool results as well: with the
   * schema as the provider's structured output where there is one, else as a JSON object.
   * Not strict: OpenAI's strict mode refuses a schema that does not list every property as required
   * and forbid all others, so the answer is checked here instead.
   */
  ChatRequest applyTo(ChatRequest request) {
    if (!isJson()) {
      return request;
    }
    ResponseFormat format = (schemaText == null)
        ? ResponseFormat.JSON
        : ResponseFormat.builder()
            .type(ResponseFormatType.JSON)
            .jsonSchema(JsonSchema.builder()
                .name(schemaName)
                .rootElement(JsonRawSchema.from(schemaText))
                .build())
            .build();
    ChatRequestParameters parameters = request.parameters().overrideWith(
        ChatRequestParameters.builder().responseFormat(format).build());
    return request.toBuilder().parameters(parameters).build();
  }

  /**
   * What the system prompt says about the format. OpenAI refuses a request for a JSON object
   * whose messages do not mention JSON, and an endpoint that ignores the response format learns
   * the schema from here. Appended after templating, so braces in the schema stay as they are.
   */
  String instruction() {
    if (!isJson()) {
      return "";
    }
    StringBuilder text = new StringBuilder("Give your final answer as JSON only, without any"
        + " text or Markdown around it.");
    if (schemaText != null) {
      text.append(" It must match this JSON Schema:\n").append(schemaText);
    }
    return text.toString();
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
    java.util.regex.Matcher fenced = FENCED.matcher(json);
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
    if (schema != null) {
      List<Error> errors = schema.validate(node,
          context -> context.setExecutionConfig(MESSAGES_IN_ENGLISH));
      if (!errors.isEmpty()) {
        StringBuilder message = new StringBuilder("The agent's answer does not match the JSON"
            + " Schema '" + schemaName + "':");
        int shown = 0;
        for (Error error : errors) {
          if (shown == 5) {
            message.append(" (and ").append(errors.size() - shown).append(" more)");
            break;
          }
          message.append(shown == 0 ? " " : "; ").append(error.toString());
          shown++;
        }
        throw new InvalidAnswer(message.append(". Answer: ").append(excerpt(answer)).toString());
      }
    }
    return JSON.convertValue(node, Object.class);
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
