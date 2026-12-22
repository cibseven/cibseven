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
package org.cibseven.connect.ai.agent;

import org.cibseven.connect.spi.Connector;

/**
 * Marker interface and constants for the LangChain4j agent connector.
 *
 * <p>Use the connector ID {@value #ID} in a BPMN service task. The example below
 * shows every supported input/output parameter; only {@code agentName} and
 * {@code message} are required, the rest are optional. When {@code instruction}
 * is empty, the bundled default system prompt from
 * {@code /org/cibseven/connect/ai/agent/default-instruction.txt} is used; when
 * the connector drives an agentic ad hoc sub process, the one from
 * {@code /org/cibseven/connect/ai/agent/default-instruction-adhoc.txt}.
 * <pre>{@code
 * <camunda:connector>
 *     <camunda:connectorId>cibseven-ai-agent</camunda:connectorId>
 *     <camunda:inputOutput>
 *       <!-- Core agent configuration -->
 *       <camunda:inputParameter name="agentName">my-agent</camunda:inputParameter>
 *       <camunda:inputParameter name="agentDescription">Customer support agent</camunda:inputParameter>
 *       <camunda:inputParameter name="instruction">You are a helpful assistant.</camunda:inputParameter>
 *       <camunda:inputParameter name="instructionMode">append</camunda:inputParameter>
 *       <camunda:inputParameter name="model">gpt-6-luna</camunda:inputParameter>
 *       <camunda:inputParameter name="message">${userMessage}</camunda:inputParameter>
 *
 *       <!-- Process context: allowlist of variable NAMES (not expressions).
 *            Everything listed is required; the second list names the exceptions. -->
 *       <camunda:inputParameter name="contextVariables">orderId,totalAmount,escalationReason</camunda:inputParameter>
 *       <camunda:inputParameter name="optionalContextVariables">escalationReason</camunda:inputParameter>
 *
 *       <!-- LLM endpoint. No apiKey: the connector reads OPENAI_API_KEY from the server's
 *            environment. A key in a process variable is stored in the database and, at
 *            history level audit or full, in the history tables; a key or token written here,
 *            in customHeaders or in mcpServers, is stored in the BPMN XML of the deployment. -->
 *       <camunda:inputParameter name="baseUrl">http://localhost:11434/v1</camunda:inputParameter>
 *       <camunda:inputParameter name="customHeaders">{"X-Tenant": "acme"}</camunda:inputParameter>
 *
 *       <!-- Reasoning controls -->
 *       <camunda:inputParameter name="reasoningEffort">medium</camunda:inputParameter>
 *       <camunda:inputParameter name="reasoningSummary">auto</camunda:inputParameter>
 *
 *       <!-- Structured answer: JSON, checked against this schema; without it the answer is text -->
 *       <camunda:inputParameter name="responseSchema">{"type": "object", "properties": {"decision": {"enum": ["approve", "reject"]}}, "required": ["decision"]}</camunda:inputParameter>
 *
 *       <!-- Model settings: an empty one is not sent -->
 *       <camunda:inputParameter name="maxOutputTokens">800</camunda:inputParameter>
 *       <camunda:inputParameter name="temperature">0.2</camunda:inputParameter>
 *       <camunda:inputParameter name="timeout">PT90S</camunda:inputParameter>
 *       <!-- A refused model call: an incident, or the BPMN error responseBlocked or
 *            contextWindowExceeded -->
 *       <camunda:inputParameter name="onModelRefusal">error</camunda:inputParameter>
 *
 *       <!-- Tools: Java @Tool classes -->
 *       <camunda:inputParameter name="toolClasses">com.example.WeatherTools,com.example.CalendarTools</camunda:inputParameter>
 *
 *       <!-- Tools: MCP servers (JSON array) -->
 *       <camunda:inputParameter name="mcpServers">
 *         [
 *           {"url": "http://server1/mcp", "headers": {"X-Tenant": "acme"}},
 *           {"url": "http://server2/mcp"}
 *         ]
 *       </camunda:inputParameter>
 *
 *       <!-- Chat memory (e.g. human-feedback loop) -->
 *       <camunda:inputParameter name="useChatMemory">true</camunda:inputParameter>
 *       <camunda:inputParameter name="memoryId">${execution.getVariable('memoryId')}</camunda:inputParameter>
 *       <camunda:inputParameter name="chatMemoryMaxMessages">20</camunda:inputParameter>
 *
 *       <!-- EU AI Act audit -->
 *       <camunda:inputParameter name="persistChatLog">true</camunda:inputParameter>
 *
 *       <!-- RAG / pgvector embedding store. pgPassword is left out: in a process variable or
 *            written here it would be stored as above, and there is no server-side place for
 *            it yet. -->
 *       <camunda:inputParameter name="pgHost">localhost</camunda:inputParameter>
 *       <camunda:inputParameter name="pgPort">5432</camunda:inputParameter>
 *       <camunda:inputParameter name="pgDatabase">vectors</camunda:inputParameter>
 *       <camunda:inputParameter name="pgUser">postgres</camunda:inputParameter>
 *       <camunda:inputParameter name="pgTable">embeddings</camunda:inputParameter>
 *       <camunda:inputParameter name="maxRagResults">5</camunda:inputParameter>
 *       <camunda:inputParameter name="minRagScore">0.7</camunda:inputParameter>
 *       <camunda:inputParameter name="embeddingDimension">384</camunda:inputParameter>
 *       <camunda:inputParameter name="embeddingModelName">text-embedding-3-small</camunda:inputParameter>
 *
 *       <!-- Output -->
 *       <camunda:outputParameter name="agentOutput">${output}</camunda:outputParameter>
 *       <camunda:outputParameter name="agentOutput_aiMeta">${outputAiMeta}</camunda:outputParameter>
 *       <camunda:outputParameter name="agentResult">${outputJson}</camunda:outputParameter>
 *       <camunda:outputParameter name="memoryId">${memoryId}</camunda:outputParameter>
 *     </camunda:inputOutput>
 * </camunda:connector>
 * }</pre>
 *
 * <p>The chat log is persisted automatically into process-scoped variables named
 * {@code AGENT_CONNECTOR_LOG_PREFIX + <activityId> + "~" + <eventSeq>}, the
 * {@code eventSeq} padded with zeros to ten digits, one per model call, written once
 * on the {@code response} or {@code error} event that ends it; the {@code request}
 * event and any {@code retrieval} before it are part of that chunk. Precisely, a chunk
 * holds the events since the last write: a failed retrieval is written at once, as a
 * chunk of its own; what no model call's end wrote is written as one when the
 * invocation ends; and after a write that failed, the next chunk holds that model
 * call's events too. Numbering continues across invocations of the same service task, so they
 * form a single timeline when the chunks are read in the order of their names, after a
 * variable {@code AGENT_CONNECTOR_LOG_PREFIX + <activityId>} written before chunking
 * (see {@link AgentConnectorConstants#AGENT_CONNECTOR_LOG_CHUNK_SEPARATOR}).
 * The chat log is not exposed as an output parameter because its serialised form
 * regularly exceeds the {@code VARCHAR(4000)} limit of Camunda's TEXT_ column.
 *
 * <p><b>Upgrading:</b> versions before CIB7-2156 kept the chat log of an activity in
 * the single variable {@code AGENT_CONNECTOR_LOG_PREFIX + <activityId>}. Anything that
 * reads chat logs by that prefix (the webclient's AI chat view, custom audit exports)
 * has to read the chunks as described at
 * {@link AgentConnectorConstants#AGENT_CONNECTOR_LOG_CHUNK_SEPARATOR}, and so has to
 * be updated together with the connector; an older reader shows each model call as an
 * activity of its own.
 *
 * <p>An activity has about as many chat-log variables as it made model calls, and
 * every one of them is loaded whenever all variables of the process instance are
 * (a variables tab, {@code GET /process-instance/{id}/variables}). They hold, taken
 * together, what the single variable held before; their history, at level
 * {@code full}, now grows with the events rather than with their square.
 * {@code persistChatLog=false}, or the {@code chatLogVariable.enabled} setting, turns
 * them off where the audit trail goes to an external sink instead.
 *
 * <p>A chunk's name, {@code AGENT_CONNECTOR_LOG_PREFIX + <activityId> + "~"} and ten digits,
 * has to fit into the 255 bytes (UTF-8) the engine stores as a variable name, so
 * that it fits on a database counting the column in bytes (DB2) as well. An activity id of
 * at most 218 ASCII characters fits (fewer where it has other characters); a longer one
 * gets no chat log, with a warning, rather than failing the invocation.
 */
