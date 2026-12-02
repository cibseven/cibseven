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

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.ai.agent.AgentConnectorConstants;
import org.cibseven.connect.ai.agent.AgentRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.openai.OpenAiResponsesChatModel;
import dev.langchain4j.model.openai.OpenAiResponsesChatRequestParameters;

/**
 * Tests for the {@code reasoningEffort} and {@code reasoningSummary} request
 * parameters: getter/setter wiring, request-parameter map storage, and the
 * conditional model selection inside {@link AgentConnectorImpl#createChatModel}.
 *
 * <p>{@code reasoningSummary} is only available on the OpenAI Responses API,
 * so setting it must switch the connector from {@link OpenAiChatModel} to
 * {@link OpenAiResponsesChatModel}. {@code reasoningEffort} is supported on
 * both models and must be forwarded regardless.
 */
public class AgentConnectorReasoningTest {

  private AgentConnectorImpl connector;
  private ServerDefaultsIsolation serverDefaults;

  @BeforeEach
  public void setUp() {
    connector = new AgentConnectorImpl();
    // No server default or OPENAI_BASE_URL from the real environment of the build machine.
    serverDefaults = ServerDefaultsIsolation.isolate();
    AgentConnectorImpl.SERVER_DEFAULT_OVERRIDES_FALLBACK_WARNED.set(false);
  }

  @AfterEach
  public void tearDown() {
    serverDefaults.restore();
    AgentConnectorImpl.SERVER_DEFAULT_OVERRIDES_FALLBACK_WARNED.set(false);
  }

  // ── Setter / getter wiring ───────────────────────────────────────────────

  @Test
  public void shouldSetAndGetReasoningEffort() {
    AgentRequest request = connector.createRequest().reasoningEffort("medium");
    assertThat(request.getReasoningEffort()).isEqualTo("medium");
  }

  @Test
  public void shouldSetAndGetReasoningSummary() {
    AgentRequest request = connector.createRequest().reasoningSummary("auto");
    assertThat(request.getReasoningSummary()).isEqualTo("auto");
  }

  @Test
  public void shouldStoreReasoningParametersInGenericMap() {
    AgentRequest request = connector.createRequest()
        .reasoningEffort("high")
        .reasoningSummary("auto");

    assertThat(request.getRequestParameters())
        .containsEntry(AgentConnector.PARAM_NAME_REASONING_EFFORT, "high")
        .containsEntry(AgentConnector.PARAM_NAME_REASONING_SUMMARY, "auto");
  }

  @Test
  public void shouldReturnNullWhenReasoningParametersNotSet() {
    AgentRequest request = connector.createRequest();
    assertThat(request.getReasoningEffort()).isNull();
    assertThat(request.getReasoningSummary()).isNull();
  }

  // ── Model selection — defaults ───────────────────────────────────────────

  @Test
  public void shouldUseStandardChatModelByDefault() {
    AgentRequest request = connector.createRequest().model("gpt-6.1-terra");

    ChatModel model = connector.createChatModel(request, "test-key", null, Map.of());

    assertThat(model).isInstanceOf(OpenAiChatModel.class);
  }

  // ── Model selection — reasoningEffort only (Chat Completions API) ────────

  @Test
  public void shouldKeepStandardChatModelWhenOnlyReasoningEffortIsSet() {
    AgentRequest request = connector.createRequest()
        .model("gpt-6.1-terra")
        .reasoningEffort("low");

    ChatModel model = connector.createChatModel(request, "test-key", null, Map.of());

    assertThat(model).isInstanceOf(OpenAiChatModel.class);
    OpenAiChatRequestParameters params = (OpenAiChatRequestParameters) model.defaultRequestParameters();
    assertThat(params.reasoningEffort()).isEqualTo("low");
  }

  // ── Model selection — reasoningSummary triggers Responses API ────────────

  @Test
  public void shouldSwitchToResponsesApiWhenReasoningSummaryIsSet() {
    AgentRequest request = connector.createRequest()
        .model("gpt-6.1-terra")
        .reasoningSummary("auto");

    ChatModel model = connector.createChatModel(request, "test-key", null, Map.of());

    assertThat(model).isInstanceOf(OpenAiResponsesChatModel.class);
    OpenAiResponsesChatRequestParameters params =
        (OpenAiResponsesChatRequestParameters) model.defaultRequestParameters();
    assertThat(params.reasoningSummary()).isEqualTo("auto");
  }

