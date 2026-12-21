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
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.ProcessEngineConfiguration;
import org.cibseven.bpm.engine.ProcessEngineException;
import org.cibseven.bpm.engine.impl.cfg.ProcessEnginePlugin;
import org.cibseven.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.cibseven.bpm.engine.runtime.ProcessInstance;
import org.cibseven.bpm.engine.variable.Variables;
import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.ai.agent.AgentConnectorConstants;
import org.cibseven.connect.plugin.impl.ConnectProcessEnginePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.data.message.ChatMessageType;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;

/**
 * An AI agent service task with {@code onModelRefusal = error} (CIB7-2941): the provider refusing
 * a model call ({@code responseBlocked}, {@code contextWindowExceeded}) is a BPMN error with that
 * code, the reason in its message, for an error boundary event to catch, rather than an incident.
 * A model where nothing would catch it, or with a value the connector does not take, is refused
 * at deployment. Without the setting a refusal fails the task, as before
 * ({@link ModelRejectionEngineTest}).
 */
public class ModelRefusalBpmnErrorTest {

  private static final String GUARDRAIL = "{\"error\":{\"message\":\"Violated guardrail policy\","
      + "\"type\":\"None\",\"param\":\"None\",\"code\":\"400\"}}";

  private static final String TOO_LONG = "{\"error\":{\"message\":\"This model's maximum context"
      + " length is 8192 tokens. However, your messages resulted in 9000 tokens.\","
      + "\"type\":\"invalid_request_error\",\"param\":\"messages\","
      + "\"code\":\"context_length_exceeded\"}}";

  /** An answer that calls the tool 'lookUp'. */
  private static final String TOOL_CALL = "{\"id\":\"c\",\"object\":\"chat.completion\","
      + "\"created\":1,\"model\":\"stub\",\"choices\":[{\"index\":0,\"message\":{\"role\":"
      + "\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call-1\",\"type\":"
      + "\"function\",\"function\":{\"name\":\"lookUp\",\"arguments\":\"{}\"}}]},"
      + "\"finish_reason\":\"tool_calls\"}],"
      + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";

  private static final String MEMORY_VARIABLE =
      AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX + "case-7";

