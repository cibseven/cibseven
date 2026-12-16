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

import java.util.Collection;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.ai.agent.AgentConnectorConstants;
import org.cibseven.connect.ai.agent.AgentRequest;
import org.cibseven.connect.ai.agent.AgentResponse;
import org.cibseven.connect.impl.AbstractConnectorRequest;
import org.cibseven.connect.spi.Connector;

/**
 * Default implementation of {@link AgentRequest}.
 *
 * <p>Stores all parameters in the generic request-parameter map inherited from
 * {@link AbstractConnectorRequest} so that they are automatically available to any
 * registered {@link org.cibseven.connect.spi.ConnectorRequestInterceptor}.
 */
public class AgentRequestImpl extends AbstractConnectorRequest<AgentResponse> implements AgentRequest {

  /** Writes a {@code responseSchema} given as a map or list as JSON. */
  private static final ObjectMapper SCHEMA_WRITER = new ObjectMapper();

  public AgentRequestImpl(Connector<AgentRequest> connector) {
    super(connector);
  }

  // ── Fluent setters ─────────────────────────────────────────────────────────

  @Override
  public AgentRequest agentName(String agentName) {
    setRequestParameter(AgentConnector.PARAM_NAME_AGENT_NAME, agentName);
    return this;
  }

  @Override
  public AgentRequest agentDescription(String agentDescription) {
    setRequestParameter(AgentConnector.PARAM_NAME_AGENT_DESCRIPTION, agentDescription);
    return this;
  }

  @Override
  public AgentRequest instruction(String instruction) {
    setRequestParameter(AgentConnector.PARAM_NAME_INSTRUCTION, instruction);
    return this;
  }

  @Override
  public AgentRequest instructionMode(String instructionMode) {
    setRequestParameter(AgentConnector.PARAM_NAME_INSTRUCTION_MODE, instructionMode);
    return this;
  }

  @Override
  public AgentRequest model(String model) {
    setRequestParameter(AgentConnector.PARAM_NAME_MODEL, model);
    return this;
  }

  @Override
  public AgentRequest message(String message) {
    setRequestParameter(AgentConnector.PARAM_NAME_MESSAGE, message);
    return this;
  }

  @Override
  public AgentRequest toolClasses(String toolClasses) {
    setRequestParameter(AgentConnector.PARAM_NAME_TOOL_CLASSES, toolClasses);
    return this;
  }

  @Override
  public AgentRequest apiKey(String apiKey) {
    setRequestParameter(AgentConnector.PARAM_NAME_API_KEY, apiKey);
    return this;
  }

  @Override
  public AgentRequest baseUrl(String baseUrl) {
    setRequestParameter(AgentConnector.PARAM_NAME_BASE_URL, baseUrl);
    return this;
  }

  @Override
  public AgentRequest customHeaders(String customHeaders) {
    setRequestParameter(AgentConnector.PARAM_NAME_CUSTOM_HEADERS, customHeaders);
    return this;
  }

  @Override
  public AgentRequest mcpServers(String mcpServers) {
    setRequestParameter(AgentConnector.PARAM_NAME_MCP_SERVERS, mcpServers);
    return this;
  }

  @Override
  public AgentRequest contextVariables(String contextVariables) {
    setRequestParameter(AgentConnector.PARAM_NAME_CONTEXT_VARIABLES, contextVariables);
    return this;
  }

  @Override
  public AgentRequest optionalContextVariables(String optionalContextVariables) {
    setRequestParameter(AgentConnector.PARAM_NAME_OPTIONAL_CONTEXT_VARIABLES,
        optionalContextVariables);
    return this;
  }

  @Override
  public AgentRequest documents(String documents) {
    setRequestParameter(AgentConnector.PARAM_NAME_DOCUMENTS, documents);
    return this;
  }

  @Override
  public AgentRequest documentMimeTypes(String documentMimeTypes) {
    setRequestParameter(AgentConnector.PARAM_NAME_DOCUMENT_MIME_TYPES, documentMimeTypes);
    return this;
  }

  @Override
  public AgentRequest documentDetailLevel(String documentDetailLevel) {
    setRequestParameter(AgentConnector.PARAM_NAME_DOCUMENT_DETAIL_LEVEL, documentDetailLevel);
    return this;
  }

  @Override
  public AgentRequest reasoningEffort(String reasoningEffort) {
    setRequestParameter(AgentConnector.PARAM_NAME_REASONING_EFFORT, reasoningEffort);
    return this;
  }

