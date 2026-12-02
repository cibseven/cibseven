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
 * tool finished, with no word of the error. The error was offered to the watch on the agentic
 * scope ({@link AgenticCaughtError#watchScope}) on its way out, which noted its code; the first
 * end in the same command, of an activity inside that scope that is not cancelled, is the
 * throwing activity's own, and takes it here.
 *
 * <p>Set by the parse listener on the end of every activity inside an agentic scope, at any
 * depth: a delegate, a script, a person through the task service or an external task worker may
 * throw, and so may an error end event inside a sub process. Built in, so
 * {@code skipCustomListeners} does not skip it.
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
