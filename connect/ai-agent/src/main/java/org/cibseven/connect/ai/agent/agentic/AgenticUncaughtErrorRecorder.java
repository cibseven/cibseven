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
 * worker ends a task with an error, the watch only notes the code, and the first end in the same
 * command of an activity inside the scope that is not cancelled, the task's own, takes it here.
 * For that, this listener is set on the end of every activity inside an agentic scope, at any
 * depth. Built in, so {@code skipCustomListeners} does not skip it.
 */
public class AgenticUncaughtErrorRecorder implements ExecutionListener {

  private static final Logger LOG = LoggerFactory.getLogger(AgenticUncaughtErrorRecorder.class);

  /**
   * Never fails what it listens to: that is the end of an activity, and telling the agent about it
   * must not undo it.
   */
  @Override
  public void notify(DelegateExecution execution) {
    if (!(execution instanceof ExecutionEntity)) {
      return;
    }
    ExecutionEntity entity = (ExecutionEntity) execution;
    ActivityImpl activity = entity.getActivity();
    // Cancelled: whatever caught the error further out ends the scope around it; nothing to tell.
    if (activity == null || entity.isCanceled()) {
      return;
    }
    try {
      ScopeImpl scope = agenticScopeOf(activity);
      if (scope == null) {
        return;
      }
      String errorCode = AgenticCaughtError.takeUncaughtIn(scope);
      if (errorCode != null) {
        AdHocResults.recordUncaughtError(entity, AgenticToolEndRecorder.attachedTo(activity),
            chainActivityOf(activity, scope), errorCode);
      }
    } catch (RuntimeException e) {
      LOG.warn("Could not record that '{}' ended in a BPMN error nothing caught; the agent is"
          + " told it finished.", activity.getId(), e);
    }
  }

  /**
   * Records an error with the code {@code errorCode} that {@code thrower} threw and nothing caught
   * on its way out of the agentic scope {@code scopeId}, on the activity the thrower is at, or, in
   * a called process, on the call activity of the scope that called it.
   *
   * @return true when recorded; false when the error is not this scope's to record: thrown by the
   *     scope itself, or inside an agentic scope nested in it, whose own watch recorded it; null
   *     when {@code thrower} is null or at no activity, so where it was thrown is not known
   */
  static Boolean recordThrownBy(ExecutionEntity thrower, String scopeId, String errorCode) {
    if (thrower == null) {
      return null;
    }
    ExecutionEntity at = thrower;
    while (at != null) {
      ActivityImpl activity = at.getActivity();
      if (activity == null) {
        return null;
      }
      ScopeImpl scope = agenticScopeOf(activity);
      if (scope != null) {
        if (!scope.getId().equals(scopeId)) {
          return Boolean.FALSE;
        }
        AdHocResults.recordUncaughtError(at, AgenticToolEndRecorder.attachedTo(activity),
            chainActivityOf(activity, scope), errorCode);
        return Boolean.TRUE;
      }
      // Outside every agentic scope of this process: in a called process, the call activity.
      ExecutionEntity instance = at.getProcessInstance();
      at = (instance == null) ? null : instance.getSuperExecution();
    }
    return Boolean.FALSE;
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