public interface AgentConnector extends Connector<AgentRequest> {

  /** Connector ID used in {@code <camunda:connectorId>}. */
  String ID = "cibseven-ai-agent";

  // ── Input parameter names ──────────────────────────────────────────────────

  /** Required. Logical name of the agent (passed to {@code LlmAgent.builder().name()}). */
  String PARAM_NAME_AGENT_NAME = "agentName";

  /** Optional. Human-readable description of the agent. */
  String PARAM_NAME_AGENT_DESCRIPTION = "agentDescription";

  /**
   * Optional. System instruction for the LLM. When {@code null} or empty,
   * the connector falls back to the bundled default prompt at
   * {@code /org/cibseven/connect/ai/agent/default-instruction.txt}, which
   * describes the generic CIB seven agent role and its possible capabilities
   * (tools, RAG, chat memory, reasoning); when the connector drives an agentic
   * ad hoc sub process, at
   * {@code /org/cibseven/connect/ai/agent/default-instruction-adhoc.txt}, which
   * describes an agent that runs the sub process. Override this parameter to specialise
   * the agent for a concrete task. See {@link #PARAM_NAME_INSTRUCTION_MODE} for
   * how this value is combined with the bundled default.
   */
  String PARAM_NAME_INSTRUCTION = "instruction";

  /**
   * Optional. Controls how the caller-supplied {@link #PARAM_NAME_INSTRUCTION}
   * is combined with the bundled default system prompt. Allowed values:
   * <ul>
   *   <li>{@code "replace"} (default) — the bundled default is discarded and
   *       only {@code instruction} is sent to the LLM. Matches the historical
   *       behaviour.</li>
   *   <li>{@code "append"} — the bundled default is sent first, followed by
   *       {@code instruction}, separated by a blank line.</li>
   *   <li>{@code "prepend"} — {@code instruction} is sent first, followed by
   *       the bundled default, separated by a blank line.</li>
   * </ul>
   * When {@code instruction} is empty the mode is ignored — only the bundled
   * default is used. An unknown value causes the connector to reject the
   * request with {@code AgentConnectorException}.
   */
  String PARAM_NAME_INSTRUCTION_MODE = "instructionMode";

  /**
   * Optional. LLM model identifier (e.g. {@code gpt-6-luna}, {@code claude-opus-4.7},
   * {@code gemma-4-26b}; on OpenRouter prefix with provider, e.g. {@code openai/gpt-6-luna}).
   * Defaults to {@value AgentConnectorConstants#DEFAULT_MODEL}.
   */
  String PARAM_NAME_MODEL = "model";