  @Override
  public AgentRequest reasoningSummary(String reasoningSummary) {
    setRequestParameter(AgentConnector.PARAM_NAME_REASONING_SUMMARY, reasoningSummary);
    return this;
  }

  @Override
  public AgentRequest maxOutputTokens(String maxOutputTokens) {
    setRequestParameter(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS, maxOutputTokens);
    return this;
  }

  @Override
  public AgentRequest temperature(String temperature) {
    setRequestParameter(AgentConnector.PARAM_NAME_TEMPERATURE, temperature);
    return this;
  }

  @Override
  public AgentRequest timeout(String timeout) {
    setRequestParameter(AgentConnector.PARAM_NAME_TIMEOUT, timeout);
    return this;
  }

  @Override
  public AgentRequest responseSchema(String responseSchema) {
    setRequestParameter(AgentConnector.PARAM_NAME_RESPONSE_SCHEMA, responseSchema);
    return this;
  }

  @Override
  public AgentRequest onModelRefusal(String onModelRefusal) {
    setRequestParameter(AgentConnector.PARAM_NAME_ON_MODEL_REFUSAL, onModelRefusal);
    return this;
  }

  // ── Chat memory setters ────────────────────────────────────────────────────

  @Override
  public AgentRequest useChatMemory(boolean useChatMemory) {
    setRequestParameter(AgentConnector.PARAM_NAME_USE_CHAT_MEMORY, useChatMemory);
    return this;
  }

  @Override
  public AgentRequest memoryId(String memoryId) {
    setRequestParameter(AgentConnector.PARAM_NAME_MEMORY_ID, memoryId);
    return this;
  }

  @Override
  public AgentRequest chatMemoryMaxMessages(int chatMemoryMaxMessages) {
    setRequestParameter(AgentConnector.PARAM_NAME_CHAT_MEMORY_MAX_MESSAGES, chatMemoryMaxMessages);
    return this;
  }

  @Override
  public AgentRequest persistChatLog(Boolean persistChatLog) {
    setRequestParameter(AgentConnector.PARAM_NAME_PERSIST_CHAT_LOG, persistChatLog);
    return this;
  }

  // ── RAG / pgvector setters ─────────────────────────────────────────────────

  @Override
  public AgentRequest pgHost(String pgHost) {
    setRequestParameter(AgentConnector.PARAM_NAME_PG_HOST, pgHost);
    return this;
  }

  @Override
  public AgentRequest pgPort(String pgPort) {
    setRequestParameter(AgentConnector.PARAM_NAME_PG_PORT, pgPort);
    return this;
  }

  @Override
  public AgentRequest pgDatabase(String pgDatabase) {
    setRequestParameter(AgentConnector.PARAM_NAME_PG_DATABASE, pgDatabase);
    return this;
  }

  @Override
  public AgentRequest pgUser(String pgUser) {
    setRequestParameter(AgentConnector.PARAM_NAME_PG_USER, pgUser);
    return this;
  }

  @Override
  public AgentRequest pgPassword(String pgPassword) {
    setRequestParameter(AgentConnector.PARAM_NAME_PG_PASSWORD, pgPassword);
    return this;
  }

  @Override
  public AgentRequest pgTable(String pgTable) {
    setRequestParameter(AgentConnector.PARAM_NAME_PG_TABLE, pgTable);
    return this;
  }

  @Override
  public AgentRequest maxRagResults(int maxRagResults) {
    setRequestParameter(AgentConnector.PARAM_NAME_MAX_RAG_RESULTS, maxRagResults);
    return this;
  }

  @Override
  public AgentRequest minRagScore(double minRagScore) {
    setRequestParameter(AgentConnector.PARAM_NAME_MIN_RAG_SCORE, minRagScore);
    return this;
  }

  @Override
  public AgentRequest embeddingDimension(int embeddingDimension) {
    setRequestParameter(AgentConnector.PARAM_NAME_EMBEDDING_DIMENSION, embeddingDimension);
    return this;
  }

  @Override
  public AgentRequest embeddingModelName(String embeddingModelName) {
    setRequestParameter(AgentConnector.PARAM_NAME_EMBEDDING_MODEL_NAME, embeddingModelName);
    return this;
  }

  // ── Typed getters ──────────────────────────────────────────────────────────

  @Override
  public String getAgentName() {
    return getRequestParameter(AgentConnector.PARAM_NAME_AGENT_NAME);
  }

  @Override
  public String getAgentDescription() {
    return getRequestParameter(AgentConnector.PARAM_NAME_AGENT_DESCRIPTION);
  }

