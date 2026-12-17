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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import org.cibseven.connect.ai.agent.agentic.AdHocAgentState;
import org.cibseven.connect.ai.agent.agentic.AdHocToolDescriptor;
import org.cibseven.connect.ai.agent.agentic.AgenticToolEndRecorder;
import org.cibseven.bpm.engine.impl.bpmn.behavior.MultiInstanceActivityBehavior;
import org.cibseven.bpm.engine.impl.bpmn.helper.BpmnProperties;
import org.cibseven.bpm.engine.impl.core.variable.mapping.IoMapping;
import org.cibseven.bpm.engine.impl.core.variable.mapping.OutputParameter;
import org.cibseven.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.cibseven.bpm.engine.impl.pvm.PvmActivity;
import org.cibseven.bpm.engine.impl.pvm.process.ActivityImpl;
import org.cibseven.bpm.engine.impl.pvm.process.ActivityStartBehavior;
import org.cibseven.bpm.engine.impl.pvm.process.ScopeImpl;
import org.cibseven.bpm.engine.impl.pvm.runtime.PvmExecutionImpl;
import org.cibseven.bpm.engine.variable.type.ValueType;
import org.cibseven.bpm.engine.variable.value.TypedValue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What the agent is told finished since it last looked: one entry per performance of a tool,
 * taken as the child ends and kept on the agent state until it has been shown.
 *
 * <p>Taken as the child ends, because that is the one moment its declared variables still hold
 * what this performance produced: two runs of one tool leave one set of variables, and reading
 * them at the next step would show the second twice or the first never. The scope's behaviour
 * says when that moment is ({@code AdHocSubProcessObserver}), so nothing is installed into the
 * scope's {@code outputCollection}; that belongs to the modeller (CIB7-2147).
 *
 * <p>Kept on the agent state, a sibling of the tools, so no tool can rewrite what the agent is
 * told, and one per scope execution, so two agents, the instances of a multi-instance agent and a
 * scope entered again each see only their own. The list goes with the scope.
 *
 * <p>A tool that holds its results in an execution of its own loses them before its child ends;
 * {@link #carry} keeps them on the child's execution as the tool ends, and the child's end takes
 * them into the list (CIB7-2215). An entry is still written only there.
 *
 * <p>Each entry is a variable of its own on the agent state, {@code adHocAgentResults~<n>} with
 * its position in the list padded with zeros to ten digits, written once as its child ends and
 * never again (CIB7-2156). The list was one variable rewritten whole on every child's end, so at
 * history level full each end stored every entry before it once more: quadratic in the
 * performances. A list an earlier version wrote, {@code adHocAgentResults} without a suffix, is
 * still read, before the entries; nothing writes it any more.
 *
 * <p>Only a child that ends writes an entry; a step moves a <b>read position</b> and records what
 * a tool result already showed, both in the agent's state map, which only a step writes. A child
 * ending while a step waits for the model therefore meets no row the step changes, and neither has
 * to be repeated (T01). So does a child that records a BPMN error nothing caught: the copy kept
 * for its cancellation is a variable of its own (see {@link #UNCAUGHT_KEPT_PREFIX}). Two children ending at once take the same next position: the second insert
 * fails on the engine's unique index of variable names ({@code ACT_UNIQ_VARIABLE}), as the second
 * update of the one list failed before. Run in a job, its transaction is retried and appends after
 * the first; a task completed through the API gets the exception, as it did then.
 *
 * <p>A step that reads the entries must not write them either. The engine serializes an object it
 * read again when the command ends, and writes it back if the bytes differ; a hash map can come back
 * with a different table size, on Java 17 at twelve entries and every doubling of that. So every map
 * in an entry is a {@link TreeMap}, whose bytes depend only on what it holds, and an entry is built
 * that way when it is written.
 */
public final class AdHocResults {

    private static final Logger LOG = LoggerFactory.getLogger(AdHocResults.class);

    /**
     * The list of entries an earlier version wrote as one variable, rewritten on every child's end;
     * only read now. Also the start of the entries' names (see {@link #ENTRY_PREFIX}).
     */
    private static final String RESULTS = "adHocAgentResults";

    /**
     * Every entry the scope has gathered is a variable named this plus its position in the list,
     * padded with zeros to ten digits, so the names sort as text in their order; written once, as
     * its child ends (CIB7-2156).
     */
    static final String ENTRY_PREFIX = RESULTS + "~";

    /** How far into the list the agent has been shown, as a count of entries; in the state map. */
    private static final String READ_POSITION = "resultsRead";

    /**
     * Performances the agent was already shown in a tool result: a tool that finished during its
     * call. Skipped once when the read position passes them, so the next step does not report them
     * a second time (CIB7-2148: every step reads the list). In the state map.
     */
    private static final String REPORTED = "resultsReported";

    /**
     * The prefix of the variable that keeps the BPMN errors nothing caught recorded on one
     * performance, followed by its execution's id (CIB7-2438): when its removal is reported, its
     * own variables may be gone. On the state execution, a variable of its own for each
     * performance, as the entries are, so the child that writes it meets no row a step or another
     * child writes (T01). Dropped as the performance ends or is removed; one whose end is not
     * reported, as when the scope completes over it, goes with the agent's state.
     */
    static final String UNCAUGHT_KEPT_PREFIX = "adHocAgentUncaughtKept~";

    /** What the model is told to do with a tool whose work an uncaught error may have cut short. */
    private static final String CHECK_AFTER_CANCELLING =
            " Check whether any of its work took effect before repeating it.";
    private static final String CHECK_ITS_WORK = " Do not treat its work as done, and check whether"
            + " any of it took effect before repeating it.";

    /**
     * Declared results a tool held in an execution of its own, carried out of it as it ended
     * (CIB7-2215). A variable, as {@link #RESULTS} is, not a key of an entry: a local one of the
     * execution the activation created, which goes with the tool.
     */
    private static final String CARRIED = "adHocAgentCarriedResults";

    /**
     * The two parts of one carried result: what the tool held, and what a lookup from the
     * activation's execution showed for the name at that moment, outside the tool.
     */
    private static final String CARRIED_VALUE = "value";
    private static final String CARRIED_SEEN = "seen";

    /** Keys of one entry, so writer and reader cannot drift apart. */
    private static final String ACTIVITY_ID = "activityId";
    private static final String ACTIVATION_ID = "activationId";
    private static final String VALUES = "values";
    private static final String MULTI_INSTANCE = "multiInstance";
    private static final String ENDED_AT = "endedAt";
    private static final String INTERRUPTED_BY = "interruptedBy";
    private static final String CANCELLED = "cancelled";

    /**
     * Whether a cancelled performance was known to be at the tool itself, so the tool did not
     * complete. Without it, where the flow was is unknown or further along the chain.
     */
    private static final String CANCELLED_AT_TOOL = "cancelledAtTool";

    /**
     * Whether a cancelled performance was known to be at an activity further along the chain of a
     * tool without boundary events, so the tool completed and ran.
     */
    private static final String CANCELLED_AFTER_TOOL = "cancelledAfterTool";

    /**
     * The interruptions of a performance's flow nothing has repaired yet (CIB7-2166): a list, at
     * most one per interrupted activity, oldest first. A local variable of the execution the
     * activation created, as {@link #CARRIED} is, written as an event interrupts and read as the
     * performance ends. It goes with the performance, and, at history level full, is in the
     * history as that execution's variable.
     *
     * <p>A list, not the last interruption alone: a tool's error whose path is interrupted again,
     * by a timeout on a task of that path, would otherwise be reported as the path's timeout only,
     * the tool as having run, and the error's code lost.
     */
    private static final String INTERRUPTED = "adHocAgentInterruptedBy";

    /** Keys of what {@link #INTERRUPTED} holds, as the agent is shown them under interruptedBy. */
    private static final String BOUNDARY_EVENT = "boundaryEvent";
    private static final String EVENT_TYPE = "eventType";
    private static final String ATTACHED_TO = "attachedTo";
    private static final String ERROR_CODE = "errorCode";
    private static final String EXCEPTION_CLASS = "exceptionClass";

    /**
     * Keys of a BPMN error nothing caught, kept in {@link #INTERRUPTED} but shown under
     * {@code uncaughtErrors} (CIB7-2438). {@code within} is the activity of the scope's own flow,
     * kept only to tell the tool from the rest of its chain.
     */
    private static final String UNCAUGHT_ERRORS = "uncaughtErrors";
    private static final String THROWN_AT = "thrownAt";
    private static final String WITHIN = "within";
    /**
     * Marks an error thrown on a sequence flow leaving the activity of the chain that threw, kept
     * only where it may tell the tool's own end from what came after it: at the tool, or with the
     * tool not known. Its absence does not mean the error was not thrown on a flow.
     */
    private static final String ON_FLOW = "onFlow";

    /** How often the same error of the same activity was thrown, when more than once. */
    private static final String TIMES = "times";

    /** Marks an error thrown in a called process; {@link #THROWN_AT} names the call activity. */
    private static final String FROM_CALLED_PROCESS = "fromCalledProcess";

    /**
     * How many distinct uncaught BPMN errors one performance lists; the rest are only counted
     * under {@link #NOT_LISTED}. Past it, the first error within each other activity of the tool's
     * chain is listed, up to {@link #MAX_UNCAUGHT_ERRORS_EXEMPT} of them (entries within the tool
     * use none; one on the flow after the tool is further along, and uses one). The tool's own
     * first error is always listed, and so is the first it ended in itself, which for a call
     * activity tool never applies: its errors come from the called process. So the agent learns
     * the tool's code however many came first. When the tool is not known (not started by the
     * agent, or its state unreadable), the first error within every activity, and the first on
     * the flows leaving one of the chain, is listed, up to
     * {@link #MAX_UNCAUGHT_ERRORS_TOOL_NOT_KNOWN} in all.
     */
    static final int MAX_UNCAUGHT_ERRORS = 10;

    /** How many errors beyond {@link #MAX_UNCAUGHT_ERRORS} may be listed as a chain's first. */
    static final int MAX_UNCAUGHT_ERRORS_EXEMPT = 5;

    /** How many errors one performance lists at most while its tool is not known. */
    static final int MAX_UNCAUGHT_ERRORS_TOOL_NOT_KNOWN = 30;

    /** Key of the entry that counts the throws not listed. */
    private static final String NOT_LISTED = "uncaughtErrorsNotListed";

    /** Marks the counter while every throw it counts is known to be further along the chain. */
    private static final String NOT_LISTED_FURTHER_ALONG = "furtherAlong";

    /** Marks a performance given to {@link #describeEnd} that still runs. Never stored. */
    private static final String STILL_RUNNING = "stillRunning";

    /** The status of a tool that ended in a BPMN error nothing caught (CIB7-2438). */
    static final String STATUS_UNCAUGHT_ERROR = "uncaughtError";

    /**
     * The value types whose value {@link #safe} shows: those whose value is a string, a number or a
     * boolean, or null.
     */
    private static final Set<String> SHOWN_TYPES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    ValueType.STRING.getName(), ValueType.BOOLEAN.getName(),
                    ValueType.SHORT.getName(), ValueType.INTEGER.getName(),
                    ValueType.LONG.getName(), ValueType.DOUBLE.getName(),
                    ValueType.NUMBER.getName(), ValueType.NULL.getName())));

    private AdHocResults() {
        // utility class
    }

    /**
     * Records what the child {@code ended} of the agentic scope {@code scope} produced: the values
     * of the variables its tool declares, made safe for a prompt now, while they still hold this
     * performance's values. A child that is not one of the scope's tools records nothing.
     *
     * <p>The tool is the one the agent called for this performance, looked up by the child's
     * execution (CIB7-2147), so a chain along inner flows is reported under its first activity,
     * with where it ended. A child someone else started is looked up by its activity. A
     * multi-instance tool ends once, as its multi-instance body, after its last instance
     * (CIB7-2153): it is reported under the activity the agent called, with the values its
     * declared variables hold then.
     */
    public static void gather(ExecutionEntity scope, ExecutionEntity ended) {
        // Ended: its own record is read below; the copy kept for a removal goes.
        keepUncaught(scope, ended.getId(), null);
        PvmActivity endedIn = ended.getActivity();
        boolean multiInstance = endedIn != null
                && endedIn.getActivityBehavior() instanceof MultiInstanceActivityBehavior
                && !endedIn.getActivities().isEmpty();
        PvmActivity activity = multiInstance ? endedIn.getActivities().get(0) : endedIn;
        String called = calledTool(scope, ended);
        String toolId = (called != null) ? called : (activity == null ? null : activity.getId());
        AdHocToolDescriptor descriptor = (toolId == null) ? null : descriptorOf(scope, toolId);
        if (descriptor == null) {
            return;
        }
        Map<String, Object> values = new TreeMap<String, Object>();
        Map<?, ?> carried = carried(ended);
        for (String name : descriptor.getResultVariables()) {
            // From the child that ended, so a value its own output mapping just wrote above it is
            // found by walking up, and a local one is found before it. Typed and not deserialized:
            // this is someone's completion, and an object that cannot be read here must not fail it.
            // A value the tool held in a scope of its own is gone by now; carry() kept it, unless
            // an activity later in the chain wrote the name after that.
            values.put(name,
                    carriedUnlessChanged(carried.get(name), safe(ended.getVariableTyped(name, false))));
        }
        Map<String, Object> entry = new TreeMap<String, Object>();
        entry.put(ACTIVITY_ID, toolId);
        if (activity != null && !activity.getId().equals(toolId)) {
            // The flow the tool started moved on, along an inner flow or a boundary event, and
            // ended elsewhere: where is part of how it ended.
            entry.put(ENDED_AT, activity.getId());
        }
        // Which performance: the ending child's execution. Not its activity instance id -- by the
        // time the scope is told, that instance is resolved and the id read back is the scope's
        // own, the same for every entry. Measured: two performances of one child both reported
        // 'adHoc:8'. The execution is one performance's own.
        entry.put(ACTIVATION_ID, ended.getId());
        entry.put(VALUES, values);
        if (multiInstance) {
            entry.put(MULTI_INSTANCE, Boolean.TRUE);
        }
        List<Map<String, Object>> interrupted = interruptions(ended);
        if (!interrupted.isEmpty()) {
            entry.put(INTERRUPTED_BY, interrupted);
        }
        append(scope, entry);
    }

    /**
     * Records that the child {@code removed} of the agentic scope {@code scope} was removed without
     * ending: cancelled from outside, by a process instance modification (CIB7-2166). Its variables
     * are gone; only which tool it was, and the activity its execution was at, are read.
     * The agent is told, so it does not go on waiting for it. A child that is not one of the
     * scope's tools records nothing.
     *
     * <p>That activity says little for sure. At the tool itself, the tool did not complete, unless
     * it had and only waited for its {@code asyncAfter} job, which is where an incident leaves it
     * and an operator cancels it. At an activity further along the chain, inside the scope itself,
     * the tool ran when it has no boundary events: only its completion leads there. With one, an
     * error path may have led there, so it may not have done its work. An activity inside the
     * tool, a sub process, is no sign it ran. And an execution at a scope, which every activity
     * with a boundary event is, carries no activity at all. So the tool itself without
     * {@code asyncAfter} is taken as "did not complete", an activity further along the chain of a
     * tool without boundary events as "ran"; everywhere else the model is told the activity, if
     * known, and that whether the work took effect is open (see {@link #describeEnd}). Nor is it
     * taken as "ran" after a BPMN error nothing caught inside the tool (CIB7-2438): the rest of
     * the tool may have led on all the same.
     */
    public static void removed(ExecutionEntity scope, ExecutionEntity removed) {
        // What was recorded on it, from the copy kept: its own variables are gone by now. A copy
        // that cannot be read must not cost the agent the news of the cancellation itself, nor
        // may the tool then be said to have run: an error may have cut its work short.
        List<Map<String, Object>> uncaught;
        boolean unread = false;
        try {
            uncaught = uncaughtOf(keptUncaughtOf(scope, removed.getId()));
        } catch (RuntimeException e) {
            LOG.warn("Could not read the BPMN errors nothing caught kept for performance '{}'; its"
                    + " cancellation is told without them.", removed.getId(), e);
            uncaught = new ArrayList<Map<String, Object>>();
            unread = true;
        }
        // Apart from the read: errors read are told even if the copy cannot be dropped.
        try {
            keepUncaught(scope, removed.getId(), null);
        } catch (RuntimeException e) {
            LOG.warn("Could not drop the BPMN errors nothing caught kept for performance '{}'; the"
                    + " copy goes with the agent's state.", removed.getId(), e);
        }
        PvmActivity removedIn = removed.getActivity();
        boolean multiInstance = removedIn != null
                && removedIn.getActivityBehavior() instanceof MultiInstanceActivityBehavior
                && !removedIn.getActivities().isEmpty();
        PvmActivity activity = multiInstance ? removedIn.getActivities().get(0) : removedIn;
        String called = calledTool(scope, removed);
        String toolId = (called != null) ? called : (activity == null ? null : activity.getId());
        if (toolId == null || descriptorOf(scope, toolId) == null) {
            return;
        }
        Map<String, Object> entry = new TreeMap<String, Object>();
        entry.put(ACTIVITY_ID, toolId);
        if (activity != null && !activity.getId().equals(toolId)) {
            entry.put(ENDED_AT, activity.getId());
        }
        entry.put(ACTIVATION_ID, removed.getId());
        entry.put(VALUES, new TreeMap<String, Object>());
        entry.put(CANCELLED, Boolean.TRUE);
        // A tool with asyncAfter may have run and only wait for its job: at it says nothing then.
        if (activity != null && activity.getId().equals(toolId)
                && !isAsyncAfter(removedIn) && !isAsyncAfter(activity)) {
            entry.put(CANCELLED_AT_TOOL, Boolean.TRUE);
        }
        // A BPMN error nothing caught on a branch before the cancellation (CIB7-2438) is still
        // told: the agent may not have heard of it yet. What a boundary event interrupted says
        // nothing about a cancelled flow and stays out, as before.
        if (!uncaught.isEmpty()) {
            entry.put(INTERRUPTED_BY, uncaught);
        }
        // Further along the chain the tool ran, unless an error inside it ended a branch of it
        // and the rest of it led there: then its work may not be done.
        ActivityImpl adHoc = scope.getActivity();
        if (activity != null && !activity.getId().equals(toolId) && adHoc != null
                && activity.getFlowScope() == adHoc && !hasBoundaryEvents(adHoc, toolId)
                && !unread && !hasUncaughtInTheTool(uncaught, toolId)) {
            entry.put(CANCELLED_AFTER_TOOL, Boolean.TRUE);
        }
        append(scope, entry);
    }

    /** The BPMN errors nothing caught among {@code interrupted}, with the count not listed. */
    static List<Map<String, Object>> uncaughtOf(List<Map<String, Object>> interrupted) {
        List<Map<String, Object>> uncaught = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> one : interrupted) {
            if (isUncaught(one)) {
                uncaught.add(one);
            }
        }
        return uncaught;
    }

    /**
     * Whether one of {@code uncaught} was, or may have been, thrown by the tool {@code toolId} or
     * inside it, not on the flow after it: errors only counted are, unless all of them are known
     * to be further along.
     */
    static boolean hasUncaughtInTheTool(List<Map<String, Object>> uncaught, String toolId) {
        for (Map<String, Object> one : uncaught) {
            if (one.get(NOT_LISTED) != null) {
                if (!Boolean.TRUE.equals(one.get(NOT_LISTED_FURTHER_ALONG))) {
                    return true;
                }
            } else if (one.get(THROWN_AT) != null && toolId.equals(one.get(WITHIN))
                    && !isOnTheFlowAfter(one)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Keeps {@code uncaught} for the performance {@code activationId} of {@code scope}; null or
     * empty drops what was kept, writing nothing when nothing was.
     */
    private static void keepUncaught(ExecutionEntity scope, String activationId,
            List<Map<String, Object>> uncaught) {
        String name = UNCAUGHT_KEPT_PREFIX + activationId;
        if (uncaught == null || uncaught.isEmpty()) {
            PvmExecutionImpl state = AdHocAgentState.find(scope);
            if (state != null && state.hasVariableLocal(name)) {
                state.removeVariableLocal(name);
            }
            return;
        }
        // Kept only where the agent's state is there already: created from here, while a step
        // may create it too, the scope could end up with two.
        PvmExecutionImpl state = AdHocAgentState.find(scope);
        if (state == null) {
            return;
        }
        List<Map<String, Object>> kept = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> one : uncaught) {
            kept.add(stored(one));
        }
        state.setVariableLocal(name, AdHocAgentState.javaSerialized(kept));
    }

    /** What {@link #keepUncaught} kept for the performance {@code activationId}, or nothing. */
    private static List<Map<String, Object>> keptUncaughtOf(ExecutionEntity scope,
            String activationId) {
        PvmExecutionImpl state = AdHocAgentState.find(scope);
        Object raw = (state == null) ? null
                : state.getVariableLocal(UNCAUGHT_KEPT_PREFIX + activationId);
        List<Map<String, Object>> uncaught = new ArrayList<Map<String, Object>>();
        if (raw instanceof Collection) {
            for (Object one : (Collection<?>) raw) {
                if (one instanceof Map) {
                    Map<String, Object> copy = new TreeMap<String, Object>();
                    for (Map.Entry<?, ?> field : ((Map<?, ?>) one).entrySet()) {
                        copy.put(String.valueOf(field.getKey()), field.getValue());
                    }
                    uncaught.add(copy);
                }
            }
        }
        return uncaught;
    }

    /**
     * Whether the tool {@code toolId} of the scope {@code adHoc}, or its multi-instance body, has
     * boundary events; true when the tool is not found, so nothing is claimed for it.
     */
    private static boolean hasBoundaryEvents(ActivityImpl adHoc, String toolId) {
        ActivityImpl tool = adHoc.findActivity(toolId);
        if (tool == null) {
            return true;
        }
        if (hasBoundaryEvents(tool)) {
            return true;
        }
        ScopeImpl body = tool.getFlowScope();
        return body != adHoc && body instanceof ActivityImpl
                && body.getActivityBehavior() instanceof MultiInstanceActivityBehavior
                && hasBoundaryEvents((ActivityImpl) body);
    }

    private static boolean hasBoundaryEvents(ActivityImpl activity) {
        for (ActivityImpl event : activity.getEventActivities()) {
            String type = event.getProperties().get(BpmnProperties.TYPE);
            if (type != null && type.startsWith("boundary")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code activity}, a tool or its multi-instance body, continues asynchronously after
     * it ends.
     */
    private static boolean isAsyncAfter(PvmActivity activity) {
        return activity instanceof ActivityImpl && ((ActivityImpl) activity).isAsyncAfter();
    }

    private static void append(ExecutionEntity scope, Map<String, Object> entry) {
        PvmExecutionImpl state = AdHocAgentState.findOrCreate(scope);
        // A variable of its own, written once: the entries before it are neither read nor written.
        state.setVariableLocal(entryName(nextPosition(state)),
                AdHocAgentState.javaSerialized(stored(entry)));
    }

    /** The variable name of the entry at {@code position} in the list. */
    static String entryName(int position) {
        // Locale.ROOT: one name per position, in ASCII, whatever a node's default locale.
        return ENTRY_PREFIX + String.format(java.util.Locale.ROOT, "%010d", position);
    }

    /**
     * The position of the next entry: after the newest one, or after the list an earlier version
     * wrote while there is none yet.
     */
    private static int nextPosition(PvmExecutionImpl state) {
        int next = -1;
        for (String name : state.getVariableNamesLocal()) {
            Integer position = positionOf(name);
            if (position != null) {
                next = Math.max(next, position.intValue() + 1);
            }
        }
        return (next >= 0) ? next : legacyEntries(state).size();
    }

    /** The position an entry's variable name carries, or null for any other name. */
    private static Integer positionOf(String name) {
        if (!name.startsWith(ENTRY_PREFIX)
                || !AgentChatListener.isAsciiNumber(name.substring(ENTRY_PREFIX.length()))) {
            return null;
        }
        try {
            return Integer.valueOf(name.substring(ENTRY_PREFIX.length()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Records on the performance {@code execution} belongs to that the interrupting boundary event
     * {@code boundaryEventId}, attached to {@code attachedTo}, of kind {@code eventType},
     * interrupted its flow; for an error, with the code it caught, and for a Java exception
     * mapped to one, the class thrown (CIB7-2166). An execution outside every agentic scope, or
     * on the event scope of one that has left, records nothing.
     *
     * <p>The performance is the agentic scope's child the execution runs under, the one the
     * activation created and the scope's observer is told about. The interruption is added to
     * those recorded before; one of the same activity, which a retry did not repair, is replaced,
     * since the newer one is how that activity ended.
     */
    public static void recordInterruption(ExecutionEntity execution, String boundaryEventId,
            String attachedTo, String eventType, String errorCode, String exceptionClass) {
        ExecutionEntity handle = performanceOf(execution);
        if (handle == null) {
            return;
        }
        Map<String, Object> endedBy = new TreeMap<String, Object>();
        endedBy.put(BOUNDARY_EVENT, boundaryEventId);
        endedBy.put(EVENT_TYPE, eventType);
        if (attachedTo != null) {
            endedBy.put(ATTACHED_TO, attachedTo);
        }
        if (errorCode != null) {
            // A code is what a script or a delegate threw: process data, capped like a name.
            endedBy.put(ERROR_CODE,
                    AdHocSubProcessTool.truncate(errorCode, AdHocSubProcessTool.MAX_NAME_CHARS));
        }
        if (exceptionClass != null) {
            endedBy.put(EXCEPTION_CLASS, AdHocSubProcessTool.truncate(exceptionClass,
                    AdHocSubProcessTool.MAX_NAME_CHARS));
        }
        List<Map<String, Object>> interrupted = interruptions(handle);
        removeOf(interrupted, attachedTo);
        interrupted.add(endedBy);
        handle.setVariableLocal(INTERRUPTED, AdHocAgentState.javaSerialized(interrupted));
    }

    /**
     * Records on the performance of {@code execution} that {@code thrownAt} ended in a BPMN error
     * nothing caught (CIB7-2438). {@code within} is the activity of the scope's own flow it is or
     * is inside. Never forgotten; a repeat is counted on its entry; see
     * {@link #MAX_UNCAUGHT_ERRORS} for the cap.
     *
     * @param fromCalledProcess whether {@code thrownAt} is a call activity the error left the
     *     process it called through
     * @return whether it is recorded on a performance, now or before
     */
    public static boolean recordUncaughtError(ExecutionEntity execution, String thrownAt,
            String within, String errorCode, boolean fromCalledProcess) {
        return recordUncaughtError(execution, thrownAt, within, errorCode, fromCalledProcess,
                false);
    }

    /**
     * As {@link #recordUncaughtError(ExecutionEntity, String, String, String, boolean)}, for an
     * error thrown, when {@code onFlow}, on a sequence flow leaving {@code thrownAt}.
     */
    public static boolean recordUncaughtError(ExecutionEntity execution, String thrownAt,
            String within, String errorCode, boolean fromCalledProcess, boolean onFlow) {
        ExecutionEntity handle = performanceOf(execution);
        if (handle == null) {
            return false;
        }
        String toolId;
        try {
            toolId = calledTool(handle.getParent(), handle);
        } catch (RuntimeException e) {
            // The agent's state could not be read: record all the same, as for a tool not known.
            LOG.warn("Could not tell the tool of performance '{}'; its BPMN errors that nothing"
                    + " catches are listed as for a tool not known.", handle.getId(), e);
            toolId = null;
        }
        recordUncaughtErrorOn(handle, toolId, thrownAt, within, errorCode, fromCalledProcess,
                onFlow);
        try {
            // Not for a compensation handler's event scope: neither its end nor its removal is
            // reported, and the copy would outlive it. Nor where the performance itself threw,
            // outside a called process, at an activity without asyncAfter: it ends in this
            // command, its record is read as it does, and a copy written now would only leave a
            // row in the history. With asyncAfter it ends in a job, which may be cancelled first.
            boolean endsNow = execution == handle && !fromCalledProcess
                    && !(execution.getActivity() != null && execution.getActivity().isAsyncAfter());
            if (!handle.isEventScope() && !endsNow) {
                keepUncaught(handle.getParent(), handle.getId(), uncaughtOf(interruptions(handle)));
            }
        } catch (RuntimeException e) {
            LOG.warn("Could not keep the BPMN errors nothing caught of performance '{}' for its"
                    + " cancellation; should it be cancelled, the agent is not told them.",
                    handle.getId(), e);
        }
        return true;
    }

    /**
     * Records on the performance {@code handle} of the tool {@code toolId}, null when not known.
     */
    static void recordUncaughtErrorOn(ExecutionEntity handle, String toolId, String thrownAt,
            String within, String errorCode, boolean fromCalledProcess) {
        recordUncaughtErrorOn(handle, toolId, thrownAt, within, errorCode, fromCalledProcess,
                false);
    }

    /**
     * As above, for an error thrown, when {@code onFlow}, on a sequence flow leaving
     * {@code thrownAt}. On a flow leaving the tool itself, the tool ran: the error is further
     * along, not the tool's own (see {@link #isOnTheFlowAfter}).
     */
    static void recordUncaughtErrorOn(ExecutionEntity handle, String toolId, String thrownAt,
            String within, String errorCode, boolean fromCalledProcess, boolean onFlow) {
        Map<String, Object> uncaught = new TreeMap<String, Object>();
        uncaught.put(THROWN_AT, thrownAt);
        uncaught.put(WITHIN, within);
        if (onFlow && thrownAt.equals(within)
                && (toolId == null || toolId.equals(thrownAt))) {
            // Only where it may tell the tool's own end from what came after it (see
            // isOnTheFlowAfter): elsewhere the same error at an activity and on its flows is one.
            // Not which flow, for the same reason.
            uncaught.put(ON_FLOW, Boolean.TRUE);
        }
        if (fromCalledProcess) {
            uncaught.put(FROM_CALLED_PROCESS, Boolean.TRUE);
        }
        // A code is what a script, a delegate or a worker threw: process data, capped like a name.
        // An error declared without a code has none.
        if (errorCode != null) {
            uncaught.put(ERROR_CODE,
                    AdHocSubProcessTool.truncate(errorCode, AdHocSubProcessTool.MAX_NAME_CHARS));
        }
        List<Map<String, Object>> interrupted = interruptions(handle);
        int listed = 0;
        int exemptions = 0;
        Map<String, Object> notListed = null;
        Map<String, Object> same = null;
        boolean withinListed = false;
        boolean toolEndListed = false;
        for (Map<String, Object> one : interrupted) {
            if (one.get(NOT_LISTED) != null) {
                notListed = one;
            } else if (isUncaught(one)) {
                boolean oneInTheTool = toolId != null && toolId.equals(one.get(WITHIN))
                        && !isOnTheFlowAfter(one);
                if (listed >= MAX_UNCAUGHT_ERRORS && !oneInTheTool) {
                    exemptions++;
                }
                listed++;
                withinListed |= Objects.equals(within, one.get(WITHIN))
                        && isOnTheFlowAfter(one) == isOnTheFlowAfter(uncaught);
                toolEndListed |= oneInTheTool && isToolEnd(one, toolId);
                Map<String, Object> key = new TreeMap<String, Object>(one);
                key.remove(TIMES);
                if (key.equals(uncaught)) {
                    same = one;
                }
            }
        }
        boolean inTheTool = toolId != null && toolId.equals(within)
                && !isOnTheFlowAfter(uncaught);
        // The tool's first error, and the first it ended in itself: at most two beyond any cap.
        boolean toolsOwn = inTheTool
                && (!withinListed || (isToolEnd(uncaught, toolId) && !toolEndListed));
        // The first of another activity of the chain; all of them while the tool is not known.
        boolean chainsFirst = !withinListed && (toolId == null
                ? listed < MAX_UNCAUGHT_ERRORS_TOOL_NOT_KNOWN
                : exemptions < MAX_UNCAUGHT_ERRORS_EXEMPT);
        if (same != null) {
            same.put(TIMES, Integer.valueOf(timesOf(same, TIMES) + 1));
        } else if (listed < MAX_UNCAUGHT_ERRORS || toolsOwn || chainsFirst) {
            interrupted.add(uncaught);
        } else {
            boolean furtherAlong = toolId != null && !inTheTool;
            if (notListed == null) {
                notListed = new TreeMap<String, Object>();
                notListed.put(NOT_LISTED, Integer.valueOf(1));
                if (furtherAlong) {
                    notListed.put(NOT_LISTED_FURTHER_ALONG, Boolean.TRUE);
                }
                interrupted.add(notListed);
            } else {
                notListed.put(NOT_LISTED, Integer.valueOf(timesOf(notListed, NOT_LISTED) + 1));
                if (!furtherAlong) {
                    notListed.remove(NOT_LISTED_FURTHER_ALONG);
                }
            }
        }
        handle.setVariableLocal(INTERRUPTED, AdHocAgentState.javaSerialized(interrupted));
    }

    /** Whether {@code one} is an error the tool {@code toolId} ended in itself. */
    private static boolean isToolEnd(Map<String, Object> one, String toolId) {
        return toolId.equals(one.get(THROWN_AT)) && one.get(FROM_CALLED_PROCESS) == null;
    }

    /**
     * Whether {@code one} was thrown on a sequence flow leaving the activity of the chain it is
     * within: after that activity ran. For the tool itself, further along than the tool.
     */
    private static boolean isOnTheFlowAfter(Map<?, ?> one) {
        return one.get(ON_FLOW) != null && one.get(THROWN_AT) != null
                && one.get(THROWN_AT).equals(one.get(WITHIN));
    }

    /** The count under {@code key} in {@code one}: 1 when there is none. */
    private static int timesOf(Map<?, ?> one, String key) {
        Object times = one.get(key);
        return (times instanceof Number) ? Math.max(1, ((Number) times).intValue()) : 1;
    }

    /** Whether {@code one} is an uncaught BPMN error or the count of those not listed. */
    private static boolean isUncaught(Map<?, ?> one) {
        return one.get(THROWN_AT) != null || one.get(NOT_LISTED) != null;
    }

    /**
     * Forgets an interruption of the activity {@code attachedTo} recorded on the performance
     * {@code execution} belongs to, as that activity completes in it (CIB7-2166): an event's path
     * led back to it, and this time it did its work. Only that repairs the interruption. A flow
     * that goes back to before it and ends without completing it again still reports it, and so
     * does a retry that is still running. An interruption of another activity stays, also when
     * this one was on that activity's own path.
     */
    public static void forgetInterruption(ExecutionEntity execution, String attachedTo) {
        ExecutionEntity handle = performanceOf(execution);
        if (handle == null) {
            return;
        }
        List<Map<String, Object>> interrupted = interruptions(handle);
        if (!removeOf(interrupted, attachedTo)) {
            return;
        }
        if (interrupted.isEmpty()) {
            handle.removeVariableLocal(INTERRUPTED);
        } else {
            handle.setVariableLocal(INTERRUPTED, AdHocAgentState.javaSerialized(interrupted));
        }
    }

    /**
     * Whether {@code interrupted} holds {@code event}: the same boundary event on the same
     * activity.
     */
    private static boolean recordedAlready(List<Map<String, Object>> interrupted,
            Map<String, Object> event) {
        for (Map<String, Object> one : interrupted) {
            if (String.valueOf(one.get(ATTACHED_TO)).equals(String.valueOf(event.get(ATTACHED_TO)))
                    && String.valueOf(one.get(BOUNDARY_EVENT))
                            .equals(String.valueOf(event.get(BOUNDARY_EVENT)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Removes the interruptions of {@code attachedTo} from {@code interrupted}; whether there was
     * one. A BPMN error nothing caught stays: it interrupted nothing a boundary event is on.
     */
    private static boolean removeOf(List<Map<String, Object>> interrupted, String attachedTo) {
        boolean removed = false;
        for (Iterator<Map<String, Object>> it = interrupted.iterator(); it.hasNext();) {
            Map<String, Object> one = it.next();
            if (isUncaught(one)) {
                continue;
            }
            Object at = one.get(ATTACHED_TO);
            if (at == null ? attachedTo == null : at.equals(attachedTo)) {
                it.remove();
                removed = true;
            }
        }
        return removed;
    }

    /**
     * The agentic scope's child {@code execution} runs under, or null outside every agentic scope
     * and on the event scope of one that has left.
     */
    private static ExecutionEntity performanceOf(ExecutionEntity execution) {
        ExecutionEntity handle = execution;
        while (handle.getParent() != null && !isAgentic(handle.getParent())) {
            handle = handle.getParent();
        }
        ExecutionEntity scope = handle.getParent();
        return (scope == null || scope.isEventScope()) ? null : handle;
    }

    /** Whether {@code execution} is the execution of an agentic scope: one with a catalogue. */
    private static boolean isAgentic(ExecutionEntity execution) {
        PvmActivity activity = execution.getActivity();
        return activity instanceof ScopeImpl
                && ((ScopeImpl) activity).getProperties().get(AdHocToolDescriptor.CATALOG) != null;
    }

    /**
     * The interruption of a performance whose interrupting boundary event, no error event, has
     * cancelled the activity it is attached to and waits for its own job, {@code asyncBefore}: it
     * records itself only as it starts, in that job. Read off the execution, which is at the
     * event by then. An error event recorded itself already, where it cancelled.
     */
    private static Map<String, Object> waitingToContinue(ExecutionEntity handle) {
        ActivityImpl at = handle.getActivity();
        String kind = (at == null) ? null : AgenticToolEndRecorder.kindOf(at);
        if (kind == null
                || at.getActivityStartBehavior() != ActivityStartBehavior.CANCEL_EVENT_SCOPE
                || !(at.getEventScope() instanceof ActivityImpl)) {
            return null;
        }
        Map<String, Object> interrupted = new TreeMap<String, Object>();
        interrupted.put(BOUNDARY_EVENT, at.getId());
        interrupted.put(EVENT_TYPE, kind);
        interrupted.put(ATTACHED_TO,
                AgenticToolEndRecorder.attachedTo((ActivityImpl) at.getEventScope()));
        return interrupted;
    }

    /**
     * What {@link #recordInterruption} recorded on the performance {@code handle} and nothing has
     * repaired, oldest first; a copy, each entry a {@link TreeMap}, so the bytes written back
     * depend only on what it holds.
     */
    private static List<Map<String, Object>> interruptions(ExecutionEntity handle) {
        Object raw = (handle == null) ? null : handle.getVariableLocal(INTERRUPTED);
        List<Map<String, Object>> interrupted = new ArrayList<Map<String, Object>>();
        if (!(raw instanceof Collection)) {
            return interrupted;
        }
        for (Object one : (Collection<?>) raw) {
            if (one instanceof Map) {
                Map<String, Object> copy = new TreeMap<String, Object>();
                for (Map.Entry<?, ?> field : ((Map<?, ?>) one).entrySet()) {
                    copy.put(String.valueOf(field.getKey()), field.getValue());
                }
                interrupted.add(copy);
            }
        }
        return interrupted;
    }

    /**
     * For the performance {@code handle} of {@code toolId}, still running: if a boundary event has
     * interrupted its flow, puts {@code interruptedBy} into {@code into}, under the same key as for
     * a performance that ended, and returns what to tell the model, else null (CIB7-2166). The
     * status is left as it is: the event's path still runs.
     */
    static String describeInterruption(ExecutionEntity handle, String toolId,
            Map<String, Object> into) {
        List<Map<String, Object>> interrupted = interruptions(handle);
        // The event waiting for its job is the newest interruption of its activity, and replaces
        // an older one of that activity -- unless it is that one: an error event recorded itself,
        // with its code, where it cancelled, and a reading off the execution would lose the code.
        Map<String, Object> waiting = waitingToContinue(handle);
        if (waiting != null && !recordedAlready(interrupted, waiting)) {
            removeOf(interrupted, (String) waiting.get(ATTACHED_TO));
            interrupted.add(waiting);
        }
        if (interrupted.isEmpty()) {
            return null;
        }
        Map<String, Object> gathered = new TreeMap<String, Object>();
        gathered.put(ACTIVITY_ID, toolId);
        gathered.put(INTERRUPTED_BY, interrupted);
        gathered.put(STILL_RUNNING, Boolean.TRUE);
        Map<String, Object> described = new LinkedHashMap<String, Object>();
        String note = describeEnd(gathered, described);
        for (String key : Arrays.asList(INTERRUPTED_BY, UNCAUGHT_ERRORS, NOT_LISTED)) {
            if (described.get(key) != null) {
                into.put(key, described.get(key));
            }
        }
        return note;
    }

    /**
     * An entry as it is written: the entry, and the values in it, as a {@link TreeMap}.
     */
    private static Map<String, Object> stored(Map<String, Object> entry) {
        Map<String, Object> copy = new TreeMap<String, Object>();
        for (Map.Entry<String, Object> field : entry.entrySet()) {
            Object value = field.getValue();
            if (value instanceof Map) {
                Map<String, Object> values = new TreeMap<String, Object>();
                for (Map.Entry<?, ?> declared : ((Map<?, ?>) value).entrySet()) {
                    values.put(String.valueOf(declared.getKey()), declared.getValue());
                }
                value = values;
            }
            copy.put(field.getKey(), value);
        }
        return copy;
    }

    /**
     * The entries added since the agent last looked, in the shape the model is shown, and moves
     * the read position past them.
     *
     * <p>Capped like every other model-facing block: a scope that ran many tools while the agent
     * waited must not hand the whole history to the model at once. What was cut is said, and stays
     * unread, so the next state block continues where this one stopped rather than skipping it.
     */
    static List<Map<String, Object>> since(ExecutionEntity scope) {
        int from = readPosition(scope);
        List<Map<String, Object>> entries = entries(scope, from);
        if (from >= entries.size()) {
            return Collections.emptyList();
        }

        List<Map<String, Object>> described = new ArrayList<Map<String, Object>>();
        Set<String> reported = reported(scope);
        int budget = AdHocSubProcessTool.MAX_RESULT_BLOCK_CHARS;
        int index = from;
        String note = null;
        for (; index < entries.size(); index++) {
            if (budget <= 0) {
                note = "Further results are waiting: the size limit of "
                        + AdHocSubProcessTool.MAX_RESULT_BLOCK_CHARS + " characters for one turn"
                        + " was reached. You will be shown them in your next turn.";
                break;
            }
            if (entries.get(index) == null || reported.remove(activationIdOf(entries.get(index)))) {
                continue;
            }
            Map<String, Object> entry = describe(entries.get(index));
            // What the values take in the prompt as written, not their toString (CIB7-2233).
            budget -= writtenCost(entry);
            described.add(entry);
        }
        if (note != null) {
            Map<String, Object> marker = new LinkedHashMap<String, Object>();
            marker.put("note", note);
            described.add(marker);
        }
        Map<String, Object> changes = new LinkedHashMap<String, Object>();
        changes.put(READ_POSITION, Integer.valueOf(index));
        changes.put(REPORTED, reported.isEmpty() ? null : new ArrayList<String>(reported));
        AdHocAgentState.updateState(scope, changes);
        return described;
    }

    /**
     * What an entry takes in the prompt as written (CIB7-2233): its values, its interruptions and
     * uncaught errors, and, with uncaught errors, its note, which grows with them (CIB7-2438).
     */
    static int writtenCost(Map<String, Object> entry) {
        int cost = AdHocToolProvider.writtenLength(entry.get("results"));
        List<String> charged = new ArrayList<String>(
                Arrays.asList(INTERRUPTED_BY, UNCAUGHT_ERRORS, NOT_LISTED));
        if (entry.get(UNCAUGHT_ERRORS) != null) {
            charged.add("resultsNote");
        }
        for (String key : charged) {
            if (entry.get(key) != null) {
                cost += AdHocToolProvider.writtenLength(entry.get(key));
            }
        }
        return cost;
    }

    /** How many entries the scope has gathered so far; counted by name, none of them read. */
    static int gathered(ExecutionEntity scope) {
        PvmExecutionImpl state = AdHocAgentState.find(scope);
        return (state == null) ? 0 : legacyEntries(state).size() + positions(state).size();
    }

    /**
     * Records that the entries from {@code from} to the end were shown to the agent already: what
     * was gathered while a tool ran within its call, whose values the tool result carried.
     */
    static void markReported(ExecutionEntity scope, int from) {
        List<Map<String, Object>> entries = entries(scope, from);
        if (from >= entries.size()) {
            return;
        }
        Set<String> reported = reported(scope);
        for (Map<String, Object> entry : entries.subList(from, entries.size())) {
            String id = (entry == null) ? null : activationIdOf(entry);
            if (id != null) {
                reported.add(id);
            }
        }
        AdHocAgentState.updateState(scope, REPORTED,
                reported.isEmpty() ? null : new ArrayList<String>(reported));
    }

    /**
     * The entry gathered, from entry {@code from} on, for a performance of {@code activityId}
     * that ended within the call that started it, or null when none was gathered (CIB7-2215).
     *
     * <p>The observer took its values as the child ended, from where the tool held them: a sub
     * process tool's own scope included, which is gone by the time the call returns, so the
     * scope's variables would read null for it. It also says how the performance ended: where,
     * and which boundary event interrupted it (CIB7-2166). A performance the agent started earlier
     * is pending; its entry is not this call's.
     */
    static Map<String, Object> gatheredWithinTheCall(ExecutionEntity scope, int from,
            String activityId) {
        List<Map<String, Object>> entries = entries(scope, from);
        Map<String, String> pending = AdHocLoopState.pending(scope);
        for (int index = entries.size() - 1; index >= from; index--) {
            Map<String, Object> entry = entries.get(index);
            if (entry != null && activityId.equals(entry.get(ACTIVITY_ID))
                    && !pending.containsKey(activationIdOf(entry))) {
                return entry;
            }
        }
        return null;
    }

    /** The values of a gathered entry, by name, or null for no entry. */
    static Map<String, Object> valuesOf(Map<String, Object> gathered) {
        if (gathered == null) {
            return null;
        }
        Map<String, Object> values = new LinkedHashMap<String, Object>();
        Object declared = gathered.get(VALUES);
        if (declared instanceof Map) {
            for (Map.Entry<?, ?> value : ((Map<?, ?>) declared).entrySet()) {
                values.put(String.valueOf(value.getKey()), value.getValue());
            }
        }
        return values;
    }

    /**
     * Puts how the performance of a gathered entry ended into {@code into}, the shape the model is
     * shown, and returns what to tell the model about it, or null (CIB7-2166): where its flow
     * ended, when elsewhere; {@code interruptedBy}, when a boundary event interrupted its flow;
     * that it was removed from outside, when it was.
     *
     * <p>Cancelled at an activity further along the chain of a tool without boundary events, the
     * tool ran: the model is told so and where its flow was cancelled, with no {@code status}, as
     * for an interruption further along (review D1). Otherwise {@code status} {@code cancelled}.
     * Only when it was at the tool itself is the model told the tool did not complete. Anywhere
     * else, or where nothing says where, the model is told where its flow was cancelled, if known,
     * and that whether the work took effect is open: neither "ran", which an error path makes
     * untrue, nor "did not complete", which a tool that sent a request before makes untrue.
     *
     * <p>{@code interruptedBy} is a list, oldest first, of every interruption nothing repaired.
     * {@code status} {@code interrupted} when one of them sat on the tool itself, which then did
     * not complete. Otherwise the tool did, and its results are real: only its flow was interrupted
     * later, and the model is told so, not that the tool's work is undone, which could
     * make it call the tool again.
     *
     * <p>{@code uncaughtErrors} lists, oldest first, the BPMN errors nothing in the process caught,
     * with code, thrower, {@code times} and {@code fromCalledProcess} (CIB7-2438); throws not
     * listed are counted in {@code uncaughtErrorsNotListed}. {@code status} is
     * {@code uncaughtError} when one was thrown by the tool or inside it, ahead of
     * {@code interrupted}; thrown only further along its chain, the tool ran, unless a boundary
     * event on it interrupted it. The status follows the listed errors only, which always hold the
     * tool's first. The count is said to be further along only when that is known.
     *
     * <p>A performance that completed gets no status here: the state block shows it as it did
     * before, and a tool result says {@code finished} itself.
     *
     * <p>The error's code is shown only in {@code interruptedBy[i].errorCode} and
     * {@code uncaughtErrors[i].errorCode}, never in the note:
     * it is whatever a script, a delegate or an external task worker threw, and has no place in
     * text the model reads as an explanation.
     */
    static String describeEnd(Map<String, Object> gathered, Map<String, Object> into) {
        if (gathered.get(ENDED_AT) != null) {
            into.put("endedAt", gathered.get(ENDED_AT));
        }
        Object tool = gathered.get(ACTIVITY_ID);
        if (Boolean.TRUE.equals(gathered.get(CANCELLED))) {
            String before = uncaughtBeforeCancelling(gathered, into);
            if (Boolean.TRUE.equals(gathered.get(CANCELLED_AFTER_TOOL))) {
                return "'" + tool + "' ran; its flow was then cancelled at '"
                        + gathered.get(ENDED_AT) + "' from outside the agent, for example by a"
                        + " process instance modification, so its results could not be read. Do"
                        + " not wait for it." + before;
            }
            into.put("status", "cancelled");
            if (Boolean.TRUE.equals(gathered.get(CANCELLED_AT_TOOL))) {
                return "'" + tool + "' did not complete: it was cancelled from outside the agent,"
                        + " for example by a process instance modification, and produced no"
                        + " results. Do not treat its work as done and do not wait for it."
                        + before;
            }
            Object at = gathered.get(ENDED_AT);
            return "The flow of '" + tool + "' was cancelled from outside the agent"
                    + (at != null ? " at '" + at + "'" : "") + ", for example by a process"
                    + " instance modification, and its results could not be read. The process"
                    + " does not say whether its work took effect: check before repeating it. Do"
                    + " not wait for it." + before;
        }
        Object raw = gathered.get(INTERRUPTED_BY);
        List<Map<?, ?>> interrupted = new ArrayList<Map<?, ?>>();
        if (raw instanceof Collection) {
            for (Object one : (Collection<?>) raw) {
                if (one instanceof Map && !((Map<?, ?>) one).isEmpty()) {
                    interrupted.add((Map<?, ?>) one);
                }
            }
        } else if (raw instanceof Map && !((Map<?, ?>) raw).isEmpty()) {
            interrupted.add((Map<?, ?>) raw);
        }
        if (interrupted.isEmpty()) {
            return null;
        }

        List<Map<String, Object>> shown = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> uncaughtShown = new ArrayList<Map<String, Object>>();
        boolean onTheTool = false;
        boolean uncaughtInTheTool = false;
        List<String> what = new ArrayList<String>();
        List<String> uncaught = new ArrayList<String>();
        int notListed = 0;
        boolean notListedFurtherAlong = true;
        for (Map<?, ?> one : interrupted) {
            if (one.get(NOT_LISTED) != null) {
                notListed += timesOf(one, NOT_LISTED);
                notListedFurtherAlong &= Boolean.TRUE.equals(one.get(NOT_LISTED_FURTHER_ALONG));
                continue;
            }
            if (isUncaught(one)) {
                int j = uncaughtShown.size();
                Map<String, Object> fields = new LinkedHashMap<String, Object>();
                if (one.get(ERROR_CODE) != null) {
                    fields.put(ERROR_CODE, one.get(ERROR_CODE));
                }
                fields.put(THROWN_AT, one.get(THROWN_AT));
                boolean called = Boolean.TRUE.equals(one.get(FROM_CALLED_PROCESS));
                if (called) {
                    fields.put(FROM_CALLED_PROCESS, Boolean.TRUE);
                }
                if (timesOf(one, TIMES) > 1) {
                    fields.put(TIMES, Integer.valueOf(timesOf(one, TIMES)));
                }
                uncaughtShown.add(fields);

                Object thrownAt = one.get(THROWN_AT);
                // On the flow leaving the tool the tool ran.
                boolean inIt = tool != null && tool.equals(one.get(WITHIN))
                        && !isOnTheFlowAfter(one);
                uncaughtInTheTool |= inIt;
                String from = called
                        ? " from the process that '" + thrownAt + "' called" : "";
                String error = (one.get(ERROR_CODE) != null)
                        ? " in a BPMN error" + from + " that nothing in the process catches, whose"
                                + " code is in uncaughtErrors[" + j + "].errorCode"
                        : " in a BPMN error without a code" + from + " that nothing in the"
                                + " process catches";
                // "Ended" for the whole only at the tool or on the flow after it, where nothing
                // went on after the error: not in a called process, at an activity inside it, in
                // one of several instances, while the tool runs, or where the chain ended
                // elsewhere. Everywhere else the error ended one branch of the flow.
                Object endedAt = gathered.get(ENDED_AT);
                boolean running = Boolean.TRUE.equals(gathered.get(STILL_RUNNING))
                        || (endedAt != null && !endedAt.equals(thrownAt));
                boolean atTheTool = thrownAt.equals(tool);
                Object within = one.get(WITHIN);
                boolean atItsActivity = within == null || thrownAt.equals(within);
                String ended;
                if (inIt) {
                    ended = atTheTool && !called && !running
                            && !Boolean.TRUE.equals(gathered.get(MULTI_INSTANCE))
                            ? "it ended"
                            : "a branch of its flow ended"
                                    + (atTheTool ? "" : " at '" + thrownAt + "' inside it");
                } else if (atTheTool) {
                    // On a flow leaving it: the tool itself ran.
                    ended = (running ? "a branch of its flow" : "its flow")
                            + " ended on the sequence flow after it";
                } else {
                    // Further along: other branches or instances may have gone on, and the one
                    // that ended last decides where the chain ended, so only a branch is said.
                    ended = "a branch of its flow ended" + (called ? ""
                            : " at '" + thrownAt + "'"
                                    + (atItsActivity ? "" : " inside '" + within + "'"));
                }
                uncaught.add(ended + error);
                continue;
            }
            int i = shown.size();
            Map<String, Object> fields = new LinkedHashMap<String, Object>();
            for (String key : Arrays.asList(BOUNDARY_EVENT, EVENT_TYPE, ERROR_CODE, EXCEPTION_CLASS,
                    ATTACHED_TO)) {
                if (one.get(key) != null) {
                    fields.put(key, one.get(key));
                }
            }
            shown.add(fields);

            Object attachedTo = one.get(ATTACHED_TO);
            boolean onIt = attachedTo == null || attachedTo.equals(tool);
            onTheTool |= onIt;
            String event = "the " + one.get(EVENT_TYPE) + " boundary event '"
                    + one.get(BOUNDARY_EVENT) + "'";
            String error = (one.get(EXCEPTION_CLASS) != null)
                    ? " with a Java exception the process model maps to a BPMN error, whose class"
                            + " is in interruptedBy[" + i + "].exceptionClass"
                    : (one.get(ERROR_CODE) != null)
                            ? " with a BPMN error, whose code is in interruptedBy[" + i
                                    + "].errorCode"
                            : "";
            what.add(onIt ? event + " interrupted it" + error
                    : "its flow was " + (i == 0 ? "then " : "") + "interrupted at '" + attachedTo
                            + "' by " + event + error);
        }
        List<String> parts = new ArrayList<String>();
        if (!shown.isEmpty()) {
            into.put(INTERRUPTED_BY, shown);
            String path = (gathered.get(ENDED_AT) != null)
                    ? ", which ended at '" + gathered.get(ENDED_AT) + "'" : "";
            parts.add(String.join("; then ", what) + ", and the process took "
                    + (shown.size() == 1 ? "that event's" : "the last event's") + " path" + path);
        }
        if (!uncaughtShown.isEmpty()) {
            into.put(UNCAUGHT_ERRORS, uncaughtShown);
            if (notListed > 0) {
                into.put(NOT_LISTED, Integer.valueOf(notListed));
                uncaught.add("more BPMN errors that nothing in the process catches were thrown"
                        + (notListedFurtherAlong ? " further along its flow"
                                : " in the tool or along its flow")
                        + ", how many times in all is in uncaughtErrorsNotListed");
            }
            parts.addAll(uncaught);
        }
        String events = String.join("; ", parts);
        if (uncaughtShown.isEmpty()) {
            if (onTheTool) {
                into.put("status", "interrupted");
                return "'" + tool + "' did not complete: " + events
                        + ". Do not treat its work as done.";
            }
            return "'" + tool + "' ran; " + events + ".";
        }
        // Ended as if completed, without an error path: part of its work may have taken effect.
        String unhandled = " Nothing in the process handled " + (uncaughtShown.size() == 1
                ? "that error: the engine ended the activity that threw it"
                : "those errors: the engine ended the activity that threw each")
                + " without an error path.";
        String check = CHECK_ITS_WORK;
        if (Boolean.TRUE.equals(gathered.get(STILL_RUNNING))) {
            // The rest of the tool's flow still runs: the status stays.
            return "'" + tool + "' has not finished: " + events + "." + unhandled
                    + (uncaughtInTheTool || onTheTool ? check : "");
        }
        if (uncaughtInTheTool || onTheTool) {
            into.put("status", uncaughtInTheTool ? STATUS_UNCAUGHT_ERROR : "interrupted");
            return "'" + tool + "' did not complete: " + events + "." + unhandled + check;
        }
        return "'" + tool + "' ran; " + events + "." + unhandled;
    }

    /**
     * For a cancelled performance, the BPMN errors nothing caught on a branch of its flow before
     * the cancellation, as a sentence to add to the note, "" when there were none. They are told
     * as for a tool that still ran then, which it did, under {@code uncaughtErrors}; the
     * cancellation's own wording and status stay as they are.
     */
    private static String uncaughtBeforeCancelling(Map<String, Object> gathered,
            Map<String, Object> into) {
        if (gathered.get(INTERRUPTED_BY) == null) {
            return "";
        }
        Map<String, Object> running = new TreeMap<String, Object>(gathered);
        running.remove(CANCELLED);
        running.remove(CANCELLED_AT_TOOL);
        running.remove(CANCELLED_AFTER_TOOL);
        running.put(STILL_RUNNING, Boolean.TRUE);
        Map<String, Object> shown = new LinkedHashMap<String, Object>();
        String note = describeEnd(running, shown);
        String prefix = "'" + gathered.get(ACTIVITY_ID) + "' has not finished: ";
        if (note == null || shown.get(UNCAUGHT_ERRORS) == null || !note.startsWith(prefix)) {
            return "";
        }
        into.put(UNCAUGHT_ERRORS, shown.get(UNCAUGHT_ERRORS));
        if (shown.get(NOT_LISTED) != null) {
            into.put(NOT_LISTED, shown.get(NOT_LISTED));
        }
        // The cancellation's own words already say not to treat the work as done. Only the one at
        // the tool says nothing of checking it: work a branch did before the error may have
        // taken effect, so the check is kept there.
        String told = note.substring(prefix.length());
        if (told.endsWith(CHECK_ITS_WORK)) {
            told = told.substring(0, told.length() - CHECK_ITS_WORK.length());
            if (Boolean.TRUE.equals(gathered.get(CANCELLED_AT_TOOL))) {
                told += CHECK_AFTER_CANCELLING;
            }
        }
        return " Before that, " + told;
    }

    /**
     * Carries what a tool that holds variables of its own declares as its result and holds there
     * only, as its execution ends (CIB7-2215). An embedded sub process whose input parameter
     * creates its result variable, for one: by the time the agentic scope is told the tool ended,
     * the sub process's scope execution and its variables are gone, and {@link #gather} would
     * read null. Likewise each instance of a multi-instance task with an input parameter, or of a
     * multi-instance call activity with {@code camunda:out local}: the instance's execution is no
     * scope, but its variables go with it.
     *
     * <p>Called at the end of the tool's own execution, while its variables are still there. The
     * values, made safe for a prompt as gather makes them, are kept on the execution the
     * activation created, where gather reads them: in this transaction or, after an
     * {@code asyncAfter}, in the next. That execution goes with the tool, so nothing reaches the
     * process's variables. Only a value the tool's scope holds itself is carried; one found higher
     * up is still there for gather. Nor is a name the tool's own output parameter writes: that
     * mapping runs after this, as the scope is destroyed, and what it hands out of the scope is
     * what gather is to read. Of a multi-instance tool, the value of the last instance that held
     * the name locally is what is kept.
     *
     * <p>A tool that is cancelled carries nothing: one interrupted by a boundary event reports what
     * a lookup finds, as before the carrier.
     *
     * <p>Each value is kept with what a lookup from the activation's execution showed for its name
     * at that moment. A chain that goes on after the tool, along an inner flow, may write the name
     * again; the lookup then shows the newer value, and gather reports that one instead of the
     * carried one.
     */
    public static void carry(ExecutionEntity toolScope) {
        // A tool cancelled before it ends hands nothing out -- by a boundary event, a modification,
        // the end of its scope or of the instance -- and compensation runs no tool for the agent:
        // the observer does not report either, so nothing would read what is kept (review F5).
        if (toolScope.isCanceled() || toolScope.isEventScope()) {
            return;
        }
        ExecutionEntity scope = (toolScope.getParent() == null)
                ? null : AdHocAgentState.findAdHocScope(toolScope.getParent());
        if (scope == null || scope.isEventScope()) {
            return;
        }
        ExecutionEntity handle = toolScope;
        while (handle.getParent() != null && !scope.getId().equals(handle.getParentId())) {
            handle = handle.getParent();
        }
        // The tool the agent called for this performance: an activity further along its chain
        // carries what that tool declares.
        String called = calledTool(scope, handle);
        AdHocToolDescriptor descriptor =
                descriptorOf(scope, called != null ? called : toolScope.getActivityId());
        if (handle == toolScope || descriptor == null) {
            return;
        }
        Map<String, Object> kept = new TreeMap<String, Object>();
        for (Map.Entry<?, ?> entry : carried(handle).entrySet()) {
            kept.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        Set<String> handedOut = outputParameterNames(toolScope);
        boolean any = false;
        for (String name : descriptor.getResultVariables()) {
            if (toolScope.hasVariableLocal(name) && !handedOut.contains(name)) {
                Map<String, Object> carriedValue = new TreeMap<String, Object>();
                carriedValue.put(CARRIED_VALUE, safe(toolScope.getVariableLocalTyped(name, false)));
                carriedValue.put(CARRIED_SEEN, safe(handle.getVariableTyped(name, false)));
                kept.put(name, carriedValue);
                any = true;
            }
        }
        if (any) {
            handle.setVariableLocal(CARRIED, AdHocAgentState.javaSerialized(kept));
        }
    }

    /** The names the output parameters of the activity {@code execution} is in write. */
    private static Set<String> outputParameterNames(ExecutionEntity execution) {
        Set<String> names = new LinkedHashSet<String>();
        ActivityImpl activity = execution.getActivity();
        IoMapping mapping = (activity == null) ? null : activity.getIoMapping();
        if (mapping != null) {
            for (OutputParameter parameter : mapping.getOutputParameters()) {
                names.add(parameter.getName());
            }
        }
        return names;
    }

    /**
     * The carried value of a name, unless the name changed after it was carried (CIB7-2215): when
     * an activity later in the chain writes it, a lookup from the activation no longer shows what
     * it showed as the tool ended, and the newer value is what the performance ended with.
     * {@code found} is that lookup now; it is also the answer for a name nothing carried.
     */
    private static Object carriedUnlessChanged(Object carried, Object found) {
        if (!(carried instanceof Map) || !((Map<?, ?>) carried).containsKey(CARRIED_VALUE)) {
            return found;
        }
        Map<?, ?> value = (Map<?, ?>) carried;
        Object seen = value.get(CARRIED_SEEN);
        return (seen == null ? found == null : seen.equals(found)) ? value.get(CARRIED_VALUE) : found;
    }

    /**
     * The tool the agent called for the performance whose execution is {@code handle}, the scope's
     * child: pending once its call returned, or the activation running now while the call runs.
     * Null for a child someone else started.
     */
    private static String calledTool(ExecutionEntity scope, ExecutionEntity handle) {
        String called = AdHocLoopState.pending(scope).get(handle.getId());
        return (called != null) ? called : AdHocSubProcessTool.activatedTool(scope, handle.getId());
    }

    /** What {@link #carry} kept on this execution, or nothing. */
    private static Map<?, ?> carried(ExecutionEntity execution) {
        Object raw = execution.getVariableLocal(CARRIED);
        return (raw instanceof Map) ? (Map<?, ?>) raw : Collections.emptyMap();
    }

    private static AdHocToolDescriptor descriptorOf(ExecutionEntity scope, String activityId) {
        if (scope == null || scope.getActivity() == null) {
            return null;
        }
        List<AdHocToolDescriptor> catalog =
                ((ScopeImpl) scope.getActivity()).getProperties().get(AdHocToolDescriptor.CATALOG);
        if (catalog == null) {
            return null;
        }
        for (AdHocToolDescriptor descriptor : catalog) {
            if (descriptor.getActivityId().equals(activityId)) {
                return descriptor;
            }
        }
        return null;
    }

    /** One entry in the shape the model is shown. */
    private static Map<String, Object> describe(Map<String, Object> gathered) {
        Map<String, Object> entry = new LinkedHashMap<String, Object>();
        entry.put("activityId", gathered.get(ACTIVITY_ID));
        entry.put("activityInstanceId", gathered.get(ACTIVATION_ID));
        String ending = describeEnd(gathered, entry);

        Map<String, Object> values = valuesOf(gathered);
        entry.put("results", values);
        // A cancelled performance read nothing, whatever it declares: where its results come from
        // would say something about the process model that is not so.
        if (!Boolean.TRUE.equals(gathered.get(CANCELLED))) {
            entry.put("resultsFrom", values.isEmpty() ? "nothing declared" : "model declaration");
        }
        // Both can hold: a multi-instance activity that declares nothing is still reported once.
        List<String> notes = new ArrayList<String>();
        if (ending != null) {
            notes.add(ending);
        }
        if (Boolean.TRUE.equals(gathered.get(MULTI_INSTANCE))) {
            notes.add("A multi-instance activity, reported once, when its last instance ended. A "
                    + "variable every instance writes holds the last value.");
        }
        // A cancelled performance has no results to declare; its note says so.
        if (values.isEmpty() && !Boolean.TRUE.equals(gathered.get(CANCELLED))) {
            notes.add("This activity declares no output mapping, result variable or editable form "
                    + "field, so nothing is reported even if it wrote something. Only declared "
                    + "variables are shown. Add one of those, or camunda:property "
                    + "adHocResultVariables, if the agent needs its values.");
        }
        if (!notes.isEmpty()) {
            entry.put("resultsNote", String.join(" ", notes));
        }
        return entry;
    }

    /**
     * A value in a form that is safe to put in a prompt, and to keep on the agent state.
     *
     * <p>Only a string (capped), a number or a boolean is shown. Anything else is replaced by a
     * descriptor naming its type: it has no place in a prompt, its {@code toString} is not
     * something a model should be asked to interpret, and kept as it is it would have to be
     * serializable to be stored at all. That includes a file, bytes and a date, which the engine
     * counts as primitive value types (CIB7-2233).
     *
     * <p>A typed value is decided by its type, before its value is taken, so a file or bytes is
     * never turned into a stream or an array here, and a type that is added later stays hidden
     * until it is listed in {@link #SHOWN_TYPES}.
     *
     * <p>Every declared result the agent is shown passes here: the values the observer gathers
     * as a child ends, and the ones a tool result reads from the scope when nothing was gathered
     * ({@code AdHocSubProcessTool.readResult}). So a value reads the same on either path.
     */
    static Object safe(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof TypedValue) {
            TypedValue typed = (TypedValue) value;
            ValueType type = typed.getType();
            if (type == null || !SHOWN_TYPES.contains(type.getName())) {
                return "<" + (type == null ? "unknown" : type.getName()) + " value, not shown>";
            }
            return safe(typed.getValue());
        }
        if (value instanceof String) {
            return AdHocSubProcessTool.truncate((String) value,
                    AdHocSubProcessTool.MAX_RESULT_VALUE_CHARS);
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value;
        }
        return "<" + value.getClass().getSimpleName() + " value, not shown>";
    }

    /**
     * Every entry the scope has gathered, oldest first: an earlier version's list, then the rest.
     * The entries before {@code from} are null, not read: each is a serialized value of its own, so
     * reading it costs a fetch, and the callers look only at the entries from their position on.
     * An entry whose value is not a map is null too, so the positions stay those of the names.
     */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> entries(ExecutionEntity scope, int from) {
        PvmExecutionImpl state = AdHocAgentState.find(scope);
        if (state == null) {
            return new ArrayList<Map<String, Object>>();
        }
        List<Map<String, Object>> entries = legacyEntries(state);
        for (String name : positions(state).values()) {
            if (entries.size() < from) {
                entries.add(null);
                continue;
            }
            Object entry = state.getVariableLocal(name);
            entries.add((entry instanceof Map) ? (Map<String, Object>) entry : null);
        }
        return entries;
    }

    /** The names of the entries on {@code state}, by position; their values are not read. */
    private static TreeMap<Integer, String> positions(PvmExecutionImpl state) {
        TreeMap<Integer, String> names = new TreeMap<Integer, String>();
        for (String name : state.getVariableNamesLocal()) {
            Integer position = positionOf(name);
            if (position != null) {
                names.put(position, name);
            }
        }
        return names;
    }

    /** The entries of the list an earlier version wrote as one variable; empty without one. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> legacyEntries(PvmExecutionImpl state) {
        Object raw = state.getVariableLocal(RESULTS);
        List<Map<String, Object>> entries = new ArrayList<Map<String, Object>>();
        if (raw instanceof Collection) {
            for (Object entry : (Collection<?>) raw) {
                if (entry instanceof Map) {
                    entries.add((Map<String, Object>) entry);
                }
            }
        }
        return entries;
    }

    private static String activationIdOf(Map<String, Object> entry) {
        Object id = entry.get(ACTIVATION_ID);
        return (id == null) ? null : id.toString();
    }

    private static int readPosition(ExecutionEntity scope) {
        Object raw = AdHocAgentState.stateValue(scope, READ_POSITION);
        return (raw instanceof Number) ? ((Number) raw).intValue() : 0;
    }

    /** A copy of what a tool result already showed. */
    private static Set<String> reported(ExecutionEntity scope) {
        Object raw = AdHocAgentState.stateValue(scope, REPORTED);
        Set<String> reported = new LinkedHashSet<String>();
        if (raw instanceof Collection) {
            for (Object id : (Collection<?>) raw) {
                reported.add(String.valueOf(id));
            }
        }
        return reported;
    }
}
