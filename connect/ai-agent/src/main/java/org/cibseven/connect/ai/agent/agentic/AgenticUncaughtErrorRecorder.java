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

import org.cibseven.bpm.engine.delegate.DelegateExecution;
import org.cibseven.bpm.engine.delegate.ExecutionListener;
import org.cibseven.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.cibseven.bpm.engine.impl.pvm.process.ActivityImpl;
import org.cibseven.bpm.engine.impl.pvm.process.ScopeImpl;
import org.cibseven.connect.ai.agent.impl.AdHocResults;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records on a tool's performance that an activity of its flow ended in a BPMN error nothing
 * caught, with the error's code (CIB7-2438).
 *
 * <p>The engine ends such an activity as if it had completed ({@code BpmnExceptionHandler},
 * {@code enableExceptionsAfterUnhandledBpmnError} off by default), and the agent was told the
 * tool finished, with no word of the error. The error is offered to the watch on the agentic
 * scope ({@link AgenticCaughtError#watchScope}) on its way out. When an execution threw it, as a
 * delegate, a script or an error end event does, the watch records it at once, through {@link
 * #recordThrownBy}, on the activity that execution is at: in a called process, on the call
 * activity that called it. Should a handler further out catch it after all, that handler cancels
 * the scope and what was recorded goes with it.
 *
 * <p>When no execution threw it, as when a person through the task service or an external task
 * worker ends a task with an error, the watch only notes the code, and the task's own end, which
 * the engine runs as if the task had completed, takes it here, in the same command. The task may
 * be in a process a call activity tool calls, which goes on running on another branch, so the
 * call activity does not end with it: the error is recorded on the call activity all the same.
 * A delegate that waits, ended by a signal, throws from no operation too. For that, this
 * listener is set on the end of every user task, external task and delegate (class, delegate
 * expression, custom behaviour) of every process, and returns at once while no note is open.
 * Built in, so {@code skipCustomListeners} does not skip it.
 */
public class AgenticUncaughtErrorRecorder implements ExecutionListener {

  private static final Logger LOG = LoggerFactory.getLogger(AgenticUncaughtErrorRecorder.class);

  /**
   * Never fails what it listens to: that is the end of an activity, and telling the agent about it
   * must not undo it.
   */
  @Override
  public void notify(DelegateExecution execution) {
    // On every task a person, a worker or a signal ends, of every process: nothing to do while no
    // note is open.
    if (!AgenticCaughtError.hasUncaughtInScope() || !(execution instanceof ExecutionEntity)) {
      return;
    }
    ExecutionEntity entity = (ExecutionEntity) execution;
    ActivityImpl activity = entity.getActivity();
    // Cancelled: whatever caught the error further out ends the scope around it; nothing to tell.
    if (activity == null || entity.isCanceled()) {
      return;
    }
    try {
      ExecutionEntity at = toolExecutionOf(entity);
      if (at == null) {
        return;
      }
      ScopeImpl scope = agenticScopeOf(activityOf(at));
      AgenticCaughtError.Caught noted = AgenticCaughtError.takeUncaughtIn(scope);
      if (noted != null) {
        AdHocResults.recordUncaughtError(at, AgenticToolEndRecorder.attachedTo(activityOf(at)),
            chainActivityOf(activityOf(at), scope), noted.errorCode(),
            isInCalledProcess(entity, at));
      }
    } catch (RuntimeException e) {
      LOG.warn("Could not record that '{}' ended in a BPMN error nothing caught; the agent is"
          + " told it finished.", activity.getId(), e);
    }
  }

  /**
   * {@code execution} itself when it is inside an agentic scope; otherwise, in a called process,
   * the first execution up the chain of calling executions that is: a call activity tool. Null
   * outside every agentic scope.
   *
   * <p>An execution at no activity, a scope execution with concurrent children for one, stands
   * for the first of its parents in its own process that is at one: a concurrent execution at a
   * tool, which is then the tool. Null when that is the agentic scope itself, whose tool is not
   * known, or there is none: such an execution never stands for the call activity of a process
   * that called its own.
   */
  static ExecutionEntity toolExecutionOf(ExecutionEntity execution) {
    ExecutionEntity at = execution;
    if (at != null && activityOf(at) == null) {
      do {
        at = at.getParent();
      } while (at != null && activityOf(at) == null);
      if (at == null || isAgenticScope(activityOf(at))) {
        return null;
      }
    }
    while (at != null) {
      ActivityImpl activity = activityOf(at);
      if (activity != null && agenticScopeOf(activity) != null) {
        return at;
      }
      ExecutionEntity instance = at.getProcessInstance();
      at = (instance == null) ? null : instance.getSuperExecution();
    }
    return null;
  }

  /**
   * Records an error with the code {@code errorCode} that {@code thrower} threw and nothing caught
   * on its way out of the agentic scope {@code watch} is on, on the activity the thrower is at,
   * or, in a called process, on the call activity of the scope that called it.
   *
   * @param watch the watch on the agentic scope that was offered the error
   * @return whether it is recorded; not when the error is not this scope's to record: thrown by
   *     the scope itself, or inside an agentic scope nested in it, whose own watch recorded it; nor
   *     when no tool stands for the thrower (see {@link #toolExecutionOf}) or the tool's
   *     performance is gone
   */
  static boolean recordThrownBy(ExecutionEntity thrower, AgenticCaughtError watch,
      String errorCode) {
    ExecutionEntity at = (thrower == null) ? null : toolExecutionOf(thrower);
    if (at == null) {
      return false;
    }
    ActivityImpl activity = activityOf(at);
    ScopeImpl scope = agenticScopeOf(activity);
    if (!watch.isOn(scope)) {
      return false;
    }
    return AdHocResults.recordUncaughtError(at, AgenticToolEndRecorder.attachedTo(activity),
        chainActivityOf(activity, scope), errorCode, isInCalledProcess(thrower, at));
  }

  /**
   * Whether {@code thrower} is in a process {@code at}, a call activity tool, called, rather than
   * {@code at} itself or in its process.
   */
  static boolean isInCalledProcess(ExecutionEntity thrower, ExecutionEntity at) {
    return thrower != at && thrower.getProcessInstanceId() != null
        && !thrower.getProcessInstanceId().equals(at.getProcessInstanceId());
  }

  /**
   * Whether {@code one} and {@code other} are the same scope: the same object, or, should the
   * definition have been parsed again, of the same id in the same process definition. The id
   * alone is no name for it, a process a call activity tool calls may have a scope of the same id.
   */
  static boolean isSameScope(ScopeImpl one, ScopeImpl other) {
    if (one == other) {
      return true;
    }
    if (one == null || other == null || !one.getId().equals(other.getId())) {
      return false;
    }
    String oneDefinition = AgenticCaughtError.definitionIdOf(one);
    return oneDefinition != null && oneDefinition.equals(AgenticCaughtError.definitionIdOf(other));
  }

  /**
   * The activity {@code execution} is at; while it takes a sequence flow, at none, the activity
   * the flow leaves: a listener on the flow may throw.
   */
  static ActivityImpl activityOf(ExecutionEntity execution) {
    ActivityImpl activity = execution.getActivity();
    if (activity == null && execution.getTransition() != null
        && execution.getTransition().getSource() instanceof ActivityImpl) {
      activity = (ActivityImpl) execution.getTransition().getSource();
    }
    return activity;
  }

  /** Whether {@code activity} is an agentic scope itself: one with a catalogue. */
  private static boolean isAgenticScope(ActivityImpl activity) {
    return activity.getProperties().get(AdHocToolDescriptor.CATALOG) != null;
  }

  /** The innermost agentic scope around {@code activity}, or null outside every one. */
  static ScopeImpl agenticScopeOf(ActivityImpl activity) {
    ScopeImpl scope = activity.getFlowScope();
    while (scope != null && scope.getProperties().get(AdHocToolDescriptor.CATALOG) == null) {
      scope = (scope instanceof ActivityImpl) ? ((ActivityImpl) scope).getFlowScope() : null;
    }
    return scope;
  }

  /**
   * The activity of the scope's own flow {@code activity} is, or is inside, as the agent knows it:
   * the tool, or an activity further along its chain; not its multi-instance body.
   */
  static String chainActivityOf(ActivityImpl activity, ScopeImpl scope) {
    ActivityImpl child = activity;
    while (child.getFlowScope() != scope && child.getFlowScope() instanceof ActivityImpl) {
      child = (ActivityImpl) child.getFlowScope();
    }
    return AgenticToolEndRecorder.attachedTo(child);
  }
}
