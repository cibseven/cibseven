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
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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

  /** The Markdown code fence some models put around the answer despite being told not to. */
  private static final String FENCE = "```";

  /**
   * The language tag after an opening fence, such as {@code json}: followed by white space or by
   * the JSON itself. Without backtracking over the answer, however long it is.
   */
  private static final Pattern FENCE_TAG = Pattern.compile("[ \\t]*+[a-zA-Z][\\w-]*+(?=[\\s\\[{])");

  /** How much of a bad answer goes into a message: enough to recognise it, not the whole text. */
  static final int ANSWER_EXCERPT_CHARS = 200;

  /** How many of the schema's complaints a message names. */
  private static final int ERRORS_SHOWN = 5;

  /** How long one complaint may be in a message; a long enum or path is cut. */
  private static final int ERROR_CHARS = 200;

  /**
   * How long a message may be at most. It may go to a String variable (an error boundary event's
   * {@code errorMessageVariable}), which holds 2000 characters on Oracle and 4000 bytes on DB2,
   * 1333 characters of three bytes each in UTF-8.
   */
  static final int MESSAGE_CHARS = 1300;

  /** What a cut text ends with. */
  private static final String CUT_MARK = "...";

  /**
   * Reads the schema and the answer. A key given twice is no JSON the schema can check: json-sKema
   * refuses it, and so does this, rather than keep one of the two values.
   */
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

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

  /** The schema as the model gets it: without {@code $schema}, which some providers refuse. */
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
    if (dialect != null) {
      if (!DIALECT.equals(dialect.asText().replaceAll("#$", ""))) {
        throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
            + "' names the dialect " + dialect + ": only JSON Schema draft 2020-12 is supported."
            + " Leave '$schema' out, or name " + DIALECT + ".");
      }
      // json-sKema knows the dialect without the empty fragment only.
      ((ObjectNode) schemaNode).put("$schema", DIALECT);
    }
    Schema schema;
    try {
      // References are resolved here, so a schema that cannot be used fails now, not at the
      // first answer.
      schema = new SchemaLoader(new JsonParser(schemaNode.toString()).parse(),
          new SchemaLoaderConfig(META_SCHEMAS_ONLY)).load();
    } catch (RuntimeException e) {
      throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
          + "' cannot be used as a JSON Schema: " + e.getMessage(), e);
    }
    try {
      // A $ref that leads back to itself without a step into the answer (a to b to a) is loaded,
      // and checking any value with it never ends: json-sKema runs out of stack.
      Validator.forSchema(schema).validate(new JsonParser("null").parse());
    } catch (StackOverflowError e) {
      throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
          + "' cannot be used as a JSON Schema: a $ref leads back to itself.");
    } catch (RuntimeException e) {
      throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
          + "' cannot be used as a JSON Schema: " + e.getMessage(), e);
    }
    ObjectNode forModel = ((ObjectNode) schemaNode).deepCopy();
    forModel.remove("$schema");
    return new StructuredAnswer(forModel.toString(), schema);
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
   * {@code Boolean}, or a number, nested as in the JSON. A whole number is an {@code Integer}, a
   * {@code Long} or a {@code BigInteger}, as large as it is; one with a fraction or an exponent a
   * {@code Double}. A Markdown code fence around the whole answer is left out.
   *
   * @throws InvalidAnswer when the answer is no JSON, JSON {@code null}, holds a number too large
   *     for a {@code Double}, or does not match the schema
   */
  Object parse(String answer) throws InvalidAnswer {
    if (answer == null || answer.trim().isEmpty()) {
      throw new InvalidAnswer("The agent gave no answer, where JSON was asked for.", null, null);
    }
    String json = answer.trim();
    json = unfenced(json);
    JsonNode node;
    try {
      node = JSON.readTree(json);
    } catch (JsonProcessingException e) {
      // Where only, for the log: Jackson's message quotes the answer.
      JsonLocation at = e.getLocation();
      String reason = "The agent's answer is not valid JSON"
          + ((at == null) ? "" : " (line " + at.getLineNr() + ", column " + at.getColumnNr() + ")")
          + ".";
      throw new InvalidAnswer(reason,
          "The agent's answer is not valid JSON (" + e.getOriginalMessage() + ").", answer);
    }
    if (node == null || node.isMissingNode()) {
      throw new InvalidAnswer("The agent's answer holds no JSON.", null, answer);
    }
    if (node.isNull()) {
      // Null gives the process nothing to read, and cannot be told from no answer in JSON at all.
      throw new InvalidAnswer("The agent answered JSON null, where JSON matching the schema was"
          + " asked for.", null, null);
    }
    String outOfRange = nonFiniteNumberAt(node, "#");
    if (outOfRange != null) {
      // Read as an infinite Double, which no JSON can hold when the process writes it back.
      throw new InvalidAnswer("The agent's answer holds a number too large to be read, at "
          + cut(outOfRange, ERROR_CHARS) + ".", null, answer);
    }
    ValidationFailure failure;
    try {
      failure = Validator.forSchema(schema).validate(new JsonParser(json).parse());
    } catch (StackOverflowError e) {
      // A $ref that leads back to itself once the check steps into the answer, or an answer
      // nested deeper than the thread's stack lets the check follow.
      throw new InvalidAnswer("The agent's answer cannot be checked against the JSON Schema:"
          + " a $ref leads back to itself, or the answer is nested too deeply.", null, answer);
    } catch (RuntimeException e) {
      // JSON that Jackson read and json-sKema does not; not expected, but no incident either.
      throw new InvalidAnswer("The agent's answer cannot be checked against the JSON Schema ("
          + e.getClass().getSimpleName() + ").",
          "The agent's answer cannot be checked against the JSON Schema (" + e.getMessage() + ").",
          answer);
    }
    if (failure != null) {
      List<ValidationFailure> leaves = new ArrayList<ValidationFailure>();
      collectLeaves(failure, leaves);
      String head = "The agent's answer does not match the JSON Schema:";
      StringBuilder reason = new StringBuilder(head);
      StringBuilder details = new StringBuilder(head);
      for (int i = 0; i < leaves.size(); i++) {
        if (i == ERRORS_SHOWN) {
          String more = " (and " + (leaves.size() - i) + " more)";
          reason.append(more);
          details.append(more);
          break;
        }
        ValidationFailure leaf = leaves.get(i);
        String where = String.valueOf(leaf.getInstance().getLocation().getPointer());
        String separator = (i == 0) ? " " : "; ";
        // The keyword only for the log; the message names the values, which may be process data.
        reason.append(separator)
            .append(cut(where + ": " + leaf.getKeyword().getValue(), ERROR_CHARS));
        details.append(separator).append(cut(where + ": " + leaf.getMessage(), ERROR_CHARS));
      }
      throw new InvalidAnswer(reason.append('.').toString(), details.append('.').toString(),
          answer);
    }
    return JSON.convertValue(node, Object.class);
  }

  /**
   * The answer without a code fence around the whole of it: with or without a language tag, on
   * lines of its own (LF or CRLF) or on the line of the JSON, even right after the tag.
   */
  static String unfenced(String answer) {
    if (answer.length() < 2 * FENCE.length() || !answer.startsWith(FENCE)
        || !answer.endsWith(FENCE)) {
      return answer;
    }
    String inner = answer.substring(FENCE.length(), answer.length() - FENCE.length());
    Matcher tag = FENCE_TAG.matcher(inner);
    return (tag.lookingAt() ? inner.substring(tag.end()) : inner).trim();
  }

  /** The failures that have no causes of their own: what is wrong, each where in the answer. */
  private static void collectLeaves(ValidationFailure failure, List<ValidationFailure> leaves) {
    if (failure.getCauses().isEmpty()) {
      leaves.add(failure);
      return;
    }
    for (ValidationFailure cause : failure.getCauses()) {
      collectLeaves(cause, leaves);
    }
  }

  /**
   * Where the answer holds a number Jackson reads as an infinite {@code Double} (such as
   * {@code 1e999}), as a JSON pointer, or null. As deep as Jackson reads, 1000 levels.
   */
  private static String nonFiniteNumberAt(JsonNode node, String pointer) {
    if (node.isFloatingPointNumber()) {
      return Double.isFinite(node.doubleValue()) ? null : pointer;
    }
    if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        String at = nonFiniteNumberAt(node.get(i), pointer + "/" + i);
        if (at != null) {
          return at;
        }
      }
    } else if (node.isObject()) {
      for (Iterator<Map.Entry<String, JsonNode>> fields = node.fields(); fields.hasNext();) {
        Map.Entry<String, JsonNode> field = fields.next();
        String key = field.getKey().replace("~", "~0").replace("/", "~1");
        String at = nonFiniteNumberAt(field.getValue(), pointer + "/" + key);
        if (at != null) {
          return at;
        }
      }
    }
    return null;
  }

  /** The start of an answer, for a message. */
  static String excerpt(String answer) {
    String flat = answer.trim();
    return (flat.length() <= ANSWER_EXCERPT_CHARS)
        ? flat
        : flat.substring(0, cutPoint(flat, ANSWER_EXCERPT_CHARS)) + CUT_MARK + " ("
            + flat.length() + " characters)";
  }

  /** The text, or its start and {@value #CUT_MARK}, {@code chars} long at most. */
  static String cut(String text, int chars) {
    if (text.length() <= chars) {
      return text;
    }
    return text.substring(0, cutPoint(text, Math.max(0, chars - CUT_MARK.length()))) + CUT_MARK;
  }

  /** Where to cut a text to {@code chars} at most, not between the two halves of a surrogate pair. */
  private static int cutPoint(String text, int chars) {
    return (chars > 0 && Character.isHighSurrogate(text.charAt(chars - 1))) ? chars - 1 : chars;
  }

  /**
   * An answer that is no JSON, or none that matches the schema. The message says what is wrong,
   * with the values the schema complains of, and shows the start of the answer, both of which may
   * be process data. The reason says it without them, for the log.
   */
  static final class InvalidAnswer extends Exception {

    private static final long serialVersionUID = 1L;

    private static final String ANSWER = " Answer: ";

    private final String reason;

    /**
     * @param reason what is wrong, without values of the answer
     * @param details what is wrong with the values, or null when the reason says it all
     * @param answer the answer, for an excerpt, or null for none
     */
    InvalidAnswer(String reason, String details, String answer) {
      super(message((details == null) ? reason : details, answer));
      this.reason = cut(reason, MESSAGE_CHARS);
    }

    private static String message(String details, String answer) {
      if (answer == null) {
        return cut(details, MESSAGE_CHARS);
      }
      // The excerpt is kept whole: the details are cut to the room it leaves.
      String tail = ANSWER + excerpt(answer);
      return cut(details, MESSAGE_CHARS - tail.length()) + tail;
    }

    /** What is wrong, without the answer and its values. */
    String reason() {
      return reason;
    }
  }
}
