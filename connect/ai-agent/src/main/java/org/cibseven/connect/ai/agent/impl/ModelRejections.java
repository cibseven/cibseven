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
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;

import org.cibseven.connect.ai.agent.AgentConnector;

import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.ContentFilteredException;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.ChatResponseMetadata;
import dev.langchain4j.model.openai.OpenAiResponsesChatResponseMetadata;
import dev.langchain4j.model.output.FinishReason;

/**
 * Which failures and answers of a model call are the provider refusing it: blocked for what it
 * holds ({@link AgentConnector#ERROR_CODE_RESPONSE_BLOCKED}), or too long for the model's context
 * window ({@link AgentConnector#ERROR_CODE_CONTEXT_WINDOW_EXCEEDED}).
 *
 * <p>Providers and gateways say it in different ways, so the body of an error is read the way
 * each of them writes it: OpenAI and Azure ({@code {"error":{"code":…}}}), Anthropic
 * ({@code {"type":"error","error":{…}}}), LiteLLM (the type of the error at the start of the
 * message, the code mostly the HTTP status as text) and OpenRouter (a moderation that flagged the
 * input, HTTP 403). The fields that name the case come first. A code in words decides alone: one
 * of the refusal codes known here is a refusal, any other is none. Only without such a code, a
 * few narrow phrases of the message are read, and never on HTTP 403, where a moderation is the
 * one refusal. Everything else is no refusal and is left as it is: a plain bad request, a key
 * that is wrong or not allowed, a model that is not there, a rate limit, a server error and a
 * timeout.
 *
 * <p>A setting the model does not take is no refusal either: the provider answers it with HTTP 400
 * and names the parameter. {@link #refusedSetting} turns it into a message that names the field of
 * the element template to leave empty, and the call still fails as any failed model call does.
 *
 * <p>An answer is a refusal when the provider's content filter stopped it, or when it is the
 * model's refusal. LangChain4j turns the refusal of the Chat Completions API into a
 * {@link ContentFilteredException}; on the Responses API it keeps no trace of it but the body of
 * the HTTP response, which is read here. An answer cut by the output token limit is no refusal.
 *
 * <p>Nothing here throws: what cannot be read is no refusal.
 */
final class ModelRejections {

  private static final Logger LOG = LoggerFactory.getLogger(ModelRejections.class);

  /** The longest reason kept, in characters: the provider's message, never the whole body. */
  static final int MAX_REASON = 300;

  /** The reason of an answer the provider's content filter stopped. */
  static final String CONTENT_FILTER_REASON = "the provider's content filter stopped the answer";

  /** The reason of a refusal that came without a text. */
  static final String REFUSAL_REASON = "the model refused to answer";

  private static final ObjectMapper JSON = new ObjectMapper();

  /** Phrases of a message that says the request does not fit the context window, lower case. */
  private static final List<String> CONTEXT_MARKERS = List.of(
      "contextwindowexceedederror",
      "maximum context length",
      "exceeds the context window",
      "prompt is too long",
      "input is too long",
      "model_context_window_exceeded");

  /**
   * The phrase of a message that says a moderation flagged the input, lower case; its metadata
   * names the flagged input as well. The one phrase that counts on HTTP 403.
   */
  private static final String MODERATION_MARKER = "requires moderation";

  /** Phrases of a message that says a filter or a guardrail blocked the call, lower case. */
  private static final List<String> BLOCKED_MARKERS = List.of(
      "contentpolicyviolationerror",
      "violated guardrail policy",
      "content blocked",
      "guardrail raised an exception",
      "blocked entity detected",
      MODERATION_MARKER);

  /** Codes of a setting the model does not take: no refusal, {@link #refusedSetting} names it. */
  private static final List<String> UNSUPPORTED_CODES = List.of(
      "unsupported_parameter",
      "unsupported_value");

  /** The type of error a gateway gives a setting the model does not take, lower case. */
  private static final String UNSUPPORTED_MARKER = "unsupportedparamserror";

  /** The gateway's list of the parameters the model does not take: {@code ['seed', …]}. */
  private static final Pattern UNSUPPORTED_LIST = Pattern.compile(
      "does not support parameters:\\s*\\[([^\\]]*)\\]", Pattern.CASE_INSENSITIVE);

  /** A name in quotes, as a provider writes a parameter in its message. */
  private static final Pattern QUOTED = Pattern.compile("['\"]([^'\"]+)['\"]");

  /** The longest parameter name kept in a message, in characters. */
  private static final int MAX_PARAMETER = 100;

