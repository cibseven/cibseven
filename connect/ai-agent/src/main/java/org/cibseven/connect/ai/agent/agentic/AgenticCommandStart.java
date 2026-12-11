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

import java.util.ArrayDeque;
import java.util.Deque;

import org.cibseven.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.cibseven.bpm.engine.impl.context.Context;
import org.cibseven.bpm.engine.impl.context.CoreExecutionContext;
import org.cibseven.bpm.engine.impl.interceptor.Command;
import org.cibseven.bpm.engine.impl.interceptor.CommandInterceptor;
import org.cibseven.bpm.engine.impl.interceptor.CommandInvocationContext;

/**
 * Remembers the execution context each command began with (CIB7-2438). A BPMN error thrown while
 * that context is still current came from no operation of the command (task service, external
 * task worker), not from a delegate, script or error end event. The context decides, not the
 * command: in the same command the flow may go on and a later activity throw from its own.
 *
 * <p>Must sit after the command context interceptor, one instance per chain.
 * {@link AgenticAdHocProcessEnginePlugin} adds it; with custom chains, add a new instance to each.
 * Without it, errors are attributed by command type, which may name the wrong activity for a task
 * listener.
 */
public class AgenticCommandStart extends CommandInterceptor {

  /** What every command running on this thread began with, innermost first. */
  private static final ThreadLocal<Deque<Start>> STARTS = new ThreadLocal<Deque<Start>>();

  private static final class Start {
    private final CommandInvocationContext invocation;
    private final ProcessEngineConfigurationImpl engine;
    private final CoreExecutionContext<?> context;

    private Start(CommandInvocationContext invocation, ProcessEngineConfigurationImpl engine,
        CoreExecutionContext<?> context) {
      this.invocation = invocation;
      this.engine = engine;
      this.context = context;
    }
  }

  @Override
  public <T> T execute(Command<T> command) {
    Deque<Start> starts = STARTS.get();
    if (starts == null) {
      starts = new ArrayDeque<Start>();
      STARTS.set(starts);
    }
    starts.push(new Start(Context.getCommandInvocationContext(),
        Context.getProcessEngineConfiguration(), Context.getCoreExecutionContext()));
    try {
      return next.execute(command);
    } finally {
      starts.pop();
      if (starts.isEmpty()) {
        STARTS.remove();
      }
    }
  }

  /**
   * Whether {@code context} is the one the running command began with; null when not known (this
   * interceptor is not in the chain of this engine's running command).
   */
  static Boolean isWhatTheCommandBeganWith(CoreExecutionContext<?> context) {
    Deque<Start> starts = STARTS.get();
    if (starts == null || starts.isEmpty()) {
      return null;
    }
    Start start = starts.peek();
    if (start.invocation == null || start.invocation != Context.getCommandInvocationContext()
        || start.engine != Context.getProcessEngineConfiguration()) {
      return null;
    }
    return start.context == context;
  }
}