  /** Required. The user message to send to the agent. */
  String PARAM_NAME_MESSAGE = "message";

  /**
   * Optional. Comma-separated list of fully qualified class names whose
   * {@code @Tool}-annotated methods are registered with the agent.
   * Each class must have a public no-arg constructor.
   * Example: {@code "com.example.WeatherTools,com.example.CalendarTools"}
   */
  String PARAM_NAME_TOOL_CLASSES = "toolClasses";

  /**
   * Optional. OpenAI-compatible base URL (e.g. for Ollama: {@code "http://localhost:11434/v1"}
   * or Azure OpenAI endpoints). When omitted, {@code OPENAI_BASE_URL} or the OpenAI API is used.
   * Other endpoints get no {@code OPENAI_API_KEY}, only {@link #PARAM_NAME_API_KEY}.
   */
  String PARAM_NAME_BASE_URL = "baseUrl";

  /**
   * Optional. Leave it unset to use the server's key (environment variable
   * {@code OPENAI_API_KEY}). Do not pass a key in a process variable: it is stored in the
   * database and, at history level audit or full, in the history tables. Do not write it into
   * the BPMN XML either: it is stored in the deployment.
   * The server's key is sent only to the endpoint configured in {@code OPENAI_BASE_URL}
   * (or to OpenAI if none is configured); a {@link #PARAM_NAME_BASE_URL} pointing elsewhere
   * gets no key unless the endpoint has its own.
   */
  String PARAM_NAME_API_KEY = "apiKey";

  /**
   * Optional. Custom HTTP headers attached to every request sent to the OpenAI-compatible
   * endpoint. Format: JSON object of {@code String} → {@code String} pairs.
   * Example: {@code {"X-Tenant": "acme"}}. A key or token written here is stored in the BPMN XML
   * of the deployment, and one read from a process variable is stored with the variable: there
   * is no server-side place for it yet.
   */
  String PARAM_NAME_CUSTOM_HEADERS = "customHeaders";

  /**
   * Optional. JSON array describing one or more MCP (Model Context Protocol)
   * servers, each with its own URL and (optional) custom HTTP headers. Tools
   * exposed by each server are registered with the agent in addition to any
   * {@code toolClasses}.
   *
   * <p>Each entry must have a {@code url} string; {@code headers} is an optional
   * object of {@code String} → {@code String} pairs. Example:
   * <pre>{@code
   * [
   *   {"url": "http://server1/mcp", "headers": {"X-Tenant": "acme"}},
   *   {"url": "http://server2/mcp"}
   * ]
   * }</pre>
   * A key or token in {@code headers} is stored in the BPMN XML of the deployment, and one read
   * from a process variable is stored with the variable: there is no server-side place for it
   * yet.
   */
  String PARAM_NAME_MCP_SERVERS = "mcpServers";

  // ── Process context input parameter names ─────────────────────────────────

  /**
   * Optional. Comma-separated allowlist of process-variable <em>names</em> whose
   * values are rendered into a structured {@code <process-context>} block and
   * appended to the system prompt. Empty (the default) means no context is
   * passed — the agent sees exactly what {@link #PARAM_NAME_MESSAGE} carries,
   * which is the behaviour of every release before this parameter existed.
   *
   * <p>Names, not {@code ${expressions}}: the Connect boundary unwraps every
   * {@code TypedValue} before the connector runs, so an expression would arrive
   * stripped of its type (and, for files, of filename and mime type). The
   * connector reads {@code execution.getVariableTyped(name, false)} itself, so
   * types survive and {@code null} stays distinguishable from an empty string.
   *
   * <p>Example: {@code "orderId,customerName,totalAmount"}
   *
   * <p>Every name listed here is <b>required</b> unless it also appears in
   * {@link #PARAM_NAME_OPTIONAL_CONTEXT_VARIABLES}: if it cannot reach the model,
   * the activity fails and the agent is not invoked. That default is deliberate —
   * declaring a variable means the task needs it, and the alternative (proceeding
   * over missing data) fails silently.
   *
   * <p>Variables holding files or raw bytes are rendered as a descriptor, never
   * as content. Values are escaped and capped: at
   * {@value AgentConnectorConstants#DEFAULT_MAX_CONTEXT_VALUE_CHARS} characters
   * per value, counted on the value itself, and
   * {@value AgentConnectorConstants#DEFAULT_MAX_CONTEXT_BLOCK_CHARS} for the
   * whole block. A required value is sent whole or the activity fails, naming it
   * and its length; an optional one is sent cut. Cuts and omissions are visible
   * in the block and in the {@code context} audit event.
   *
   * <p><b>Access:</b> the declared variables are process data, read like any
   * other service task reads them — no user's permissions are checked, whoever
   * triggered the task and whether it runs synchronously or as a job. The same
   * holds for {@link #PARAM_NAME_DOCUMENTS}. The declaration is the control.
   *
   * <p><b>Security:</b> everything listed here goes to the model provider as it
   * is, so list only what the model may see. Tokens, passwords and keys belong in
   * system variables (environment or system properties), as the connector's own
   * {@code OPENAI_API_KEY} does, not in process variables listed here — in
   * particular, do not build this list from all variable names. The connector's
   * own variables (chat log, chat memory) are not meant to be listed either.
   * Process variables also routinely hold user- or document-sourced text, which
   * becomes part of the prompt of a possibly tool-enabled agent.
   */
  String PARAM_NAME_CONTEXT_VARIABLES = "contextVariables";