  /** The field of the element template that sets a parameter the provider names. */
  private static final Map<String, String> TEMPLATE_FIELDS = Map.of(
      "temperature", "Temperature",
      "max_tokens", "Max output tokens",
      "max_completion_tokens", "Max output tokens",
      "max_output_tokens", "Max output tokens",
      "reasoning_effort", "Reasoning effort",
      "reasoning", "Reasoning effort",
      "reasoning.effort", "Reasoning effort",
      "reasoning.summary", "Reasoning summary");

  private ModelRejections() {
    // static methods only
  }

  /**
   * The refusal a failed model call is, or {@code null} when it is none.
   *
   * <p>A {@link ContentFilteredException} is the model's refusal. An
   * {@link InvalidRequestException} of HTTP 400 and an {@link AuthenticationException} of HTTP
   * 403 are read by their body; the status comes from the {@link HttpException} among the causes,
   * the body is its message. Every other failure is none.
   */
  static ModelRejectedException of(Throwable failure) {
    try {
      return classify(failure);
    } catch (RuntimeException unreadable) {
      LOG.debug("The failure of the model call could not be read as a refusal.", unreadable);
      return null;
    }
  }

  /**
   * The refusal an answer of the model is, or {@code null} when it is none: the provider's
   * content filter stopped it, or, on the Responses API, it is the model's refusal or the filter
   * left it incomplete.
   */
  static ModelRejectedException of(ChatResponse response) {
    try {
      return classify(response);
    } catch (RuntimeException unreadable) {
      LOG.debug("The answer of the model could not be read for a refusal.", unreadable);
      return null;
    }
  }

  /**
   * A failed model call as a setting the model does not take, or {@code null} when it is none.
   *
   * <p>It is an {@link InvalidRequestException} of HTTP 400 whose body has the code
   * {@code unsupported_parameter} or {@code unsupported_value} and names the parameter in
   * {@code error.param} (OpenAI, Azure), or whose message is a gateway's
   * {@code UnsupportedParamsError} with its list of parameters (LiteLLM). The exception it gives
   * names the parameter, the field of the element template that sets it, and the provider's own
   * message; the failure is its cause. No {@link ModelRejectedException}: the setting is the
   * modeler's to change, so the call fails as any failed model call does.
   */
  static AgentConnectorException refusedSetting(Throwable failure) {
    try {
      return readRefusedSetting(failure);
    } catch (RuntimeException unreadable) {
      LOG.debug("The failure of the model call could not be read as a refused setting.",
          unreadable);
      return null;
    }
  }

  private static AgentConnectorException readRefusedSetting(Throwable failure) {
    if (!(failure instanceof InvalidRequestException)) {
      return null;
    }
    HttpException http = httpExceptionOf(failure);
    if (http == null || http.statusCode() != 400) {
      return null;
    }
    String body = http.getMessage() != null ? http.getMessage() : failure.getMessage();
    if (isBlank(body)) {
      return null;
    }
    JsonNode error = parse(body).path("error");
    String message = null;
    String parameter = null;
    if (error.isObject()) {
      message = messageOf(error.get("message"));
      String code = textOf(error.get("code"));
      if (code != null && UNSUPPORTED_CODES.contains(code.toLowerCase(Locale.ROOT))) {
        parameter = textOf(error.get("param"));
        if (isBlank(parameter)) {
          parameter = firstQuoted(message);
        }
      }
    } else if (error.isTextual()) {
      message = error.asText();
    }
    String reason = reasonOf(message, body);
    if (isBlank(parameter) && reason.toLowerCase(Locale.ROOT).contains(UNSUPPORTED_MARKER)) {
      parameter = gatewayParameter(reason);
    }
    if (isBlank(parameter)) {
      return null;
    }
    return new AgentConnectorException(refusedSettingMessage(parameter, reason), failure);
  }

  /**
   * The parameter of a gateway's list to name: the first that a field of the element template
   * sets, else the first. {@code null} when there is no list.
   */
  private static String gatewayParameter(String message) {
    Matcher list = UNSUPPORTED_LIST.matcher(message);
    if (!list.find()) {
      return null;
    }
    String first = null;
    for (String item : list.group(1).split(",")) {
      String name = item.strip().replaceAll("^['\"]|['\"]$", "").strip();
      if (name.isEmpty()) {
        continue;
      }
      if (TEMPLATE_FIELDS.containsKey(name.toLowerCase(Locale.ROOT))) {
        return name;
      }
      if (first == null) {
        first = name;
      }
    }
    return first;
  }

  private static String firstQuoted(String message) {
    if (message == null) {
      return null;
    }
    Matcher quoted = QUOTED.matcher(message);
    return quoted.find() ? quoted.group(1) : null;
  }

