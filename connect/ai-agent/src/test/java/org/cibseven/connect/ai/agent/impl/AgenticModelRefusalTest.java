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
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.ProcessEngineConfiguration;
import org.cibseven.bpm.engine.ProcessEngineException;
import org.cibseven.bpm.engine.impl.cfg.ProcessEnginePlugin;
import org.cibseven.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.cibseven.bpm.engine.runtime.Job;
import org.cibseven.bpm.engine.runtime.ProcessInstance;
import org.cibseven.bpm.engine.runtime.VariableInstance;
import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.ai.agent.AgentConnectorConstants;
import org.cibseven.connect.ai.agent.agentic.AgenticTurnRunner;
import org.cibseven.connect.plugin.impl.ConnectProcessEnginePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;

/**
 * An agentic ad hoc sub process with {@code cibseven.agentic.onModelRefusal = outcome}: a model
 * call the provider refuses ({@code responseBlocked}, {@code contextWindowExceeded}) ends the turn
 * with that code as its outcome and the provider's reason beside it, rather than failing the step
 * into an incident. The agent is not asked again in this entry: work it started still finishes,
 * then the sub process ends and the process goes on. Without the setting, or with
 * {@code incident}, a refusal fails the step as before ({@link ModelRejectionEngineTest}).
 *
 * <p>The model is an HTTP stub of the chat completions endpoint, one reply per request.
 */
public class AgenticModelRefusalTest {

  /** The scope's setting, as a modeller writes it. */
  private static final String ON_MODEL_REFUSAL = "cibseven.agentic.onModelRefusal";

  private static final Reply GUARDRAIL = new Reply(400, "{\"error\":{\"message\":"
      + "\"Violated guardrail policy\",\"type\":\"None\",\"param\":\"None\",\"code\":\"400\"}}");

  private static final Reply TOO_LONG = new Reply(400, "{\"error\":{\"message\":\"This model's"
      + " maximum context length is 8192 tokens. However, your messages resulted in 9000"
      + " tokens.\",\"type\":\"invalid_request_error\",\"param\":\"messages\","
      + "\"code\":\"context_length_exceeded\"}}");

  private HttpServer stub;
  private ExecutorService stubThreads;
  private int port;
  private ProcessEngine engine;
  private ServerDefaultsIsolation serverDefaults;
  private final AtomicInteger requests = new AtomicInteger();
  private final List<String> requestBodies = Collections.synchronizedList(new ArrayList<>());
  /** What the stub answers, one reply per request. */
  private final Deque<Reply> replies = new ArrayDeque<>();

  @BeforeEach
  public void startStub() throws IOException {
    serverDefaults = ServerDefaultsIsolation.isolate();
    stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    stub.createContext("/v1/", this::respond);
    stubThreads = Executors.newFixedThreadPool(4);
    stub.setExecutor(stubThreads);
    stub.start();
    port = stub.getAddress().getPort();
  }

  @AfterEach
  public void stop() {
    if (engine != null) {
      engine.close();
    }
    stub.stop(0);
    stubThreads.shutdownNow();
    serverDefaults.restore();
    ProcessStarterToolContext.clear();
  }

  private void respond(HttpExchange exchange) throws IOException {
    requestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    requests.incrementAndGet();
    Reply reply;
    synchronized (replies) {
      reply = replies.poll();
    }
    if (reply == null) {
      reply = answer("No more replies scripted.");
    }
    byte[] payload = reply.body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(reply.status, payload.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(payload);
    }
  }

