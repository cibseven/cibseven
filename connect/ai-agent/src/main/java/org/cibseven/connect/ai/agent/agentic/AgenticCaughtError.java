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

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import javax.script.ScriptException;

import org.cibseven.bpm.engine.ProcessEngineException;
import org.cibseven.bpm.engine.impl.bpmn.parser.ErrorEventDefinition;
import org.cibseven.bpm.engine.impl.context.BpmnExecutionContext;
import org.cibseven.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.cibseven.bpm.engine.impl.cmd.HandleExternalTaskCmd;
import org.cibseven.bpm.engine.impl.cmd.HandleTaskBpmnErrorCmd;
import org.cibseven.bpm.engine.impl.context.Context;
import org.cibseven.bpm.engine.impl.context.CoreExecutionContext;
import org.cibseven.bpm.engine.impl.interceptor.CommandContext;
import org.cibseven.bpm.engine.impl.interceptor.CommandInvocationContext;
import org.cibseven.bpm.engine.impl.interceptor.CommandContextListener;
import org.cibseven.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.cibseven.bpm.engine.impl.pvm.process.ActivityImpl;
import org.cibseven.bpm.engine.impl.pvm.process.ScopeImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * An error definition on an activity a boundary event of a tool is attached to, which remembers
 * what it was offered (CIB7-2166).
 *
 * <p>The engine hands the code of a BPMN error to the boundary event that catches it only through
 * {@code camunda:errorCodeVariable}, a process variable the modeller has to ask for, and a boundary
 * event without an error reference catches every code. Which one it was is asked of the
 * definitions, though: the engine offers the error to the definitions of each scope in turn, and
 * the first that catches it is the one whose boundary event runs next. Before it does, in the same
 * command, the activity the event is attached to is cancelled, and its end listener ({@link
 * AgenticToolEndRecorder}) takes the code from here: also when the boundary event itself continues
 * asynchronously. The engine does not learn about the agent, and the code is kept only on the
 * tool's performance, as an execution-local variable that goes with it.
 *
 * <p>Two kinds, both set by the parse listener:
 * <ul>
 * <li>in place of the engine's own definition of a boundary error event, with the same handler,
 * code, precedence and variables, so it catches exactly what that one caught and the modeller's
 * {@code errorCodeVariable} and {@code errorMessageVariable} are still written;</li>
 * <li>a watch on an activity that has boundary events, none of them an error event: it catches
 * nothing, and only notes that an error thrown there found no handler. The engine ends such an
 * activity as if it had completed, and its end must not count as the repair of an interruption
 * one of its other events recorded.</li>
 * <li>a watch on an agentic scope itself, last of its definitions (CIB7-2438): an error a tool
 * throws, anywhere inside it, that nothing inside the scope catches, is offered to it on its way
 * out, also from a tool without boundary events, which is no scope and has no definitions of its
 * own. It catches nothing either, and records the code on the tool whose execution threw it, or,
 * where no execution threw it, notes it for {@link AgenticUncaughtErrorRecorder} to take as the
 * engine ends the throwing activity as if it had completed.</li>
 * </ul>
 * An error nothing catches is noted by every kind, as long as nothing caught it after all.
 */
public class AgenticCaughtError extends ErrorEventDefinition {

  // 2: the watch on an agentic scope names its process definition by id (CIB7-2438).
  private static final long serialVersionUID = 2L;

  private static final Logger LOG = LoggerFactory.getLogger(AgenticCaughtError.class);

  /**
   * The precedence of a watch on a scope: below every definition the engine creates, which are
   * never negative (a boundary error event zero, or one with a code; an error event sub process
   * ten, or eleven), so it stays last however many the parser adds and sorts after it.
   */
  private static final int LAST = -1;

  /**
   * The last code a definition of this kind caught on this thread, with the command it was caught
   * in. Taken by the end listener of the activity the catching event is attached to, and cleared
   * when that command closes or fails, so no command holds on to another one's context.
   */
  private static final ThreadLocal<Caught> CAUGHT = new ThreadLocal<Caught>();

  /**
   * The BPMN errors definitions of this kind were offered and did not catch, while none caught
   * them, one per activity: an error is offered to the definitions of every scope on its way out,
   * so to those of an activity around the one that threw it too. Nothing at all may catch it: the
   * engine then ends the throwing activity as if it had completed ({@code BpmnExceptionHandler},
   * {@code enableExceptionsAfterUnhandledBpmnError} off by default), and its end must not count as
   * the repair of an earlier interruption.
   */
  private static final ThreadLocal<List<Caught>> UNCAUGHT = new ThreadLocal<List<Caught>>();

