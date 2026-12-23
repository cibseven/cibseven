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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.cibseven.bpm.engine.ActivityTypes;
import org.cibseven.bpm.engine.BpmnParseException;
import org.cibseven.bpm.engine.delegate.DelegateExecution;
import org.cibseven.bpm.engine.delegate.ExecutionListener;
import org.cibseven.bpm.engine.delegate.VariableScope;
import org.cibseven.bpm.engine.impl.Condition;
import org.cibseven.bpm.engine.impl.bpmn.behavior.AdHocSubProcessActivityBehavior;
import org.cibseven.bpm.engine.impl.bpmn.behavior.CallableElementActivityBehavior;
import org.cibseven.bpm.engine.impl.bpmn.behavior.ClassDelegateActivityBehavior;
import org.cibseven.bpm.engine.impl.bpmn.behavior.CustomActivityBehavior;
import org.cibseven.bpm.engine.impl.bpmn.behavior.ExternalTaskActivityBehavior;
import org.cibseven.bpm.engine.impl.bpmn.behavior.ServiceTaskDelegateExpressionActivityBehavior;
import org.cibseven.bpm.engine.impl.bpmn.behavior.MultiInstanceActivityBehavior;
import org.cibseven.bpm.engine.impl.bpmn.behavior.ParallelMultiInstanceActivityBehavior;
import org.cibseven.bpm.engine.impl.bpmn.helper.BpmnProperties;
import org.cibseven.bpm.engine.impl.bpmn.parser.AbstractBpmnParseListener;
import org.cibseven.bpm.engine.impl.bpmn.parser.BpmnParse;
import org.cibseven.bpm.engine.impl.bpmn.parser.BpmnParseUtil;
import org.cibseven.bpm.engine.impl.bpmn.parser.ErrorEventDefinition;
import org.cibseven.bpm.engine.impl.context.Context;
import org.cibseven.bpm.engine.impl.core.model.PropertyKey;
import org.cibseven.bpm.engine.impl.core.variable.mapping.InputParameter;
import org.cibseven.bpm.engine.impl.core.variable.mapping.IoMapping;
import org.cibseven.bpm.engine.impl.core.variable.mapping.value.NullValueProvider;
import org.cibseven.bpm.engine.impl.interceptor.CommandContext;
import org.cibseven.bpm.engine.impl.persistence.entity.DeploymentEntity;
import org.cibseven.bpm.engine.impl.persistence.entity.ProcessDefinitionEntity;
import org.cibseven.bpm.engine.impl.pvm.process.ActivityImpl;
import org.cibseven.bpm.engine.impl.pvm.process.ActivityStartBehavior;
import org.cibseven.bpm.engine.impl.pvm.process.ProcessDefinitionImpl;
import org.cibseven.bpm.engine.impl.pvm.process.ScopeImpl;
import org.cibseven.bpm.engine.impl.util.xml.Element;
import org.cibseven.bpm.impl.juel.TreeBuilderException;
import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.ai.agent.AgentConnectorConstants;
import org.cibseven.connect.ai.agent.impl.AgentConnectorException;
import org.cibseven.connect.ai.agent.impl.AgentRequestImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns an agentic ad hoc sub process into one whose turns are driven by a job: parks it, records
 * its configuration, and attaches what schedules the turns: a start listener and a trigger the
 * scope's behaviour tells of every child that ends.
 *
 * <p>A scope is agentic when it carries the AI agent's connector, {@code camunda:connector} with
 * the id {@code cibseven-ai-agent} -- the same element and the same input parameters as an AI
 * agent service task, evaluated on every turn instead of once. Only the agent's limits and
 * settings stay properties of the scope.
 *
 * <p>Every other trace of an agent on a sub process -- the agent's element template, its limits
 * and settings, its connector on the wrong element -- without a scope the agent can run refuses the deployment,
 * saying why and what to do. A modeler drops a connector it does not expect on a sub process when
 * the element is copied or its type is changed; without this check such a scope would deploy as a
 * plain ad hoc scope and wait for ever.
 *
 * <p>In every process it parses, agentic or not, it also refuses a call of the expression function
 * {@code toolParameter} that no agentic scope reads (CIB7-2136): the function resolves on every
 * engine, and such a call would deploy and fail when it runs.
 *
 * <p>Of an AI agent service task it records the names of the connector's output parameters, for
 * the agent's response to find the AI-output marker among them (CIB7-2819). With a
 * {@code responseSchema} it refuses the task when nothing catches its BPMN error
 * {@code invalidResponse} (CIB7-2170). It checks what a refused model call does there
 * ({@code onModelRefusal}): a value it does not take, one that is no fixed text (an
 * expression, a script, a list or a map), and a BPMN error nothing in the process
 * catches, refuse the deployment.
 *
 * <p>Each of these refuses a new deployment only. A definition parsed again from a deployment
 * made while the agent was off, after a restart, a cache eviction or on another node, is not
 * refused: that would stop every instance of it. Its refusals are logged instead, and it loads
 * without what they refuse: a scope no agent can run as the plain scope it was deployed as, a
 * broken tool or setting left out (CIB7-2136, CIB7-2367). A check added after a release leaves
 * out the part, never the agent: see {@link AgenticToolCatalogParser.Parsing}.
 *
 * <p>Registered as a <em>post</em> parse listener. It needs the behaviour, the children and their
 * sequence flows, none of which exist while the scope is being built.
 */
public class AgenticAdHocParseListener extends AbstractBpmnParseListener {

  private static final Logger LOG = LoggerFactory.getLogger(AgenticAdHocParseListener.class);

  public static final String PROPERTY_PREFIX = "cibseven.agentic.";
  public static final String MAX_TURNS = PROPERTY_PREFIX + "maxTurns";
  public static final String MAX_MODEL_CALLS = PROPERTY_PREFIX + "maxModelCalls";

  /** Where the conversation lives and what bounds it across entries (CIB7-2137). */
  public static final String CONVERSATION = AdHocConversation.MODE_PROPERTY;
  public static final String MAX_TURNS_TOTAL = AdHocConversation.MAX_TURNS_TOTAL_PROPERTY;

  /** The limits stay properties with the connector: they are known at parse time and no child may change them. */
  protected static final List<String> LIMITS =
      Arrays.asList(MAX_TURNS, MAX_MODEL_CALLS, MAX_TURNS_TOTAL);

  /** What a limit does to the scope: end it as any turn would, or with a BPMN error (CIB7-2151). */
  public static final String ON_LIMIT = AgenticOutcome.ON_LIMIT_PROPERTY;

  /**
   * What a model call the provider refuses does: fail the step, as any failed model call, or end
   * the turn with the refusal as its outcome.
   */
  public static final String ON_MODEL_REFUSAL = AgenticOutcome.ON_MODEL_REFUSAL_PROPERTY;

  /**
   * The connector's input naming the process variables the agent sees, separated by commas:
   * before every model call, every step of a turn, their current values go to the model as data,
   * with the state of the scope (CIB7-2179). Each is required unless
   * {@link #OPTIONAL_CONTEXT_VARIABLES} names it. The input of the same name on the AI agent task
   * (CIB7-1843), so an agent moved from a task into a scope keeps it; here it is read once, at
   * deployment, as plain text, and no step evaluates it.
   */
  public static final String CONTEXT_VARIABLES = "contextVariables";

  /** The names {@link #CONTEXT_VARIABLES} declares, in their order; absent when it declares none. */
  public static final PropertyKey<List<String>> DECLARED_PROCESS_VARIABLES =
      new PropertyKey<List<String>>("agentProcessVariables");

  /**
   * The connector's input naming those of {@link #CONTEXT_VARIABLES} that may be missing: the
   * agent is asked without them. Every other one must reach it, or the step fails before the model
   * is called (CIB7-2179).
   */
  public static final String OPTIONAL_CONTEXT_VARIABLES = "optionalContextVariables";

  /** The names {@link #OPTIONAL_CONTEXT_VARIABLES} declares; absent when it declares none. */
  public static final PropertyKey<List<String>> OPTIONAL_DECLARED_PROCESS_VARIABLES =
      new PropertyKey<List<String>>("agentOptionalProcessVariables");

  /** The most characters a variable's name has: the engine's column for it. */
  protected static final int MAX_VARIABLE_NAME = 255;

  /**
   * How the variables the agent keeps its own state in begin: its state, its results, its
   * conversation, its chat log and its memory. None of them goes to the model as process data.
   */
  protected static final List<String> AGENT_STATE_PREFIXES = Arrays.asList("adHocAgent",
      AgentConnectorConstants.AGENT_CONNECTOR_FLAG_VARIABLE_NAME);

  /** Settings of the agent that are not limits, and mark a scope as an agent just as much. */
  protected static final List<String> SETTINGS =
      Arrays.asList(CONVERSATION, ON_LIMIT, ON_MODEL_REFUSAL);

  /** What the element template for an agentic scope writes into {@code camunda:modelerTemplate}. */
  public static final String AD_HOC_TEMPLATE_ID = "org.cibseven.connect.ai.agent.AdHocSubProcess";
  public static final String AD_HOC_TEMPLATE_NAME = "CIB seven - AI Agent Ad Hoc Sub Process";

  /** Input parameters the agentic loop sets itself: each scope keeps its own conversation. */
  protected static final List<String> LOOP_PARAMETERS = Arrays.asList("useChatMemory", "memoryId");

  /** The connector's input parameters the agent's task and prompt come from. */
  protected static final List<String> TASK_PARAMETERS = Arrays.asList("message", "instruction");

  /** The input and output parameters of the agent's connector on the scope, applied every turn. */
  public static final PropertyKey<IoMapping> AGENT_CONNECTOR_IO =
      new PropertyKey<IoMapping>("agentConnectorIo");

  /**
   * The connector's {@code followUp} input parameter, held separately from {@link #AGENT_CONNECTOR_IO}
   * so nothing evaluates it but {@link AgenticTurnRunner#snapshotFollowUp}, and only when that
   * is actually called (CIB7-2137).
   */
  public static final PropertyKey<InputParameter> FOLLOW_UP_INPUT =
      new PropertyKey<InputParameter>("followUpInput");

  /**
   * The names of the output parameters of an AI agent service task's connector, for its response
   * to find the AI-output marker among them once the engine has applied them (CIB7-2819).
   */
  public static final PropertyKey<List<String>> AGENT_TASK_OUTPUTS =
      new PropertyKey<List<String>>("agentTaskOutputs");

  /**
   * On an AI agent service task with a {@code responseSchema}: what the
   * {@link #INVALID_RESPONSE} property says, blank when the task has none. Absent on every other
   * task. Read once the whole process is parsed, to check that something catches the task's
   * BPMN error {@code invalidResponse}.
   */
  public static final PropertyKey<String> INVALID_RESPONSE_HANDLING =
      new PropertyKey<String>("agentInvalidResponseHandling");

  /**
   * A property of an AI agent service task with a {@code responseSchema}: {@value #CAUGHT_BY_CALLER}
   * when a process that calls this one catches the BPMN error {@code invalidResponse}, through a
   * boundary event on its call activity, which the check at deployment cannot see.
   */
  public static final String INVALID_RESPONSE = "cibseven.agent.invalidResponse";

  /** The one value of {@link #INVALID_RESPONSE}. */
  public static final String CAUGHT_BY_CALLER = "caughtByCaller";

  /** The connector's input parameter that asks for an answer in JSON. */
  protected static final String RESPONSE_SCHEMA = "responseSchema";

  /**
   * Set on an AI agent service task whose {@code onModelRefusal} is {@code error} as text, for the
   * check, once the whole process is parsed, that something catches the codes it throws.
   */
  public static final PropertyKey<Boolean> THROWS_ON_MODEL_REFUSAL =
      new PropertyKey<Boolean>("agentThrowsOnModelRefusal");