  @Test
  public void shouldForwardBothReasoningParamsToResponsesApi() {
    AgentRequest request = connector.createRequest()
        .model("gpt-6.1-terra")
        .reasoningEffort("high")
        .reasoningSummary("auto");

    ChatModel model = connector.createChatModel(request, "test-key", null, Map.of());

    assertThat(model).isInstanceOf(OpenAiResponsesChatModel.class);
    OpenAiResponsesChatRequestParameters params =
        (OpenAiResponsesChatRequestParameters) model.defaultRequestParameters();
    assertThat(params.reasoningEffort()).isEqualTo("high");
    assertThat(params.reasoningSummary()).isEqualTo("auto");
  }

  // ── Model selection — empty/blank values fall through to standard model ──

  @Test
  public void shouldNotSwitchToResponsesApiWhenReasoningSummaryIsEmpty() {
    AgentRequest request = connector.createRequest()
        .model("gpt-6.1-terra")
        .reasoningSummary("");

    ChatModel model = connector.createChatModel(request, "test-key", null, Map.of());

    assertThat(model).isInstanceOf(OpenAiChatModel.class);
  }

  // ── Custom headers + reasoningSummary: headers ignored, no exception ─────

  @Test
  public void shouldNotFailWhenReasoningSummarySetWithCustomHeaders() {
    AgentRequest request = connector.createRequest()
        .model("gpt-6.1-terra")
        .reasoningSummary("auto");

    ChatModel model = connector.createChatModel(request, "test-key", null,
        Map.of("Authorization", "Bearer test"));

    assertThat(model).isInstanceOf(OpenAiResponsesChatModel.class);
  }

  // ── Effective reasoning effort (CIB7-3005) ───────────────────────────────

  private static final String OPENAI = AgentConnectorConstants.DEFAULT_BASE_URL;