  /**
   * The BPMN errors the watches on agentic scopes were offered while nothing caught them, one per
   * scope, innermost first: an error leaves every agentic scope around the throwing activity on
   * its way out (CIB7-2438). Kept apart from {@link #UNCAUGHT}, which is about the activities
   * boundary events are attached to.
   */
  private static final ThreadLocal<List<Caught>> UNCAUGHT_IN_SCOPE = new ThreadLocal<List<Caught>>();

  /**
   * The errors the watches on agentic scopes recorded where they were thrown, in this command: the
   * engine offers an error to the definitions of a scope once for every execution of its own
   * between the thrower and the scope, twice from a concurrent execution, and one error must be
   * recorded once (CIB7-2438). An activity instance ends with its error nothing caught, so it
   * throws no second one; another instance of the same activity is another error.
   */
  private static final ThreadLocal<List<Caught>> RECORDED_IN_SCOPE =
      new ThreadLocal<List<Caught>>();

  /**
   * Clears what this thread caught or was offered in the command that closes, and only that: a
   * command that runs inside another and closes first leaves the outer one's alone. Stateless, so
   * one serves them all.
   */
  private static final CommandContextListener FORGET = new CommandContextListener() {
    @Override
    public void onCommandContextClose(CommandContext commandContext) {
      forget(commandContext);
    }

    @Override
    public void onCommandFailed(CommandContext commandContext, Throwable t) {
      forget(commandContext);
    }
  };

  private static void forget(CommandContext commandContext) {
    Caught caught = CAUGHT.get();
    if (caught != null && caught.command == commandContext) {
      CAUGHT.remove();
    }
    removeOf(UNCAUGHT, commandContext);
    removeOf(UNCAUGHT_IN_SCOPE, commandContext);
    removeOf(RECORDED_IN_SCOPE, commandContext);
  }

  /** Removes what {@code notes} holds of {@code command}, and the list once it is empty. */
  private static void removeOf(ThreadLocal<List<Caught>> notes, CommandContext command) {
    List<Caught> noted = notes.get();
    if (noted == null) {
      return;
    }
    for (Iterator<Caught> it = noted.iterator(); it.hasNext();) {
      if (it.next().command == command) {
        it.remove();
      }
    }
    if (noted.isEmpty()) {
      notes.remove();
    }
  }

  /** Adds {@code note} to {@code notes}, and forgets it when its command closes or fails. */
  private static void note(ThreadLocal<List<Caught>> notes, Caught note) {
    List<Caught> noted = notes.get();
    if (noted == null) {
      noted = new ArrayList<Caught>();
      notes.set(noted);
    }
    noted.add(note);
    note.command.registerCommandContextListener(FORGET);
  }

  /**
   * What a definition caught or was offered: in which command, on which activity, which boundary
   * event handles it, which code, and for a Java exception mapped to an error, the class thrown.
   */
  static final class Caught {
    private final CommandContext command;
    private final String attachedTo;
    private final String handlerActivityId;
    private final String errorCode;
    private final String exceptionClass;
    /** For a note of a watch on an agentic scope, that watch; null otherwise. */
    private final AgenticCaughtError watch;
    /**
     * For a note of a watch on an agentic scope, the command invocation the error was thrown in:
     * the end of the task that threw it runs in the same one, and a task that ends in another
     * command run inside the same outer one, normally, is not the one that threw it.
     */
    private final Object invocation;
    /** For an error a watch recorded where it was thrown, the activity instance that threw it. */
    private Object thrownBy;

    private Caught(CommandContext command, String attachedTo, String handlerActivityId,
        String errorCode, String exceptionClass) {
      this(command, attachedTo, handlerActivityId, errorCode, exceptionClass, null);
    }

    private Caught(CommandContext command, String attachedTo, String handlerActivityId,
        String errorCode, String exceptionClass, AgenticCaughtError watch) {
      this.command = command;
      this.attachedTo = attachedTo;
      this.handlerActivityId = handlerActivityId;
      this.errorCode = errorCode;
      this.exceptionClass = exceptionClass;
      this.watch = watch;
      this.invocation = (watch == null) ? null : Context.getCommandInvocationContext();
    }

    String handlerActivityId() {
      return handlerActivityId;
    }

    String errorCode() {
      return errorCode;
    }

    /** The class of the Java exception thrown, or null for a BPMN error. */
    String exceptionClass() {
      return exceptionClass;
    }
  }

