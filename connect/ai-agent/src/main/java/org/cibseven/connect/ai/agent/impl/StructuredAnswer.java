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

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.erosb.jsonsKema.FormatValidationPolicy;
import com.github.erosb.jsonsKema.JsonParser;
import com.github.erosb.jsonsKema.PrepopulatedSchemaClient;
import com.github.erosb.jsonsKema.Schema;
import com.github.erosb.jsonsKema.SchemaClient;
import com.github.erosb.jsonsKema.SchemaLoader;
import com.github.erosb.jsonsKema.SchemaLoaderConfig;
import com.github.erosb.jsonsKema.ValidationFailure;
import com.github.erosb.jsonsKema.Validator;
import com.github.erosb.jsonsKema.ValidatorConfig;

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
  static final StructuredAnswer TEXT =
      new StructuredAnswer(null, null, Collections.<BigDecimal>emptyList());

  /**
   * How long the Markdown code fence some models put around the answer despite being told not to
   * is at least: three backticks or three tildes, or more of them.
   */
  private static final int FENCE = 3;

  /**
   * The language tag after an opening fence, such as {@code json}: followed by white space or by
   * the JSON itself. Not a JSON literal, which may be the whole answer. Without backtracking over
   * the answer, however long it is.
   */
  private static final Pattern FENCE_TAG = Pattern.compile(
      "[ \\t]*+(?!(?:true|false|null)(?![\\w-]))[a-zA-Z][\\w-]*+(?=[\\s\\[{\"])");

  /** How much of a bad answer goes into a message: enough to recognise it, not the whole text. */
  static final int ANSWER_EXCERPT_CHARS = 200;

  /**
   * {@code format} (date, email, uuid, ...) is checked whether or not the schema names its
   * dialect. json-sKema's default checks it only without {@code $schema}: the 2020-12
   * meta-schema makes it an annotation.
   */
  private static final ValidatorConfig CHECKS = new ValidatorConfig(FormatValidationPolicy.ALWAYS);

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
   * Reads the schema. A key given twice is no JSON the schema can check: json-sKema
   * refuses it, and so does this, rather than keep one of the two values. A number with a
   * fraction is read with all its digits, trailing zeros included, not as a {@code double}: the
   * model gets it so, and {@link #bounds(JsonNode, List)} needs it so.
   */
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
      .configure(com.fasterxml.jackson.databind.cfg.JsonNodeFeature
          .STRIP_TRAILING_BIGDECIMAL_ZEROES, false)
      .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

  /**
   * How deep an answer may be nested. The process stores it Java-serialized, which recurses per
   * level: a thread's stack holds that for a hundred levels, not for the thousand Jackson reads.
   */
  static final int ANSWER_DEPTH = 100;

  /**
   * Reads the answer as {@link #JSON} reads the schema, but a number with a fraction as a
   * {@code Double}, which the process can store, as deep as {@link #ANSWER_DEPTH}, and its
   * first value only: {@link #read} checks what follows it, prose as well as a second value, and
   * says where. {@code FAIL_ON_TRAILING_TOKENS} would put Jackson's words in its place.
   */
  private static final ObjectMapper ANSWER_JSON = new ObjectMapper(JsonFactory.builder()
      .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(ANSWER_DEPTH).build())
      .build())
      .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

  /** Reads the answer as {@link #ANSWER_JSON} does, but numbers with a fraction as written. */
  private static final ObjectMapper EXACT_JSON = ANSWER_JSON.copy()
      .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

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

  /**
   * The draft 2020-12 meta-schema, which json-sKema ships, loaded once. json-sKema loads a schema
   * that breaks it in a way it does not trip over itself, such as {@code "type": "strnig"}; every
   * answer would then be invalid, where the schema is.
   */
  private static final class MetaSchema {
    static final Schema SCHEMA = new SchemaLoader(
        new JsonParser("{\"$ref\": \"" + DIALECT + "\"}").parse(),
        new SchemaLoaderConfig(META_SCHEMAS_ONLY)).load();
  }

  /** The keywords json-sKema reads as an {@code int}: a count or a length. */
  private static final List<String> COUNTS = java.util.Arrays.asList("minLength", "maxLength",
      "minItems", "maxItems", "minProperties", "maxProperties", "minContains", "maxContains");

  /** The keywords whose value is a schema, as the draft 2020-12 meta-schema checks them. */
  private static final List<String> ONE_SCHEMA = java.util.Arrays.asList("items", "contains",
      "additionalProperties", "propertyNames", "unevaluatedItems", "unevaluatedProperties", "not",
      "if", "then", "else", "contentSchema");

  /** The keywords whose value is a list of schemas. */
  private static final List<String> SCHEMA_LIST =
      java.util.Arrays.asList("allOf", "anyOf", "oneOf", "prefixItems");

  /** The keywords whose value maps names to schemas. */
  private static final List<String> SCHEMA_MAP = java.util.Arrays.asList("properties",
      "patternProperties", "$defs", "definitions", "dependentSchemas", "dependencies");

  /** The keywords json-sKema compares as doubles. */
  private static final List<String> BOUNDS =
      java.util.Arrays.asList("minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum");

  /** The schema as the model gets it: without {@code $schema}, which some providers refuse. */
  private final String schemaText;
  private final Schema schema;

  /** The schema's bounds, as written: see {@link #bounds(JsonNode, List)}. */
  private final List<BigDecimal> bounds;

  /** The {@link #bounds} as json-sKema compares them, as doubles. */
  private final double[] boundDoubles;

  private StructuredAnswer(String schemaText, Schema schema, List<BigDecimal> bounds) {
    this.schemaText = schemaText;
    this.schema = schema;
    this.bounds = bounds;
    this.boundDoubles = new double[bounds.size()];
    for (int i = 0; i < boundDoubles.length; i++) {
      boundDoubles[i] = bounds.get(i).doubleValue();
    }
  }

  /**
   * The format the request asks for: text without a schema, JSON with one.
   *
   * @throws AgentConnectorException for a schema that is no JSON object, breaks the rules of
   *     draft 2020-12, or is no schema the validator can read
   */
  static StructuredAnswer of(AgentRequest request) {
    String schemaText = request.getResponseSchema();
    if (schemaText == null || schemaText.trim().isEmpty()) {
      return TEXT;
    }
    JsonNode schemaNode;
    try {
      schemaNode = JSON.readTree(schemaText);
    } catch (NumberFormatException e) {
      // Read with all its digits: an exponent beyond what a BigDecimal holds, such as
      // 1e-2147483649. Jackson throws it as it is, or wrapped.
      throw schemaNumber(e);
    } catch (JsonProcessingException e) {
      if (e.getCause() instanceof NumberFormatException) {
        throw schemaNumber(e.getCause());
      }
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
    Schema schema = null;
    // The meta-schema reaches one place by several ways: each complaint once.
    java.util.Set<String> complaints = new java.util.LinkedHashSet<String>();
    try {
      // json-sKema gets the counts as integers it can hold; the model the schema as written.
      ObjectNode forValidator = ((ObjectNode) schemaNode).deepCopy();
      countsAsInts(forValidator, "#");
      List<String> refs = new ArrayList<String>();
      JsonNode rootId = forValidator.get("$id");
      java.net.URI rootUri = rootId != null && rootId.isTextual()
          ? resolve(java.net.URI.create(LOADER_BASE), rootId.asText())
          : java.net.URI.create(LOADER_BASE);
      // Each resource of the schema, by its URI: a $ref may name any of them.
      Map<java.net.URI, String> resources = new java.util.HashMap<java.net.URI, String>();
      if (rootUri != null) {
        resources.put(rootUri, "#");
      }
      // Those json-sKema takes for schemas first: an $id in data, such as examples, it does not
      // register, and one there must not hide them.
      resources(forValidator, "#", rootUri, resources, true);
      resources(forValidator, "#", rootUri, resources, false);
      collectRefs(forValidator, "#", "#", rootUri, resources, refs);
      // A $ref into a keyword the meta-schema does not know, such as OpenAPI's
      // #/components/schemas/A, makes a schema of what it reaches: checked by the meta-schema as
      // well. A JSON pointer only, from the root of the resource the $ref is in: a schema reached
      // by $anchor is not, nor one under a base json-sKema resolves otherwise (such as a URN);
      // its counts are checked all the same, a misspelt type there makes every answer invalid.
      List<String> targets = new ArrayList<String>();
      java.util.Set<String> seen = new java.util.HashSet<String>();
      for (int r = 0; r < refs.size(); r++) {
        Place place;
        try {
          place = place(forValidator, refs.get(r), rootUri);
        } catch (IllegalArgumentException e) {
          // No JSON pointer: left for the loader to refuse.
          continue;
        }
        if (place.node.isObject() && seen.add(place.pointer)) {
          collectRefs(place.node, place.pointer, place.resource, place.uri, resources, refs);
          targets.add(place.pointer);
        }
      }
      // Written again for json-sKema, 10e2147483647 becomes 1.0E+2147483648: an exponent its
      // parser cannot read. Counts are integers by now.
      String huge = numberAt(forValidator, "#", n -> n.isBigDecimal()
          && (long) n.decimalValue().precision() - n.decimalValue().scale() - 1
              > Integer.MAX_VALUE);
      if (huge != null) {
        throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
            + "' holds a number that cannot be read: the one at " + huge
            + " has an exponent too large.");
      }
      String text = forValidator.toString();
      // A schema the meta-schema refuses, such as a misspelt type, would make every answer
      // invalid: a fault of the activity, not of the model. The meta-schema's formats are not
      // checked; json-sKema says no more about them than the loader does.
      complain(metaCheck(text), "#", complaints);
      for (String target : targets) {
        complain(metaCheck(forValidator.at(target.substring(1)).toString()), target, complaints);
      }
      if (complaints.isEmpty()) {
        // References are resolved here, so a schema that cannot be used fails now, not at the
        // first answer.
        schema = new SchemaLoader(new JsonParser(text).parse(),
            new SchemaLoaderConfig(META_SCHEMAS_ONLY)).load();
        // A $ref that leads back to itself without a step into the answer (a to b to a) is
        // loaded, and checking any value with it never ends: json-sKema runs out of stack.
        Validator.create(schema, CHECKS).validate(new JsonParser("null").parse());
      }
    } catch (StackOverflowError | IllegalStateException e) {
      if (!ranOutOfStack(e)) {
        throw unusableSchema(e);
      }
      // Loading recurses per level of the schema as well, so a very deep one runs out too.
      throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
          + "' cannot be used as a JSON Schema: it is nested too deeply, or a $ref leads back to"
          + " itself.", e);
    } catch (AgentConnectorException e) {
      // A count json-sKema cannot hold, named as such.
      throw e;
    } catch (Exception e) {
      // A RuntimeException, or a checked exception json-sKema does not declare, as Kotlin may:
      // a URISyntaxException for a $ref with a space or a '|' in it.
      throw unusableSchema(e);
    } catch (Error e) {
      // json-sKema throws a plain Error for a schema it cannot read, such as a $ref to an anchor
      // that is not there; any other Error is the JVM's and goes on.
      if (e.getClass() != Error.class) {
        throw e;
      }
      throw unusableSchema(e);
    }
    if (!complaints.isEmpty()) {
      // The schema is configuration, not process data: what is wrong, and where, may be named.
      StringBuilder message = new StringBuilder("'")
          .append(AgentConnector.PARAM_NAME_RESPONSE_SCHEMA)
          .append("' cannot be used as a JSON Schema, it breaks the rules of draft 2020-12:");
      int i = 0;
      for (String complaint : complaints) {
        if (i == ERRORS_SHOWN) {
          message.append(" (and ").append(complaints.size() - i).append(" more)");
          break;
        }
        message.append((i == 0) ? " " : "; ").append(cut(complaint, ERROR_CHARS));
        i++;
      }
      throw new AgentConnectorException(message.append('.').toString());
    }
    ObjectNode forModel = ((ObjectNode) schemaNode).deepCopy();
    forModel.remove("$schema");
    List<BigDecimal> bounds = new ArrayList<BigDecimal>();
    bounds(schemaNode, bounds);
    return new StructuredAnswer(forModel.toString(), schema, bounds);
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
   * @throws InvalidAnswer when the answer is no JSON, goes on after its JSON value (a second
   *     value or text), is JSON {@code null}, nested deeper than
   *     {@link #ANSWER_DEPTH}, holds a number, string or field name longer than Jackson reads or a
   *     number too large for a {@code Double}, holds a number a {@code double} cannot tell from
   *     a bound of the schema, does not match the schema, or is too deep for the thread's stack to
   *     read or check
   */
  Object parse(String answer) throws InvalidAnswer {
    try {
      return read(answer);
    } catch (StackOverflowError e) {
      // Outside json-sKema, where its own overflow is named: walking or converting an answer as
      // deep as it may be read, on a thread with little stack.
      throw new InvalidAnswer("The agent's answer cannot be read: it is nested too deeply for the"
          + " stack.", null, answer);
    }
  }

  private Object read(String answer) throws InvalidAnswer {
    if (answer == null || answer.trim().isEmpty()) {
      throw new InvalidAnswer("The agent gave no answer, where JSON was asked for.", null, null);
    }
    String shown = answer.trim();
    String json = unfenced(shown);
    int start = jsonStart(shown);
    JsonNode node;
    int end;
    try (com.fasterxml.jackson.core.JsonParser parser = ANSWER_JSON.createParser(json)) {
      node = ANSWER_JSON.readTree(parser);
      end = (int) Math.min(json.length(), parser.currentLocation().getCharOffset());
    } catch (StreamConstraintsException e) {
      String limit = e.getOriginalMessage();
      if (limit != null && limit.contains("nesting depth")) {
        throw new InvalidAnswer("The agent's answer is nested too deeply, more than "
            + ANSWER_DEPTH + " levels.", null, answer);
      }
      // Not Jackson's own wording, which names its classes and changes with its versions.
      throw new InvalidAnswer("The agent's answer is too large to be read: a number, string or"
          + " field name in it is longer than the reader allows.", null, answer);
    } catch (JsonProcessingException e) {
      // The reason, for the log, says where only; the details add Jackson's words, which may
      // quote the answer.
      long offset = (e.getLocation() == null) ? -1 : e.getLocation().getCharOffset();
      String where = (offset < 0) ? ""
          : where(shown, start + (int) Math.min(json.length(), offset));
      throw new InvalidAnswer("The agent's answer is not valid JSON" + where + ".",
          "The agent's answer is not valid JSON" + where + ": " + e.getOriginalMessage() + ".",
          answer);
    } catch (IOException e) {
      // Jackson reading or closing a string: not expected, and not the model's doing. A failure
      // of the connector, with its stack trace, not an invalid answer.
      throw new UncheckedIOException("Reading the agent's answer failed", e);
    }
    if (node == null || node.isMissingNode()) {
      throw new InvalidAnswer("The agent's answer holds no JSON.", null, answer);
    }
    int rest = end;
    // JSON's white space only: any other character after the value is where the answer goes on.
    while (rest < json.length() && " \t\n\r".indexOf(json.charAt(rest)) >= 0) {
      rest++;
    }
    if (rest < json.length()) {
      // Whatever follows, a second value or prose: the process gets one value, or none.
      throw new InvalidAnswer("The agent's answer goes on after its JSON value"
          + where(shown, start + rest) + ".", null, answer);
    }
    if (node.isNull()) {
      // Null gives the process nothing to read, and cannot be told from no answer in JSON at all.
      throw new InvalidAnswer("The agent answered JSON null, where JSON matching the schema was"
          + " asked for.", null, null);
    }
    String outOfRange = nonFiniteNumberAt(node, "#");
    if (outOfRange != null) {
      // Read as an infinite Double, which no JSON can hold when the process writes it back.
      // Where only in the message: the pointer is made of the answer's own keys.
      throw new InvalidAnswer("The agent's answer holds a number too large to be read.",
          "The agent's answer holds a number too large to be read, at "
              + cut(outOfRange, ERROR_CHARS) + ".", answer);
    }
    String inexact = bounds.isEmpty() ? null : numberLikeABoundAt(exactly(json, answer));
    if (inexact != null) {
      // json-sKema would compare it with a bound as a double, and may let one past it through.
      throw new InvalidAnswer("The agent's answer holds a number that cannot be checked"
          + " exactly against a bound of the JSON Schema.",
          "The agent's answer holds a number that cannot be checked exactly against a bound of"
              + " the JSON Schema, at " + cut(inexact, ERROR_CHARS) + ".", answer);
    }
    List<ValidationFailure> leaves = new ArrayList<ValidationFailure>();
    try {
      ValidationFailure failure = Validator.create(schema, CHECKS)
          .validate(new JsonParser(wholeNumbersAsIntegers(node, json)).parse());
      if (failure != null) {
        collectLeaves(failure, leaves);
      }
    } catch (StackOverflowError | IllegalStateException e) {
      if (!ranOutOfStack(e)) {
        throw cannotCheck(e, answer);
      }
      if (inRegex(e)) {
        // Java's regex engine recurses per character for a group such as (a|b)*.
        throw new InvalidAnswer("The agent's answer cannot be checked against the JSON Schema:"
            + " a 'pattern' runs out of stack on a long string.", null, answer);
      }
      // A $ref that leads back to itself once the check steps into the answer, or an answer
      // nested deeper than the thread's stack lets the check follow.
      throw new InvalidAnswer("The agent's answer cannot be checked against the JSON Schema:"
          + " a $ref leads back to itself, or the answer is nested too deeply.", null, answer);
    } catch (Exception e) {
      // JSON that Jackson read and json-sKema does not; not expected, but no incident either.
      throw cannotCheck(e, answer);
    } catch (Error e) {
      // json-sKema's own plain Error; any other Error is the JVM's and goes on.
      if (e.getClass() != Error.class) {
        throw e;
      }
      throw cannotCheck(e, answer);
    }
    if (!leaves.isEmpty()) {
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
        // For the log, the place in the schema and the keyword only: the answer's own keys and
        // json-sKema's message, which may quote its values, may be process data.
        reason.append(separator).append(cut(leaf.getKeyword().getValue() + " at schema "
            + leaf.getSchema().getLocation().getPointer(), ERROR_CHARS));
        details.append(separator).append(cut(where + ": " + leaf.getMessage(), ERROR_CHARS));
      }
      throw new InvalidAnswer(reason.append('.').toString(), details.append('.').toString(),
          answer);
    }
    return ANSWER_JSON.convertValue(node, Object.class);
  }

  /**
   * Writes each count ({@link #COUNTS}) anywhere in the schema as an integer, in place:
   * json-sKema takes {@code 1e7} or {@code 10000000.0} for no integer, which draft 2020-12 does.
   * A count that is no whole number, or more than an {@code int} holds, fails the activity:
   * json-sKema would read {@code 1e-400} as 0 and cut {@code 2147483648} or {@code 1e400} to its
   * low 32 bits, a length every answer breaks. Anywhere, data such as {@code default} included:
   * json-sKema makes a schema of what a {@code $ref} reaches, by a JSON pointer, an {@code $id}
   * or an {@code $anchor}, wherever it is. A negative whole count is left for the meta-schema.
   */
  private static void countsAsInts(JsonNode node, String pointer) {
    if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        countsAsInts(node.get(i), pointer + "/" + i);
      }
      return;
    }
    if (!node.isObject()) {
      return;
    }
    ObjectNode object = (ObjectNode) node;
    List<String> names = new ArrayList<String>();
    object.fieldNames().forEachRemaining(names::add);
    for (String name : names) {
      JsonNode value = object.get(name);
      String at = pointer + "/" + escape(name);
      if (COUNTS.contains(name) && value.isNumber()) {
        BigDecimal count = value.decimalValue();
        if (count.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) {
          throw unusableCount(name, at, value, "more than the validator can check ("
              + Integer.MAX_VALUE + " at most)");
        }
        if (!isWhole(count)) {
          throw unusableCount(name, at, value, "no whole number");
        }
        if (count.signum() >= 0) {
          object.put(name, count.intValue());
        }
      } else {
        countsAsInts(value, at);
      }
    }
  }

  /**
   * Collects the {@code $ref}s below the keywords that hold schemas in {@code refs}, as JSON
   * pointers from the schema's root, for the meta-schema to check what they reach: one of
   * another name, such as {@code const} or {@code x-ui}, holds data. {@code resource} and
   * {@code uri} are the pointer and the URI of the resource the node is in: the schema, or an
   * embedded one with its own {@code $id}; {@code resources} all of them by URI.
   */
  private static void collectRefs(JsonNode node, String pointer, String resource,
      java.net.URI uri, Map<java.net.URI, String> resources, List<String> refs) {
    if (!node.isObject()) {
      return;
    }
    ObjectNode object = (ObjectNode) node;
    if (!pointer.equals(resource) && object.path("$id").isTextual()) {
      // An embedded resource: a JSON pointer in it starts at its own root, not at the schema's.
      resource = pointer;
      uri = resolve(uri, object.get("$id").asText());
    }
    List<String> names = new ArrayList<String>();
    object.fieldNames().forEachRemaining(names::add);
    for (String name : names) {
      JsonNode value = object.get(name);
      String at = pointer + "/" + escape(name);
      if (("$ref".equals(name) || "$dynamicRef".equals(name)) && value.isTextual()) {
        // A $dynamicRef with a JSON pointer, no anchor, is a $ref.
        String reached = reached(value.asText(), resource, uri, resources);
        if (reached != null) {
          refs.add(reached);
        }
      } else if (ONE_SCHEMA.contains(name)) {
        collectRefs(value, at, resource, uri, resources, refs);
      } else if (SCHEMA_LIST.contains(name) && value.isArray()) {
        for (int i = 0; i < value.size(); i++) {
          collectRefs(value.get(i), at + "/" + i, resource, uri, resources, refs);
        }
      } else if (SCHEMA_MAP.contains(name) && value.isObject()) {
        for (Iterator<Map.Entry<String, JsonNode>> fields = value.fields(); fields.hasNext();) {
          Map.Entry<String, JsonNode> field = fields.next();
          collectRefs(field.getValue(), at + "/" + escape(field.getKey()), resource, uri,
              resources, refs);
        }
      }
    }
  }

  /**
   * Notes each object below the node with its own {@code $id} in {@code resources}: its URI,
   * resolved against that of the resource it is in, and its pointer; one noted before is kept.
   * With {@code schemasOnly}, below the keywords that hold schemas only ({@link #collectRefs}
   * walks); otherwise anywhere: what is no schema for json-sKema is reached by no $ref it resolves
   * either, and then the loader refuses it.
   */
  private static void resources(JsonNode node, String pointer, java.net.URI uri,
      Map<java.net.URI, String> resources, boolean schemasOnly) {
    if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        resources(node.get(i), pointer + "/" + i, uri, resources, schemasOnly);
      }
      return;
    }
    if (!node.isObject()) {
      return;
    }
    if (!"#".equals(pointer) && node.path("$id").isTextual()) {
      uri = resolve(uri, node.get("$id").asText());
      if (uri != null) {
        resources.putIfAbsent(uri, pointer);
      }
    }
    for (Iterator<Map.Entry<String, JsonNode>> fields = node.fields(); fields.hasNext();) {
      Map.Entry<String, JsonNode> field = fields.next();
      String name = field.getKey();
      JsonNode value = field.getValue();
      String at = pointer + "/" + escape(name);
      if (!schemasOnly || ONE_SCHEMA.contains(name)
          || (SCHEMA_LIST.contains(name) && value.isArray())) {
        resources(value, at, uri, resources, schemasOnly);
      } else if (SCHEMA_MAP.contains(name) && value.isObject()) {
        for (Iterator<Map.Entry<String, JsonNode>> schemas = value.fields(); schemas.hasNext();) {
          Map.Entry<String, JsonNode> schema = schemas.next();
          resources(schema.getValue(), at + "/" + escape(schema.getKey()), uri, resources,
              true);
        }
      }
    }
  }

  /** A name as a step of a JSON pointer. */
  private static String escape(String name) {
    return name.replace("~", "~0").replace("/", "~1");
  }

  /** The URI json-sKema gives a schema it loads from text, and resolves its $id against. */
  private static final String LOADER_BASE = "mem://input";

  /** An $id resolved against the URI of the resource it is in; null for none or no URI. */
  private static java.net.URI resolve(java.net.URI base, String id) {
    if (base == null) {
      return null;
    }
    try {
      java.net.URI resolved = base.resolve(new java.net.URI(id));
      // Without its fragment, from the raw form: decoded, %2F would become a '/'.
      String raw = resolved.toString();
      return new java.net.URI(raw.indexOf('#') < 0 ? raw : raw.substring(0, raw.indexOf('#')));
    } catch (java.net.URISyntaxException | IllegalArgumentException e) {
      return null;
    }
  }

  /**
   * The JSON pointer, from the schema's root, a reference reaches in the schema itself, or null:
   * one that names another document, or no JSON pointer. Without a URI it starts at the root of
   * the resource the reference is in ({@code resource}, with its URI {@code uri}); with one, at
   * the root of the resource of the schema that URI names, resolved against {@code uri}. Each
   * step is decoded as json-sKema does: percent-escapes, and '+' as a space.
   */
  private static String reached(String ref, String resource, java.net.URI uri,
      Map<java.net.URI, String> resources) {
    int hash = ref.indexOf('#');
    if (hash < 0 || !ref.startsWith("#/", hash)) {
      return null;
    }
    if (hash > 0) {
      resource = resources.get(resolve(uri, ref.substring(0, hash)));
      if (resource == null) {
        // Another document, or no URI: left for the loader.
        return null;
      }
    }
    StringBuilder pointer = new StringBuilder(resource);
    for (String step : ref.substring(hash + 2).split("/", -1)) {
      try {
        // A decoded '/' is part of the name.
        pointer.append('/').append(java.net.URLDecoder.decode(step,
            java.nio.charset.StandardCharsets.UTF_8).replace("/", "~1"));
      } catch (IllegalArgumentException e) {
        return null;
      }
    }
    return pointer.toString();
  }

  /** Where a JSON pointer leads in the schema, and the resource that place is in. */
  private static final class Place {
    final JsonNode node;
    final String pointer;
    final String resource;
    final java.net.URI uri;

    Place(JsonNode node, String pointer, String resource, java.net.URI uri) {
      this.node = node;
      this.pointer = pointer;
      this.resource = resource;
      this.uri = uri;
    }
  }

  /**
   * Follows a JSON pointer from the schema's root, noting each object on the way with its own
   * {@code $id}: the place is in the last such resource.
   *
   * @throws IllegalArgumentException for no JSON pointer
   */
  private static Place place(JsonNode root, String pointer, java.net.URI rootUri) {
    JsonNode node = root;
    StringBuilder at = new StringBuilder("#");
    String resource = "#";
    java.net.URI uri = rootUri;
    for (com.fasterxml.jackson.core.JsonPointer step =
        com.fasterxml.jackson.core.JsonPointer.compile(pointer.substring(1));
        !step.matches(); step = step.tail()) {
      node = node.isArray() ? node.path(step.getMatchingIndex())
          : node.path(step.getMatchingProperty());
      at.append('/').append(escape(step.getMatchingProperty()));
      // A string: a property named $id, in a map of schemas, is a schema.
      if (node.path("$id").isTextual()) {
        resource = at.toString();
        uri = resolve(uri, node.get("$id").asText());
      }
    }
    return new Place(node, at.toString(), resource, uri);
  }

  /**
   * Whether the number has no fraction, without making it an integer: {@code 1e-500000000} would
   * take a power of ten of half a billion digits. Below 1 and not 0, it is no whole number;
   * otherwise its digits after the point, if any, are few enough to strip.
   */
  private static boolean isWhole(BigDecimal number) {
    if (number.signum() == 0 || number.scale() <= 0) {
      return true;
    }
    if (number.precision() - number.scale() <= 0) {
      return false;
    }
    return number.stripTrailingZeros().scale() <= 0;
  }

  /** What the draft 2020-12 meta-schema says about a schema, as JSON text; null for nothing. */
  private static ValidationFailure metaCheck(String text) {
    return Validator.create(MetaSchema.SCHEMA, new ValidatorConfig(FormatValidationPolicy.NEVER))
        .validate(new JsonParser(text).parse());
  }

  /**
   * Adds each complaint of the failure, if any, to those of the schema: where, counted from the
   * pointer the checked part lies at, and what.
   */
  private static void complain(ValidationFailure failure, String at,
      java.util.Set<String> complaints) {
    if (failure == null) {
      return;
    }
    List<ValidationFailure> leaves = new ArrayList<ValidationFailure>();
    collectLeaves(failure, leaves);
    for (ValidationFailure leaf : leaves) {
      String where = String.valueOf(leaf.getInstance().getLocation().getPointer());
      complaints.add(at + (where.startsWith("#") ? where.substring(1) : where) + ": "
          + leaf.getMessage());
    }
  }

  /** A count of the schema json-sKema cannot use. */
  private static AgentConnectorException unusableCount(String name, String at, JsonNode value,
      String why) {
    return new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
        + "' cannot be used as a JSON Schema: " + name + " at " + at + " is "
        + cut(value.toString(), ERROR_CHARS) + ", " + why + ".");
  }

  /** A number in the schema that cannot be read with all its digits. */
  private static AgentConnectorException schemaNumber(Throwable e) {
    return new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
        + "' holds a number that cannot be read: " + cut(String.valueOf(e.getMessage()),
            ERROR_CHARS), e);
  }

  /** A schema json-sKema cannot load or use, with what it says. */
  static AgentConnectorException unusableSchema(Throwable e) {
    return new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
        + "' cannot be used as a JSON Schema: " + said(e), e);
  }

  /** What json-sKema says, or the kind of failure where it says nothing. */
  private static String said(Throwable e) {
    String message = e.getMessage();
    return (message == null || message.trim().isEmpty()) ? e.getClass().getSimpleName() : message;
  }

  /** An answer json-sKema cannot check: the kind of failure for the log, its message with it. */
  static InvalidAnswer cannotCheck(Throwable e, String answer) {
    return new InvalidAnswer("The agent's answer cannot be checked against the JSON Schema ("
        + e.getClass().getSimpleName() + ").",
        "The agent's answer cannot be checked against the JSON Schema (" + said(e) + ").",
        answer);
  }

  /**
   * Whether the stack ran out in Java's regex engine, matching a {@code pattern}: in the engine
   * itself, or in a JDK class it calls, such as {@code Character} for a case-insensitive Unicode
   * pattern. The engine must also fill most of the stack: json-sKema's own recursion, through a
   * deep answer or a $ref, may happen to run out while it matches a short string at a leaf.
   */
  static boolean inRegex(Throwable e) {
    StackTraceElement[] trace = e.getStackTrace();
    boolean regexOnTop = false;
    for (StackTraceElement frame : trace) {
      String type = frame.getClassName();
      if (type.startsWith("java.util.regex.")) {
        regexOnTop = true;
        break;
      }
      if (!engineOrJdk(type)) {
        return false;
      }
    }
    if (!regexOnTop) {
      return false;
    }
    int inEngine = 0;
    for (StackTraceElement frame : trace) {
      if (engineOrJdk(frame.getClassName())) {
        inEngine++;
      }
    }
    return inEngine * 2 > trace.length;
  }

  private static boolean engineOrJdk(String type) {
    return type.startsWith("java.util.regex.") || type.startsWith("java.lang.")
        || type.startsWith("jdk.internal.");
  }

  /** Where json-sKema throws its {@code IllegalStateException} when the stack runs out. */
  private static final String SCHEMA_VISITOR = "com.github.erosb.jsonsKema.SchemaVisitor";

  /**
   * Whether json-sKema ran out of stack: a {@code StackOverflowError}, or the
   * {@code IllegalStateException} without a message that its {@code SchemaVisitor} throws instead
   * (checked on 0.33.0), when the stack runs out between entering a schema and the {@code try}
   * whose {@code finally} leaves it again. Which of the two comes depends on where the stack ends,
   * not on the schema. Any other {@code IllegalStateException} is not taken for it.
   */
  static boolean ranOutOfStack(Throwable e) {
    if (e instanceof StackOverflowError) {
      return true;
    }
    if (!(e instanceof IllegalStateException) || e.getMessage() != null) {
      return false;
    }
    StackTraceElement[] trace = e.getStackTrace();
    return trace.length > 0 && SCHEMA_VISITOR.equals(trace[0].getClassName());
  }

  /**
   * The answer without a code fence around the whole of it: with or without a language tag, on
   * lines of its own (LF, CRLF or a lone CR) or on the line of the JSON, even right after the tag.
   */
  static String unfenced(String answer) {
    int[] fence = fence(answer);
    if (fence == null) {
      return answer;
    }
    // Cut where jsonStart says, so a position counted in the JSON maps back to the answer.
    return answer.substring(jsonStart(answer), answer.length() - fence[1]).trim();
  }

  /**
   * The fence around the whole answer, as the lengths of its opening and closing runs, or null
   * for none: a run of at least {@value #FENCE} backticks or tildes at its start, and at least as
   * long a run of the same at its end.
   */
  private static int[] fence(String answer) {
    if (answer.isEmpty() || (answer.charAt(0) != '`' && answer.charAt(0) != '~')) {
      return null;
    }
    char mark = answer.charAt(0);
    int open = 0;
    // At most half the answer: the closing run is at least as long.
    while (open < answer.length() / 2 && answer.charAt(open) == mark) {
      open++;
    }
    if (open < FENCE) {
      return null;
    }
    int close = 0;
    while (close < answer.length() - open
        && answer.charAt(answer.length() - 1 - close) == mark) {
      close++;
    }
    // As in Markdown, the closing run may be longer than the opening one, not shorter.
    return (close < open) ? null : new int[] {open, close};
  }

  /**
   * Where {@code index} is in {@code shown}, as " (line L, column C of the answer)". Counted in
   * the trimmed answer the message's excerpt starts with, code fence included; LF, CRLF and a
   * lone CR each end a line, as Jackson counts them. For a syntax error it is where Jackson
   * stopped reading: mostly the start of the bad token, after a word such as {@code NaN}.
   */
  private static String where(String shown, int index) {
    int line = 1;
    int column = 1;
    for (int i = 0; i < Math.min(index, shown.length()); i++) {
      char c = shown.charAt(i);
      if (c == '\n' || (c == '\r'
          && (i + 1 >= shown.length() || shown.charAt(i + 1) != '\n'))) {
        line++;
        column = 1;
      } else if (c != '\r' && !Character.isLowSurrogate(c)) {
        // A character outside the BMP is one column, not two.
        column++;
      }
    }
    return " (line " + line + ", column " + column + " of the answer)";
  }

  /** Where in {@code answer} the text {@link #unfenced} returns starts: as it cuts, not searched. */
  private static int jsonStart(String answer) {
    int[] fence = fence(answer);
    if (fence == null) {
      return 0;
    }
    int end = answer.length() - fence[1];
    Matcher tag = FENCE_TAG.matcher(answer.substring(fence[0], end));
    int start = fence[0] + (tag.lookingAt() ? tag.end() : 0);
    // As String.trim() takes it off.
    while (start < end && answer.charAt(start) <= ' ') {
      start++;
    }
    return start;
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
   * {@code 1e999}), as a JSON pointer, or null. As deep as the answer is read,
   * {@link #ANSWER_DEPTH}.
   */
  private static String nonFiniteNumberAt(JsonNode node, String pointer) {
    return numberAt(node, pointer,
        n -> n.isFloatingPointNumber() && !Double.isFinite(n.doubleValue()));
  }

  /**
   * The answer read again with every number as written ({@link #EXACT_JSON}), for the
   * {@link #bounds}.
   */
  private static JsonNode exactly(String json, String answer) throws InvalidAnswer {
    try {
      return EXACT_JSON.readTree(json);
    } catch (JsonProcessingException | NumberFormatException e) {
      // Read once already, the same way but for the numbers: one with an exponent beyond what a
      // BigDecimal holds, such as 1e-2147483649, which a double reads as 0.
      throw new InvalidAnswer("The agent's answer holds a number that cannot be read exactly.",
          null, answer);
    } catch (IOException e) {
      throw new UncheckedIOException("Reading the agent's answer failed", e);
    }
  }

  /**
   * Where the answer, read as {@code written} ({@link #exactly}), holds a number that is the same
   * {@code double} as one of the schema's {@link #bounds} but not the same number, as a JSON
   * pointer, or null. Rounding to a {@code double} keeps the order or makes two numbers equal,
   * never turns it round: compared as doubles, only such a number can be put on the wrong side of
   * a bound. Read as written: {@code 1.0} is the same number as {@code 1}, and {@code 0.1} as a
   * bound of {@code 0.1}, which the {@code Double} the process gets is not.
   */
  private String numberLikeABoundAt(JsonNode written) {
    return numberAt(written, "#", n -> {
      BigDecimal exact = n.decimalValue();
      double asDouble = exact.doubleValue();
      for (int i = 0; i < boundDoubles.length; i++) {
        if (boundDoubles[i] == asDouble && bounds.get(i).compareTo(exact) != 0) {
          return true;
        }
      }
      return false;
    });
  }

  /**
   * The answer for json-sKema to check: {@code json} itself, or the answer written again from
   * {@code read}, the answer as the process gets it, where every number read as a {@code Double}
   * that is whole and at most 2^53 is an integer, and {@code -0.0} is {@code 0}. Draft 2020-12
   * has {@code 1.0} and {@code 1} for the same number, and json-sKema does not always:
   * {@code uniqueItems} takes a {@code Double} and an {@code Integer} for different values, so
   * {@code [1, 1.0]} would match; and {@code "type": "integer"} takes a {@code Double} for no
   * integer once Java writes it with an exponent, from 10^7 on, so {@code 3.0} would be an integer
   * and {@code 1e9} not. Up to 2^53 a whole {@code Double} and the integer are the same number,
   * which {@code const}, {@code enum}, {@code multipleOf} and the bounds already take for equal.
   * Past 2^53 a number stays as written: {@code uniqueItems} takes {@code 1e20} and
   * {@code 100000000000000000000} for different values, and {@code "type": "integer"} refuses
   * {@code 1e20}, as json-sKema does. The same places, so a failure names the same JSON pointer;
   * its message may show such a number as the integer, {@code 3} for {@code 3.0}, and name its
   * type integer.
   */
  private static String wholeNumbersAsIntegers(JsonNode read, String json) {
    JsonNode integral = wholeAsIntegers(read);
    if (integral == read) {
      return json;
    }
    try {
      return ANSWER_JSON.writeValueAsString(integral);
    } catch (JsonProcessingException e) {
      // Written from a tree Jackson read just now: not expected.
      throw new IllegalStateException("Writing the agent's answer failed", e);
    }
  }

  /**
   * {@code node}, or a copy of it where each number with a fraction or an exponent whose
   * {@code double} is whole and at most 2^53 is that integer.
   */
  private static JsonNode wholeAsIntegers(JsonNode node) {
    if (node.isFloatingPointNumber()) {
      double number = node.doubleValue();
      if (number == 0) {
        return JsonNodeFactory.instance.numberNode(0);
      }
      return (Math.abs(number) <= MAX_EXACT_DOUBLE && number == Math.rint(number))
          ? JsonNodeFactory.instance.numberNode((long) number)
          : node;
    }
    if (node.isArray()) {
      ArrayNode copy = null;
      for (int i = 0; i < node.size(); i++) {
        JsonNode item = wholeAsIntegers(node.get(i));
        if (item != node.get(i) && copy == null) {
          copy = ((ArrayNode) node).deepCopy();
        }
        if (copy != null) {
          copy.set(i, item);
        }
      }
      return (copy == null) ? node : copy;
    }
    if (node.isObject()) {
      ObjectNode copy = null;
      for (Iterator<Map.Entry<String, JsonNode>> fields = node.fields(); fields.hasNext();) {
        Map.Entry<String, JsonNode> field = fields.next();
        JsonNode value = wholeAsIntegers(field.getValue());
        if (value != field.getValue() && copy == null) {
          copy = ((ObjectNode) node).deepCopy();
        }
        if (copy != null) {
          copy.set(field.getKey(), value);
        }
      }
      return (copy == null) ? node : copy;
    }
    return node;
  }

  /** 2^53: up to it every whole number is a {@code double} of its own. */
  private static final double MAX_EXACT_DOUBLE = 9007199254740992d;

  /** Where the first number {@code wrong} is true for is, as a JSON pointer, or null. */
  private static String numberAt(JsonNode node, String pointer,
      java.util.function.Predicate<JsonNode> wrong) {
    if (node.isNumber()) {
      return wrong.test(node) ? pointer : null;
    }
    if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        String at = numberAt(node.get(i), pointer + "/" + i, wrong);
        if (at != null) {
          return at;
        }
      }
    } else if (node.isObject()) {
      for (Iterator<Map.Entry<String, JsonNode>> fields = node.fields(); fields.hasNext();) {
        Map.Entry<String, JsonNode> field = fields.next();
        String key = field.getKey().replace("~", "~0").replace("/", "~1");
        String at = numberAt(field.getValue(), pointer + "/" + key, wrong);
        if (at != null) {
          return at;
        }
      }
    }
    return null;
  }

  /**
   * Collects the schema's {@code minimum}, {@code maximum} and exclusive bounds, as written.
   * json-sKema compares them as doubles, so a number may be the same {@code double} as one
   * without being the same number: an integer from 2^53 on, a bound a {@code double} does not
   * hold, such as {@code 9007199254740993} or {@code 0.99999999999999999999}, or an answer with
   * more digits than a {@code double} holds. Also such a key in a {@code const} or
   * {@code default}: then a number may be refused that was checked right, no worse.
   */
  private static void bounds(JsonNode node, List<BigDecimal> bounds) {
    if (node.isObject()) {
      for (Iterator<Map.Entry<String, JsonNode>> fields = node.fields(); fields.hasNext();) {
        Map.Entry<String, JsonNode> field = fields.next();
        JsonNode value = field.getValue();
        if (BOUNDS.contains(field.getKey()) && value.isNumber()) {
          bounds.add(value.decimalValue());
        }
        bounds(value, bounds);
      }
    } else if (node.isArray()) {
      for (JsonNode item : node) {
        bounds(item, bounds);
      }
    }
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
   * An answer that is no JSON, none that matches the schema, or one the model cut off
   * ({@code AgentConnectorImpl.CUT_OFF}). The message says where and why, in json-sKema's words,
   * which may quote the answer's values, and shows the start of the answer if there is one, both
   * of which may be process data. The reason says it without them, for the log.
   */
  static final class InvalidAnswer extends Exception {

    private static final long serialVersionUID = 1L;

    private static final String ANSWER = " Answer: ";

    private final String reason;

    /**
     * @param reason what is wrong, without values of the answer
     * @param details where and why, as json-sKema says it, or null when the reason says it all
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