  private HttpServer stub;
  private ExecutorService stubThreads;
  private int port;
  private ProcessEngine engine;
  private ServerDefaultsIsolation serverDefaults;
  private final AtomicInteger requests = new AtomicInteger();
  private final List<String> requestBodies = Collections.synchronizedList(new ArrayList<>());
  private volatile int status;
  private volatile String body;
  /** Answers given first, one per request, each a status and a body; then status and body. */
  private final Deque<Object[]> replies = new ArrayDeque<>();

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
    Object[] reply;
    synchronized (replies) {
      reply = replies.poll();
    }
    byte[] payload = ((reply == null) ? body : (String) reply[1]).getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders((reply == null) ? status : (Integer) reply[0], payload.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(payload);
    }
  }

  /** Before, the guardrail's refusal failed the task, and the job ended in an incident. */
  @Test
  public void aBlockedCallIsCaughtByTheBoundaryEventForItsCode() {
    status = 400;
    body = GUARDRAIL;
    deploy(process(task(onModelRefusal("error")) + boundaryFor("blocked", "onBlocked")
        + boundaryFor("tooLong", "onTooLong")));

    ProcessInstance instance = engine.getRuntimeService().startProcessInstanceByKey("complaint");

    assertWaitsIn(instance, "onBlocked");
    assertThat((String) engine.getRuntimeService().getVariable(instance.getId(), "why"))
        .contains(AgentConnector.ERROR_CODE_RESPONSE_BLOCKED)
        .contains("Violated guardrail policy");
    assertThat(engine.getManagementService().createJobQuery().count()).as("no failed job").isZero();
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
    assertThat(requests).as("the model was asked once").hasValue(1);
  }

  @Test
  public void aRequestTooLongIsCaughtByABoundaryEventForEveryError() {
    status = 400;
    body = TOO_LONG;
    deploy(process(task(onModelRefusal("error")) + boundaryForEveryError("summarize")));

    ProcessInstance instance = engine.getRuntimeService().startProcessInstanceByKey("complaint");

    assertWaitsIn(instance, "refused");
    assertThat(engine.getRuntimeService().getVariable(instance.getId(), "code"))
        .isEqualTo(AgentConnector.ERROR_CODE_CONTEXT_WINDOW_EXCEEDED);
    assertThat((String) engine.getRuntimeService().getVariable(instance.getId(), "why"))
        .contains("maximum context length is 8192 tokens");
    assertThat(requests).hasValue(1);
  }

  /** A guard: with the preset value a boundary event for every error catches nothing. */
  @Test
  public void withIncidentTheRefusalFailsTheTaskDespiteABoundaryEvent() {
    status = 400;
    body = GUARDRAIL;
    deploy(process(task(onModelRefusal("incident")) + boundaryForEveryError("summarize")));

    Throwable failure = catchThrowable(
        () -> engine.getRuntimeService().startProcessInstanceByKey("complaint"));

    assertThat(causes(failure)).anyMatch(c -> c instanceof ModelRejectedException);
  }

  /**
   * LangChain4j stores the task's message before it asks the model; with the error caught the
   * transaction commits, and that unanswered message would stay in the conversation.
   */
  @Test
  public void theConversationStaysAsItWasBeforeTheRefusedCall() {
    status = 400;
    body = GUARDRAIL;
    deploy(process(task(onModelRefusal("error") + chatMemory())
        + boundaryForEveryError("summarize")));
    List<ChatMessage> earlier = Arrays.asList(UserMessage.from("Earlier question"),
        AiMessage.from("Earlier answer"));
    Map<String, Object> variables = Variables.createVariables().putValue(MEMORY_VARIABLE,
        Variables.objectValue(ChatMessageSerializer.messagesToJson(earlier)).create());

    ProcessInstance instance = engine.getRuntimeService()
        .startProcessInstanceByKey("complaint", variables);

    assertWaitsIn(instance, "refused");
    assertThat(requestBodies).as("the conversation went to the model").hasSize(1);
    assertThat(requestBodies.get(0)).contains("Earlier question").contains("Summarize");
    Object stored = engine.getRuntimeService().getVariable(instance.getId(), MEMORY_VARIABLE);
    assertThat(ChatMessageDeserializer.messagesFromJson(stored.toString()))
        .as("the conversation without the refused call's messages").isEqualTo(earlier);
  }

  /**
   * The refused call is the second: the first was answered with a tool call, and the tool ran.
   * What the tool did commits with the error, so the conversation keeps the exchange, and a later
   * call does not run the tool again.
   */
  @Test
  public void aToolCallThatRanBeforeTheRefusedCallStaysInTheConversation() {
    replies.add(new Object[] {200, TOOL_CALL});
    replies.add(new Object[] {400, GUARDRAIL});
    deploy(process(task(onModelRefusal("error") + chatMemory()
        + "<camunda:inputParameter name='toolClasses'>" + LookUp.class.getName()
        + "</camunda:inputParameter>") + boundaryForEveryError("summarize")));

    ProcessInstance instance = engine.getRuntimeService().startProcessInstanceByKey("complaint");

    assertWaitsIn(instance, "refused");
    assertThat(requests).as("the call answered with the tool call, then the refused one")
        .hasValue(2);
    assertThat(requestBodies.get(1)).as("the tool ran").contains("record 42");
    Object stored = engine.getRuntimeService().getVariable(instance.getId(), MEMORY_VARIABLE);
    assertThat(stored).as("the conversation is kept").isNotNull();
    List<ChatMessage> conversation = ChatMessageDeserializer.messagesFromJson(stored.toString());
    assertThat(conversation).extracting(ChatMessage::type)
        .as("the system message, the task's message, the tool call, its result")
        .containsExactly(ChatMessageType.SYSTEM, ChatMessageType.USER, ChatMessageType.AI,
            ChatMessageType.TOOL_EXECUTION_RESULT);
    assertThat(((UserMessage) conversation.get(1)).singleText())
        .isEqualTo("Summarize the complaint.");
    assertThat(((AiMessage) conversation.get(2)).toolExecutionRequests())
        .extracting(ToolExecutionRequest::name).containsExactly("lookUp");
    assertThat(((ToolExecutionResultMessage) conversation.get(3)).text()).isEqualTo("record 42");
  }

  /** A conversation the refused call would have started is not there at all. */
  @Test
  public void aConversationTheRefusedCallWouldHaveStartedIsNotStored() {
    status = 400;
    body = GUARDRAIL;
    deploy(process(task(onModelRefusal("error") + chatMemory())
        + boundaryForEveryError("summarize")));

    ProcessInstance instance = engine.getRuntimeService().startProcessInstanceByKey("complaint");

    assertWaitsIn(instance, "refused");
    assertThat(engine.getRuntimeService().getVariables(instance.getId()))
        .doesNotContainKey(MEMORY_VARIABLE);
  }

  /** A handler around the task catches the error as one on it would: the engine walks up. */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"a boundary event on the sub process", "an event sub process"})
  public void aHandlerAroundTheTaskCatchesTheError(String handler) {
    status = 400;
    body = GUARDRAIL;
    String model = handler.startsWith("a boundary")
        ? process("<subProcess id='work'><startEvent id='workStart' />"
            + "<sequenceFlow id='w1' sourceRef='workStart' targetRef='summarize' />"
            + task(onModelRefusal("error"))
            + "<sequenceFlow id='w2' sourceRef='summarize' targetRef='workEnd' />"
            + "<endEvent id='workEnd' /></subProcess>" + boundaryForEveryError("work"), "work")
        : process(task(onModelRefusal("error")) + "<subProcess id='onRefusal'"
            + " triggeredByEvent='true'><startEvent id='refusalStart'>"
            + "<errorEventDefinition camunda:errorCodeVariable='code' /></startEvent>"
            + "<sequenceFlow id='r1' sourceRef='refusalStart' targetRef='refused' />"
            + "<userTask id='refused' /></subProcess>");
    deploy(model);

    ProcessInstance instance = engine.getRuntimeService().startProcessInstanceByKey("complaint");

    assertWaitsIn(instance, "refused");
    assertThat(engine.getRuntimeService().createVariableInstanceQuery()
        .processInstanceIdIn(instance.getId()).variableName("code").singleResult().getValue())
        .isEqualTo(AgentConnector.ERROR_CODE_RESPONSE_BLOCKED);
  }

  /** The engine would end the path silently for an error nothing catches. */
  @Test
  public void aModelWhereNothingCatchesTheErrorIsRefused() {
    String model = process(task(onModelRefusal("error")));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'summarize': onModelRefusal is 'error', but nothing"
            + " catches responseBlocked, contextWindowExceeded.");
  }

  /**
   * A boundary event on the call activity of a calling process catches the codes too, which the
   * deployment cannot see: the task says so with its property, and deploys.
   */
  @Test
  public void aTaskWhoseCallerCatchesTheErrorDeploys() {
    deploy(process(caughtBy(task(onModelRefusal("error")), "caughtByCaller")));

    assertThat(engine.getRepositoryService().createProcessDefinitionQuery().count()).isEqualTo(1);
  }

  @Test
  public void anUnknownValueOfTheCaughtByPropertyIsRefused() {
    String model = process(caughtBy(task(onModelRefusal("error")), "caller"));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'summarize': 'caller' is not a value of"
            + " cibseven.agent.modelRefusal: the only one is 'caughtByCaller'");
  }

  /** The message of a refused model names the property for a process whose caller catches. */
  @Test
  public void theRefusalNamesThePropertyForACallerThatCatches() {
    String model = process(task(onModelRefusal("error")));

    assertThatThrownBy(() -> deploy(model))
        .hasMessageContaining("set the property cibseven.agent.modelRefusal of the task to"
            + " 'caughtByCaller'");
  }

  /** With the engine's exceptions after an unhandled BPMN error, nothing is silent: no handler. */
  @Test
  public void withExceptionsAfterAnUnhandledBpmnErrorNoHandlerIsNeeded() {
    deploy(process(task(onModelRefusal("error"))), true);

    assertThat(engine.getRepositoryService().createProcessDefinitionQuery().count()).isEqualTo(1);
  }

  /** A tool of an agentic scope cannot leave its error to a caller: the scope stops it. */
  @Test
  public void aToolOfAnAgenticScopeIsNotCoveredByItsCaller() {
    String model = agentic(caughtBy(task(onModelRefusal("error")), "caughtByCaller"), "");

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("It is a tool of the agentic ad hoc sub process 'agent'");
  }

  @Test
  public void aModelWhereNothingCatchesOneOfTheCodesIsRefused() {
    String model = process(task(onModelRefusal("error")) + boundaryFor("blocked", "onBlocked"));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("nothing catches contextWindowExceeded.");
  }

  /**
   * The task is a tool of an agentic scope: an error that leaves the tool for a handler of the
   * agentic scope is not caught there, so a boundary event on the scope does not count. The
   * message says what an error nothing catches does there: the agent is told the tool did not
   * complete and the error's code, and the process has no path for it.
   */
  @Test
  public void aToolOfAnAgenticScopeIsNotCoveredByABoundaryEventOnTheScope() {
    String model = agentic(task(onModelRefusal("error")), boundaryForEveryError("agent"));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'summarize': onModelRefusal is 'error', but nothing"
            + " catches responseBlocked, contextWindowExceeded.")
        .hasMessageContaining("It is a tool of the agentic ad hoc sub process 'agent'")
        .hasMessageContaining("an error nothing catches has no path in the process: the agent is"
            + " only told that the tool did not complete, and the error's code.");
  }

  /** A handler inside the agentic scope counts: on the task, or on the sub process it is in. */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"a boundary event on the task",
      "a boundary event on the sub process that is the tool"})
  public void aToolOfAnAgenticScopeIsCoveredByAHandlerInsideTheScope(String handler) {
    String tool = handler.endsWith("the task")
        ? task(onModelRefusal("error")) + boundaryForEveryError("summarize")
        : "<subProcess id='work'><startEvent id='workStart' />"
            + "<sequenceFlow id='w1' sourceRef='workStart' targetRef='summarize' />"
            + task(onModelRefusal("error"))
            + "<sequenceFlow id='w2' sourceRef='summarize' targetRef='workEnd' />"
            + "<endEvent id='workEnd' /></subProcess>" + boundaryForEveryError("work");

    deploy(agentic(tool, ""));

    assertThat(engine.getRepositoryService().createProcessDefinitionQuery()
        .processDefinitionKey("complaint").count()).isEqualTo(1);
  }

  @Test
  public void aValueTheConnectorDoesNotTakeIsRefused() {
    String model = process(task(onModelRefusal("sometimes"))
        + boundaryForEveryError("summarize"));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'summarize': 'sometimes' is not a value of"
            + " onModelRefusal (On a model refusal).");
  }

  /**
   * The value is fixed, as the scope's onLimit is. The deployment cannot tell what an expression
   * gives, and one that gives 'error' where nothing catches it would end the path silently.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"${mode}", "#{mode}"})
  public void anExpressionIsRefused(String expression) {
    String model = process(task(onModelRefusal(expression)));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'summarize': 'On a model refusal' takes a fixed value,"
            + " Incident or Throw a BPMN error, not an expression, but onModelRefusal is '"
            + expression + "'.");
  }

  /** A script is no fixed value either, nor is a list or a map. */
  @Test
  public void aScriptIsRefused() {
    String model = process(task("<camunda:inputParameter name='onModelRefusal'>"
        + "<camunda:script scriptFormat='groovy'>'error'</camunda:script>"
        + "</camunda:inputParameter>"));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'summarize': 'On a model refusal' takes a fixed value,"
            + " Incident or Throw a BPMN error, not a script. Write 'incident' or 'error'.");
  }

  /** Read as the connector reads it: a no-break space pasted around the value is no part of it. */
  @Test
  public void aNoBreakSpaceAroundTheValueIsNoPartOfIt() {
    String model = process(task(onModelRefusal("&#160;error&#160;")));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'summarize': onModelRefusal is 'error', but nothing"
            + " catches responseBlocked, contextWindowExceeded.");
  }

  /** A tool of the task's agent. */
  public static class LookUp {
    @Tool("Looks the complaint up.")
    public String lookUp() {
      return "record 42";
    }
  }

  private static List<Throwable> causes(Throwable failure) {
    List<Throwable> chain = new ArrayList<>();
    for (Throwable t = failure; t != null && !chain.contains(t); t = t.getCause()) {
      chain.add(t);
    }
    return chain;
  }

  private void assertWaitsIn(ProcessInstance instance, String taskKey) {
    assertThat(engine.getTaskService().createTaskQuery().processInstanceId(instance.getId())
        .singleResult().getTaskDefinitionKey()).isEqualTo(taskKey);
  }

  private void deploy(String bpmn) {
    deploy(bpmn, false);
  }

  private void deploy(String bpmn, boolean exceptionsAfterUnhandledBpmnError) {
    StandaloneInMemProcessEngineConfiguration configuration =
        new StandaloneInMemProcessEngineConfiguration();
    configuration.setEnableExceptionsAfterUnhandledBpmnError(exceptionsAfterUnhandledBpmnError);
    configuration.setProcessEngineName("model-refusal-bpmn-error");
    configuration.setJdbcUrl("jdbc:h2:mem:model-refusal-bpmn-error;DB_CLOSE_DELAY=-1");
    configuration.setJobExecutorActivate(false);
    configuration.setHistoryTimeToLive("P30D");
    configuration.setHistory(ProcessEngineConfiguration.HISTORY_FULL);
    configuration.setProcessEnginePlugins(
        Collections.<ProcessEnginePlugin>singletonList(new ConnectProcessEnginePlugin()));
    engine = configuration.buildProcessEngine();
    engine.getRepositoryService().createDeployment()
        .addString("model-refusal.bpmn20.xml", bpmn).deploy();
  }

  private static String onModelRefusal(String value) {
    return "<camunda:inputParameter name='onModelRefusal'>" + value + "</camunda:inputParameter>";
  }

  /** {@code task} with the property cibseven.agent.modelRefusal set to {@code value}. */
  private static String caughtBy(String task, String value) {
    return task.replace("<extensionElements>", "<extensionElements><camunda:properties>"
        + "<camunda:property name='cibseven.agent.modelRefusal' value='" + value + "' />"
        + "</camunda:properties>");
  }

  private static String chatMemory() {
    return "<camunda:inputParameter name='useChatMemory'>true</camunda:inputParameter>"
        + "<camunda:inputParameter name='memoryId'>case-7</camunda:inputParameter>";
  }

  /** The AI agent task 'summarize'. */
  private String task(String moreInputs) {
    return "<serviceTask id='summarize'>"
        + "<extensionElements><camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "<camunda:inputOutput>"
        + "<camunda:inputParameter name='agentName'>summarizer</camunda:inputParameter>"
        + "<camunda:inputParameter name='message'>Summarize the complaint.</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub-model</camunda:inputParameter>"
        + "<camunda:inputParameter name='apiKey'>stub-key</camunda:inputParameter>"
        + "<camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + port
        + "/v1</camunda:inputParameter>"
        + moreInputs
        + "<camunda:outputParameter name='summary'>${output}</camunda:outputParameter>"
        + "</camunda:inputOutput>"
        + "</camunda:connector></extensionElements>"
        + "</serviceTask>";
  }

  /** A boundary event on 'summarize' for one code, by its error's id, and a user task after it. */
  private static String boundaryFor(String errorRef, String userTask) {
    return "<boundaryEvent id='" + errorRef + "Boundary' attachedToRef='summarize'>"
        + "<errorEventDefinition errorRef='" + errorRef + "' camunda:errorMessageVariable='why' />"
        + "</boundaryEvent>"
        + "<sequenceFlow id='" + errorRef + "Flow' sourceRef='" + errorRef + "Boundary'"
        + " targetRef='" + userTask + "' />"
        + "<userTask id='" + userTask + "' />";
  }

  /** A boundary event on {@code attachedTo} for every error, and the user task 'refused'. */
  private static String boundaryForEveryError(String attachedTo) {
    return "<boundaryEvent id='anyError' attachedToRef='" + attachedTo + "'>"
        + "<errorEventDefinition camunda:errorCodeVariable='code'"
        + " camunda:errorMessageVariable='why' /></boundaryEvent>"
        + "<sequenceFlow id='anyErrorFlow' sourceRef='anyError' targetRef='refused' />"
        + "<userTask id='refused' />";
  }

  /**
   * The agentic scope 'agent' with {@code tools} in it and {@code around} beside it, between start
   * and the user task 'done'.
   */
  private String agentic(String tools, String around) {
    return process("<adHocSubProcess id='agent'>"
        + "<extensionElements><camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "<camunda:inputOutput>"
        + "<camunda:inputParameter name='message'>Handle the complaint.</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub-model</camunda:inputParameter>"
        + "<camunda:inputParameter name='apiKey'>stub-key</camunda:inputParameter>"
        + "<camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + port
        + "/v1</camunda:inputParameter>"
        + "</camunda:inputOutput>"
        + "</camunda:connector></extensionElements>"
        + tools
        + "</adHocSubProcess>" + around, "agent");
  }

  /** The task 'summarize' between start and the user task 'done', with what goes beside it. */
  private static String process(String taskAndMore) {
    return process(taskAndMore, "summarize");
  }

  /** {@code body}, whose element {@code first} the start event leads to and 'done' follows. */
  private static String process(String body, String first) {
    return "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/model-refusal'>"
        + "<error id='blocked' errorCode='" + AgentConnector.ERROR_CODE_RESPONSE_BLOCKED + "' />"
        + "<error id='tooLong' errorCode='" + AgentConnector.ERROR_CODE_CONTEXT_WINDOW_EXCEEDED
        + "' />"
        + "<process id='complaint' isExecutable='true'>"
        + "<startEvent id='start' />"
        + "<sequenceFlow id='f1' sourceRef='start' targetRef='" + first + "' />"
        + body
        + "<sequenceFlow id='f2' sourceRef='" + first + "' targetRef='done' />"
        + "<userTask id='done' />"
        + "</process>"
        + "</definitions>";
  }
}