  /**
   * What the modeler reads: the parameter, the field of the element template that sets it, the
   * provider's own message, and what to do. A parameter no field sets is named alone.
   */
  private static String refusedSettingMessage(String parameter, String providerMessage) {
    String name = parameter.strip();
    if (name.length() > MAX_PARAMETER) {
      name = name.substring(0, MAX_PARAMETER);
    }
    String field = TEMPLATE_FIELDS.get(name.toLowerCase(Locale.ROOT));
    String said = cut(providerMessage);
    String end = said.endsWith(".") ? " " : ". ";
    if (field == null) {
      return "The model does not take the parameter '" + name + "': " + said + end
          + "Remove it, or use a model that takes it.";
    }
    return "The model does not take the setting '" + name + "' (" + field + "): " + said + end
        + "Leave " + field + " empty, or use a model that takes it.";
  }

  private static ModelRejectedException classify(Throwable failure) {
    if (failure == null) {
      return null;
    }
    if (failure instanceof ContentFilteredException) {
      String refusal = failure.getMessage();
      return blocked(isBlank(refusal) ? REFUSAL_REASON : refusal, failure);
    }
    HttpException http = httpExceptionOf(failure);
    Integer status = http != null ? http.statusCode() : null;
    boolean badRequest = failure instanceof InvalidRequestException
        && status != null && status == 400;
    boolean forbidden = failure instanceof AuthenticationException
        && status != null && status == 403;
    if (!badRequest && !forbidden) {
      return null;
    }
    String body = http.getMessage() != null ? http.getMessage() : failure.getMessage();
    return classifyErrorBody(body, failure, forbidden);
  }

  /**
   * Reads the body of an HTTP error: fields first, then the phrases of its message.
   *
   * <p>A code in words, as OpenAI and Azure write theirs, decides alone:
   * {@code context_length_exceeded} and {@code content_filter} are refusals, any other code is
   * none, and its message is not read for phrases. Under {@code invalid_value} a message that says
   * an input is too long is about a parameter, not the context window. A code that is the HTTP
   * status as text, as a gateway writes it, or no code leaves it to the message.
   *
   * <p>HTTP 403 is mostly a key that may not do what was asked, or a proxy in between. It is a
   * refusal only where a moderation flagged the input ({@link #flaggedByAModeration}); no phrase
   * counts there.
   */
  private static ModelRejectedException classifyErrorBody(String body, Throwable failure,
      boolean forbidden) {
    if (isBlank(body)) {
      return null;
    }
    JsonNode error = parse(body).path("error");
    String message = error.isObject() ? messageOf(error.get("message"))
        : error.isTextual() ? error.asText() : null;
    if (forbidden) {
      return flaggedByAModeration(error, message) ? blocked(reasonOf(message, body), failure)
          : null;
    }
    if (error.isObject()) {
      String reason = reasonOf(message, body);
      JsonNode code = error.get("code");
      if ("context_length_exceeded".equalsIgnoreCase(textOf(code))) {
        return contextWindowExceeded(reason, failure);
      }
      if ("content_filter".equalsIgnoreCase(textOf(code))
          || "ResponsibleAIPolicyViolation".equalsIgnoreCase(
              textOf(error.path("innererror").get("code")))
          || namesAFlaggedInput(error)) {
        return blocked(reason, failure);
      }
      if (isACodeInWords(code)) {
        return null;
      }
    }
    String searched = (isBlank(message) ? body : message).toLowerCase(Locale.ROOT);
    if (searched.contains(UNSUPPORTED_MARKER)) {
      return null;
    }
    if (containsAny(searched, CONTEXT_MARKERS)) {
      return contextWindowExceeded(reasonOf(message, body), failure);
    }
    if (containsAny(searched, BLOCKED_MARKERS)) {
      return blocked(reasonOf(message, body), failure);
    }
    return null;
  }

  /**
   * Whether a moderation flagged the input, the one refusal of HTTP 403: the metadata of the error
   * names the flagged input, or its message says the model requires moderation.
   */
  private static boolean flaggedByAModeration(JsonNode error, String message) {
    return namesAFlaggedInput(error)
        || (message != null && message.toLowerCase(Locale.ROOT).contains(MODERATION_MARKER));
  }

  /** Whether the metadata of the error names the input a moderation flagged; a null names none. */
  private static boolean namesAFlaggedInput(JsonNode error) {
    JsonNode flagged = error.path("metadata").get("flagged_input");
    return flagged != null && !flagged.isNull();
  }