  /** The id of the activity this definition sits on, the one its boundary events attach to. */
  private final String attachedTo;

  /** Whether this is a watch, which catches nothing. */
  private final boolean watchOnly;

  /**
   * For the watch on an agentic scope, for its tools' errors, that scope, {@code attachedTo}
   * itself: its id alone is no name for it, a process a call activity tool calls may have an
   * agentic scope of the same id. Null for every other kind.
   */
  private final transient ActivityImpl scope;

  /**
   * For the watch on an agentic scope, the id of its process definition, which with
   * {@code attachedTo} names the scope where the watch lost {@code scope}, read back from a cache
   * that serializes. The id, not the key: a tool may call another version of the same process.
   * Taken from {@code scope} as the watch is written: while the definition is parsed, as the
   * watch is built, the deployer has not given it its id yet.
   */
  private String scopeDefinitionId;

  /** Whether this is the watch on an agentic scope. */
  private final boolean onScope;

  /** In place of {@code original}, a definition on {@code attachedTo}: catches what it caught. */
  public AgenticCaughtError(ErrorEventDefinition original, ActivityImpl attachedTo) {
    super(original.getHandlerActivityId());
    setErrorCode(original.getErrorCode());
    // getPrecedence() adds one for a definition with a code; the field holds it without.
    setPrecedence(original.getPrecedence() - (original.getErrorCode() != null ? 1 : 0));
    setErrorCodeVariable(original.getErrorCodeVariable());
    setErrorMessageVariable(original.getErrorMessageVariable());
    this.attachedTo = attachedTo.getId();
    this.watchOnly = false;
    this.onScope = false;
    this.scope = null;
  }

  /**
   * A watch on {@code attachedTo}, which catches nothing. Its handler is {@code handler}, an
   * activity that contains none: the engine looks the handler up before it asks, and would take
   * the activity itself, a sub process around the throwing activity, for an event sub process
   * that throws the error again, and never ask.
   */
  private AgenticCaughtError(ActivityImpl attachedTo, ActivityImpl handler, boolean onScope) {
    super(handler.getId());
    this.attachedTo = attachedTo.getId();
    this.watchOnly = true;
    this.onScope = onScope;
    this.scope = onScope ? attachedTo : null;
    if (onScope) {
      setPrecedence(LAST);
    }
  }

  /** A watch on {@code attachedTo}, handled by its boundary event {@code boundaryEvent}. */
  static AgenticCaughtError watch(ActivityImpl attachedTo, ActivityImpl boundaryEvent) {
    return new AgenticCaughtError(attachedTo, boundaryEvent, false);
  }

  /**
   * The watch on the agentic scope {@code scope}, handled by {@code leaf}, an activity inside it
   * that contains no other, so it is around no activity that throws (CIB7-2438).
   */
  static AgenticCaughtError watchScope(ActivityImpl scope, ActivityImpl leaf) {
    return new AgenticCaughtError(scope, leaf, true);
  }

  private void writeObject(ObjectOutputStream out) throws IOException {
    if (scope != null) {
      scopeDefinitionId = definitionIdOf(scope);
    }
    out.defaultWriteObject();
  }

  /** The id of the process definition {@code activity} is in, or null when not known. */
  static String definitionIdOf(ScopeImpl activity) {
    return (activity == null || activity.getProcessDefinition() == null) ? null
        : activity.getProcessDefinition().getId();
  }

  /**
   * Whether {@code scope} is the agentic scope this watch is on: the same, or, should the
   * definition have been parsed again, of the same id in the same process definition, also where
   * the watch lost its scope (CIB7-2438). The id alone is no name for it: a process a call activity
   * tool calls, another version of this one too, may have a scope of the same id.
   */
  boolean isOn(ScopeImpl scope) {
    if (scope == null || !onScope) {
      return false;
    }
    if (this.scope != null) {
      return AgenticUncaughtErrorRecorder.isSameScope(scope, this.scope);
    }
    return attachedTo.equals(scope.getId())
        && scopeDefinitionId != null && scopeDefinitionId.equals(definitionIdOf(scope));
  }

  /** Whether this is the watch on an agentic scope, not on an activity with boundary events. */
  boolean isOnScope() {
    return onScope;
  }

  /**
   * Whether this definition catches {@code errorCode}, noting nothing: for a check at parse time,
   * which runs in a command too when a definition is parsed again, and must not leave a code for
   * an activity that ends in it (CIB7-2166, review).
   */
  boolean matches(String errorCode) {
    return !watchOnly && super.catchesError(errorCode);
  }