  @Override
  public String getInstruction() {
    return getRequestParameter(AgentConnector.PARAM_NAME_INSTRUCTION);
  }

  @Override
  public String getInstructionMode() {
    String mode = getRequestParameter(AgentConnector.PARAM_NAME_INSTRUCTION_MODE);
    return (mode == null || mode.isEmpty())
        ? AgentConnectorConstants.DEFAULT_INSTRUCTION_MODE
        : mode;
  }

  @Override
  public String getModel() {
    String model = getRequestParameter(AgentConnector.PARAM_NAME_MODEL);
    return (model != null) ? model : AgentConnectorConstants.resolveDefaultModel();
  }

  @Override
  public String getMessage() {
    return getRequestParameter(AgentConnector.PARAM_NAME_MESSAGE);
  }

  @Override
  public String getToolClasses() {
    return getRequestParameter(AgentConnector.PARAM_NAME_TOOL_CLASSES);
  }

  @Override
  public String getApiKey() {
    return getRequestParameter(AgentConnector.PARAM_NAME_API_KEY);
  }

  @Override
  public String getBaseUrl() {
    return getRequestParameter(AgentConnector.PARAM_NAME_BASE_URL);
  }

  @Override
  public String getCustomHeaders() {
    return getRequestParameter(AgentConnector.PARAM_NAME_CUSTOM_HEADERS);
  }

  @Override
  public String getMcpServers() {
    return getRequestParameter(AgentConnector.PARAM_NAME_MCP_SERVERS);
  }

  @Override
  public String getContextVariables() {
    return getNameList(AgentConnector.PARAM_NAME_CONTEXT_VARIABLES);
  }

  @Override
  public String getOptionalContextVariables() {
    return getNameList(AgentConnector.PARAM_NAME_OPTIONAL_CONTEXT_VARIABLES);
  }

  @Override
  public String getDocuments() {
    return getNameList(AgentConnector.PARAM_NAME_DOCUMENTS);
  }

  /**
   * Reads a parameter that holds variable <em>names</em>. The natural mistake is
   * to write an expression such as {@code ${invoice}} instead of {@code invoice}:
   * the engine then hands over the variable's value — an {@code InputStream}
   * for a file — and the plain unchecked cast fails with a
   * {@code ClassCastException} that names neither the parameter nor the cause.
   */
  private String getNameList(String parameterName) {
    return getText(parameterName, "must list variable names, e.g. \"invoice, contract\"",
        "Write the names themselves, not an expression such as ${invoice} that evaluates to"
        + " the variable.");
  }

  @Override
  public String getDocumentMimeTypes() {
    return getText(AgentConnector.PARAM_NAME_DOCUMENT_MIME_TYPES,
        "must be a JSON object as text, e.g. {\"scan\": \"image/png\"}",
        "Write the JSON itself, not an expression that evaluates to a map or another value.");
  }

  @Override
  public String getDocumentDetailLevel() {
    return getText(AgentConnector.PARAM_NAME_DOCUMENT_DETAIL_LEVEL,
        "must be one of AUTO, LOW, HIGH", "Pass the level as text, e.g. \"HIGH\".");
  }

  /**
   * Reads a parameter that must arrive as text, failing with a message that names
   * the parameter instead of the {@code ClassCastException} the plain unchecked
   * cast in {@code getRequestParameter} would produce.
   */
  private String getText(String parameterName, String expected, String hint) {
    Object value = getRequestParameter(parameterName);
    if (value == null || value instanceof String) {
      return (String) value;
    }
    // Text that is not a String, e.g. a Groovy GString from a script input.
    if (value instanceof CharSequence) {
      return value.toString();
    }
    throw new AgentConnectorException("'" + parameterName + "' " + expected
        + ", but received a value of type " + value.getClass().getName() + ". " + hint);
  }

  @Override
  public String getReasoningEffort() {
    return getRequestParameter(AgentConnector.PARAM_NAME_REASONING_EFFORT);
  }

  @Override
  public String getReasoningSummary() {
    return getRequestParameter(AgentConnector.PARAM_NAME_REASONING_SUMMARY);
  }

  @Override
  public Integer getMaxOutputTokens() {
    return maxOutputTokensOf(getRequestParameter(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS));
  }

  @Override
  public Double getTemperature() {
    return temperatureOf(getRequestParameter(AgentConnector.PARAM_NAME_TEMPERATURE));
  }

  @Override
  public java.time.Duration getTimeout() {
    return timeoutOf(getRequestParameter(AgentConnector.PARAM_NAME_TIMEOUT));
  }