  /**
   * A property of an AI agent service task with {@code onModelRefusal = error}:
   * {@value #CAUGHT_BY_CALLER} when a process that calls this one catches the codes of a refused
   * model call, through a boundary event on its call activity, which the check at deployment
   * cannot see.
   */
  public static final String MODEL_REFUSAL = "cibseven.agent.modelRefusal";

  /**
   * On an AI agent service task with {@code onModelRefusal = error}: what the
   * {@link #MODEL_REFUSAL} property says, blank when the task has none.
   */
  public static final PropertyKey<String> MODEL_REFUSAL_HANDLING =
      new PropertyKey<String>("agentModelRefusalHandling");

  /** The codes an AI agent service task throws with {@code onModelRefusal = error}. */
  protected static final List<String> MODEL_REFUSAL_CODES =
      Arrays.asList(AgentConnector.ERROR_CODE_RESPONSE_BLOCKED,
          AgentConnector.ERROR_CODE_CONTEXT_WINDOW_EXCEEDED);

  /**
   * The model settings a deployment reads when they are literal
   * ({@link #refuseAWrongModelSetting}), each with its field's label in both templates.
   */
  protected static final Map<String, String> MODEL_SETTING_FIELDS;

  static {
    Map<String, String> fields = new LinkedHashMap<String, String>();
    fields.put(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS, "Max output tokens");
    fields.put(AgentConnector.PARAM_NAME_TIMEOUT, "Timeout");
    fields.put(AgentConnector.PARAM_NAME_TEMPERATURE, "Temperature");
    MODEL_SETTING_FIELDS = Collections.unmodifiableMap(fields);
  }

  /** Stateless, so one serves every tool of every scope. */
  protected static final AgenticToolResultCarrier RESULT_CARRIER = new AgenticToolResultCarrier();

  /**
   * Stateless as well: one records for every boundary event on every tool, as a start listener of
   * the event and an end listener of the activity it is attached to (CIB7-2166).
   */
  protected static final AgenticToolEndRecorder RECORDER = new AgenticToolEndRecorder();

  /** Stateless too: records uncaught errors thrown from no operation (CIB7-2438). */
  protected static final AgenticUncaughtErrorRecorder UNCAUGHT_ERROR_RECORDER =
      new AgenticUncaughtErrorRecorder();