  /**
   * Optional. Comma-separated subset of {@link #PARAM_NAME_CONTEXT_VARIABLES}
   * that is allowed to be missing. Such a variable renders as {@code (absent)},
   * {@code null} or {@code (unreadable)}, whichever applies, and the agent runs
   * on; everything else declared fails the activity when it cannot reach the
   * model.
   *
   * <p>Use it for context that legitimately exists on only some paths — an
   * escalation reason written by a branch that is often skipped, a decision from
   * a previous loop iteration, an answer to an optional enquiry. Requiring those
   * would force the modeler to pre-initialise them, which collapses the
   * {@code (absent)} / empty distinction this block exists to preserve.
   *
   * <p>This list is a pure <em>modifier</em>: it never adds a name to the
   * allowlist. A name listed here but absent from
   * {@link #PARAM_NAME_CONTEXT_VARIABLES} is ignored with a warning, so there is
   * exactly one place that decides what the agent sees.
   *
   * <p>Note that an <em>empty string</em> counts as a value. A required variable
   * fails the activity in five cases, not only when it was never written: it is
   * not set, it holds {@code null}, it cannot be read, its value is longer than
   * {@value AgentConnectorConstants#DEFAULT_MAX_CONTEXT_VALUE_CHARS} characters,
   * or it was omitted because the block reached
   * {@value AgentConnectorConstants#DEFAULT_MAX_CONTEXT_BLOCK_CHARS} characters.
   * List a variable here if any of these is acceptable for the task; a value that
   * is too long is then sent cut, with a marker.
   */
  String PARAM_NAME_OPTIONAL_CONTEXT_VARIABLES = "optionalContextVariables";

  // ── Document input parameter names ────────────────────────────────────────

  /**
   * Optional. Comma-separated list of process-variable <em>names</em> holding
   * files that are sent to the model with {@link #PARAM_NAME_MESSAGE}, which
   * must then not be empty. PDFs and images go as native attachments — a PDF as
   * a PDF, an image as an image, rather than as text spliced into the prompt.
   * Text, JSON, XML and YAML documents are the exception: they are inserted into
   * the prompt as a delimited block and count in full as input tokens.
   *
   * <p>Accepts {@code FileValue} variables (which carry filename and mime type)
   * and {@code BytesValue} variables (which carry neither, so their mime type
   * has to come from {@link #PARAM_NAME_DOCUMENT_MIME_TYPES}).
   *
   * <p>Names, not {@code ${expressions}} — and here the reason is not just type
   * loss: Connect hands over {@code FileValue.getValue()}, which is a bare
   * {@code InputStream}, so filename and mime type are already gone, and the
   * request-parameter accessor is an unchecked cast that would fail with a
   * {@code ClassCastException} rather than a usable message.
   *
   * <p>Every declared document must exist. Unlike
   * {@link #PARAM_NAME_CONTEXT_VARIABLES} there is no optional variant: an
   * agent asked to read an invoice that was not attached is not working on
   * degraded input, it is working on a different task.
   *
   * <p>Read as process data without a permission check, like
   * {@link #PARAM_NAME_CONTEXT_VARIABLES}; see there.
   *
   * <p>With chat memory, the documents belong to this turn only: memory keeps
   * the text of the user message, not the attachments, so a later turn on the
   * same memory id does not see them unless it declares them again. RAG content
   * retrieved for such a turn is not kept in memory either.
   *
   * <p>Example: {@code "invoicePdf,signatureScan"}
   */
  String PARAM_NAME_DOCUMENTS = "documents";

  /**
   * Optional. JSON object of variable name → mime type, used when a document's
   * own metadata does not say what it is, or to override it.
   *
   * <p>Required for every {@code BytesValue} variable listed in
   * {@link #PARAM_NAME_DOCUMENTS}: raw bytes carry no mime type, and guessing
   * one from the leading bytes would fail silently when it guesses wrong.
   *
   * <p>Example: {@code {"scan": "image/png", "report": "application/pdf"}}
   */
  String PARAM_NAME_DOCUMENT_MIME_TYPES = "documentMimeTypes";

  /**
   * Optional. Detail level requested for image attachments — {@code AUTO}
   * (default), {@code LOW} or {@code HIGH}. Higher levels cost more input tokens.
   * Ignored for non-image documents.
   *
   * <p>LangChain4j also defines {@code MEDIUM} and {@code ULTRA_HIGH}, but its
   * OpenAI mapping — on the chat-completions and the Responses path alike —
   * throws on both, so they are rejected here instead of at the first model call.
   */
  String PARAM_NAME_DOCUMENT_DETAIL_LEVEL = "documentDetailLevel";

  /**
   * Optional. Reasoning effort hint for reasoning-capable models
   * (e.g. {@code "none"}, {@code "low"}, {@code "medium"}, {@code "high"}).
   * Allowed values are model-dependent; a value that is not blank is forwarded as-is to the
   * OpenAI builder.
   *
   * <p>When empty or blank, the connector sends {@code "none"} for
   * {@link AgentConnectorConstants#DEFAULT_MODEL} on
   * {@link AgentConnectorConstants#DEFAULT_BASE_URL} over Chat Completions (no
   * {@link #PARAM_NAME_REASONING_SUMMARY}) when tools are sent, because OpenAI rejects tools
   * there otherwise. In every other case the server default from
   * {@link AgentConnectorConstants#DEFAULT_REASONING_EFFORT_PROPERTY} or
   * {@link AgentConnectorConstants#DEFAULT_REASONING_EFFORT_ENV_VAR} applies, and without one
   * nothing is sent. The caller's request keeps its own value after the call.
   */
  String PARAM_NAME_REASONING_EFFORT = "reasoningEffort";