  /** Before, the step failed, was retried, and ended in an incident. */
  @Test
  public void aBlockedCallEndsTheTurnWithTheOutcomeResponseBlocked() {
    replies.add(GUARDRAIL);
    deploy(model(onModelRefusal("outcome"), true));
    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("complaint");

    engine.getManagementService().executeJob(singleJob(pi).getId());

    assertThat(requests).as("the model was asked once").hasValue(1);
    assertThat(variable(pi, "turnOutcome")).isEqualTo(AgentConnector.ERROR_CODE_RESPONSE_BLOCKED);
    assertThat(variable(pi, "refusalReason")).isEqualTo("Violated guardrail policy");
    assertThat((String) variable(pi, "answer")).as("the answer the loop wrote")
        .contains(AgentConnector.ERROR_CODE_RESPONSE_BLOCKED)
        .contains("Violated guardrail policy");
    assertWaitsIn(pi, "done");
    assertThat(jobs(pi)).as("no step left, none failed").isEmpty();
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /** Without output parameters the outcome and the reason go to their default variables. */
  @Test
  public void aRequestTooLongEndsTheTurnWithTheOutcomeContextWindowExceeded() {
    replies.add(TOO_LONG);
    deploy(model(onModelRefusal("outcome"), false));
    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("complaint");

    engine.getManagementService().executeJob(singleJob(pi).getId());

    assertThat(requests).hasValue(1);
    assertThat(variable(pi, "agentOutcome"))
        .isEqualTo(AgentConnector.ERROR_CODE_CONTEXT_WINDOW_EXCEEDED);
    assertThat((String) variable(pi, "agentModelRefusalReason"))
        .contains("maximum context length is 8192 tokens");
    assertWaitsIn(pi, "done");
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /**
   * The default variable of the reason is written only by an agent whose refused call ends the
   * turn. Without the switch, or with it at incident, no turn ends in a refusal: such a scope
   * writes no variable of that name, and overwrites none the process holds.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"no switch", "incident"})
  public void withoutTheOutcomeSwitchNoReasonVariableIsWritten(String switched) {
    replies.add(answer("Done."));
    deploy(model(switched.equals("incident") ? onModelRefusal("incident") : "", false));
    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("complaint");

    engine.getManagementService().executeJob(singleJob(pi).getId());

    assertWaitsIn(pi, "done");
    assertThat(variable(pi, "agentOutcome")).as("the outcome keeps its default variable")
        .isNotNull();
    assertThat(engine.getRuntimeService().getVariables(pi.getId()))
        .as("no reason variable where no refusal can end the turn")
        .doesNotContainKey(AgenticTurnRunner.DEFAULT_MODEL_REFUSAL_REASON_VARIABLE);
  }

  /** With the switch the variable is there from the first turn on, null while nothing is refused. */
  @Test
  public void withTheOutcomeSwitchTheReasonVariableIsNullAfterAnAnsweredTurn() {
    replies.add(answer("Done."));
    deploy(model(onModelRefusal("outcome"), false));
    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("complaint");

    engine.getManagementService().executeJob(singleJob(pi).getId());

    assertWaitsIn(pi, "done");
    assertThat(engine.getRuntimeService().getVariables(pi.getId()))
        .containsKey(AgenticTurnRunner.DEFAULT_MODEL_REFUSAL_REASON_VARIABLE);
    assertThat(variable(pi, AgenticTurnRunner.DEFAULT_MODEL_REFUSAL_REASON_VARIABLE)).isNull();
  }

  /**
   * As at the turn limit: the agent is not asked again, but the user task it started is not
   * cancelled. Once it is done the scope ends, with no further model call and the refusal still
   * the outcome.
   */
  @Test
  public void workTheAgentStartedFinishesAndThenTheScopeEndsWithoutAskingAgain() {
    replies.add(toolCall("worker"));
    replies.add(GUARDRAIL);
    deploy(model(onModelRefusal("outcome"), true));
    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("complaint");

    TurnSteps.runToTheEnd(engine, pi.getId());

    assertThat(requests).as("the tool call, then the refused call").hasValue(2);
    assertThat(variable(pi, "turnOutcome")).isEqualTo(AgentConnector.ERROR_CODE_RESPONSE_BLOCKED);
    assertWaitsIn(pi, "worker");

    engine.getTaskService().complete(engine.getTaskService().createTaskQuery()
        .processInstanceId(pi.getId()).taskDefinitionKey("worker").singleResult().getId());
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "done");
    assertThat(requests).as("the agent was not asked again").hasValue(2);
    assertThat(variable(pi, "turnOutcome")).isEqualTo(AgentConnector.ERROR_CODE_RESPONSE_BLOCKED);
    assertThat(variable(pi, "refusalReason")).isEqualTo("Violated guardrail policy");
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /**
   * LangChain4j stores the turn's message before it asks the model; with the turn ended the
   * transaction commits, and that unanswered message would stay in a conversation the scope keeps
   * across its entries.
   */
  @Test
  public void aKeptConversationHoldsNothingOfTheRefusedCall() {
    replies.add(toolCall("worker"));
    replies.add(answer("Waiting for the worker."));
    replies.add(GUARDRAIL);
    deploy(model(onModelRefusal("outcome")
        + "<camunda:property name='cibseven.agentic.conversation' value='perActivity' />", true));
    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("complaint");
    TurnSteps.runToTheEnd(engine, pi.getId());
    assertThat(variable(pi, "turnOutcome")).isEqualTo("waiting");
    List<ChatMessage> before = storedConversation(pi);
    assertThat(before).as("the first turn's exchange").isNotEmpty();

    engine.getTaskService().complete(engine.getTaskService().createTaskQuery()
        .processInstanceId(pi.getId()).taskDefinitionKey("worker").singleResult().getId());
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "done");
    assertThat(variable(pi, "turnOutcome")).isEqualTo(AgentConnector.ERROR_CODE_RESPONSE_BLOCKED);
    assertThat(requestBodies).hasSize(3);
    assertThat(requestBodies.get(2)).as("the conversation went to the model")
        .contains("Waiting for the worker.");
    assertThat(storedConversation(pi)).as("the conversation without the refused call's message")
        .isEqualTo(before);
  }

  /** A guard: the template's preset value keeps a refusal an incident. */
  @Test
  public void withIncidentARefusalStillFailsTheStep() {
    replies.add(GUARDRAIL);
    deploy(model(onModelRefusal("incident"), true));
    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("complaint");
    Job step = singleJob(pi);

    Throwable failure = catchThrowable(
        () -> engine.getManagementService().executeJob(step.getId()));

    assertThat(causes(failure)).anyMatch(c -> c instanceof ModelRejectedException);
    assertThat(engine.getManagementService().createJobQuery().jobId(step.getId()).singleResult()
        .getRetries()).as("the step is retried").isEqualTo(2);
  }

  /**
   * The refused call is a tool's: an AI agent task the agent started, whose own model refused.
   * That is no refusal of the agent, and the turn does not end with it. Taken for the agent's own,
   * the step committed the outcome {@code responseBlocked} with the tool's execution left half
   * started, and the scope never ended. The step fails as for any failed tool instead: it is
   * retried, and then it is an incident.
   */
  @Test
  public void aToolsRefusalFailsTheStepAndDoesNotEndTheTurn() {
    for (int attempt = 0; attempt < 3; attempt++) {
      replies.add(toolCall("advisor"));
      replies.add(GUARDRAIL);
    }
    deploy(model(onModelRefusal("outcome"), true, advisor()));
    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("complaint");
    Job step = singleJob(pi);

    Throwable failure = catchThrowable(
        () -> engine.getManagementService().executeJob(step.getId()));

    assertThat(requestBodies).as("the agent's call, then the advisor's").hasSize(2);
    assertThat(requestBodies.get(1)).as("the refused call is the advisor's")
        .contains("Advise on the complaint.");
    assertThat(variable(pi, "turnOutcome")).as("the turn did not end with the tool's refusal")
        .isNull();
    assertThat(engine.getRuntimeService().createExecutionQuery().processInstanceId(pi.getId())
        .activityId("advisor").count()).as("nothing of the tool is left").isZero();
    assertThat(failure).as("the step failed").isNotNull();
    assertThat(causes(failure))
        .anyMatch(c -> c instanceof AgentConnectorException
            && !(c instanceof ModelRejectedException)
            && c.getMessage().startsWith("A tool failed: the model provider refused the tool's"
                + " own model call.")
            && c.getCause() instanceof ModelRejectedException);
    assertThat(engine.getManagementService().createJobQuery().jobId(step.getId()).singleResult()
        .getRetries()).as("the step is retried").isEqualTo(2);

    for (int attempt = 2; attempt <= 3; attempt++) {
      assertThat(catchThrowable(() -> engine.getManagementService().executeJob(step.getId())))
          .as("attempt " + attempt).isNotNull();
    }
    assertThat(engine.getRuntimeService().createIncidentQuery().processInstanceId(pi.getId())
        .count()).as("an incident after the last attempt").isEqualTo(1);
    assertThat(variable(pi, "turnOutcome")).isNull();
  }

  /** A typo would leave a modeller who asked for the outcome with incidents. */
  @Test
  public void aValueTheScopeDoesNotTakeIsRefused() {
    String model = model(onModelRefusal("sometimes"), true);

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Ad hoc sub process 'agent': 'sometimes' is not a value of "
            + ON_MODEL_REFUSAL + ".");
  }

