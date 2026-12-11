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
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.ai.agent.AgentRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.ContentFilteredException;
import dev.langchain4j.exception.InternalServerException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.ModelNotFoundException;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;

/**
 * The provider refusing a model call, as the connector's model sees it over HTTP: blocked for what
 * the call holds, or too long for the model's context window, on the Chat Completions API and on
 * the Responses API (a filled {@code reasoningSummary}). A local stub answers each case with the
 * status and body a provider or gateway sends. A setting the model does not take is no refusal, but
 * its message names the field of the element template that sets it. Every other failure, and an
 * answer cut by the output token limit, stays what it was.
 */
public class ModelRejectionHttpTest {

  private static final String BLOCKED = AgentConnector.ERROR_CODE_RESPONSE_BLOCKED;
  private static final String CONTEXT = AgentConnector.ERROR_CODE_CONTEXT_WINDOW_EXCEEDED;

  private AgentConnectorImpl connector;
  private ServerDefaultsIsolation serverDefaults;
  private HttpServer stub;
  private ExecutorService stubThreads;
  private String baseUrl;
  private final AtomicInteger attempts = new AtomicInteger();
  private volatile int status;
  private volatile String body;
  private volatile String contentType = "application/json";

  @BeforeEach
  public void startStub() throws IOException {
    connector = new AgentConnectorImpl();
    serverDefaults = ServerDefaultsIsolation.isolate();
    stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    stub.createContext("/v1/", this::respond);
    stubThreads = Executors.newFixedThreadPool(4);
    stub.setExecutor(stubThreads);
    stub.start();
    baseUrl = "http://127.0.0.1:" + stub.getAddress().getPort() + "/v1";
  }

  @AfterEach
  public void stopStub() {
    stub.stop(0);
    stubThreads.shutdownNow();
    serverDefaults.restore();
    ProcessStarterToolContext.clear();
  }

  private void respond(HttpExchange exchange) throws IOException {
    exchange.getRequestBody().readAllBytes();
    attempts.incrementAndGet();
    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", contentType);
    exchange.sendResponseHeaders(status, payload.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(payload);
    }
  }

  // -- the stub's answers -------------------------------------------------------------------------

  private void answer(int status, String body) {
    this.status = status;
    this.body = body;
  }

  private static String openAiError(String message, String type, String param, String code) {
    return "{\"error\":{\"message\":\"" + message + "\",\"type\":" + quoted(type) + ",\"param\":"
        + quoted(param) + ",\"code\":" + quoted(code) + "}}";
  }

  private static String quoted(String s) {
    return s == null ? "null" : "\"" + s + "\"";
  }

  /** An answer of the Chat Completions API: the message's fields and the finish reason. */
  private static String chatAnswer(String messageFields, String finishReason) {
    return "{\"id\":\"c\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"stub\","
        + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\"," + messageFields + "},"
        + "\"finish_reason\":\"" + finishReason + "\"}],"
        + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";
  }

  /** An answer of the Responses API: its status, why it is incomplete, and the message's parts. */
  private static String responsesAnswer(String status, String incompleteReason, String content) {
    return "{\"id\":\"resp_1\",\"object\":\"response\",\"created_at\":1,\"status\":\"" + status + "\","
        + (incompleteReason == null ? ""
            : "\"incomplete_details\":{\"reason\":\"" + incompleteReason + "\"},")
        + "\"model\":\"stub\",\"output\":[{\"type\":\"message\",\"id\":\"m1\",\"status\":\"" + status
        + "\",\"role\":\"assistant\",\"content\":[" + content + "]}],"
        + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1,\"total_tokens\":2}}";
  }

  // -- the calls ----------------------------------------------------------------------------------

  private AgentRequest chatCompletions() {
    return connector.createRequest().model("gpt-6-luna");
  }

  private AgentRequest responsesApi() {
    return connector.createRequest().model("gpt-6-luna").reasoningSummary("auto");
  }

  private ChatResponse call(AgentRequest request) {
    ChatModel model = new RejectionCheckingChatModel(
        connector.createChatModel(request, "test-key", baseUrl, Map.of()));
    return model.chat(ChatRequest.builder()
        .messages(UserMessage.from("Summarize the complaint.")).build());
  }

  private Throwable failureOf(AgentRequest request) {
    return catchThrowable(() -> call(request));
  }