  /** Whether the code of the error is words, not the HTTP status written as text, nor blank. */
  private static boolean isACodeInWords(JsonNode code) {
    if (code == null || !code.isTextual()) {
      return false;
    }
    String text = code.asText().strip();
    return !text.isEmpty() && !text.chars().allMatch(Character::isDigit);
  }

  private static ModelRejectedException classify(ChatResponse response) {
    if (response == null) {
      return null;
    }
    ChatResponseMetadata metadata = response.metadata();
    if (metadata == null) {
      return null;
    }
    if (metadata.finishReason() == FinishReason.CONTENT_FILTER) {
      return blocked(CONTENT_FILTER_REASON, null);
    }
    if (metadata instanceof OpenAiResponsesChatResponseMetadata) {
      SuccessfulHttpResponse raw = ((OpenAiResponsesChatResponseMetadata) metadata).rawHttpResponse();
      if (raw != null) {
        return classifyResponsesBody(raw.body());
      }
    }
    return null;
  }

  /**
   * Reads the body of an answer of the Responses API, which LangChain4j reads only for its text: a
   * refusal, as an item of the output or as a part of a message, and an answer the content filter
   * left incomplete. One the output token limit left incomplete is no refusal.
   */
  private static ModelRejectedException classifyResponsesBody(String body) {
    if (isBlank(body)) {
      return null;
    }
    JsonNode root = parse(body);
    for (JsonNode item : root.path("output")) {
      if (isRefusal(item)) {
        return blocked(refusalOf(item), null);
      }
      for (JsonNode part : item.path("content")) {
        if (isRefusal(part)) {
          return blocked(refusalOf(part), null);
        }
      }
    }
    if ("incomplete".equals(root.path("status").asText())
        && "content_filter".equals(root.path("incomplete_details").path("reason").asText())) {
      return blocked(CONTENT_FILTER_REASON, null);
    }
    return null;
  }

  private static boolean isRefusal(JsonNode node) {
    return "refusal".equals(node.path("type").asText());
  }

  private static String refusalOf(JsonNode refusal) {
    String text = textOf(refusal.get("refusal"));
    return isBlank(text) ? REFUSAL_REASON : text;
  }

  private static ModelRejectedException blocked(String reason, Throwable cause) {
    return new ModelRejectedException(AgentConnector.ERROR_CODE_RESPONSE_BLOCKED, cut(reason),
        cause);
  }

  private static ModelRejectedException contextWindowExceeded(String reason, Throwable cause) {
    return new ModelRejectedException(AgentConnector.ERROR_CODE_CONTEXT_WINDOW_EXCEEDED,
        cut(reason), cause);
  }

  /** The first {@link HttpException} among the failure and its causes, or {@code null}. */
  private static HttpException httpExceptionOf(Throwable failure) {
    Throwable current = failure;
    for (int depth = 0; current != null && depth < 20; depth++) {
      if (current instanceof HttpException) {
        return (HttpException) current;
      }
      if (current.getCause() == current) {
        return null;
      }
      current = current.getCause();
    }
    return null;
  }

  /** The body as JSON, or a missing node when it is none: every {@code path} on it is missing. */
  private static JsonNode parse(String body) {
    try {
      JsonNode node = JSON.readTree(body);
      return node != null ? node : MissingNode.getInstance();
    } catch (Exception notJson) {
      return MissingNode.getInstance();
    }
  }

  /**
   * The text of {@code error.message}. LiteLLM may put an object there, whose {@code error} field
   * is the message; without one, the object's JSON text.
   */
  private static String messageOf(JsonNode message) {
    if (message == null || message.isNull() || message.isMissingNode()) {
      return null;
    }
    if (message.isObject()) {
      String inner = textOf(message.get("error"));
      return inner != null ? inner : message.toString();
    }
    return message.asText();
  }

  /** A value's text when it is a value, else {@code null}. */
  private static String textOf(JsonNode node) {
    if (node == null || !node.isValueNode() || node.isNull()) {
      return null;
    }
    return node.asText();
  }

  /** The provider's message, else the start of the body. */
  private static String reasonOf(String message, String body) {
    return isBlank(message) ? body : message;
  }

  /** At most {@link #MAX_REASON} characters, a pair of surrogates not split. */
  static String cut(String text) {
    String trimmed = text == null ? "" : text.strip();
    if (trimmed.length() <= MAX_REASON) {
      return trimmed;
    }
    int end = MAX_REASON;
    if (Character.isHighSurrogate(trimmed.charAt(end - 1))) {
      end--;
    }
    return trimmed.substring(0, end);
  }

  private static boolean containsAny(String text, List<String> markers) {
    for (String marker : markers) {
      if (text.contains(marker)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isBlank(String text) {
    return text == null || text.isBlank();
  }
}
