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
 * Remembers, for every command, the execution context that was current when it began
 * (CIB7-2438).
 *
 * <p>The engine runs every operation of an execution with that execution as the current context,
 * so a delegate, a script or an error end event that throws a BPMN error throws it from the
 * context of its own execution. A task the task service or the external task service ends with an
 * error throws it from no operation: the current context is still the one the command began with,
 * none at all when a person or a worker calls the service, the calling delegate's own when a
 * delegate does. Whether the context belongs to the running command or to a command further out
 * tells which: and only that context does, not the command, since in the same command the error
 * may end the task's scope, the flow go on, and an activity further along throw from its own.
 *
 * <p>After the engine's command context interceptor, so the command's invocation context is set;
 * one instance per interceptor chain, since an interceptor knows its next.
 * {@link AgenticAdHocProcessEnginePlugin} adds it to the custom post command interceptors of both
 * chains. An engine configured with chains of its own, or a plugin after this one that replaces
 * those lists, keeps it by adding a new instance to each chain after the command context
 * interceptor, and the plugin warns at start when a chain lacks one. Without it, errors are
 * attributed by the command that runs: a person's or a worker's error by the task or external
 * task service command, every other one, a task listener's among them, to the operation it was
 * thrown from, which for a listener of a task the command ends may name the wrong activity.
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
   * Whether {@code context} is the one the running command began with, and so not one of its own
   * operations: true or false; null when not known, because this interceptor is not in the chain
   * the running command came through, of this engine: a command of another engine, which a
   * delegate called, is not this one's.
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