  private ModelRejectedException rejectionOf(AgentRequest request) {
    Throwable failure = failureOf(request);
    assertThat(failure).isInstanceOf(ModelRejectedException.class);
    ModelRejectedException rejected = (ModelRejectedException) failure;
    assertThat(rejected).isInstanceOf(AgentConnectorException.class);
    assertThat(rejected.getMessage()).contains("(" + rejected.code() + "): " + rejected.reason());
    assertThat(rejected.reason()).as("the provider's message, not the body")
        .doesNotContain("{\"error\"").doesNotContain("\"choices\"").doesNotContain("\"output\"");
    return rejected;
  }

  // -- the request does not fit the context window ------------------------------------------------

  @Test
  public void aRequestTooLongForTheContextWindowOnChatCompletions() {
    answer(400, openAiError("This model's maximum context length is 8192 tokens. However, your"
        + " messages resulted in 9000 tokens.", "invalid_request_error", "messages",
        "context_length_exceeded"));

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(CONTEXT);
    assertThat(rejected.reason()).isEqualTo("This model's maximum context length is 8192 tokens."
        + " However, your messages resulted in 9000 tokens.");
    assertThat(rejected.getMessage()).startsWith(
        "The request does not fit the model's context window (contextWindowExceeded): ");
    assertThat(rejected.getCause()).isInstanceOf(InvalidRequestException.class);
    assertThat(attempts).hasValue(1);
  }

  @Test
  public void aRequestTooLongForTheContextWindowOnTheResponsesApi() {
    answer(400, openAiError("Your input exceeds the context window of this model. Please adjust"
        + " your input and try again.", "invalid_request_error", "input", "context_length_exceeded"));

    ModelRejectedException rejected = rejectionOf(responsesApi());

    assertThat(rejected.code()).isEqualTo(CONTEXT);
    assertThat(rejected.reason()).isEqualTo("Your input exceeds the context window of this model."
        + " Please adjust your input and try again.");
  }

  /** The gateway puts its own type of error at the start of the message; its code is the status. */
  @Test
  public void theGatewaysContextWindowErrorIsReadByItsMessage() {
    answer(400, openAiError("litellm.ContextWindowExceededError: litellm.BadRequestError: prompt is"
        + " too long: 210000 tokens > 200000 maximum", null, null, "400"));

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(CONTEXT);
    assertThat(rejected.reason()).startsWith("litellm.ContextWindowExceededError:");
  }

  @Test
  public void anthropicsPromptTooLongIsAContextWindowError() {
    answer(400, "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
        + "\"message\":\"prompt is too long: 210000 tokens > 200000 maximum\"}}");

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(CONTEXT);
    assertThat(rejected.reason()).isEqualTo("prompt is too long: 210000 tokens > 200000 maximum");
  }

  // -- blocked, as an error -----------------------------------------------------------------------

  @Test
  public void azuresContentFilterIsBlocked() {
    answer(400, "{\"error\":{\"message\":\"The response was filtered due to the prompt triggering"
        + " Azure OpenAI's content management policy.\",\"type\":null,\"param\":\"prompt\","
        + "\"code\":\"content_filter\",\"status\":400,\"innererror\":{\"code\":"
        + "\"ResponsibleAIPolicyViolation\",\"content_filter_result\":{\"hate\":{\"filtered\":true,"
        + "\"severity\":\"high\"}}}}}");

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo("The response was filtered due to the prompt"
        + " triggering Azure OpenAI's content management policy.");
    assertThat(rejected.getMessage()).startsWith(
        "The model provider blocked the request or the answer (responseBlocked): ");
    assertThat(rejected.getCause()).isInstanceOf(InvalidRequestException.class);
  }

  /** Only the inner code names the filter: the outer one is the gateway's status. */
  @Test
  public void theInnerCodeOfAzuresFilterIsEnough() {
    answer(400, "{\"error\":{\"message\":\"The prompt was filtered.\",\"type\":null,"
        + "\"param\":\"prompt\",\"code\":\"400\",\"innererror\":{\"code\":"
        + "\"ResponsibleAIPolicyViolation\"}}}");

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo("The prompt was filtered.");
  }

  @Test
  public void aGuardrailOfTheGatewayIsBlocked() {
    answer(400, openAiError("Violated guardrail policy", "None", "None", "400"));

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo("Violated guardrail policy");
  }

  /** Some versions of the gateway put an object where the message goes. */
  @Test
  public void aGuardrailMessageGivenAsAnObjectIsReadByItsErrorField() {
    answer(400, "{\"error\":{\"message\":{\"error\":\"Violated guardrail policy\","
        + "\"guardrail_response\":{\"action\":\"BLOCKED\"}},\"type\":\"None\",\"param\":\"None\","
        + "\"code\":\"400\"}}");

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo("Violated guardrail policy");
  }