  private static List<Throwable> causes(Throwable failure) {
    List<Throwable> chain = new ArrayList<>();
    for (Throwable t = failure; t != null && !chain.contains(t); t = t.getCause()) {
      chain.add(t);
    }
    return chain;
  }

  private List<Job> jobs(ProcessInstance pi) {
    return engine.getManagementService().createJobQuery().processInstanceId(pi.getId()).list();
  }

  private Job singleJob(ProcessInstance pi) {
    List<Job> jobs = jobs(pi);
    assertThat(jobs).as("the first step's job").hasSize(1);
    return jobs.get(0);
  }

  private Object variable(ProcessInstance pi, String name) {
    return engine.getRuntimeService().getVariable(pi.getId(), name);
  }

  /** The conversation the scope keeps across its entries: the instance's one chat memory. */
  private List<ChatMessage> storedConversation(ProcessInstance pi) {
    List<VariableInstance> memories = engine.getRuntimeService().createVariableInstanceQuery()
        .processInstanceIdIn(pi.getId())
        .variableNameLike(AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX + "%").list();
    assertThat(memories).as("the scope's conversation").hasSize(1);
    return ChatMessageDeserializer.messagesFromJson(String.valueOf(memories.get(0).getValue()));
  }

  private void assertWaitsIn(ProcessInstance pi, String taskKey) {
    assertThat(engine.getTaskService().createTaskQuery().processInstanceId(pi.getId())
        .singleResult().getTaskDefinitionKey()).isEqualTo(taskKey);
  }