  /**
   * Optional. Enables reasoning-summary text in {@code AiMessage.thinking()}
   * (e.g. {@code "auto"}, {@code "concise"}, {@code "detailed"}).
   * Setting this value switches the connector to the OpenAI <em>Responses API</em>
   * ({@code OpenAiResponsesChatModel}), which is required for reasoning summaries.
   * Allowed values are model-dependent and forwarded as-is to the OpenAI builder.
   */
  String PARAM_NAME_REASONING_SUMMARY = "reasoningSummary";

  // ── Structured answer input parameter names (CIB7-2170) ──────────────────

  /**
   * Optional. A JSON Schema (a JSON object, as text) the agent's answer must match. Empty or unset,
   * the answer is text, as it always was. Set, the model is asked for JSON matching it with every
   * call — as the provider's structured output under the name {@code response}, and in the system
   * prompt — and the final answer is parsed and checked against the schema here:
   * {@link #PARAM_NAME_OUTPUT_JSON} holds it as a value an expression can read,
   * {@link #PARAM_NAME_OUTPUT} keeps the text. A schema that is no JSON object, or no schema the
   * validator can read or that breaks the rules of draft 2020-12 (such as a misspelt
   * {@code type}), or whose length or count ({@code minLength}, {@code maxLength},
   * {@code minItems}, {@code maxItems}, {@code minContains}, {@code maxContains},
   * {@code minProperties}, {@code maxProperties}) is no whole number or more than 2147483647,
   * which the validator cannot check, fails the activity before the model is asked, wherever it
   * stands (also in {@code default} or {@code examples}, which a {@code $ref} can reach);
   * so does one whose {@code $ref} leads back to itself at its root. A {@code $ref} cycle met
   * only for some answers (below {@code properties} or {@code items}, or behind a branch such as
   * {@code then}, {@code anyOf} or {@code dependentSchemas}) makes every answer that reaches it
   * invalid.
   *
   * <p>Checked here because no provider guarantees it: OpenAI's strict mode is not used, since it
   * refuses most schemas that do not list every property as required. JSON Schema draft 2020-12
   * only: a {@code $schema} that names another dialect fails the activity. {@code format} is
   * checked, with or without {@code $schema}, as the validator json-sKema checks it:
   * {@code date}, {@code date-time} and {@code time} as RFC 3339 has them, a time with its offset
   * ({@code Z} or {@code +01:00}), but with at most nine digits of a second; {@code duration},
   * {@code email}, {@code ipv4}, {@code ipv6}, {@code uri} and {@code uuid}. Some of them, leap
   * seconds included, are checked more loosely or more strictly than their standards. Any other
   * format, such as {@code hostname}, is not. json-sKema compares {@code minimum},
   * {@code maximum} and their exclusive forms as doubles: a number in the answer that is the
   * same double as such a bound without being the same number (an integer beyond ±2^53, a bound
   * or an answer with more digits than a double holds, or one too small for a double) makes the
   * answer invalid, as it cannot be checked exactly. A fraction in {@code multipleOf},
   * {@code const} or {@code enum} is checked on the double it rounds to. A number in the answer
   * written with a fraction or an exponent is checked as the double it rounds to: up to 2^53 a
   * whole one is that integer, for {@code "type": "integer"} and {@code uniqueItems} too
   * ({@code 1e9} is an integer, and {@code [1, 1.0]} holds the same item twice). Past 2^53 such a
   * number is no integer, and {@code uniqueItems} takes {@code 1e20} and
   * {@code 100000000000000000000} for different items. A {@code $ref} reaches the schema itself only, nothing
   * is loaded from the network, the class path or a file. The model gets the schema without
   * {@code $schema}, which some providers refuse.
   *
   * <p>{@code pattern} and {@code patternProperties} are matched by Java's regex engine, in the
   * job's thread and without a time limit. A pattern that backtracks on some strings, such as
   * {@code ^(a+)+$} with nested quantifiers, can keep that thread busy for a very long time on an
   * answer the model is led to write; write patterns without nested quantifiers.
   *
   * <p>Written into the input parameter, the schema text is an expression: where the schema itself
   * holds <code>#&#123;</code> or <code>$&#123;</code>, such as in a {@code pattern}, write
   * <code>\#&#123;</code> or <code>\$&#123;</code>. Backslashes not followed by one of these,
   * JSON's {@code \\} included, stay as they are.
   *
   * <p>Providers take only part of JSON Schema as structured output: OpenAI asks for an object at
   * the root ({@code "type": "object"}); Anthropic, reached directly or through Bedrock, asks for
   * {@code "additionalProperties": false} on every object and refuses some keywords. A schema the
   * provider refuses fails the model call.
   *
   * <p>An answer that is no JSON, does not match the schema, or that the model cut off (it stopped
   * at its output token limit, also where what came back matches) is no incident:
   * <ul>
   *   <li>on a service task the connector throws a BPMN error with the code
   *       {@value #ERROR_CODE_INVALID_RESPONSE}, its message the reason and the start of the
   *       answer, if there is any, for an error boundary event to catch. For a BPMN error nothing
   *       catches the engine ends the path as if the task had completed, with only a line in the
   *       log at INFO, and the instance looks completed; so a model is refused at deployment
   *       unless a boundary error event on the task or on a scope around it, or an error event
   *       sub process, catches this code or every error; an error event sub process the task is
   *       inside of does not count, the engine skips it. A process whose caller catches it on its
   *       call activity, which the check cannot see, sets the task's property
   *       {@code cibseven.agent.invalidResponse} to {@code caughtByCaller} (in the element
   *       template "Invalid answer caught by"). The check is made for this connector on a service
   *       task, for a {@code responseSchema} given as an expression too, since it may hold a schema
   *       at run time; code that calls the connector itself is not checked. With
   *       {@code enableExceptionsAfterUnhandledBpmnError} set no handler is required (an unknown
   *       value of the property is still refused): an error nothing catches is an exception whose message holds the BPMN error's; in a job it is retried,
   *       the model asked again, and the job's failure and incident keep the start of that
   *       message, its stack trace all of it;</li>
   *   <li>for the agent of an agentic ad hoc sub process the turn ends with the outcome
   *       {@code invalidResponse}, the text in {@code output}, {@code outputJson} null and the
   *       reason in {@code invalidResponseReason}, as in the BPMN error's message: that the
   *       answer is no JSON, where and why it does not match the schema, or that it was cut off,
   *       and the start of the answer with it, if there is any. Without output parameters the
   *       parsed answer goes to {@code agentOutputJson} and the reason to
   *       {@code agentInvalidResponseReason}, both written after every turn that answers or reaches
   *       a limit: the answer null in a turn without a valid one, the reason null unless the
   *       outcome is {@code invalidResponse}. Only the answer that ends the agent's work is JSON:
   *       while work it started still runs and it has not called {@code completeScope}, it answers
   *       in text, unchecked, the outcome is {@code waiting} and {@code outputJson} null.</li>
   * </ul>
   * The whole answer is in the chat log either way. An answer the provider's content filter
   * stopped is no such answer: it is a refused model call,
   * {@value #ERROR_CODE_RESPONSE_BLOCKED}, see {@link #PARAM_NAME_ON_MODEL_REFUSAL}.
   *
   * <p>Example:
   * {@code {"type":"object","properties":{"decision":{"enum":["approve","reject"]},
   * "amount":{"type":"number"}},"required":["decision"],"additionalProperties":false}}
   */
  String PARAM_NAME_RESPONSE_SCHEMA = "responseSchema";