  @Test
  public void theProvidersFilterPassedOnByTheGatewayIsBlocked() {
    answer(400, openAiError("litellm.ContentPolicyViolationError: AzureException - The response was"
        + " filtered", null, null, "400"));

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo(
        "litellm.ContentPolicyViolationError: AzureException - The response was filtered");
  }

  @Test
  public void contentTheGatewayBlockedIsBlocked() {
    answer(400, openAiError("Content blocked: the request names a denied topic.", null, null, "400"));

    ModelRejectedException rejected = rejectionOf(responsesApi());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo("Content blocked: the request names a denied topic.");
  }

  @Test
  public void aModerationThatFlaggedTheInputIsBlocked() {
    answer(403, "{\"error\":{\"code\":403,\"message\":\"gpt-6-luna requires moderation on"
        + " OpenRouter. Your input was flagged for \\\"harassment\\\".\",\"metadata\":{\"reasons\":"
        + "[\"harassment\"],\"flagged_input\":\"...\",\"provider_name\":\"OpenAI\","
        + "\"model_slug\":\"gpt-6-luna\"}}}");

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo("gpt-6-luna requires moderation on OpenRouter."
        + " Your input was flagged for \"harassment\".");
    assertThat(rejected.getCause()).isInstanceOf(AuthenticationException.class);
  }