  @Test
  public void ticketCaseSendsNoneForDefaultModelWithTools() {
    AgentRequest request = connector.createRequest();

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request, OPENAI, true))
        .isEqualTo("none");
  }

  @Test
  public void fallbackAlsoAppliesToExplicitDefaultModel() {
    AgentRequest request = connector.createRequest().model(AgentConnectorConstants.DEFAULT_MODEL);

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request, OPENAI, true))
        .isEqualTo("none");
  }

  @Test
  public void fallbackMatchesOriginNotFullUrl() {
    AgentRequest request = connector.createRequest();

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request,
        "https://API.openai.com:443/v1/", true)).isEqualTo("none");
  }

  @Test
  public void noReasoningEffortWithoutTools() {
    AgentRequest request = connector.createRequest();

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request, OPENAI, false)).isNull();
  }

  @Test
  public void requestValueWins() {
    System.setProperty(AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "medium");
    AgentRequest request = connector.createRequest().reasoningEffort("low");

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request, OPENAI, true))
        .isEqualTo("low");
  }

  @Test
  public void blankRequestValueCountsAsUnset() {
    AgentRequest request = connector.createRequest().reasoningEffort("  ");

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request, OPENAI, true))
        .isEqualTo("none");
    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request, OPENAI, false)).isNull();
  }

  @Test
  public void serverDefaultAppliesToOtherEndpointWithoutTools() {
    System.setProperty(AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "medium");
    AgentRequest request = connector.createRequest().model("llama3");

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request,
        "http://localhost:11434/v1", false)).isEqualTo("medium");
  }

  @Test
  public void serverDefaultAppliesOnResponsesPathWithTools() {
    System.setProperty(AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "medium");

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(
        connector.createRequest().reasoningSummary("auto"), OPENAI, true)).isEqualTo("medium");
  }

  @Test
  public void serverDefaultFromEnv() {
    setEnv("high");
    AgentRequest request = connector.createRequest().model("gpt-6.1-terra");

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request, OPENAI, false))
        .isEqualTo("high");
  }

  @Test
  public void propertyWinsOverEnv() {
    System.setProperty(AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "low");
    setEnv("high");

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(connector.createRequest(), OPENAI, true))
        .isEqualTo("low");
  }

  @Test
  public void blankPropertyFallsThroughToEnv() {
    System.setProperty(AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "  ");
    setEnv("high");

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(connector.createRequest(), OPENAI, true))
        .isEqualTo("high");
  }

  @Test
  public void noFallbackOnOtherEndpoints() {
    AgentRequest request = connector.createRequest();

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request,
        "https://openrouter.ai/api/v1", true)).isNull();
    assertThat(AgentConnectorImpl.effectiveReasoningEffort(
        connector.createRequest().model("openai/" + AgentConnectorConstants.DEFAULT_MODEL),
        "https://openrouter.ai/api/v1", true)).isNull();
    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request,
        "http://localhost:11434/v1", true)).isNull();
    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request,
        "https://api.openai.com@attacker.test/v1", true)).isNull();
  }

  @Test
  public void noFallbackForOtherModels() {
    AgentRequest request = connector.createRequest().model("gpt-6.1-terra");

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request, OPENAI, true)).isNull();
  }

  @Test
  public void noFallbackWhenOperatorChangedDefaultModel() {
    System.setProperty(AgentConnectorConstants.DEFAULT_MODEL_PROPERTY, "gpt-6.1-terra");

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(connector.createRequest(), OPENAI, true))
        .isNull();
  }

  /** Matched exactly as sent: a padded name is not the default model and fails anyway. */
  @Test
  public void noFallbackForPaddedModelName() {
    AgentRequest request = connector.createRequest()
        .model(" " + AgentConnectorConstants.DEFAULT_MODEL + " ");

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request, OPENAI, true)).isNull();
  }

  @Test
  public void noFallbackOnResponsesPath() {
    AgentRequest request = connector.createRequest().reasoningSummary("auto");

    assertThat(AgentConnectorImpl.effectiveReasoningEffort(request, OPENAI, true)).isNull();
  }

  @Test
  public void createChatModelSendsEffectiveValue() {
    AgentRequest request = connector.createRequest();
    request.reasoningEffort(AgentConnectorImpl.effectiveReasoningEffort(request, OPENAI, true));

    ChatModel model = connector.createChatModel(request, "test-key", OPENAI, Map.of());

    assertThat(model).isInstanceOf(OpenAiChatModel.class);
    OpenAiChatRequestParameters params = (OpenAiChatRequestParameters) model.defaultRequestParameters();
    assertThat(params.reasoningEffort()).isEqualTo("none");
    assertThat(params.modelName()).isEqualTo(AgentConnectorConstants.DEFAULT_MODEL);
  }

  // ── execute() writes the effective value before createChatModel ──────────

  @Test
  public void executeSendsNoneWithLocalTool() {
    assertThat(reasoningEffortSeenByCreateChatModel(
        connector -> connector.createRequest().agentName("agent").message("hi")
            .toolClasses(AgentConnectorImplCoverageTest.HelloTool.class.getName())))
        .isEqualTo("none");
  }

  @Test
  public void executeSendsNoneWithMcpServersOnly() {
    assertThat(reasoningEffortSeenByCreateChatModel(
        connector -> connector.createRequest().agentName("agent").message("hi")
            .mcpServers("[{\"url\": \"http://localhost:8081/mcp\"}]")))
        .isEqualTo("none");
  }

  /** execute() and createChatModel pick the Responses API by the same rule. */
  @Test
  public void executeSendsNothingOnResponsesPathWithTool() {
    assertThat(reasoningEffortSeenByCreateChatModel(
        connector -> connector.createRequest().agentName("agent").message("hi")
            .reasoningSummary("auto")
            .toolClasses(AgentConnectorImplCoverageTest.HelloTool.class.getName())))
        .isNull();
  }

  @Test
  public void executeSendsNothingForEmptyMcpServerList() {
    assertThat(reasoningEffortSeenByCreateChatModel(
        connector -> connector.createRequest().agentName("agent").message("hi")
            .mcpServers("[]")))
        .isNull();
  }

  /** Malformed mcpServers still fails where the MCP clients are set up, after the model. */
  @Test
  public void executeStillReportsMalformedMcpServersAfterCreateChatModel() {
    assertThat(reasoningEffortSeenByCreateChatModel(
        connector -> connector.createRequest().agentName("agent").message("hi")
            .mcpServers("not json")))
        .isEqualTo("none");
    assertThat(AgentConnectorImpl.declaresMcpServers("not json")).isTrue();
    assertThat(AgentConnectorImpl.declaresMcpServers("[]")).isFalse();
    assertThat(AgentConnectorImpl.declaresMcpServers("  ")).isFalse();
    assertThat(AgentConnectorImpl.declaresMcpServers(null)).isFalse();
  }

  @Test
  public void executeSendsNothingWithoutTools() {
    assertThat(reasoningEffortSeenByCreateChatModel(
        connector -> connector.createRequest().agentName("agent").message("hi")))
        .isNull();
  }

  @Test
  public void executeSendsNothingForBlankRequestValueWithoutTools() {
    assertThat(reasoningEffortSeenByCreateChatModel(
        connector -> connector.createRequest().agentName("agent").message("hi")
            .reasoningEffort("  ")))
        .isNull();
  }

  @Test
  public void executeSendsNothingWithToolWhenOpenAiBaseUrlPointsElsewhere() {
    // The resolved base URL decides, not the request's empty baseUrl.
    ConnectorSettings.ENV_READER = name ->
        AgentConnectorConstants.ENV_BASE_URL.equals(name) ? "http://localhost:11434/v1" : null;

    assertThat(reasoningEffortSeenByCreateChatModel(
        connector -> connector.createRequest().agentName("agent").message("hi")
            .toolClasses(AgentConnectorImplCoverageTest.HelloTool.class.getName())))
        .isNull();
  }

  @Test
  public void executeSendsServerDefaultInsteadOfFallback() {
    System.setProperty(AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "low");

    assertThat(reasoningEffortSeenByCreateChatModel(
        connector -> connector.createRequest().agentName("agent").message("hi")
            .toolClasses(AgentConnectorImplCoverageTest.HelloTool.class.getName())))
        .isEqualTo("low");
  }

  // ── Warning when a server default replaces the fallback ──────────────────

  @Test
  public void warnsOnceWhenServerDefaultReplacesFallback() {
    System.setProperty(AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "low");

    List<ILoggingEvent> warnings = warningsDuring(() -> {
      assertThat(AgentConnectorImpl.effectiveReasoningEffort(connector.createRequest(), OPENAI,
          true)).isEqualTo("low");
      assertThat(AgentConnectorImpl.effectiveReasoningEffort(connector.createRequest(), OPENAI,
          true)).isEqualTo("low");
    });

    assertThat(warnings).hasSize(1);
    assertThat(warnings.get(0).getFormattedMessage())
        .contains("'low'", AgentConnectorConstants.DEFAULT_MODEL,
            AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "'none'");
  }

  @Test
  public void noWarningWhenServerDefaultIsNoneOrFallbackDoesNotApply() {
    List<ILoggingEvent> warnings = warningsDuring(() -> {
      System.setProperty(AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "none");
      assertThat(AgentConnectorImpl.effectiveReasoningEffort(connector.createRequest(), OPENAI,
          true)).isEqualTo("none");
      System.setProperty(AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "low");
      AgentConnectorImpl.effectiveReasoningEffort(connector.createRequest(), OPENAI, false);
      AgentConnectorImpl.effectiveReasoningEffort(
          connector.createRequest().model("gpt-6.1-terra"), OPENAI, true);
      AgentConnectorImpl.effectiveReasoningEffort(connector.createRequest(),
          "http://localhost:11434/v1", true);
      AgentConnectorImpl.effectiveReasoningEffort(
          connector.createRequest().reasoningSummary("auto"), OPENAI, true);
    });

    assertThat(warnings).isEmpty();
  }

  /** The value goes out unchanged and OpenAI only accepts lower case, so 'None' fails too. */
  @Test
  public void warnsWhenServerDefaultIsNoneInOtherCase() {
    System.setProperty(AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "None");

    List<ILoggingEvent> warnings = warningsDuring(() ->
        assertThat(AgentConnectorImpl.effectiveReasoningEffort(connector.createRequest(), OPENAI,
            true)).isEqualTo("None"));

    assertThat(warnings).hasSize(1);
    assertThat(warnings.get(0).getFormattedMessage()).contains("'None'");
  }

  private static List<ILoggingEvent> warningsDuring(Runnable action) {
    Logger logger = (Logger) LoggerFactory.getLogger(AgentConnectorImpl.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);
    try {
      action.run();
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
    return appender.list.stream()
        .filter(event -> event.getLevel() == Level.WARN)
        .filter(event -> event.getFormattedMessage().contains("server default reasoning effort"))
        .collect(Collectors.toList());
  }

  /**
   * Runs {@code execute()} and returns the reasoning effort on the request when
   * {@code createChatModel} is called. The override then aborts the run, so no model, tool or
   * MCP server is contacted. Unless a test sets {@code OPENAI_BASE_URL}, the default base URL
   * applies (see {@link #setUp()}).
   */
  private static String reasoningEffortSeenByCreateChatModel(
      Function<AgentConnectorImpl, AgentRequest> requestFactory) {
    String[] seen = new String[1];
    boolean[] called = new boolean[1];
    AgentConnectorImpl capturing = new AgentConnectorImpl() {
      @Override
      protected ChatModel createChatModel(AgentRequest request, String apiKey, String baseUrl,
          Map<String, String> customHeaders) {
        called[0] = true;
        seen[0] = request.getReasoningEffort();
        throw new IllegalStateException("stop after createChatModel");
      }
    };
    Throwable thrown = catchThrowable(() -> capturing.execute(requestFactory.apply(capturing)));
    Throwable root = thrown;
    while (root != null && root.getCause() != null) {
      root = root.getCause();
    }
    assertThat(root).hasMessage("stop after createChatModel");
    assertThat(called[0]).isTrue();
    return seen[0];
  }

  /** Simulates the env var for the server default. */
  private static void setEnv(String reasoningEffort) {
    ServerDefaultsIsolation.setConstantsEnvReader(
        name -> AgentConnectorConstants.DEFAULT_REASONING_EFFORT_ENV_VAR.equals(name)
            ? reasoningEffort : null);
  }

}