  /**
   * The code of the BPMN error a service task throws when the answer is not the JSON that
   * {@link #PARAM_NAME_RESPONSE_SCHEMA} asked for, or the model cut it off, also where what came
   * back matches; also the outcome of an agentic turn in that case.
   */
  String ERROR_CODE_INVALID_RESPONSE = "invalidResponse";

  /**
   * The code of a model call the provider refused for what it holds: the provider's content
   * filter, a gateway's guardrail, or the model's own refusal. It is recognised whether the
   * provider answers with an error (HTTP 400, or 403 for a moderation that flagged the input) or
   * with an answer that the filter stopped or that is a refusal. With
   * {@link #PARAM_NAME_ON_MODEL_REFUSAL} set to {@value #ON_MODEL_REFUSAL_ERROR}, a service task
   * throws a BPMN error with this code, the reason in its message; with the property
   * {@code cibseven.agentic.onModelRefusal} set to {@code outcome}, an agentic ad hoc sub process
   * ends the turn with this code as its outcome. Otherwise the call fails like any failed model
   * call, with a message that names this code: the job is retried and ends in an incident. See
   * {@code ModelRejections} in the implementation for what is recognised.
   */
  String ERROR_CODE_RESPONSE_BLOCKED = "responseBlocked";

  /**
   * The code of a model call whose request does not fit the model's context window: the
   * provider answers HTTP 400 and says so. With {@link #PARAM_NAME_ON_MODEL_REFUSAL} set to
   * {@value #ON_MODEL_REFUSAL_ERROR}, a service task throws a BPMN error with this code, the
   * reason in its message; with the property {@code cibseven.agentic.onModelRefusal} set to
   * {@code outcome}, an agentic ad hoc sub process ends the turn with this code as its outcome.
   * Otherwise the call fails like any failed model call, with a message that names this code: the
   * job is retried and ends in an incident. See {@code ModelRejections} in the implementation for
   * what is recognised.
   */
  String ERROR_CODE_CONTEXT_WINDOW_EXCEEDED = "contextWindowExceeded";

  // ── Model settings input parameter names ──────────────────────────────────

  /**
   * Optional. The most tokens the model may write in one answer, a whole number of at least 1;
   * for a reasoning model it includes the reasoning. Sent as {@code max_completion_tokens} on the
   * Chat Completions API and as {@code max_output_tokens} on the Responses API. Empty or blank,
   * nothing is sent and the provider's default applies.
   */
  String PARAM_NAME_MAX_OUTPUT_TOKENS = "maxOutputTokens";

  /**
   * Optional. The sampling temperature, a number of at least 0. Empty or blank, nothing is sent:
   * many reasoning models refuse any value but their default.
   */
  String PARAM_NAME_TEMPERATURE = "temperature";

  /**
   * Optional. How long one attempt of a model call may take, as an ISO 8601 duration of more than
   * zero, e.g. {@code PT90S}. Empty or blank: 60 seconds per attempt on the Chat Completions API,
   * which tries a call up to three times, and
   * {@link AgentConnectorConstants#DEFAULT_RESPONSES_API_TIMEOUT} on the Responses API, which tries
   * it once. When the call runs in a job, keep the attempts under the job executor's lock time.
   * It bounds the wait until the answer starts (connecting, then the response): an answer that
   * stops after it has started is not cut.
   */
  String PARAM_NAME_TIMEOUT = "timeout";