  /**
   * An AI agent service task: records the names of its connector's output parameters
   * ({@link #AGENT_TASK_OUTPUTS}), with a {@code responseSchema} the task's
   * {@link #INVALID_RESPONSE} property ({@link #INVALID_RESPONSE_HANDLING}), its
   * {@code onModelRefusal} ({@link #checkOnModelRefusal}) and its literal model settings
   * ({@link #refuseAWrongModelSetting}). Nothing else of the task changes.
   */
  @Override
  public void parseServiceTask(Element serviceTaskElement, ScopeImpl scope, ActivityImpl activity) {
    recordUncaughtErrorsOfWorkers(activity);
    Element connector = BpmnParseUtil.findCamundaExtensionElement(serviceTaskElement, "connector");
    if (!AgenticTurnRunner.AGENT_CONNECTOR_ID.equals(connectorId(connector))) {
      return;
    }
    Element inputOutput = connector.elementNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS, "inputOutput");
    if (inputOutput == null) {
      return;
    }
    List<String> names = new ArrayList<String>();
    for (Element parameter : inputOutput.elementsNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS,
        "outputParameter")) {
      names.add(parameter.attribute("name"));
    }
    activity.getProperties().set(AGENT_TASK_OUTPUTS, names);
    if (asksForJson(inputOutput)) {
      Map<String, String> properties =
          BpmnParseUtil.parseCamundaExtensionProperties(serviceTaskElement);
      String handling = (properties == null) ? null : properties.get(INVALID_RESPONSE);
      activity.getProperties().set(INVALID_RESPONSE_HANDLING,
          (handling == null) ? "" : handling.trim());
    }
    checkOnModelRefusal(serviceTaskElement, inputOutput, activity);
    parsing(activity.getProcessDefinition()).check(() -> refuseAWrongModelSetting(
        serviceTaskElement, "Service task '" + activity.getId() + "'", inputOutput),
        "'" + activity.getId() + "' loads as it is, and its model call fails on the setting when"
        + " it runs");
  }

  /**
   * A literal model setting of the connector ({@link #MODEL_SETTING_FIELDS}) that the connector
   * would refuse when it runs refuses the deployment, so a typo does not wait for the first model
   * call to show. It is read as the connector reads it ({@link AgentRequestImpl#maxOutputTokensOf},
   * {@link AgentRequestImpl#timeoutOf}, {@link AgentRequestImpl#temperatureOf}), so the two never
   * disagree, and the refusal says what the connector would say. An expression, a list, a map or a
   * script is read only when the connector runs, and checked then; a blank one is not sent. One
   * refusal names every wrong setting.
   *
   * @param what the element, in words: its kind and id
   */
  protected static void refuseAWrongModelSetting(Element element, String what,
      Element inputOutput) {
    if (inputOutput == null) {
      return;
    }
    List<String> wrong = new ArrayList<String>();
    for (Map.Entry<String, String> setting : MODEL_SETTING_FIELDS.entrySet()) {
      Element last = null;
      for (Element input : inputOutput.elementsNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS,
          "inputParameter")) {
        if (setting.getKey().equals(input.attribute("name"))) {
          last = input;
        }
      }
      if (last == null || !last.elements().isEmpty()) {
        continue;
      }
      String text = last.getText();
      if (text.contains("${") || text.contains("#{")) {
        continue;
      }
      try {
        readModelSetting(setting.getKey(), text);
      } catch (AgentConnectorException e) {
        wrong.add("field '" + setting.getValue() + "': " + e.getMessage());
      }
    }
    if (!wrong.isEmpty()) {
      throw new BpmnParseException(what + ", " + String.join(" Also ", wrong), element);
    }
  }

  /** Reads {@code text} as the connector reads the model setting {@code name} when it runs. */
  protected static void readModelSetting(String name, String text) {
    if (AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS.equals(name)) {
      AgentRequestImpl.maxOutputTokensOf(text);
    } else if (AgentConnector.PARAM_NAME_TIMEOUT.equals(name)) {
      AgentRequestImpl.timeoutOf(text);
    } else if (AgentConnector.PARAM_NAME_TEMPERATURE.equals(name)) {
      AgentRequestImpl.temperatureOf(text);
    }
  }

  /**
   * The task's {@code onModelRefusal}, when it is text: {@code incident}, {@code error} or empty,
   * in any case, read as the connector reads it ({@link AgentRequestImpl#settingText}). Another
   * value refuses the deployment, so a typo does not wait for the first refused call to show;
   * {@code error} marks the task ({@link #THROWS_ON_MODEL_REFUSAL}) for
   * {@link #refuseUncaughtModelRefusals}. An expression, a script, a list or a map refuses it as
   * well ({@link #refuseAValueThatIsNotFixed}): the value is fixed, as {@code onLimit} is, since
   * one that gives {@code error} with nothing to catch it would end the path silently.
   */
  protected void checkOnModelRefusal(Element taskElement, Element inputOutput,
      ActivityImpl activity) {
    Element last = null;
    for (Element input : inputOutput.elementsNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS,
        "inputParameter")) {
      if (AgentConnector.PARAM_NAME_ON_MODEL_REFUSAL.equals(input.attribute("name"))) {
        last = input;
      }
    }
    if (last == null) {
      return;
    }
    if (!last.elements().isEmpty()) {
      refuseAValueThatIsNotFixed(taskElement, activity, "a " + last.elements().get(0).getTagName());
      return;
    }
    String value = AgentRequestImpl.settingText(last.getText());
    if (value == null || AgentConnector.ON_MODEL_REFUSAL_INCIDENT.equalsIgnoreCase(value)) {
      return;
    }
    if (value.contains("${") || value.contains("#{")) {
      refuseAValueThatIsNotFixed(taskElement, activity, "an expression, but "
          + AgentConnector.PARAM_NAME_ON_MODEL_REFUSAL + " is '" + value + "'");
      return;
    }
    if (AgentConnector.ON_MODEL_REFUSAL_ERROR.equalsIgnoreCase(value)) {
      activity.getProperties().set(THROWS_ON_MODEL_REFUSAL, Boolean.TRUE);
      Map<String, String> properties = BpmnParseUtil.parseCamundaExtensionProperties(taskElement);
      String handling = (properties == null) ? null : properties.get(MODEL_REFUSAL);
      activity.getProperties().set(MODEL_REFUSAL_HANDLING,
          (handling == null) ? "" : handling.trim());
      return;
    }
    parsing(activity.getProcessDefinition()).refuse(new BpmnParseException("Service task '"
        + activity.getId() + "': '" + value + "' is not a value of "
        + AgentConnector.PARAM_NAME_ON_MODEL_REFUSAL + " (On a model refusal). Use '"
        + AgentConnector.ON_MODEL_REFUSAL_INCIDENT + "', where a refused model call fails the task"
        + " like any failed model call and ends in an incident, or '"
        + AgentConnector.ON_MODEL_REFUSAL_ERROR + "', where the task throws the BPMN error "
        + String.join(" or ", MODEL_REFUSAL_CODES) + " for an error boundary event.", taskElement),
        "'" + activity.getId() + "' loads as it is, and fails when it runs");
  }

  /**
   * Refuses an {@code onModelRefusal} that is no fixed value, which the deployment cannot read.
   *
   * @param what what it is instead: an expression and its text, a script, a list or a map
   */
  protected void refuseAValueThatIsNotFixed(Element taskElement, ActivityImpl activity,
      String what) {
    parsing(activity.getProcessDefinition()).refuse(new BpmnParseException("Service task '"
        + activity.getId() + "': 'On a model refusal' takes a fixed value, Incident or Throw a"
        + " BPMN error, not " + what + ". Write '" + AgentConnector.ON_MODEL_REFUSAL_INCIDENT
        + "' or '" + AgentConnector.ON_MODEL_REFUSAL_ERROR + "'.", taskElement),
        "'" + activity.getId() + "' loads as it is, and its value is read when it runs");
  }

  /**
   * Whether the connector has a {@code responseSchema} with something in it: text, an expression
   * among it, or a script, list or map. An empty one asks for no schema. An expression counts
   * even though it may give no schema at run time: when it gives one, the task throws the error.
   */
  protected static boolean asksForJson(Element inputOutput) {
    for (Element parameter : inputOutput.elementsNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS,
        "inputParameter")) {
      if (RESPONSE_SCHEMA.equals(parameter.attribute("name"))
          && (!parameter.elements().isEmpty()
              || (parameter.getText() != null && !parameter.getText().trim().isEmpty()))) {
        return true;
      }
    }
    return false;
  }

  /** A person may end a user task with a BPMN error (see {@link #recordUncaughtErrorsOfWorkers}). */
  @Override
  public void parseUserTask(Element userTaskElement, ScopeImpl scope, ActivityImpl activity) {
    addUncaughtErrorRecorder(activity);
  }

  @Override
  public void parseSendTask(Element sendTaskElement, ScopeImpl scope, ActivityImpl activity) {
    recordUncaughtErrorsOfWorkers(activity);
  }

  @Override
  public void parseBusinessRuleTask(Element businessRuleTaskElement, ScopeImpl scope,
      ActivityImpl activity) {
    recordUncaughtErrorsOfWorkers(activity);
  }

  /** A message intermediate throw event may be an external task, or a delegate, too. */
  @Override
  public void parseIntermediateThrowEvent(Element intermediateEventElement, ScopeImpl scope,
      ActivityImpl activity) {
    recordUncaughtErrorsOfWorkers(activity);
  }

  /** A message end event may be an external task, or a delegate, too. */
  @Override
  public void parseEndEvent(Element endEventElement, ScopeImpl scope, ActivityImpl activity) {
    recordUncaughtErrorsOfWorkers(activity);
  }

  /**
   * Adds the recorder to activities that may throw a BPMN error from no operation (CIB7-2438):
   * external tasks, class and delegate expression delegates, and custom behaviours, the behaviours
   * that may be signalled.
   * User tasks get it in {@link #parseUserTask}. In every process: a call activity tool may call
   * it.
   */
  protected static void recordUncaughtErrorsOfWorkers(ActivityImpl activity) {
    Object behavior = activity.getActivityBehavior();
    if (behavior instanceof ExternalTaskActivityBehavior
        || behavior instanceof ClassDelegateActivityBehavior
        || behavior instanceof ServiceTaskDelegateExpressionActivityBehavior
        || behavior instanceof CustomActivityBehavior) {
      addUncaughtErrorRecorder(activity);
    }
  }

  /**
   * The uncaught-error recorder on the end of {@code activity}, once, and first: an end listener
   * of the model may throw an error that a boundary event catches, which drops the pending note.
   */
  protected static void addUncaughtErrorRecorder(ActivityImpl activity) {
    if (!activity.getBuiltInListeners(ExecutionListener.EVENTNAME_END)
        .contains(UNCAUGHT_ERROR_RECORDER)) {
      activity.addBuiltInListener(ExecutionListener.EVENTNAME_END, UNCAUGHT_ERROR_RECORDER, 0);
    }
  }

  @Override
  public void parseSubProcess(Element scopeElement, ScopeImpl scope, ActivityImpl activity) {
    Map<String, String> properties = BpmnParseUtil.parseCamundaExtensionProperties(scopeElement);
    if (properties == null) {
      properties = Collections.emptyMap();
    }
    Element connector = BpmnParseUtil.findCamundaExtensionElement(scopeElement, "connector");
    String connectorId = connectorId(connector);
    boolean agentConnector = AgenticTurnRunner.AGENT_CONNECTOR_ID.equals(connectorId);
    boolean template = AD_HOC_TEMPLATE_ID.equals(
        scopeElement.attributeNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS, "modelerTemplate"));
    List<String> limits = presentLimits(properties);
    List<String> settings = present(properties, SETTINGS);
    boolean adHoc = activity.getActivityBehavior() instanceof AdHocSubProcessActivityBehavior;

    if (connector != null && !agentConnector && adHoc) {
      // Reported, not refused (CIB7-2180). Another plugin may drive an ad hoc scope with a
      // connector of its own, found the way this module's plugin is found; refusing every
      // other id would block that. A typo in this agent's id lands here as well -- unless the
      // scope also carries the template link, a limit or a setting, which is refused below.
      LOG.warn("Ad hoc sub process '{}' carries the connector '{}', not the AI agent's"
          + " connector '{}', so it is not an agentic scope.", activity.getId(), connectorId,
          AgenticTurnRunner.AGENT_CONNECTOR_ID);
    }

    // The same question the agent around a nested scope asks of it (withoutAgentsLoadedPlain).
    if (!asksForAnAgent(scopeElement)) {
      return;
    }

    // From here on the model asked for an agent, so anything missing is a modelling error rather
    // than a case to skip. It refuses a deployment. A definition parsed again that it would
    // refuse was deployed while the agent was off, as the plain scope the engine parsed, and
    // loads as that again (CIB7-2367): refused, it would stop every instance of it.
    AgenticToolCatalogParser.Parsing parsing = parsing(activity.getProcessDefinition());
    String withoutTheAgent = "'" + activity.getId() + "' loads as it was deployed, without the"
        + " agent";
    IoMapping io;
    try {
      io = refuseAScopeNoAgentCanRun(scopeElement, scope, activity, properties, connector,
          agentConnector, template, limits, settings);
    } catch (BpmnParseException refusal) {
      parsing.refuse(refusal, withoutTheAgent);
      return;
    }

    AdHocSubProcessActivityBehavior behavior =
        (AdHocSubProcessActivityBehavior) activity.getActivityBehavior();
    List<String> startable = activity.getProperties().get(BpmnProperties.AD_HOC_STARTABLE_ACTIVITIES);

    // The tool catalogue: one descriptor per startable child, built here so a broken
    // declaration refuses the deployment rather than a turn. On a parse again a broken tool is
    // left out of it instead, as is a nested agent that loads without its agent; with every tool
    // left out the agent could only end the scope, so
    // the scope loads without the agent, as it was deployed (CIB7-2367). Built before anything
    // here changes the activity, so that it still can.
    List<AdHocToolDescriptor> catalog = withoutAgentsLoadedPlain(scopeElement, activity,
        AgenticToolCatalogParser.parse(scopeElement, startable, parsing), parsing);
    if (catalog.isEmpty()) {
      parsing.refuse(new BpmnParseException("Ad hoc sub process '" + activity.getId()
          + "': none of its startable children " + startable + " is left as a tool for its"
          + " agent.", scopeElement), withoutTheAgent);
      return;
    }

    // A setting of CIB7-2151 a deployment would refuse is left out on a parse again: a limit
    // then ends the scope as any turn would. Checked once the scope is sure to stay agentic, so
    // the log never tells of a setting left out of a scope that then loads without the agent.
    final Map<String, String> declared = properties;
    if (!parsing.check(() -> refuseAnUnknownOnLimit(scopeElement, activity, declared),
        withoutOnLimit(activity))) {
      properties = without(properties, ON_LIMIT);
    }
    // The same for what a refused model call does: left out, it fails the step.
    if (!parsing.check(() -> refuseAnUnknownOnModelRefusal(scopeElement, activity, declared),
        withoutOnModelRefusal(activity))) {
      properties = without(properties, ON_MODEL_REFUSAL);
    }
    // A literal model setting the connector would refuse when a step runs. On a parse again the
    // scope loads as it is, and the step fails on it, as before the check.
    final Element connectorIo =
        connector.elementNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS, "inputOutput");
    parsing.check(() -> refuseAWrongModelSetting(scopeElement,
        "Ad hoc sub process '" + activity.getId() + "'", connectorIo),
        "'" + activity.getId() + "' loads as it is, and a step of it fails on the setting when it"
        + " runs");
    // The same for the process variables the agent sees (CIB7-2179), the connector's inputs
    // contextVariables and optionalContextVariables: taken out of the mapping, so no step
    // evaluates them, and read here once. Left out, the agent sees none. Both lists go together:
    // the optional ones left alone would turn into required ones.
    Map<String, String> declaring = declarationInputs(connector);
    final Map<String, String> checking = declaring;
    if (!parsing.check(() -> refuseABadDeclarationOfProcessVariables(scopeElement, activity,
        checking), withoutProcessVariables(activity))) {
      declaring = Collections.emptyMap();
    }
    List<String> processVariables = declaredNames(declaring.get(CONTEXT_VARIABLES));
    if (!processVariables.isEmpty()) {
      activity.getProperties().set(DECLARED_PROCESS_VARIABLES,
          Collections.unmodifiableList(processVariables));
      List<String> optional = new ArrayList<String>();
      for (String name : declaredNames(declaring.get(OPTIONAL_CONTEXT_VARIABLES))) {
        if (processVariables.contains(name)) {
          optional.add(name);
        } else {
          LOG.warn("Ad hoc sub process '{}': '{}' is listed in '{}' but not in '{}', and is"
              + " ignored. Only '{}' decides what the agent sees; check for a typo, otherwise the"
              + " variable you meant stays required.", activity.getId(), name,
              OPTIONAL_CONTEXT_VARIABLES, CONTEXT_VARIABLES, CONTEXT_VARIABLES);
        }
      }
      if (!optional.isEmpty()) {
        activity.getProperties().set(OPTIONAL_DECLARED_PROCESS_VARIABLES,
            Collections.unmodifiableList(optional));
      }
    } else if (!declaredNames(declaring.get(OPTIONAL_CONTEXT_VARIABLES)).isEmpty()) {
      LOG.warn("Ad hoc sub process '{}': '{}' is set but '{}' is empty, so the agent sees no"
          + " process variables. The optional list only modifies the names '{}' declares.",
          activity.getId(), OPTIONAL_CONTEXT_VARIABLES, CONTEXT_VARIABLES, CONTEXT_VARIABLES);
    }

    // followUp pulled out before the mapping is stored: unlike every other input parameter, it
    // must not be evaluated on every step of every turn (CIB7-2148), only once, by the loop
    // itself, and only on a re-entry (CIB7-2137). Left in, the generic per-step evaluation in
    // AgenticTurnRunner.askTheAgent would run its expression on every step regardless, which can
    // fail a turn that never uses it on a variable the expression needs but a first entry has not
    // set yet.
    InputParameter followUp = extractFollowUp(io);
    if (followUp != null) {
      activity.getProperties().set(FOLLOW_UP_INPUT, followUp);
    }
    activity.getProperties().set(AGENT_CONNECTOR_IO, io);

    // Parking. Without it the engine ends the scope as soon as no child is active, and a pending
    // job is not a child -- the scope would be gone before the turn ran.
    behavior.setCompletionCondition(new NeverCondition());

    // The properties under the engine's own key, so anything that reads a scope's
    // camunda:property at runtime finds it. The parser sets this key only for an external
    // service task, and the tool's caps sit on the scope.
    activity.getProperties().set(BpmnProperties.EXTENSION_PROPERTIES, properties);

    activity.getProperties().set(AdHocToolDescriptor.CATALOG, catalog);

    // A tool that holds variables of its own loses them before this scope is told it ended: they
    // are carried out as it ends (CIB7-2215). So does any such activity further along a tool's
    // chain, reached by an inner flow: the chain is reported under the tool, with its results.
    // Inside a multi-instance body every instance holds its loop variables, the element and the
    // counter, so such an activity always holds variables of its own (review F4).
    for (ActivityImpl child : activity.getActivities()) {
      ActivityImpl performed = innerActivity(child);
      if (!performed.isTriggeredByEvent() && !performed.isCompensationHandler()
          && (performed != child || holdsVariablesOfItsOwn(performed))) {
        performed.addBuiltInListener(ExecutionListener.EVENTNAME_END, RESULT_CARRIER);
      }
    }

    // How a tool ended, when an interrupting boundary event on it, or on an activity further along
    // its chain, ended it: which event, of which kind, and for an error, which code (CIB7-2166).
    for (ActivityImpl child : activity.getActivities()) {
      recordInterruptions(child);
    }

    // Tell the agent when a tool ends in a BPMN error nothing catches (CIB7-2438).
    recordUncaughtErrors(activity);

    // How a failed turn is retried: the scope's cycle, the engine's, or a default that is not
    // immediate (CIB7-2149). A cycle that cannot be read refuses the deployment; on a parse
    // again the next one in that order retries the turns instead (CIB7-2367).
    AgenticTurnRetry.configure(scopeElement, activity, parsing);

    // Built in, not custom: skipCustomListeners would otherwise enter the scope without its
    // first turn, and nothing would ever give it one.
    activity.addBuiltInListener(ExecutionListener.EVENTNAME_START, new AgenticAdHocStartListener());

    // Every further turn: the behaviour tells the trigger of each child that ends or is removed,
    // once per performance and at the end of a chain, whatever listeners are skipped.
    behavior.addObserver(new AgenticTurnTrigger());
  }

  /**
   * Makes {@code child}, a child of an agentic scope, record how it interrupted a tool's flow, if
   * it is an interrupting boundary event of a kind that does (see {@link AgenticToolEndRecorder}
   * for where the recorder sits). A boundary error event's definition on the activity it is
   * attached to is replaced by one that remembers the code it caught; the engine hands the code to
   * the event only through a process variable the modeller has to ask for (see {@link
   * AgenticCaughtError}). An activity with boundary events of other kinds only gets a watch, which
   * catches nothing and notes an error that found no handler. A non-interrupting event ends
   * nothing, and the engine refuses one inside an ad hoc sub process anyway (CIB7-1967); a
   * compensation or cancel event is not one the agent's tools are ended by.
   */
  protected static void recordInterruptions(ActivityImpl child) {
    String kind = AgenticToolEndRecorder.kindOf(child);
    if (child.getActivityStartBehavior() != ActivityStartBehavior.CANCEL_EVENT_SCOPE
        || kind == null || !(child.getEventScope() instanceof ActivityImpl)) {
      return;
    }
    ActivityImpl attachedTo = (ActivityImpl) child.getEventScope();
    List<ErrorEventDefinition> replaced = new ArrayList<ErrorEventDefinition>();
    boolean watched = false;
    for (ErrorEventDefinition definition : attachedTo.getProperties()
        .get(BpmnProperties.ERROR_EVENT_DEFINITIONS)) {
      if (AgenticToolEndRecorder.ERROR.equals(kind)
          && child.getId().equals(definition.getHandlerActivityId())
          && !(definition instanceof AgenticCaughtError)) {
        definition = new AgenticCaughtError(definition, attachedTo);
      }
      // The watch on a nested agentic scope is about its own tools, not about it as a tool here.
      watched |= definition instanceof AgenticCaughtError
          && !((AgenticCaughtError) definition).isOnScope();
      replaced.add(definition);
    }
    if (!watched) {
      // Last but for a scope's own watch, since it catches nothing: an error is offered to it only
      // after every handler here. Sorted as the parser sorts, so a scope's watch stays last.
      replaced.add(AgenticCaughtError.watch(attachedTo, child));
      Collections.sort(replaced, ErrorEventDefinition.comparator);
    }
    attachedTo.getProperties().set(BpmnProperties.ERROR_EVENT_DEFINITIONS, replaced);
    if (!AgenticToolEndRecorder.ERROR.equals(kind)) {
      addRecorder(child, ExecutionListener.EVENTNAME_START);
    }
    // Records an error where it cancels, and forgets any interruption once the activity completes.
    addRecorder(attachedTo, ExecutionListener.EVENTNAME_END);
  }

  /**
   * Adds the watch ({@link AgenticCaughtError#watchScope}) as the last error definition of the
   * agentic scope {@code scope}, so every real handler catches first.
   */
  protected static void recordUncaughtErrors(ActivityImpl scope) {
    ActivityImpl leaf = firstLeaf(scope);
    if (leaf == null) {
      return;
    }
    List<ErrorEventDefinition> definitions = new ArrayList<ErrorEventDefinition>();
    for (ErrorEventDefinition definition : scope.getProperties()
        .get(BpmnProperties.ERROR_EVENT_DEFINITIONS)) {
      // Parsed again: the watch from before is replaced, not added a second time.
      if (!(definition instanceof AgenticCaughtError
          && ((AgenticCaughtError) definition).isOnScope())) {
        definitions.add(definition);
      }
    }
    definitions.add(AgenticCaughtError.watchScope(scope, leaf));
    // Sorted as the parser sorts: the watch's precedence puts it last.
    Collections.sort(definitions, ErrorEventDefinition.comparator);
    scope.getProperties().set(BpmnProperties.ERROR_EVENT_DEFINITIONS, definitions);
  }

  /**
   * The first activity inside {@code scope}, depth first, that contains none and has an id, or
   * null. An id: the engine looks the handler up by it, and fails the propagation without one.
   */
  protected static ActivityImpl firstLeaf(ScopeImpl scope) {
    for (ActivityImpl child : scope.getActivities()) {
      ActivityImpl leaf = !child.getActivities().isEmpty() ? firstLeaf(child)
          : (child.getId() == null) ? null : child;
      if (leaf != null) {
        return leaf;
      }
    }
    return null;
  }

  /** The recorder on {@code activity} for {@code event}, once, however many events need it. */
  protected static void addRecorder(ActivityImpl activity, String event) {
    if (!activity.getBuiltInListeners(event).contains(RECORDER)) {
      activity.addBuiltInListener(event, RECORDER);
    }
  }

  /**
   * What makes the scope one no agent can run: the agent on another element, its marks without
   * its connector, and every refusal of the scope and of its connector before the agent is set
   * up on it. Nothing here changes the activity.
   *
   * @return the input and output parameters of the agent's connector
   */
  protected IoMapping refuseAScopeNoAgentCanRun(Element scopeElement, ScopeImpl scope,
      ActivityImpl activity, Map<String, String> properties, Element connector,
      boolean agentConnector, boolean template, List<String> limits, List<String> settings) {
    if (!(activity.getActivityBehavior() instanceof AdHocSubProcessActivityBehavior)) {
      throw new BpmnParseException("'" + activity.getId() + "': the AI agent is only valid on"
          + " an adHocSubProcess, and '" + activity.getId() + "' is a " + scopeElement.getTagName()
          + ". Make it an ad hoc sub process, or remove the agent from it: the connector '"
          + AgenticTurnRunner.AGENT_CONNECTOR_ID + "', the template '" + AD_HOC_TEMPLATE_NAME
          + "' and every " + PROPERTY_PREFIX + "* property, the limits and the settings.",
          scopeElement);
    }

    if (!agentConnector) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "' is marked as"
          + " an AI agent (" + marks(template, limits, settings) + "), but carries no connector '"
          + AgenticTurnRunner.AGENT_CONNECTOR_ID + "', so no agent would ever run it and the scope"
          + " would wait for ever. A modeler drops that connector when the element is copied and"
          + " pasted, or when its type is changed. Apply the template '" + AD_HOC_TEMPLATE_NAME
          + "' to the element again; or, if it is meant to be a plain ad hoc sub process, remove "
          + marks(template, limits, settings) + ".", scopeElement);
    }

    refuseTheTaskOnTheScope(scopeElement, activity);
    refuseAnImpossibleConversation(scopeElement, scope, activity, properties);

    if (((AdHocSubProcessActivityBehavior) activity.getActivityBehavior())
        .hasCompletionCondition()) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId()
          + "': an agentic scope decides its own end, so it must not carry a completionCondition.", scopeElement);
    }

    List<String> startable = activity.getProperties().get(BpmnProperties.AD_HOC_STARTABLE_ACTIVITIES);
    if (startable == null || startable.isEmpty()) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId()
          + "': an agentic scope needs at least one directly startable child, but every child is"
          + " the target of a sequence flow inside the scope.", scopeElement);
    }

    // The connector's own mapping, applied on every turn. Its message is the task. Its presence
    // on the scope is what makes the scope agentic at runtime (AgenticScopes.isAgentic). An
    // expression in it that does not parse, a missing brace, throws an EL error rather than a
    // refusal: on a parse again it would block the definition, and a deployment would name
    // neither the element nor its line (CIB7-2367). That is the model's own error, the same on
    // every node, so it is refused here. Any other EL error, a function this node does not have,
    // depends on the node: it fails as it did, as for any other element, and the definition
    // loads again once the node has the function, its waiting turn intact. As a refusal it would
    // leave the scope without its agent on this node, and its waiting turn would be lost.
    IoMapping io;
    try {
      io = connectorInputOutput(connector);
    } catch (TreeBuilderException e) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': an expression"
          + " of the connector '" + AgenticTurnRunner.AGENT_CONNECTOR_ID + "' cannot be read: "
          + e.getMessage(), scopeElement);
    }
    refuseAConnectorWithoutATask(scopeElement, activity, io);
    refuseAnUndersizedPerActivityMemoryWindow(scopeElement, activity, connector, io, properties);
    return io;
  }

  /**
   * The catalogue without a tool that reaches a nested ad hoc scope that asks for an agent but
   * loads without one, as a parse again leaves it plain (CIB7-2367): the tool itself, a scope
   * inside it, or one its flow leads to. Such a scope starts nothing on entry and no turn ends it,
   * so the tool would never end, and the agent here could not end its own scope while it is
   * pending. A deployment never keeps one: that scope refuses it first. Children are parsed before
   * their scope, so whether a nested scope has its agent is known here.
   *
   * <p>A nested scope that has its agent is its own: what is inside it is left to its catalogue.
   * An AI agent task is no scope and needs none, and a plain sub process runs to its end on its
   * own. An agent behind a call activity is in another definition, not known here.
   */
  protected static List<AdHocToolDescriptor> withoutAgentsLoadedPlain(Element scopeElement,
      ActivityImpl activity, List<AdHocToolDescriptor> catalog,
      AgenticToolCatalogParser.Parsing parsing) {
    Map<String, List<String>> chains = new LinkedHashMap<String, List<String>>();
    List<String> startable = new ArrayList<String>();
    for (AdHocToolDescriptor tool : catalog) {
      startable.add(tool.getActivityId());
      chains.put(tool.getActivityId(), new ArrayList<String>());
    }
    for (Map.Entry<String, Set<String>> reached
        : AgenticToolCatalogParser.reachedFrom(scopeElement, startable).entrySet()) {
      for (String tool : reached.getValue()) {
        chains.get(tool).add(reached.getKey());
      }
    }
    List<AdHocToolDescriptor> tools = new ArrayList<AdHocToolDescriptor>();
    for (AdHocToolDescriptor tool : catalog) {
      String id = tool.getActivityId();
      Element plain = null;
      for (String along : chainOf(id, chains.get(id))) {
        Element element = elementWithId(scopeElement, along);
        plain = (element == null) ? null : agentLoadedPlain(activity, element);
        if (plain != null) {
          break;
        }
      }
      if (plain == null) {
        tools.add(tool);
        continue;
      }
      String plainId = plain.attribute("id");
      parsing.refuse(new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': "
          + (id.equals(plainId)
              ? "its child '" + id + "'"
              : "its child '" + id + "' reaches the ad hoc sub process '" + plainId + "', which")
          + " asks for an AI agent but has none, so once started nothing would end it.", plain),
          "the tool '" + id + "' is left out of the agent's catalogue");
    }
    return tools;
  }

  /** The tool's id first, then what its flow reaches. */
  protected static List<String> chainOf(String tool, List<String> reached) {
    List<String> chain = new ArrayList<String>();
    chain.add(tool);
    chain.addAll(reached);
    return chain;
  }

  /**
   * The ad hoc scope at or inside {@code element} that asks for an agent but loads without one, or
   * {@code null}. A scope that has its agent is not looked into.
   */
  protected static Element agentLoadedPlain(ActivityImpl scope, Element element) {
    String id = element.attribute("id");
    if (id != null && "adHocSubProcess".equals(element.getTagName()) && asksForAnAgent(element)) {
      ActivityImpl nested = scope.findActivity(id);
      if (nested != null && nested.getProperties().get(AGENT_CONNECTOR_IO) == null) {
        return element;
      }
      return null;
    }
    for (Element inside : element.elements()) {
      Element plain = agentLoadedPlain(scope, inside);
      if (plain != null) {
        return plain;
      }
    }
    return null;
  }

  /** Whether the model asks for an agent on the element: its connector, template, limits or settings. */
  protected static boolean asksForAnAgent(Element element) {
    Map<String, String> properties = BpmnParseUtil.parseCamundaExtensionProperties(element);
    if (properties == null) {
      properties = Collections.emptyMap();
    }
    return AgenticTurnRunner.AGENT_CONNECTOR_ID.equals(
            connectorId(BpmnParseUtil.findCamundaExtensionElement(element, "connector")))
        || AD_HOC_TEMPLATE_ID.equals(
            element.attributeNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS, "modelerTemplate"))
        || !presentLimits(properties).isEmpty() || !present(properties, SETTINGS).isEmpty();
  }

  /** The activity a child performs: itself, or the activity inside its multi-instance body. */
  protected static ActivityImpl innerActivity(ActivityImpl child) {
    if (child.getActivityBehavior() instanceof MultiInstanceActivityBehavior
        && !child.getActivities().isEmpty()) {
      return child.getActivities().get(0);
    }
    return child;
  }

  /**
   * Whether the tool's own execution holds variables that go with it: a tool that is a scope, and
   * the activity of a multi-instance tool that would be one without its multi-instance body. An
   * activity with an input or output mapping, or a call activity, is a scope of its own, except
   * inside a multi-instance body; there each instance's execution holds them instead, and is no
   * scope ({@code BpmnParse.parseActivityInputOutput}, {@code parseCallActivity}).
   */
  protected static boolean holdsVariablesOfItsOwn(ActivityImpl tool) {
    return tool.isScope() || tool.getIoMapping() != null
        || tool.getActivityBehavior() instanceof CallableElementActivityBehavior;
  }

  /**
   * Literal connector window sizes can be rejected before deployment. Dynamic values are left
   * untouched here; they are checked after the ordinary per-step mapping evaluates them.
   */
  protected void refuseAnUndersizedPerActivityMemoryWindow(Element scopeElement,
      ActivityImpl activity, Element connector, IoMapping io, Map<String, String> properties) {
    if (!AdHocConversation.PER_ACTIVITY.equals(
        String.valueOf(properties.get(CONVERSATION)).trim())) {
      return;
    }

    int maxModelCalls = AdHocConversation.effectiveMaxModelCalls(
        properties.get(MAX_MODEL_CALLS));
    long required = AdHocConversation.requiredMemoryWindow(maxModelCalls);
    if (required > Integer.MAX_VALUE) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': "
          + "chatMemoryMaxMessages requires a minimum of " + required + " messages for "
          + maxModelCalls + " model calls, exceeding the supported integer window size "
          + Integer.MAX_VALUE + ".", scopeElement);
    }

    InputParameter memoryWindow = null;
    Element memoryWindowElement = null;
    Element inputOutput = connector.elementNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS, "inputOutput");
    // The elements io was built from, in its order: without the declaration, which
    // connectorInputOutput leaves out, an index names the same input in both.
    List<Element> inputElements = new ArrayList<Element>();
    for (Element input : inputOutput.elementsNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS,
        "inputParameter")) {
      if (!isADeclarationInput(input)) {
        inputElements.add(input);
      }
    }
    for (int i = 0; i < io.getInputParameters().size(); i++) {
      InputParameter input = io.getInputParameters().get(i);
      if ("chatMemoryMaxMessages".equals(input.getName())) {
        memoryWindow = input;
        memoryWindowElement = inputElements.get(i);
      }
    }
    if (memoryWindow == null) {
      return;
    }

    if (memoryWindow.getValueProvider().isDynamic()
        || memoryWindowElement.elements().size() > 0) {
      return;
    }
    String configured = memoryWindowElement.getText().trim();
    if (configured.isEmpty()) {
      return;
    }

    int actual;
    try {
      actual = Integer.parseInt(configured.toString().trim());
    } catch (NumberFormatException e) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': "
          + "chatMemoryMaxMessages must be a positive integer and at least " + required
          + " messages for " + maxModelCalls + " model calls, but is '" + configured + "'.",
          scopeElement);
    }
    if (actual < required) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': "
          + "chatMemoryMaxMessages must be at least " + required + " messages for "
          + maxModelCalls + " model calls, but is " + actual + ".", scopeElement);
    }
  }

  /**
   * {@code cibseven.agentic.onLimit} is {@code continue}, the default, or {@code error}. A typo
   * would leave a modeller who asked for an error with a scope that silently goes on.
   */
  protected void refuseAnUnknownOnLimit(Element scopeElement, ActivityImpl activity,
      Map<String, String> properties) {
    String onLimit = properties.get(ON_LIMIT);
    if (onLimit == null || onLimit.trim().isEmpty()
        || AgenticOutcome.ON_LIMIT_CONTINUE.equals(onLimit.trim())
        || AgenticOutcome.ON_LIMIT_ERROR.equals(onLimit.trim())) {
      return;
    }
    throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': '" + onLimit
        + "' is not a value of " + ON_LIMIT + ". Use '" + AgenticOutcome.ON_LIMIT_CONTINUE
        + "', where a limit ends the scope as any turn would and the outcome names it, or '"
        + AgenticOutcome.ON_LIMIT_ERROR + "', where a limit ends the scope with a BPMN error"
        + " whose code is the outcome.", scopeElement);
  }

  /**
   * {@code cibseven.agentic.onModelRefusal} is {@code incident}, the default, or {@code outcome}.
   * A typo would leave a modeller who asked for the outcome with a refused model call that ends in
   * an incident.
   */
  protected void refuseAnUnknownOnModelRefusal(Element scopeElement, ActivityImpl activity,
      Map<String, String> properties) {
    String onModelRefusal = properties.get(ON_MODEL_REFUSAL);
    if (onModelRefusal == null || onModelRefusal.trim().isEmpty()
        || AgenticOutcome.ON_MODEL_REFUSAL_INCIDENT.equals(onModelRefusal.trim())
        || AgenticOutcome.ON_MODEL_REFUSAL_OUTCOME.equals(onModelRefusal.trim())) {
      return;
    }
    throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': '"
        + onModelRefusal + "' is not a value of " + ON_MODEL_REFUSAL + ". Use '"
        + AgenticOutcome.ON_MODEL_REFUSAL_INCIDENT + "', where a refused model call fails the step"
        + " like any failed model call and ends in an incident, or '"
        + AgenticOutcome.ON_MODEL_REFUSAL_OUTCOME + "', where it ends the turn with the outcome "
        + AgenticOutcome.RESPONSE_BLOCKED + " or " + AgenticOutcome.CONTEXT_WINDOW_EXCEEDED + ".",
        scopeElement);
  }

  /**
   * {@code contextVariables} is plain text, and names each variable once, and none of the agent's
   * own state (CIB7-2179). A list, a map or a script has no text to read once. An empty name is a
   * stray comma, and a name declared twice a slip of the pen; either would leave a modeller
   * wondering what the agent sees. A name with {@code $},
   * braces, a semicolon or an asterisk, or one longer than a variable's name can be, is an
   * expression, a list or a pattern written by habit and would never match. A name with a space
   * inside is a comma left out far more often than a name, and {@code ${…}} could not read such a
   * name anyway. The agent's own state is kept from the model on every path, and a declaration
   * would hand it out.
   *
   * <p>{@code optionalContextVariables} is checked the same way. A name in it that
   * {@code contextVariables} does not declare is no refusal: it only modifies that list, so the
   * name is ignored with a warning when the scope is parsed, as on the AI agent task (CIB7-1843).
   */
  protected void refuseABadDeclarationOfProcessVariables(Element scopeElement,
      ActivityImpl activity, Map<String, String> inputs) {
    List<String> seen = new ArrayList<String>();
    List<String> refusals = new ArrayList<String>();
    for (String input : Arrays.asList(CONTEXT_VARIABLES, OPTIONAL_CONTEXT_VARIABLES)) {
      if (inputs.containsKey(input) && inputs.get(input) == null) {
        refusals.add(input + " is not text: give the names of the variables, separated by"
            + " commas, as the text of the input, not as a list, a map or a script");
      }
    }
    String declared = inputs.get(CONTEXT_VARIABLES);
    List<String> problems = problemsOfADeclaration(declared, seen);
    if (!problems.isEmpty()) {
      refusals.add(CONTEXT_VARIABLES + " is '" + declared + "', and declares "
          + String.join(", and ", problems));
    }
    String optional = inputs.get(OPTIONAL_CONTEXT_VARIABLES);
    List<String> optionalNames = new ArrayList<String>();
    List<String> optionalProblems = problemsOfADeclaration(optional, optionalNames);
    if (!optionalProblems.isEmpty()) {
      refusals.add(OPTIONAL_CONTEXT_VARIABLES + " is '" + optional + "', and declares "
          + String.join(", and ", optionalProblems));
    }
    // One refusal names every problem, so a model is not deployed again only to learn of the next.
    if (!refusals.isEmpty()) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': "
          + String.join("; ", refusals) + ".", scopeElement);
    }
  }

  /**
   * What is wrong with one list of names, in words for a refusal; the names it declares, each
   * once, are added to {@code names}. Nothing is wrong with a list that is not there.
   */
  protected static List<String> problemsOfADeclaration(String declared, List<String> names) {
    List<String> problems = new ArrayList<String>();
    if (declared == null || strip(declared).isEmpty()) {
      return problems;
    }
    boolean empty = false;
    List<String> twice = new ArrayList<String>();
    List<String> agentState = new ArrayList<String>();
    List<String> noVariable = new ArrayList<String>();
    List<String> spaced = new ArrayList<String>();
    for (String raw : declared.split(",", -1)) {
      String name = strip(raw);
      if (name.isEmpty()) {
        empty = true;
      } else if (names.contains(name)) {
        if (!twice.contains(name)) {
          twice.add(name);
        }
      } else {
        names.add(name);
        if (isAgentState(name)) {
          agentState.add(name);
        }
        if (name.length() > MAX_VARIABLE_NAME || !looksLikeAName(name)) {
          noVariable.add(name);
        } else if (hasASpaceInside(name)) {
          spaced.add(name);
        }
      }
    }
    if (empty) {
      problems.add("an empty name; separate the names by single commas");
    }
    if (!twice.isEmpty()) {
      problems.add(String.join(", ", twice) + " more than once");
    }
    if (!agentState.isEmpty()) {
      problems.add(String.join(", ", agentState) + ", where the agent keeps its own state,"
          + " which never goes to the model; a name that begins with "
          + String.join(" or ", AGENT_STATE_PREFIXES) + " is the agent's; give such a variable of"
          + " the process another name, or leave it out");
    }
    if (!noVariable.isEmpty()) {
      problems.add(String.join(", ", noVariable) + ", which reads as an expression, a list or a"
          + " pattern, not as the name of a variable; name each variable itself, without $,"
          + " braces, a semicolon, an asterisk or a line break, in at most " + MAX_VARIABLE_NAME
          + " characters");
    }
    if (!spaced.isEmpty()) {
      problems.add(String.join(", ", spaced) + ", with a space inside the name: a missing comma?"
          + " separate the names by commas");
    }
    return problems;
  }

  /** The names a list declares, in order, each once. */
  protected static List<String> declaredNames(String declared) {
    List<String> names = new ArrayList<String>();
    if (declared == null) {
      return names;
    }
    for (String raw : declared.split(",")) {
      String name = strip(raw);
      if (!name.isEmpty() && !names.contains(name)) {
        names.add(name);
      }
    }
    return names;
  }

  /**
   * {@code text} without the white space around it, Unicode's included: a non-breaking space pasted
   * from a document or the ideographic space an input method types after a comma, which
   * {@link String#trim()} keeps, would otherwise be part of a name that then never matches.
   */
  protected static String strip(String text) {
    int start = 0;
    int end = text.length();
    while (start < end && isBlank(text.charAt(start))) {
      start++;
    }
    while (end > start && isBlank(text.charAt(end - 1))) {
      end--;
    }
    return text.substring(start, end);
  }

  /**
   * White space as the Modeler's pattern sees it: ECMAScript's {@code \s} takes U+FEFF, the byte
   * order mark a document may paste, for white space, and Java does not; what the panel refuses or
   * strips, the deployment does too.
   */
  protected static boolean isBlank(char c) {
    return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '﻿';
  }

  /**
   * Whether {@code name} reads as the name of a variable rather than an expression, a list or a
   * pattern: no {@code $}, brace, semicolon or asterisk, and no line break or other control
   * character, which an XML attribute keeps when it is written as a character reference. Every
   * variable at once is not something a declaration can say.
   */
  protected static boolean looksLikeAName(String name) {
    for (int i = 0; i < name.length(); i++) {
      char c = name.charAt(i);
      if (c == '$' || c == '{' || c == '}' || c == ';' || c == '*' || Character.isISOControl(c)) {
        return false;
      }
    }
    return true;
  }

  /**
   * Whether {@code name}, stripped already, has white space inside: a comma left out between two
   * names, far more often than a name with a space in it, which {@code ${…}} could not read.
   */
  protected static boolean hasASpaceInside(String name) {
    for (int i = 0; i < name.length(); i++) {
      if (isBlank(name.charAt(i))) {
        return true;
      }
    }
    return false;
  }

  /** Whether {@code name} is one of the variables the agent keeps its own state in. */
  protected static boolean isAgentState(String name) {
    for (String prefix : AGENT_STATE_PREFIXES) {
      if (name.startsWith(prefix)) {
        return true;
      }
    }
    return false;
  }

  /**
   * The connector's input and output mapping as {@link BpmnParseUtil#parseInputOutput} builds it,
   * without {@link #CONTEXT_VARIABLES} and {@link #OPTIONAL_CONTEXT_VARIABLES}: those two are
   * names, read once as text ({@link #declarationInputs}), and never built as expressions, so no
   * step evaluates them. Built, a {@code ${…}} written into them by habit would be an error of the
   * connector: the whole agent refused for what only its declaration got wrong, or, for a
   * function this node lacks, the definition not loaded at all (the second model's review of
   * 14637f31c5). {@code null} without an {@code inputOutput}, as there.
   */
  protected static IoMapping connectorInputOutput(Element connector) {
    Element inputOutput = connector.elementNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS, "inputOutput");
    if (inputOutput == null) {
      return null;
    }
    IoMapping io = new IoMapping();
    for (Element input : inputOutput.elementsNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS,
        "inputParameter")) {
      if (!isADeclarationInput(input)) {
        BpmnParseUtil.parseInputParameterElement(input, io);
      }
    }
    BpmnParseUtil.parseCamundaOutputParameters(inputOutput, io);
    return io;
  }

  /** Whether {@code input} is {@link #CONTEXT_VARIABLES} or {@link #OPTIONAL_CONTEXT_VARIABLES}. */
  protected static boolean isADeclarationInput(Element input) {
    String name = input.attribute("name");
    return CONTEXT_VARIABLES.equals(name) || OPTIONAL_CONTEXT_VARIABLES.equals(name);
  }

  /**
   * The connector's inputs {@link #CONTEXT_VARIABLES} and {@link #OPTIONAL_CONTEXT_VARIABLES}, by
   * name, as the text the model gives them, read from the element: they are read once, here, and
   * {@link #connectorInputOutput} leaves them out of the mapping every step evaluates. One given
   * as a list, a map or a script has no text and maps to {@code null}.
   */
  protected static Map<String, String> declarationInputs(Element connector) {
    Map<String, String> declared = new LinkedHashMap<String, String>();
    Element inputOutput = (connector == null) ? null
        : connector.elementNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS, "inputOutput");
    if (inputOutput == null) {
      return declared;
    }
    for (Element input : inputOutput.elementsNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS,
        "inputParameter")) {
      if (isADeclarationInput(input)) {
        declared.put(input.attribute("name"), input.elements().isEmpty() ? input.getText() : null);
      }
    }
    return declared;
  }

  /** What a scope loads with on a parse again when its {@link #CONTEXT_VARIABLES} is left out. */
  protected static String withoutProcessVariables(ActivityImpl activity) {
    return CONTEXT_VARIABLES + " and " + OPTIONAL_CONTEXT_VARIABLES + " are left out of '"
        + activity.getId() + "', and its agent sees no process variables";
  }

  /**
   * This parse of the definition, for every check of the agent (CIB7-2136, CIB7-2367): its
   * process, as the modeller named it, and whether it is deployed now or parsed again from a
   * deployment made earlier. The engine marks a deployment it parses again as not new, on the very entity it reads
   * in the same command, before it parses it ({@code ResourceDefinitionCache}); a new one carries
   * the mark from its deployment. Outside a command, as when a model is only validated, it counts
   * as a deployment.
   *
   * <p>A definition parsed again is named in the log by its version, id, deployment and tenant, so
   * an operator finds which one to correct. The version is not parsed but stored, so it is read
   * only when something is logged.
   */
  protected static AgenticToolCatalogParser.Parsing parsing(ProcessDefinitionImpl definition) {
    if (!(definition instanceof ProcessDefinitionEntity)) {
      return new AgenticToolCatalogParser.Parsing(definition.getId(), true);
    }
    ProcessDefinitionEntity entity = (ProcessDefinitionEntity) definition;
    final CommandContext commandContext = Context.getCommandContext();
    final String key = entity.getKey();
    final String deploymentId = entity.getDeploymentId();
    final String tenantId = entity.getTenantId();
    DeploymentEntity deployment = (commandContext == null || deploymentId == null)
        ? null
        : commandContext.getDeploymentManager().findDeploymentById(deploymentId);
    if (deployment == null || deployment.isNew()) {
      return new AgenticToolCatalogParser.Parsing(key, true);
    }
    return new AgenticToolCatalogParser.Parsing(key, false, () -> {
      ProcessDefinitionEntity stored = commandContext.getProcessDefinitionManager()
          .findProcessDefinitionByDeploymentAndKey(deploymentId, key);
      return ((stored == null) ? ""
              : "version " + stored.getVersion() + ", definition '" + stored.getId() + "', ")
          + "deployment '" + deploymentId + "', "
          + ((tenantId == null) ? "no tenant" : "tenant '" + tenantId + "'");
    });
  }

  /**
   * An agentic scope with {@code onLimit = error} needs a boundary error event on it for every
   * limit it can reach (CIB7-2151). The engine ends an execution without a word when nothing
   * catches a BPMN error ({@code enableExceptionsAfterUnhandledBpmnError} is off by default), so
   * a limit no boundary event catches would end the scope with no trace in the process; and an
   * error event sub process inside the scope that catches the limit takes it before any boundary
   * event can. Checked here, once the whole process is parsed and its boundary events are known.
   * On a parse again {@link #ON_LIMIT} is left out of such a scope instead (CIB7-2367): a limit
   * then ends it as any turn would.
   *
   * <p>Also here: a tool parameter declared where no agentic scope reads it, outside every agentic
   * scope, refuses the deployment (CIB7-2136), since the function resolves on every engine; and
   * so does an AI agent service task with a {@code responseSchema} whose BPMN error
   * {@code invalidResponse} nothing catches (CIB7-2170, see {@link #refuseUncaughtInvalidResponses}).
   */
  @Override
  public void parseProcess(final Element processElement,
      ProcessDefinitionEntity processDefinition) {
    AgenticToolCatalogParser.Parsing parsing = parsing(processDefinition);
    parsing.check(() -> AgenticToolCatalogParser.refuseCallsOutsideAgents(processElement));
    refuseUncaughtLimits(processElement, processDefinition, processDefinition.getActivities(),
        parsing);
    refuseUncaughtInvalidResponses(processElement, processDefinition.getActivities(), parsing);
    refuseUncaughtModelRefusals(processElement, processDefinition,
        processDefinition.getActivities(), parsing);
  }

  /**
   * An AI agent service task with a {@code responseSchema} throws the BPMN error
   * {@code invalidResponse} for an answer that is no JSON, does not match the schema or was cut
   * off. Nothing caught, the engine ends the path as if the task had completed, with only a line
   * in the log, and the instance looks completed,
   * so the deployment is refused unless something in the process catches the code: a boundary
   * error event on the task or on a scope around it, or an error event sub process, for this code
   * or every error. A process whose caller catches it, on its call activity, says so with
   * {@link #INVALID_RESPONSE} {@value #CAUGHT_BY_CALLER}. With
   * {@code enableExceptionsAfterUnhandledBpmnError} set an error nothing catches is an exception,
   * and no handler is required; an unknown value of the property is still refused. On a parse
   * again the refusal is only logged.
   */
  protected void refuseUncaughtInvalidResponses(Element processElement,
      List<ActivityImpl> activities, AgenticToolCatalogParser.Parsing parsing) {
    for (ActivityImpl activity : activities) {
      refuseUncaughtInvalidResponses(processElement, activity.getActivities(), parsing);
      String handling = activity.getProperties().get(INVALID_RESPONSE_HANDLING);
      if (handling == null || CAUGHT_BY_CALLER.equals(handling)) {
        continue;
      }
      String problem;
      if (!handling.isEmpty()) {
        problem = "'" + handling + "' is not a value of " + INVALID_RESPONSE + ": the only one is '"
            + CAUGHT_BY_CALLER + "', for a process whose caller catches the BPMN error "
            + AgentConnector.ERROR_CODE_INVALID_RESPONSE + " on its call activity.";
      } else if (exceptionsAfterUnhandledBpmnError()
          || catchesInvalidResponse(activity)) {
        continue;
      } else {
        problem = "it has a " + RESPONSE_SCHEMA + ", but nothing catches the BPMN error "
            + AgentConnector.ERROR_CODE_INVALID_RESPONSE + " it throws for an answer"
            + " that is no JSON, does not match the schema or was cut off: the engine would end"
            + " the path as if the task had completed, with only a line in the log. Attach a"
            + " boundary error event for "
            + AgentConnector.ERROR_CODE_INVALID_RESPONSE + ", or one that catches every"
            + " error, to the task or a sub process around it, or add an error event sub process"
            + " for it. If a calling process catches it on its call activity, set the property "
            + INVALID_RESPONSE + " of the task to '" + CAUGHT_BY_CALLER + "'.";
      }
      Element taskElement = elementWithId(processElement, activity.getId());
      parsing.refuse(new BpmnParseException("Service task '" + activity.getId() + "': " + problem,
          taskElement == null ? processElement : taskElement),
          "an invalid answer of '" + activity.getId() + "' nothing catches ends its path as if"
              + " the task had completed");
    }
  }

  /** Whether the engine turns a BPMN error nothing catches into an exception. */
  protected static boolean exceptionsAfterUnhandledBpmnError() {
    org.cibseven.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl configuration =
        Context.getProcessEngineConfiguration();
    return configuration != null && configuration.isEnableExceptionsAfterUnhandledBpmnError();
  }

  /**
   * Whether an error handler of the task, or of a scope around it up to the process, catches
   * {@code invalidResponse}, as the engine looks for one: the boundary error events on each scope
   * and the error event sub processes in it. As the engine does
   * ({@code ErrorDeclarationForProcessInstanceFinder}), an error event sub process the task is
   * inside of does not catch it: it would catch its own error.
   */
  protected static boolean catchesInvalidResponse(ActivityImpl task) {
    String code = AgentConnector.ERROR_CODE_INVALID_RESPONSE;
    ScopeImpl scope = task;
    while (scope != null) {
      for (ErrorEventDefinition errorDefinition
          : scope.getProperties().get(BpmnProperties.ERROR_EVENT_DEFINITIONS)) {
        ActivityImpl handler =
            task.getProcessDefinition().findActivity(errorDefinition.getHandlerActivityId());
        if (handler != null && handler.isAncestorFlowScopeOf(task)) {
          continue;
        }
        if (errorDefinition instanceof AgenticCaughtError
            ? ((AgenticCaughtError) errorDefinition).matches(code)
            : errorDefinition.catchesError(code)) {
          return true;
        }
      }
      scope = (scope instanceof ActivityImpl) ? ((ActivityImpl) scope).getFlowScope() : null;
    }
    return false;
  }

  protected void refuseUncaughtLimits(Element processElement, ProcessDefinitionEntity definition,
      List<ActivityImpl> activities, AgenticToolCatalogParser.Parsing parsing) {
    for (ActivityImpl activity : activities) {
      refuseUncaughtLimits(processElement, definition, activity.getActivities(), parsing);
      if (activity.getProperties().get(AGENT_CONNECTOR_IO) == null) {
        continue;
      }
      Map<String, String> properties =
          activity.getProperties().get(BpmnProperties.EXTENSION_PROPERTIES);
      if (properties == null || !AgenticOutcome.ON_LIMIT_ERROR.equals(
          String.valueOf(properties.get(ON_LIMIT)).trim())) {
        continue;
      }
      List<String> uncaught = new ArrayList<String>();
      Map<String, List<String>> caughtInside = new LinkedHashMap<String, List<String>>();
      for (String limit : reachableLimits(properties)) {
        ActivityImpl handler = firstHandler(definition, activity, limit);
        if (handler == null) {
          uncaught.add(limit);
        } else if (!ActivityTypes.BOUNDARY_ERROR.equals(
            handler.getProperties().get(BpmnProperties.TYPE))) {
          if (!caughtInside.containsKey(handler.getId())) {
            caughtInside.put(handler.getId(), new ArrayList<String>());
          }
          caughtInside.get(handler.getId()).add(limit);
        }
      }
      // One refusal names every limit that does not reach a boundary event, so a model is not
      // deployed again only to learn of the next one.
      List<String> problems = new ArrayList<String>();
      if (!uncaught.isEmpty()) {
        problems.add("no boundary error event on it catches " + String.join(", ", uncaught)
            + ". Attach one that catches every error, or one for each limit's code; an error"
            + " nothing catches would end the scope silently.");
      }
      if (!caughtInside.isEmpty()) {
        List<String> handlers = new ArrayList<String>();
        for (Map.Entry<String, List<String>> inside : caughtInside.entrySet()) {
          handlers.add("the event sub process '" + inside.getKey() + "' inside it catches "
              + String.join(", ", inside.getValue()) + " first");
        }
        problems.add(String.join(", and ", handlers) + ". The engine offers an error to the event"
            + " sub processes inside a scope before any boundary event on it, whatever their"
            + " codes, so the limit would be handled inside the scope, which then ends on its"
            + " normal path. "
            + (caughtInside.size() == 1
                ? "Let '" + caughtInside.keySet().iterator().next() + "' catch"
                : "Let each of them catch")
            + " only its own error codes, none of the limits.");
      }
      if (!problems.isEmpty()) {
        Element scopeElement = elementWithId(processElement, activity.getId());
        parsing.refuse(new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': "
            + ON_LIMIT + " is '" + AgenticOutcome.ON_LIMIT_ERROR + "', but "
            + String.join(" And ", problems),
            scopeElement == null ? processElement : scopeElement), withoutOnLimit(activity));
        activity.getProperties().set(BpmnProperties.EXTENSION_PROPERTIES,
            without(properties, ON_LIMIT));
      }
    }
  }

  /**
   * An AI agent service task with {@code onModelRefusal = error} throws a BPMN error for a refused
   * model call, and needs something in the process that catches each code it throws
   * ({@link #MODEL_REFUSAL_CODES}): the engine would end the path silently for an error nothing
   * catches ({@code enableExceptionsAfterUnhandledBpmnError} is off by default). The engine offers
   * the error to the task's boundary events, then to each enclosing scope's: a sub process's
   * boundary events and the error event sub processes in it, up to those of the process
   * ({@link #caughtInTheProcess}). Checked here, once the whole process is parsed and its boundary
   * events are known. A call activity in a calling process is not looked at: which process calls
   * this one is not known when it is deployed, so a task whose caller catches the codes says so
   * with {@link #MODEL_REFUSAL} {@value #CAUGHT_BY_CALLER}; any other value of it is refused. With
   * {@code enableExceptionsAfterUnhandledBpmnError} set, an error nothing catches is an exception,
   * and no handler is required.
   *
   * <p>A task that is a tool of an agentic scope, or inside one, counts only the handlers below
   * that scope ({@link #enclosingAgenticScope}): an error that leaves the tool for a boundary event
   * on the agentic scope or an event sub process in it is not handled there, and one nothing
   * catches has no path in the process: the agent is only told that the tool did not complete,
   * and the error's code (CIB7-2438).
   */
  protected void refuseUncaughtModelRefusals(Element processElement,
      ProcessDefinitionEntity definition, List<ActivityImpl> activities,
      AgenticToolCatalogParser.Parsing parsing) {
    for (ActivityImpl activity : activities) {
      refuseUncaughtModelRefusals(processElement, definition, activity.getActivities(), parsing);
      if (!Boolean.TRUE.equals(activity.getProperties().get(THROWS_ON_MODEL_REFUSAL))) {
        continue;
      }
      ScopeImpl agentic = enclosingAgenticScope(activity);
      String handling = activity.getProperties().get(MODEL_REFUSAL_HANDLING);
      if (handling != null && !handling.isEmpty() && !CAUGHT_BY_CALLER.equals(handling)) {
        Element taskElement = elementWithId(processElement, activity.getId());
        parsing.refuse(new BpmnParseException("Service task '" + activity.getId() + "': '"
            + handling + "' is not a value of " + MODEL_REFUSAL + ": the only one is '"
            + CAUGHT_BY_CALLER + "', for a process whose caller catches "
            + String.join(" and ", MODEL_REFUSAL_CODES) + " on its call activity.",
            taskElement == null ? processElement : taskElement),
            "'" + activity.getId() + "' loads as it is, and a refused model call there may throw a"
            + " BPMN error nothing catches");
        continue;
      }
      // A caller catches a task's error only where it leaves the process: not from a tool of an
      // agentic scope, whose error stops at the scope.
      if (agentic == null
          && (CAUGHT_BY_CALLER.equals(handling) || exceptionsAfterUnhandledBpmnError())) {
        continue;
      }
      List<String> uncaught = new ArrayList<String>();
      for (String code : MODEL_REFUSAL_CODES) {
        if (!caughtInTheProcess(definition, activity, code, agentic)) {
          uncaught.add(code);
        }
      }
      if (!uncaught.isEmpty()) {
        Element taskElement = elementWithId(processElement, activity.getId());
        String what = "Service task '" + activity.getId() + "': "
            + AgentConnector.PARAM_NAME_ON_MODEL_REFUSAL + " is '"
            + AgentConnector.ON_MODEL_REFUSAL_ERROR + "', but nothing catches "
            + String.join(", ", uncaught) + ". ";
        String how = agentic == null
            ? "Attach a boundary error event that catches every error, or one for each code; an"
              + " error nothing catches would end the path silently. If a calling process catches"
              + " them on its call activity, set the property " + MODEL_REFUSAL
              + " of the task to '" + CAUGHT_BY_CALLER + "'."
            : "It is " + (innerActivity(toolOf(activity, agentic)) == activity
                ? "a tool" : "inside a tool")
              + " of the agentic ad hoc sub process '" + agentic.getId() + "': a boundary error"
              + " event on the task itself catches its error, one on the agentic sub process"
              + " does not. Attach one to the task that catches every error, or one for each"
              + " code; an error nothing catches has no path in the process: the agent is only"
              + " told that the tool did not complete, and the error's code.";
        parsing.refuse(new BpmnParseException(what + how,
            taskElement == null ? processElement : taskElement),
            "'" + activity.getId() + "' loads as it is, and a refused model call there throws a"
            + " BPMN error nothing catches");
      }
    }
  }

  /** The nearest agentic scope around {@code activity}, or {@code null} if it is in none. */
  protected static ScopeImpl enclosingAgenticScope(ActivityImpl activity) {
    for (ScopeImpl scope = activity.getFlowScope(); scope != null; scope = scope.getFlowScope()) {
      if (scope.getProperties().get(AGENT_CONNECTOR_IO) != null) {
        return scope;
      }
    }
    return null;
  }

  /** The tool of {@code agentic}, a child of it, that {@code activity} is or is inside of. */
  protected static ActivityImpl toolOf(ActivityImpl activity, ScopeImpl agentic) {
    ActivityImpl tool = activity;
    while (tool.getFlowScope() != agentic) {
      tool = (ActivityImpl) tool.getFlowScope();
    }
    return tool;
  }

  /**
   * Whether an error with {@code code} that {@code activity} throws finds a handler in this
   * process, as the engine looks for one ({@code ErrorDeclarationForProcessInstanceFinder}): the
   * error handlers of the activity, then of each scope around it up to the process, the boundary
   * error events on it and the error start events of the event sub processes in it. An event sub
   * process the activity runs in is passed over, as the engine passes it over. The walk stops
   * below {@code stopAt}, the agentic scope the activity is a tool of or inside one of, when it is
   * not {@code null}: its handlers and those around it do not count.
   */
  protected static boolean caughtInTheProcess(ProcessDefinitionEntity definition,
      ActivityImpl activity, String code, ScopeImpl stopAt) {
    for (ScopeImpl scope = activity; scope != null && scope != stopAt;
        scope = scope.getFlowScope()) {
      for (ErrorEventDefinition errorDefinition :
          scope.getProperties().get(BpmnProperties.ERROR_EVENT_DEFINITIONS)) {
        ActivityImpl handler = definition.findActivity(errorDefinition.getHandlerActivityId());
        if (handler != null && handler.isAncestorFlowScopeOf(activity)) {
          continue;
        }
        if (catches(errorDefinition, code)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Whether {@code errorDefinition} catches {@code code}. An {@link AgenticCaughtError} is asked
   * through {@link AgenticCaughtError#matches}, so the check notes no caught code.
   */
  protected static boolean catches(ErrorEventDefinition errorDefinition, String code) {
    return errorDefinition instanceof AgenticCaughtError
        ? ((AgenticCaughtError) errorDefinition).matches(code)
        : errorDefinition.catchesError(code);
  }

  /** What a scope loads with on a parse again when its {@link #ON_LIMIT} is left out. */
  protected static String withoutOnLimit(ActivityImpl activity) {
    return ON_LIMIT + " is left out of '" + activity.getId() + "', and a limit ends it as any"
        + " turn would";
  }

  /** What a scope loads with on a parse again when its {@link #ON_MODEL_REFUSAL} is left out. */
  protected static String withoutOnModelRefusal(ActivityImpl activity) {
    return ON_MODEL_REFUSAL + " is left out of '" + activity.getId() + "', and a refused model"
        + " call fails a step of it as any failed model call";
  }

  /** A copy of {@code properties} without {@code name}. */
  protected static Map<String, String> without(Map<String, String> properties, String name) {
    Map<String, String> copy = new LinkedHashMap<String, String>(properties);
    copy.remove(name);
    return copy;
  }

  /** The limits a scope can reach: the total only where the entries share a conversation. */
  protected static List<String> reachableLimits(Map<String, String> properties) {
    List<String> limits = new ArrayList<String>(
        Arrays.asList(AgenticOutcome.TURN_LIMIT, AgenticOutcome.CALL_LIMIT));
    String total = properties.get(MAX_TURNS_TOTAL);
    if (AdHocConversation.PER_ACTIVITY.equals(String.valueOf(properties.get(CONVERSATION)).trim())
        && total != null && !total.trim().isEmpty()) {
      limits.add(AgenticOutcome.TOTAL_TURN_LIMIT);
    }
    return limits;
  }

  /**
   * The handler the engine gives the code to when the scope throws it, or null when none on the
   * scope catches it: the first of the scope's error handlers that catches the code, as
   * {@code ErrorDeclarationForProcessInstanceFinder} picks it. The list holds the boundary error
   * events on the scope and the error start events of the event sub processes inside it, sorted
   * by precedence; an event sub process ranks above every boundary event, whatever their codes.
   * An {@link AgenticCaughtError} is asked through {@link AgenticCaughtError#matches}, so the
   * check notes no caught code.
   */
  protected static ActivityImpl firstHandler(ProcessDefinitionEntity definition,
      ActivityImpl scope, String code) {
    List<ErrorEventDefinition> definitions =
        scope.getProperties().get(BpmnProperties.ERROR_EVENT_DEFINITIONS);
    for (ErrorEventDefinition errorDefinition : definitions) {
      if (catches(errorDefinition, code)) {
        return definition.findActivity(errorDefinition.getHandlerActivityId());
      }
    }
    return null;
  }

  protected static Element elementWithId(Element parent, String id) {
    for (Element child : parent.elements()) {
      if (id.equals(child.attribute("id"))) {
        return child;
      }
      Element found = elementWithId(child, id);
      if (found != null) {
        return found;
      }
    }
    return null;
  }

  /**
   * The agent reads its task and prompt from its connector. The same input parameter on the scope
   * itself is refused: it would be evaluated once, on entry, into a variable any child can
   * rewrite, and the agent would never see it.
   */
  protected void refuseTheTaskOnTheScope(Element scopeElement, ActivityImpl activity) {
    for (String name : scopeInputParameters(scopeElement)) {
      if (TASK_PARAMETERS.contains(name)) {
        throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': '" + name
            + "' is an input parameter of the scope, but the agent reads it from its connector."
            + " As an input parameter of the scope it would be evaluated once, on entry, into a"
            + " variable any child can rewrite. Move it into the input parameters of the"
            + " connector '" + AgenticTurnRunner.AGENT_CONNECTOR_ID + "'.", scopeElement);
      }
    }
  }

  /**
   * What the conversation settings of CIB7-2137 cannot mean, refused at deployment rather than
   * on the first turn of the first instance.
   *
   * <p>Four things: a mode that is not one of the two; a total turn limit on a scope whose
   * entries share no conversation, where it would bound nothing a per-entry limit does not bound
   * already; that same limit when it is not a positive integer; and a continued conversation on
   * a parallel multi-instance scope, whose instances run at once and would write one conversation
   * concurrently — the losers fail with an {@code OptimisticLockingException} and replay a model
   * call each. Sequential multi-instance iterations share the conversation and total cap;
   * later iterations are re-entries and use followUp on their first turn.
   */
  protected void refuseAnImpossibleConversation(Element scopeElement, ScopeImpl scope,
      ActivityImpl activity, Map<String, String> properties) {
    String mode = properties.get(CONVERSATION);
    String trimmed = (mode == null) ? null : mode.trim();
    boolean perActivity = AdHocConversation.PER_ACTIVITY.equals(trimmed);

    if (trimmed != null && !perActivity && !AdHocConversation.PER_ENTRY.equals(trimmed)) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': '" + mode
          + "' is not a value of " + CONVERSATION + ". Use '" + AdHocConversation.PER_ENTRY
          + "', where every entry of the scope starts a new conversation, or '"
          + AdHocConversation.PER_ACTIVITY + "', where the conversation continues on every entry"
          + " of this scope within the scope enclosing it.", scopeElement);
    }

    String rawTotal = properties.get(MAX_TURNS_TOTAL);
    if (rawTotal != null && !rawTotal.trim().isEmpty()) {
      if (!perActivity) {
        throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': "
            + MAX_TURNS_TOTAL + " bounds the turns of every entry together, which only has a"
            + " meaning when the entries share a conversation. Set " + CONVERSATION + " to '"
            + AdHocConversation.PER_ACTIVITY + "', or use " + MAX_TURNS + " instead, which bounds"
            + " one entry.", scopeElement);
      }
      // Unlike maxTurns, an invalid value here cannot fall back to a safe default: there is no
      // sensible total to substitute, so AdHocAgentState.positiveProperty's fallback of 0 reads
      // at runtime as "no total cap" -- the one direction a safety limit must never fail open
      // in. Refused here instead, where a mistyped value is cheap to fix.
      if (!isPositiveInteger(rawTotal)) {
        throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': "
            + MAX_TURNS_TOTAL + " must be a positive integer, but is '" + rawTotal + "'. An"
            + " invalid value would silently disable the total cap at runtime instead of falling"
            + " back to one, unlike " + MAX_TURNS + ", which falls back to a safe default.",
            scopeElement);
      }
    }

    // Reserve the engine's full 64-character execution id without changing normal memory ids.
    int maxActivityIdLength = 255
        - AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX.length()
        - "adhoc-".length() - 64 - 1;
    // Counted in UTF-8 bytes, as the chat memory store counts the name at runtime (CIB7-2156): an
    // id that fits in characters but not in bytes would deploy and then fail on every step.
    if (perActivity && activity.getId().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
        > maxActivityIdLength) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': perActivity"
          + " conversation requires an activity id of at most " + maxActivityIdLength
          + " bytes in UTF-8 (as many ASCII characters) so the memory variable name fits the"
          + " 255-byte limit (reserving 64 characters for the enclosing execution id). Shorten"
          + " the activity id or use perEntry.", scopeElement);
    }

    if (perActivity && scope instanceof ActivityImpl && ((ActivityImpl) scope)
        .getActivityBehavior() instanceof ParallelMultiInstanceActivityBehavior) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': "
          + CONVERSATION + " '" + AdHocConversation.PER_ACTIVITY + "' is not supported on a"
          + " parallel multi-instance scope, because its instances run at the same time and"
          + " would write one conversation concurrently. Make the multi-instance sequential, or"
          + " use '" + AdHocConversation.PER_ENTRY + "'.", scopeElement);
    }
  }

  /** Whether {@code raw}, trimmed, parses as a positive {@code int}. */
  protected static boolean isPositiveInteger(String raw) {
    if (raw == null) {
      return false;
    }
    try {
      return Integer.parseInt(raw.trim()) > 0;
    } catch (NumberFormatException e) {
      return false;
    }
  }

  /**
   * Pulls the {@code followUp} input parameter out of {@code io}, if the connector declares one,
   * and returns it -- so the per-step evaluation in {@code AgenticTurnRunner.askTheAgent} never
   * sees it. {@code io.getInputParameters()} is the live list {@code IoMapping} keeps, not a
   * copy, so removing from it here is enough.
   */
  protected static InputParameter extractFollowUp(IoMapping io) {
    if (io == null) {
      return null;
    }
    java.util.Iterator<InputParameter> inputs = io.getInputParameters().iterator();
    while (inputs.hasNext()) {
      InputParameter candidate = inputs.next();
      if (AgenticTurnRunner.FOLLOW_UP_PARAMETER.equals(candidate.getName())) {
        inputs.remove();
        return candidate;
      }
    }
    return null;
  }

  /** The agent's connector needs a task, and must leave the conversation to the loop. */
  protected void refuseAConnectorWithoutATask(Element scopeElement, ActivityImpl activity,
      IoMapping io) {
    List<String> inputs = new ArrayList<String>();
    InputParameter message = null;
    if (io != null) {
      for (InputParameter input : io.getInputParameters()) {
        inputs.add(input.getName());
        if ("message".equals(input.getName())) {
          message = input;
        }
      }
    }
    if (message == null) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId()
          + "': an agentic scope needs a task for its agent. Add the input parameter 'message'"
          + " to the connector '" + AgenticTurnRunner.AGENT_CONNECTOR_ID + "'; it is evaluated"
          + " on every turn and may be assembled from process data, e.g. 'Handle order"
          + " ${orderNumber}.'", scopeElement);
    }
    // What the template writes until the field is filled in. It would deploy, and every turn
    // would then fail on the model's side with a request the agent cannot answer.
    if (message.getValueProvider() instanceof NullValueProvider) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId()
          + "': an agentic scope needs a task for its agent, but the input parameter 'message'"
          + " of the connector '" + AgenticTurnRunner.AGENT_CONNECTOR_ID + "' is empty. A"
          + " modeler leaves it empty when the template is applied. Fill in the agent's task; it"
          + " is evaluated on every turn and may be assembled from process data, e.g. 'Handle"
          + " order ${orderNumber}.'", scopeElement);
    }
    // The scope's tools are its children. A class registered through toolClasses would run inside
    // the step, outside the scope, and would not return at once as every tool of a step must
    // (CIB7-2148); ProcessStarterTool, the bundled one, even commits on a thread of its own.
    if (inputs.contains("toolClasses")) {
      throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': the input"
          + " parameter 'toolClasses' of the connector '" + AgenticTurnRunner.AGENT_CONNECTOR_ID
          + "' is not supported on an ad hoc sub process. Its tools are its own activities; model"
          + " what the class does as one of them, for example a service task or a call activity.",
          scopeElement);
    }
    for (String loopOwned : LOOP_PARAMETERS) {
      if (inputs.contains(loopOwned)) {
        throw new BpmnParseException("Ad hoc sub process '" + activity.getId() + "': the"
            + " input parameter '" + loopOwned + "' of the connector '"
            + AgenticTurnRunner.AGENT_CONNECTOR_ID + "' is set by the agentic loop itself, which"
            + " keeps one conversation per scope. Remove it from the connector.", scopeElement);
      }
    }
  }

  /** The {@code camunda:connectorId} of a connector element, or null. */
  protected static String connectorId(Element connector) {
    if (connector == null) {
      return null;
    }
    Element id = connector.element("connectorId");
    return (id == null) ? null : id.getText().trim();
  }

  protected static List<String> presentLimits(Map<String, String> properties) {
    return present(properties, LIMITS);
  }

  /** Which of {@code names} the scope carries, in the order they are declared. */
  protected static List<String> present(Map<String, String> properties, List<String> names) {
    List<String> present = new ArrayList<String>();
    for (String name : names) {
      if (properties.containsKey(name)) {
        present.add(name);
      }
    }
    return present;
  }

  /** What marks a scope as an agent, in words for a refusal. */
  protected static String marks(boolean template, List<String> limits, List<String> settings) {
    List<String> found = new ArrayList<String>();
    if (template) {
      found.add("the template '" + AD_HOC_TEMPLATE_NAME + "'");
    }
    if (!limits.isEmpty()) {
      found.add("the agent's limits " + String.join(", ", limits));
    }
    if (!settings.isEmpty()) {
      found.add("the agent's settings " + String.join(", ", settings));
    }
    return String.join(" and ", found);
  }

  /** The names of the scope's own {@code camunda:inputParameter}s, not those of a connector. */
  protected static List<String> scopeInputParameters(Element scopeElement) {
    List<String> names = new ArrayList<String>();
    Element inputOutput = BpmnParseUtil.findCamundaExtensionElement(scopeElement, "inputOutput");
    if (inputOutput != null) {
      for (Element parameter : inputOutput.elementsNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS,
          "inputParameter")) {
        names.add(parameter.attribute("name"));
      }
    }
    return names;
  }

  /** The parking condition: an agentic scope ends through its handler, never on its own. */
  public static class NeverCondition implements Condition {
    @Override
    public boolean evaluate(DelegateExecution execution) {
      return false;
    }

    @Override
    public boolean evaluate(VariableScope scope, DelegateExecution execution) {
      return false;
    }

    @Override
    public boolean tryEvaluate(VariableScope scope, DelegateExecution execution) {
      return false;
    }
  }
}
