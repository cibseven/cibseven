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
import org.cibseven.bpm.engine.impl.pvm.process.TransitionImpl;
import org.cibseven.bpm.engine.impl.pvm.runtime.ActivityInstanceState;
import org.cibseven.connect.ai.agent.impl.AdHocResults;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records the code of a BPMN error nothing caught on the tool whose flow threw it (CIB7-2438).
 *
 * <p>The engine ends such an activity as if it had completed. An error an execution threw is
 * recorded by the scope's watch ({@link AgenticCaughtError#watchScope}) through
 * {@link #recordThrownBy}. An error thrown from no operation (task service, external task worker,
 * signal) is only noted there; this end listener, set on every user task, external task and
 * delegate, records it in the same command, also when the tool is a call activity the error did
 * not end.
 *
 * <p>Built in, so {@code skipCustomListeners} does not skip it. Recorded at once: should a
 * handler further out catch the error after all, it cancels the scope and the record with it.
 * With {@code enableExceptionsAfterUnhandledBpmnError} on, nothing is recorded.
 */
public class AgenticUncaughtErrorRecorder implements ExecutionListener {

  private static final Logger LOG = LoggerFactory.getLogger(AgenticUncaughtErrorRecorder.class);

  /** Never fails: telling the agent must not undo the activity's end. */
  @Override
  public void notify(DelegateExecution execution) {
    // Set on every task of every process: nothing to do while no note is open.
    if (!AgenticCaughtError.hasUncaughtInScope() || !(execution instanceof ExecutionEntity)) {
      return;
    }
    ExecutionEntity entity = (ExecutionEntity) execution;
    ActivityImpl activity = entity.getActivity();
    if (activity == null) {
      return;
    }
    try {
      ExecutionEntity at = toolExecutionOf(entity);
      if (at == null) {
        return;
      }
      ScopeImpl scope = agenticScopeOf(activityOf(at));
      AgenticCaughtError.Caught noted = AgenticCaughtError.takeUncaughtIn(scope);
      // Cancelled: whatever caught the error further out ends the scope around it; nothing to
      // tell. Taken all the same: a later end in this invocation must not take it as its own.
      if (noted != null && !entity.isCanceled()) {
        AdHocResults.recordUncaughtError(at, AgenticToolEndRecorder.attachedTo(activityOf(at)),
            chainActivityOf(activityOf(at), scope), noted.errorCode(),
            isInCalledProcess(entity, at), false);
      }
    } catch (RuntimeException e) {
      LOG.warn("Could not record that '{}' ended in a BPMN error nothing caught; the agent is"
          + " told it finished.", activity.getId(), e);
    }
  }

  /**
   * The execution of the tool {@code execution} belongs to: itself inside an agentic scope, else
   * the first calling execution that is (a call activity tool). Null outside every agentic scope,
   * and for an execution at no activity: no reachable case is known, so it is not attributed.
   * Callers handle that case first; the watch on the scope logs it (see
   * {@link AgenticCaughtError}).
   */
  static ExecutionEntity toolExecutionOf(ExecutionEntity execution) {
    if (execution != null && activityOf(execution) == null) {
      return null;
    }
    ExecutionEntity at = execution;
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
   * Records the error {@code errorCode} that {@code thrower} threw on the tool it belongs to.
   *
   * @return false when the error is not this watch's scope's, no tool stands for the thrower, or
   *     the tool's performance is gone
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
        chainActivityOf(activity, scope), errorCode, isInCalledProcess(thrower, at),
        isTakingAFlowFrom(at, activity));
  }

  /**
   * Whether {@code at} is taking a sequence flow leaving {@code activity}, one with an id or
   * without. The engine clears the flow before the destination's start listeners run, so on a
   * flow back to {@code activity} an error there is its own again; the state check only guards
   * against that order changing.
   */
  static boolean isTakingAFlowFrom(ExecutionEntity at, ActivityImpl activity) {
    TransitionImpl flow = at.getTransition();
    return flow != null && flow.getSource() == activity
        && !at.isInState(ActivityInstanceState.STARTING);
  }

  /** Whether {@code thrower} is in a process that the call activity tool {@code at} called. */
  static boolean isInCalledProcess(ExecutionEntity thrower, ExecutionEntity at) {
    return thrower != at && thrower.getProcessInstanceId() != null
        && !thrower.getProcessInstanceId().equals(at.getProcessInstanceId());
  }

  /**
   * Whether both are the same scope: the same object, or the same id in the same process
   * definition (after a re-parse). The id alone is not unique across called processes.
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

  /** The activity {@code execution} is at, or the source of the sequence flow it takes. */
  static ActivityImpl activityOf(ExecutionEntity execution) {
    ActivityImpl activity = execution.getActivity();
    if (activity == null && execution.getTransition() != null
        && execution.getTransition().getSource() instanceof ActivityImpl) {
      activity = (ActivityImpl) execution.getTransition().getSource();
    }
    return activity;
  }

  /** The innermost agentic scope around {@code activity}, or null outside every one. */
  static ScopeImpl agenticScopeOf(ActivityImpl activity) {
    ScopeImpl scope = activity.getFlowScope();
    while (scope != null && scope.getProperties().get(AdHocToolDescriptor.CATALOG) == null) {
      scope = (scope instanceof ActivityImpl) ? ((ActivityImpl) scope).getFlowScope() : null;
    }
    return scope;
  }

  /** The activity of the scope's own flow that {@code activity} is or is inside. */
  static String chainActivityOf(ActivityImpl activity, ScopeImpl scope) {
    ActivityImpl child = activity;
    while (child.getFlowScope() != scope && child.getFlowScope() instanceof ActivityImpl) {
      child = (ActivityImpl) child.getFlowScope();
    }
    return AgenticToolEndRecorder.attachedTo(child);
  }
}