  /**
   * Optional. What a service task does when the provider refuses a model call
   * ({@value #ERROR_CODE_RESPONSE_BLOCKED}, {@value #ERROR_CODE_CONTEXT_WINDOW_EXCEEDED}):
   * {@value #ON_MODEL_REFUSAL_INCIDENT}, the default when it is empty, or
   * {@value #ON_MODEL_REFUSAL_ERROR}, written as text. Any other text refuses the deployment, and
   * so does an expression, a script, a list or a map. A value read when the task runs, which a
   * definition deployed earlier may still hold, fails the task before the model is asked unless it
   * is one of the two. Every other failure of a model call, such as a wrong key, a rate limit, a
   * server error or a setting the model refuses, stays an incident.
   *
   * <p>With {@value #ON_MODEL_REFUSAL_ERROR} the deployment needs an error handler that catches
   * both codes: a boundary error event on the task that catches every error, or one for each
   * code, or one on an enclosing sub process, or an error event sub process around the task.
   * The engine would end the path silently for an error nothing catches, so a model without one
   * is refused. With chat memory, a refusal of the task's first model call leaves the
   * conversation as it was before the task. Where a call before it was answered, the conversation
   * keeps that exchange, the tool calls that ran and their results, so a later call does not run
   * them again.
   *
   * <p>Not read on the agent of an agentic ad hoc sub process: there the scope's property
   * {@code cibseven.agentic.onModelRefusal} decides, {@code incident} or {@code outcome}, where a
   * refused call ends the turn with its code as the outcome.
   */
  String PARAM_NAME_ON_MODEL_REFUSAL = "onModelRefusal";

  /**
   * {@link #PARAM_NAME_ON_MODEL_REFUSAL}: a refused model call fails like any failed model call;
   * in a job it is retried and ends in an incident. The default.
   */
  String ON_MODEL_REFUSAL_INCIDENT = "incident";

  /**
   * {@link #PARAM_NAME_ON_MODEL_REFUSAL}: a refused model call throws a BPMN error whose code is
   * {@value #ERROR_CODE_RESPONSE_BLOCKED} or {@value #ERROR_CODE_CONTEXT_WINDOW_EXCEEDED} and whose
   * message gives the reason, for an error boundary event to catch.
   */
  String ON_MODEL_REFUSAL_ERROR = "error";

  // ── Chat memory input parameter names ─────────────────────────────────────

  /**
   * Optional. Activates the per-conversation chat memory backed by
   * {@link org.cibseven.connect.ai.agent.impl.AgentChatMemoryStore}.
   * When {@code true}, the agent's prior messages — keyed by
   * {@link #PARAM_NAME_MEMORY_ID} — are replayed on every invocation so a
   * BPMN process can resume the same conversation, typically after a
   * human-feedback user task. Defaults to {@code false} (stateless).
   */
  String PARAM_NAME_USE_CHAT_MEMORY = "useChatMemory";

  /**
   * Optional. Identifier of the chat memory entry to reuse across invocations.
   * Used together with {@link #PARAM_NAME_USE_CHAT_MEMORY}. When the flag is
   * active and this parameter is {@code null} or empty, the connector generates
   * a new UUID and exposes it as the {@link #PARAM_NAME_MEMORY_ID} output so
   * the caller can persist it (e.g. into a process variable) and pass it back
   * on the next invocation. An AI agent task that the agent of an agentic ad hoc
   * sub process calls as a tool gets an id derived from the sub process instead:
   * with {@code perEntry} its calls share one conversation within an entry, with
   * {@code perActivity} one across all entries. It stays a process variable until
   * the process instance ends.
   */
  String PARAM_NAME_MEMORY_ID = "memoryId";

  /**
   * Optional. Sliding window size (max number of messages retained) for the
   * chat memory of a given {@link #PARAM_NAME_MEMORY_ID}. Defaults to
   * {@value AgentConnectorConstants#DEFAULT_CHAT_MEMORY_MAX_MESSAGES}.
   */
  String PARAM_NAME_CHAT_MEMORY_MAX_MESSAGES = "chatMemoryMaxMessages";

  /**
   * Optional. Per-activity override for the EU AI Act chat-log audit variables
   * ({@code cibseven-connect-ai-agent_<activityId>~<eventSeq>}). Tri-state:
   * <ul>
   *   <li>{@code null} / empty / unset — fall through to the deployment-wide
   *       default (system property {@code cibseven.connect.ai-agent.chatLogVariable.enabled}
   *       or env var {@code CIBSEVEN_CONNECT_AI_AGENT_CHAT_LOG_VARIABLE_ENABLED};
   *       built-in default {@code true} for compliance).</li>
   *   <li>{@code true} — write the chat-log variable for this activity,
   *       overriding a global {@code false}.</li>
   *   <li>{@code false} — skip the chat-log variable for this activity,
   *       overriding a global {@code true}.</li>
   * </ul>
   * In all cases the in-memory event timeline is still built and still
   * emitted to SLF4J / the {@code HistoryEventHandler} chain, so external
   * audit sinks keep working. Disabling here without an external sink breaks
   * EU AI Act Art. 12 / 26(6) record-keeping — the modeler is responsible
   * for that trade-off.
   */
  String PARAM_NAME_PERSIST_CHAT_LOG = "persistChatLog";

