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

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.el.ELResolver;

import org.cibseven.bpm.application.ProcessApplicationExecutionException;
import org.cibseven.bpm.application.ProcessApplicationInterface;
import org.cibseven.bpm.application.impl.EmbeddedProcessApplication;
import org.cibseven.bpm.engine.OptimisticLockingException;
import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.ProcessEngineConfiguration;
import org.cibseven.bpm.engine.TaskService;
import org.cibseven.bpm.engine.delegate.BpmnError;
import org.cibseven.bpm.engine.delegate.DelegateExecution;
import org.cibseven.bpm.engine.delegate.DelegateTask;
import org.cibseven.bpm.engine.delegate.Expression;
import org.cibseven.bpm.engine.delegate.JavaDelegate;
import org.cibseven.bpm.engine.delegate.TaskListener;
import org.cibseven.bpm.engine.externaltask.LockedExternalTask;
import org.cibseven.bpm.engine.history.HistoricVariableInstance;
import org.cibseven.bpm.engine.history.HistoricVariableUpdate;
import org.cibseven.bpm.engine.impl.cfg.AbstractProcessEnginePlugin;
import org.cibseven.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.cibseven.bpm.engine.impl.cfg.ProcessEnginePlugin;
import org.cibseven.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.cibseven.bpm.engine.impl.el.ReadOnlyMapELResolver;
import org.cibseven.bpm.engine.impl.jobexecutor.JobExecutor;
import org.cibseven.bpm.engine.impl.persistence.deploy.cache.DeploymentCache;
import org.cibseven.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.cibseven.bpm.engine.impl.pvm.delegate.ActivityExecution;
import org.cibseven.bpm.engine.impl.pvm.delegate.SignallableActivityBehavior;
import org.cibseven.bpm.engine.repository.DeploymentBuilder;
import org.cibseven.bpm.engine.impl.util.ClockUtil;
import org.cibseven.bpm.engine.impl.variable.serializer.AbstractObjectValueSerializer;
import org.cibseven.bpm.engine.impl.variable.serializer.TypedValueSerializer;
import org.cibseven.bpm.engine.runtime.Incident;
import org.cibseven.bpm.engine.runtime.Job;
import org.cibseven.bpm.engine.runtime.ProcessInstance;
import org.cibseven.bpm.engine.runtime.VariableInstance;
import org.cibseven.bpm.engine.task.Task;
import org.cibseven.bpm.engine.variable.Variables;
import org.cibseven.bpm.engine.variable.value.ObjectValue;
import org.cibseven.connect.ai.agent.AgentConnectorConstants;
import org.cibseven.connect.ai.agent.agentic.AdHocAgentState;
import org.cibseven.connect.ai.agent.agentic.AgenticTurnJobHandler;
import org.cibseven.connect.plugin.impl.ConnectProcessEnginePlugin;
import org.cibseven.spin.DataFormats;
import org.cibseven.spin.impl.json.jackson.format.JacksonJsonDataFormat;
import org.cibseven.spin.impl.json.jackson.format.MapJacksonJsonTypeDetector;
import org.cibseven.spin.plugin.impl.SpinProcessEnginePlugin;
import org.cibseven.spin.spi.DataFormatConfigurator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The turn as a job: the agent is asked, what it starts runs, and what it does at the end of a
 * turn decides whether the scope lives on.
 *
 * <p>The model is a stub that answers from a script, so each test is a sequence of steps rather
 * than a race, and no language model is called.
 */
public class AgenticTurnJobTest {

  private static final int STUB_PORT = 8099;

  private HttpServer stub;
  /** The engine-wide retry cycle the next {@code start} configures; none by default. */
  private String engineRetryCycle;
  /** Whether the next {@code start}'s job executor queues a job a job creates on its thread. */
  private boolean hintJobExecutor = true;
  /** Whether the next {@code start}'s engine gives every job a due date. */
  private boolean ensureJobDueDateNotNull;
  /** The default serialization format the next {@code start} configures; the engine's own if null. */
  private String defaultSerializationFormat;
  /** Whether the next {@code start}'s engine uses Spin JSON with the map type detector. */
  private boolean spinJsonWithMapTypeDetector;
  /** Builds the engine without the AI agent's command start interceptor (CIB7-2438). */
  private boolean withoutCommandStart;
  /** Builds the engine with {@code enableExceptionsAfterUnhandledBpmnError} on. */
  private boolean exceptionsAfterUnhandledBpmnError;
  private final ConcurrentLinkedQueue<String> script = new ConcurrentLinkedQueue<>();
  private ProcessEngine engine;

  @BeforeEach
  public void startStub() throws IOException {
    stub = HttpServer.create(new InetSocketAddress("127.0.0.1", STUB_PORT), 0);
    stub.createContext("/v1/chat/completions", this::respond);
    stub.setExecutor(null);
    stub.start();
  }

  @AfterEach
  public void stopEverything() {
    ClockUtil.reset();
    if (engine != null) {
      engine.close();
      engine = null;
    }
    if (stub != null) {
      stub.stop(0);
      stub = null;
    }
    if (spinJsonWithMapTypeDetector) {
      // Spin's data formats are global: drop the detector for whatever runs next.
      DataFormats.loadDataFormats(SpinProcessEnginePlugin.class.getClassLoader());
    }
  }

  @Test
  public void aTurnStartsWhatTheAgentAsksFor() {
    // The activity is its own tool: the model names it directly, no id parameter.
    script.add(toolCall("worker", "{}"));
    script.add(answer("Started."));
    ProcessInstance pi = start();

    runWaitingTurn();

    assertThat(engine.getTaskService().createTaskQuery().list()).hasSize(1);
    assertThat(alive(pi)).isTrue();
  }

  /**
   * A tenant's turn job belongs to the tenant and names its process definition (CIB7-2149), the one
   * created on entry and the one a step schedules for the next: a job query by tenant or by process
   * definition finds it. A bare job would carry neither. Its job definition is CIB7-2210.
   */
  @Test
  public void aTenantsTurnJobCarriesItsTenantAndProcessDefinition() {
    script.add(toolCall("worker", "{}"));
    ProcessInstance pi = start(model(), Collections.<String, Object>emptyMap(), null, "t1");

    Job onEntry = engine.getManagementService().createJobQuery().singleResult();
    assertTurnJobOf(onEntry, pi, "t1");

    engine.getManagementService().executeJob(onEntry.getId());
    Job nextStep = engine.getManagementService().createJobQuery().singleResult();
    assertThat(nextStep.getId()).as("the step called a tool, so a further step waits")
        .isNotEqualTo(onEntry.getId());
    assertTurnJobOf(nextStep, pi, "t1");

    assertThat(engine.getManagementService().createJobQuery().tenantIdIn("t1").count()).isOne();
    assertThat(engine.getManagementService().createJobQuery()
        .processDefinitionKey("agenticTurn").count()).isOne();
  }

  private void assertTurnJobOf(Job job, ProcessInstance pi, String tenantId) {
    assertThat(job.getTenantId()).as("the turn job's tenant").isEqualTo(tenantId);
    assertThat(job.getProcessDefinitionId()).as("its process definition")
        .isEqualTo(pi.getProcessDefinitionId());
    assertThat(job.getProcessDefinitionKey()).as("its process definition's key")
        .isEqualTo("agenticTurn");
  }

  @Test
  public void aFurtherTurnComesAtTheEndOfTheChain() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Started."));
    ProcessInstance pi = start();
    runWaitingTurn();

    // 'worker' flows on to 'second', so finishing it is not the end of the work the agent
    // started -- waking here would show it a half-finished chain.
    complete("Worker");
    assertThat(engine.getManagementService().createJobQuery().list()).isEmpty();
    assertThat(engine.getTaskService().createTaskQuery().taskName("Second").singleResult())
        .isNotNull();