  /** The reason is the provider's message, cut: never more than 300 characters of it. */
  @Test
  public void aLongReasonIsCut() {
    answer(400, openAiError("Violated guardrail policy: " + "x".repeat(1000), null, null, "400"));

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.reason()).hasSize(300).startsWith("Violated guardrail policy: xxx");
  }

  // -- blocked, as an answer ----------------------------------------------------------------------

  @Test
  public void theModelsRefusalOnChatCompletionsIsBlocked() {
    answer(200, chatAnswer("\"content\":null,\"refusal\":\"I can't help with that.\"", "stop"));

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo("I can't help with that.");
    assertThat(rejected.getCause()).isInstanceOf(ContentFilteredException.class);
  }

  /** Before, an answer without a text passed on as the model's answer. */
  @Test
  public void anAnswerTheFilterStoppedBeforeAnyTextIsBlocked() {
    answer(200, chatAnswer("\"content\":null", "content_filter"));

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo("the provider's content filter stopped the answer");
    assertThat(rejected.getCause()).isNull();
  }

  /** Half an answer is no answer: before, it passed on as the whole one. */
  @Test
  public void anAnswerTheFilterStoppedHalfWayIsBlocked() {
    answer(200, chatAnswer("\"content\":\"The complaint conce\"", "content_filter"));

    ModelRejectedException rejected = rejectionOf(chatCompletions());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo("the provider's content filter stopped the answer");
  }

  /** LangChain4j reads only the text of the answer and loses the refusal: the body still has it. */
  @Test
  public void theModelsRefusalOnTheResponsesApiIsBlocked() {
    answer(200, responsesAnswer("completed", null,
        "{\"type\":\"refusal\",\"refusal\":\"I can't help with that.\"}"));

    ModelRejectedException rejected = rejectionOf(responsesApi());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo("I can't help with that.");
  }

  /** LangChain4j reads every incomplete answer as cut by the token limit; the body says why. */
  @Test
  public void anAnswerTheFilterLeftIncompleteOnTheResponsesApiIsBlocked() {
    answer(200, responsesAnswer("incomplete", "content_filter",
        "{\"type\":\"output_text\",\"text\":\"Partial\",\"annotations\":[]}"));

    ModelRejectedException rejected = rejectionOf(responsesApi());

    assertThat(rejected.code()).isEqualTo(BLOCKED);
    assertThat(rejected.reason()).isEqualTo("the provider's content filter stopped the answer");
  }

  // -- a setting the model does not take: no refusal, but named -----------------------------------

  /**
   * A setting the model does not take, as the call fails: an {@link AgentConnectorException} and no
   * refusal, the provider's exception its cause, tried once.
   */
  private AgentConnectorException refusedSettingOf(AgentRequest request) {
    Throwable failure = failureOf(request);
    assertThat(failure).isExactlyInstanceOf(AgentConnectorException.class);
    assertThat(failure.getCause()).isInstanceOf(InvalidRequestException.class);
    assertThat(failure.getMessage()).as("the provider's message, not the body")
        .doesNotContain("{\"error\"");
    assertThat(attempts).hasValue(1);
    return (AgentConnectorException) failure;
  }

  @Test
  public void aTemperatureTheModelDoesNotTakeNamesItsField() {
    answer(400, openAiError("Unsupported parameter: 'temperature' is not supported with this"
        + " model.", "invalid_request_error", "temperature", "unsupported_parameter"));

    AgentConnectorException failure = refusedSettingOf(chatCompletions());

    assertThat(failure.getMessage()).isEqualTo("The model does not take the setting 'temperature'"
        + " (Temperature): Unsupported parameter: 'temperature' is not supported with this model."
        + " Leave Temperature empty, or use a model that takes it.");
  }

  @Test
  public void aTemperatureValueTheModelDoesNotTakeNamesItsField() {
    answer(400, openAiError("Unsupported value: 'temperature' does not support 0.2 with this model."
        + " Only the default (1) value is supported.", "invalid_request_error", "temperature",
        "unsupported_value"));

    AgentConnectorException failure = refusedSettingOf(chatCompletions());

    assertThat(failure.getMessage())
        .startsWith("The model does not take the setting 'temperature' (Temperature): ")
        .contains("Unsupported value: 'temperature' does not support 0.2 with this model.")
        .endsWith("Leave Temperature empty, or use a model that takes it.");
  }

  @Test
  public void anOutputLimitTheModelDoesNotTakeOnTheResponsesApiNamesItsField() {
    answer(400, openAiError("Unsupported parameter: 'max_output_tokens' is not supported with this"
        + " model.", "invalid_request_error", "max_output_tokens", "unsupported_parameter"));

    AgentConnectorException failure = refusedSettingOf(responsesApi());

    assertThat(failure.getMessage())
        .startsWith("The model does not take the setting 'max_output_tokens' (Max output tokens): ")
        .contains("'max_output_tokens' is not supported with this model.")
        .endsWith("Leave Max output tokens empty, or use a model that takes it.");
  }

  /** The Responses API names a part of a setting by its path. */
  @Test
  public void aReasoningEffortTheModelDoesNotTakeNamesItsField() {
    answer(400, openAiError("Unsupported parameter: 'reasoning.effort' is not supported with this"
        + " model.", "invalid_request_error", "reasoning.effort", "unsupported_parameter"));

    AgentConnectorException failure = refusedSettingOf(responsesApi());

    assertThat(failure.getMessage())
        .startsWith("The model does not take the setting 'reasoning.effort' (Reasoning effort): ")
        .endsWith("Leave Reasoning effort empty, or use a model that takes it.");
  }

  /** The gateway lists the parameters in its message; no field sets this one. */
  @Test
  public void aParameterTheGatewaySaysTheModelDoesNotTakeIsNamed() {
    answer(400, openAiError("litellm.UnsupportedParamsError: anthropic does not support parameters:"
        + " ['seed'], for model=claude.", null, null, "400"));

    AgentConnectorException failure = refusedSettingOf(chatCompletions());

    assertThat(failure.getMessage()).isEqualTo("The model does not take the parameter 'seed':"
        + " litellm.UnsupportedParamsError: anthropic does not support parameters: ['seed'], for"
        + " model=claude. Remove it, or use a model that takes it.");
  }

  /** Of the gateway's list, the one a field sets is named: the modeler can change that one. */
  @Test
  public void ofTheGatewaysListTheParameterAFieldSetsIsNamed() {
    answer(400, openAiError("litellm.UnsupportedParamsError: anthropic does not support parameters:"
        + " ['seed', 'temperature'], for model=claude.", null, null, "400"));

    AgentConnectorException failure = refusedSettingOf(chatCompletions());

    assertThat(failure.getMessage())
        .startsWith("The model does not take the setting 'temperature' (Temperature): ")
        .contains("['seed', 'temperature']");
  }

  // -- no refusal: left as it was -----------------------------------------------------------------

  @Test
  public void anAnswerCutByTheTokenLimitOnTheResponsesApiIsKept() {
    answer(200, responsesAnswer("incomplete", "max_output_tokens",
        "{\"type\":\"output_text\",\"text\":\"The complaint conce\",\"annotations\":[]}"));

    ChatResponse response = call(responsesApi());

    assertThat(response.finishReason()).isEqualTo(FinishReason.LENGTH);
    assertThat(response.aiMessage().text()).isEqualTo("The complaint conce");
  }

  @Test
  public void anAnswerCutByTheTokenLimitOnChatCompletionsIsKept() {
    answer(200, chatAnswer("\"content\":\"The complaint conce\"", "length"));

    ChatResponse response = call(chatCompletions());

    assertThat(response.finishReason()).isEqualTo(FinishReason.LENGTH);
    assertThat(response.aiMessage().text()).isEqualTo("The complaint conce");
  }

  @Test
  public void aPlainBadRequestStaysWhatItWas() {
    answer(400, openAiError("Invalid 'messages[1].role'", "invalid_request_error", "messages", null));

    assertThat(failureOf(chatCompletions())).isExactlyInstanceOf(InvalidRequestException.class);
    assertThat(attempts).hasValue(1);
  }

  /**
   * A code in words that is no refusal decides: its message is not read for phrases. This one is
   * about a parameter that is too long, not the context window.
   */
  @Test
  public void aMessageUnderAnotherCodeInWordsIsNotReadForPhrases() {
    answer(400, "{\"error\":{\"code\":\"invalid_value\",\"param\":\"metadata\",\"message\":"
        + "\"Metadata input is too long; maximum is 512 characters\"}}");

    assertThat(failureOf(chatCompletions())).isExactlyInstanceOf(InvalidRequestException.class);
  }

  /** A content filter named in another sense: a filter policy the request names does not exist. */
  @Test
  public void aWrongContentFilterPolicyIsNoBlock() {
    answer(400, "{\"error\":{\"code\":\"InvalidContentFilterPolicy\",\"message\":\"Your request"
        + " contains invalid content filter policy. Please check your content filter settings.\"}}");

    assertThat(failureOf(chatCompletions())).isExactlyInstanceOf(InvalidRequestException.class);
  }

  @Test
  public void aWrongKeyStaysWhatItWas() {
    answer(401, openAiError("Incorrect API key provided.", "invalid_request_error", null,
        "invalid_api_key"));

    assertThat(failureOf(chatCompletions())).isExactlyInstanceOf(AuthenticationException.class);
  }

  @Test
  public void aForbiddenCallWithoutAModerationStaysWhatItWas() {
    answer(403, openAiError("Project does not have access to model gpt-6-luna.",
        "invalid_request_error", null, "model_not_found"));

    assertThat(failureOf(chatCompletions())).isExactlyInstanceOf(AuthenticationException.class);
  }

  /** On HTTP 403 only a moderation is a refusal: a page of a proxy is none, whatever it says. */
  @Test
  public void aForbiddenPageThatSaysContentBlockedStaysWhatItWas() {
    contentType = "text/html";
    answer(403, "<html><head><title>403 Forbidden</title></head><body><h1>Content blocked</h1>"
        + "<p>The proxy does not let this request through.</p></body></html>");

    assertThat(failureOf(chatCompletions())).isExactlyInstanceOf(AuthenticationException.class);
  }

  /** A flagged input that is null names nothing a moderation flagged. */
  @Test
  public void aForbiddenCallWhoseFlaggedInputIsNullStaysWhatItWas() {
    answer(403, "{\"error\":{\"code\":403,\"message\":\"Project does not have access to model"
        + " gpt-6-luna.\",\"metadata\":{\"flagged_input\":null}}}");

    assertThat(failureOf(chatCompletions())).isExactlyInstanceOf(AuthenticationException.class);
  }

  @Test
  public void aModelThatIsNotThereStaysWhatItWas() {
    answer(404, openAiError("The model 'gpt-6-luna' does not exist.", "invalid_request_error", null,
        "model_not_found"));

    assertThat(failureOf(chatCompletions())).isExactlyInstanceOf(ModelNotFoundException.class);
  }

  @Test
  public void aRateLimitStaysWhatItWasAndIsStillRetried() {
    answer(429, openAiError("Rate limit reached.", "requests", null, "rate_limit_exceeded"));

    assertThat(failureOf(chatCompletions())).isExactlyInstanceOf(RateLimitException.class);
    assertThat(attempts).as("Chat Completions tries a call up to three times").hasValue(3);
  }

  @Test
  public void aServerErrorStaysWhatItWas() {
    answer(500, openAiError("The server had an error.", "server_error", null, null));

    assertThat(failureOf(responsesApi())).isExactlyInstanceOf(InternalServerException.class);
    assertThat(attempts).as("the Responses API is tried once").hasValue(1);
  }
}