  @Override
  public boolean catchesError(String errorCode) {
    boolean catches = matches(errorCode);
    CommandContext command = Context.getCommandContext();
    if (command == null) {
      return catches;
    }
    if (catches) {
      remember(command, errorCode, null);
    } else if (!onScope) {
      note(UNCAUGHT, new Caught(command, attachedTo, getHandlerActivityId(), errorCode, null));
    } else {
      watchScope(command, errorCode);
    }
    return catches;
  }

  /**
   * The watch on an agentic scope, offered an error nothing inside it caught (CIB7-2438). Never
   * fails: the engine is propagating an error, and telling the agent about it must not turn it
   * into another.
   */
  private void watchScope(CommandContext command, String errorCode) {
    try {
      ProcessEngineConfigurationImpl engine = Context.getProcessEngineConfiguration();
      if (engine != null && engine.isEnableExceptionsAfterUnhandledBpmnError()) {
        // The engine fails the command instead of ending the activity as if it had completed:
        // nothing is swallowed, nothing to tell. Not only defensive: a delegate that catches the
        // failure of a command it ran inside its own commits whatever would be recorded here.
        return;
      }
      ExecutionEntity thrower = thrower();
      if (thrower == null) {
        // Thrown from no operation, by a person through the task service or by an external task
        // worker: the end of the task that threw it, which the engine runs next, takes the note.
        note(UNCAUGHT_IN_SCOPE,
            new Caught(command, attachedTo, getHandlerActivityId(), errorCode, null, this));
      } else {
        // Known where it was thrown: recorded there, or not this scope's; nothing to leave open.
        Object thrownBy = thrownBy(thrower);
        if (!isRecorded(command, thrownBy, errorCode)
            && AgenticUncaughtErrorRecorder.recordThrownBy(thrower, this, errorCode)) {
          Caught recorded = new Caught(command, attachedTo, getHandlerActivityId(), errorCode,
              null, this);
          recorded.thrownBy = thrownBy;
          note(RECORDED_IN_SCOPE, recorded);
        }
      }
    } catch (RuntimeException e) {
      LOG.warn("Could not record the BPMN error nothing caught in '{}'; the agent is told the tool"
          + " finished.", attachedTo, e);
    }
  }

  /**
   * What names one throw of {@code thrower}: its execution, its activity instance, and the
   * activity or sequence flow it is at. The activity instance alone does not: an execution that
   * takes a sequence flow has left its activity's instance for that of its flow scope, which
   * concurrent executions taking flows share.
   */
  private static String thrownBy(ExecutionEntity thrower) {
    ActivityImpl activity = thrower.getActivity();
    Object flow = (thrower.getTransition() == null) ? null : thrower.getTransition().getId();
    return thrower.getId() + "|" + thrower.getActivityInstanceId() + "|"
        + (activity == null ? null : activity.getId()) + "|" + flow;
  }

  /**
   * Whether this watch recorded the error {@code errorCode} {@code thrownBy} threw already, in
   * {@code command}: offered it again on the same way out.
   */
  private boolean isRecorded(CommandContext command, Object thrownBy, String errorCode) {
    List<Caught> recorded = RECORDED_IN_SCOPE.get();
    if (recorded == null) {
      return false;
    }
    for (Caught one : recorded) {
      if (one.command == command && one.watch == this && thrownBy.equals(one.thrownBy)
          && (errorCode == null ? one.errorCode == null : errorCode.equals(one.errorCode))) {
        return true;
      }
    }
    return false;
  }

  /**
   * The execution that threw the error being offered: the one whose operation runs, as a delegate,
   * a script or an error end event throws. Null when the error comes from no operation of the
   * running command, as when a person or an external task worker ends a task with an error, or a
   * delegate does so through the services: the current context is then the one the command began
   * with, none or the calling delegate's, which did not throw it (see {@link AgenticCommandStart}).
   */
  private static ExecutionEntity thrower() {
    CoreExecutionContext<?> current = Context.getCoreExecutionContext();
    // None, or a case execution's: no BPMN operation threw it.
    if (!(current instanceof BpmnExecutionContext)) {
      return null;
    }
    BpmnExecutionContext context = (BpmnExecutionContext) current;
    Boolean began = AgenticCommandStart.isWhatTheCommandBeganWith(context);
    if (began == null) {
      // Not known: no interceptor in the chain the command came through (the engine warns of it
      // at start). The commands that end a task with an error from no operation are told by
      // name: a person's, and a worker's, whose external task may throw on completion or failure
      // too (camunda:errorEventDefinition).
      CommandInvocationContext invocation = Context.getCommandInvocationContext();
      Object command = (invocation == null) ? null : invocation.getCommand();
      began = command instanceof HandleTaskBpmnErrorCmd
          || command instanceof HandleExternalTaskCmd;
    }
    return began ? null : context.getExecution();
  }