  // ── RAG / pgvector input parameter names ──────────────────────────────────

  /**
   * Optional. PostgreSQL host for the pgvector embedding store.
   * When present, RAG is activated for this request.
   * Example: {@code "localhost"} or {@code "pg.internal.example.com"}
   */
  String PARAM_NAME_PG_HOST = "pgHost";

  /** Optional. PostgreSQL port. Defaults to {@value AgentConnectorConstants#DEFAULT_PG_PORT}. */
  String PARAM_NAME_PG_PORT = "pgPort";

  /** Optional. PostgreSQL database name. */
  String PARAM_NAME_PG_DATABASE = "pgDatabase";

  /** Optional. PostgreSQL user. */
  String PARAM_NAME_PG_USER = "pgUser";

  /**
   * Optional. PostgreSQL password. A value written here is stored in the BPMN XML of the
   * deployment, and one read from a process variable is stored with the variable: there is no
   * server-side place for it yet.
   */
  String PARAM_NAME_PG_PASSWORD = "pgPassword";

  /**
   * Optional. Name of the pgvector table holding embeddings.
   * Defaults to {@value AgentConnectorConstants#DEFAULT_PG_TABLE}.
   */
  String PARAM_NAME_PG_TABLE = "pgTable";

  /**
   * Optional. Maximum number of documents returned by the retriever per query.
   * Defaults to {@value AgentConnectorConstants#DEFAULT_MAX_RAG_RESULTS}.
   */
  String PARAM_NAME_MAX_RAG_RESULTS = "maxRagResults";

  /**
   * Optional. Minimum cosine-similarity score (0.0–1.0) for retrieved documents.
   * Defaults to {@value AgentConnectorConstants#DEFAULT_MIN_RAG_SCORE}.
   */
  String PARAM_NAME_MIN_RAG_SCORE = "minRagScore";

  /**
   * Optional. Dimension of the embedding vectors stored in pgvector.
   * Must match the model used during ingestion.
   * Defaults to {@value AgentConnectorConstants#DEFAULT_EMBEDDING_DIMENSION}
   * (AllMiniLmL6V2EmbeddingModel).
   */
  String PARAM_NAME_EMBEDDING_DIMENSION = "embeddingDimension";

  /**
   * Optional. Embedding model name (e.g. {@code "text-embedding-3-small"}).
   * When set, {@code OpenAiEmbeddingModel} is used at {@code https://api.openai.com/v1}
   * (not at {@code baseUrl}). The supplied {@code apiKey} belongs to the chat endpoint
   * ({@code baseUrl}, else {@code OPENAI_BASE_URL}) and is only used if that is OpenAI too;
   * otherwise, and without {@code apiKey},
   * {@code OPENAI_API_KEY} is used if {@code OPENAI_BASE_URL} is unset or points to OpenAI.
   * When empty or absent, the local {@code AllMiniLmL6V2EmbeddingModel} is used as fallback.
   */
  String PARAM_NAME_EMBEDDING_MODEL_NAME = "embeddingModelName";

  // ── Output parameter names ─────────────────────────────────────────────────

  /** The final text response produced by the agent. */
  String PARAM_NAME_OUTPUT = "output";

  /**
   * EU AI Act Art. 50(2) machine-readable marker for AI-generated output.
   *
   * <p>A {@code Map<String,Object>} carrying {@code aiGenerated=true},
   * the {@code runId} that produced the answer, the model identity
   * ({@code provider}, {@code model}, {@code responseId}), and a
   * {@code generatedAt} ISO-8601 timestamp. BPMN designers map it as a
   * sibling of the main output variable, e.g.
   * {@code <camunda:outputParameter name="agentOutput_aiMeta">${outputAiMeta}</camunda:outputParameter>},
   * so downstream Human Tasks, gateways, and history consumers can distinguish
   * AI-generated values from human-authored ones.
   *
   * <p>In an agentic ad hoc sub process, an answer that the agent writes itself
   * after a limit carries {@code aiGenerated=false} and {@code generatedAt}
   * only. Each response hands the marker out as a map of its own, which a
   * script among the output parameters can change in place; the change is
   * stored with it.
   */
  String PARAM_NAME_OUTPUT_AI_META = "outputAiMeta";

  /**
   * The answer parsed as JSON, with {@link #PARAM_NAME_RESPONSE_SCHEMA} set: a
   * {@code Map} for an object, else a {@code List}, {@code String}, number or {@code Boolean},
   * nested as in the JSON, so an expression reads its fields, e.g.
   * {@code ${agentResult.decision == 'approve'}}. {@code null} without a schema. On a service
   * task an invalid answer throws a BPMN error before the output parameters apply: a variable
   * mapped from it is not written then, and in a loop back to the task keeps the earlier answer.
   *
   * <p>A variable an output parameter maps it to, or a map or list within it (e.g.
   * {@code ${outputJson.items}}), holds it Java-serialized, as the AI-output marker: stored as JSON,
   * Spin would name the map's type after its first value, and the variable could not be read back.
   * A map or list so has no size limit. An answer that is a string, for a schema such as
   * {@code {"type": "string"}}, is a {@code String}: an agentic turn stores one too long for a
   * String variable as an object, but on a service task the engine writes it as it is, and one
   * longer than a String variable's column (4000 characters, 2000 on Oracle) fails. A whole number is an {@code Integer}, a {@code Long} or a
   * {@code BigInteger}, as large as it is; one with a fraction or an exponent a {@code Double}.
   */
  String PARAM_NAME_OUTPUT_JSON = "outputJson";

}
