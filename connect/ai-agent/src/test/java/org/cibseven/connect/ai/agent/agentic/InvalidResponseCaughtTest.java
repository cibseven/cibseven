/*
 * Copyright CIB software GmbH and/or licensed to CIB software GmbH
 * under one or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information regarding copyright
 * ownership. CIB software licenses this file to you under the Apache License,
 * Version 2.0; you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.cibseven.connect.ai.agent.agentic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;

import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.ProcessEngineException;
import org.cibseven.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.cibseven.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.cibseven.bpm.engine.impl.persistence.deploy.cache.DeploymentCache;
import org.cibseven.bpm.engine.impl.persistence.entity.ProcessDefinitionEntity;
import org.cibseven.connect.plugin.impl.ConnectProcessEnginePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * An AI agent service task with a {@code responseSchema} throws the BPMN error
 * {@code invalidResponse} for an invalid answer, and the engine ends the path as if the task had
 * completed when nothing catches it (CIB7-2170): such a model does not deploy.
 */
public class InvalidResponseCaughtTest {

  protected ProcessEngine engine;
  protected ProcessEngineConfigurationImpl config;

  @BeforeEach
  public void setUp() {
    config = new StandaloneInMemProcessEngineConfiguration();
    config.setProcessEngineName("invalid-response-caught");
    config.setJdbcUrl("jdbc:h2:mem:invalidResponseCaught;DB_CLOSE_DELAY=1000");
    config.setJobExecutorActivate(false);
    config.setEnforceHistoryTimeToLive(false);
    config.setProcessEnginePlugins(
        Collections.singletonList(new ConnectProcessEnginePlugin()));
    engine = config.buildProcessEngine();
  }

  @AfterEach
  public void tearDown() {
    engine.close();
  }