  /** Whether a watch on a scope noted an error on this thread that nothing has taken yet. */
  static boolean hasUncaughtInScope() {
    return UNCAUGHT_IN_SCOPE.get() != null;
  }

  /**
   * A Java exception mapped to an error: its code is the class this definition names, which may
   * be a superclass of the one thrown. That one is kept too, unwrapped as the engine unwraps it
   * to match. An exception nothing catches fails the command, so nothing is noted for it.
   */
  @Override
  public boolean catchesException(Exception ex) {
    boolean catches = !watchOnly && super.catchesException(ex);
    CommandContext command = Context.getCommandContext();
    if (catches && command != null) {
      Exception thrown = ex;
      while ((thrown instanceof ProcessEngineException || thrown instanceof ScriptException)
          && thrown.getCause() instanceof Exception) {
        thrown = (Exception) thrown.getCause();
      }
      remember(command, getErrorCode(), thrown.getClass().getName());
    }
    return catches;
  }

  private void remember(CommandContext command, String errorCode, String exceptionClass) {
    CAUGHT.set(new Caught(command, attachedTo, getHandlerActivityId(), errorCode, exceptionClass));
    // Caught after all, by this definition: what the others were offered on its way is moot.
    removeOf(UNCAUGHT, command);
    removeOf(UNCAUGHT_IN_SCOPE, command);
    command.registerCommandContextListener(FORGET);
  }

  /**
   * What a boundary event attached to {@code attachedTo} caught in the running command, or null
   * when none did. Taken, so it is reported once; what belongs to another activity stays.
   */
  static Caught takeCaughtOn(ActivityImpl attachedTo) {
    Caught caught = CAUGHT.get();
    if (!on(caught, attachedTo)) {
      return null;
    }
    CAUGHT.remove();
    return caught;
  }

  /**
   * Whether a BPMN error thrown by {@code attachedTo}, or inside it, in the running command was
   * offered to the definitions on it and caught by none, nor by anything else. Taken.
   */
  static boolean takeUncaughtOn(ActivityImpl attachedTo) {
    List<Caught> uncaught = UNCAUGHT.get();
    boolean found = false;
    if (uncaught != null) {
      for (Iterator<Caught> it = uncaught.iterator(); it.hasNext();) {
        if (on(it.next(), attachedTo)) {
          it.remove();
          found = true;
        }
      }
    }
    return found;
  }

  /**
   * The note of a BPMN error thrown inside the agentic scope {@code scope} in the running command
   * invocation from no operation, which nothing caught on its way out of it, or null (CIB7-2438).
   * Taken with every other such note of the invocation, of the scopes further out too: one error
   * is ended once, by the activity that threw it.
   */
  static Caught takeUncaughtIn(ScopeImpl scope) {
    List<Caught> uncaught = UNCAUGHT_IN_SCOPE.get();
    if (uncaught == null) {
      return null;
    }
    CommandContext command = Context.getCommandContext();
    Caught found = null;
    // The newest: one an earlier error left behind is not this one's.
    for (int i = uncaught.size() - 1; i >= 0 && found == null; i--) {
      Caught one = uncaught.get(i);
      if (one.command == command && one.invocation == Context.getCommandInvocationContext()
          && one.watch.isOn(scope)) {
        found = one;
      }
    }
    if (found != null) {
      // Those of this invocation only: a command run inside it, or around it, keeps its own.
      for (Iterator<Caught> it = uncaught.iterator(); it.hasNext();) {
        Caught one = it.next();
        if (one.command == command && one.invocation == found.invocation) {
          it.remove();
        }
      }
      if (uncaught.isEmpty()) {
        UNCAUGHT_IN_SCOPE.remove();
      }
    }
    return found;
  }

  /** Whether {@code caught} is of the running command and of a definition on {@code attachedTo}. */
  private static boolean on(Caught caught, ActivityImpl attachedTo) {
    return caught != null && caught.command == Context.getCommandContext()
        && caught.attachedTo.equals(attachedTo.getId());
  }
}