  /**
   * The max output tokens {@code value} gives, as the connector reads its input
   * {@code maxOutputTokens} when it runs, and the parse listener reads a literal of it when the
   * model is deployed: {@code null} when it is not set or blank ({@link #settingText(Object)}).
   *
   * @throws AgentConnectorException naming the parameter, when it is no whole number of at least 1
   */
  public static Integer maxOutputTokensOf(Object value) {
    String text = settingText(value);
    if (text == null) {
      return null;
    }
    try {
      // A decimal of a whole value counts: an expression such as ${1600 / 2} gives 800.0.
      java.math.BigDecimal number = new java.math.BigDecimal(text);
      if (number.signum() > 0 && number.stripTrailingZeros().scale() <= 0
          && number.compareTo(java.math.BigDecimal.valueOf(Integer.MAX_VALUE)) <= 0) {
        return number.intValueExact();
      }
    } catch (NumberFormatException | ArithmeticException e) {
      // reported below
    }
    throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS
        + "' must be a whole number of at least 1, e.g. 800, but is '" + text + "'.");
  }

  /**
   * The temperature {@code value} gives, read the same way at run time and at deployment, or
   * {@code null} when it is not set or blank.
   *
   * @throws AgentConnectorException naming the parameter, when it is no number of at least 0
   */
  public static Double temperatureOf(Object value) {
    String text = settingText(value);
    if (text == null) {
      return null;
    }
    try {
      double number = Double.parseDouble(text);
      if (number >= 0 && Double.isFinite(number)) {
        return number;
      }
    } catch (NumberFormatException e) {
      // reported below
    }
    throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_TEMPERATURE
        + "' must be a number of at least 0, e.g. 0.2, but is '" + text + "'.");
  }

  /**
   * The timeout {@code value} gives, read the same way at run time and at deployment, or
   * {@code null} when it is not set or blank.
   *
   * @throws AgentConnectorException naming the parameter, when it is no ISO 8601 duration of more
   *     than zero
   */
  public static java.time.Duration timeoutOf(Object value) {
    String text = settingText(value);
    if (text == null) {
      return null;
    }
    try {
      java.time.Duration duration = java.time.Duration.parse(text);
      if (!duration.isNegative() && !duration.isZero()) {
        return duration;
      }
    } catch (java.time.format.DateTimeParseException e) {
      // reported below
    }
    throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_TIMEOUT
        + "' must be an ISO 8601 duration of more than zero, e.g. PT90S, but is '" + text + "'.");
  }

  /** The input parameter {@code name} as a setting's text ({@link #settingText(Object)}). */
  private String parameterText(String name) {
    return settingText(getRequestParameter(name));
  }

  /**
   * A model setting as text, trimmed, or {@code null} when it is not set or blank: the template
   * writes an empty field as an empty text, and an expression may give a number. White space and
   * space characters count as blank at either end, a no-break space pasted into the field too.
   */
  public static String settingText(Object value) {
    if (value == null) {
      return null;
    }
    String text = value.toString();
    int start = 0;
    int end = text.length();
    while (start < end && isBlank(text.codePointAt(start))) {
      start += Character.charCount(text.codePointAt(start));
    }
    while (end > start && isBlank(text.codePointBefore(end))) {
      end -= Character.charCount(text.codePointBefore(end));
    }
    return start == end ? null : text.substring(start, end);
  }

  private static boolean isBlank(int codePoint) {
    return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
  }

  @Override
  public String getResponseSchema() {
    Object schema = getRequestParameter(AgentConnector.PARAM_NAME_RESPONSE_SCHEMA);
    if (schema instanceof Map || schema instanceof Collection) {
      try {
        return SCHEMA_WRITER.writeValueAsString(schema);
      } catch (JsonProcessingException e) {
        throw new AgentConnectorException("'" + AgentConnector.PARAM_NAME_RESPONSE_SCHEMA
            + "' cannot be written as JSON: " + e.getOriginalMessage(), e);
      }
    }
    return (schema == null) ? null : schema.toString();
  }

  @Override
  public String getOnModelRefusal() {
    String text = parameterText(AgentConnector.PARAM_NAME_ON_MODEL_REFUSAL);
    if (text == null || AgentConnector.ON_MODEL_REFUSAL_INCIDENT.equalsIgnoreCase(text)) {
      return AgentConnector.ON_MODEL_REFUSAL_INCIDENT;
    }
    if (AgentConnector.ON_MODEL_REFUSAL_ERROR.equalsIgnoreCase(text)) {
      return AgentConnector.ON_MODEL_REFUSAL_ERROR;
    }
    throw new AgentConnectorException("'On a model refusal' ("
        + AgentConnector.PARAM_NAME_ON_MODEL_REFUSAL + ") must be '"
        + AgentConnector.ON_MODEL_REFUSAL_INCIDENT + "' or '"
        + AgentConnector.ON_MODEL_REFUSAL_ERROR + "', but is '" + text + "'.");
  }

  // ── Chat memory getters ────────────────────────────────────────────────────

  @Override
  public boolean isUseChatMemory() {
    Object val = getRequestParameter(AgentConnector.PARAM_NAME_USE_CHAT_MEMORY);
    if (val == null) return false;
    if (val instanceof Boolean) return (Boolean) val;
    return Boolean.parseBoolean(val.toString());
  }

  @Override
  public String getMemoryId() {
    return getRequestParameter(AgentConnector.PARAM_NAME_MEMORY_ID);
  }

  @Override
  public int getChatMemoryMaxMessages() {
    Object val = getRequestParameter(AgentConnector.PARAM_NAME_CHAT_MEMORY_MAX_MESSAGES);
    if (val == null) return AgentConnectorConstants.DEFAULT_CHAT_MEMORY_MAX_MESSAGES;
    if (val instanceof Integer) return (Integer) val;
    return Integer.parseInt(val.toString());
  }

  @Override
  public Boolean getPersistChatLog() {
    Object val = getRequestParameter(AgentConnector.PARAM_NAME_PERSIST_CHAT_LOG);
    if (val == null) return null;
    if (val instanceof Boolean) return (Boolean) val;
    String s = val.toString().trim();
    if (s.isEmpty()) return null;
    return Boolean.parseBoolean(s);
  }

  // ── RAG / pgvector getters ─────────────────────────────────────────────────

  @Override
  public String getPgHost() {
    return getRequestParameter(AgentConnector.PARAM_NAME_PG_HOST);
  }

  @Override
  public String getPgPort() {
    String port = getRequestParameter(AgentConnector.PARAM_NAME_PG_PORT);
    return (port != null) ? port : AgentConnectorConstants.DEFAULT_PG_PORT;
  }

  @Override
  public String getPgDatabase() {
    return getRequestParameter(AgentConnector.PARAM_NAME_PG_DATABASE);
  }

  @Override
  public String getPgUser() {
    return getRequestParameter(AgentConnector.PARAM_NAME_PG_USER);
  }

  @Override
  public String getPgPassword() {
    return getRequestParameter(AgentConnector.PARAM_NAME_PG_PASSWORD);
  }

  @Override
  public String getPgTable() {
    String table = getRequestParameter(AgentConnector.PARAM_NAME_PG_TABLE);
    return (table != null) ? table : AgentConnectorConstants.DEFAULT_PG_TABLE;
  }

  @Override
  public int getMaxRagResults() {
    Object val = getRequestParameter(AgentConnector.PARAM_NAME_MAX_RAG_RESULTS);
    if (val == null) return AgentConnectorConstants.DEFAULT_MAX_RAG_RESULTS;
    if (val instanceof Integer) return (Integer) val;
    return Integer.parseInt(val.toString());
  }

  @Override
  public double getMinRagScore() {
    Object val = getRequestParameter(AgentConnector.PARAM_NAME_MIN_RAG_SCORE);
    if (val == null) return AgentConnectorConstants.DEFAULT_MIN_RAG_SCORE;
    if (val instanceof Double) return (Double) val;
    return Double.parseDouble(val.toString());
  }

  @Override
  public int getEmbeddingDimension() {
    Object val = getRequestParameter(AgentConnector.PARAM_NAME_EMBEDDING_DIMENSION);
    if (val == null) return AgentConnectorConstants.DEFAULT_EMBEDDING_DIMENSION;
    if (val instanceof Integer) return (Integer) val;
    return Integer.parseInt(val.toString());
  }

  @Override
  public String getEmbeddingModelName() {
    return getRequestParameter(AgentConnector.PARAM_NAME_EMBEDDING_MODEL_NAME);
  }

  @Override
  protected boolean isRequestValid() {
    // {@code instruction} is optional: when empty, {@link AgentConnectorImpl}
    // falls back to the bundled default system prompt.
    return getAgentName() != null && !getAgentName().isEmpty()
        && getMessage() != null && !getMessage().isEmpty();
  }

}