    complete("Second");
    assertThat(engine.getManagementService().createJobQuery().list()).hasSize(1);
    assertThat(alive(pi)).isTrue();
  }

  protected void complete(String taskName) {
    engine.getTaskService().complete(
        engine.getTaskService().createTaskQuery().taskName(taskName).singleResult().getId());
  }

  @Test
  public void aTurnThatStartsNothingEndsTheScope() {
    script.add(answer("There is nothing to do."));
    ProcessInstance pi = start();

    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(engine.getManagementService().createJobQuery().list()).isEmpty();
  }

  @Test
  public void theAnswerIsWrittenToTheConfiguredVariable() {
    script.add(answer("All done."));
    ProcessInstance pi = start();

    runWaitingTurn();

    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("summary").singleResult().getValue())
        .isEqualTo("All done.");
  }

  @Test
  public void theAgentIsOfferedOnlyWhatTheEngineWillStart() {
    script.add(answer("Seen."));
    start();

    runWaitingTurn();

    // 'second' sits behind an inner sequence flow, so the engine refuses to start it
    // directly and the tool list must not offer it. The tools travel in the request
    // body, which is where the stub sees them; whitespace-normalised, because the
    // client pretty-prints.
    String body = lastToolResult().replaceAll("\\s", "");
    assertThat(body)
        .contains("\"name\":\"worker\"")
        .contains("\"name\":\"completeScope\"")
        .doesNotContain("\"name\":\"second\"")
        .doesNotContain("startActivity")
        .doesNotContain("listAvailableActivities");
  }

  // --- the agent's connector on the scope

  /**
   * The connector's input parameters are evaluated on every turn, as a service task's are when it
   * runs: process data changed between two turns reaches the second one.
   */
  @Test
  public void theConnectorsMessageIsEvaluatedOnEveryTurn() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Started."));
    script.add(answer("Done."));
    ProcessInstance pi = start(connectorModel(
        "<camunda:inputParameter name='message'>Bearbeite Bestellung ${bestellNr}.</camunda:inputParameter>",
        ""), Collections.<String, Object>singletonMap("bestellNr", "4711"));

    runWaitingTurn();
    assertThat(lastToolResult()).contains("Bearbeite Bestellung 4711.");
    assertThat(engine.getRuntimeService().getVariableLocal(
        engine.getRuntimeService().createExecutionQuery().activityId("adHoc").singleResult().getId(),
        "message"))
        .as("nothing of the connector's input is stored on the scope").isNull();

    engine.getRuntimeService().setVariable(pi.getId(), "bestellNr", "4712");
    complete("Worker");
    runWaitingTurn();

    assertThat(lastToolResult())
        .as("the second turn evaluated the message again")
        .contains("Bearbeite Bestellung 4712.");
  }

  @Test
  public void theConnectorsInstructionIsTheSystemPrompt() {
    script.add(answer("Nothing to do."));
    start(connectorModel(
        "<camunda:inputParameter name='message'>Pruefe die Rechnung.</camunda:inputParameter>"
        + "<camunda:inputParameter name='instruction'>Du bist ein genauer Pruefer.</camunda:inputParameter>",
        ""), Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(lastToolResult().replaceAll("\\s", ""))
        .contains("\"role\":\"system\"")
        .contains("Dubisteingenauer");
  }

  @Test
  public void theConnectorsOutputParametersTakeTheAnswer() {
    script.add(answer("Freigegeben."));
    ProcessInstance pi = start(connectorModel(
        "<camunda:inputParameter name='message'>Entscheide.</camunda:inputParameter>",
        "<camunda:outputParameter name='entscheidung'>${output}</camunda:outputParameter>"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("entscheidung").singleResult().getValue())
        .isEqualTo("Freigegeben.");
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("agentOutput").count())
        .as("the output parameters decide where the answer goes").isZero();
  }

  @Test
  public void theApiKeyMayBeAnExpression() {
    script.add(answer("Nothing to do."));
    start(connectorModel(
        "<camunda:inputParameter name='message'>Pruefe.</camunda:inputParameter>",
        "", "${schluessel}"), Collections.<String, Object>singletonMap("schluessel", "stub-key-4711"));

    runWaitingTurn();

    assertThat(lastAuthorization).isEqualTo("Bearer stub-key-4711");
  }

  /**
   * Only the two limits are read from the scope's properties. A property of the earlier form next
   * to the connector changes nothing: not the model asked, and not whether the scope is an agent.
   */
  @Test
  public void aPropertyOtherThanTheLimitsIsNotRead() {
    script.add(answer("Nothing to do."));
    start(connectorModel("<camunda:properties>"
        + "<camunda:property name='cibseven.agentic.model' value='andere' />"
        + "<camunda:property name='cibseven.agentic.enabled' value='false' />"
        + "</camunda:properties>",
        "<camunda:inputParameter name='message'>Pruefe.</camunda:inputParameter>", "", "stub-key"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(lastToolResult().replaceAll("\\s", ""))
        .as("the connector's model is asked").contains("\"model\":\"stub\"")
        .doesNotContain("andere");
  }

  /**
   * The output parameters are applied after every turn, as a service task applies them after its
   * one run: the last turn's answer is what the process finds.
   */
  @Test
  public void theLastTurnsAnswerWins() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Erledigt."));
    ProcessInstance pi = start(connectorModel(
        "<camunda:inputParameter name='message'>Entscheide.</camunda:inputParameter>",
        "<camunda:outputParameter name='antwort'>${output}</camunda:outputParameter>"
        + "<camunda:outputParameter name='kiErzeugt'>${outputAiMeta.aiGenerated}"
        + "</camunda:outputParameter>"), Collections.<String, Object>emptyMap());

    runWaitingTurn();
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "antwort"))
        .as("after the first turn").isEqualTo("Gestartet.");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "kiErzeugt"))
        .as("the answer's AI marker, through EL").isEqualTo(Boolean.TRUE);

    complete("Worker");
    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("antwort").singleResult().getValue())
        .as("after the last turn").isEqualTo("Erledigt.");
  }

  /** The answer the loop writes itself when the turn cap is reached goes the same way. */
  @Test
  public void theTurnCapsAnswerTakesTheOutputParameters() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    ProcessInstance pi = start(connectorModel("<camunda:properties>"
        + "<camunda:property name='cibseven.agentic.maxTurns' value='1' />"
        + "</camunda:properties>",
        "<camunda:inputParameter name='message'>Entscheide.</camunda:inputParameter>",
        "<camunda:outputParameter name='antwort'>${output}</camunda:outputParameter>",
        "stub-key"), Collections.<String, Object>emptyMap());

    runWaitingTurn();
    complete("Worker");
    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(String.valueOf(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("antwort").singleResult().getValue()))
        .contains("turn limit of 1");
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("agentOutput").count())
        .as("the output parameters decide, for the loop's own answer too").isZero();
  }

  /** The loop's own answer says that no model wrote it, to a marker the output parameters set. */
  @Test
  public void theTurnCapsAnswerIsNotMarkedAsAiGenerated() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    ProcessInstance pi = start(connectorModel("<camunda:properties>"
        + "<camunda:property name='cibseven.agentic.maxTurns' value='1' />"
        + "</camunda:properties>",
        "<camunda:inputParameter name='message'>Entscheide.</camunda:inputParameter>",
        "<camunda:outputParameter name='kiErzeugt'>${outputAiMeta.aiGenerated}</camunda:outputParameter>",
        "stub-key"), Collections.<String, Object>emptyMap());

    runWaitingTurn();
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "kiErzeugt"))
        .as("the model's answer").isEqualTo(Boolean.TRUE);
    complete("Worker");
    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("kiErzeugt").singleResult().getValue())
        .as("the loop's answer at the turn cap").isEqualTo(Boolean.FALSE);
  }

  /**
   * The loop keeps one conversation per scope across its turns, whatever the connector says: the
   * second turn's request carries the first turn's answer, and the conversation sits on the agent
   * state, under the scope's memory id, rather than where the tools could rewrite it.
   */
  @Test
  public void theLoopKeepsOneConversationPerScopeAcrossTurns() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = start(connectorModel(
        "<camunda:inputParameter name='message'>Erledige die Arbeit.</camunda:inputParameter>",
        ""), Collections.<String, Object>emptyMap());
    String scope = engine.getRuntimeService().createExecutionQuery().activityId("adHoc")
        .singleResult().getId();

    runWaitingTurn();
    String memory = AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX + "adhoc-" + scope;
    VariableInstance conversation = engine.getRuntimeService()
        .createVariableInstanceQuery().variableName(memory).singleResult();
    assertThat(conversation).as("the conversation under the scope's memory id").isNotNull();
    assertThat(conversation.getExecutionId())
        .as("on the agent state, neither on the scope nor on the process instance")
        .isNotIn(scope, pi.getId());

    complete("Worker");
    runWaitingTurn();

    assertThat(lastToolResult()).as("the second turn's request carries the first turn's answer")
        .contains("Gestartet.");
  }

  /**
   * The connector refuses a request without a name, and an expression for the name can evaluate
   * to nothing. The scope's id stands in then, as it does when no name is configured at all.
   */
  @Test
  public void anAgentNameThatEvaluatesToNothingFallsBackToTheScopesId() {
    script.add(answer("Nothing to do."));
    ProcessInstance pi = start(connectorModel(
        "<camunda:inputParameter name='message'>Pruefe die Rechnung.</camunda:inputParameter>"
        + "<camunda:inputParameter name='agentName'>${label}</camunda:inputParameter>",
        ""), Collections.<String, Object>singletonMap("label", ""));

    runWaitingTurn();

    assertThat(lastToolResult()).contains("Pruefe die Rechnung.");
    assertThat(alive(pi)).as("the turn ran and, starting nothing, ended the scope").isFalse();
  }

  // --- how a turn ended, for the process (CIB7-2151)

  protected static final String MESSAGE =
      "<camunda:inputParameter name='message'>Entscheide.</camunda:inputParameter>";

  /** Two tools that wait for a person, so a turn can end while one of them still runs. */
  protected static final String TWO_WAITING =
      "      <userTask id='a' name='A' />      <userTask id='b' name='B' />";

  /** A boundary event on the scope that catches every error, its code kept, and a path on. */
  protected static final String LIMIT_BOUNDARY =
      "    <boundaryEvent id='limitReached' attachedToRef='adHoc'>"
      + "<errorEventDefinition camunda:errorCodeVariable='limitCode' /></boundaryEvent>"
      + "    <sequenceFlow id='f3' sourceRef='limitReached' targetRef='afterLimit' />"
      + "    <userTask id='afterLimit' name='After limit' />"
      + "    <sequenceFlow id='f4' sourceRef='afterLimit' targetRef='end' />";

  protected static String limits(String... properties) {
    StringBuilder xml = new StringBuilder("<camunda:properties>");
    for (int i = 0; i + 1 < properties.length; i += 2) {
      xml.append("<camunda:property name='cibseven.agentic.").append(properties[i])
          .append("' value='").append(properties[i + 1]).append("' />");
    }
    return xml.append("</camunda:properties>").toString();
  }

  protected Object finalValue(ProcessInstance pi, String variable) {
    return engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName(variable).singleResult().getValue();
  }

  @Test
  public void anAnswerThatLeavesNothingRunningEndsTheScopeWithOutcomeEnded() {
    script.add(answer("Nichts zu tun."));
    ProcessInstance pi = start(connectorModel(MESSAGE, ""), Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(finalValue(pi, "agentOutput")).isEqualTo("Nichts zu tun.");
    assertThat(finalValue(pi, "agentOutcome"))
        .as("without output parameters the outcome goes beside the answer").isEqualTo("ended");
  }

  @Test
  public void completeScopeIsOutcomeCompleted() {
    script.add(toolCall("completeScope", "{}"));
    script.add(answer("Abgeschlossen."));
    ProcessInstance pi = startSteps();

    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(finalValue(pi, "agentOutcome")).isEqualTo("completed");
  }

  /** An answer while work runs is "waiting"; the turn that work's end brings writes its own. */
  @Test
  public void anAnswerWhileWorkRunsIsOutcomeWaitingUntilTheNextTurn() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Erledigt."));
    ProcessInstance pi = start(connectorModel(MESSAGE, ""), Collections.<String, Object>emptyMap());

    runWaitingTurn();
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("waiting");

    complete("Worker");
    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(finalValue(pi, "agentOutcome")).isEqualTo("ended");
  }

  @Test
  public void theTurnCapIsOutcomeTurnLimit() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    ProcessInstance pi = start(connectorModel(limits("maxTurns", "1"), MESSAGE, "", "stub-key"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();
    complete("Worker");
    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(finalValue(pi, "agentOutcome")).isEqualTo("turnLimit");
    assertThat(String.valueOf(finalValue(pi, "agentOutput"))).contains("turn limit of 1");
  }

  @Test
  public void theModelCallCapIsOutcomeCallLimit() {
    script.add(toolCall("rechnen", "{}"));
    ProcessInstance pi = start(connectorModel(limits("maxModelCalls", "1"), MESSAGE, "", "stub-key",
        SYNC_AND_WAITING), Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(requests.get()).as("the second step stops before the model").isEqualTo(1);
    assertThat(alive(pi)).isFalse();
    assertThat(finalValue(pi, "agentOutcome")).isEqualTo("callLimit");
  }

  @Test
  public void theTotalTurnCapIsOutcomeTotalTurnLimit() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    ProcessInstance pi = start(connectorModel(
        limits("conversation", "perActivity", "maxTurnsTotal", "1"), MESSAGE, "", "stub-key"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();
    complete("Worker");
    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(finalValue(pi, "agentOutcome")).isEqualTo("totalTurnLimit");
  }

  @Test
  public void theOutcomeTakesTheOutputParameters() {
    script.add(answer("Fertig."));
    ProcessInstance pi = start(connectorModel(MESSAGE,
        "<camunda:outputParameter name='ausgang'>${outcome}</camunda:outputParameter>"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(finalValue(pi, "ausgang")).isEqualTo("ended");
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("agentOutcome").count())
        .as("the output parameters decide, for the outcome too").isZero();
  }

  /** With onLimit = error the limit ends the scope through its boundary event, code and all. */
  @Test
  public void aLimitWithOnLimitErrorTakesTheBoundaryEvent() {
    script.add(toolCall("rechnen", "{}"));
    ProcessInstance pi = start(connectorModel(limits("maxModelCalls", "1", "onLimit", "error"),
        MESSAGE, "", "stub-key", SYNC_AND_WAITING, LIMIT_BOUNDARY),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(alive(pi)).isTrue();
    assertThat(engine.getTaskService().createTaskQuery().singleResult().getName())
        .isEqualTo("After limit");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "limitCode"))
        .isEqualTo("callLimit");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .as("the answer and the outcome are written before the error").isEqualTo("callLimit");
    assertThat(engine.getManagementService().createJobQuery().list()).isEmpty();
  }

  /**
   * Over the turn cap with work still running, the error waits for that work, as the scope's end
   * would (CIB7-2144): no task a person may be halfway through is cancelled by a limit.
   */
  @Test
  public void aTurnCapWithOnLimitErrorWaitsForRunningWork() {
    script.add(toolCall("a", "{}"));
    script.add(toolCall("b", "{}"));
    script.add(answer("Beide laufen."));
    ProcessInstance pi = start(connectorModel(limits("maxTurns", "1", "onLimit", "error"),
        MESSAGE, "", "stub-key", TWO_WAITING, LIMIT_BOUNDARY),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();
    complete("A");
    runWaitingTurn();

    assertThat(engine.getTaskService().createTaskQuery().singleResult().getName())
        .as("over the cap, B still runs and no error was thrown").isEqualTo("B");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("turnLimit");

    complete("B");
    runWaitingTurn();

    assertThat(engine.getTaskService().createTaskQuery().singleResult().getName())
        .isEqualTo("After limit");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "limitCode"))
        .isEqualTo("turnLimit");
  }

  /** Without onLimit = error a limit ends the scope as before, on its normal path. */
  @Test
  public void aLimitWithoutOnLimitErrorLeavesTheBoundaryEventAlone() {
    script.add(toolCall("rechnen", "{}"));
    ProcessInstance pi = start(connectorModel(limits("maxModelCalls", "1"),
        MESSAGE, "", "stub-key", SYNC_AND_WAITING, LIMIT_BOUNDARY),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(finalValue(pi, "agentOutcome")).isEqualTo("callLimit");
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("limitCode").count()).isZero();
  }

  @Test
  public void theTotalTurnCapWithOnLimitErrorTakesTheBoundaryEvent() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    ProcessInstance pi = start(connectorModel(limits("conversation", "perActivity",
        "maxTurnsTotal", "1", "onLimit", "error"), MESSAGE, "", "stub-key",
        "      <userTask id='worker' name='Worker' />", LIMIT_BOUNDARY),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();
    complete("Worker");
    runWaitingTurn();

    assertThat(engine.getTaskService().createTaskQuery().singleResult().getName())
        .isEqualTo("After limit");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "limitCode"))
        .isEqualTo("totalTurnLimit");
  }

  /**
   * The model-call cap while work still runs ends the turn, not the scope, so no error yet: the
   * end of that work brings a turn that asks the model again, and a turn that ends without a
   * limit ends the scope on its normal path.
   */
  @Test
  public void theModelCallCapWhileWorkRunsThrowsNothingAndTheNextTurnAsksAgain() {
    script.add(toolCall("a", "{}"));
    script.add(toolCall("b", "{}"));
    script.add(answer("Weiter."));
    script.add(answer("Fertig."));
    ProcessInstance pi = start(connectorModel(limits("maxModelCalls", "2", "onLimit", "error"),
        MESSAGE, "", "stub-key", TWO_WAITING, LIMIT_BOUNDARY),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();
    assertThat(requests.get()).as("the third step stops before the model").isEqualTo(2);
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("callLimit");
    assertThat(engine.getTaskService().createTaskQuery().count())
        .as("A and B still run, and no error was thrown").isEqualTo(2);

    complete("A");
    runWaitingTurn();
    assertThat(requests.get()).as("the next turn asks the model again").isEqualTo(3);
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("waiting");

    complete("B");
    runWaitingTurn();
    assertThat(alive(pi)).isFalse();
    assertThat(finalValue(pi, "agentOutcome")).isEqualTo("ended");
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("limitCode").count()).isZero();
  }

  /**
   * completeScope while something someone else started still runs: the outcome is "completed"
   * at once, and the turn that work's end brings ends the scope without asking the model or
   * writing another outcome.
   */
  @Test
  public void completedWhileOtherWorkRunsStaysCompletedUntilTheScopeEnds() {
    script.add(toolCall("completeScope", "{}"));
    script.add(answer("Abgeschlossen."));
    ProcessInstance pi = start(connectorModel(MESSAGE, ""), Collections.<String, Object>emptyMap());
    String scope = engine.getRuntimeService().createExecutionQuery().activityId("adHoc")
        .singleResult().getId();
    engine.getRuntimeService().createAdHocSubProcessActivation(scope)
        .startActivity("worker").execute();

    runWaitingTurn();
    assertThat(alive(pi)).as("the worker someone else started keeps the scope").isTrue();
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("completed");

    complete("Worker");
    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(requests.get()).as("no model call after the request to end").isEqualTo(2);
    assertThat(finalValue(pi, "agentOutcome")).isEqualTo("completed");
  }

  /** A boundary event per limit: each limit takes its own path. */
  @Test
  public void aBoundaryEventPerLimitTakesTheMatchingPath() {
    script.add(toolCall("rechnen", "{}"));
    String perLimit =
        "    <boundaryEvent id='onTurnLimit' attachedToRef='adHoc'>"
        + "<errorEventDefinition errorRef='turnLimit' /></boundaryEvent>"
        + "    <sequenceFlow id='t1' sourceRef='onTurnLimit' targetRef='turnLimitTask' />"
        + "    <userTask id='turnLimitTask' name='Turn limit' />"
        + "    <boundaryEvent id='onCallLimit' attachedToRef='adHoc'>"
        + "<errorEventDefinition errorRef='callLimit' /></boundaryEvent>"
        + "    <sequenceFlow id='c1' sourceRef='onCallLimit' targetRef='callLimitTask' />"
        + "    <userTask id='callLimitTask' name='Call limit' />";
    start(connectorModel(limits("maxModelCalls", "1", "onLimit", "error"), MESSAGE, "",
        "stub-key", SYNC_AND_WAITING, perLimit), Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(engine.getTaskService().createTaskQuery().singleResult().getName())
        .isEqualTo("Call limit");
  }

  /** What the ticket asks for: a gateway after the scope branches on the outcome. */
  @Test
  public void aGatewayAfterTheScopeBranchesOnTheOutcome() {
    script.add(answer("Erledigt."));
    start(withRoute(connectorModel(MESSAGE, "")), Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(engine.getTaskService().createTaskQuery().singleResult().getName())
        .isEqualTo("Done");
  }

  @Test
  public void aGatewayAfterTheScopeTakesTheOtherPathAtALimit() {
    script.add(toolCall("rechnen", "{}"));
    start(withRoute(connectorModel(limits("maxModelCalls", "1"), MESSAGE, "", "stub-key",
        SYNC_AND_WAITING)), Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(engine.getTaskService().createTaskQuery().singleResult().getName())
        .isEqualTo("Review");
  }

  /** Out of the scope through a gateway on agentOutcome: ended to Done, anything else to Review. */
  protected static String withRoute(String model) {
    return model.replace("    <sequenceFlow id='f2' sourceRef='adHoc' targetRef='end' />",
        "    <sequenceFlow id='f2' sourceRef='adHoc' targetRef='route' />"
        + "    <exclusiveGateway id='route' default='toReview' />"
        + "    <sequenceFlow id='toDone' sourceRef='route' targetRef='done'>"
        + "<conditionExpression>${agentOutcome == 'ended'}</conditionExpression></sequenceFlow>"
        + "    <sequenceFlow id='toReview' sourceRef='route' targetRef='review' />"
        + "    <userTask id='done' name='Done' />"
        + "    <userTask id='review' name='Review' />"
        + "    <sequenceFlow id='d1' sourceRef='done' targetRef='end' />"
        + "    <sequenceFlow id='r1' sourceRef='review' targetRef='end' />");
  }

  // --- a long final answer (CIB7-2165)

  /** Over the 4000 characters a String variable holds, as the connector's own limit says. */
  protected static final String LONG_ANSWER = repeat("Eine sehr lange Antwort. ", 500);

  protected static String repeat(String text, int times) {
    StringBuilder all = new StringBuilder();
    for (int i = 0; i < times; i++) {
      all.append(text);
    }
    return all.toString().trim();
  }

  @Test
  public void aLongAnswerIsKeptWholeInAgentOutput() {
    script.add(answer(LONG_ANSWER));
    ProcessInstance pi = start(connectorModel(MESSAGE, ""), Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(alive(pi)).as("the turn ended, without an incident").isFalse();
    assertThat(finalValue(pi, "agentOutput")).isEqualTo(LONG_ANSWER);
  }

  /** The template maps the answer through an output parameter, so this is the usual way. */
  @Test
  public void aLongAnswerIsKeptWholeThroughAnOutputParameter() {
    script.add(answer(LONG_ANSWER));
    ProcessInstance pi = start(connectorModel(MESSAGE,
        "<camunda:outputParameter name='antwort'>${output}</camunda:outputParameter>"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(alive(pi)).as("the turn ended, without an incident").isFalse();
    assertThat(finalValue(pi, "antwort")).isEqualTo(LONG_ANSWER);
  }

  /** A variable's history row, its object deserialized or not. */
  protected HistoricVariableInstance historic(ProcessInstance pi, String variable,
      boolean deserialized) {
    org.cibseven.bpm.engine.history.HistoricVariableInstanceQuery query = engine.getHistoryService()
        .createHistoricVariableInstanceQuery().processInstanceId(pi.getId()).variableName(variable);
    return (deserialized ? query : query.disableCustomObjectDeserialization()).singleResult();
  }

  /** Java-serialized, like the chat log, so no engine needs Spin to keep it. */
  @Test
  public void aLongAnswerIsAJavaSerializedObject() {
    script.add(answer(LONG_ANSWER));
    ProcessInstance pi = start(connectorModel(MESSAGE, ""), Collections.<String, Object>emptyMap());

    runWaitingTurn();

    HistoricVariableInstance stored = historic(pi, "agentOutput", false);
    assertThat(stored.getTypeName()).isEqualTo("object");
    assertThat(((ObjectValue) stored.getTypedValue()).getSerializationDataFormat())
        .isEqualTo(Variables.SerializationDataFormats.JAVA.getName());
  }

  /** The column holds 4000 characters here: 4000 stay a String, 4001 do not. */
  @Test
  public void anAnswerOfTheColumnsLengthStaysAString() {
    String fits = repeat("a", 4000);
    script.add(answer(fits));
    ProcessInstance pi = start(connectorModel(MESSAGE, ""), Collections.<String, Object>emptyMap());

    runWaitingTurn();

    HistoricVariableInstance stored = historic(pi, "agentOutput", true);
    assertThat(stored.getTypeName()).isEqualTo("string");
    assertThat(stored.getValue()).isEqualTo(fits);
  }

  @Test
  public void anAnswerOneCharacterOverTheColumnIsAnObject() {
    String over = repeat("a", 4001);
    script.add(answer(over));
    ProcessInstance pi = start(connectorModel(MESSAGE, ""), Collections.<String, Object>emptyMap());

    runWaitingTurn();

    HistoricVariableInstance stored = historic(pi, "agentOutput", true);
    assertThat(stored.getTypeName()).isEqualTo("object");
    assertThat(stored.getValue()).isEqualTo(over);
  }

  @Test
  public void aShortAnswerStaysAString() {
    script.add(answer("Kurz."));
    ProcessInstance pi = start(connectorModel(MESSAGE,
        "<camunda:outputParameter name='antwort'>${output}</camunda:outputParameter>"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("antwort").singleResult().getTypeName())
        .isEqualTo("string");
  }

  // --- one model call per step (CIB7-2148)

  /** A tool that runs without waiting, and one that waits for a person. */
  protected static final String SYNC_AND_WAITING =
      "      <serviceTask id='rechnen' name='Rechnen' camunda:expression='${1200}'"
      + " camunda:resultVariable='preis' />"
      + "      <userTask id='worker' name='Worker' />";

  /**
   * As {@link #SYNC_AND_WAITING}, with a tool whose expression reads a variable that does not
   * exist. Calling it fails the step with the engine's own exception (CIB7-2141), whatever a
   * model is told about tools it does not have.
   */
  protected static final String SYNC_WAITING_AND_BROKEN = SYNC_AND_WAITING
      + "      <serviceTask id='kaputt' name='Kaputt' camunda:expression='${nichtDa.methode()}' />";

  /**
   * The CIB7-2135 reproduction, as the ticket and the suite's M05 write it: both parameters
   * declared without a marker, so both are required. Calling it without {@code limit} must be
   * refused before the activity starts, not fail inside it.
   */
  protected static final String SYNC_WITH_REQUIRED_PARAMETER = suche("string");

  /**
   * As {@link #SYNC_WITH_REQUIRED_PARAMETER}, but {@code query} is marked optional: a distinct
   * fixture for a parameter the model may leave out.
   */
  protected static final String SYNC_WITH_OPTIONAL_AND_REQUIRED_PARAMETER = suche("string?");

  /** A tool 'suche' with the parameters query, of the given type, and limit, without a marker. */
  protected static String suche(String queryType) {
    return "      <serviceTask id='suche' name='Suche' camunda:expression='${query}-${limit}'"
        + " camunda:resultVariable='treffer'>"
        + "        <extensionElements><camunda:inputOutput>"
        + "          <camunda:inputParameter name='query'>"
        + "${toolParameter(toolCall.query, 'Suchbegriff', '" + queryType + "')}"
        + "</camunda:inputParameter>"
        + "          <camunda:inputParameter name='limit'>"
        + "${toolParameter(toolCall.limit, 'Maximale Trefferzahl', 'integer')}"
        + "</camunda:inputParameter>"
        + "        </camunda:inputOutput></extensionElements>"
        + "      </serviceTask>";
  }

  protected ProcessInstance startSteps() {
    return start(connectorModel("",
        "<camunda:inputParameter name='message'>Rechne.</camunda:inputParameter>", "",
        "stub-key", SYNC_AND_WAITING), Collections.<String, Object>emptyMap());
  }

  /** As {@link #startSteps()}, with a tool that fails when it is called. */
  protected ProcessInstance startStepsWithABrokenTool() {
    return start(connectorModel("",
        "<camunda:inputParameter name='message'>Rechne.</camunda:inputParameter>", "",
        "stub-key", SYNC_WAITING_AND_BROKEN), Collections.<String, Object>emptyMap());
  }

  /** As {@link #startSteps()}, with {@link #SYNC_WITH_REQUIRED_PARAMETER}'s tool. */
  protected ProcessInstance startStepsWithARequiredParameterTool() {
    return start(connectorModel("",
        "<camunda:inputParameter name='message'>Suche.</camunda:inputParameter>", "",
        "stub-key", SYNC_WITH_REQUIRED_PARAMETER), Collections.<String, Object>emptyMap());
  }

  /** As {@link #startSteps()}, with {@link #SYNC_WITH_OPTIONAL_AND_REQUIRED_PARAMETER}'s tool. */
  protected ProcessInstance startStepsWithAnOptionalParameterTool() {
    return start(connectorModel("",
        "<camunda:inputParameter name='message'>Suche.</camunda:inputParameter>", "",
        "stub-key", SYNC_WITH_OPTIONAL_AND_REQUIRED_PARAMETER),
        Collections.<String, Object>emptyMap());
  }

  protected void runOneJob() {
    Job job = engine.getManagementService().createJobQuery().singleResult();
    engine.getManagementService().executeJob(job.getId());
  }

  /**
   * The agent's own counters and flags, and the pending list, are one map on the marker variable,
   * not a variable each (CIB7-2200): a step writes one variable, and Cockpit shows one readable
   * map, its counts as numbers and the pending list as pairs.
   */
  @Test
  public void theAgentsCountersAndFlagsAreOneMap() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    startSteps();
    runOneJob();

    Object state = engine.getRuntimeService().createVariableInstanceQuery()
        .variableName(AdHocAgentState.STATE_MARKER).singleResult().getValue();
    assertThat(state).isInstanceOf(TreeMap.class);
    Map<?, ?> map = (Map<?, ?>) state;
    assertThat(map.get(AdHocAgentState.LAYOUT_KEY)).isEqualTo(AdHocAgentState.LAYOUT);
    assertThat(map.get("turns")).isEqualTo(1);
    assertThat(map.get("modelCalls")).isEqualTo(1);
    assertThat(map.get("turnInProgress")).isEqualTo(Boolean.TRUE);
    assertThat(map.get("calledThisTurn")).isEqualTo(Collections.singletonList("worker"));
    assertThat(map.get("callsThisAnswer")).isEqualTo(1);
    assertThat((List<?>) map.get("pending")).hasSize(1);
    assertThat(((List<?>) ((List<?>) map.get("pending")).get(0)).get(1)).isEqualTo("worker");
    for (String gone : new String[] {"adHocAgentTurns", "adHocAgentTurnMarker",
        "adHocAgentTurnInProgress", "adHocAgentModelCalls", "adHocAgentModelCallMarker",
        "adHocAgentCalledThisTurn", "adHocAgentCompletionRequested", "adHocAgentPending",
        "adHocAgentCallsThisTurn", "adHocAgentCallsTurnMarker", "adHocAgentResultsRead",
        "adHocAgentResultsReported"}) {
      assertThat(variableType(gone)).as(gone).isNull();
    }
  }

  /**
   * A step writes the state map once, however often it changes it: the turn, the model call, the
   * tool call and the pending list collect, and the map is written when the step's command closes.
   * At history level {@code full} every write is a history row.
   */
  @Test
  public void aStepWritesTheStateMapOnce() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    ProcessInstance pi = startSteps();
    runOneJob();

    long writes = engine.getHistoryService().createHistoricDetailQuery()
        .processInstanceId(pi.getId()).variableUpdates().list().stream()
        .filter(detail -> AdHocAgentState.STATE_MARKER
            .equals(((HistoricVariableUpdate) detail).getVariableName()))
        .count();
    assertThat(writes).as("one when the scope was entered, one by the step").isEqualTo(2);
  }

  /**
   * A step writes the conversation once and the chat log once (CIB7-2156). Before, LangChain4j's
   * chat memory wrote the whole conversation for the task, the model's answer and every tool
   * result, and the chat log was written for the request and again for the response. At history
   * level {@code full} each write is a history row holding the whole value.
   */
  @Test
  public void aStepWritesTheConversationAndTheChatLogOnce() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    ProcessInstance pi = startSteps();

    runOneJob();
    assertThat(writes(pi, AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX))
        .as("the step that called a tool wrote the conversation once").isEqualTo(1);
    assertThat(writes(pi, AgentConnectorConstants.AGENT_CONNECTOR_LOG_PREFIX))
        .as("the step that called a tool wrote the chat log once").isEqualTo(1);

    runOneJob();
    assertThat(requests.get()).as("the second step answered").isEqualTo(2);
    assertThat(writes(pi, AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX))
        .as("one per step").isEqualTo(2);
    assertThat(writes(pi, AgentConnectorConstants.AGENT_CONNECTOR_LOG_PREFIX))
        .as("one per step").isEqualTo(2);

    assertThat(historicValue(pi, AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX))
        .as("the last write carries the whole step: the tool's result and the answer")
        .contains("worker").contains("Gestartet.");
    // The chat log is one chunk per model call, each written once, named after its first event.
    List<HistoricVariableInstance> chunks =
        historicVariables(pi, AgentConnectorConstants.AGENT_CONNECTOR_LOG_PREFIX);
    assertThat(chunks).extracting(HistoricVariableInstance::getName).containsExactlyInAnyOrder(
        AgentConnectorConstants.AGENT_CONNECTOR_LOG_PREFIX + "adHoc~0000000000",
        AgentConnectorConstants.AGENT_CONNECTOR_LOG_PREFIX + "adHoc~0000000002");
    for (HistoricVariableInstance chunk : chunks) {
      String events = (String) chunk.getValue();
      assertThat(events.split("\"type\":\"request\"", -1)).as(chunk.getName()).hasSize(2);
      assertThat(events.split("\"type\":\"response\"", -1)).as(chunk.getName()).hasSize(2);
    }
  }

  /**
   * The one historic variable whose name starts with {@code prefix}, its value. Matched here
   * rather than with {@code variableNameLike}, where the {@code _} of the chat-log prefix is a
   * wildcard.
   */
  private String historicValue(ProcessInstance pi, String prefix) {
    List<HistoricVariableInstance> matching = historicVariables(pi, prefix);
    assertThat(matching).as(prefix).hasSize(1);
    return (String) matching.get(0).getValue();
  }

  private List<HistoricVariableInstance> historicVariables(ProcessInstance pi, String prefix) {
    return engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).list().stream()
        .filter(variable -> variable.getName().startsWith(prefix))
        .collect(Collectors.toList());
  }

  /** History updates of the variables whose name starts with {@code prefix}. */
  private long writes(ProcessInstance pi, String prefix) {
    return engine.getHistoryService().createHistoricDetailQuery()
        .processInstanceId(pi.getId()).variableUpdates().list().stream()
        .filter(detail -> ((HistoricVariableUpdate) detail).getVariableName().startsWith(prefix))
        .count();
  }

  private String variableType(String name) {
    VariableInstance variable =
        engine.getRuntimeService().createVariableInstanceQuery().variableName(name).singleResult();
    return (variable == null) ? null : variable.getTypeName();
  }

  /**
   * A model call is a step of its own: the tools it asks for run, the step commits, and the model
   * answers in the next job. A tool that ended within the step schedules nothing besides it.
   */
  @Test
  public void eachModelCallIsAJobOfItsOwn() {
    script.add(toolCall("rechnen", "{}"));
    script.add(answer("Fertig."));
    ProcessInstance pi = startSteps();

    runOneJob();
    assertThat(requests.get()).as("the first step asked the model once").isEqualTo(1);
    assertThat(engine.getManagementService().createJobQuery().list())
        .as("the next step waits, once, though the tool ended within this one").hasSize(1);

    runOneJob();
    assertThat(requests.get()).isEqualTo(2);
    assertThat(alive(pi)).as("the model answered, nothing runs: the scope ended").isFalse();
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("agentOutput").singleResult().getValue())
        .isEqualTo("Fertig.");
  }

  /**
   * A step that fails replays its own model call and nothing before it: the tool the previous
   * step ran stays run, once.
   */
  @Test
  public void aFailingStepReplaysOnlyItsOwnModelCall() {
    script.add(toolCall("rechnen", "{}"));
    // A tool that fails: the engine's exception ends the step, and the step fails.
    script.add(toolCall("kaputt", "{}"));
    script.add(answer("Fertig."));
    ProcessInstance pi = startStepsWithABrokenTool();
    runOneJob();

    Job second = engine.getManagementService().createJobQuery().singleResult();
    try {
      engine.getManagementService().executeJob(second.getId());
    } catch (RuntimeException expected) {
      // the failed attempt, as the job executor would see it
    }
    runOneJob();

    assertThat(requests.get()).as("one call for the first step, two for the failing one")
        .isEqualTo(3);
    assertThat(engine.getHistoryService().createHistoricActivityInstanceQuery()
        .processInstanceId(pi.getId()).activityId("rechnen").count())
        .as("the tool of the first step ran once").isEqualTo(1);
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A failed step is retried after a pause, not at once (CIB7-2149). Without a cycle on the scope
   * or in the engine the pause is thirty seconds, three attempts in all; the engine counts them
   * and raises the incident after the last. Before, all three came within a fraction of a second.
   */
  @Test
  public void aFailedStepIsRetriedThirtySecondsLaterByDefault() {
    Date now = fixTheClock();
    // A tool that fails: the engine's exception ends the step, and the step fails.
    script.add(toolCall("kaputt", "{}"));
    script.add(toolCall("kaputt", "{}"));
    script.add(toolCall("kaputt", "{}"));
    ProcessInstance pi = startStepsWithABrokenTool();

    Job afterFirst = failTheWaitingStep();
    assertThat(afterFirst.getRetries()).as("R3: two attempts left after the first").isEqualTo(2);
    assertThat(afterFirst.getDuedate()).as("the next attempt waits thirty seconds")
        .isEqualTo(new Date(now.getTime() + 30_000));

    Job afterSecond = failTheWaitingStep();
    assertThat(afterSecond.getRetries()).isEqualTo(1);
    assertThat(afterSecond.getDuedate()).isEqualTo(new Date(now.getTime() + 30_000));

    Job afterThird = failTheWaitingStep();
    assertThat(afterThird.getRetries()).as("the last attempt failed").isZero();
    assertThat(engine.getRuntimeService().createIncidentQuery().processInstanceId(pi.getId()).count())
        .as("and the incident is the engine's").isOne();
  }

  /** The scope's own {@code camunda:failedJobRetryTimeCycle} is the turn's cycle. */
  @Test
  public void theScopesRetryCycleIsTheTurnsCycle() {
    Date now = fixTheClock();
    script.add(toolCall("kaputt", "{}"));
    start(connectorModel("<camunda:failedJobRetryTimeCycle>R5/PT2M</camunda:failedJobRetryTimeCycle>",
        "<camunda:inputParameter name='message'>Rechne.</camunda:inputParameter>", "",
        "stub-key", SYNC_WAITING_AND_BROKEN), Collections.<String, Object>emptyMap());

    Job afterFirst = failTheWaitingStep();
    assertThat(afterFirst.getRetries()).isEqualTo(4);
    assertThat(afterFirst.getDuedate()).isEqualTo(new Date(now.getTime() + 120_000));
  }

  /** Without a cycle on the scope, the engine's {@code failedJobRetryTimeCycle} is the turn's. */
  @Test
  public void theEnginesRetryCycleIsTheDefault() {
    Date now = fixTheClock();
    engineRetryCycle = "R2/PT1M";
    script.add(toolCall("kaputt", "{}"));
    startStepsWithABrokenTool();

    Job afterFirst = failTheWaitingStep();
    assertThat(afterFirst.getRetries()).isEqualTo(1);
    assertThat(afterFirst.getDuedate()).isEqualTo(new Date(now.getTime() + 60_000));
  }

  /** A cycle that cannot be read refuses the deployment, rather than retrying at once later. */
  @Test
  public void aRetryCycleThatCannotBeReadRefusesTheDeployment() {
    assertThatThrownBy(() -> start(connectorModel(
        "<camunda:failedJobRetryTimeCycle>nonsense</camunda:failedJobRetryTimeCycle>",
        "<camunda:inputParameter name='message'>Rechne.</camunda:inputParameter>", "",
        "stub-key", SYNC_AND_WAITING), Collections.<String, Object>emptyMap()))
        .hasMessageContaining("'nonsense' is not a retry cycle for its turns");
  }

  /**
   * Every other job keeps the engine's retry: an asynchronous continuation that fails, outside any
   * agent, is retried at once as before. The plugin decorates the engine's factory and hands such a
   * job back to it.
   */
  @Test
  public void anotherJobKeepsTheEnginesRetry() {
    startSteps();
    engine.getRepositoryService().createDeployment().addString("plain.bpmn20.xml",
        "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + "             xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + "             targetNamespace='http://cibseven.org/agentic-turn'>"
        + "  <process id='plain' isExecutable='true'>"
        + "    <startEvent id='start' />"
        + "    <sequenceFlow id='f1' sourceRef='start' targetRef='broken' />"
        + "    <serviceTask id='broken' camunda:asyncBefore='true' camunda:expression='${nichtDa}' />"
        + "    <sequenceFlow id='f2' sourceRef='broken' targetRef='end' />"
        + "    <endEvent id='end' />"
        + "  </process>"
        + "</definitions>").deploy();
    ProcessInstance plain = engine.getRuntimeService().startProcessInstanceByKey("plain");

    Job job = engine.getManagementService().createJobQuery().processInstanceId(plain.getId()).singleResult();
    try {
      engine.getManagementService().executeJob(job.getId());
    } catch (RuntimeException expected) {
      // the failed attempt
    }
    Job after = engine.getManagementService().createJobQuery().jobId(job.getId()).singleResult();
    assertThat(after.getRetries()).isEqualTo(2);
    assertThat(after.getDuedate()).as("no retry cycle: the engine retries at once").isNull();
  }

  private Date fixTheClock() {
    Date now = new Date((System.currentTimeMillis() / 1000) * 1000);
    ClockUtil.setCurrentTime(now);
    return now;
  }

  /** Runs the waiting turn job, which fails, and returns it as the engine left it. */
  private Job failTheWaitingStep() {
    // The scope's turn job is the only job of these models.
    Job job = engine.getManagementService().createJobQuery().singleResult();
    try {
      engine.getManagementService().executeJob(job.getId());
    } catch (RuntimeException expected) {
      // the failed attempt, as the job executor would see it
    }
    return engine.getManagementService().createJobQuery().jobId(job.getId()).singleResult();
  }

  /**
   * A tool parameter declared in an input mapping (CIB7-2136): the model is offered it with its
   * type and description, its value reaches the activity through that mapping, and a process
   * variable of the same name is not shadowed. The other argument of the call reaches the activity
   * the same way, through a mapping of its own.
   */
  @Test
  public void aToolParameterInAnInputMappingReachesTheActivityWithoutShadowingTheProcess()
      throws IOException {
    script.add(toolCall("freigeben", "{\\\"betrag\\\":1200,\\\"grund\\\":\\\"Rabatt\\\"}"));
    script.add(answer("Gefragt."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Lass freigeben.</camunda:inputParameter>", "",
        "stub-key",
        "      <userTask id='freigeben' name='Freigeben'><extensionElements><camunda:inputOutput>"
        + "<camunda:inputParameter name='vorschlag'>"
        + "${toolParameter(toolCall.betrag, 'Betrag in Euro', 'integer')}</camunda:inputParameter>"
        + "<camunda:inputParameter name='bisher'>${betrag}</camunda:inputParameter>"
        + "<camunda:inputParameter name='warum'>${toolParameter(toolCall.grund, 'Begruendung')}"
        + "</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements></userTask>"),
        Collections.<String, Object>singletonMap("betrag", 5));

    runWaitingTurn();

    assertThat(requestBodies.get(0).replaceAll("\\s", ""))
        .as("the model is offered the parameter with its type and description")
        .contains("\"betrag\":{\"type\":\"integer\",\"description\":\"BetraginEuro\"}");
    Task task = engine.getTaskService().createTaskQuery().taskName("Freigeben").singleResult();
    assertThat(engine.getTaskService().getVariable(task.getId(), "vorschlag"))
        .as("the argument, through the input mapping").isEqualTo(1200L);
    assertThat(engine.getTaskService().getVariable(task.getId(), "bisher"))
        .as("the process variable of the same name, not shadowed").isEqualTo(5);
    assertThat(engine.getTaskService().getVariable(task.getId(), "warum"))
        .as("the other argument, through its own mapping").isEqualTo("Rabatt");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "betrag")).isEqualTo(5);
  }

  /**
   * toolCall, the call's and the scope's empty one, is Java-serialized whatever the engine's
   * default format (CIB7-2136): under JSON a plain read in a later command would get an Integer
   * where the call set a Long, and an engine without Spin could not write the map at all.
   */
  @Test
  public void toolCallIsJavaSerializedWhateverTheDefaultFormat() throws IOException {
    defaultSerializationFormat = Variables.SerializationDataFormats.JSON.getName();
    script.add(toolCall("freigeben", "{\\\"betrag\\\":1200}"));
    script.add(answer("Gefragt."));
    start(connectorModel("",
        "<camunda:inputParameter name='message'>Lass freigeben.</camunda:inputParameter>", "",
        "stub-key",
        "      <userTask id='freigeben' name='Freigeben'><extensionElements><camunda:inputOutput>"
        + "<camunda:inputParameter name='vorschlag'>"
        + "${toolParameter(toolCall.betrag, 'Betrag in Euro', 'integer')}</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements></userTask>"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();

    List<Object> read = new ArrayList<Object>();
    for (VariableInstance toolCall : engine.getRuntimeService().createVariableInstanceQuery()
        .variableName("toolCall").list()) {
      read.addAll(((java.util.Map<?, ?>) toolCall.getValue()).values());
    }
    assertThat(read).as("the argument read back in a later command, as a plain read gets it")
        .containsExactly(1200L);
    List<VariableInstance> toolCalls = engine.getRuntimeService().createVariableInstanceQuery()
        .variableName("toolCall").disableCustomObjectDeserialization().list();
    assertThat(toolCalls).as("the scope's empty map and the call's").hasSize(2);
    for (VariableInstance toolCall : toolCalls) {
      assertThat(((ObjectValue) toolCall.getTypedValue()).getSerializationDataFormat())
          .isEqualTo(Variables.SerializationDataFormats.JAVA.getName());
    }
  }

  /**
   * The agent reads its own variables back on an engine whose default format is JSON and whose
   * Spin also has its map type detector registered (CIB7-2800). Spin names the type of a map
   * after its first value, so the agent's state, a map of mixed values, could not be read once a
   * tool had been started: "Cannot deserialize object in variable 'adHocAgentState'".
   */
  @Test
  public void theAgentReadsItsVariablesBackUnderSpinJsonWithTheMapTypeDetector() {
    spinJsonWithMapTypeDetector = true;
    script.add(toolCall("worker", "{}"));
    script.add(answer("Done."));
    ProcessInstance pi = start();
    runWaitingTurn();

    complete("Worker");
    complete("Second");

    List<String> internal = new ArrayList<String>();
    for (VariableInstance variable : engine.getRuntimeService().createVariableInstanceQuery()
        .processInstanceIdIn(pi.getId()).disableCustomObjectDeserialization().list()) {
      if (variable.getName().startsWith("adHocAgent")
          && variable.getTypedValue() instanceof ObjectValue) {
        internal.add(variable.getName());
        assertThat(((ObjectValue) variable.getTypedValue()).getSerializationDataFormat())
            .as("the format of %s", variable.getName())
            .isEqualTo(Variables.SerializationDataFormats.JAVA.getName());
      }
    }
    assertThat(internal).contains(AdHocAgentState.STATE_MARKER);
    assertThat(internal).as("the tool's result entry")
        .anyMatch(name -> name.startsWith(AdHocResults.ENTRY_PREFIX));

    runWaitingTurn();

    assertThat(engine.getRuntimeService().createIncidentQuery().list()).isEmpty();
    assertThat(alive(pi)).as("the second turn read the state and ended the scope").isFalse();
  }

  /**
   * The path of an interrupting boundary event on a tool runs where the call's toolCall is
   * visible, so it reads the call's arguments, as the check of misspelt reads assumes there
   * (CIB7-2136). A non-interrupting one is refused inside an ad hoc sub process on this stack.
   */
  @Test
  public void anInterruptingBoundaryPathOfAToolReadsTheCallsArguments() throws IOException {
    script.add(toolCall("anfragen", "{\\\"betrag\\\":1200}"));
    script.add(answer("Gefragt."));
    start(connectorModel("",
        "<camunda:inputParameter name='message'>Frag an.</camunda:inputParameter>", "", "stub-key",
        "      <userTask id='anfragen' name='Anfragen'><extensionElements><camunda:inputOutput>"
        + "<camunda:inputParameter name='a'>"
        + "${toolParameter(toolCall.betrag, 'Betrag', 'integer')}</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements></userTask>"
        + "<boundaryEvent id='erinnern' attachedToRef='anfragen'><timerEventDefinition>"
        + "<timeDuration>PT1H</timeDuration></timerEventDefinition></boundaryEvent>"
        + "<sequenceFlow id='e1' sourceRef='erinnern' targetRef='mahnen' />"
        + "<userTask id='mahnen' name='Mahnen'><extensionElements><camunda:inputOutput>"
        + "<camunda:inputParameter name='b'>${toolCall.betrag}</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements></userTask>"),
        Collections.<String, Object>emptyMap());

    // The turn's steps run every job there is, the boundary timer among them.
    runWaitingTurn();

    Task mahnen = engine.getTaskService().createTaskQuery().taskName("Mahnen").singleResult();
    assertThat(engine.getTaskService().getVariable(mahnen.getId(), "b")).isEqualTo(1200L);
  }

  /**
   * A tool's flow across a pair of link events runs where the call's toolCall is visible, so the
   * activity after the catching one reads the call's arguments, as the check of misspelt reads
   * assumes there (CIB7-2136).
   */
  @Test
  public void aToolsFlowAcrossLinkEventsReadsTheCallsArguments() throws IOException {
    script.add(toolCall("anfragen", "{\\\"betrag\\\":1200}"));
    script.add(answer("Gefragt."));
    start(connectorModel("",
        "<camunda:inputParameter name='message'>Frag an.</camunda:inputParameter>", "", "stub-key",
        "      <serviceTask id='anfragen' name='Anfragen' camunda:expression='${1}'>"
        + "<extensionElements><camunda:inputOutput><camunda:inputParameter name='a'>"
        + "${toolParameter(toolCall.betrag, 'Betrag', 'integer')}</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements></serviceTask>"
        + "<sequenceFlow id='e1' sourceRef='anfragen' targetRef='weg' />"
        + "<intermediateThrowEvent id='weg'><linkEventDefinition name='weiter' />"
        + "</intermediateThrowEvent>"
        + "<intermediateCatchEvent id='hier'><linkEventDefinition name='weiter' />"
        + "</intermediateCatchEvent>"
        + "<sequenceFlow id='e2' sourceRef='hier' targetRef='pruefen' />"
        + "<userTask id='pruefen' name='Pruefen'><extensionElements><camunda:inputOutput>"
        + "<camunda:inputParameter name='b'>${toolCall.betrag}</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements></userTask>"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();

    Task pruefen = engine.getTaskService().createTaskQuery().taskName("Pruefen").singleResult();
    assertThat(engine.getTaskService().getVariable(pruefen.getId(), "b")).isEqualTo(1200L);
  }

  /** A tool without parameters gets no toolCall and no variable of its own from the call. */
  @Test
  public void aToolWithoutParametersGetsNoToolCall() throws IOException {
    script.add(toolCall("notieren", "{}"));
    script.add(answer("Notiert."));
    startWith("      <userTask id='notieren' name='Notieren' />");

    runWaitingTurn();

    Task task = engine.getTaskService().createTaskQuery().taskName("Notieren").singleResult();
    assertThat(engine.getTaskService().getVariables(task.getId())).doesNotContainKey("toolCall");
  }

  /**
   * The argument map is read back in a later command, as a person's form or a job does, without
   * being written again: its serialized form does not depend on how it was built.
   */
  @Test
  public void theArgumentsReadInALaterCommandAreNotWrittenAgain() throws IOException {
    script.add(toolCall("freigeben",
        "{\\\"betrag\\\":1200,\\\"grund\\\":\\\"Rabatt\\\"}"));
    script.add(answer("Gefragt."));
    startWith("      <userTask id='freigeben' name='Freigeben'><extensionElements>"
        + "<camunda:inputOutput>"
        + "<camunda:inputParameter name='vorschlag'>"
        + "${toolParameter(toolCall.betrag, 'Betrag in Euro', 'integer')}</camunda:inputParameter>"
        + "<camunda:inputParameter name='warum'>${toolParameter(toolCall.grund, 'Grund')}"
        + "</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements></userTask>");
    runWaitingTurn();
    Map<String, Integer> before = toolCallRevisions();
    assertThat(before).hasSize(2);

    Task task = engine.getTaskService().createTaskQuery().taskName("Freigeben").singleResult();
    assertThat(engine.getTaskService().getVariables(task.getId()))
        .containsEntry("vorschlag", 1200L)
        .containsEntry("warum", "Rabatt");

    assertThat(toolCallRevisions()).as("read, not written again").isEqualTo(before);
  }

  /** The revision of every toolCall variable, read without deserializing it. */
  protected Map<String, Integer> toolCallRevisions() {
    Map<String, Integer> revisions = new TreeMap<String, Integer>();
    for (VariableInstance variable : engine.getRuntimeService().createVariableInstanceQuery()
        .variableName("toolCall").disableCustomObjectDeserialization().list()) {
      revisions.put(variable.getId(),
          ((org.cibseven.bpm.engine.impl.persistence.entity.VariableInstanceEntity) variable)
              .getRevision());
    }
    return revisions;
  }

  /**
   * A tool that is itself an agent declares its parameter in its own input parameters, which run
   * before its first turn and against the outer call: its agent reads the argument there. Its own
   * tools declaring parameters in mappings do not hide it.
   */
  @Test
  public void aNestedAgentReadsTheOuterCallsArgumentFromItsOwnInput() throws IOException {
    script.add(toolCall("helfer", "{\\\"auftrag\\\":\\\"Pruefe die Rechnung R-17\\\"}"));
    ProcessInstance pi = startWith("      <adHocSubProcess id='helfer' name='Helfer'>"
        + "<extensionElements><camunda:inputOutput><camunda:inputParameter name='auftrag'>"
        + "${toolParameter(toolCall.auftrag, 'Der Auftrag')}</camunda:inputParameter>"
        + "</camunda:inputOutput><camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId><camunda:inputOutput>"
        + "<camunda:inputParameter name='message'>Auftrag: ${auftrag}</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub</camunda:inputParameter>"
        + "<camunda:inputParameter name='apiKey'>stub-key-innen</camunda:inputParameter>"
        + "<camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + STUB_PORT
        + "/v1</camunda:inputParameter>"
        + "</camunda:inputOutput></camunda:connector></extensionElements>"
        + "<userTask id='notieren'><extensionElements><camunda:inputOutput>"
        + "<camunda:inputParameter name='notiz'>${toolParameter(toolCall.notiz)}"
        + "</camunda:inputParameter></camunda:inputOutput></extensionElements></userTask>"
        + "</adHocSubProcess>");

    runWaitingTurn();

    assertThat(requestBodies.get(0).replaceAll("\\s", ""))
        .as("the outer model is offered the parameter")
        .contains("\"auftrag\":{\"type\":\"string\",\"description\":\"DerAuftrag\"}");
    assertThat(requestBodies)
        .as("the nested agent is asked with the argument of the outer call")
        .anySatisfy(body -> assertThat(body).contains("Auftrag: Pruefe die Rechnung R-17"));
    assertThat(alive(pi)).isFalse();
  }

  /**
   * The outer call's arguments stay visible inside a nested agent whose own tools declare
   * parameters in mappings: its output parameters read them, not an empty toolCall of its own.
   */
  @Test
  public void aNestedAgentsOutputsStillSeeTheOuterCallsArguments() throws IOException {
    script.add(toolCall("helfer", "{\\\"auftrag\\\":\\\"Pruefe die Rechnung R-17\\\"}"));
    ProcessInstance pi = startWith("      <adHocSubProcess id='helfer' name='Helfer'>"
        + "<extensionElements><camunda:inputOutput><camunda:inputParameter name='auftrag'>"
        + "${toolParameter(toolCall.auftrag, 'Der Auftrag')}</camunda:inputParameter>"
        + "<camunda:outputParameter name='echo'>${toolCall.auftrag}</camunda:outputParameter>"
        + "</camunda:inputOutput><camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId><camunda:inputOutput>"
        + "<camunda:inputParameter name='message'>Auftrag: ${auftrag}</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub</camunda:inputParameter>"
        + "<camunda:inputParameter name='apiKey'>stub-key-innen</camunda:inputParameter>"
        + "<camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + STUB_PORT
        + "/v1</camunda:inputParameter>"
        + "</camunda:inputOutput></camunda:connector></extensionElements>"
        + "<userTask id='notieren'><extensionElements><camunda:inputOutput>"
        + "<camunda:inputParameter name='notiz'>${toolParameter(toolCall.notiz)}"
        + "</camunda:inputParameter></camunda:inputOutput></extensionElements></userTask>"
        + "</adHocSubProcess>");

    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("echo").singleResult().getValue())
        .as("the nested agent's output reads the outer call's argument")
        .isEqualTo("Pruefe die Rechnung R-17");
  }

  /**
   * A nested agent with onLimit = error that completes in a step whose command parsed its
   * definition again, after a restart or when it left the cache, is reported as it completed:
   * checking at parse time which handler takes a limit notes no caught code (CIB7-2166, review).
   */
  @Test
  public void aNestedAgentCompletingAfterItsDefinitionWasParsedAgainIsNotInterrupted()
      throws IOException {
    script.add(toolCall("helfer", "{}"));
    script.add(answer("Geprueft."));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith("      <adHocSubProcess id='helfer' name='Helfer'>"
        + "<extensionElements>" + limits("onLimit", "error") + "<camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId><camunda:inputOutput>"
        + "<camunda:inputParameter name='message'>Pruefe das.</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub</camunda:inputParameter>"
        + "<camunda:inputParameter name='apiKey'>stub-key-innen</camunda:inputParameter>"
        + "<camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + STUB_PORT
        + "/v1</camunda:inputParameter>"
        + "</camunda:inputOutput></camunda:connector></extensionElements>"
        + "<userTask id='notieren' /></adHocSubProcess>"
        + "      <boundaryEvent id='helferLimit' attachedToRef='helfer'>"
        + "<errorEventDefinition /></boundaryEvent>");

    // Every step parses the definition again, the one that completes helfer included.
    DeploymentCache cache = ((ProcessEngineConfigurationImpl) engine
        .getProcessEngineConfiguration()).getDeploymentCache();
    for (int steps = 0;; steps++) {
      List<Job> jobs = engine.getManagementService().createJobQuery()
          .processInstanceId(pi.getId()).list();
      if (jobs.isEmpty()) {
        break;
      }
      assertThat(steps).as("the turn ends").isLessThan(TurnSteps.MAX_STEPS);
      cache.discardProcessDefinitionCache();
      engine.getManagementService().executeJob(jobs.get(0).getId());
    }

    assertThat(requestBodies).anySatisfy(body -> assertThat(body).contains("Pruefe das."));
    String report = lastUserMessage(requestBodies.get(requestBodies.size() - 1));
    assertThat(report)
        .contains("\"finishedSinceLastTurn\":[{\"activityId\":\"helfer\"")
        .doesNotContain("callLimit")
        .doesNotContain("interruptedBy")
        .doesNotContain("did not complete");
    assertThat(engine.getHistoryService().createHistoricActivityInstanceQuery()
        .processInstanceId(pi.getId()).activityId("helferLimit").count()).isZero();
  }

  /**
   * A parameter declared in the inputs of an embedded sub process tool reaches the activities
   * inside it (CIB7-2136).
   */
  @Test
  public void aToolParameterReachesTheInsideOfASubProcessTool() throws IOException {
    script.add(toolCall("fragen", "{\\\"frage\\\":\\\"Wie geht es?\\\"}"));
    script.add(answer("Gefragt."));
    startWith("      <subProcess id='fragen' name='Fragen'><extensionElements><camunda:inputOutput>"
        + "<camunda:inputParameter name='frage'>${toolParameter(toolCall.frage, 'Die Frage')}"
        + "</camunda:inputParameter></camunda:inputOutput></extensionElements>"
        + "<startEvent id='fs' /><sequenceFlow id='fs1' sourceRef='fs' targetRef='person' />"
        + "<userTask id='person' name='Person'><extensionElements><camunda:inputOutput>"
        + "<camunda:inputParameter name='anzeige'>${frage}</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements></userTask>"
        + "<sequenceFlow id='fs2' sourceRef='person' targetRef='fe' /><endEvent id='fe' />"
        + "</subProcess>");

    runWaitingTurn();

    Task task = engine.getTaskService().createTaskQuery().taskName("Person").singleResult();
    assertThat(engine.getTaskService().getVariable(task.getId(), "anzeige"))
        .isEqualTo("Wie geht es?");
  }

  /** Every instance of a multi-instance tool reads the same argument (CIB7-2136). */
  @Test
  public void aToolParameterReachesEveryInstanceOfAMultiInstanceTool() throws IOException {
    script.add(toolCall("pruefen", "{\\\"hinweis\\\":\\\"Auf Kratzer achten\\\"}"));
    script.add(answer("Gestartet."));
    startWith("      <userTask id='pruefen' name='Pruefen'><extensionElements><camunda:inputOutput>"
        + "<camunda:inputParameter name='hinweis'>${toolParameter(toolCall.hinweis, 'Hinweis')}"
        + "</camunda:inputParameter></camunda:inputOutput></extensionElements>"
        + "<multiInstanceLoopCharacteristics isSequential='false'>"
        + "<loopCardinality>2</loopCardinality></multiInstanceLoopCharacteristics></userTask>");

    runWaitingTurn();

    List<Task> tasks = engine.getTaskService().createTaskQuery().taskName("Pruefen").list();
    assertThat(tasks).hasSize(2);
    for (Task task : tasks) {
      assertThat(engine.getTaskService().getVariable(task.getId(), "hinweis"))
          .isEqualTo("Auf Kratzer achten");
    }
  }

  /** A call activity tool hands the argument from its input to the called process (CIB7-2136). */
  @Test
  public void aToolParameterReachesTheProcessACallActivityToolCalls() throws IOException {
    script.add(toolCall("erstatten", "{\\\"betrag\\\":89.9}"));
    script.add(answer("Gestartet."));
    startWith("      <callActivity id='erstatten' name='Erstatten' calledElement='buchung'>"
        + "<extensionElements><camunda:inputOutput><camunda:inputParameter name='betrag'>"
        + "${toolParameter(toolCall.betrag, 'Betrag in Euro', 'number')}</camunda:inputParameter>"
        + "</camunda:inputOutput><camunda:in source='betrag' target='betrag' />"
        + "</extensionElements></callActivity>");
    engine.getRepositoryService().createDeployment().addString("buchung.bpmn20.xml",
        "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " targetNamespace='http://cibseven.org/buchung'>"
        + "<process id='buchung' isExecutable='true'><startEvent id='bs' />"
        + "<sequenceFlow id='b1' sourceRef='bs' targetRef='buchen' />"
        + "<userTask id='buchen' name='Buchen' />"
        + "<sequenceFlow id='b2' sourceRef='buchen' targetRef='be' /><endEvent id='be' />"
        + "</process></definitions>").deploy();

    runWaitingTurn();

    Task task = engine.getTaskService().createTaskQuery().taskName("Buchen").singleResult();
    assertThat(engine.getTaskService().getVariable(task.getId(), "betrag")).isEqualTo(89.9d);
  }

  /**
   * The connector of an AI agent task used as a tool reads the argument in its inputs
   * (CIB7-2136).
   */
  @Test
  public void aToolParameterReachesTheConnectorOfAnAgentTaskTool() throws IOException {
    script.add(toolCall("berater", "{\\\"frage\\\":\\\"Ist das fair?\\\"}"));
    startWith("      <serviceTask id='berater' name='Berater'><extensionElements><camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId><camunda:inputOutput>"
        + "<camunda:inputParameter name='agentName'>berater</camunda:inputParameter>"
        + "<camunda:inputParameter name='message'>Frage: "
        + "${toolParameter(toolCall.frage, 'Die Frage')}</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub</camunda:inputParameter>"
        + "<camunda:inputParameter name='apiKey'>stub-key-berater</camunda:inputParameter>"
        + "<camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + STUB_PORT
        + "/v1</camunda:inputParameter>"
        + "<camunda:outputParameter name='beratung'>${output}</camunda:outputParameter>"
        + "</camunda:inputOutput></camunda:connector></extensionElements></serviceTask>");

    runWaitingTurn();

    assertThat(requestBodies).as("the agent task is asked with the outer call's argument")
        .anySatisfy(body -> assertThat(body).contains("Frage: Ist das fair?"));
  }

  /**
   * An asynchronous tool reads its argument in the job that starts it, from the map stored with
   * the call (CIB7-2136).
   */
  @Test
  public void anAsynchronousToolReadsItsArgumentInItsOwnJob() throws IOException {
    script.add(toolCall("freigeben", "{\\\"betrag\\\":1200}"));
    script.add(answer("Gestartet."));
    startWith("      <userTask id='freigeben' name='Freigeben' camunda:asyncBefore='true'>"
        + "<extensionElements><camunda:inputOutput><camunda:inputParameter name='vorschlag'>"
        + "${toolParameter(toolCall.betrag, 'Betrag in Euro', 'integer')}</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements></userTask>");

    runWaitingTurn();

    Task task = engine.getTaskService().createTaskQuery().taskName("Freigeben").singleResult();
    assertThat(engine.getTaskService().getVariable(task.getId(), "vorschlag")).isEqualTo(1200L);
  }

  /**
   * A refused tool call ends its step too: the model reads the refusal in the next step, a model
   * call and a job of its own, not again within the same job.
   */
  @Test
  public void aRefusedToolCallEndsItsStepToo() throws IOException {
    script.add(toolCall("rechnen", "{\\\"betrag\\\":1}"));
    script.add(answer("Fertig."));
    ProcessInstance pi = startSteps();

    runOneJob();
    assertThat(requests.get()).as("the step asked the model once, refusal or not").isEqualTo(1);
    assertThat(engine.getManagementService().createJobQuery().list())
        .as("the next step waits").hasSize(1);

    runOneJob();
    assertThat(requests.get()).isEqualTo(2);
    assertThat(requestBodies.get(1)).as("the next step's request carries the refusal")
        .contains("has no parameter 'betrag'");
    assertThat(alive(pi)).as("the model answered, nothing runs: the scope ended").isFalse();
  }

  /** A tool that waits for a person and takes the reply's text from the model. */
  protected static final String REPLY_TOOL =
      "      <userTask id='antworten' name='Antworten'>"
      + "        <extensionElements><camunda:inputOutput>"
      + "          <camunda:inputParameter name='text'>"
      + "${toolParameter(toolCall.text, 'Antworttext', 'string')}</camunda:inputParameter>"
      + "        </camunda:inputOutput></extensionElements>"
      + "      </userTask>";

  /**
   * A text argument longer than a String variable holds is refused before the tool starts, and
   * the model reads why in the next step. Let through, the input mapping would store it as a
   * String, the step would fail at the flush, and its retries would ask the model again each time
   * and end in an incident.
   */
  @Test
  public void aTextArgumentLongerThanAStringVariableIsRefusedAndTheModelIsTold()
      throws IOException {
    script.add(toolCall("antworten", "{\\\"text\\\":\\\"" + repeat("a", 4001) + "\\\"}"));
    script.add(toolCall("antworten", "{\\\"text\\\":\\\"Kurz.\\\"}"));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith(REPLY_TOOL);

    runOneJob();
    assertThat(requests.get()).as("the step asked the model once").isEqualTo(1);
    assertThat(engine.getTaskService().createTaskQuery().processInstanceId(pi.getId()).count())
        .as("refused before the tool started").isZero();
    assertThat(engine.getManagementService().createJobQuery().withException().count())
        .as("the step committed; nothing failed").isZero();

    runOneJob();
    assertThat(requestBodies.get(1)).as("the next step's request carries the refusal")
        .contains("'antworten' parameter 'text' is 4001 characters long")
        .contains("at most 4000 characters");
    assertThat(engine.getTaskService().createTaskQuery().processInstanceId(pi.getId())
        .taskDefinitionKey("antworten").count()).as("the shorter call started the tool").isOne();
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /**
   * A text argument the tool does not store whole -- here in a list -- is handed on at any length:
   * the list is stored as an object, and the tool starts with all of it.
   */
  @Test
  public void aLongTextArgumentInAListIsHandedOn() throws IOException {
    script.add(toolCall("antworten", "{\\\"zeile\\\":\\\"" + repeat("a", 4001) + "\\\"}"));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith("      <userTask id='antworten' name='Antworten'>"
        + "        <extensionElements><camunda:inputOutput>"
        + "          <camunda:inputParameter name='zeilen'><camunda:list><camunda:value>"
        + "${toolParameter(toolCall.zeile, 'Zeile', 'string')}</camunda:value></camunda:list>"
        + "</camunda:inputParameter>"
        + "        </camunda:inputOutput></extensionElements>"
        + "      </userTask>");

    runOneJob();
    assertThat(engine.getTaskService().createTaskQuery().processInstanceId(pi.getId())
        .taskDefinitionKey("antworten").count()).as("the tool started").isOne();
    assertThat(engine.getManagementService().createJobQuery().withException().count()).isZero();
  }

  /**
   * CIB7-2135: a call that omits a required parameter is refused before the activity starts, not
   * failed inside it. The model reads the refusal, naming the parameter, calls again with it
   * supplied, and the scope completes — the reproduction from the ticket.
   */
  @Test
  public void aMissingRequiredParameterIsRefusedBeforeTheActivityStarts() throws IOException {
    script.add(toolCall("suche", "{\\\"query\\\":\\\"Rom\\\"}"));
    script.add(toolCall("suche", "{\\\"query\\\":\\\"Rom\\\",\\\"limit\\\":5}"));
    script.add(answer("Fertig."));
    ProcessInstance pi = startStepsWithARequiredParameterTool();

    runOneJob();
    assertThat(requests.get()).as("the step asked the model once, refusal or not").isEqualTo(1);
    assertThat(toolRequiresParameter(requestBodies.get(0), "suche", "limit"))
        .as("the model was told 'limit' is required, in the very first request").isTrue();
    assertThat(toolRequiresParameter(requestBodies.get(0), "suche", "query"))
        .as("the reproduction's 'query' carries no marker either, so it is required too").isTrue();
    assertThat(engine.getManagementService().createJobQuery().list())
        .as("the next step waits").hasSize(1);
    assertThat(engine.getHistoryService().createHistoricActivityInstanceQuery()
        .processInstanceId(pi.getId()).activityId("suche").count())
        .as("no child started: the refusal ran before the activity").isZero();

    runOneJob();
    assertThat(requests.get()).isEqualTo(2);
    assertThat(requestBodies.get(1)).as("the next step's request names the missing parameter")
        .contains("is missing required parameter 'limit'");
    assertThat(engine.getManagementService().createJobQuery().list())
        .as("the corrected call ran the tool within this step, one more step waits").hasSize(1);

    runOneJob();
    assertThat(requests.get()).isEqualTo(3);
    assertThat(engine.getHistoryService().createHistoricActivityInstanceQuery()
        .processInstanceId(pi.getId()).activityId("suche").count())
        .as("the corrected call started the activity, once").isEqualTo(1);
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("treffer").singleResult().getValue())
        .as("the corrected values actually reached the activation").isEqualTo("Rom-5");
    assertThat(alive(pi)).as("the model answered, nothing runs: the scope ended").isFalse();
    assertThat(engine.getRuntimeService().createIncidentQuery().processInstanceId(pi.getId()).count())
        .as("the symptom this ticket removes: no incident is raised").isZero();
  }

  /**
   * An omitted optional parameter is no refusal: the activity starts on the first call, and its
   * mapping reads {@code toolCall.query} as null.
   */
  @Test
  public void anOmittedOptionalParameterReadsAsNull() throws IOException {
    script.add(toolCall("suche", "{\\\"limit\\\":5}"));
    script.add(answer("Fertig."));
    ProcessInstance pi = startStepsWithAnOptionalParameterTool();

    runOneJob();
    assertThat(requests.get()).as("optional 'query' left out: no refusal, one call").isEqualTo(1);
    assertThat(toolRequiresParameter(requestBodies.get(0), "suche", "query"))
        .as("'query' carries '?' here, so it is absent from the wire schema's required list")
        .isFalse();
    assertThat(engine.getHistoryService().createHistoricActivityInstanceQuery()
        .processInstanceId(pi.getId()).activityId("suche").count())
        .as("the activity started on the first call, nothing refused it").isEqualTo(1);
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("treffer").singleResult().getValue())
        .as("the mapping read 'query' as null (rendered empty) rather than failing")
        .isEqualTo("-5");

    runOneJob();
    assertThat(alive(pi)).as("the model answered, nothing runs: the scope ended").isFalse();
    assertThat(engine.getRuntimeService().createIncidentQuery().processInstanceId(pi.getId()).count())
        .as("no incident").isZero();
  }

  /**
   * Whether the request's tool schema for {@code toolName} lists {@code parameterName} as
   * required. Fails loudly if {@code toolName} is not offered in this request at all, so a
   * missing tool is never read as "not required" — the two are not the same claim.
   */
  private static boolean toolRequiresParameter(String requestBody, String toolName,
      String parameterName) throws IOException {
    for (JsonNode tool : new ObjectMapper().readTree(requestBody).path("tools")) {
      if (toolName.equals(tool.path("function").path("name").asText())) {
        for (JsonNode required : tool.path("function").path("parameters").path("required")) {
          if (parameterName.equals(required.asText())) {
            return true;
          }
        }
        return false;
      }
    }
    throw new AssertionError("tool '" + toolName + "' is not offered in this request: " + requestBody);
  }

  /**
   * Under the job executor, a step whose tool ended at once leaves exactly one next step. The
   * executor locks an exclusive job that a job of the same instance creates, as the hint that this
   * thread runs it next; that lock must not make the step schedule a second one, which would be one
   * more step and one more model call.
   */
  @Test
  public void underTheJobExecutorAToolThatEndsAtOnceLeavesOneNextStep() throws Exception {
    script.add(toolCall("rechnen", "{}"));
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    ProcessInstance pi = startSteps();

    JobExecutor executor =
        ((ProcessEngineConfigurationImpl) engine.getProcessEngineConfiguration()).getJobExecutor();
    executor.start();
    try {
      long deadline = System.currentTimeMillis() + 30000;
      while (engine.getManagementService().createJobQuery().count() > 0
          && System.currentTimeMillis() < deadline) {
        Thread.sleep(100);
      }
    } finally {
      executor.shutdown();
    }

    assertThat(requests.get()).as("three steps, one model call each").isEqualTo(3);
    assertThat(engine.getHistoryService().createHistoricJobLogQuery()
        .processInstanceId(pi.getId()).creationLog().count())
        .as("one job for entering the scope and one for each further step").isEqualTo(3);
  }

  /** A tool behind asyncBefore and one that waits for a person: one answer calls both. */
  protected static final String ASYNC_AND_WAITING =
      "      <serviceTask id='spaeter' name='Spaeter' camunda:asyncBefore='true'"
      + " camunda:expression='${1}' camunda:resultVariable='spaet' />"
      + "      <userTask id='worker' name='Worker' />";

  /**
   * Under the job executor, an asynchronous tool that ends before the next step has started leaves
   * that step to see its end. The step that called it queues the tool's job and the next step on
   * this thread, as the hint; the next step is not running when the tool ends, so it is the step
   * that waits, and no further one is scheduled: two model calls, not a third with nothing new.
   */
  @Test
  public void underTheJobExecutorAnAsyncToolEndingBeforeTheNextStepAddsNoStep() throws Exception {
    ProcessInstance pi = runAnAsyncToolAndAWaitingOne("");

    assertThat(requests.get()).as("the call, then the answer that waits for the worker")
        .isEqualTo(2);
    assertThat(turnJobsCreated(pi)).as("one job on entry, one for the step after the call")
        .isEqualTo(2);
    assertThat(finalValue(pi, "agentOutput")).isEqualTo("Warte auf den Worker.");
  }

  /** As above with the hint off: the tool's job and the next step come in one acquisition. */
  @Test
  public void withoutTheHintAnAsyncToolEndingBeforeTheNextStepAddsNoStep() throws Exception {
    hintJobExecutor = false;
    ProcessInstance pi = runAnAsyncToolAndAWaitingOne("");

    assertThat(requests.get()).isEqualTo(2);
    assertThat(turnJobsCreated(pi)).isEqualTo(2);
  }

  /**
   * With maxTurns 1 the one turn is the agent's: its answer stays, and no turn without news reaches
   * the limit and writes turnLimit over it while the worker still runs.
   */
  @Test
  public void anAsyncToolEndingBeforeTheNextStepSpendsNoTurn() throws Exception {
    ProcessInstance pi = runAnAsyncToolAndAWaitingOne(limits("maxTurns", "1"));

    assertThat(finalValue(pi, "agentOutcome")).isEqualTo("waiting");
    assertThat(finalValue(pi, "agentOutput")).isEqualTo("Warte auf den Worker.");
    assertThat(engine.getTaskService().createTaskQuery().processInstanceId(pi.getId())
        .taskDefinitionKey("worker").count()).as("the worker still runs").isOne();
  }

  /**
   * An engine that gives every job a due date acquires only jobs whose due date has come, so a turn
   * job needs one, as a job declaration gives it: the first turn, created as the process starts,
   * and the next step run under the job executor.
   */
  @Test
  public void withDueDatesEnsuredTheTurnJobsHaveOneAndRun() throws Exception {
    ensureJobDueDateNotNull = true;
    script.add(toolCall("worker", "{}"));
    script.add(answer("Warte."));
    ProcessInstance pi = start();
    assertThat(engine.getManagementService().createJobQuery().singleResult().getDuedate())
        .as("the turn job created on entry has a due date").isNotNull();

    JobExecutor executor =
        ((ProcessEngineConfigurationImpl) engine.getProcessEngineConfiguration()).getJobExecutor();
    executor.start();
    try {
      long deadline = System.currentTimeMillis() + 30000;
      while (engine.getManagementService().createJobQuery().count() > 0
          && System.currentTimeMillis() < deadline) {
        Thread.sleep(100);
      }
    } finally {
      executor.shutdown();
    }

    assertThat(requests.get()).as("both steps ran under the executor").isEqualTo(2);
    assertThat(engine.getTaskService().createTaskQuery().processInstanceId(pi.getId())
        .taskDefinitionKey("worker").count()).isOne();
  }

  /** {@link #ASYNC_AND_WAITING}, both called in one answer, run under the job executor. */
  protected ProcessInstance runAnAsyncToolAndAWaitingOne(String scopeExtensions) throws Exception {
    script.add(twoToolCalls("spaeter", "worker"));
    script.add(answer("Warte auf den Worker."));
    script.add(answer("Nichts Neues."));
    ProcessInstance pi = start(connectorModel(scopeExtensions,
        "<camunda:inputParameter name='message'>Rechne.</camunda:inputParameter>", "",
        "stub-key", ASYNC_AND_WAITING), Collections.<String, Object>emptyMap());

    JobExecutor executor =
        ((ProcessEngineConfigurationImpl) engine.getProcessEngineConfiguration()).getJobExecutor();
    executor.start();
    try {
      long deadline = System.currentTimeMillis() + 30000;
      while (engine.getManagementService().createJobQuery().count() > 0
          && System.currentTimeMillis() < deadline) {
        Thread.sleep(100);
      }
    } finally {
      executor.shutdown();
    }
    assertThat(engine.getManagementService().createJobQuery().count())
        .as("every job ran before the deadline").isZero();
    return pi;
  }

  /** How many turn jobs the instance created, from the job log. */
  protected long turnJobsCreated(ProcessInstance pi) {
    return engine.getHistoryService().createHistoricJobLogQuery()
        .processInstanceId(pi.getId()).creationLog().list().stream()
        .filter(log -> AgenticTurnJobHandler.TYPE.equals(log.getJobDefinitionType()))
        .count();
  }

  /**
   * A step that runs without an executor's lock -- {@code executeJob}, or {@code POST
   * /job/{id}/execute} -- looks like a waiting one to a child ending meanwhile, which then
   * schedules nothing. The step read the state before the child ended, so it must not commit as if
   * the child were still running: it fails on its own job, and its rerun sees the end.
   *
   * <p>With a timer on the scope, which keeps a job on the scope's execution: without one, deleting
   * the step's job is what changes the scope's row, and that collides with the child's end anyway.
   */
  @Test
  public void aChildEndingWhileAnUnlockedStepWaitsForTheModelIsNotLost() throws Exception {
    script.add(toolCall("worker", "{}"));
    script.add(toolCall("pruefer", "{}"));
    script.add(answer("Beide laufen."));
    script.add(answer("Warte auf den Worker."));
    script.add(answer("Fertig."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Frag nach.</camunda:inputParameter>", "",
        "stub-key", "      <userTask id='worker' name='Worker' />"
            + "      <userTask id='pruefer' name='Pruefer' />")
        .replace("    <sequenceFlow id='f2'", "    <boundaryEvent id='zuLange' attachedToRef='adHoc'>"
            + "<timerEventDefinition><timeDuration>PT1H</timeDuration></timerEventDefinition>"
            + "</boundaryEvent><sequenceFlow id='f3' sourceRef='zuLange' targetRef='end' />"
            + "    <sequenceFlow id='f2'"),
        Collections.<String, Object>emptyMap());
    runTurnJobs();
    complete("Pruefer");

    Job step = engine.getManagementService().createJobQuery().messages().singleResult();
    CountDownLatch release = new CountDownLatch(1);
    holdNextRequest = release;
    AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
    Thread thread = new Thread(() -> {
      try {
        engine.getManagementService().executeJob(step.getId());
      } catch (Throwable e) {
        failure.set(e);
      }
    });
    thread.start();
    try {
      assertThat(requestHeld.await(30, TimeUnit.SECONDS)).as("the step asks the model").isTrue();
      complete("Worker");
    } finally {
      release.countDown();
      thread.join(30000);
    }

    assertThat(failure.get()).as("the step read the state before the worker ended")
        .isInstanceOf(OptimisticLockingException.class);
    assertThat(engine.getManagementService().createJobQuery().messages().list())
        .as("the step waits to run again").hasSize(1);

    runTurnJobs();
    assertThat(requests.get()).as("one call for each step, one for the attempt that failed")
        .isEqualTo(5);
    assertThat(lastUserMessage(requestBodies.get(4))).as("the rerun sees that the worker ended")
        .contains("\"activityId\":\"worker\"");
    assertThat(alive(pi)).as("the model answered, nothing runs: the scope ended").isFalse();
  }

  /** Runs the waiting steps, and only them: not a timer that is not due. */
  protected void runTurnJobs() {
    for (int steps = 0; steps < TurnSteps.MAX_STEPS; steps++) {
      Job job = engine.getManagementService().createJobQuery().messages().singleResult();
      if (job == null) {
        return;
      }
      engine.getManagementService().executeJob(job.getId());
    }
    throw new AssertionError("more than " + TurnSteps.MAX_STEPS + " steps, the turn does not end");
  }

  /** Asking to end the scope is a tool call too; the final answer follows in the next step. */
  @Test
  public void completeScopeIsFollowedByAStepForTheFinalAnswer() {
    script.add(toolCall("completeScope", "{}"));
    script.add(answer("Abgeschlossen."));
    ProcessInstance pi = startSteps();

    runWaitingTurn();

    assertThat(requests.get()).isEqualTo(2);
    assertThat(alive(pi)).isFalse();
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("agentOutput").singleResult().getValue())
        .isEqualTo("Abgeschlossen.");
  }

  /**
   * A tool that finished within its call is reported in the tool result; the state block of the
   * next step does not report it again.
   */
  @Test
  public void aToolResultIsNotReportedAgainInTheNextStep() {
    script.add(toolCall("rechnen", "{}"));
    script.add(answer("Fertig."));
    startSteps();

    runWaitingTurn();

    assertThat(lastRequestBody)
        .as("the second step's request: the tool result is there, the state block is empty")
        .contains("1200")
        .doesNotContain("finishedSinceLastTurn\\\":[{");
  }

  /**
   * A further step sends the task again, and says that the turn goes on and what the agent has
   * called in it, because the steps that called it may have left the memory window. The next turn
   * starts with nothing called.
   */
  @Test
  public void aFurtherStepSaysWhatTheTurnHasCalled() throws IOException {
    script.add(toolCall("rechnen", "{}"));
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Erledigt."));
    startSteps();

    runWaitingTurn();
    Task task = engine.getTaskService().createTaskQuery().singleResult();
    engine.getTaskService().complete(task.getId());
    runWaitingTurn();

    assertThat(requestBodies).hasSize(4);
    assertThat(lastUserMessage(requestBodies.get(0))).doesNotContain("calledThisTurn");
    assertThat(lastUserMessage(requestBodies.get(1)))
        .contains("\"calledThisTurn\":[\"rechnen\"]")
        .contains("This turn goes on")
        .as("the task is still sent").contains("Rechne.");
    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"calledThisTurn\":[\"rechnen\",\"worker\"]");
    assertThat(lastUserMessage(requestBodies.get(3)))
        .as("the next turn has called nothing yet").doesNotContain("calledThisTurn");
  }

  /**
   * The process variables the scope declares reach the model inside the state block, on every
   * step, with the values they hold when the request is made: a person changes one between two
   * turns, and the next request carries the new value. A variable the scope does not declare
   * never reaches the model (CIB7-2179).
   */
  @Test
  public void theDeclaredProcessVariablesReachTheModelInsideTheStateBlock() throws IOException {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Erledigt."));
    Map<String, Object> variables = new HashMap<>();
    variables.put("kunde", "Müller GmbH");
    variables.put("geheim", "Kennwort-4711");
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='contextVariables'>kunde</camunda:inputParameter>"
        + "<camunda:inputParameter name='message'>Bearbeite den Auftrag.</camunda:inputParameter>",
        "", "stub-key"), variables);

    runWaitingTurn();
    Task task = engine.getTaskService().createTaskQuery().singleResult();
    engine.getTaskService().complete(task.getId(),
        Collections.<String, Object>singletonMap("kunde", "Schmidt AG"));
    runWaitingTurn();

    assertThat(requestBodies).hasSize(3);
    assertThat(stateBlock(lastUserMessage(requestBodies.get(0))))
        .contains("\"processData\":{\"kunde\":\"Müller GmbH\"}");
    assertThat(stateBlock(lastUserMessage(requestBodies.get(1)))).as("a further step")
        .contains("\"processData\":{\"kunde\":\"Müller GmbH\"}");
    assertThat(stateBlock(lastUserMessage(requestBodies.get(2)))).as("after the change")
        .contains("\"processData\":{\"kunde\":\"Schmidt AG\"}");
    assertThat(requestBodies).noneSatisfy(body -> assertThat(body).contains("Kennwort-4711"));
    // The instance has ended; its history keeps the chat log, one chunk per model call.
    String chatLog = engine.getHistoryService()
        .createHistoricVariableInstanceQuery().processInstanceId(pi.getId())
        .variableNameLike("cibseven-connect-ai-agent_adHoc~%").list().stream()
        .map(chunk -> String.valueOf(chunk.getValue())).collect(Collectors.joining());
    assertThat(chatLog).as("the chat log's chunks").isNotEmpty();
    assertThat(chatLog).as("the chat log keeps a marker, the variables keep the values")
        .doesNotContain("Müller GmbH").doesNotContain("Schmidt AG")
        .as("in the log's JSON, the message is a JSON string")
        .contains("\\\"kunde\\\":{\\\"redacted\\\":true,\\\"length\\\":11,"
            + "\\\"hash\\\":\\\"sha256:");
  }

  /**
   * A required process variable that is not set fails the step before the model is called: the
   * turn's job is retried and ends in an incident that names it. Set, and the job retried, the
   * agent is asked, without the optional one that is still missing (CIB7-2179).
   */
  @Test
  public void aRequiredVariableThatIsNotSetEndsInAnIncidentAndTheModelIsNotCalled()
      throws IOException {
    fixTheClock();
    script.add(answer("Erledigt."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='contextVariables'>kunde, rabatt</camunda:inputParameter>"
        + "<camunda:inputParameter name='optionalContextVariables'>rabatt</camunda:inputParameter>"
        + "<camunda:inputParameter name='message'>Bearbeite den Auftrag.</camunda:inputParameter>",
        "", "stub-key"), new HashMap<String, Object>());

    failTheWaitingStep();
    failTheWaitingStep();
    Job failed = failTheWaitingStep();

    assertThat(requestBodies).as("the model is not called").isEmpty();
    assertThat(failed.getRetries()).isZero();
    Incident incident = engine.getRuntimeService().createIncidentQuery()
        .processInstanceId(pi.getId()).singleResult();
    assertThat(incident.getIncidentMessage())
        .contains("required process variables did not reach the agent: kunde (not set)")
        .contains("the model was not called");

    engine.getRuntimeService().setVariable(pi.getId(), "kunde", "Müller GmbH");
    engine.getManagementService().setJobRetries(failed.getId(), 1);
    runWaitingTurn();

    assertThat(requestBodies).as("now the agent is asked").hasSize(1);
    assertThat(stateBlock(lastUserMessage(requestBodies.get(0))))
        .contains("\"processData\":{\"kunde\":\"Müller GmbH\"}")
        .contains("\"processDataNotSet\":[\"rabatt\"]");
  }

  /**
   * Documents are refused on the agent that runs the scope: its message goes to the model as one
   * text, with no place for attachments. The step fails before the model is called, and the
   * incident says where documents go instead (CIB7-2432, documents of CIB7-1843).
   */
  @Test
  public void documentsOnTheAgentOfTheScopeEndInAnIncidentAndTheModelIsNotCalled()
      throws IOException {
    fixTheClock();
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='documents'>vertrag</camunda:inputParameter>"
        + "<camunda:inputParameter name='message'>Prüfe den Vertrag.</camunda:inputParameter>",
        "", "stub-key"), new HashMap<String, Object>());

    failTheWaitingStep();
    failTheWaitingStep();
    Job failed = failTheWaitingStep();

    assertThat(requestBodies).as("the model is not called").isEmpty();
    assertThat(failed.getRetries()).isZero();
    Incident incident = engine.getRuntimeService().createIncidentQuery()
        .processInstanceId(pi.getId()).singleResult();
    assertThat(incident.getIncidentMessage())
        .contains("'documents' is not supported on the agent that runs an ad hoc sub process")
        .contains("Give the documents to an AI agent task inside it");
  }

  /**
   * The state block, the required variables with it, is built before the model and the MCP
   * clients: a step that fails for a variable opens no connection, and the failure the developer
   * sees is the variable's, not that of an MCP server the step would never have used (CIB7-2179).
   */
  @Test
  public void aRequiredVariableThatIsNotSetFailsBeforeAnyMcpClientIsMade() throws IOException {
    fixTheClock();
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='contextVariables'>kunde</camunda:inputParameter>"
        + "<camunda:inputParameter name='message'>Bearbeite den Auftrag.</camunda:inputParameter>"
        + "<camunda:inputParameter name='mcpServers'>[{\"url\":\"http://127.0.0.1:1/mcp\"}]"
        + "</camunda:inputParameter>",
        "", "stub-key"), new HashMap<String, Object>());

    Job failed = failTheWaitingStep();

    assertThat(requestBodies).as("the model is not called").isEmpty();
    assertThat(engine.getManagementService().getJobExceptionStacktrace(failed.getId()))
        .contains("required process variables did not reach the agent: kunde (not set)")
        .doesNotContain("127.0.0.1:1");
    assertThat(alive(pi)).isTrue();
  }

  /**
   * The incident keeps 666 characters of the step's message: it names the first variables that did
   * not reach the agent, how many more there are, and what to do; the job's exception details name
   * every one (CIB7-2179).
   */
  @Test
  public void theIncidentOfManyMissingVariablesStaysWithinWhatItKeeps() {
    fixTheClock();
    List<String> names = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      names.add(new String(new char[254]).replace('\0', 'n') + i);
    }
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='contextVariables'>" + String.join(", ", names)
        + "</camunda:inputParameter>"
        + "<camunda:inputParameter name='message'>Bearbeite den Auftrag.</camunda:inputParameter>",
        "", "stub-key"), new HashMap<String, Object>());

    failTheWaitingStep();
    failTheWaitingStep();
    Job failed = failTheWaitingStep();

    String incident = engine.getRuntimeService().createIncidentQuery()
        .processInstanceId(pi.getId()).singleResult().getIncidentMessage();
    assertThat(incident).hasSizeLessThanOrEqualTo(666)
        .contains("the model was not called")
        .contains(names.get(0) + " (not set), and 4 more, named at the end of this message")
        .contains("make it optional (optionalContextVariables) or leave it out"
            + " of contextVariables.");
    String details = engine.getManagementService().getJobExceptionStacktrace(failed.getId());
    for (String name : names) {
      assertThat(details).contains(name + " (not set)");
    }
  }

  /**
   * A step is sent as text, not as a prompt template: a value with "{{…}}", here a declared process
   * variable and the task, reaches the model as it is. Read as a template it failed the step before
   * the model was asked, on a variable nobody declared, or was replaced silently (CIB7-2179).
   */
  @Test
  public void anAgentsStepIsSentAsTextNotAsATemplate() throws IOException {
    script.add(answer("Erledigt."));
    Map<String, Object> variables = new HashMap<>();
    variables.put("kommentar", "Bitte {{name}} pruefen, Stand {{current_date}}, {{it}}");
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='contextVariables'>kommentar</camunda:inputParameter>"
        + "<camunda:inputParameter name='message'>Bearbeite {{auftrag}}.</camunda:inputParameter>",
        "", "stub-key"), variables);

    runWaitingTurn();

    assertThat(requestBodies).as("the model is asked").hasSize(1);
    String message = lastUserMessage(requestBodies.get(0));
    assertThat(stateBlock(message))
        .contains("\"kommentar\":\"Bitte {{name}} pruefen, Stand {{current_date}}, {{it}}\"");
    assertThat(message).endsWith("Bearbeite {{auftrag}}.");
    assertThat(engine.getRuntimeService().createIncidentQuery()
        .processInstanceId(pi.getId()).count()).isZero();
  }

  /** The state block of a user message, between its two markers. */
  private static String stateBlock(String userMessage) {
    int start = userMessage.indexOf("[AD HOC SCOPE STATE");
    int end = userMessage.indexOf("[END OF AD HOC SCOPE STATE]");
    assertThat(start).as("a state block").isNotNegative();
    assertThat(end).as("its end").isGreaterThan(start);
    return userMessage.substring(start, end);
  }

  // --- results on the agent state (CIB7-2147)

  /** A tool that waits for a person and declares the value the person enters. */
  protected static final String WORKER_WITH_ANSWER =
      "      <userTask id='worker' name='Worker'><extensionElements><camunda:formData>"
      + "<camunda:formField id='antwort' type='string' /></camunda:formData></extensionElements>"
      + "</userTask>";

  protected ProcessInstance startWithWorker(String scopeExtensions) {
    return start(connectorModel(scopeExtensions,
        "<camunda:inputParameter name='message'>Frag nach.</camunda:inputParameter>", "",
        "stub-key", WORKER_WITH_ANSWER), Collections.<String, Object>emptyMap());
  }

  protected void completeWorker(String antwort) {
    Task task = engine.getTaskService().createTaskQuery().taskDefinitionKey("worker").singleResult();
    engine.getTaskService().complete(task.getId(),
        Collections.<String, Object>singletonMap("antwort", antwort));
  }

  /**
   * A scope's own outputCollection is the modeller's: it gets the modeller's entries only, and the
   * agent is told every result all the same.
   */
  @Test
  public void aScopesOwnOutputCollectionStaysTheModellersAndTheAgentIsStillTold() throws IOException {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Erledigt."));
    ProcessInstance pi = startWithWorker("<camunda:properties>"
        + "<camunda:property name='outputCollection' value='meine' />"
        + "<camunda:property name='outputElement' value='${antwort}' />"
        + "</camunda:properties>");

    runWaitingTurn();
    completeWorker("ja");
    runWaitingTurn();

    assertThat(requestBodies).hasSize(3);
    assertThat(lastUserMessage(requestBodies.get(2)))
        .as("the next turn reports the worker's result")
        .contains("\"activityId\":\"worker\"")
        .contains("\"antwort\":\"ja\"");
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("meine").singleResult().getValue())
        .as("the modeller's collection holds the modeller's entry only")
        .isEqualTo(Collections.singletonList("ja"));
  }

  /**
   * What the agent is told is kept on its state, not in a process variable that every tool and
   * every other agent in the process could read and rewrite.
   */
  @Test
  public void theAgentsResultsAreNoProcessVariable() {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Erledigt."));
    ProcessInstance pi = startWithWorker("");

    runWaitingTurn();
    completeWorker("ja");

    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName(AdHocResults.entryName(0)).singleResult()
        .getExecutionId()).as("gathered when the worker ended, on the agent's state")
        .isNotEqualTo(pi.getId());
    assertThat(engine.getRuntimeService().getVariables(pi.getId()))
        .as("where every tool and every other agent reads and writes")
        .doesNotContainKeys("adHocAgentResults", "cibsevenAgenticResults");
    runWaitingTurn();

    assertThat(alive(pi)).isFalse();
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("cibsevenAgenticResults").count())
        .isZero();
  }

  /**
   * A tool started on entry that ends while the first step waits for the model, under the job
   * executor's lock, finds the agent's state the step uses: there is one state, not one for the
   * step's conversation and another for the tool's result.
   */
  @Test
  public void aToolEndingDuringTheFirstStepFindsTheAgentsOneState() throws Exception {
    script.add(answer("Warte auf den Pruefer."));
    script.add(answer("Fertig."));
    // Variables the instance has already, as a real one does: the first of them would change the
    // instance's row, and that collision would hide what is checked here.
    Map<String, Object> variables = new HashMap<String, Object>();
    variables.put("agentOutput", "");
    variables.put("befund", "");
    ProcessInstance pi = start(connectorModel(
        "<camunda:properties><camunda:property name='activitiesToActivate' value='pruefer' />"
            + "</camunda:properties>",
        "<camunda:inputParameter name='message'>Frag nach.</camunda:inputParameter>", "",
        "stub-key", "      <userTask id='pruefer' name='Pruefer'><extensionElements><camunda:formData>"
            + "<camunda:formField id='befund' type='string' /></camunda:formData>"
            + "</extensionElements></userTask>"),
        variables);

    Job step = engine.getManagementService().createJobQuery().singleResult();
    // As the job executor would: the step's job is locked while it runs.
    ((org.cibseven.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl) engine.getProcessEngineConfiguration())
        .getCommandExecutorTxRequired().execute(commandContext -> {
          org.cibseven.bpm.engine.impl.persistence.entity.JobEntity job =
              commandContext.getJobManager().findJobById(step.getId());
          job.setLockOwner("test");
          job.setLockExpirationTime(new java.util.Date(System.currentTimeMillis() + 300000));
          return null;
        });
    CountDownLatch release = new CountDownLatch(1);
    holdNextRequest = release;
    AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
    Thread thread = new Thread(() -> {
      try {
        engine.getManagementService().executeJob(step.getId());
      } catch (Throwable e) {
        failure.set(e);
      }
    });
    thread.start();
    try {
      assertThat(requestHeld.await(30, TimeUnit.SECONDS)).as("the step asks the model").isTrue();
      completeTask(pi, "pruefer", Collections.<String, Object>singletonMap("befund", "gut"));
    } finally {
      release.countDown();
      thread.join(30000);
    }

    assertThat(failure.get()).as("the step commits after the tool's transaction").isNull();
    assertThat(engine.getRuntimeService().createVariableInstanceQuery()
        .processInstanceIdIn(pi.getId()).variableName(AdHocAgentState.STATE_MARKER).count())
        .as("one agent state for the scope").isEqualTo(1);

    runWaitingTurn();
    assertThat(lastUserMessage(requestBodies.get(1))).as("the next step reports the tool's result")
        .contains("\"befund\":\"gut\"");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A child ending while a step waits for the model does not make that step fail: the child adds
   * to the agent's results, the step moves its read position, and neither writes what the other
   * does. Repeating the step would repeat its model call (T01 of the agentic suite).
   */
  @Test
  public void aChildEndingWhileAStepWaitsForTheModelLeavesTheStepAlone() throws Exception {
    script.add(toolCall("worker", "{}"));
    script.add(toolCall("pruefer", "{}"));
    script.add(answer("Beide laufen."));
    script.add(answer("Warte auf den Pruefer."));
    script.add(answer("Fertig."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Frag nach.</camunda:inputParameter>", "",
        "stub-key", WORKER_WITH_ANSWER
            + "      <userTask id='pruefer' name='Pruefer'><extensionElements><camunda:formData>"
            + "<camunda:formField id='befund' type='string' /></camunda:formData>"
            + "</extensionElements></userTask>"),
        Collections.<String, Object>emptyMap());
    runWaitingTurn();
    completeWorker("ja");

    Job step = engine.getManagementService().createJobQuery().singleResult();
    // As the job executor would: the step's job is locked while it runs.
    ((org.cibseven.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl) engine.getProcessEngineConfiguration())
        .getCommandExecutorTxRequired().execute(commandContext -> {
          org.cibseven.bpm.engine.impl.persistence.entity.JobEntity job =
              commandContext.getJobManager().findJobById(step.getId());
          job.setLockOwner("test");
          job.setLockExpirationTime(new java.util.Date(System.currentTimeMillis() + 300000));
          return null;
        });
    CountDownLatch release = new CountDownLatch(1);
    holdNextRequest = release;
    AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
    Thread thread = new Thread(() -> {
      try {
        engine.getManagementService().executeJob(step.getId());
      } catch (Throwable e) {
        failure.set(e);
      }
    });
    thread.start();
    try {
      assertThat(requestHeld.await(30, TimeUnit.SECONDS)).as("the step asks the model").isTrue();
      Task pruefer = engine.getTaskService().createTaskQuery()
          .processInstanceId(pi.getId()).taskDefinitionKey("pruefer").singleResult();
      engine.getTaskService().complete(pruefer.getId(),
          Collections.<String, Object>singletonMap("befund", "gut"));
    } finally {
      release.countDown();
      thread.join(30000);
    }

    assertThat(failure.get()).as("the step commits after the child's transaction").isNull();
    assertThat(requests.get()).isEqualTo(4);

    runWaitingTurn();
    assertThat(requests.get()).as("the child's end brought one more turn").isEqualTo(5);
    assertThat(lastUserMessage(requestBodies.get(4))).as("which reports what the child produced")
        .contains("\"befund\":\"gut\"");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A multi-instance tool ends once, as its multi-instance body, after its last instance; it is
   * reported under the activity the agent called, with what its declared variables hold then.
   */
  @Test
  public void aMultiInstanceToolIsReportedUnderTheActivityTheAgentCalled() throws IOException {
    script.add(toolCall("freigabeMI", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Lass freigeben.</camunda:inputParameter>", "",
        "stub-key",
        "      <userTask id='freigabeMI' name='Freigabe'><extensionElements><camunda:formData>"
        + "<camunda:formField id='votum' type='string' /></camunda:formData></extensionElements>"
        + "<multiInstanceLoopCharacteristics isSequential='false'>"
        + "<loopCardinality>2</loopCardinality></multiInstanceLoopCharacteristics></userTask>"),
        Collections.<String, Object>emptyMap());
    runWaitingTurn();

    List<Task> tasks = engine.getTaskService().createTaskQuery().processInstanceId(pi.getId()).list();
    assertThat(tasks).hasSize(2);
    engine.getTaskService().complete(tasks.get(0).getId(),
        Collections.<String, Object>singletonMap("votum", "ja"));
    assertThat(engine.getManagementService().createJobQuery().count())
        .as("one instance still open: the tool has not ended").isZero();
    engine.getTaskService().complete(tasks.get(1).getId(),
        Collections.<String, Object>singletonMap("votum", "nein"));
    runWaitingTurn();

    assertThat(requestBodies).hasSize(3);
    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"freigabeMI\"")
        .contains("\"votum\":\"nein\"")
        .contains("multi-instance activity");
    assertThat(alive(pi)).isFalse();
  }

  /** A multi-instance tool that declares nothing is told both: reported once, and nothing shown. */
  @Test
  public void aMultiInstanceToolThatDeclaresNothingKeepsBothNotes() throws IOException {
    script.add(toolCall("freigabeMI", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith(
        "      <userTask id='freigabeMI' name='Freigabe'><multiInstanceLoopCharacteristics"
        + " isSequential='false'><loopCardinality>2</loopCardinality>"
        + "</multiInstanceLoopCharacteristics></userTask>");
    runWaitingTurn();

    for (Task task : engine.getTaskService().createTaskQuery().processInstanceId(pi.getId()).list()) {
      engine.getTaskService().complete(task.getId());
    }
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"freigabeMI\"")
        .contains("multi-instance activity, reported once")
        .contains("declares no output mapping");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A multi-instance task with an input parameter keeps its result on each instance's execution,
   * which is no scope and goes as the instance ends: the agent is told what the last instance held
   * there (CIB7-2215).
   */
  @Test
  public void aMultiInstanceToolsLocalResultReachesTheAgent() throws IOException {
    script.add(toolCall("freigabeMI", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Lass freigeben.</camunda:inputParameter>", "",
        "stub-key",
        "      <userTask id='freigabeMI' name='Freigabe'><extensionElements><camunda:properties>"
        + "<camunda:property name='adHocResultVariables' value='votum' /></camunda:properties>"
        + "<camunda:inputOutput>"
        + "<camunda:inputParameter name='votum'>${null}</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements>"
        + "<multiInstanceLoopCharacteristics isSequential='false'>"
        + "<loopCardinality>2</loopCardinality></multiInstanceLoopCharacteristics></userTask>"),
        Collections.<String, Object>emptyMap());
    runWaitingTurn();

    List<Task> tasks = engine.getTaskService().createTaskQuery().processInstanceId(pi.getId()).list();
    assertThat(tasks).hasSize(2);
    engine.getTaskService().complete(tasks.get(0).getId(),
        Collections.<String, Object>singletonMap("votum", "ja"));
    engine.getTaskService().complete(tasks.get(1).getId(),
        Collections.<String, Object>singletonMap("votum", "nein"));
    runWaitingTurn();

    assertThat(requestBodies).hasSize(3);
    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"freigabeMI\"")
        .contains("\"votum\":\"nein\"");
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("votum").list())
        .as("the votes stay the instances' own: none reaches the process")
        .isNotEmpty()
        .allSatisfy(v -> assertThat(v.getActivityInstanceId()).isNotEqualTo(pi.getId()));
    assertThat(alive(pi)).isFalse();
  }

  /**
   * The same, run one instance after the other: the agent is told what the second instance held,
   * not the first (CIB7-2215).
   */
  @Test
  public void aSequentialMultiInstanceToolsLocalResultReachesTheAgent() throws IOException {
    script.add(toolCall("freigabeMI", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Lass freigeben.</camunda:inputParameter>", "",
        "stub-key",
        "      <userTask id='freigabeMI' name='Freigabe'><extensionElements><camunda:properties>"
        + "<camunda:property name='adHocResultVariables' value='votum' /></camunda:properties>"
        + "<camunda:inputOutput>"
        + "<camunda:inputParameter name='votum'>${null}</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements>"
        + "<multiInstanceLoopCharacteristics isSequential='true'>"
        + "<loopCardinality>2</loopCardinality></multiInstanceLoopCharacteristics></userTask>"),
        Collections.<String, Object>emptyMap());
    runWaitingTurn();

    Task first = engine.getTaskService().createTaskQuery().processInstanceId(pi.getId())
        .singleResult();
    engine.getTaskService().complete(first.getId(),
        Collections.<String, Object>singletonMap("votum", "ja"));
    Task second = engine.getTaskService().createTaskQuery().processInstanceId(pi.getId())
        .singleResult();
    assertThat(second.getId()).isNotEqualTo(first.getId());
    engine.getTaskService().complete(second.getId(),
        Collections.<String, Object>singletonMap("votum", "nein"));
    runWaitingTurn();

    assertThat(requestBodies).hasSize(3);
    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"freigabeMI\"")
        .contains("\"votum\":\"nein\"");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A multi-instance tool without a mapping still holds variables of its own on each instance's
   * execution: the element variable and the loop counter. One it declares as its result reaches
   * the agent, from the last instance (CIB7-2215, review F4).
   */
  @Test
  public void aMultiInstanceToolsElementVariableReachesTheAgent() throws IOException {
    script.add(toolCall("pruefenMI", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Lass pruefen.</camunda:inputParameter>", "",
        "stub-key",
        "      <userTask id='pruefenMI' name='Pruefen'><extensionElements><camunda:properties>"
        + "<camunda:property name='adHocResultVariables' value='artikel' /></camunda:properties>"
        + "</extensionElements><multiInstanceLoopCharacteristics isSequential='false'"
        + " camunda:collection='${liste}' camunda:elementVariable='artikel' /></userTask>"),
        Collections.<String, Object>singletonMap("liste", java.util.Arrays.asList("A", "B")));
    runWaitingTurn();

    for (Task task : engine.getTaskService().createTaskQuery().processInstanceId(pi.getId())
        .orderByTaskId().asc().list()) {
      engine.getTaskService().complete(task.getId());
    }
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"pruefenMI\"")
        .containsPattern("\"artikel\":\"[AB]\"");
  }

  /**
   * A multi-instance call activity hands its result back onto each instance's execution with
   * {@code camunda:out local}, which is no scope and goes as the instance ends. The called process
   * does not wait, so the tool result within the call is where the agent is told it (CIB7-2215).
   */
  @Test
  public void aMultiInstanceCallActivitysLocalResultReachesTheAgentWithinTheCall()
      throws IOException {
    script.add(toolCall("berechnenMI", "{}"));
    script.add(answer("Berechnet."));
    String called = "  <process id='berechnen' isExecutable='true'>"
        + "    <startEvent id='cs' />"
        + "    <sequenceFlow id='c1' sourceRef='cs' targetRef='rechnenInnen' />"
        + "    <serviceTask id='rechnenInnen' camunda:expression='${1200}'"
        + " camunda:resultVariable='preis' />"
        + "    <sequenceFlow id='c2' sourceRef='rechnenInnen' targetRef='ce' />"
        + "    <endEvent id='ce' />"
        + "  </process>";
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Berechne.</camunda:inputParameter>", "",
        "stub-key",
        "      <callActivity id='berechnenMI' name='Berechnen' calledElement='berechnen'>"
        + "<extensionElements><camunda:properties>"
        + "<camunda:property name='adHocResultVariables' value='preis' /></camunda:properties>"
        + "<camunda:out source='preis' target='preis' local='true' /></extensionElements>"
        + "<multiInstanceLoopCharacteristics isSequential='false'>"
        + "<loopCardinality>2</loopCardinality></multiInstanceLoopCharacteristics></callActivity>")
        .replace("</definitions>", called + "</definitions>"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(requestBodies).hasSize(2);
    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .contains("\"preis\":1200");
    assertThat(engine.getRuntimeService().createProcessInstanceQuery()
        .processInstanceId(pi.getId()).count()).isZero();
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("preis").list())
        .as("the price stays the instances' own: none reaches the process")
        .isNotEmpty()
        .allSatisfy(v -> assertThat(v.getActivityInstanceId()).isNotEqualTo(pi.getId()));
  }

  /**
   * A sub process tool whose result variable lives in its own scope, created there by an input
   * parameter; a person answers into it.
   */
  protected static final String ASK_A_PERSON =
      "      <subProcess id='fragen' name='Fragen'><extensionElements><camunda:properties>"
      + "<camunda:property name='adHocResultVariables' value='antwort' /></camunda:properties>"
      + "<camunda:inputOutput>"
      + "<camunda:inputParameter name='antwort'>${null}</camunda:inputParameter>"
      + "</camunda:inputOutput></extensionElements>"
      + "<startEvent id='fs' /><sequenceFlow id='fs1' sourceRef='fs' targetRef='person' />"
      + "<userTask id='person' name='Person' />"
      + "<sequenceFlow id='fs2' sourceRef='person' targetRef='fe' />"
      + "<endEvent id='fe' /></subProcess>";

  /** The person's answer, held in the sub process's own scope, reaches the agent (CIB7-2215). */
  @Test
  public void aSubProcessToolsLocalResultReachesTheAgent() throws IOException {
    ProcessInstance pi = askAPersonAndAnswer(ASK_A_PERSON);

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"fragen\"")
        .contains("\"antwort\":\"ja\"");
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("antwort").list())
        .as("the answer stays the sub process's own: none reaches the process")
        .isNotEmpty()
        .allSatisfy(v -> assertThat(v.getActivityInstanceId()).isNotEqualTo(pi.getId()));
    assertThat(alive(pi)).isFalse();
  }

  /** The same across asyncAfter: the tool's end and the scope being told are two transactions. */
  @Test
  public void aSubProcessToolsLocalResultReachesTheAgentAcrossAsyncAfter() throws IOException {
    askAPersonAndAnswer(ASK_A_PERSON.replace("<subProcess id='fragen' name='Fragen'>",
        "<subProcess id='fragen' name='Fragen' camunda:asyncAfter='true'>"));

    assertThat(lastUserMessage(requestBodies.get(2))).contains("\"antwort\":\"ja\"");
  }

  /** A sub process tool that holds its result in its own scope and does not wait. */
  protected static final String SUM_IN_A_SUB_PROCESS =
      "      <subProcess id='summieren' name='Summieren'><extensionElements><camunda:properties>"
      + "<camunda:property name='adHocResultVariables' value='summe' /></camunda:properties>"
      + "<camunda:inputOutput>"
      + "<camunda:inputParameter name='summe'>${null}</camunda:inputParameter>"
      + "</camunda:inputOutput></extensionElements>"
      + "<startEvent id='ss' /><sequenceFlow id='ss1' sourceRef='ss' targetRef='addieren' />"
      + "<serviceTask id='addieren' camunda:expression='${1200}' camunda:resultVariable='summe' />"
      + "<sequenceFlow id='ss2' sourceRef='addieren' targetRef='se' />"
      + "<endEvent id='se' /></subProcess>";

  /**
   * It ends within the call that started it, and the tool result, the one report the agent gets,
   * carries the value (CIB7-2215).
   */
  @Test
  public void aSubProcessToolsLocalResultReachesTheAgentWithinTheCall() throws IOException {
    script.add(toolCall("summieren", "{}"));
    script.add(answer("Fertig."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Summiere.</camunda:inputParameter>", "",
        "stub-key", SUM_IN_A_SUB_PROCESS), Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(requestBodies).hasSize(2);
    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .contains("\"summe\":1200");
    assertThat(lastUserMessage(requestBodies.get(1)))
        .as("the state block of the next step does not report it again")
        .contains("\"finishedSinceLastTurn\":[]");
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("summe").list())
        .as("the sum stays the sub process's own: none reaches the process")
        .isNotEmpty()
        .allSatisfy(v -> assertThat(v.getActivityInstanceId()).isNotEqualTo(pi.getId()));
    assertThat(alive(pi)).isFalse();
  }

  /** A tool with an input and an output parameter of one name. */
  protected static final String SCORE_HANDED_OUT =
      "      <userTask id='bewerten' name='Bewerten'><extensionElements><camunda:inputOutput>"
      + "<camunda:inputParameter name='score'>${0}</camunda:inputParameter>"
      + "<camunda:outputParameter name='score'>${score * 10}</camunda:outputParameter>"
      + "</camunda:inputOutput></extensionElements></userTask>";

  /**
   * The agent is told what the output parameter handed out, not the local value from before it
   * (CIB7-2215).
   */
  @Test
  public void aToolIsReportedWithWhatItsOutputParameterHandsOut() throws IOException {
    script.add(toolCall("bewerten", "{}"));
    script.add(answer("Gefragt."));
    script.add(answer("Danke."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Bewerte.</camunda:inputParameter>", "",
        "stub-key", SCORE_HANDED_OUT), Collections.<String, Object>emptyMap());
    runWaitingTurn();
    engine.getTaskService().complete(
        engine.getTaskService().createTaskQuery().taskName("Bewerten").singleResult().getId(),
        Collections.<String, Object>singletonMap("score", 7));
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertThat(requestBodies).hasSize(3);
    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"bewerten\"")
        .contains("\"score\":70");
  }

  /**
   * A chain that goes on after the sub process tool, along an inner flow, and writes its result
   * again: the agent is told the newer value, not the one carried out of the sub process.
   */
  @Test
  public void aLaterWriteInTheChainWinsOverTheCarriedValue() throws IOException {
    askAPersonAndAnswer(ASK_A_PERSON
        + "      <sequenceFlow id='weiter' sourceRef='fragen' targetRef='korrigieren' />"
        + "      <serviceTask id='korrigieren' name='Korrigieren'"
        + " camunda:expression=\"${'korrigiert'}\" camunda:resultVariable='antwort' />");

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"endedAt\":\"korrigieren\"")
        .contains("\"antwort\":\"korrigiert\"");
  }

  /**
   * A chain whose first activity is the tool and whose sub process, further along an inner flow,
   * holds the declared result in its own scope (CIB7-2215, review F3).
   */
  protected static String chainIntoASubProcess(String inside) {
    return "      <serviceTask id='anstossen' name='Anstossen' camunda:expression='${true}'>"
        + "<extensionElements><camunda:properties>"
        + "<camunda:property name='adHocResultVariables' value='antwort' /></camunda:properties>"
        + "</extensionElements></serviceTask>"
        + "      <sequenceFlow id='weiter' sourceRef='anstossen' targetRef='fragen' />"
        + "      <subProcess id='fragen' name='Fragen'><extensionElements><camunda:inputOutput>"
        + "<camunda:inputParameter name='antwort'>${null}</camunda:inputParameter>"
        + "</camunda:inputOutput></extensionElements>"
        + "<startEvent id='fs' /><sequenceFlow id='fs1' sourceRef='fs' targetRef='innen' />" + inside
        + "<sequenceFlow id='fs2' sourceRef='innen' targetRef='fe' /><endEvent id='fe' /></subProcess>";
  }

  @Test
  public void aSubProcessFurtherAlongTheChainCarriesItsResult() throws IOException {
    script.add(toolCall("anstossen", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Danke."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Frag nach.</camunda:inputParameter>", "",
        "stub-key", chainIntoASubProcess("<userTask id='innen' name='Person' />")),
        Collections.<String, Object>emptyMap());
    runWaitingTurn();
    engine.getTaskService().complete(
        engine.getTaskService().createTaskQuery().taskName("Person").singleResult().getId(),
        Collections.<String, Object>singletonMap("antwort", "ja"));
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"anstossen\"")
        .contains("\"endedAt\":\"fragen\"")
        .contains("\"antwort\":\"ja\"");
  }

  /** The same chain without a wait: it ends within the call, and the tool result has the value. */
  @Test
  public void aSubProcessFurtherAlongTheChainCarriesItsResultWithinTheCall() throws IOException {
    script.add(toolCall("anstossen", "{}"));
    script.add(answer("Fertig."));
    start(connectorModel("",
        "<camunda:inputParameter name='message'>Frag nach.</camunda:inputParameter>", "",
        "stub-key", chainIntoASubProcess("<serviceTask id='innen'"
            + " camunda:expression=\"${'ja'}\" camunda:resultVariable='antwort' />")),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .contains("\"antwort\":\"ja\"");
  }

  /**
   * A tool cancelled before it ends carries nothing out: deleting the instance, even with custom
   * listeners skipped, writes no carried results onto an execution that goes in the same breath
   * (CIB7-2215, review F5).
   */
  @Test
  public void aCancelledToolCarriesNothingOut() throws IOException {
    script.add(toolCall("fragen", "{}"));
    script.add(answer("Gefragt."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Frag nach.</camunda:inputParameter>", "",
        "stub-key", ASK_A_PERSON), Collections.<String, Object>emptyMap());
    runWaitingTurn();
    assertThat(engine.getTaskService().createTaskQuery().taskName("Person").count()).isOne();

    engine.getRuntimeService().deleteProcessInstance(pi.getId(), "abgebrochen", true);

    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("adHocAgentCarriedResults").count())
        .as("no carried results were written while the tool was cancelled").isZero();
  }

  /** The agent asks, a person answers into the sub process, and the agent is asked again. */
  protected ProcessInstance askAPersonAndAnswer(String tool) {
    script.add(toolCall("fragen", "{}"));
    script.add(answer("Gefragt."));
    script.add(answer("Danke."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Frag nach.</camunda:inputParameter>", "",
        "stub-key", tool), Collections.<String, Object>emptyMap());
    runWaitingTurn();
    engine.getTaskService().complete(
        engine.getTaskService().createTaskQuery().taskName("Person").singleResult().getId(),
        Collections.<String, Object>singletonMap("antwort", "ja"));
    TurnSteps.runToTheEnd(engine, pi.getId());
    assertThat(requestBodies).hasSize(3);
    return pi;
  }

  /**
   * A tool whose flow goes on along an inner flow is waiting while that flow waits, and is reported
   * when the flow ends: under the activity the agent called, with the activity it ended at.
   */
  @Test
  public void aChainWaitsUntilItsFlowEndsAndIsReportedUnderTheActivityTheAgentCalled()
      throws IOException {
    script.add(toolCall("anfragen", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Frag an.</camunda:inputParameter>", "",
        "stub-key",
        "      <serviceTask id='anfragen' name='Anfragen' camunda:expression='${\"gesendet\"}'"
        + " camunda:resultVariable='status' />"
        + "      <sequenceFlow id='weiter' sourceRef='anfragen' targetRef='warten' />"
        + "      <userTask id='warten' name='Warten' />"),
        Collections.<String, Object>emptyMap());
    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1))).as("the call, while its flow waits")
        .contains("\"status\":\"waiting\"");
    assertThat(lastUserMessage(requestBodies.get(1)))
        .contains("\"stillRunning\":[\"anfragen\"]");

    Task warten = engine.getTaskService().createTaskQuery()
        .processInstanceId(pi.getId()).taskDefinitionKey("warten").singleResult();
    engine.getTaskService().complete(warten.getId());
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"anfragen\"")
        .contains("\"endedAt\":\"warten\"")
        .contains("\"status\":\"gesendet\"");
    assertThat(alive(pi)).isFalse();
  }

  /** Ends the waiting task 'pruefen' through the task service with the BPMN error ABGELEHNT. */
  public static class EndsPruefenWithAnError implements JavaDelegate {
    @Override
    public void execute(DelegateExecution execution) {
      TaskService tasks = execution.getProcessEngineServices().getTaskService();
      tasks.handleBpmnError(tasks.createTaskQuery().taskDefinitionKey("pruefen").singleResult()
          .getId(), "ABGELEHNT");
    }
  }

  /** Ends the locked external task of {@code buchen} with a BPMN error, as its worker. */
  public static class EndsBuchenWithAnError implements JavaDelegate {
    @Override
    public void execute(DelegateExecution execution) {
      org.cibseven.bpm.engine.ExternalTaskService tasks =
          execution.getProcessEngineServices().getExternalTaskService();
      tasks.handleBpmnError(tasks.createExternalTaskQuery().activityId("buchen").singleResult()
          .getId(), "worker", "KEIN_BESTAND");
    }
  }

  /** Waits, and takes its outgoing flow when signalled. */
  public static class LeavesWhenSignalled implements SignallableActivityBehavior {
    @Override
    public void execute(ActivityExecution execution) {
      // waits for the signal
    }

    @Override
    public void signal(ActivityExecution execution, String signalEvent, Object signalData) {
      new org.cibseven.bpm.engine.impl.bpmn.behavior.BpmnActivityBehavior()
          .performDefaultOutgoingBehavior(execution);
    }
  }

  /** Signals the tool {@code warten} and catches the engine's failure of that signal. */
  public static class SignalsWartenAndSwallows implements JavaDelegate {
    static final AtomicReference<Boolean> swallowed = new AtomicReference<Boolean>(false);

    @Override
    public void execute(DelegateExecution execution) {
      org.cibseven.bpm.engine.RuntimeService runtime =
          execution.getProcessEngineServices().getRuntimeService();
      try {
        runtime.signal(runtime.createExecutionQuery().activityId("warten").singleResult()
            .getId());
      } catch (org.cibseven.bpm.engine.ProcessEngineException expected) {
        swallowed.set(true);
      }
    }
  }

  /** Waits, and throws a BPMN error when signalled. */
  public static class ThrowsWhenSignalled implements SignallableActivityBehavior {
    @Override
    public void execute(ActivityExecution execution) {
      // waits for the signal
    }

    @Override
    public void signal(ActivityExecution execution, String signalEvent, Object signalData) {
      throw new BpmnError("SIGNALISIERT");
    }
  }

  /** A task listener that throws a BPMN error, whatever its event. */
  public static class ThrowsOnTaskEvent implements TaskListener {
    @Override
    public void notify(DelegateTask task) {
      throw new BpmnError("VERWORFEN");
    }
  }

  /** Throws the BPMN error whose code its field {@code code} names, with {@code message} if set. */
  public static class ThrowsTheCode implements JavaDelegate {
    private Expression code;
    private Expression message;

    public void setCode(Expression code) {
      this.code = code;
    }

    public void setMessage(Expression message) {
      this.message = message;
    }

    @Override
    public void execute(DelegateExecution execution) {
      String thrown = String.valueOf(code.getValue(execution));
      throw (message == null) ? new BpmnError(thrown)
          : new BpmnError(thrown, String.valueOf(message.getValue(execution)));
    }
  }

  /** Throws a BPMN error until the variable {@code versuch} is set, then completes. */
  public static class ThrowsOnTheFirstAttempt implements JavaDelegate {
    @Override
    public void execute(DelegateExecution execution) {
      if (execution.getVariable("versuch") == null) {
        throw new BpmnError("ERSTER_VERSUCH");
      }
    }
  }

  /**
   * A subclass of the exception a boundary error event names: what is thrown, not what is caught.
   */
  public static class LagerGesperrt extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public LagerGesperrt() {
      super("Lager gesperrt");
    }
  }

  /** Throws a Java exception, which a boundary error event may name by a class it extends. */
  public static class ThrowsAnIllegalState implements JavaDelegate {
    @Override
    public void execute(DelegateExecution execution) {
      throw new LagerGesperrt();
    }
  }

  /** A tool that throws {@code code}, the boundary event {@code catching} on it, and its path. */
  protected static String failingTool(String code, String catching) {
    return "      <serviceTask id='buchen' name='Buchen' camunda:class='"
        + ThrowsTheCode.class.getName() + "'><extensionElements>"
        + "<camunda:field name='code' stringValue='" + code + "' /></extensionElements>"
        + "</serviceTask>"
        + "      <boundaryEvent id='fachfehler' attachedToRef='buchen'>" + catching
        + "</boundaryEvent>"
        + "      <sequenceFlow id='e1' sourceRef='fachfehler' targetRef='fehlerMerken' />"
        + "      <serviceTask id='fehlerMerken' name='Fehler merken'"
        + " camunda:expression=\"${'kein Bestand'}\" camunda:resultVariable='fehler' />";
  }

  /**
   * As {@link #startWith(String)}, with {@code declarations} before the process: messages,
   * signals.
   */
  protected ProcessInstance startWith(String children, String declarations) {
    return start(connectorModel("",
        "<camunda:inputParameter name='message'>Erledige das.</camunda:inputParameter>", "",
        "stub-key", children).replace("  <process id='agenticTurn'",
            declarations + "  <process id='agenticTurn'"),
        Collections.<String, Object>emptyMap());
  }

  /** The state blocks of every request after the first, one after the other. */
  protected String laterStateBlocks() {
    return requestBodies.subList(1, requestBodies.size()).stream()
        .map(body -> {
          try {
            return lastUserMessage(body);
          } catch (IOException e) {
            throw new IllegalStateException(e);
          }
        })
        .collect(Collectors.joining("\n"));
  }

  /**
   * B11: a tool whose BPMN error is caught on its boundary, and whose error path runs to its end
   * within the call, is not reported as finished: the tool result names the error's code and the
   * boundary event (CIB7-2166). The code is in the structured field only, not in the note's text.
   */
  @Test
  public void aToolEndedByABpmnErrorWithinItsCallIsReportedWithTheErrorsCode() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Kein Bestand."));
    startWith(failingTool("KEIN_BESTAND", "<errorEventDefinition errorRef='KEIN_BESTAND' />"));

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"interrupted\"")
        .contains("\"interruptedBy\":[{")
        .contains("\"boundaryEvent\":\"fachfehler\"")
        .contains("\"eventType\":\"error\"")
        .contains("\"errorCode\":\"KEIN_BESTAND\"")
        .contains("\"attachedTo\":\"buchen\"")
        .contains("\"endedAt\":\"fehlerMerken\"")
        .contains("'buchen' did not complete")
        .contains("whose code is in interruptedBy[0].errorCode")
        .doesNotContain("'KEIN_BESTAND'")
        .doesNotContain("\"status\":\"finished\"");
  }

  /**
   * A boundary event that catches every error is told the code that was thrown, which the model
   * names nowhere, without an errorCodeVariable (CIB7-2166).
   */
  @Test
  public void aCatchAllBoundaryEventReportsTheCodeThatWasThrown() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gescheitert."));
    startWith(failingTool("GESPERRT", "<errorEventDefinition />"));

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"interrupted\"")
        .contains("\"errorCode\":\"GESPERRT\"");
  }

  /**
   * A boundary error event that continues asynchronously still reports the code: it is taken as
   * the error cancels the tool, in the command that caught it, not as the event starts in a job.
   */
  @Test
  public void anAsynchronousBoundaryErrorEventStillReportsTheCode() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    startWith(failingTool("GESPERRT", "<errorEventDefinition />")
        .replace("<boundaryEvent id='fachfehler'",
            "<boundaryEvent id='fachfehler' camunda:asyncBefore='true'"));

    // Runs the boundary event's job too, and the turn its path's end brings.
    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .as("within the call, the event waits for its job: the tool is interrupted and waits")
        .contains("\"status\":\"waiting\"")
        .contains("\"interruptedBy\":[{\"boundaryEvent\":\"fachfehler\",\"eventType\":\"error\","
            + "\"errorCode\":\"GESPERRT\",\"attachedTo\":\"buchen\"}]");
    assertThat(laterStateBlocks())
        .contains("\"status\":\"interrupted\"")
        .contains("\"errorCode\":\"GESPERRT\"")
        .contains("\"endedAt\":\"fehlerMerken\"");
  }

  /**
   * The modeller's errorCodeVariable and errorMessageVariable still get the code and the message:
   * the agent's own definition takes them over with everything else the engine's had.
   */
  @Test
  public void theModellersErrorVariablesStillGetTheCodeAndTheMessage() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith(failingTool("GESPERRT",
        "<errorEventDefinition camunda:errorCodeVariable='grund'"
            + " camunda:errorMessageVariable='meldung' />")
        .replace("</extensionElements>",
            "<camunda:field name='message' stringValue='Lager gesperrt' /></extensionElements>")
        .replace("<serviceTask id='fehlerMerken' name='Fehler merken'",
            "<userTask id='fehlerMerken' name='Fehler merken'")
        .replace(" camunda:expression=\"${'kein Bestand'}\" camunda:resultVariable='fehler' />",
            " />"));

    runWaitingTurn();

    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "grund")).isEqualTo("GESPERRT");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "meldung"))
        .isEqualTo("Lager gesperrt");
    assertThat(toolResults(requestBodies.get(1)))
        .as("the error path waits for a person, so the tool still runs, interrupted")
        .contains("\"status\":\"waiting\"")
        .contains("\"interruptedBy\":[{")
        .contains("\"errorCode\":\"GESPERRT\"")
        .contains("'buchen' did not complete")
        .contains("Its path still runs. You will get another turn when it finishes.");
  }

  /**
   * A Java exception a boundary error event names by a class it extends: the code is the class the
   * model names, the class thrown is reported beside it, and the note does not call it a BPMN
   * error.
   */
  @Test
  public void aJavaExceptionMappedToAnErrorReportsItsClassAsTheCode() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gescheitert."));
    startWith(failingTool("unused",
        "<errorEventDefinition errorRef='java.lang.IllegalStateException' />")
        .replace(ThrowsTheCode.class.getName(), ThrowsAnIllegalState.class.getName())
        .replace("<extensionElements><camunda:field name='code' stringValue='unused' />"
            + "</extensionElements>", ""));

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"interrupted\"")
        .contains("\"errorCode\":\"java.lang.IllegalStateException\"")
        .contains("\"exceptionClass\":\"" + LagerGesperrt.class.getName() + "\"")
        .contains("with a Java exception the process model maps to a BPMN error")
        .doesNotContain("with a BPMN error,");
  }

  /** A code is process data: a long one is cut to the length of a name, and says so. */
  @Test
  public void aLongErrorCodeIsCut() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gescheitert."));
    String code = String.join("", Collections.nCopies(300, "X"));
    startWith(failingTool(code, "<errorEventDefinition />"));

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("truncated, 300 characters total")
        .doesNotContain(code);
  }

  /** A tool that completes is reported as before: finished, with no word of an interruption. */
  @Test
  public void aToolThatCompletesIsStillReportedAsFinished() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gebucht."));
    startWith("      <serviceTask id='buchen' name='Buchen' camunda:expression='${true}' />"
        + "      <boundaryEvent id='fachfehler' attachedToRef='buchen'>"
        + "<errorEventDefinition /></boundaryEvent>");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .doesNotContain("interrupted");
  }

  /**
   * An error path that leads back to the activity it interrupted, which then completes: the
   * interruption no longer says how the performance ended, so none is reported.
   */
  @Test
  public void anErrorPathBackToTheActivityItInterruptedIsForgotten() throws IOException {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Gebucht."));
    ProcessInstance pi = startWith(
        "      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='buchen' />"
        + "      <serviceTask id='buchen' name='Buchen' camunda:class='"
        + ThrowsOnTheFirstAttempt.class.getName() + "' />"
        + "      <boundaryEvent id='fachfehler' attachedToRef='buchen'>"
        + "<errorEventDefinition /></boundaryEvent>"
        + "      <sequenceFlow id='e1' sourceRef='fachfehler' targetRef='merken' />"
        + "      <serviceTask id='merken' name='Merken' camunda:expression='${1}'"
        + " camunda:resultVariable='versuch' />"
        + "      <sequenceFlow id='e2' sourceRef='merken' targetRef='buchen' />");

    runWaitingTurn();

    assertThat(engine.getHistoryService().createHistoricActivityInstanceQuery()
        .processInstanceId(pi.getId()).activityId("merken").count())
        .as("the error path ran once").isOne();
    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .contains("\"endedAt\":\"buchen\"")
        .doesNotContain("interrupted");
  }

  /**
   * An error path that leads back to an activity before the one it interrupted, and from there to
   * a normal end without completing that one again: the error was never repaired, so it is still
   * reported, as an interruption of the chain. Only a later completion of the
   * interrupted activity itself forgets it.
   */
  @Test
  public void anErrorPathBackToAnEarlierActivityStillReportsTheUnrepairedError()
      throws IOException {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Erledigt."));
    ProcessInstance pi = startWith(
        "      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='pruefen' />"
        + "      <serviceTask id='pruefen' name='Pruefen' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e1' sourceRef='pruefen' targetRef='weiche' />"
        + "      <exclusiveGateway id='weiche' default='e3' />"
        + "      <sequenceFlow id='e2' sourceRef='weiche' targetRef='buchen'>"
        + "<conditionExpression>${execution.getVariable('nochmal') == null}</conditionExpression>"
        + "</sequenceFlow>"
        + "      <sequenceFlow id='e3' sourceRef='weiche' targetRef='fertig' />"
        + "      <serviceTask id='fertig' name='Fertig' camunda:expression='${true}' />"
        + "      <serviceTask id='buchen' name='Buchen' camunda:class='"
        + ThrowsTheCode.class.getName() + "'><extensionElements>"
        + "<camunda:field name='code' stringValue='GESPERRT' /></extensionElements></serviceTask>"
        + "      <boundaryEvent id='fachfehler' attachedToRef='buchen'>"
        + "<errorEventDefinition /></boundaryEvent>"
        + "      <sequenceFlow id='e4' sourceRef='fachfehler' targetRef='merken' />"
        + "      <serviceTask id='merken' name='Merken' camunda:expression='${1}'"
        + " camunda:resultVariable='nochmal' />"
        + "      <sequenceFlow id='e5' sourceRef='merken' targetRef='pruefen' />");

    runWaitingTurn();

    assertThat(engine.getHistoryService().createHistoricActivityInstanceQuery()
        .processInstanceId(pi.getId()).activityId("merken").count())
        .as("the error path ran once").isOne();
    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .contains("\"endedAt\":\"fertig\"")
        .contains("\"attachedTo\":\"buchen\"")
        .contains("\"errorCode\":\"GESPERRT\"")
        .contains("'anfang' ran; its flow was then interrupted at 'buchen'")
        .doesNotContain("\"status\":\"interrupted\"");
  }

  /**
   * An error path that leads back to the activity it interrupted through a person: while the retry
   * waits, the interruption is still reported, since nothing has repaired it yet; once the activity
   * completes, it is forgotten.
   */
  @Test
  public void anInterruptionStaysUntilTheRetryCompletes() throws IOException {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Warte auf die Nachfrage."));
    script.add(answer("Gebucht."));
    ProcessInstance pi = startWith(
        "      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='buchen' />"
        + "      <serviceTask id='buchen' name='Buchen' camunda:class='"
        + ThrowsOnTheFirstAttempt.class.getName() + "' />"
        + "      <boundaryEvent id='fachfehler' attachedToRef='buchen'>"
        + "<errorEventDefinition /></boundaryEvent>"
        + "      <sequenceFlow id='e1' sourceRef='fachfehler' targetRef='nachfragen' />"
        + "      <userTask id='nachfragen' name='Nachfragen' />"
        + "      <sequenceFlow id='e2' sourceRef='nachfragen' targetRef='buchen' />");
    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .as("the retry waits for a person: the interruption is not repaired yet")
        .contains("\"status\":\"waiting\"")
        .contains("\"interruptedBy\":[{")
        .contains("\"attachedTo\":\"buchen\"");

    engine.getTaskService().complete(engine.getTaskService().createTaskQuery()
        .processInstanceId(pi.getId()).taskDefinitionKey("nachfragen").singleResult().getId(),
        Collections.<String, Object>singletonMap("versuch", 2));
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"anfang\"")
        .contains("\"endedAt\":\"buchen\"")
        .doesNotContain("interrupted");
  }

  /**
   * An error on an activity further along the tool's chain, whose path ends within the call: the
   * tool ran, so its result says finished, and says where its flow was interrupted and by which
   * error.
   */
  @Test
  public void anErrorFurtherAlongTheChainWithinTheCallKeepsTheToolFinished() throws IOException {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Kein Bestand."));
    startWith("      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='buchen' />"
        + failingTool("KEIN_BESTAND", "<errorEventDefinition />"));

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .contains("\"attachedTo\":\"buchen\"")
        .contains("\"errorCode\":\"KEIN_BESTAND\"")
        .contains("\"endedAt\":\"fehlerMerken\"")
        .contains("'anfang' ran; its flow was then interrupted at 'buchen'")
        .doesNotContain("did not complete");
  }

  /** A multi-instance tool whose instances throw: the error is reported on the tool. */
  @Test
  public void aMultiInstanceToolEndedByABpmnErrorIsReportedOnTheTool() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Kein Bestand."));
    startWith(failingTool("KEIN_BESTAND", "<errorEventDefinition />").replace(
        "</extensionElements></serviceTask>",
        "</extensionElements><multiInstanceLoopCharacteristics><loopCardinality>2"
            + "</loopCardinality></multiInstanceLoopCharacteristics></serviceTask>"));

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"interrupted\"")
        .contains("\"attachedTo\":\"buchen\"")
        .contains("\"errorCode\":\"KEIN_BESTAND\"")
        .as("the tool, not its multi-instance body; the activity instance id still names the body")
        .doesNotContain("\"attachedTo\":\"buchen#multiInstanceBody\"");
  }

  /** An escalation thrown after the tool waited: reported in the state block of a later turn. */
  @Test
  public void anEscalationAfterAWaitIsReportedInALaterStateBlock() throws IOException {
    script.add(toolCall("pruefen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Zu teuer."));
    ProcessInstance pi = startWith(ESCALATING_TOOL.replace(
        "<sequenceFlow id='ps1' sourceRef='ps' targetRef='melden' />",
        "<sequenceFlow id='ps0' sourceRef='ps' targetRef='frage' /><userTask id='frage' />"
            + "<sequenceFlow id='ps1' sourceRef='frage' targetRef='melden' />"), ESCALATION);
    runWaitingTurn();
    assertThat(toolResults(requestBodies.get(1))).contains("\"status\":\"waiting\"");

    engine.getTaskService().complete(engine.getTaskService().createTaskQuery()
        .processInstanceId(pi.getId()).taskDefinitionKey("frage").singleResult().getId());
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"pruefen\"")
        .contains("\"status\":\"interrupted\"")
        .contains("\"eventType\":\"escalation\"")
        .contains("\"boundaryEvent\":\"zuTeuer\"");
  }

  /**
   * An interrupting boundary event that is no error event and continues asynchronously: within the
   * call, its activity is cancelled and the event waits for its job; the call result already says
   * which event interrupted the tool, not only that it still runs.
   */
  @Test
  public void anAsynchronousEscalationEventIsReportedWithinTheCall() throws IOException {
    script.add(toolCall("pruefen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Zu teuer."));
    startWith(ESCALATING_TOOL.replace("<boundaryEvent id='zuTeuer'",
        "<boundaryEvent id='zuTeuer' camunda:asyncBefore='true'"), ESCALATION);

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"waiting\"")
        .contains("\"interruptedBy\":[{")
        .contains("\"boundaryEvent\":\"zuTeuer\"")
        .contains("\"eventType\":\"escalation\"");
  }

  /**
   * B11 with its error declared as the agentic suite models it, {@code <error id errorCode>}, and
   * caught on the tool's boundary, whose path ends within the call (CIB7-2166). The suite throws it
   * from a Groovy script task; this module has no script engine on its test classpath, so a
   * delegate throws it here. The script task itself is left to the run on the distribution.
   */
  @Test
  public void b11WithItsDeclaredError() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(toolCall("completeScope", "{}"));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith(
        failingTool("KEIN_BESTAND", "<errorEventDefinition errorRef='errKeinBestand' />"),
        "  <error id='errKeinBestand' errorCode='KEIN_BESTAND' />");

    runWaitingTurn();

    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("fehler").singleResult().getValue())
        .as("the error path on the boundary ran").isEqualTo("kein Bestand");
    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"interrupted\"")
        .contains("\"errorCode\":\"KEIN_BESTAND\"")
        .contains("\"boundaryEvent\":\"fachfehler\"")
        .contains("\"endedAt\":\"fehlerMerken\"");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A non-interrupting boundary event inside the scope never reaches the recorder: the engine
   * refuses the deployment (CIB7-1967), so nothing beside a tool can be taken for its end.
   */
  @Test
  public void aNonInterruptingBoundaryEventOnAToolIsRefused() {
    assertThatThrownBy(() -> startWith("      <userTask id='freigabe' name='Freigabe' />"
        + "      <boundaryEvent id='erinnern' attachedToRef='freigabe' cancelActivity='false'>"
        + "<timerEventDefinition><timeDuration>PT1H</timeDuration></timerEventDefinition>"
        + "</boundaryEvent>"))
        .hasMessageContaining("erinnern");
  }

  /**
   * A timer on an activity further along the tool's chain interrupts the chain, not
   * the tool, which ran: its results stand, and the model is not told its work is undone.
   */
  @Test
  public void aTimerFurtherAlongTheChainDoesNotUndoTheToolThatRan() throws IOException {
    script.add(toolCall("anfragen", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Keine Antwort."));
    startWith(CHAIN
        + "      <boundaryEvent id='zuLange' attachedToRef='warten'><timerEventDefinition>"
        + "<timeDuration>PT1H</timeDuration></timerEventDefinition></boundaryEvent>");

    // The turn's steps run every job there is, the boundary timer among them.
    runWaitingTurn();

    assertThat(laterStateBlocks())
        .contains("\"activityId\":\"anfragen\"")
        .contains("\"status\":\"gesendet\"")
        .contains("\"attachedTo\":\"warten\"")
        .contains("\"eventType\":\"timer\"")
        .contains("'anfragen' ran; its flow was then interrupted at 'warten'")
        .doesNotContain("did not complete")
        .doesNotContain("\"status\":\"interrupted\"");
  }

  /**
   * B12: a waiting tool ended by the timer on its boundary is reported in a later state block as
   * interrupted by that timer, and still says where its flow ended (CIB7-2147, CIB7-2166).
   */
  @Test
  public void aToolEndedByItsTimerIsReportedAsInterruptedByIt() throws IOException {
    String later = interruptAWaitingTool(
        "<timerEventDefinition><timeDuration>PT1H</timeDuration></timerEventDefinition>", "",
        pi -> { });

    assertThat(later)
        .contains("\"status\":\"interrupted\"")
        .contains("\"eventType\":\"timer\"")
        .contains("\"endedAt\":\"zuLange\"");
  }

  @Test
  public void aToolEndedByAMessageIsReportedAsInterruptedByIt() throws IOException {
    String later = interruptAWaitingTool("<messageEventDefinition messageRef='abbruchMsg' />",
        "  <message id='abbruchMsg' name='abbruch' />",
        pi -> engine.getRuntimeService().correlateMessage("abbruch"));

    assertThat(later).contains("\"status\":\"interrupted\"").contains("\"eventType\":\"message\"");
  }

  @Test
  public void aToolEndedByASignalIsReportedAsInterruptedByIt() throws IOException {
    String later = interruptAWaitingTool("<signalEventDefinition signalRef='stoppSig' />",
        "  <signal id='stoppSig' name='stopp' />",
        pi -> engine.getRuntimeService().signalEventReceived("stopp"));

    assertThat(later).contains("\"status\":\"interrupted\"").contains("\"eventType\":\"signal\"");
  }

  @Test
  public void aToolEndedByAConditionIsReportedAsInterruptedByIt() throws IOException {
    String later = interruptAWaitingTool("<conditionalEventDefinition><condition>"
        + "${execution.getVariable('abbrechen') == true}</condition></conditionalEventDefinition>",
        "", pi -> engine.getRuntimeService().setVariable(pi.getId(), "abbrechen", true));

    assertThat(later)
        .contains("\"status\":\"interrupted\"").contains("\"eventType\":\"conditional\"");
  }

  /**
   * The tool {@code freigabe} waits for a person, with the interrupting boundary event
   * {@code zuLange} of {@code definition} on it; {@code trigger} fires it after the first turn,
   * unless it is a timer the turn's steps already ran. The state blocks after the first request,
   * which say freigabe ended by it.
   */
  protected String interruptAWaitingTool(String definition, String declarations,
      Consumer<ProcessInstance> trigger) throws IOException {
    script.add(toolCall("freigabe", "{}"));
    script.add(answer("Warte auf die Freigabe."));
    script.add(answer("Die Freigabe kam nicht."));
    ProcessInstance pi = startWith("      <userTask id='freigabe' name='Freigabe' />"
        + "      <boundaryEvent id='zuLange' attachedToRef='freigabe'>" + definition
        + "</boundaryEvent>", declarations);
    runWaitingTurn();
    trigger.accept(pi);
    if (engine.getManagementService().createJobQuery().count() > 0) {
      runWaitingTurn();
    }

    // A timer's job may run between the steps of the first turn, which then reports it itself.
    assertThat(requestBodies).hasSizeGreaterThan(1);
    String later = laterStateBlocks();
    assertThat(later)
        .contains("\"activityId\":\"freigabe\"")
        .contains("\"boundaryEvent\":\"zuLange\"")
        .contains("\"attachedTo\":\"freigabe\"")
        .contains("'freigabe' did not complete");
    return later;
  }

  /** A sub process tool throwing an escalation, caught by an interrupting event on its boundary. */
  protected static final String ESCALATING_TOOL = "      <subProcess id='pruefen' name='Pruefen'>"
      + "<startEvent id='ps' /><sequenceFlow id='ps1' sourceRef='ps' targetRef='melden' />"
      + "<intermediateThrowEvent id='melden'><escalationEventDefinition escalationRef='esc' />"
      + "</intermediateThrowEvent>"
      + "<sequenceFlow id='ps2' sourceRef='melden' targetRef='pe' /><endEvent id='pe' />"
      + "</subProcess>"
      + "      <boundaryEvent id='zuTeuer' attachedToRef='pruefen' cancelActivity='true'>"
      + "<escalationEventDefinition escalationRef='esc' /></boundaryEvent>";

  protected static final String ESCALATION = "  <escalation id='esc' escalationCode='ZU_TEUER' />";

  /** An escalation thrown inside a sub process tool and caught on its boundary, within the call. */
  @Test
  public void aToolEndedByAnEscalationIsReportedAsInterruptedByIt() throws IOException {
    script.add(toolCall("pruefen", "{}"));
    script.add(answer("Zu teuer."));
    startWith(ESCALATING_TOOL, ESCALATION);

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"interrupted\"")
        .contains("\"boundaryEvent\":\"zuTeuer\"")
        .contains("\"eventType\":\"escalation\"");
  }

  /** A multi-instance tool's boundary event is reported on the tool, not on its body. */
  protected static final String TWO_APPROVALS = "      <userTask id='freigabe' name='Freigabe'>"
      + "<multiInstanceLoopCharacteristics><loopCardinality>2</loopCardinality>"
      + "</multiInstanceLoopCharacteristics></userTask>";

  @Test
  public void aMultiInstanceToolEndedByItsTimerIsReportedOnTheTool() throws IOException {
    script.add(toolCall("freigabe", "{}"));
    script.add(answer("Warte auf die Freigaben."));
    script.add(answer("Die Freigaben kamen nicht."));
    startWith(TWO_APPROVALS
        + "      <boundaryEvent id='zuLange' attachedToRef='freigabe'><timerEventDefinition>"
        + "<timeDuration>PT1H</timeDuration></timerEventDefinition></boundaryEvent>");

    runWaitingTurn();

    assertThat(laterStateBlocks())
        .contains("\"activityId\":\"freigabe\"")
        .contains("\"status\":\"interrupted\"")
        .contains("\"attachedTo\":\"freigabe\"")
        .doesNotContain("multiInstanceBody");
  }

  /**
   * A tool's error whose path is interrupted again, by the timeout of a task on that path: both
   * interruptions are reported, the tool's own error with its code first, and the tool did not
   * complete. One slot would keep only the timeout and call the tool done.
   */
  @Test
  public void aSecondInterruptionOnTheErrorPathKeepsTheToolsError() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Warte auf die Nachfrage."));
    script.add(answer("Keine Antwort."));
    startWith(failingTool("KEIN_BESTAND", "<errorEventDefinition />")
        .replace("<serviceTask id='fehlerMerken' name='Fehler merken'"
            + " camunda:expression=\"${'kein Bestand'}\" camunda:resultVariable='fehler' />",
            "<userTask id='fehlerMerken' name='Fehler merken' />"
            + "<boundaryEvent id='zuLange' attachedToRef='fehlerMerken'><timerEventDefinition>"
            + "<timeDuration>PT1H</timeDuration></timerEventDefinition></boundaryEvent>"));

    // The turn's steps run every job there is, the boundary timer among them.
    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .as("within the call, the error path waits for a person")
        .contains("\"status\":\"waiting\"")
        .contains("\"interruptedBy\":[{\"boundaryEvent\":\"fachfehler\"");
    String later = laterStateBlocks();
    assertThat(later)
        .contains("\"status\":\"interrupted\"")
        .contains("\"interruptedBy\":[{\"boundaryEvent\":\"fachfehler\",\"eventType\":\"error\","
            + "\"errorCode\":\"KEIN_BESTAND\",\"attachedTo\":\"buchen\"},"
            + "{\"boundaryEvent\":\"zuLange\",\"eventType\":\"timer\","
            + "\"attachedTo\":\"fehlerMerken\"}]")
        .contains("'buchen' did not complete")
        .contains("whose code is in interruptedBy[0].errorCode");
  }

  /**
   * Another activity with a boundary event of its own completes on the tool's error path: that
   * repairs nothing of the tool's error, which stays.
   */
  @Test
  public void anotherActivityCompletingOnTheErrorPathKeepsTheToolsError() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Kein Bestand."));
    startWith(failingTool("KEIN_BESTAND", "<errorEventDefinition />")
        + "      <boundaryEvent id='merkfehler' attachedToRef='fehlerMerken'>"
        + "<errorEventDefinition /></boundaryEvent>");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"interrupted\"")
        .contains("\"errorCode\":\"KEIN_BESTAND\"")
        .contains("\"attachedTo\":\"buchen\"");
  }

  /**
   * A retry that throws an error nothing catches: the engine ends the activity as if it had
   * completed, which repairs nothing, so the first error is still reported, and the uncaught one
   * is no interruption: nothing on the boundary caught it. It is reported as an error nothing
   * caught, further along the tool's chain, so the tool still ran (CIB7-2438).
   */
  @Test
  public void anUncaughtErrorOnTheRetryDoesNotRepairTheFirst() throws IOException {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='buchen' />"
        + "      <serviceTask id='buchen' name='Buchen' camunda:class='"
        + ThrowsTheCode.class.getName() + "'><extensionElements><camunda:field name='code'"
        + " expression=\"${execution.getVariable('versuch') == null ? 'ERSTER' : 'UNBEKANNT'}\" />"
        + "</extensionElements></serviceTask>"
        + "      <boundaryEvent id='fachfehler' attachedToRef='buchen'>"
        + "<errorEventDefinition errorRef='ERSTER' /></boundaryEvent>"
        + "      <sequenceFlow id='e1' sourceRef='fachfehler' targetRef='merken' />"
        + "      <serviceTask id='merken' name='Merken' camunda:expression='${1}'"
        + " camunda:resultVariable='versuch' />"
        + "      <sequenceFlow id='e2' sourceRef='merken' targetRef='buchen' />");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"errorCode\":\"ERSTER\"")
        .contains("\"attachedTo\":\"buchen\"")
        .contains("'anfang' ran; its flow was then interrupted at 'buchen'")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"UNBEKANNT\",\"thrownAt\":\"buchen\"}]")
        .contains("its flow ended at 'buchen' in a BPMN error that nothing in the process"
            + " catches, whose code is in uncaughtErrors[0].errorCode")
        .doesNotContain("'UNBEKANNT'")
        .doesNotContain("\"status\":\"interrupted\"")
        .doesNotContain("\"status\":\"uncaughtError\"");
  }

  /**
   * The same activity interrupted twice in one performance: the newer interruption replaces the
   * older one of that activity, rather than both being listed.
   */
  @Test
  public void aSecondInterruptionOfTheSameActivityReplacesTheFirst() throws IOException {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='buchen' />"
        + "      <serviceTask id='buchen' name='Buchen' camunda:class='"
        + ThrowsTheCode.class.getName() + "'><extensionElements><camunda:field name='code'"
        + " expression=\"${execution.getVariable('versuch') == null ? 'ERSTER' : 'ZWEITER'}\" />"
        + "</extensionElements></serviceTask>"
        + "      <boundaryEvent id='fachfehler' attachedToRef='buchen'>"
        + "<errorEventDefinition /></boundaryEvent>"
        + "      <sequenceFlow id='e1' sourceRef='fachfehler' targetRef='weiche' />"
        + "      <exclusiveGateway id='weiche' default='e3' />"
        + "      <sequenceFlow id='e2' sourceRef='weiche' targetRef='merken'>"
        + "<conditionExpression>${execution.getVariable('versuch') == null}</conditionExpression>"
        + "</sequenceFlow>"
        + "      <sequenceFlow id='e3' sourceRef='weiche' targetRef='aufgeben' />"
        + "      <serviceTask id='aufgeben' name='Aufgeben' camunda:expression='${true}' />"
        + "      <serviceTask id='merken' name='Merken' camunda:expression='${1}'"
        + " camunda:resultVariable='versuch' />"
        + "      <sequenceFlow id='e4' sourceRef='merken' targetRef='buchen' />");

    runWaitingTurn();

    String result = toolResults(requestBodies.get(1));
    assertThat(result)
        .contains("\"interruptedBy\":[{\"boundaryEvent\":\"fachfehler\",\"eventType\":\"error\","
            + "\"errorCode\":\"ZWEITER\",\"attachedTo\":\"buchen\"}]")
        .doesNotContain("ERSTER");
  }

  /**
   * An activity with a timer on its boundary and no error event, interrupted by the timer, then
   * entered again and ended by an error nothing catches: the engine ends it as if it had completed,
   * which repairs nothing, so the timer is still reported, and so is the error (CIB7-2438).
   */
  @Test
  public void anUncaughtErrorOnAnActivityWithoutAnErrorEventRepairsNothing() throws IOException {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith(
        "      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='teil' />"
        + "      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t1' sourceRef='ts' targetRef='tw' />"
        + "<exclusiveGateway id='tw' default='t3' />"
        + "<sequenceFlow id='t2' sourceRef='tw' targetRef='warten'>"
        + "<conditionExpression>${execution.getVariable('versuch') == null}</conditionExpression>"
        + "</sequenceFlow>"
        + "<userTask id='warten' name='Warten' />"
        + "<sequenceFlow id='t3' sourceRef='tw' targetRef='werfen' />"
        + "<serviceTask id='werfen' name='Werfen' camunda:class='"
        + ThrowsTheCode.class.getName() + "'><extensionElements>"
        + "<camunda:field name='code' stringValue='UNBEKANNT' /></extensionElements></serviceTask>"
        + "</subProcess>"
        + "      <boundaryEvent id='zuLange' attachedToRef='teil'><timerEventDefinition>"
        + "<timeDuration>PT1H</timeDuration></timerEventDefinition></boundaryEvent>"
        + "      <sequenceFlow id='e1' sourceRef='zuLange' targetRef='merken' />"
        + "      <serviceTask id='merken' name='Merken' camunda:expression='${1}'"
        + " camunda:resultVariable='versuch' />"
        + "      <sequenceFlow id='e2' sourceRef='merken' targetRef='teil' />");

    // The turn's steps run every job there is, the boundary timer among them.
    runWaitingTurn();

    assertThat(engine.getHistoryService().createHistoricActivityInstanceQuery()
        .processInstanceId(pi.getId()).activityId("werfen").count())
        .as("the second entry threw").isOne();
    assertThat(laterStateBlocks())
        .contains("\"activityId\":\"anfang\"")
        .contains("\"boundaryEvent\":\"zuLange\"")
        .contains("\"attachedTo\":\"teil\"")
        .contains("'anfang' ran; its flow was then interrupted at 'teil'")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"UNBEKANNT\",\"thrownAt\":\"werfen\"}]")
        .doesNotContain("\"status\":\"uncaughtError\"");
  }

  // --- a BPMN error nothing catches (CIB7-2438)

  /** A tool that throws {@code code}, with no boundary event on it. */
  protected static String throwingTool(String id, String code) {
    return "<serviceTask id='" + id + "' name='Werfen' camunda:class='"
        + ThrowsTheCode.class.getName() + "'><extensionElements>"
        + "<camunda:field name='code' stringValue='" + code + "' /></extensionElements>"
        + "</serviceTask>";
  }

  /**
   * An activity without an id comes first in the scope: the watch's handler is one with an id,
   * which the engine can look up, so the error is still recorded.
   */
  @Test
  public void aTaskWithoutAnIdFirstLeavesTheErrorRecorded() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <task />      " + throwingTool("buchen", "KEIN_BESTAND"));

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"KEIN_BESTAND\",\"thrownAt\":\"buchen\"}]");
  }

  /**
   * A delegate throws an error nothing catches: the result says so, with the code only in a field.
   */
  @Test
  public void aToolEndedByAnErrorNothingCatchesIsNotReportedAsFinished() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith("      " + throwingTool("buchen", "KEIN_BESTAND"));

    runWaitingTurn();

    String result = toolResults(requestBodies.get(1));
    assertThat(result)
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"KEIN_BESTAND\",\"thrownAt\":\"buchen\"}]")
        .contains("'buchen' did not complete: it ended in a BPMN error that nothing in the"
            + " process catches, whose code is in uncaughtErrors[0].errorCode")
        .contains("Do not treat its work as done, and check whether any of it took effect"
            + " before repeating it.")
        .doesNotContain("interruptedBy")
        .doesNotContain("\"status\":\"finished\"");
    assertThat(result.split("KEIN_BESTAND", -1))
        .as("the code only in uncaughtErrors, not in a note").hasSize(2);
    assertThat(engine.getRuntimeService().createIncidentQuery()
        .processInstanceId(pi.getId()).count()).as("the engine's handling is unchanged").isZero();
  }

  /** A tool that completes is reported as before: finished, with no word of an error. */
  @Test
  public void aToolThatCompletesIsReportedWithNoErrorNothingCaught() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gebucht."));
    startWith("      <serviceTask id='buchen' name='Buchen' camunda:expression='${true}' />");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .doesNotContain("uncaughtError")
        .doesNotContain("did not complete");
  }

  /** An error nothing catches, thrown inside a sub process tool: the tool did not complete. */
  @Test
  public void anErrorNothingCatchesInsideASubProcessToolIsReportedOnTheTool() throws IOException {
    script.add(toolCall("teil", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t1' sourceRef='ts' targetRef='werfen' />"
        + throwingTool("werfen", "GESPERRT")
        + "</subProcess>");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"werfen\"}]")
        .contains("'teil' did not complete: a branch of its flow ended at 'werfen' inside it in a"
            + " BPMN error");
  }

  /** An error a boundary event inside the tool catches is no error nothing catches. */
  @Test
  public void anErrorCaughtInsideTheToolIsNotReportedAsUncaught() throws IOException {
    script.add(toolCall("teil", "{}"));
    script.add(answer("Erledigt."));
    startWith("      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t1' sourceRef='ts' targetRef='werfen' />"
        + throwingTool("werfen", "GESPERRT")
        + "<boundaryEvent id='innen' attachedToRef='werfen'><errorEventDefinition />"
        + "</boundaryEvent><sequenceFlow id='t2' sourceRef='innen' targetRef='te' />"
        + "<endEvent id='te' />"
        + "</subProcess>");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .doesNotContain("uncaughtError")
        .doesNotContain("GESPERRT");
  }

  /** An error nothing catches further along the tool's chain: the tool ran, and is so reported. */
  @Test
  public void anErrorNothingCatchesFurtherAlongTheChainKeepsTheToolFinished() throws IOException {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='werfen' />"
        + "      " + throwingTool("werfen", "GESPERRT"));

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"werfen\"}]")
        .contains("'anfang' ran; a branch of its flow ended at 'werfen' in a BPMN error that"
            + " nothing in the process catches")
        .doesNotContain("did not complete")
        .as("the tool ran: nothing of its work to check")
        .doesNotContain("Do not treat its work as done");
  }

  /**
   * A multi-instance tool whose instances all throw the same error nothing catches: reported once,
   * on the tool, not on its multi-instance body.
   */
  @Test
  public void aMultiInstanceToolEndedByAnErrorNothingCatchesIsReportedOnce() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      " + throwingTool("buchen", "KEIN_BESTAND").replace(
        "</extensionElements></serviceTask>",
        "</extensionElements><multiInstanceLoopCharacteristics><loopCardinality>2"
            + "</loopCardinality></multiInstanceLoopCharacteristics></serviceTask>"));

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"KEIN_BESTAND\",\"thrownAt\":\"buchen\","
            + "\"times\":2}]");
  }

  /**
   * A multi-instance tool whose many instances each throw an error of their own that nothing
   * catches: the first ten are listed, the rest only counted, so the prompt stays bounded.
   */
  @Test
  public void manyErrorsNothingCatchesAreListedUpToALimitAndCounted() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <serviceTask id='buchen' name='Buchen' camunda:class='"
        + ThrowsTheCode.class.getName() + "'><extensionElements><camunda:field name='code'>"
        + "<camunda:expression>E${loopCounter}</camunda:expression></camunda:field>"
        + "</extensionElements><multiInstanceLoopCharacteristics><loopCardinality>13"
        + "</loopCardinality></multiInstanceLoopCharacteristics></serviceTask>");

    runWaitingTurn();

    String result = toolResults(requestBodies.get(1));
    assertThat(result)
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrorsNotListed\":3")
        .contains("more BPMN errors that nothing in the process catches were thrown in the"
            + " tool or along its flow, how many times in all is in uncaughtErrorsNotListed");
    assertThat(result.split("\"thrownAt\"", -1)).hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS + 1);
  }

  /**
   * More errors nothing catches further along the chain than are listed: the engine tells the
   * tool from the agent's call, so the count is worded as further along, and the tool ran.
   */
  @Test
  public void errorsNotListedFurtherAlongTheChainLeaveTheToolFinished() throws IOException {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='werfen' />"
        + "      <serviceTask id='werfen' name='Werfen' camunda:class='"
        + ThrowsTheCode.class.getName() + "'><extensionElements><camunda:field name='code'>"
        + "<camunda:expression>E${loopCounter}</camunda:expression></camunda:field>"
        + "</extensionElements><multiInstanceLoopCharacteristics><loopCardinality>13"
        + "</loopCardinality></multiInstanceLoopCharacteristics></serviceTask>");

    runWaitingTurn();

    String result = toolResults(requestBodies.get(1));
    JsonNode anfang = new ObjectMapper().readTree(result.trim());
    assertThat(anfang.findValue("status").asText()).isEqualTo("finished");
    assertThat(anfang.findValue("uncaughtErrors")).hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS);
    for (JsonNode listed : anfang.findValue("uncaughtErrors")) {
      assertThat(listed.path("thrownAt").asText()).isEqualTo("werfen");
    }
    assertThat(anfang.findValue("uncaughtErrorsNotListed").asInt()).isEqualTo(3);
    assertThat(result).contains("were thrown further along its flow, how many times in all is in"
        + " uncaughtErrorsNotListed");
  }

  /** An error on a concurrent branch, offered to the scope twice, is recorded once. */
  @Test
  public void anErrorOnAConcurrentBranchIsRecordedOnce() throws IOException {
    script.add(toolCall("teil", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t0' sourceRef='ts' targetRef='gabel' />"
        + "<parallelGateway id='gabel' />"
        + "<sequenceFlow id='t1' sourceRef='gabel' targetRef='werfen' />"
        + throwingTool("werfen", "GESPERRT")
        + "<sequenceFlow id='t2' sourceRef='gabel' targetRef='rechnen' />"
        + "<serviceTask id='rechnen' camunda:expression='${true}' />"
        + "<sequenceFlow id='t3' sourceRef='rechnen' targetRef='te' /><endEvent id='te' />"
        + "</subProcess>");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"werfen\"}]");
  }

  /** Two sequence flow listeners throw the same error at once: counted twice, not deduplicated. */
  @Test
  public void twoFlowsThatThrowTheSameErrorAreCountedTwice() throws IOException {
    script.add(toolCall("teil", "{}"));
    script.add(answer("Gescheitert."));
    String listener = "<extensionElements><camunda:executionListener event='take' class='"
        + ThrowsTheCode.class.getName() + "'><camunda:field name='code' stringValue='GESPERRT' />"
        + "</camunda:executionListener></extensionElements>";
    startWith("      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t0' sourceRef='ts' targetRef='gabel' />"
        + "<parallelGateway id='gabel' />"
        + "<sequenceFlow id='t1' sourceRef='gabel' targetRef='links'>" + listener
        + "</sequenceFlow><endEvent id='links' />"
        + "<sequenceFlow id='t2' sourceRef='gabel' targetRef='rechts'>" + listener
        + "</sequenceFlow><endEvent id='rechts' />"
        + "</subProcess>");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"gabel\","
            + "\"times\":2}]");
  }

  /**
   * Twelve performances of ten uncaught errors each: their notes make the state block exceed its
   * budget (see AdHocResultsUncaughtErrorTest).
   */
  @Test
  public void theNotesOfUncaughtErrorsCountAgainstTheStateBlocksBudget() throws IOException {
    script.add(manyToolCalls("buchen", 12));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    script.add(answer("Gescheitert."));
    startWith("      <serviceTask id='buchen' name='Buchen' camunda:asyncBefore='true'"
        + " camunda:class='" + ThrowsTheCode.class.getName() + "'><extensionElements>"
        + "<camunda:field name='code'><camunda:expression>E${loopCounter}</camunda:expression>"
        + "</camunda:field></extensionElements><multiInstanceLoopCharacteristics>"
        + "<loopCardinality>10</loopCardinality></multiInstanceLoopCharacteristics>"
        + "</serviceTask>");

    runWaitingTurn();

    String blocks = laterStateBlocks();
    assertThat(blocks).contains("\"uncaughtErrors\"")
        .contains("size limit of " + AdHocSubProcessTool.MAX_RESULT_BLOCK_CHARS);
  }

  /** A sequential multi-instance tool whose three instances throw the same error: three times. */
  @Test
  public void aSequentialMultiInstanceToolCountsEachThrow() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      " + throwingTool("buchen", "KEIN_BESTAND").replace(
        "</extensionElements></serviceTask>",
        "</extensionElements><multiInstanceLoopCharacteristics isSequential='true'>"
            + "<loopCardinality>3</loopCardinality></multiInstanceLoopCharacteristics>"
            + "</serviceTask>"));

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"KEIN_BESTAND\",\"thrownAt\":\"buchen\","
            + "\"times\":3}]");
  }

  /**
   * A call activity tool whose called process throws more errors nothing catches than are listed
   * while it still runs on another branch: the tool result counts those not listed too.
   */
  @Test
  public void aRunningToolCountsTheErrorsNotListed() throws IOException {
    script.add(toolCall("erstatten", "{}"));
    script.add(answer("Warte."));
    startWith("      <callActivity id='erstatten' name='Erstatten' calledElement='buchung' />");
    engine.getRepositoryService().createDeployment().addString("buchung.bpmn20.xml",
        "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/buchung'>"
        + "<process id='buchung' isExecutable='true'>"
        + "<startEvent id='bs' /><sequenceFlow id='b0' sourceRef='bs' targetRef='gabel' />"
        + "<parallelGateway id='gabel' />"
        + "<sequenceFlow id='b1' sourceRef='gabel' targetRef='werfen' />"
        + "<serviceTask id='werfen' camunda:class='" + ThrowsTheCode.class.getName() + "'>"
        + "<extensionElements><camunda:field name='code'><camunda:expression>E${loopCounter}"
        + "</camunda:expression></camunda:field></extensionElements>"
        + "<multiInstanceLoopCharacteristics><loopCardinality>13</loopCardinality>"
        + "</multiInstanceLoopCharacteristics></serviceTask>"
        + "<sequenceFlow id='b2' sourceRef='gabel' targetRef='warten' />"
        + "<userTask id='warten' name='Warten' />"
        + "</process></definitions>").deploy();

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"waiting\"")
        .contains("\"uncaughtErrorsNotListed\":3")
        .contains("how many times in all is in uncaughtErrorsNotListed");
  }

  /**
   * With {@code enableExceptionsAfterUnhandledBpmnError} on, a delegate that catches the failure
   * commits, and nothing of the error is recorded.
   */
  @Test
  public void withExceptionsAfterUnhandledErrorsAFailureCaughtAroundRecordsNothing()
      throws IOException {
    exceptionsAfterUnhandledBpmnError = true;
    SignalsWartenAndSwallows.swallowed.set(false);
    script.add(toolCall("warten", "{}"));
    script.add(answer("Warte."));
    startWith("      <serviceTask id='warten' name='Warten' camunda:class='"
        + LeavesWhenSignalled.class.getName() + "' />"
        + "      <sequenceFlow id='e0' sourceRef='warten' targetRef='werfen' />"
        + "      " + throwingTool("werfen", "GESPERRT"));
    engine.getRepositoryService().createDeployment().addString("stossen.bpmn20.xml",
        "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/stossen'>"
        + "<process id='stossen' isExecutable='true'>"
        + "<startEvent id='ss' /><sequenceFlow id='s0' sourceRef='ss' targetRef='signal' />"
        + "<serviceTask id='signal' camunda:class='" + SignalsWartenAndSwallows.class.getName()
        + "' /><sequenceFlow id='s1' sourceRef='signal' targetRef='se' /><endEvent id='se' />"
        + "</process></definitions>").deploy();

    runWaitingTurn();
    engine.getRuntimeService().startProcessInstanceByKey("stossen");

    assertThat(SignalsWartenAndSwallows.swallowed.get()).as("the engine failed the signal")
        .isTrue();
    assertThat(engine.getRuntimeService().createVariableInstanceQuery()
        .variableName("adHocAgentInterruptedBy").count()).isZero();
  }

  /**
   * A tool whose delegate waits and throws, when signalled, an error nothing catches: the engine
   * runs the signal without an operation of its own, yet the tool is reported with the error.
   */
  @Test
  public void aDelegateThatThrowsWhenSignalledIsReportedWithTheError() throws IOException {
    script.add(toolCall("warten", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith("      <serviceTask id='warten' name='Warten' camunda:class='"
        + ThrowsWhenSignalled.class.getName() + "' />");

    runWaitingTurn();
    engine.getRuntimeService().signal(engine.getRuntimeService().createExecutionQuery()
        .activityId("warten").singleResult().getId());
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"warten\"")
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"SIGNALISIERT\",\"thrownAt\":\"warten\"}]");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A task listener on complete that throws an error nothing catches as a person completes a
   * tool's task: the task ends in the error, and is reported with it.
   */
  @Test
  public void aCompleteListenerThatThrowsIsReportedOnItsTask() throws IOException {
    script.add(toolCall("pruefen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Abgelehnt."));
    ProcessInstance pi = startWith("      <userTask id='pruefen' name='Pruefen'><extensionElements>"
        + "<camunda:taskListener event='complete' class='" + ThrowsOnTaskEvent.class.getName()
        + "' /></extensionElements></userTask>");

    runWaitingTurn();
    engine.getTaskService().complete(engine.getTaskService().createTaskQuery()
        .taskDefinitionKey("pruefen").singleResult().getId());
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"pruefen\"")
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"VERWORFEN\",\"thrownAt\":\"pruefen\"}]");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A task listener on timeout that throws an error nothing catches as its timer fires, in a job
   * of its own: the tool's task ends in the error, and is reported with it.
   */
  @Test
  public void aTimeoutListenerThatThrowsIsReportedOnItsTask() throws IOException {
    script.add(toolCall("pruefen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Zu spaet."));
    ProcessInstance pi = startWith("      <userTask id='pruefen' name='Pruefen'><extensionElements>"
        + "<camunda:taskListener event='timeout' id='frist' class='"
        + ThrowsOnTaskEvent.class.getName() + "'><timerEventDefinition><timeDuration>PT1H"
        + "</timeDuration></timerEventDefinition></camunda:taskListener></extensionElements>"
        + "</userTask>");

    // The turn runs the process's jobs to the end, the timer of the listener among them.
    runWaitingTurn();

    assertThat(laterStateBlocks())
        .contains("\"activityId\":\"pruefen\"")
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"VERWORFEN\",\"thrownAt\":\"pruefen\"}]");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * An external task whose {@code camunda:errorEventDefinition} turns the worker's completion into
   * an error nothing catches: the tool is reported with that error, not as finished.
   */
  @Test
  public void aWorkersCompletionAnErrorEventDefinitionTurnsIntoAnErrorIsReported()
      throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith("      <serviceTask id='buchen' name='Buchen'"
        + " camunda:type='external' camunda:topic='buchen'><extensionElements>"
        + "<camunda:errorEventDefinition id='pruefung' errorRef='errPruefung'"
        + " expression='${true}' /></extensionElements></serviceTask>",
        "  <error id='errPruefung' errorCode='PRUEFUNG' />");

    runWaitingTurn();
    List<LockedExternalTask> locked = engine.getExternalTaskService().fetchAndLock(1, "worker")
        .topic("buchen", 60000L).execute();
    assertThat(locked).hasSize(1);
    engine.getExternalTaskService().complete(locked.get(0).getId(), "worker");
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"buchen\"")
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"PRUEFUNG\",\"thrownAt\":\"buchen\"}]");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * Without the command start interceptor, a delegate's external task error is still the task's.
   */
  @Test
  public void withoutTheCommandStartADelegatesErrorOnAnExternalTaskIsReportedOnIt()
      throws IOException {
    withoutCommandStart = true;
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith("      <serviceTask id='buchen' name='Buchen'"
        + " camunda:type='external' camunda:topic='buchen' />");
    engine.getRepositoryService().createDeployment().addString("aufraeumen.bpmn20.xml",
        "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/aufraeumen'>"
        + "<process id='aufraeumen' isExecutable='true'>"
        + "<startEvent id='as' /><sequenceFlow id='a0' sourceRef='as' targetRef='beenden' />"
        + "<serviceTask id='beenden' camunda:class='" + EndsBuchenWithAnError.class.getName()
        + "' /><sequenceFlow id='a1' sourceRef='beenden' targetRef='ae' /><endEvent id='ae' />"
        + "</process></definitions>").deploy();

    runWaitingTurn();
    assertThat(engine.getExternalTaskService().fetchAndLock(1, "worker").topic("buchen", 60000L)
        .execute()).hasSize(1);
    engine.getRuntimeService().startProcessInstanceByKey("aufraeumen");
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"buchen\"")
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"KEIN_BESTAND\",\"thrownAt\":\"buchen\"}]");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A person who ends their task with a BPMN error nothing catches, after the agent waited: the
   * next state block reports the task with the error's code, not as finished.
   */
  @Test
  public void aTaskAPersonEndsWithAnErrorNothingCatchesIsReportedInTheNextStateBlock()
      throws IOException {
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Abgelehnt."));
    ProcessInstance pi = startWithWorker("");

    runWaitingTurn();
    Task task = engine.getTaskService().createTaskQuery().processInstanceId(pi.getId())
        .taskDefinitionKey("worker").singleResult();
    engine.getTaskService().handleBpmnError(task.getId(), "ABGELEHNT");
    runWaitingTurn();

    assertThat(requestBodies).hasSize(3);
    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"worker\"")
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"ABGELEHNT\",\"thrownAt\":\"worker\"}]");
  }

  /** Interrupted on one entry, an uncaught error on a later one: the status is uncaughtError. */
  @Test
  public void anErrorNothingCatchesOnTheToolTakesThePrecedenceOverAnInterruption() {
    Map<String, Object> interruption = new TreeMap<String, Object>();
    interruption.put("boundaryEvent", "fachfehler");
    interruption.put("eventType", "error");
    interruption.put("errorCode", "ERSTER");
    interruption.put("attachedTo", "buchen");
    Map<String, Object> uncaught = new TreeMap<String, Object>();
    uncaught.put("thrownAt", "buchen");
    uncaught.put("within", "buchen");
    uncaught.put("errorCode", "UNBEKANNT");
    Map<String, Object> gathered = new TreeMap<String, Object>();
    gathered.put("activityId", "buchen");
    gathered.put("interruptedBy", Arrays.asList(interruption, uncaught));

    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    String note = AdHocResults.describeEnd(gathered, shown);

    assertThat(shown.get("status")).isEqualTo("uncaughtError");
    assertThat((List<?>) shown.get("interruptedBy")).hasSize(1);
    assertThat((List<?>) shown.get("uncaughtErrors")).hasSize(1);
    assertThat(note)
        .startsWith("'buchen' did not complete: the error boundary event 'fachfehler'"
            + " interrupted it")
        .contains("; it ended in a BPMN error that nothing in the process catches, whose code is"
            + " in uncaughtErrors[0].errorCode")
        .doesNotContain("ERSTER")
        .doesNotContain("UNBEKANNT");
  }

  /** Two different errors nothing catches in one performance: both listed, in order. */
  @Test
  public void twoErrorsNothingCatchesAreListedInOrder() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <serviceTask id='buchen' name='Buchen' camunda:class='"
        + ThrowsTheCode.class.getName() + "'><extensionElements><camunda:field name='code'"
        + " expression=\"${loopCounter == 0 ? 'ERSTER' : 'ZWEITER'}\" /></extensionElements>"
        + "<multiInstanceLoopCharacteristics isSequential='true'><loopCardinality>2"
        + "</loopCardinality></multiInstanceLoopCharacteristics></serviceTask>");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"ERSTER\",\"thrownAt\":\"buchen\"},"
            + "{\"errorCode\":\"ZWEITER\",\"thrownAt\":\"buchen\"}]")
        .contains("Nothing in the process handled those errors: the engine ended the activity"
            + " that threw each without an error path.");
  }

  /**
   * An error in a called process that still waits: reported as a running branch at once, and
   * with the error once the called process ends.
   */
  @Test
  public void anErrorNothingCatchesInACalledProcessIsReportedOnTheCallActivity()
      throws IOException {
    script.add(toolCall("erstatten", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith(
        "      <callActivity id='erstatten' name='Erstatten' calledElement='buchung' />");
    engine.getRepositoryService().createDeployment().addString("buchung.bpmn20.xml",
        "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/buchung'>"
        + "<process id='buchung' isExecutable='true'>"
        + "<startEvent id='bs' /><sequenceFlow id='b0' sourceRef='bs' targetRef='gabel' />"
        + "<parallelGateway id='gabel' />"
        + "<sequenceFlow id='b1' sourceRef='gabel' targetRef='werfen' />"
        + throwingTool("werfen", "GESPERRT")
        + "<sequenceFlow id='b2' sourceRef='gabel' targetRef='warten' />"
        + "<userTask id='warten' name='Warten' />"
        + "</process></definitions>").deploy();

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"waiting\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"erstatten\","
            + "\"fromCalledProcess\":true}]")
        .contains("'erstatten' has not finished: a branch of its flow ended in a BPMN error from"
            + " the process that 'erstatten' called that nothing in the process catches")
        .contains("Do not treat its work as done, and check whether any of it took effect")
        .doesNotContain("did not complete")
        .as("an error nothing caught is no interruption")
        .doesNotContain("interruptedBy");

    engine.getTaskService().complete(engine.getTaskService().createTaskQuery()
        .taskDefinitionKey("warten").singleResult().getId());
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"erstatten\"")
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"erstatten\","
            + "\"fromCalledProcess\":true}]");
    assertThat(alive(pi)).isFalse();
  }

  /** A person's error in a waiting called process is recorded on the call activity. */
  @Test
  public void aPersonsErrorInACalledProcessThatGoesOnIsReportedOnTheCallActivity()
      throws IOException {
    script.add(toolCall("erstatten", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith(
        "      <callActivity id='erstatten' name='Erstatten' calledElement='pruefung' />");
    engine.getRepositoryService().createDeployment().addString("pruefung.bpmn20.xml",
        "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " targetNamespace='http://cibseven.org/pruefung'>"
        + "<process id='pruefung' isExecutable='true'>"
        + "<startEvent id='ps' /><sequenceFlow id='p0' sourceRef='ps' targetRef='gabel' />"
        + "<parallelGateway id='gabel' />"
        + "<sequenceFlow id='p1' sourceRef='gabel' targetRef='pruefen' />"
        + "<userTask id='pruefen' name='Pruefen' />"
        + "<sequenceFlow id='p2' sourceRef='gabel' targetRef='warten' />"
        + "<userTask id='warten' name='Warten' />"
        + "</process></definitions>").deploy();

    runWaitingTurn();
    assertThat(toolResults(requestBodies.get(1))).contains("\"status\":\"waiting\"");

    engine.getTaskService().handleBpmnError(engine.getTaskService().createTaskQuery()
        .taskDefinitionKey("pruefen").singleResult().getId(), "ABGELEHNT");
    engine.getTaskService().complete(engine.getTaskService().createTaskQuery()
        .taskDefinitionKey("warten").singleResult().getId());
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"erstatten\"")
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"ABGELEHNT\",\"thrownAt\":\"erstatten\","
            + "\"fromCalledProcess\":true}]");
    assertThat(alive(pi)).isFalse();
  }

  /** An external task worker that ends its task with an error nothing catches: reported. */
  @Test
  public void aWorkersErrorNothingCatchesIsReportedInTheNextStateBlock() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith("      <serviceTask id='buchen' name='Buchen'"
        + " camunda:type='external' camunda:topic='buchen' />");

    runWaitingTurn();
    List<LockedExternalTask> locked = engine.getExternalTaskService().fetchAndLock(1, "worker")
        .topic("buchen", 60000L).execute();
    assertThat(locked).hasSize(1);
    engine.getExternalTaskService().handleBpmnError(locked.get(0).getId(), "worker",
        "KEIN_BESTAND");
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"buchen\"")
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"KEIN_BESTAND\",\"thrownAt\":\"buchen\"}]");
    assertThat(alive(pi)).isFalse();
  }

  /** A person's error, then a delegate's error after it in the same command: each where thrown. */
  @Test
  public void anErrorThrownFurtherAlongInThePersonsCommandIsReportedToo() throws IOException {
    script.add(toolCall("teil", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith("      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t1' sourceRef='ts' targetRef='pruefen' />"
        + "<userTask id='pruefen' name='Pruefen' /></subProcess>"
        + "      <sequenceFlow id='e0' sourceRef='teil' targetRef='werfen' />"
        + "      " + throwingTool("werfen", "GESPERRT"));

    runWaitingTurn();
    engine.getTaskService().handleBpmnError(engine.getTaskService().createTaskQuery()
        .taskDefinitionKey("pruefen").singleResult().getId(), "ABGELEHNT");
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"teil\"")
        .contains("\"status\":\"uncaughtError\"")
        .contains("{\"errorCode\":\"ABGELEHNT\",\"thrownAt\":\"pruefen\"}")
        .contains("{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"werfen\"}");
    assertThat(alive(pi)).isFalse();
  }

  /** A delegate ends a tool's task with an error through the task service: it is that task's. */
  @Test
  public void aDelegateThatEndsAToolsTaskWithAnErrorLeavesItOnThatTask() throws IOException {
    script.add(toolCall("pruefen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Abgelehnt."));
    ProcessInstance pi = startWith("      <userTask id='pruefen' name='Pruefen' />");
    engine.getRepositoryService().createDeployment().addString("aufraeumen.bpmn20.xml",
        "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/aufraeumen'>"
        + "<process id='aufraeumen' isExecutable='true'>"
        + "<startEvent id='as' /><sequenceFlow id='a0' sourceRef='as' targetRef='beenden' />"
        + "<serviceTask id='beenden' camunda:class='" + EndsPruefenWithAnError.class.getName()
        + "' /><sequenceFlow id='a1' sourceRef='beenden' targetRef='ae' /><endEvent id='ae' />"
        + "</process></definitions>").deploy();

    runWaitingTurn();
    engine.getRuntimeService().startProcessInstanceByKey("aufraeumen");
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"pruefen\"")
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"ABGELEHNT\",\"thrownAt\":\"pruefen\"}]");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * Without the command start interceptor, a person's and a delegate's errors are still told apart.
   */
  @Test
  public void withoutTheCommandStartAPersonsAndADelegatesErrorAreStillReported()
      throws IOException {
    withoutCommandStart = true;
    script.add(twoToolCalls("pruefen", "worker"));
    script.add(answer("Warte."));
    script.add(answer("Abgelehnt."));
    script.add(answer("Wieder abgelehnt."));
    ProcessInstance pi = startWith("      <userTask id='pruefen' name='Pruefen' />"
        + "      <userTask id='worker' name='Worker' />");
    assertThat(((ProcessEngineConfigurationImpl) engine.getProcessEngineConfiguration())
        .getCommandInterceptorsTxRequired())
        .noneMatch(i -> i.getClass().getSimpleName().equals("AgenticCommandStart"));
    engine.getRepositoryService().createDeployment().addString("aufraeumen.bpmn20.xml",
        "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/aufraeumen'>"
        + "<process id='aufraeumen' isExecutable='true'>"
        + "<startEvent id='as' /><sequenceFlow id='a0' sourceRef='as' targetRef='beenden' />"
        + "<serviceTask id='beenden' camunda:class='" + EndsPruefenWithAnError.class.getName()
        + "' /><sequenceFlow id='a1' sourceRef='beenden' targetRef='ae' /><endEvent id='ae' />"
        + "</process></definitions>").deploy();

    runWaitingTurn();
    engine.getRuntimeService().startProcessInstanceByKey("aufraeumen");
    runWaitingTurn();
    engine.getTaskService().handleBpmnError(engine.getTaskService().createTaskQuery()
        .taskDefinitionKey("worker").singleResult().getId(), "NEIN");
    runWaitingTurn();

    assertThat(laterStateBlocks())
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"ABGELEHNT\",\"thrownAt\":\"pruefen\"}]")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"NEIN\",\"thrownAt\":\"worker\"}]");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A listener on the sequence flow after a tool throws an error nothing catches: the execution
   * is at the tool, taking the flow. The tool ran, so it is reported finished; thrownAt names the
   * tool, and the error is marked as thrown on the flow after it. What the watch recorded in the
   * command is gone with it.
   */
  @Test
  public void anErrorOnTheFlowAfterAToolLeavesTheToolFinished() throws Exception {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='danach'><extensionElements>"
        + "<camunda:executionListener event='take' class='" + ThrowsTheCode.class.getName()
        + "'><camunda:field name='code' stringValue='GESPERRT' /></camunda:executionListener>"
        + "</extensionElements></sequenceFlow>"
        + "      <serviceTask id='danach' name='Danach' camunda:expression='${true}' />");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"anfang\"}]")
        .contains("'anfang' ran; its flow ended on the sequence flow after it in a BPMN error")
        .doesNotContain("a branch of its flow")
        .doesNotContain("\"endedAt\"")
        .doesNotContain("uncaughtError\"")
        .doesNotContain("ended at 'anfang'");
    java.lang.reflect.Field recorded = org.cibseven.connect.ai.agent.agentic.AgenticCaughtError
        .class.getDeclaredField("RECORDED_IN_SCOPE");
    recorded.setAccessible(true);
    assertThat(((ThreadLocal<?>) recorded.get(null)).get()).as("left after the command").isNull();
  }

  /** The same on a sequence flow without an id: the tool ran all the same. */
  @Test
  public void anErrorOnAFlowWithoutAnIdAfterAToolLeavesTheToolFinished() throws Exception {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow sourceRef='anfang' targetRef='danach'><extensionElements>"
        + "<camunda:executionListener event='take' class='" + ThrowsTheCode.class.getName()
        + "'><camunda:field name='code' stringValue='GESPERRT' /></camunda:executionListener>"
        + "</extensionElements></sequenceFlow>"
        + "      <serviceTask id='danach' name='Danach' camunda:expression='${true}' />");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"finished\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"anfang\"}]")
        .contains("'anfang' ran; its flow ended on the sequence flow after it in a BPMN error")
        .doesNotContain("a branch of its flow")
        .doesNotContain("\"endedAt\"")
        .doesNotContain("uncaughtError\"");
  }

  /**
   * An error recorded without a code: the note must not point the model at a field that is not
   * there.
   */
  @Test
  public void anErrorWithoutACodeIsDescribedWithoutOne() {
    Map<String, Object> uncaught = new TreeMap<String, Object>();
    uncaught.put("thrownAt", "buchen");
    uncaught.put("within", "buchen");
    Map<String, Object> gathered = new TreeMap<String, Object>();
    gathered.put("activityId", "buchen");
    gathered.put("interruptedBy", Arrays.asList(uncaught));

    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    String note = AdHocResults.describeEnd(gathered, shown);

    assertThat(shown.get("status")).isEqualTo("uncaughtError");
    assertThat((List<?>) shown.get("uncaughtErrors")).singleElement()
        .isEqualTo(Collections.singletonMap("thrownAt", "buchen"));
    assertThat(note)
        .contains("it ended in a BPMN error without a code that nothing in the process catches")
        .doesNotContain("errorCode");
  }

  /**
   * An error caught outside the agent cancels it silently. Thrown within the turn, the
   * cancellation fails to flush, also before this change: CIB7-3013.
   */
  @Test
  public void anErrorCaughtOutsideTheAgentEndsTheAgentWithoutAWord() throws IOException {
    script.add(toolCall("werfen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Nicht erwartet."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Erledige das.</camunda:inputParameter>", "",
        "stub-key", "      " + throwingTool("werfen", "GESPERRT")
            .replace("<serviceTask ", "<serviceTask camunda:asyncBefore='true' "),
        "    <subProcess id='auffangen' triggeredByEvent='true'><startEvent id='as'>"
            + "<errorEventDefinition /></startEvent><sequenceFlow id='a1' sourceRef='as'"
            + " targetRef='ae' /><endEvent id='ae' /></subProcess>\n"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();
    for (Job job : engine.getManagementService().createJobQuery().list()) {
      engine.getManagementService().executeJob(job.getId());
    }

    assertThat(String.join("\n", requestBodies)).as("no word of the error to the model")
        .doesNotContain("GESPERRT");
    assertThat(alive(pi)).isFalse();
    assertThat(engine.getHistoryService().createHistoricActivityInstanceQuery()
        .processInstanceId(pi.getId()).activityId("ae").count()).isOne();
    assertThat(engine.getRuntimeService().createIncidentQuery()
        .processInstanceId(pi.getId()).count()).isZero();
  }

  /**
   * A person ends a tool's task with an error that a handler outside the agent catches: the agent
   * is cancelled, and nothing is recorded on the tool.
   */
  @Test
  public void aTaskEndedWithAnErrorCaughtOutsideTheAgentRecordsNothing() throws IOException {
    script.add(toolCall("pruefen", "{}"));
    script.add(answer("Warte."));
    ProcessInstance pi = start(connectorModel("",
        "<camunda:inputParameter name='message'>Erledige das.</camunda:inputParameter>", "",
        "stub-key", "      <userTask id='pruefen' name='Pruefen' />",
        "    <subProcess id='auffangen' triggeredByEvent='true'><startEvent id='as'>"
            + "<errorEventDefinition /></startEvent><sequenceFlow id='a1' sourceRef='as'"
            + " targetRef='ae' /><endEvent id='ae' /></subProcess>\n"),
        Collections.<String, Object>emptyMap());

    runWaitingTurn();
    engine.getTaskService().handleBpmnError(engine.getTaskService().createTaskQuery()
        .taskDefinitionKey("pruefen").singleResult().getId(), "GESPERRT");

    assertThat(alive(pi)).isFalse();
    assertThat(engine.getHistoryService().createHistoricActivityInstanceQuery()
        .processInstanceId(pi.getId()).activityId("ae").count()).isOne();
    assertThat(engine.getRuntimeService().createIncidentQuery()
        .processInstanceId(pi.getId()).count()).isZero();
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery()
        .processInstanceId(pi.getId()).variableName("adHocAgentInterruptedBy").count())
        .as("nothing recorded on the tool").isZero();
  }

  /** Interrupted, then an uncaught error further along while it runs: interrupted, not finished. */
  @Test
  public void anInterruptionOnTheToolWithAnErrorFurtherAlongIsReportedAsInterrupted() {
    Map<String, Object> interruption = new TreeMap<String, Object>();
    interruption.put("boundaryEvent", "frist");
    interruption.put("eventType", "timer");
    interruption.put("attachedTo", "buchen");
    Map<String, Object> uncaught = new TreeMap<String, Object>();
    uncaught.put("thrownAt", "nachbereiten");
    uncaught.put("within", "nachbereiten");
    uncaught.put("errorCode", "UNBEKANNT");
    Map<String, Object> gathered = new TreeMap<String, Object>();
    gathered.put("activityId", "buchen");
    gathered.put("interruptedBy", Arrays.asList(interruption, uncaught));

    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    String note = AdHocResults.describeEnd(gathered, shown);

    assertThat(shown.get("status")).isEqualTo("interrupted");
    assertThat(note)
        .startsWith("'buchen' did not complete: the timer boundary event 'frist' interrupted it")
        .contains("its flow ended at 'nachbereiten' in a BPMN error")
        .contains("check whether any of it took effect");

    gathered.put("stillRunning", Boolean.TRUE);
    Map<String, Object> running = new LinkedHashMap<String, Object>();
    String runningNote = AdHocResults.describeEnd(gathered, running);

    assertThat(running).doesNotContainKey("status");
    assertThat(runningNote)
        .startsWith("'buchen' has not finished:")
        .contains("check whether any of it took effect");
  }

  /** An error end event inside a sub process tool, nothing catching it: the tool did not complete. */
  @Test
  public void anErrorEndEventNothingCatchesInsideASubProcessToolIsReported() throws IOException {
    script.add(toolCall("teil", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t1' sourceRef='ts' targetRef='fehlerEnde' />"
        + "<endEvent id='fehlerEnde'><errorEventDefinition errorRef='errGesperrt' /></endEvent>"
        + "</subProcess>", "  <error id='errGesperrt' errorCode='GESPERRT' />");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"uncaughtError\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"fehlerEnde\"}]");
  }

  /**
   * A nested agent's tool that throws an error nothing catches: the nested agent is told, on its
   * tool; the outer agent, whose tool the nested agent is, is not told of an error it never saw.
   */
  @Test
  public void anErrorNothingCatchesInANestedAgentIsTheNestedAgentsToTell() throws IOException {
    script.add(toolCall("helfer", "{}"));
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Buchen gescheitert."));
    script.add(answer("Fertig."));
    startWith("      <adHocSubProcess id='helfer' name='Helfer'>"
        + "<extensionElements><camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId><camunda:inputOutput>"
        + "<camunda:inputParameter name='message'>Buche das.</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub</camunda:inputParameter>"
        + "<camunda:inputParameter name='apiKey'>stub-key-innen</camunda:inputParameter>"
        + "<camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + STUB_PORT
        + "/v1</camunda:inputParameter>"
        + "</camunda:inputOutput></camunda:connector></extensionElements>"
        + throwingTool("buchen", "KEIN_BESTAND")
        + "</adHocSubProcess>");

    runWaitingTurn();

    String all = String.join("\n", requestBodies);
    assertThat(all).as("the nested agent is told on its tool")
        .contains("uncaughtError")
        .contains("KEIN_BESTAND");
    assertThat(all).as("the outer agent is not, in no escaping")
        .doesNotContain("thrownAt\\\":\\\"helfer")
        .doesNotContain("thrownAt\\\\\\\":\\\\\\\"helfer")
        .doesNotContain("thrownAt\":\"helfer");
    String outer = lastUserMessage(requestBodies.get(requestBodies.size() - 1))
        + toolResults(requestBodies.get(requestBodies.size() - 1));
    assertThat(outer).contains("helfer").doesNotContain("uncaughtError");
  }

  /**
   * An activity interrupted by an error, entered again, and interrupted by an event that waits
   * for its job: the waiting event is the newer interruption of that activity and replaces the
   * error, rather than the error hiding it.
   */
  @Test
  public void aWaitingEventReplacesAnOlderInterruptionOfItsActivity() throws IOException {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Zu teuer."));
    startWith("      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='pruefen' />"
        + "      <subProcess id='pruefen' name='Pruefen'>"
        + "<startEvent id='ps' /><sequenceFlow id='p1' sourceRef='ps' targetRef='pw' />"
        + "<exclusiveGateway id='pw' default='p3' />"
        + "<sequenceFlow id='p2' sourceRef='pw' targetRef='werfen'>"
        + "<conditionExpression>${execution.getVariable('versuch') == null}</conditionExpression>"
        + "</sequenceFlow>"
        + "<serviceTask id='werfen' name='Werfen' camunda:class='"
        + ThrowsTheCode.class.getName() + "'><extensionElements>"
        + "<camunda:field name='code' stringValue='ERSTER' /></extensionElements></serviceTask>"
        + "<sequenceFlow id='p3' sourceRef='pw' targetRef='melden' />"
        + "<intermediateThrowEvent id='melden'><escalationEventDefinition escalationRef='esc' />"
        + "</intermediateThrowEvent>"
        + "</subProcess>"
        + "      <boundaryEvent id='fachfehler' attachedToRef='pruefen'>"
        + "<errorEventDefinition /></boundaryEvent>"
        + "      <sequenceFlow id='e1' sourceRef='fachfehler' targetRef='merken' />"
        + "      <serviceTask id='merken' name='Merken' camunda:expression='${1}'"
        + " camunda:resultVariable='versuch' />"
        + "      <sequenceFlow id='e2' sourceRef='merken' targetRef='pruefen' />"
        + "      <boundaryEvent id='zuTeuer' attachedToRef='pruefen' cancelActivity='true'"
        + " camunda:asyncBefore='true'><escalationEventDefinition escalationRef='esc' />"
        + "</boundaryEvent>", ESCALATION);

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"waiting\"")
        .contains("\"interruptedBy\":[{\"boundaryEvent\":\"zuTeuer\",\"eventType\":\"escalation\","
            + "\"attachedTo\":\"pruefen\"}]")
        .doesNotContain("ERSTER");
  }

  /** A signal a sub process tool throws itself, caught on its boundary within the call. */
  @Test
  public void aToolEndedByASignalWithinTheCallIsReportedAsInterruptedByIt() throws IOException {
    script.add(toolCall("pruefen", "{}"));
    script.add(answer("Gestoppt."));
    startWith(ESCALATING_TOOL
        .replace("<escalationEventDefinition escalationRef='esc' />",
            "<signalEventDefinition signalRef='stoppSig' />"),
        "  <signal id='stoppSig' name='stopp' />");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"interrupted\"")
        .contains("\"boundaryEvent\":\"zuTeuer\"")
        .contains("\"eventType\":\"signal\"");
  }

  /** A condition a sub process tool makes true itself, caught on its boundary within the call. */
  @Test
  public void aToolEndedByAConditionWithinTheCallIsReportedAsInterruptedByIt() throws IOException {
    script.add(toolCall("pruefen", "{}"));
    script.add(answer("Abgebrochen."));
    startWith("      <subProcess id='pruefen' name='Pruefen'><extensionElements>"
        + "<camunda:inputOutput><camunda:inputParameter name='abbrechen'>${false}"
        + "</camunda:inputParameter></camunda:inputOutput></extensionElements>"
        + "<startEvent id='ps' /><sequenceFlow id='ps1' sourceRef='ps' targetRef='setzen' />"
        + "<serviceTask id='setzen'"
        + " camunda:expression=\"${execution.setVariable('abbrechen', true)}\" />"
        + "<sequenceFlow id='ps2' sourceRef='setzen' targetRef='pe' /><endEvent id='pe' />"
        + "</subProcess>"
        + "      <boundaryEvent id='abbruch' attachedToRef='pruefen'><conditionalEventDefinition>"
        + "<condition>${execution.getVariable('abbrechen') == true}</condition>"
        + "</conditionalEventDefinition></boundaryEvent>");

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"status\":\"interrupted\"")
        .contains("\"boundaryEvent\":\"abbruch\"")
        .contains("\"eventType\":\"conditional\"");
  }

  /**
   * A waiting tool cancelled from outside, by a process instance modification, is listed in the
   * next state block as cancelled, so the agent stops waiting for it (CIB7-2166).
   */
  @Test
  public void aToolCancelledFromOutsideIsReportedAsCancelled() throws IOException {
    String report = cancelFromOutside("      <userTask id='freigabe' name='Freigabe' />",
        "freigabe", "freigabe");

    assertThat(report)
        .contains("\"activityId\":\"freigabe\"")
        .contains("\"status\":\"cancelled\"")
        .contains("'freigabe' did not complete: it was cancelled from outside the agent")
        .doesNotContain("check before repeating it")
        .as("a cancelled tool read nothing: no word of what it declares")
        .doesNotContain("declares no output mapping")
        .doesNotContain("\"resultsFrom\"");
  }

  /** The same for a multi-instance tool, cancelled as a whole: reported once, on the tool. */
  @Test
  public void aMultiInstanceToolCancelledFromOutsideIsReportedAsCancelled() throws IOException {
    String report = cancelFromOutside(TWO_APPROVALS, "freigabe", "freigabe#multiInstanceBody");

    assertThat(report)
        .contains("\"activityId\":\"freigabe\"")
        .contains("\"status\":\"cancelled\"")
        .doesNotContain("multiInstanceBody")
        .doesNotContain("declares no output mapping");
  }

  /**
   * An activity further along a tool's chain cancelled from outside: reported under the tool the
   * agent called, not under the activity cancelled. The tool has no boundary events, so only its
   * completion led there: it ran, its request is out, and the model is told so, not that the tool
   * did not complete, which could make it send the request again (review D1).
   */
  @Test
  public void aChainCancelledFurtherAlongIsReportedUnderTheTool() throws IOException {
    String report = cancelFromOutside(CHAIN, "anfragen", "warten");

    assertThat(report)
        .contains("\"activityId\":\"anfragen\"")
        .contains("\"endedAt\":\"warten\"")
        .contains("'anfragen' ran; its flow was then cancelled at 'warten' from outside the agent")
        .contains("Do not wait for it.")
        .doesNotContain("\"activityId\":\"warten\"")
        .doesNotContain("\"status\":\"cancelled\"")
        .doesNotContain("did not complete")
        .doesNotContain("produced no results")
        .doesNotContain("check before repeating it");
  }

  /**
   * The same chain, with a boundary event on the tool, one that never fires: its path could have
   * led further along as well, so the model is not told the tool ran.
   */
  @Test
  public void aChainCancelledFurtherAlongAToolWithABoundaryEventClaimsNothing()
      throws IOException {
    String report = cancelFromOutside(CHAIN
        + "      <boundaryEvent id='fehler' attachedToRef='anfragen'><errorEventDefinition />"
        + "</boundaryEvent>",
        "anfragen", "warten");

    assertThat(report)
        .contains("\"activityId\":\"anfragen\"")
        .contains("\"status\":\"cancelled\"")
        .contains("The flow of 'anfragen' was cancelled from outside the agent at 'warten'")
        .contains("check before repeating it")
        .doesNotContain("did not complete")
        .doesNotContain("' ran;");
  }

  /**
   * An activity inside a sub process tool cancelled from outside: the tool did not get past it,
   * so the model is not told it ran.
   */
  @Test
  public void anActivityInsideASubProcessToolCancelledFromOutsideIsNotReportedAsRun()
      throws IOException {
    String report = cancelFromOutside("      <subProcess id='pruefen' name='Pruefen'>"
        + "<startEvent id='ps' /><sequenceFlow id='ps1' sourceRef='ps' targetRef='innen' />"
        + "<userTask id='innen' name='Innen' />"
        + "<sequenceFlow id='ps2' sourceRef='innen' targetRef='pe' /><endEvent id='pe' />"
        + "</subProcess>",
        "pruefen", "innen");

    assertThat(report)
        .contains("\"activityId\":\"pruefen\"")
        .contains("\"status\":\"cancelled\"")
        .doesNotContain("' ran;");
  }

  /**
   * The same, with a boundary event on the cancelled activity, one that never fires: an activity
   * with a boundary event is a scope, and the execution at it carries no activity. Where the flow
   * was is then unknown, and the model is still not told the tool did not complete.
   */
  @Test
  public void aChainCancelledAtAScopeFurtherAlongClaimsNothing() throws IOException {
    String report = cancelFromOutside(CHAIN
        + "      <boundaryEvent id='fehler' attachedToRef='warten'><errorEventDefinition />"
        + "</boundaryEvent>",
        "anfragen", "warten");

    assertThat(report)
        .contains("\"activityId\":\"anfragen\"")
        .contains("\"status\":\"cancelled\"")
        .contains("The flow of 'anfragen' was cancelled from outside the agent")
        .contains("check before repeating it")
        .doesNotContain("did not complete")
        .doesNotContain("produced no results");
  }

  /**
   * B11 with a waiting error path, cancelled from outside: the tool's error is not turned into
   * "ran". The interruption cannot be read any more, so nothing is claimed about the work.
   */
  @Test
  public void aWaitingErrorPathCancelledFromOutsideIsNotReportedAsRun() throws IOException {
    String report = cancelFromOutside(failingTool("KEIN_BESTAND", "<errorEventDefinition />")
        .replace("<serviceTask id='fehlerMerken' name='Fehler merken'"
            + " camunda:expression=\"${'kein Bestand'}\" camunda:resultVariable='fehler' />",
            "<userTask id='fehlerMerken' name='Fehler merken' />"),
        "buchen", "fehlerMerken");

    assertThat(report)
        .contains("\"activityId\":\"buchen\"")
        .contains("\"status\":\"cancelled\"")
        .contains("check before repeating it")
        .doesNotContain("' ran;");
  }

  /**
   * A tool whose one branch ended in an error nothing catches, cancelled from outside while the
   * other waits: the cancellation is reported as before, with the error's code (CIB7-2438).
   */
  @Test
  public void aToolCancelledAfterAnUncaughtErrorStillTellsTheError() throws IOException {
    String report = cancelFromOutside("      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t0' sourceRef='ts' targetRef='gabel' />"
        + "<parallelGateway id='gabel' />"
        + "<sequenceFlow id='t1' sourceRef='gabel' targetRef='werfen' />"
        + throwingTool("werfen", "GESPERRT")
        + "<sequenceFlow id='t2' sourceRef='gabel' targetRef='warten' />"
        + "<userTask id='warten' name='Warten' />"
        + "</subProcess>",
        "teil", "teil");

    assertThat(report)
        .contains("\"activityId\":\"teil\"")
        .contains("\"status\":\"cancelled\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"werfen\"}]")
        .contains("Before that, a branch of its flow ended at 'werfen' inside it in a BPMN error")
        .doesNotContain("\"status\":\"uncaughtError\"");
  }

  /**
   * A sub process tool whose one branch ended in an error nothing catches while the other led on
   * along the chain, cancelled further along: the tool is not said to have run.
   */
  @Test
  public void aChainCancelledAfterAnErrorInsideTheToolClaimsNothing() throws IOException {
    String report = cancelFromOutside("      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t0' sourceRef='ts' targetRef='gabel' />"
        + "<parallelGateway id='gabel' />"
        + "<sequenceFlow id='t1' sourceRef='gabel' targetRef='werfen' />"
        + throwingTool("werfen", "GESPERRT")
        + "<sequenceFlow id='t2' sourceRef='gabel' targetRef='te' /><endEvent id='te' />"
        + "</subProcess>"
        + "      <sequenceFlow id='e1' sourceRef='teil' targetRef='warten' />"
        + "      <userTask id='warten' name='Warten' />",
        "teil", "warten");

    assertThat(report)
        .contains("\"activityId\":\"teil\"")
        .contains("\"status\":\"cancelled\"")
        .contains("The flow of 'teil' was cancelled from outside the agent at 'warten'")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"werfen\"}]")
        .contains("Before that, a branch of its flow ended at 'werfen' inside it")
        .doesNotContain("' ran;");
    assertThat(keptUncaught()).as("the copy kept for the removal is gone with it").isZero();
  }

  /**
   * As above, but the copy kept cannot be read: the cancellation is told all the same, in the
   * neutral words, since an error may have cut the tool's work short.
   */
  @Test
  public void aChainCancelledWhoseKeptErrorsCannotBeReadClaimsNothing() throws IOException {
    String report = cancelFromOutside("      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t0' sourceRef='ts' targetRef='gabel' />"
        + "<parallelGateway id='gabel' />"
        + "<sequenceFlow id='t1' sourceRef='gabel' targetRef='werfen' />"
        + throwingTool("werfen", "GESPERRT")
        + "<sequenceFlow id='t2' sourceRef='gabel' targetRef='te' /><endEvent id='te' />"
        + "</subProcess>"
        + "      <sequenceFlow id='e1' sourceRef='teil' targetRef='warten' />"
        + "      <userTask id='warten' name='Warten' />",
        "teil", "warten", this::makeTheKeptErrorsUnreadable);

    assertThat(report)
        .contains("\"activityId\":\"teil\"")
        .contains("\"status\":\"cancelled\"")
        .contains("The flow of 'teil' was cancelled from outside the agent at 'warten'")
        .contains("check before repeating it")
        .doesNotContain("uncaughtErrors")
        .doesNotContain("' ran;");
  }

  /** Puts a value that cannot be read in place of every copy kept for a cancellation. */
  protected void makeTheKeptErrorsUnreadable() {
    List<org.cibseven.bpm.engine.runtime.VariableInstance> kept = engine.getRuntimeService()
        .createVariableInstanceQuery()
        .variableNameLike(AdHocResults.UNCAUGHT_KEPT_PREFIX + "%").list();
    assertThat(kept).as("a copy is kept while the chain waits").isNotEmpty();
    ((ProcessEngineConfigurationImpl) engine.getProcessEngineConfiguration())
        .getCommandExecutorTxRequired().execute(context -> {
          for (org.cibseven.bpm.engine.runtime.VariableInstance one : kept) {
            context.getExecutionManager().findExecutionById(one.getExecutionId())
                .setVariableLocal(one.getName(),
                    org.cibseven.connect.ai.agent.agentic.AdHocAgentState
                        .javaSerialized(new Unreadable()));
          }
          return null;
        });
  }

  /**
   * Two errors inside a tool, its chain cancelled further along: both are told, from the copy kept
   * while the performance ran. While it runs the copy is there; as the chain ends it goes.
   */
  @Test
  public void everyErrorKeptForACancellationIsToldAndGoesWithThePerformance()
      throws IOException {
    String tools = "      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t0' sourceRef='ts' targetRef='gabel' />"
        + "<parallelGateway id='gabel' />"
        + "<sequenceFlow id='t1' sourceRef='gabel' targetRef='werfen' />"
        + throwingTool("werfen", "GESPERRT")
        + "<sequenceFlow id='t2' sourceRef='gabel' targetRef='ablehnen' />"
        + throwingTool("ablehnen", "ABGELEHNT")
        + "</subProcess>"
        + "      <sequenceFlow id='e1' sourceRef='teil' targetRef='warten' />"
        + "      <userTask id='warten' name='Warten' />";
    String report = cancelFromOutside(tools, "teil", "warten");

    assertThat(report)
        .contains("\"errorCode\":\"GESPERRT\"")
        .contains("\"errorCode\":\"ABGELEHNT\"")
        .contains("\"status\":\"cancelled\"");
    assertThat(keptUncaught()).isZero();
  }

  /** The copy kept for a cancellation goes as the performance ends. */
  @Test
  public void theCopyKeptForACancellationGoesAsThePerformanceEnds() throws IOException {
    script.add(toolCall("teil", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith("      <subProcess id='teil' name='Teil'>"
        + "<startEvent id='ts' /><sequenceFlow id='t0' sourceRef='ts' targetRef='gabel' />"
        + "<parallelGateway id='gabel' />"
        + "<sequenceFlow id='t1' sourceRef='gabel' targetRef='werfen' />"
        + throwingTool("werfen", "GESPERRT")
        + "<sequenceFlow id='t2' sourceRef='gabel' targetRef='te' /><endEvent id='te' />"
        + "</subProcess>"
        + "      <sequenceFlow id='e1' sourceRef='teil' targetRef='warten' />"
        + "      <userTask id='warten' name='Warten' />"
        + "      <userTask id='worker' name='Worker' />");
    runWaitingTurn();
    assertThat(keptUncaught()).as("while the chain waits").isOne();
    // Something else runs on, so the scope, and its state, outlive the performance.
    String scope = engine.getRuntimeService().createExecutionQuery().activityId("adHoc")
        .singleResult().getId();
    engine.getRuntimeService().createAdHocSubProcessActivation(scope)
        .startActivity("worker").execute();

    completeTask(pi, "warten", Collections.<String, Object>emptyMap());
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"werfen\"}]");
    assertThat(alive(pi)).as("the scope goes on").isTrue();
    assertThat(keptUncaught()).as("after it ended").isZero();
  }

  /**
   * A tool that throws an error nothing catches itself ends in the same command: no copy is kept
   * for a cancellation, so none is left in the history either.
   */
  @Test
  public void aToolsOwnErrorKeepsNoCopyForACancellation() throws IOException {
    script.add(toolCall("werfen", "{}"));
    script.add(answer("Gescheitert."));
    startWith("      " + throwingTool("werfen", "GESPERRT"));

    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(1)))
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"werfen\"}]");
    assertThat(engine.getHistoryService().createHistoricVariableInstanceQuery().includeDeleted()
        .variableNameLike(AdHocResults.UNCAUGHT_KEPT_PREFIX + "%").count()).isZero();
  }

  /**
   * A person's error in a called process that goes on, then the call activity cancelled from
   * outside: the error is told with the cancellation, from the copy kept while it ran.
   */
  @Test
  public void aCallActivityCancelledAfterAnErrorInItsProcessStillTellsTheError()
      throws IOException {
    script.add(toolCall("erstatten", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Verstanden."));
    ProcessInstance pi = startWith(
        "      <callActivity id='erstatten' name='Erstatten' calledElement='pruefung' />"
        + "      <userTask id='worker' name='Worker' />");
    engine.getRepositoryService().createDeployment().addString("pruefung.bpmn20.xml",
        "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " targetNamespace='http://cibseven.org/pruefung'>"
        + "<process id='pruefung' isExecutable='true'>"
        + "<startEvent id='ps' /><sequenceFlow id='p0' sourceRef='ps' targetRef='gabel' />"
        + "<parallelGateway id='gabel' />"
        + "<sequenceFlow id='p1' sourceRef='gabel' targetRef='pruefen' />"
        + "<userTask id='pruefen' name='Pruefen' />"
        + "<sequenceFlow id='p2' sourceRef='gabel' targetRef='warten' />"
        + "<userTask id='warten' name='Warten' />"
        + "</process></definitions>").deploy();
    runWaitingTurn();
    String scope = engine.getRuntimeService().createExecutionQuery().activityId("adHoc")
        .singleResult().getId();
    engine.getRuntimeService().createAdHocSubProcessActivation(scope)
        .startActivity("worker").execute();
    engine.getTaskService().handleBpmnError(engine.getTaskService().createTaskQuery()
        .taskDefinitionKey("pruefen").singleResult().getId(), "ABGELEHNT");
    assertThat(keptUncaught()).as("kept while the call activity waits").isOne();
    int before = requestBodies.size();

    engine.getRuntimeService().createProcessInstanceModification(pi.getId())
        .cancelAllForActivity("erstatten").execute();
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(before)))
        .contains("\"activityId\":\"erstatten\"")
        .contains("\"status\":\"cancelled\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"ABGELEHNT\",\"thrownAt\":\"erstatten\","
            + "\"fromCalledProcess\":true}]");
    assertThat(keptUncaught()).isZero();
  }

  /** How many copies of uncaught errors are kept for a cancellation. */
  protected long keptUncaught() {
    return engine.getRuntimeService().createVariableInstanceQuery()
        .variableNameLike(AdHocResults.UNCAUGHT_KEPT_PREFIX + "%").count();
  }

  /**
   * A multi-instance task further along a tool's chain, one of whose instances throws an error
   * nothing catches: the other instances and the chain after the loop go on, so the note says a
   * branch ended there, not the flow.
   */
  @Test
  public void anErrorInOneInstanceFurtherAlongEndsABranchOnly() throws Exception {
    script.add(toolCall("anfang", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Gescheitert."));
    ProcessInstance pi = startWith(
        "      <serviceTask id='anfang' name='Anfang' camunda:expression='${true}' />"
        + "      <sequenceFlow id='e0' sourceRef='anfang' targetRef='pruefen' />"
        + "      <serviceTask id='pruefen' name='Pruefen' camunda:class='"
        + ThrowsTheCode.class.getName() + "'><extensionElements>"
        + "<camunda:field name='code' stringValue='GESPERRT' /></extensionElements>"
        + "<multiInstanceLoopCharacteristics isSequential='false'>"
        + "<loopCardinality>2</loopCardinality><completionCondition>${true}"
        + "</completionCondition></multiInstanceLoopCharacteristics></serviceTask>"
        + "      <sequenceFlow id='e1' sourceRef='pruefen' targetRef='abschluss' />"
        + "      <userTask id='abschluss' name='Abschluss' />");

    runWaitingTurn();
    assertThat(toolResults(requestBodies.get(1))).contains("\"status\":\"waiting\"");
    completeTask(pi, "abschluss", Collections.<String, Object>emptyMap());
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"endedAt\":\"abschluss\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"pruefen\"}]")
        .contains("'anfang' ran; a branch of its flow ended at 'pruefen' in a BPMN error")
        .doesNotContain("ran; its flow ended at");
  }

  /**
   * A tool with asyncAfter that ran and waits for its continuation job, as an incident on that job
   * leaves it, cancelled from outside: its execution is still at the tool, but the tool did its
   * work, so the model is not told it did not complete.
   */
  @Test
  public void aToolWaitingForItsAsyncAfterJobCancelledFromOutsideClaimsNothing()
      throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Verstanden."));
    ProcessInstance pi = startWith("      <serviceTask id='buchen' name='Buchen'"
        + " camunda:expression='${true}' camunda:asyncAfter='true' />"
        + "      <userTask id='worker' name='Worker' />");
    runStepsLeavingWaiting(pi, "buchen");
    assertThat(engine.getManagementService().createJobQuery().activityId("buchen").count())
        .as("the tool ran and waits for its continuation job").isOne();
    // Someone else's work keeps the scope: cancelling its only child would cancel the scope too.
    String scope = engine.getRuntimeService().createExecutionQuery().activityId("adHoc")
        .singleResult().getId();
    engine.getRuntimeService().createAdHocSubProcessActivation(scope)
        .startActivity("worker").execute();
    int before = requestBodies.size();

    engine.getRuntimeService().createProcessInstanceModification(pi.getId())
        .cancelAllForActivity("buchen").execute();
    runStepsLeavingWaiting(pi, "buchen");

    assertThat(requestBodies).hasSizeGreaterThan(before);
    assertThat(lastUserMessage(requestBodies.get(before)))
        .contains("\"activityId\":\"buchen\"")
        .contains("\"status\":\"cancelled\"")
        .contains("check before repeating it")
        .doesNotContain("did not complete")
        .doesNotContain("produced no results");
  }

  /**
   * A tool with asyncAfter that threw an error nothing catches, cancelled while its continuation
   * job waits: it has not ended, so the error is told with the cancellation.
   */
  @Test
  public void anAsyncAfterToolCancelledAfterItsOwnErrorStillTellsTheError() throws IOException {
    script.add(toolCall("buchen", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Verstanden."));
    ProcessInstance pi = startWith("      <serviceTask id='buchen' name='Buchen' camunda:class='"
        + ThrowsTheCode.class.getName() + "' camunda:asyncAfter='true'><extensionElements>"
        + "<camunda:field name='code' stringValue='GESPERRT' /></extensionElements></serviceTask>"
        + "      <userTask id='worker' name='Worker' />");
    runStepsLeavingWaiting(pi, "buchen");
    assertThat(engine.getManagementService().createJobQuery().activityId("buchen").count())
        .as("the tool threw and waits for its continuation job").isOne();
    String scope = engine.getRuntimeService().createExecutionQuery().activityId("adHoc")
        .singleResult().getId();
    engine.getRuntimeService().createAdHocSubProcessActivation(scope)
        .startActivity("worker").execute();
    int before = requestBodies.size();

    engine.getRuntimeService().createProcessInstanceModification(pi.getId())
        .cancelAllForActivity("buchen").execute();
    runStepsLeavingWaiting(pi, "buchen");

    assertThat(requestBodies).hasSizeGreaterThan(before);
    assertThat(lastUserMessage(requestBodies.get(before)))
        .contains("\"activityId\":\"buchen\"")
        .contains("\"status\":\"cancelled\"")
        .contains("\"uncaughtErrors\":[{\"errorCode\":\"GESPERRT\",\"thrownAt\":\"buchen\"}]");
    assertThat(keptUncaught()).isZero();
  }

  /** Runs the instance's jobs as a turn's steps do, all but those of {@code waiting}. */
  protected void runStepsLeavingWaiting(ProcessInstance pi, String waiting) {
    for (int steps = 0; ; steps++) {
      List<String> left = engine.getManagementService().createJobQuery()
          .processInstanceId(pi.getId()).activityId(waiting).list().stream()
          .map(Job::getId).collect(Collectors.toList());
      Job next = null;
      for (Job job : engine.getManagementService().createJobQuery()
          .processInstanceId(pi.getId()).list()) {
        if (!left.contains(job.getId())) {
          next = job;
          break;
        }
      }
      if (next == null) {
        return;
      }
      if (steps > TurnSteps.MAX_STEPS) {
        throw new AssertionError("more than " + TurnSteps.MAX_STEPS + " steps");
      }
      engine.getManagementService().executeJob(next.getId());
    }
  }

  /**
   * The agent starts {@code called} from {@code tools}; someone else's work keeps the scope, as
   * cancelling its only child would cancel the scope too; then {@code cancelled} is cancelled. The
   * state block of the turn that brings.
   */
  protected String cancelFromOutside(String tools, String called, String cancelled)
      throws IOException {
    return cancelFromOutside(tools, called, cancelled, () -> { });
  }

  /** As above; {@code beforeCancelling} runs just before the cancellation. */
  protected String cancelFromOutside(String tools, String called, String cancelled,
      Runnable beforeCancelling) throws IOException {
    script.add(toolCall(called, "{}"));
    script.add(answer("Warte."));
    script.add(answer("Verstanden."));
    ProcessInstance pi = startWith(tools + "      <userTask id='worker' name='Worker' />");
    runWaitingTurn();
    String scope = engine.getRuntimeService().createExecutionQuery().activityId("adHoc")
        .singleResult().getId();
    engine.getRuntimeService().createAdHocSubProcessActivation(scope)
        .startActivity("worker").execute();
    beforeCancelling.run();
    int before = requestBodies.size();

    engine.getRuntimeService().createProcessInstanceModification(pi.getId())
        .cancelAllForActivity(cancelled).execute();
    runWaitingTurn();

    assertThat(requestBodies).hasSizeGreaterThan(before);
    return lastUserMessage(requestBodies.get(before));
  }

  /** A chain along an inner flow: a tool that ends at once and a person who has to act after it. */
  protected static final String CHAIN =
      "      <serviceTask id='anfragen' name='Anfragen' camunda:expression='${\"gesendet\"}'"
      + " camunda:resultVariable='status' />"
      + "      <sequenceFlow id='weiter' sourceRef='anfragen' targetRef='warten' />"
      + "      <userTask id='warten' name='Warten' />";

  protected ProcessInstance startWith(String children) {
    return start(connectorModel("",
        "<camunda:inputParameter name='message'>Erledige das.</camunda:inputParameter>", "",
        "stub-key", children), Collections.<String, Object>emptyMap());
  }

  protected void completeTask(ProcessInstance pi, String key, Map<String, Object> variables) {
    Task task = engine.getTaskService().createTaskQuery()
        .processInstanceId(pi.getId()).taskDefinitionKey(key).singleResult();
    engine.getTaskService().complete(task.getId(), variables);
  }

  /** completeScope is refused while a chain the agent started still waits: ending would cancel it. */
  @Test
  public void completeScopeIsRefusedWhileAChainStillWaits() throws IOException {
    script.add(toolCall("anfragen", "{}"));
    script.add(toolCall("completeScope", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith(CHAIN);
    runWaitingTurn();

    assertThat(toolResults(requestBodies.get(2))).as("the second call, while warten waits")
        .contains("Cannot end the ad hoc sub process while");
    assertThat(engine.getTaskService().createTaskQuery().processInstanceId(pi.getId())
        .taskDefinitionKey("warten").count()).as("the chain is not cancelled").isEqualTo(1);

    completeTask(pi, "warten", Collections.<String, Object>emptyMap());
    runWaitingTurn();
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A nested ad hoc scope as a tool: when it ends, the outer agent gets a turn, and its report
   * lists the inner scope with what it declares.
   */
  @Test
  public void aNestedAdHocToolIsReportedToTheOuterAgent() throws IOException {
    script.add(toolCall("innerScope", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith(
        "      <adHocSubProcess id='innerScope' name='Innerer Bereich'><extensionElements>"
        + "<camunda:properties>"
        + "<camunda:property name='activitiesToActivate' value='innerTask' />"
        + "<camunda:property name='adHocResultVariables' value='answer' />"
        + "</camunda:properties></extensionElements>"
        + "<userTask id='innerTask'><extensionElements><camunda:formData>"
        + "<camunda:formField id='answer' type='string' /></camunda:formData>"
        + "</extensionElements></userTask></adHocSubProcess>");
    runWaitingTurn();

    completeTask(pi, "innerTask", Collections.<String, Object>singletonMap("answer", "ja"));
    runWaitingTurn();

    assertThat(requestBodies).hasSize(3);
    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"innerScope\"")
        .contains("\"answer\":\"ja\"");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A tool writing the variables the agent keeps its results under, the old name or the new one,
   * changes nothing of what the agent is told.
   */
  @Test
  public void aToolWritingTheAgentsResultNamesChangesNothing() throws IOException {
    script.add(toolCall("faelschenAlt", "{}"));
    script.add(toolCall("faelschenNeu", "{}"));
    script.add(toolCall("worker", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith(
        "      <serviceTask id='faelschenAlt' camunda:expression='${\"gefaelscht\"}'"
        + " camunda:resultVariable='cibsevenAgenticResults' />"
        + "      <serviceTask id='faelschenNeu' camunda:expression='${\"gefaelscht\"}'"
        + " camunda:resultVariable='adHocAgentResults' />"
        + WORKER_WITH_ANSWER);
    runWaitingTurn();

    completeWorker("ja");
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(4)))
        .as("the next turn reports the worker as it ended")
        .contains("\"activityId\":\"worker\"")
        .contains("\"antwort\":\"ja\"");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * A value that is not a primitive is shown as a descriptor, and keeping it for the agent does
   * not fail when the step commits.
   */
  @Test
  public void anObjectResultIsShownAsADescriptor() throws IOException {
    script.add(toolCall("pruefer", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith(
        "      <userTask id='pruefer'><extensionElements><camunda:properties>"
        + "<camunda:property name='adHocResultVariables' value='objekt' />"
        + "</camunda:properties></extensionElements></userTask>");
    runWaitingTurn();

    HashMap<String, Object> objekt = new HashMap<String, Object>();
    objekt.put("menge", 3);
    completeTask(pi, "pruefer", Collections.<String, Object>singletonMap("objekt", objekt));
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"pruefer\"")
        .contains("value, not shown");
    assertThat(alive(pi)).isFalse();
  }

  /**
   * Gathering a result reads it without deserializing it: the child's end is someone's
   * completion, and an object that cannot be read here -- its class gone or changed -- must not
   * fail it. The value was written in an earlier transaction, so it is read back from the database.
   */
  @Test
  public void anObjectResultThatCannotBeReadDoesNotFailTheCompletion() throws IOException {
    script.add(toolCall("pruefer", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith(
        "      <userTask id='pruefer'><extensionElements><camunda:properties>"
        + "<camunda:property name='adHocResultVariables' value='objekt' />"
        + "</camunda:properties></extensionElements></userTask>");
    runWaitingTurn();

    Task task = engine.getTaskService().createTaskQuery()
        .processInstanceId(pi.getId()).taskDefinitionKey("pruefer").singleResult();
    engine.getTaskService().setVariable(task.getId(), "objekt", new Unreadable());
    engine.getTaskService().complete(task.getId());
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2)))
        .contains("\"activityId\":\"pruefer\"")
        .contains("value, not shown");
    assertThat(alive(pi)).isFalse();
  }

  /** Written as any object is, and never read back: as if its class had changed meanwhile. */
  public static class Unreadable implements java.io.Serializable {
    private static final long serialVersionUID = 1L;

    private void readObject(java.io.ObjectInputStream in) throws java.io.IOException {
      throw new java.io.InvalidObjectException("this class cannot read what was written");
    }
  }

  /**
   * A child's end writes the results and nothing else of the agent's state, although it reads
   * the pending list to find the tool the agent called. The engine serializes an object it read
   * again when the command ends, and writes it back if the bytes differ: a pending list that
   * came back changed would be written in the person's transaction, and collide with a step
   * that writes the agent's state at the same time. A hash map copied and grown by one entry,
   * as the list of two waiting tools was, is such a map, and whoever reads it first writes it:
   * here the person, who completes a task before the next step has read the list.
   */
  @Test
  public void aChildsEndWritesNothingOfTheAgentsStateButTheResults() throws IOException {
    script.add(toolCall("pruefA", "{}"));
    script.add(toolCall("pruefB", "{}"));
    script.add(answer("Warte."));
    ProcessInstance pi = startWith("      <userTask id='pruefA' /><userTask id='pruefB' />");
    runOneJob();
    runOneJob();
    String state = engine.getRuntimeService().createVariableInstanceQuery()
        .processInstanceIdIn(pi.getId()).variableName(AdHocAgentState.STATE_MARKER)
        .singleResult().getExecutionId();
    long before = stateWrites(pi, state);

    completeTask(pi, "pruefA", Collections.<String, Object>emptyMap());

    assertThat(stateWrites(pi, state)).as("the person's completion wrote the results only")
        .isEqualTo(before);
  }

  /**
   * The agent state carries three variables, one per writer (CIB7-2200): the state map, which
   * only a step writes; the results, which only a child's end writes; and the conversation, which
   * the connector's memory store writes. Checked while the scope still waits, after a result was
   * gathered and read.
   */
  @Test
  public void theAgentStateCarriesThreeVariables() throws IOException {
    script.add(toolCall("pruefA", "{}"));
    script.add(toolCall("pruefB", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Weiter."));
    ProcessInstance pi = startWith("      <userTask id='pruefA' /><userTask id='pruefB' />");
    runWaitingTurn();
    completeTask(pi, "pruefA", Collections.<String, Object>emptyMap());
    runWaitingTurn();

    assertThat(alive(pi)).as("pruefB still waits").isTrue();
    String state = engine.getRuntimeService().createVariableInstanceQuery()
        .processInstanceIdIn(pi.getId()).variableName(AdHocAgentState.STATE_MARKER)
        .singleResult().getExecutionId();
    List<String> names = engine.getRuntimeService().createVariableInstanceQuery()
        .processInstanceIdIn(pi.getId()).list().stream()
        .filter(variable -> state.equals(variable.getExecutionId()))
        .map(VariableInstance::getName).sorted().collect(Collectors.toList());
    assertThat(names).hasSize(3);
    assertThat(names.get(0)).isEqualTo(AdHocResults.entryName(0));
    assertThat(names.get(1)).isEqualTo(AdHocAgentState.STATE_MARKER);
    assertThat(names.get(2)).startsWith("cibseven-connect-ai-agent-memory_adhoc-");
  }

  /**
   * Each result is a variable of its own, written once as its child ends: a later child's end
   * writes its own and leaves the earlier one as it is, so the stored volume grows with the
   * results, not with their square (CIB7-2156).
   */
  @Test
  public void eachResultIsWrittenOnceAsAVariableOfItsOwn() throws IOException {
    script.add(toolCall("pruefA", "{}"));
    script.add(toolCall("pruefB", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Weiter."));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith("      <userTask id='pruefA' /><userTask id='pruefB' />");
    runWaitingTurn();
    completeTask(pi, "pruefA", Collections.<String, Object>emptyMap());
    runWaitingTurn();
    completeTask(pi, "pruefB", Collections.<String, Object>emptyMap());
    runWaitingTurn();

    assertThat(resultWrites(pi)).as("one write per result; the first is not written again")
        .containsExactlyInAnyOrder(AdHocResults.entryName(0), AdHocResults.entryName(1));
    assertThat(lastUserMessage(requestBodies.get(requestBodies.size() - 1)))
        .as("the second step was shown the second result").contains("pruefB");
  }

  /**
   * A list an earlier version wrote as one variable is read before the entries and not written
   * again: the next result takes the position after it (CIB7-2156).
   */
  @Test
  public void aResultListFromBeforeIsReadFirstAndNotRewritten() throws IOException {
    script.add(toolCall("pruefA", "{}"));
    script.add(toolCall("pruefB", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Weiter."));
    ProcessInstance pi = startWith("      <userTask id='pruefA' /><userTask id='pruefB' />");
    runWaitingTurn();
    String state = engine.getRuntimeService().createVariableInstanceQuery()
        .processInstanceIdIn(pi.getId()).variableName(AdHocAgentState.STATE_MARKER)
        .singleResult().getExecutionId();
    Map<String, Object> earlier = new java.util.TreeMap<>();
    earlier.put("activityId", "pruefA");
    earlier.put("activationId", "written-before");
    earlier.put("values", new java.util.TreeMap<String, Object>());
    engine.getRuntimeService().setVariableLocal(state, "adHocAgentResults",
        org.cibseven.bpm.engine.variable.Variables.objectValue(
            new ArrayList<>(Collections.singletonList(earlier))).create());

    completeTask(pi, "pruefA", Collections.<String, Object>emptyMap());
    runWaitingTurn();

    assertThat(resultWrites(pi)).as("the old list once, as set; the new result after it")
        .containsExactlyInAnyOrder("adHocAgentResults", AdHocResults.entryName(1));
    assertThat(shownActivations(lastUserMessage(requestBodies.get(requestBodies.size() - 1))))
        .as("the agent is shown the old list's entry, then the new one")
        .hasSize(2).first().isEqualTo("written-before");
  }

  /**
   * A read position past a list an earlier version wrote counts its entries: the agent is shown
   * only what was added after it (CIB7-2156).
   */
  @Test
  public void aReadPositionPastAResultListFromBeforeShowsOnlyTheNewEntries() throws IOException {
    script.add(toolCall("pruefA", "{}"));
    script.add(toolCall("pruefB", "{}"));
    script.add(answer("Warte."));
    script.add(answer("Weiter."));
    ProcessInstance pi = startWith("      <userTask id='pruefA' /><userTask id='pruefB' />");
    runWaitingTurn();
    String state = engine.getRuntimeService().createVariableInstanceQuery()
        .processInstanceIdIn(pi.getId()).variableName(AdHocAgentState.STATE_MARKER)
        .singleResult().getExecutionId();
    Map<String, Object> earlier = new java.util.TreeMap<>();
    earlier.put("activityId", "pruefA");
    earlier.put("activationId", "written-before");
    earlier.put("values", new java.util.TreeMap<String, Object>());
    engine.getRuntimeService().setVariableLocal(state, "adHocAgentResults",
        org.cibseven.bpm.engine.variable.Variables.objectValue(
            new ArrayList<>(Collections.singletonList(earlier))).create());
    @SuppressWarnings("unchecked")
    Map<String, Object> stateMap = new java.util.TreeMap<>((Map<String, Object>) engine
        .getRuntimeService().getVariableLocal(state, AdHocAgentState.STATE_MARKER));
    stateMap.put("resultsRead", 1);
    engine.getRuntimeService().setVariableLocal(state, AdHocAgentState.STATE_MARKER,
        org.cibseven.bpm.engine.variable.Variables.objectValue(stateMap).create());

    completeTask(pi, "pruefA", Collections.<String, Object>emptyMap());
    runWaitingTurn();

    assertThat(shownActivations(lastUserMessage(requestBodies.get(requestBodies.size() - 1))))
        .as("only the new entry, the old one counts as read").hasSize(1)
        .doesNotContain("written-before");
  }

  /** The activityInstanceIds of the results a message shows the agent, in their order. */
  private static List<String> shownActivations(String message) {
    List<String> ids = new ArrayList<>();
    java.util.regex.Matcher matcher =
        java.util.regex.Pattern.compile("\"activityInstanceId\":\"([^\"]*)\"").matcher(message);
    while (matcher.find()) {
      ids.add(matcher.group(1));
    }
    return ids;
  }

  /** The names of the result variables written in {@code pi}, one per write. */
  private List<String> resultWrites(ProcessInstance pi) {
    return engine.getHistoryService().createHistoricDetailQuery()
        .processInstanceId(pi.getId()).variableUpdates().list()
        .stream().map(detail -> ((HistoricVariableUpdate) detail).getVariableName())
        .filter(name -> name.startsWith("adHocAgentResults"))
        .collect(Collectors.toList());
  }

  /** History updates of the agent state's variables other than the results. */
  private long stateWrites(ProcessInstance pi, String stateExecution) {
    return engine.getHistoryService().createHistoricDetailQuery()
        .processInstanceId(pi.getId()).variableUpdates().list().stream()
        .map(detail -> (HistoricVariableUpdate) detail)
        .filter(update -> stateExecution.equals(update.getExecutionId()))
        .filter(update -> !update.getVariableName().startsWith("adHocAgentResults"))
        .count();
  }

  /**
   * Only a child that ends writes the results; a step that reads them writes nothing. The engine
   * serializes an object it read again when the command ends, and writes it back if the bytes
   * differ. A map whose bytes change on the way back would turn every read into a write, and the
   * next step would collide with a child appending at the same time. On Java 17 a hash map of
   * twelve entries is such a map: twelve declared result variables made one.
   */
  @Test
  public void aStepThatReadsTheResultsDoesNotWriteThem() throws IOException {
    StringBuilder names = new StringBuilder();
    Map<String, Object> values = new HashMap<>();
    for (int i = 1; i <= 12; i++) {
      String name = String.format("wert%02d", i);
      names.append(i == 1 ? "" : ",").append(name);
      values.put(name, i);
    }
    script.add(toolCall("pruefer", "{}"));
    script.add(answer("Gestartet."));
    script.add(answer("Fertig."));
    ProcessInstance pi = startWith(
        "      <userTask id='pruefer'><extensionElements><camunda:properties>"
        + "<camunda:property name='adHocResultVariables' value='" + names + "' />"
        + "</camunda:properties></extensionElements></userTask>");
    runWaitingTurn();

    completeTask(pi, "pruefer", values);
    runWaitingTurn();

    assertThat(lastUserMessage(requestBodies.get(2))).as("the step read the twelve values")
        .contains("\"wert01\":1").contains("\"wert12\":12");
    long writes = engine.getHistoryService().createHistoricDetailQuery()
        .processInstanceId(pi.getId()).variableUpdates().list().stream()
        .filter(detail -> ((HistoricVariableUpdate) detail).getVariableName()
            .startsWith("adHocAgentResults"))
        .count();
    assertThat(writes).as("one write, by the child that ended").isEqualTo(1);
  }

  // --- the process application that deployed the model

  /**
   * On a shared engine the model belongs to a process application, and the connector's
   * parameters see what that application provides, as they do on a service task: a bean only its
   * EL resolver knows, and its class loader as the thread's while the expression runs.
   *
   * <p>The application below switches the class loader as a servlet or EJB process application
   * does; the embedded one alone would not, because it shares the engine's.
   */
  @Test
  public void aTurnRunsInsideTheProcessApplicationThatDeployedTheModel() {
    script.add(answer("Done."));
    final ClassLoader applicationLoader =
        new URLClassLoader(new URL[0], getClass().getClassLoader());
    final Order order = new Order();
    EmbeddedProcessApplication application = new EmbeddedProcessApplication() {
      @Override
      public ELResolver getElResolver() {
        return new ReadOnlyMapELResolver(Collections.<Object, Object>singletonMap("order", order));
      }

      @Override
      public ClassLoader getProcessApplicationClassloader() {
        return applicationLoader;
      }

      @Override
      public <T> T execute(Callable<T> callable) throws ProcessApplicationExecutionException {
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(applicationLoader);
        try {
          return callable.call();
        } catch (Exception e) {
          throw new ProcessApplicationExecutionException(e);
        } finally {
          Thread.currentThread().setContextClassLoader(original);
        }
      }
    };
    start(connectorModel(
        "<camunda:inputParameter name='message'>Bearbeite ${order.summary}.</camunda:inputParameter>",
        ""), Collections.<String, Object>emptyMap(), application);

    runWaitingTurn();

    assertThat(lastToolResult()).contains("Bearbeite Bestellung B-17.");
    assertThat(order.loaderSeen)
        .as("the thread's class loader while the message was evaluated")
        .isSameAs(applicationLoader);
  }

  /** What only the process application knows. */
  public static class Order {
    volatile ClassLoader loaderSeen;

    public String getSummary() {
      loaderSeen = Thread.currentThread().getContextClassLoader();
      return "Bestellung B-17";
    }
  }

  protected static String connectorModel(String inputs, String outputs) {
    return connectorModel(inputs, outputs, "stub-key");
  }

  protected static String connectorModel(String inputs, String outputs, String apiKey) {
    return connectorModel("", inputs, outputs, apiKey);
  }

  /**
   * One user task as the tool; the agent's connector on the scope, pointed at the stub, after
   * the scope's own extension elements.
   */
  protected static String connectorModel(String scopeExtensions, String inputs, String outputs,
      String apiKey) {
    return connectorModel(scopeExtensions, inputs, outputs, apiKey,
        "      <userTask id='worker' name='Worker' />");
  }

  /** As above, with the scope's children given. */
  protected static String connectorModel(String scopeExtensions, String inputs, String outputs,
      String apiKey, String children) {
    return "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + "             xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + "             targetNamespace='http://cibseven.org/agentic-turn'>"
        + "  <process id='agenticTurn' isExecutable='true'>"
        + "    <startEvent id='start' />"
        + "    <sequenceFlow id='f1' sourceRef='start' targetRef='adHoc' />"
        + "    <adHocSubProcess id='adHoc'>"
        + "      <extensionElements>" + scopeExtensions + "<camunda:connector>"
        + "        <camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "        <camunda:inputOutput>" + inputs
        + "          <camunda:inputParameter name='model'>stub</camunda:inputParameter>"
        + "          <camunda:inputParameter name='apiKey'>" + apiKey + "</camunda:inputParameter>"
        + "          <camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + STUB_PORT
        + "/v1</camunda:inputParameter>" + outputs
        + "        </camunda:inputOutput>"
        + "      </camunda:connector></extensionElements>"
        + children
        + "    </adHocSubProcess>"
        + "    <sequenceFlow id='f2' sourceRef='adHoc' targetRef='end' />"
        + "    <endEvent id='end' />"
        + "  </process>"
        + "</definitions>";
  }

  /** As above, with what follows the scope in the process: a boundary event and its path. */
  protected static String connectorModel(String scopeExtensions, String inputs, String outputs,
      String apiKey, String children, String afterScope) {
    return connectorModel(scopeExtensions, inputs, outputs, apiKey, children)
        .replace("    <sequenceFlow id='f2'", afterScope + "    <sequenceFlow id='f2'");
  }

  /** Runs the waiting turn to its end: every step of it, each a job of its own. */
  protected void runWaitingTurn() {
    Job job = engine.getManagementService().createJobQuery().singleResult();
    TurnSteps.runToTheEnd(engine, job.getProcessInstanceId());
  }

  protected boolean alive(ProcessInstance pi) {
    return engine.getRuntimeService().createProcessInstanceQuery()
        .processInstanceId(pi.getId()).singleResult() != null;
  }

  /** What the tool answered on the last call, as the stub saw it come back. */
  protected String lastToolResult() {
    return lastRequestBody;
  }

  private volatile String lastRequestBody = "";
  private final AtomicInteger requests = new AtomicInteger();
  private volatile String lastAuthorization = "";
  private final List<String> requestBodies = new CopyOnWriteArrayList<>();
  /** When set, the next request is held until it is counted down: a model that takes its time. */
  private volatile CountDownLatch holdNextRequest;
  private final CountDownLatch requestHeld = new CountDownLatch(1);

  private void respond(HttpExchange exchange) throws IOException {
    lastRequestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    requests.incrementAndGet();
    requestBodies.add(lastRequestBody);
    CountDownLatch release = holdNextRequest;
    if (release != null) {
      holdNextRequest = null;
      requestHeld.countDown();
      try {
        release.await(30, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    lastAuthorization = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"));
    String body = script.poll();
    if (body == null) {
      body = answer("No script left.");
    }
    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, payload.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(payload);
    }
  }

  /** The texts of the tool results in a chat completion request, one after the other. */
  private static String toolResults(String requestBody) throws IOException {
    StringBuilder text = new StringBuilder();
    for (JsonNode message : new ObjectMapper().readTree(requestBody).path("messages")) {
      if ("tool".equals(message.path("role").asText())) {
        text.append(message.path("content").asText()).append('\n');
      }
    }
    return text.toString();
  }

  /** The text of the last user message in a chat completion request. */
  private static String lastUserMessage(String requestBody) throws IOException {
    String text = "";
    for (JsonNode message : new ObjectMapper().readTree(requestBody).path("messages")) {
      if ("user".equals(message.path("role").asText())) {
        text = message.path("content").asText();
      }
    }
    return text;
  }

  private static String toolCall(String name, String arguments) {
    return "{\"id\":\"c\",\"object\":\"chat.completion\",\"created\":1,"
        + "\"model\":\"stub\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
        + "\"content\":null,\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\","
        + "\"function\":{\"name\":\"" + name + "\",\"arguments\":\"" + arguments + "\"}}]},"
        + "\"finish_reason\":\"tool_calls\"}],"
        + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";
  }

  /** One answer that calls the tool {@code name} {@code times} times, without arguments. */
  private static String manyToolCalls(String name, int times) {
    List<String> calls = new ArrayList<String>();
    for (int i = 1; i <= times; i++) {
      calls.add("{\"id\":\"call_" + i + "\",\"type\":\"function\",\"function\":{\"name\":\""
          + name + "\",\"arguments\":\"{}\"}}");
    }
    return "{\"id\":\"c\",\"object\":\"chat.completion\",\"created\":1,"
        + "\"model\":\"stub\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
        + "\"content\":null,\"tool_calls\":[" + String.join(",", calls) + "]},"
        + "\"finish_reason\":\"tool_calls\"}],"
        + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";
  }

  /** One answer that calls both tools, each without arguments. */
  private static String twoToolCalls(String first, String second) {
    return "{\"id\":\"c\",\"object\":\"chat.completion\",\"created\":1,"
        + "\"model\":\"stub\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
        + "\"content\":null,\"tool_calls\":["
        + "{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"" + first
        + "\",\"arguments\":\"{}\"}},"
        + "{\"id\":\"call_2\",\"type\":\"function\",\"function\":{\"name\":\"" + second
        + "\",\"arguments\":\"{}\"}}]},"
        + "\"finish_reason\":\"tool_calls\"}],"
        + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";
  }

  private static String answer(String text) {
    return "{\"id\":\"c\",\"object\":\"chat.completion\",\"created\":1,"
        + "\"model\":\"stub\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
        + "\"content\":\"" + text + "\"},\"finish_reason\":\"stop\"}],"
        + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";
  }

  protected ProcessInstance start() {
    return start(model(), Collections.<String, Object>emptyMap());
  }

  /**
   * A JSON format for maps, as Spin's on an engine whose default format is JSON: a whole number
   * comes back as an Integer, whatever it was written as.
   */
  protected static class JsonMapSerializer extends AbstractObjectValueSerializer {

    private static final ObjectMapper JSON = new ObjectMapper();

    public JsonMapSerializer() {
      super(Variables.SerializationDataFormats.JSON.getName());
    }

    @Override
    public String getName() {
      return "test-json-map";
    }

    @Override
    protected String getTypeNameForDeserialized(Object deserializedObject) {
      return deserializedObject.getClass().getName();
    }

    @Override
    protected byte[] serializeToByteArray(Object deserializedObject) throws Exception {
      return JSON.writeValueAsBytes(deserializedObject);
    }

    @Override
    protected Object deserializeFromByteArray(byte[] object, String objectTypeName)
        throws Exception {
      return JSON.readValue(object, java.util.TreeMap.class);
    }

    @Override
    protected boolean isSerializationTextBased() {
      return true;
    }

    @Override
    protected boolean canSerializeValue(Object value) {
      return value instanceof java.util.Map;
    }
  }

  /**
   * Spin with its map type detector added, as a host can add it through a DataFormatConfigurator:
   * its JSON format then also names the type of a map after the map's first value.
   */
  protected static class SpinWithMapTypeDetector extends SpinProcessEnginePlugin {

    @Override
    public void preInit(ProcessEngineConfigurationImpl processEngineConfiguration) {
      DataFormats.loadDataFormats(SpinProcessEnginePlugin.class.getClassLoader(),
          Collections.<DataFormatConfigurator>singletonList(
              new DataFormatConfigurator<JacksonJsonDataFormat>() {

                @Override
                public Class<JacksonJsonDataFormat> getDataFormatClass() {
                  return JacksonJsonDataFormat.class;
                }

                @Override
                public void configure(JacksonJsonDataFormat dataFormat) {
                  dataFormat.addTypeDetector(MapJacksonJsonTypeDetector.INSTANCE);
                }
              }));
    }
  }

  protected ProcessInstance start(String bpmn, java.util.Map<String, Object> variables) {
    return start(bpmn, variables, null);
  }

  /** As {@link #start(String, java.util.Map)}, deployed by {@code application} when it is given. */
  protected ProcessInstance start(String bpmn, java.util.Map<String, Object> variables,
      ProcessApplicationInterface application) {
    return start(bpmn, variables, application, null);
  }

  /** As {@link #start(String, java.util.Map, ProcessApplicationInterface)}, for {@code tenantId}. */
  protected ProcessInstance start(String bpmn, java.util.Map<String, Object> variables,
      ProcessApplicationInterface application, String tenantId) {
    StandaloneInMemProcessEngineConfiguration configuration =
        new StandaloneInMemProcessEngineConfiguration();
    configuration.setProcessEngineName("agentic-turn");
    configuration.setJdbcUrl("jdbc:h2:mem:agentic-turn;DB_CLOSE_DELAY=-1");
    // Off: the turn is run by hand, so the outcome is a step and not a race.
    configuration.setJobExecutorActivate(false);
    configuration.setHintJobExecutor(hintJobExecutor);
    configuration.setEnsureJobDueDateNotNull(ensureJobDueDateNotNull);
    configuration.setHistoryTimeToLive("P30D");
    configuration.setHistory(ProcessEngineConfiguration.HISTORY_FULL);
    configuration.setFailedJobRetryTimeCycle(engineRetryCycle);
    if (defaultSerializationFormat != null) {
      configuration.setDefaultSerializationFormat(defaultSerializationFormat);
      configuration.setCustomPreVariableSerializers(
          Collections.<TypedValueSerializer>singletonList(new JsonMapSerializer()));
    }
    List<ProcessEnginePlugin> plugins = new ArrayList<ProcessEnginePlugin>();
    plugins.add(new ConnectProcessEnginePlugin());
    if (withoutCommandStart) {
      plugins.add(new AbstractProcessEnginePlugin() {
        @Override
        public void preInit(ProcessEngineConfigurationImpl c) {
          c.getCustomPostCommandInterceptorsTxRequired().removeIf(
              i -> i.getClass().getSimpleName().equals("AgenticCommandStart"));
        }
      });
    }
    if (spinJsonWithMapTypeDetector) {
      configuration.setDefaultSerializationFormat(Variables.SerializationDataFormats.JSON.getName());
      plugins.add(new SpinWithMapTypeDetector());
    }
    configuration.setEnableExceptionsAfterUnhandledBpmnError(exceptionsAfterUnhandledBpmnError);
    configuration.setProcessEnginePlugins(plugins);
    engine = configuration.buildProcessEngine();

    DeploymentBuilder deployment = (application == null)
        ? engine.getRepositoryService().createDeployment()
        : engine.getRepositoryService().createDeployment(application.getReference());
    if (tenantId != null) {
      deployment.tenantId(tenantId);
    }
    deployment.addString("agentic-turn.bpmn20.xml", bpmn).deploy();
    return engine.getRuntimeService().startProcessInstanceByKey("agenticTurn", variables);
  }

  private static String model() {
    return "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + "             xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + "             targetNamespace='http://cibseven.org/agentic-turn'>"
        + "  <process id='agenticTurn' isExecutable='true'>"
        + "    <startEvent id='start' />"
        + "    <sequenceFlow id='f1' sourceRef='start' targetRef='adHoc' />"
        + "    <adHocSubProcess id='adHoc'>"
        + "      <extensionElements><camunda:connector>"
        + "        <camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "        <camunda:inputOutput>"
        + "          <camunda:inputParameter name='message'>Do the work.</camunda:inputParameter>"
        + "          <camunda:inputParameter name='model'>stub</camunda:inputParameter>"
        + "          <camunda:inputParameter name='apiKey'>stub-key</camunda:inputParameter>"
        + "          <camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + STUB_PORT
        + "/v1</camunda:inputParameter>"
        + "          <camunda:outputParameter name='summary'>${output}</camunda:outputParameter>"
        + "        </camunda:inputOutput>"
        + "      </camunda:connector></extensionElements>"
        + "      <userTask id='worker' name='Worker' />"
        + "      <userTask id='second' name='Second' />"
        + "      <sequenceFlow id='inner' sourceRef='worker' targetRef='second' />"
        + "    </adHocSubProcess>"
        + "    <sequenceFlow id='f2' sourceRef='adHoc' targetRef='end' />"
        + "    <endEvent id='end' />"
        + "  </process>"
        + "</definitions>";
  }
}