  private void deploy(String bpmn) {
    StandaloneInMemProcessEngineConfiguration configuration =
        new StandaloneInMemProcessEngineConfiguration();
    configuration.setProcessEngineName("agentic-model-refusal");
    configuration.setJdbcUrl("jdbc:h2:mem:agentic-model-refusal;DB_CLOSE_DELAY=-1");
    configuration.setJobExecutorActivate(false);
    configuration.setHistoryTimeToLive("P30D");
    configuration.setHistory(ProcessEngineConfiguration.HISTORY_FULL);
    configuration.setProcessEnginePlugins(
        Collections.<ProcessEnginePlugin>singletonList(new ConnectProcessEnginePlugin()));
    engine = configuration.buildProcessEngine();
    engine.getRepositoryService().createDeployment()
        .addString("agentic-model-refusal.bpmn20.xml", bpmn).deploy();
  }

  private static String onModelRefusal(String value) {
    return "<camunda:property name='" + ON_MODEL_REFUSAL + "' value='" + value + "' />";
  }

  /**
   * The agentic scope 'agent' with the user task 'worker' as its tool, between start and the user
   * task 'done'; with outputs, the answer, the outcome and the reason go to 'answer',
   * 'turnOutcome' and 'refusalReason'.
   */
  private String model(String properties, boolean withOutputs) {
    return model(properties, withOutputs, "<userTask id='worker' name='Worker' />");
  }

  /** The agentic scope 'agent' as above, with {@code tools} as its tools. */
  private String model(String properties, boolean withOutputs, String tools) {
    return "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/agentic-model-refusal'>"
        + "<process id='complaint' isExecutable='true'>"
        + "<startEvent id='start' />"
        + "<sequenceFlow id='f1' sourceRef='start' targetRef='agent' />"
        + "<adHocSubProcess id='agent'>"
        + "<extensionElements>"
        + "<camunda:properties>" + properties + "</camunda:properties>"
        + "<camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "<camunda:inputOutput>"
        + "<camunda:inputParameter name='message'>Handle the complaint.</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub-model</camunda:inputParameter>"
        + "<camunda:inputParameter name='apiKey'>stub-key</camunda:inputParameter>"
        + "<camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + port
        + "/v1</camunda:inputParameter>"
        + (withOutputs
            ? "<camunda:outputParameter name='answer'>${output}</camunda:outputParameter>"
              + "<camunda:outputParameter name='turnOutcome'>${outcome}</camunda:outputParameter>"
              + "<camunda:outputParameter name='refusalReason'>${modelRefusalReason}"
              + "</camunda:outputParameter>"
            : "")
        + "</camunda:inputOutput>"
        + "</camunda:connector>"
        + "</extensionElements>"
        + tools
        + "</adHocSubProcess>"
        + "<sequenceFlow id='f2' sourceRef='agent' targetRef='done' />"
        + "<userTask id='done' />"
        + "</process>"
        + "</definitions>";
  }

  /**
   * The tool 'advisor': an AI agent task that asks its own model, synchronously, within the
   * agent's step. A refusal fails it, the default.
   */
  private String advisor() {
    return "<serviceTask id='advisor' name='Advisor'>"
        + "<extensionElements><camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "<camunda:inputOutput>"
        + "<camunda:inputParameter name='agentName'>advisor</camunda:inputParameter>"
        + "<camunda:inputParameter name='message'>Advise on the complaint.</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub-model</camunda:inputParameter>"
        + "<camunda:inputParameter name='apiKey'>stub-key</camunda:inputParameter>"
        + "<camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + port
        + "/v1</camunda:inputParameter>"
        + "<camunda:outputParameter name='advice'>${output}</camunda:outputParameter>"
        + "</camunda:inputOutput>"
        + "</camunda:connector></extensionElements>"
        + "</serviceTask>";
  }

  private static Reply answer(String text) {
    return new Reply(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"created\":1,"
        + "\"model\":\"stub\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
        + "\"content\":\"" + text + "\"},\"finish_reason\":\"stop\"}],"
        + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}");
  }

  private static Reply toolCall(String tool) {
    return new Reply(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"created\":1,"
        + "\"model\":\"stub\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
        + "\"content\":null,\"tool_calls\":[{\"id\":\"call-1\",\"type\":\"function\","
        + "\"function\":{\"name\":\"" + tool + "\",\"arguments\":\"{}\"}}]},"
        + "\"finish_reason\":\"tool_calls\"}],"
        + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}");
  }

  /** One answer of the stub: its HTTP status and body. */
  private static final class Reply {
    final int status;
    final String body;

    Reply(int status, String body) {
      this.status = status;
      this.body = body;
    }
  }
}