  @Test
  public void refusesATaskWithASchemaNothingCatches() {
    String model = process(task(SCHEMA, ""));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'agent': it has a responseSchema, but nothing catches"
            + " the BPMN error invalidResponse")
        .hasMessageContaining("cibseven.agent.invalidResponse");
  }

  @Test
  public void refusesATaskWhoseBoundaryEventCatchesAnotherCode() {
    String model = process(task(SCHEMA, "") + boundary("agent", "otherError"));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("nothing catches the BPMN error invalidResponse");
  }

  /** A schema from an expression may be there at run time: the task needs a handler as well. */
  @Test
  public void refusesATaskWithASchemaFromAnExpressionNothingCatches() {
    String model = process(task("${schema}", ""));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("nothing catches the BPMN error invalidResponse");
  }

  /** So may one a script or a map builds. */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {
      "<camunda:script scriptFormat='groovy'>'{\"type\": \"object\"}'</camunda:script>",
      "<camunda:map><camunda:entry key='type'>object</camunda:entry></camunda:map>",
      "<camunda:list><camunda:value>object</camunda:value></camunda:list>"})
  public void refusesATaskWithASchemaFromAnElementNothingCatches(String schema) {
    String model = process(task(schema, ""));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("nothing catches the BPMN error invalidResponse");
  }

  @Test
  public void acceptsABoundaryEventForInvalidResponse() {
    deploy(process(task(SCHEMA, "") + boundary("agent", "invalidResponse")));
  }

  @Test
  public void acceptsABoundaryEventThatCatchesEveryError() {
    deploy(process(task(SCHEMA, "") + boundary("agent", null)));
  }

  @Test
  public void acceptsABoundaryEventOnASubProcessAroundTheTask() {
    deploy(process("<subProcess id='around'><startEvent id='innerStart' />"
        + "<sequenceFlow id='i1' sourceRef='innerStart' targetRef='agent' />"
        + task(SCHEMA, "")
        + "<sequenceFlow id='i2' sourceRef='agent' targetRef='innerEnd' />"
        + "<endEvent id='innerEnd' /></subProcess>"
        + boundary("around", "invalidResponse"), "around"));
  }

  @Test
  public void acceptsAnErrorEventSubProcessOfTheProcess() {
    deploy(process(task(SCHEMA, "")
        + "<subProcess id='onInvalid' triggeredByEvent='true'>"
        + "<startEvent id='invalidStart'><errorEventDefinition errorRef='invalidResponse' />"
        + "</startEvent><sequenceFlow id='e1' sourceRef='invalidStart' targetRef='invalidEnd' />"
        + "<endEvent id='invalidEnd' /></subProcess>"));
  }

  @Test
  public void acceptsAMultiInstanceTaskWithABoundaryEvent() {
    deploy(process(task(SCHEMA, "").replace("</serviceTask>",
        "<multiInstanceLoopCharacteristics isSequential='true'>"
        + "<loopCardinality>2</loopCardinality></multiInstanceLoopCharacteristics></serviceTask>")
        + boundary("agent", "invalidResponse")));
  }

  @Test
  public void acceptsATaskWithoutASchemaOrWithAnEmptyOne() {
    deploy(process(task(null, "")));
    deploy(process(task("", "")));
    deploy(process(task("   ", "")));
  }

  /** A calling process catches it on its call activity, which the check cannot see. */
  @Test
  public void acceptsATaskWhoseCallerCatchesTheError() {
    deploy(process(task(SCHEMA, property(" caughtByCaller "))));
  }

  /** The template's default choice writes the property empty: the task is checked. */
  @Test
  public void refusesATaskWithAnEmptyPropertyNothingCatches() {
    String model = process(task(SCHEMA, property("")));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("nothing catches the BPMN error invalidResponse");
  }

  /**
   * The engine skips an error event sub process the task is inside of, which would catch its own
   * error: a repair agent in the sub process that handles invalidResponse needs a handler of its
   * own.
   */
  @Test
  public void refusesATaskInsideTheErrorEventSubProcessThatCatchesItsCode() {
    String model = process(SIMPLE_TASK
        + "<subProcess id='onInvalid' triggeredByEvent='true'>"
        + "<startEvent id='invalidStart'><errorEventDefinition /></startEvent>"
        + "<sequenceFlow id='e1' sourceRef='invalidStart' targetRef='agent' />"
        + task(SCHEMA, "")
        + "<sequenceFlow id='e2' sourceRef='agent' targetRef='invalidEnd' />"
        + "<endEvent id='invalidEnd' /></subProcess>", "simple");

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'agent': it has a responseSchema, but nothing catches"
            + " the BPMN error invalidResponse");
  }

  /** The same repair agent deploys once something outside its own sub process catches it. */
  @Test
  public void acceptsATaskInsideAnErrorEventSubProcessWithAHandlerOutsideIt() {
    deploy(process(SIMPLE_TASK
        + "<subProcess id='around'><startEvent id='aroundStart' />"
        + "<sequenceFlow id='a1' sourceRef='aroundStart' targetRef='aroundEnd' />"
        + "<endEvent id='aroundEnd' />"
        + "<subProcess id='onInvalid' triggeredByEvent='true'>"
        + "<startEvent id='invalidStart'><errorEventDefinition /></startEvent>"
        + "<sequenceFlow id='e1' sourceRef='invalidStart' targetRef='agent' />"
        + task(SCHEMA, "")
        + "<sequenceFlow id='e2' sourceRef='agent' targetRef='invalidEnd' />"
        + "<endEvent id='invalidEnd' /></subProcess></subProcess>"
        + "<subProcess id='onInvalidOutside' triggeredByEvent='true'>"
        + "<startEvent id='outsideStart'><errorEventDefinition errorRef='invalidResponse' />"
        + "</startEvent><sequenceFlow id='o1' sourceRef='outsideStart' targetRef='outsideEnd' />"
        + "<endEvent id='outsideEnd' /></subProcess>", "simple"));
  }

  /** An AI agent task as a tool of an agentic ad hoc sub process is checked as any other. */
  @Test
  public void checksAToolOfAnAgenticScope() {
    String refused = process(agenticScope(task(SCHEMA, "")), "scope");
    assertThatThrownBy(() -> deploy(refused))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'agent'");

    deploy(process(agenticScope(task(SCHEMA, "")
        + "<boundaryEvent id='toolCaught' attachedToRef='agent'>"
        + "<errorEventDefinition errorRef='invalidResponse' /></boundaryEvent>"), "scope"));
    deploy(process(agenticScope(task(SCHEMA, "")) + boundary("scope", null), "scope"));
  }

  @Test
  public void refusesAnUnknownValueOfTheProperty() {
    String model = process(task(SCHEMA, property("ignore")) + boundary("agent", null));

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("'ignore' is not a value of cibseven.agent.invalidResponse");
  }

  /** The engine then turns an error nothing catches into an exception, no silent end. */
  @Test
  public void acceptsAnyTaskWhenUnhandledBpmnErrorsAreExceptions() {
    config.setEnableExceptionsAfterUnhandledBpmnError(true);

    deploy(process(task(SCHEMA, "")));
  }

  /** A definition deployed before the check is parsed again without a refusal. */
  @Test
  public void aDefinitionParsedAgainIsNotRefused() {
    config.setEnableExceptionsAfterUnhandledBpmnError(true);
    deploy(process(task(SCHEMA, "")));
    config.setEnableExceptionsAfterUnhandledBpmnError(false);
    final String definitionId = engine.getRepositoryService().createProcessDefinitionQuery()
        .singleResult().getId();

    ProcessDefinitionEntity definition = config.getCommandExecutorTxRequired().execute(ctx -> {
      DeploymentCache cache = ctx.getProcessEngineConfiguration().getDeploymentCache();
      cache.discardProcessDefinitionCache();
      return cache.findDeployedProcessDefinitionById(definitionId);
    });

    assertThat(definition.findActivity("agent")).isNotNull();
  }

  private static final String SCHEMA = "{\"type\": \"object\"}";

  /** A task that only waits, for a process whose agent sits elsewhere. */
  private static final String SIMPLE_TASK = "<userTask id='simple' />";

  /** An agentic ad hoc sub process 'scope' with {@code children}. */
  private static String agenticScope(String children) {
    return "<adHocSubProcess id='scope'><extensionElements><camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId><camunda:inputOutput>"
        + "<camunda:inputParameter name='message'>Work.</camunda:inputParameter>"
        + "</camunda:inputOutput></camunda:connector></extensionElements>" + children
        + "</adHocSubProcess>";
  }

  private void deploy(String model) {
    engine.getRepositoryService().createDeployment()
        .addString("invalid-response.bpmn20.xml", model).deploy();
  }

  /** The agent's service task, with {@code schema} as its responseSchema unless it is null. */
  private static String task(String schema, String extensions) {
    return "<serviceTask id='agent'><extensionElements>" + extensions
        + "<camunda:connector><camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "<camunda:inputOutput>"
        + "<camunda:inputParameter name='message'>Decide.</camunda:inputParameter>"
        + (schema == null ? ""
            : "<camunda:inputParameter name='responseSchema'>" + schema
                + "</camunda:inputParameter>")
        + "<camunda:outputParameter name='agentOutput'>${output}</camunda:outputParameter>"
        + "</camunda:inputOutput></camunda:connector></extensionElements></serviceTask>";
  }

  private static String property(String value) {
    return "<camunda:properties><camunda:property name='cibseven.agent.invalidResponse' value='"
        + value + "' /></camunda:properties>";
  }

  /** A boundary error event on {@code attachedTo}, for {@code code} or every error when null. */
  private static String boundary(String attachedTo, String code) {
    return "<boundaryEvent id='caught' attachedToRef='" + attachedTo + "'><errorEventDefinition"
        + (code == null ? "" : " errorRef='" + code + "'") + " /></boundaryEvent>"
        + "<sequenceFlow id='c1' sourceRef='caught' targetRef='end' />";
  }

  private static String process(String flow) {
    return process(flow, "agent");
  }

  /** The process around {@code flow}: from its start to {@code first} and on to the end. */
  private static String process(String flow, String first) {
    return "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/invalid-response'>"
        + "<error id='invalidResponse' errorCode='invalidResponse' />"
        + "<error id='otherError' errorCode='otherError' />"
        + "<process id='invalidResponseCaught' isExecutable='true'>"
        + "<startEvent id='start' />"
        + "<sequenceFlow id='f1' sourceRef='start' targetRef='" + first + "' />"
        + flow
        + "<sequenceFlow id='f2' sourceRef='" + first + "' targetRef='end' />"
        + "<endEvent id='end' />"
        + "</process></definitions>";
  }
}
