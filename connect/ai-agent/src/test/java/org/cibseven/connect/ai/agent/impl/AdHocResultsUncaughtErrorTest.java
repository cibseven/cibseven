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
package org.cibseven.connect.ai.agent.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.cibseven.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.cibseven.bpm.engine.impl.persistence.entity.ProcessDefinitionEntity;
import org.cibseven.bpm.engine.impl.pvm.process.ActivityImpl;
import org.cibseven.bpm.engine.variable.value.ObjectValue;
import org.cibseven.connect.ai.agent.agentic.AdHocToolDescriptor;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/** How the uncaught BPMN errors of one performance are recorded and shown (CIB7-2438). */
public class AdHocResultsUncaughtErrorTest {

  private final Map<String, Object> variables = new TreeMap<String, Object>();

  /** More errors than the cap along the chain first: the tool's own is still listed. */
  @Test
  public void theToolsOwnErrorIsListedBeyondTheCap() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS + 2; i++) {
      record(performance, "danach", "danach", "E" + i);
    }
    record(performance, "buchen", "buchen", "IM_WERKZEUG");
    record(performance, "buchen", "buchen", "NOCH_EINER");

    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    String note = AdHocResults.describeEnd(gathered(), shown);

    List<?> listed = (List<?>) shown.get("uncaughtErrors");
    assertThat(listed).hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS + 1);
    assertThat(listed.get(AdHocResults.MAX_UNCAUGHT_ERRORS).toString())
        .contains("IM_WERKZEUG").contains("buchen");
    assertThat(shown.get("uncaughtErrorsNotListed")).as("two further along, one in the tool")
        .isEqualTo(3);
    assertThat(shown.get("status")).isEqualTo("uncaughtError");
    assertThat(note).startsWith("'buchen' did not complete:")
        .contains("it ended in a BPMN error that nothing in the process catches, whose code is"
            + " in uncaughtErrors[" + AdHocResults.MAX_UNCAUGHT_ERRORS + "].errorCode")
        .contains("more BPMN errors that nothing in the process catches were thrown in the"
            + " tool or along its flow, how many times in all is in uncaughtErrorsNotListed");
  }

  /** An error inside the tool listed first: the error the tool itself ended in is listed too. */
  @Test
  public void theErrorTheToolEndedInIsListedAfterOneInsideIt() {
    ExecutionEntity performance = performance();
    record(performance, "innen", "buchen", "INNEN");
    for (int i = 1; i < AdHocResults.MAX_UNCAUGHT_ERRORS; i++) {
      record(performance, "danach", "danach", "E" + i);
    }
    record(performance, "buchen", "buchen", "IM_WERKZEUG");
    record(performance, "innen", "buchen", "NOCH_EINER");

    Map<String, Object> shown = describe();
    assertThat(shown.get("uncaughtErrors").toString()).contains("INNEN").contains("IM_WERKZEUG")
        .doesNotContain("NOCH_EINER");
    assertThat(shown.get("uncaughtErrorsNotListed")).isEqualTo(1);
    assertThat(shown.get("status")).isEqualTo("uncaughtError");
  }

  /**
   * Past the cap, the first error within each further activity of the chain is listed, but at
   * most {@code MAX_UNCAUGHT_ERRORS_EXEMPT} of them; the rest are counted as further along.
   */
  @Test
  public void theErrorsListedPastTheCapAreBounded() {
    ExecutionEntity performance = performance();
    fillTheCapAndTheExemptions(performance, "E");
    record(performance, "innen", "kette", "K");

    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    String note = AdHocResults.describeEnd(gathered(), shown);
    assertThat((List<?>) shown.get("uncaughtErrors"))
        .hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS + AdHocResults.MAX_UNCAUGHT_ERRORS_EXEMPT);
    assertThat(shown.get("uncaughtErrorsNotListed")).isEqualTo(1);
    assertThat(shown.get("status")).as("the tool ran").isNull();
    assertThat(note).startsWith("'buchen' ran;")
        .contains("were thrown further along its flow, how many times in all is in"
            + " uncaughtErrorsNotListed");
  }

  /** The exemptions used up by other activities: the tool's own first error is still listed. */
  @Test
  public void theToolsOwnErrorIsListedOnceTheExemptionsAreUsedUp() {
    ExecutionEntity performance = performance();
    fillTheCapAndTheExemptions(performance, "E");
    record(performance, "buchen", "buchen", "IM_WERKZEUG");

    Map<String, Object> shown = describe();
    assertThat(shown.get("uncaughtErrors").toString()).contains("IM_WERKZEUG");
    assertThat(shown.get("uncaughtErrorsNotListed")).isNull();
    assertThat(shown.get("status")).isEqualTo("uncaughtError");
  }

  /** The tool's own first errors past the cap leave the other activities all their exemptions. */
  @Test
  public void theExemptionsDoNotDependOnTheOrder() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS; i++) {
      record(performance, "danach", "danach", "E" + i);
    }
    record(performance, "innen", "buchen", "INNEN");
    record(performance, "buchen", "buchen", "IM_WERKZEUG");
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS_EXEMPT; i++) {
      record(performance, "innen" + i, "kette" + i, "K" + i);
    }

    Map<String, Object> shown = describe();
    assertThat((List<?>) shown.get("uncaughtErrors")).hasSize(
        AdHocResults.MAX_UNCAUGHT_ERRORS + 2 + AdHocResults.MAX_UNCAUGHT_ERRORS_EXEMPT);
    assertThat(shown.get("uncaughtErrorsNotListed")).isNull();
  }

  /**
   * A call activity tool: an error from the process it called takes no place of the error the
   * tool ended in itself, which is listed past the cap.
   */
  @Test
  public void anErrorFromACalledProcessTakesNoPlaceOfTheToolsEnd() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS; i++) {
      record(performance, "danach", "danach", "E" + i);
    }
    record(performance, "buchen", "buchen", "ZWEIG_1", true);
    record(performance, "buchen", "buchen", "ZWEIG_2", true);
    record(performance, "buchen", "buchen", "ENDE", false);

    Map<String, Object> shown = describe();
    assertThat(shown.get("uncaughtErrors").toString()).contains("ZWEIG_1").contains("ENDE")
        .doesNotContain("ZWEIG_2");
    assertThat(shown.get("uncaughtErrorsNotListed")).isEqualTo(1);
  }

  /**
   * The tool not known: the first error within each activity of the chain is listed, past the
   * exemptions too; what is counted is worded without saying where.
   */
  @Test
  public void aToolNotKnownListsTheFirstErrorOfEachActivity() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS; i++) {
      AdHocResults.recordUncaughtErrorOn(performance, null, "danach", "danach", "E" + i, false);
    }
    int further = AdHocResults.MAX_UNCAUGHT_ERRORS_EXEMPT + 2;
    for (int i = 0; i < further; i++) {
      AdHocResults.recordUncaughtErrorOn(performance, null, "innen" + i, "kette" + i, "K" + i,
          false);
    }
    AdHocResults.recordUncaughtErrorOn(performance, null, "danach", "danach", "NOCH", false);

    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    String note = AdHocResults.describeEnd(gathered(), shown);
    assertThat((List<?>) shown.get("uncaughtErrors"))
        .hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS + further);
    assertThat(shown.get("uncaughtErrorsNotListed")).isEqualTo(1);
    assertThat(note).contains("were thrown in the tool or along its flow");
  }

  /**
   * The status follows the listed errors only; a counter without the mark that all it counts is
   * further along, one written by an earlier build too, is worded without saying where.
   */
  @Test
  public void theCounterTellsOnlyTheWording() {
    Map<String, Object> furtherAlong = new TreeMap<String, Object>();
    furtherAlong.put("thrownAt", "danach");
    furtherAlong.put("within", "danach");
    furtherAlong.put("errorCode", "E");
    Map<String, Object> older = new TreeMap<String, Object>();
    older.put("uncaughtErrorsNotListed", 2);
    older.put("inTheTool", Boolean.TRUE);
    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    String note = AdHocResults.describeEnd(gathered(List.of(furtherAlong, older)), shown);
    assertThat(shown.get("status")).isNull();
    assertThat(note).startsWith("'buchen' ran;")
        .contains("were thrown in the tool or along its flow");
  }

  /** The tool not known: the first errors of the activities are listed up to a hard bound. */
  @Test
  public void aToolNotKnownListsUpToItsBound() {
    ExecutionEntity performance = performance();
    int activities = AdHocResults.MAX_UNCAUGHT_ERRORS_TOOL_NOT_KNOWN + 3;
    for (int i = 0; i < activities; i++) {
      AdHocResults.recordUncaughtErrorOn(performance, null, "a" + i, "a" + i, "E" + i, false);
    }

    Map<String, Object> shown = describe();
    assertThat((List<?>) shown.get("uncaughtErrors"))
        .hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS_TOOL_NOT_KNOWN);
    assertThat(shown.get("uncaughtErrorsNotListed")).isEqualTo(3);
  }

  /**
   * The agent's state cannot be read: the error is recorded all the same, as for a tool not
   * known, and said in the log.
   */
  @Test
  public void anUnreadableStateStillRecordsTheError() {
    ExecutionEntity performance = performance();
    when(performance.getParent().getEventScopeExecutions())
        .thenThrow(new IllegalStateException("kaputt"));
    Logger logger = (Logger) LoggerFactory.getLogger(AdHocResults.class);
    ListAppender<ILoggingEvent> log = new ListAppender<ILoggingEvent>();
    log.start();
    logger.addAppender(log);
    try {
      assertThat(AdHocResults.recordUncaughtError(performance, "buchen", "buchen", "X", false))
          .isTrue();
    } finally {
      logger.detachAppender(log);
    }

    assertThat(describe().get("uncaughtErrors").toString()).contains("X");
    assertThat(log.list).anySatisfy(event -> {
      assertThat(event.getLevel()).isEqualTo(Level.WARN);
      assertThat(event.getFormattedMessage()).contains("Could not tell the tool of performance");
    });
  }

  /** The same error of the same activity again is counted on its entry, not listed again. */
  @Test
  public void aRepeatIsCountedOnItsEntry() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < 3; i++) {
      AdHocResults.recordUncaughtError(performance, "buchen", "buchen", "KEIN_BESTAND", false);
    }

    List<?> recorded = (List<?>) variables.get("adHocAgentInterruptedBy");
    assertThat(recorded).singleElement().satisfies(one ->
        assertThat(((Map<?, ?>) one).get("times")).isEqualTo(3));
  }

  /**
   * The note counts against the budget only for an entry with uncaught errors: one that
   * completed, or was interrupted, costs what it did before.
   */
  @Test
  public void anEntrysNoteCountsOnlyWithUncaughtErrors() {
    String note = "This activity declares no output mapping.";
    Map<String, Object> entry = new LinkedHashMap<String, Object>();
    entry.put("results", new TreeMap<String, Object>());
    int values = AdHocResults.writtenCost(entry);
    entry.put("resultsNote", note);
    assertThat(AdHocResults.writtenCost(entry)).as("a completion's note").isEqualTo(values);

    Object interruptions = new ArrayList<Object>(List.of("eine Unterbrechung"));
    entry.put("interruptedBy", interruptions);
    int interrupted = AdHocResults.writtenCost(entry);
    assertThat(interrupted).as("an interruption's note")
        .isEqualTo(values + AdHocToolProvider.writtenLength(interruptions));

    entry.put("uncaughtErrors", new ArrayList<Object>(List.of("ein Fehler")));
    int withErrors = AdHocResults.writtenCost(entry);
    assertThat(withErrors).isEqualTo(interrupted
        + AdHocToolProvider.writtenLength(entry.get("uncaughtErrors"))
        + AdHocToolProvider.writtenLength(note));
    entry.put("uncaughtErrorsNotListed", 12);
    assertThat(AdHocResults.writtenCost(entry)).isGreaterThan(withErrors);
  }

  /**
   * The premise of the engine test of the budget: twelve performances that each end in ten
   * uncaught errors exceed the state block's budget only with their notes.
   */
  @Test
  public void twelvePerformancesOfTenErrorsExceedTheBudgetByTheirNotes() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < 10; i++) {
      record(performance, "buchen", "buchen", "E" + i);
    }
    Map<String, Object> entry = entry();

    int withNote = AdHocResults.writtenCost(entry);
    int withoutNote = withNote - AdHocToolProvider.writtenLength(entry.get("resultsNote"));
    assertThat(12 * withNote).isGreaterThan(AdHocSubProcessTool.MAX_RESULT_BLOCK_CHARS);
    assertThat(12 * withoutNote).isLessThan(AdHocSubProcessTool.MAX_RESULT_BLOCK_CHARS);
  }

  /** One entry listing all it may, with long codes, stays well within the state block's budget. */
  @Test
  public void anEntryAtItsMostStaysWithinTheBudget() {
    ExecutionEntity performance = performance();
    String code = "X".repeat(AdHocSubProcessTool.MAX_NAME_CHARS + 10);
    fillTheCapAndTheExemptions(performance, code);
    record(performance, "innen", "buchen", "I" + code);
    record(performance, "buchen", "buchen", "B" + code);
    record(performance, "noch", "kette", code);

    Map<String, Object> entry = entry();
    assertThat((List<?>) entry.get("uncaughtErrors")).hasSize(
        AdHocResults.MAX_UNCAUGHT_ERRORS + AdHocResults.MAX_UNCAUGHT_ERRORS_EXEMPT + 2);
    assertThat(AdHocResults.writtenCost(entry))
        .isLessThan(AdHocSubProcessTool.MAX_RESULT_BLOCK_CHARS / 2);
  }

  /** Ten errors further along, then the first of as many other chain activities as exempt. */
  private void fillTheCapAndTheExemptions(ExecutionEntity performance, String code) {
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS; i++) {
      record(performance, "danach", "danach", i + code);
    }
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS_EXEMPT; i++) {
      record(performance, "innen" + i, "kette" + i, "K" + i + code);
    }
  }

  /** Records on {@code performance}, a performance of the tool 'buchen'. */
  private static void record(ExecutionEntity performance, String thrownAt, String within,
      String code) {
    record(performance, thrownAt, within, code, false);
  }

  private static void record(ExecutionEntity performance, String thrownAt, String within,
      String code, boolean fromCalledProcess) {
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", thrownAt, within, code,
        fromCalledProcess);
  }

  /** The entry of the performance as the state block shows it. */
  private Map<String, Object> entry() {
    Map<String, Object> entry = new LinkedHashMap<String, Object>();
    entry.put("results", new TreeMap<String, Object>());
    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    entry.put("resultsNote", AdHocResults.describeEnd(gathered(), shown));
    entry.putAll(shown);
    return entry;
  }

  private Map<String, Object> gathered() {
    return gathered(variables.get("adHocAgentInterruptedBy"));
  }

  /**
   * Where the chain ended at another activity than the one that threw, the flow went on after the
   * error, as after one of several instances further along: one branch of it ended there.
   */
  @Test
  public void aFlowThatEndedElsewhereEndedOnlyABranchAtTheError() {
    Map<String, Object> further = gathered(List.of(uncaught("pruefen", "pruefen")));
    further.put("endedAt", "abschluss");
    assertThat(AdHocResults.describeEnd(further, new LinkedHashMap<String, Object>()))
        .startsWith("'buchen' ran; a branch of its flow ended at 'pruefen' in a BPMN error");

    Map<String, Object> there = gathered(List.of(uncaught("pruefen", "pruefen")));
    there.put("endedAt", "pruefen");
    assertThat(AdHocResults.describeEnd(there, new LinkedHashMap<String, Object>()))
        .startsWith("'buchen' ran; a branch of its flow ended at 'pruefen' in a BPMN error");

    Map<String, Object> own = gathered(List.of(uncaught("buchen", "buchen")));
    own.put("endedAt", "abschluss");
    assertThat(AdHocResults.describeEnd(own, new LinkedHashMap<String, Object>()))
        .as("the tool's own").startsWith("'buchen' did not complete: a branch of its flow ended"
            + " in a BPMN error");

    variables.clear();
    AdHocResults.recordUncaughtErrorOn(performance(), "buchen", "buchen", "buchen", "E", false,
        true);
    Map<String, Object> flowAfter = gathered();
    flowAfter.put("endedAt", "abschluss");
    assertThat(AdHocResults.describeEnd(flowAfter, new LinkedHashMap<String, Object>()))
        .as("on the flow after it").startsWith("'buchen' ran; a branch of its flow ended on the"
            + " sequence flow after it");
  }

  /**
   * A cancelled performance is said to have run further along its chain only without an error
   * that was, or may have been, thrown by the tool or inside it.
   */
  @Test
  public void anErrorInTheToolOrOnlyCountedDeniesThatACancelledToolRan() {
    assertThat(AdHocResults.hasUncaughtInTheTool(List.of(uncaught("werfen", "buchen")), "buchen"))
        .as("inside it").isTrue();
    assertThat(AdHocResults.hasUncaughtInTheTool(List.of(uncaught("buchen", "buchen")), "buchen"))
        .as("by it").isTrue();
    assertThat(AdHocResults.hasUncaughtInTheTool(List.of(uncaught("danach", "danach")), "buchen"))
        .as("further along").isFalse();
    assertThat(AdHocResults.hasUncaughtInTheTool(List.of(), "buchen")).isFalse();

    variables.clear();
    AdHocResults.recordUncaughtErrorOn(performance(), "buchen", "buchen", "buchen", "E", false,
        true);
    assertThat(AdHocResults.hasUncaughtInTheTool(AdHocResults.uncaughtOf(recorded()), "buchen"))
        .as("on the flow after it").isFalse();

    Map<String, Object> counted = new TreeMap<String, Object>();
    counted.put("uncaughtErrorsNotListed", Integer.valueOf(2));
    assertThat(AdHocResults.hasUncaughtInTheTool(List.of(counted), "buchen"))
        .as("only counted, where not known").isTrue();
    counted.put("furtherAlong", Boolean.TRUE);
    assertThat(AdHocResults.hasUncaughtInTheTool(List.of(counted), "buchen"))
        .as("only counted, all further along").isFalse();
  }

  /** Of what was recorded, a cancellation keeps the errors nothing caught, not the interruptions. */
  @Test
  public void aCancellationKeepsTheUncaughtErrorsOnly() {
    Map<String, Object> boundary = new TreeMap<String, Object>();
    boundary.put("boundaryEvent", "frist");
    boundary.put("eventType", "timer");
    boundary.put("attachedTo", "buchen");
    Map<String, Object> counted = new TreeMap<String, Object>();
    counted.put("uncaughtErrorsNotListed", Integer.valueOf(2));
    Map<String, Object> error = uncaught("werfen", "buchen");

    assertThat(AdHocResults.uncaughtOf(List.of(boundary, error, counted)))
        .containsExactly(error, counted);
  }

  /**
   * Past the cap, a cancelled performance carries the count not listed that its note points to.
   */
  @Test
  public void aCancelledPerformanceCarriesTheCountNotListed() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS + 2; i++) {
      record(performance, "danach", "danach", "E" + i);
    }
    Map<String, Object> cancelled = gathered();
    cancelled.put("cancelled", Boolean.TRUE);
    cancelled.put("cancelledAtTool", Boolean.TRUE);
    Map<String, Object> shown = new LinkedHashMap<String, Object>();

    String note = AdHocResults.describeEnd(cancelled, shown);

    assertThat(shown.get("uncaughtErrorsNotListed")).isEqualTo(2);
    assertThat((List<?>) shown.get("uncaughtErrors")).hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS);
    assertThat(note).contains("how many times in all is in uncaughtErrorsNotListed");
  }

  /** What is recorded on the performance, as a list of entries. */
  @SuppressWarnings("unchecked")
  private List<Map<String, Object>> recorded() {
    return (List<Map<String, Object>>) variables.get("adHocAgentInterruptedBy");
  }

  /**
   * A cancelled performance tells the errors nothing caught before the cancellation, under
   * uncaughtErrors, and keeps the cancellation's own wording and status.
   */
  @Test
  public void aCancelledPerformanceTellsItsUncaughtErrors() {
    Map<String, Object> atTheTool = gathered(List.of(uncaught("werfen", "buchen")));
    atTheTool.put("cancelled", Boolean.TRUE);
    atTheTool.put("cancelledAtTool", Boolean.TRUE);
    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    String note = AdHocResults.describeEnd(atTheTool, shown);

    assertThat(shown.get("status")).isEqualTo("cancelled");
    assertThat((List<?>) shown.get("uncaughtErrors")).singleElement()
        .isEqualTo(Map.of("errorCode", "E", "thrownAt", "werfen"));
    assertThat(note).startsWith("'buchen' did not complete: it was cancelled from outside the"
        + " agent").contains(" Before that, a branch of its flow ended at 'werfen' inside it in a"
            + " BPMN error that nothing in the process catches, whose code is in"
            + " uncaughtErrors[0].errorCode.")
        .doesNotContain("has not finished")
        .as("not to treat the work as done is said once, by the cancellation")
        .doesNotContain("check whether any of it took effect")
        .as("a branch's work may have taken effect: the check is asked for")
        .endsWith(" Check whether any of its work took effect before repeating it.");

    Map<String, Object> after = gathered(List.of(uncaught("danach", "danach")));
    after.put("cancelled", Boolean.TRUE);
    after.put("cancelledAfterTool", Boolean.TRUE);
    after.put("endedAt", "warten");
    shown = new LinkedHashMap<String, Object>();
    assertThat(AdHocResults.describeEnd(after, shown))
        .startsWith("'buchen' ran; its flow was then cancelled at 'warten'")
        .contains(" Before that, a branch of its flow ended at 'danach' in a BPMN error")
        .doesNotContain("Check whether any of its work took effect");
    assertThat(shown).doesNotContainKey("status").containsKey("uncaughtErrors");

    Map<String, Object> plain = gathered(List.of(uncaught("werfen", "buchen")));
    plain.put("cancelled", Boolean.TRUE);
    shown = new LinkedHashMap<String, Object>();
    assertThat(AdHocResults.describeEnd(plain, shown))
        .startsWith("The flow of 'buchen' was cancelled from outside the agent")
        .contains(" Before that, a branch of its flow ended at 'werfen' inside it")
        .as("the plain cancellation asks for the check itself")
        .doesNotContain("Check whether any of its work took effect")
        .doesNotContain("check whether any of it took effect");

    Map<String, Object> none = gathered(List.of());
    none.put("cancelled", Boolean.TRUE);
    none.put("cancelledAtTool", Boolean.TRUE);
    shown = new LinkedHashMap<String, Object>();
    assertThat(AdHocResults.describeEnd(none, shown)).doesNotContain("Before that");
    assertThat(shown).doesNotContainKey("uncaughtErrors");
  }

  /**
   * "It ended" only where the tool itself threw; an error in a called process, at an activity
   * inside the tool, or while the tool runs ended one branch of its flow. One further along a
   * running tool asks for no check of the tool's work.
   */
  @Test
  public void aBranchIsSaidToEndWhereTheToolsOwnEndIsNotCertain() {
    Map<String, Object> own = uncaught("buchen", "buchen");
    assertThat(AdHocResults.describeEnd(gathered(List.of(own)), new LinkedHashMap<String, Object>()))
        .startsWith("'buchen' did not complete: it ended in a BPMN error that");

    Map<String, Object> called = uncaught("buchen", "buchen");
    called.put("fromCalledProcess", Boolean.TRUE);
    assertThat(AdHocResults.describeEnd(gathered(List.of(called)),
        new LinkedHashMap<String, Object>())).startsWith("'buchen' did not complete: a branch of"
            + " its flow ended in a BPMN error from the process that 'buchen' called");

    Map<String, Object> inside = uncaught("werfen", "buchen");
    assertThat(AdHocResults.describeEnd(gathered(List.of(inside)),
        new LinkedHashMap<String, Object>())).startsWith("'buchen' did not complete: a branch of"
            + " its flow ended at 'werfen' inside it in a BPMN error");

    Map<String, Object> instances = gathered(List.of(uncaught("buchen", "buchen")));
    instances.put("multiInstance", Boolean.TRUE);
    assertThat(AdHocResults.describeEnd(instances, new LinkedHashMap<String, Object>()))
        .as("one of several instances").startsWith("'buchen' did not complete: a branch of its"
            + " flow ended in a BPMN error that");

    assertThat(AdHocResults.describeEnd(gathered(List.of(uncaught("danach", "danach"))),
        new LinkedHashMap<String, Object>()))
        .startsWith("'buchen' ran; a branch of its flow ended at 'danach' in a BPMN error");
    assertThat(AdHocResults.describeEnd(gathered(List.of(uncaught("innen", "teil"))),
        new LinkedHashMap<String, Object>())).as("inside a sub process further along")
        .startsWith("'buchen' ran; a branch of its flow ended at 'innen' inside 'teil' in a BPMN"
            + " error");
    Map<String, Object> calledFurther = uncaught("aufruf", "aufruf");
    calledFurther.put("fromCalledProcess", Boolean.TRUE);
    assertThat(AdHocResults.describeEnd(gathered(List.of(calledFurther)),
        new LinkedHashMap<String, Object>())).as("a call activity further along")
        .startsWith("'buchen' ran; a branch of its flow ended in a BPMN error from the process"
            + " that 'aufruf' called");
    Map<String, Object> flowAfter = gathered(List.of(uncaught("buchen", "danach")));
    flowAfter.put("stillRunning", Boolean.TRUE);
    assertThat(AdHocResults.describeEnd(flowAfter, new LinkedHashMap<String, Object>()))
        .as("on the flow after it, while it runs").startsWith("'buchen' has not finished: a"
            + " branch of its flow ended on the sequence flow after it in a BPMN error");

    Map<String, Object> running = gathered(List.of(uncaught("danach", "danach")));
    running.put("stillRunning", Boolean.TRUE);
    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    assertThat(AdHocResults.describeEnd(running, shown))
        .startsWith("'buchen' has not finished: a branch of its flow ended at 'danach' in a BPMN"
            + " error")
        .doesNotContain("check whether any of it took effect");
    assertThat(shown.get("status")).isNull();
  }

  /**
   * An interruption listed after an uncaught error: its index counts the interruptions shown, and
   * the path taken is that one event's.
   */
  @Test
  public void anInterruptionAfterAnErrorIsCountedAmongTheInterruptions() {
    Map<String, Object> onTheTool = new TreeMap<String, Object>();
    onTheTool.put("boundaryEvent", "abbruch");
    onTheTool.put("eventType", "error");
    onTheTool.put("errorCode", "X");
    onTheTool.put("attachedTo", "buchen");
    String note = AdHocResults.describeEnd(
        gathered(List.of(uncaught("buchen", "buchen"), onTheTool)),
        new LinkedHashMap<String, Object>());
    assertThat(note).contains("the error boundary event 'abbruch' interrupted it with a BPMN"
        + " error, whose code is in interruptedBy[0].errorCode, and the process took that"
        + " event's path");

    Map<String, Object> further = new TreeMap<String, Object>(onTheTool);
    further.put("attachedTo", "danach");
    note = AdHocResults.describeEnd(gathered(List.of(uncaught("buchen", "buchen"), further)),
        new LinkedHashMap<String, Object>());
    assertThat(note).contains("its flow was then interrupted at 'danach' by the error boundary"
        + " event 'abbruch' with a BPMN error, whose code is in interruptedBy[0].errorCode");
  }

  /**
   * On a flow leaving the tool itself the tool ran: the error is marked as on the flow after it,
   * further along. On a flow leaving another activity, or one inside the tool, nothing changes.
   */
  @Test
  public void anErrorOnTheFlowLeavingTheToolIsFurtherAlong() {
    ExecutionEntity performance = performance();
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "buchen", "buchen", "E", false,
        true);
    assertThat(AdHocResults.describeEnd(gathered(), new LinkedHashMap<String, Object>()))
        .startsWith("'buchen' ran; its flow ended on the sequence flow after it");

    variables.clear();
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "danach", "danach", "E", false,
        true);
    assertThat(AdHocResults.describeEnd(gathered(), new LinkedHashMap<String, Object>()))
        .startsWith("'buchen' ran; a branch of its flow ended at 'danach' in a BPMN error");

    variables.clear();
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "innen", "buchen", "E", false,
        true);
    assertThat(AdHocResults.describeEnd(gathered(), new LinkedHashMap<String, Object>()))
        .startsWith("'buchen' did not complete: a branch of its flow ended at 'innen' inside it");
  }

  /**
   * On the flow leaving a tool not known when the error was recorded: the tool still ran, and
   * the error is said to be on the flow after it.
   */
  @Test
  public void anErrorOnTheFlowLeavingAToolNotKnownThenIsStillFurtherAlong() {
    ExecutionEntity performance = performance();
    AdHocResults.recordUncaughtErrorOn(performance, null, "buchen", "buchen", "E", false,
        true);
    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    assertThat(AdHocResults.describeEnd(gathered(), shown))
        .startsWith("'buchen' ran; its flow ended on the sequence flow after it");
    assertThat(shown.get("status")).isNotEqualTo("uncaughtError");
    assertThat((List<?>) shown.get("uncaughtErrors")).singleElement()
        .satisfies(one -> assertThat(((Map<?, ?>) one).containsKey("onFlow")).isFalse());

    variables.clear();
    AdHocResults.recordUncaughtErrorOn(performance, null, "danach", "danach", "E", false,
        true);
    assertThat(AdHocResults.describeEnd(gathered(), new LinkedHashMap<String, Object>()))
        .as("on a flow leaving another activity")
        .startsWith("'buchen' ran; a branch of its flow ended at 'danach' in a BPMN error");
  }

  /**
   * The same error on two flows leaving the tool, once recorded with the tool not known: one
   * entry, counted three times.
   */
  @Test
  public void theSameErrorOnFlowsLeavingTheToolIsCountedAsOne() {
    ExecutionEntity performance = performance();
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "buchen", "buchen", "E", false,
        true);
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "buchen", "buchen", "E", false,
        true);
    AdHocResults.recordUncaughtErrorOn(performance, null, "buchen", "buchen", "E", false,
        true);
    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    AdHocResults.describeEnd(gathered(), shown);

    assertThat((List<?>) shown.get("uncaughtErrors")).singleElement()
        .satisfies(one -> assertThat(((Map<?, ?>) one).get("times")).isEqualTo(3));
  }

  /**
   * Past the cap, an error on the flow after the tool is further along: it takes one of the
   * exemptions of the chain, and one not listed is counted as further along.
   */
  @Test
  public void pastTheCapAnErrorOnTheFlowAfterTheToolIsFurtherAlong() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS; i++) {
      AdHocResults.recordUncaughtErrorOn(performance, "buchen", "i" + i, "buchen", "E" + i,
          false);
    }
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "buchen", "buchen", "F", false,
        true);
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS_EXEMPT; i++) {
      AdHocResults.recordUncaughtErrorOn(performance, "buchen", "a" + i, "a" + i, "A" + i, false);
    }
    Map<String, Object> shown = describe();
    assertThat((List<?>) shown.get("uncaughtErrors"))
        .hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS + AdHocResults.MAX_UNCAUGHT_ERRORS_EXEMPT);
    assertThat(shown.get("uncaughtErrorsNotListed")).isEqualTo(1);

    variables.clear();
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "buchen", "buchen", "F", false,
        true);
    for (int i = 1; i < AdHocResults.MAX_UNCAUGHT_ERRORS; i++) {
      AdHocResults.recordUncaughtErrorOn(performance, "buchen", "i" + i, "buchen", "E" + i,
          false);
    }
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "buchen", "buchen", "G", false,
        true);
    assertThat(AdHocResults.describeEnd(gathered(), new LinkedHashMap<String, Object>()))
        .contains("further along its flow, how many times in all is in uncaughtErrorsNotListed");
  }

  /**
   * Inside the tool, the same error on a flow is one entry, whether the tool was known when it
   * was recorded or not.
   */
  @Test
  public void anErrorOnAFlowInsideTheToolIsOneEntryWithTheToolKnownOrNot() {
    ExecutionEntity performance = performance();
    AdHocResults.recordUncaughtErrorOn(performance, null, "innen", "buchen", "E", false, true);
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "innen", "buchen", "E", false,
        true);
    Map<String, Object> shown = describe();

    assertThat((List<?>) shown.get("uncaughtErrors")).singleElement()
        .satisfies(one -> assertThat(((Map<?, ?>) one).get("times")).isEqualTo(2));
  }

  /**
   * An error on the flow after the tool listed first does not stand for the tool's own: past the
   * cap, the first error within the tool is listed all the same.
   */
  @Test
  public void anErrorOnTheFlowAfterTheToolDoesNotStandForItsFirstOwn() {
    ExecutionEntity performance = performance();
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "buchen", "buchen", "F", false,
        true);
    for (int i = 1; i < AdHocResults.MAX_UNCAUGHT_ERRORS; i++) {
      AdHocResults.recordUncaughtErrorOn(performance, "buchen", "a" + i, "a" + i, "A" + i, false);
    }
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "innen", "buchen", "INNEN", false);

    assertThat((List<?>) describe().get("uncaughtErrors"))
        .anySatisfy(one -> assertThat(((Map<?, ?>) one).get("errorCode")).isEqualTo("INNEN"));
  }

  /**
   * With the tool not known, the mark is kept at every activity of the chain, as any may be the
   * tool: the same error at another activity and on a flow leaving it are then two entries.
   */
  @Test
  public void withTheToolNotKnownAnErrorAtAnActivityAndOnItsFlowAreTwoEntries() {
    ExecutionEntity performance = performance();
    AdHocResults.recordUncaughtErrorOn(performance, null, "danach", "danach", "E", false);
    AdHocResults.recordUncaughtErrorOn(performance, null, "danach", "danach", "E", false,
        true);

    assertThat((List<?>) describe().get("uncaughtErrors")).hasSize(2);
  }

  /**
   * With the tool not known, past the cap: an error on the flow leaving an activity already listed
   * gets a slot of its own, so the agent learns the tool ran and what came after it failed.
   */
  @Test
  public void withTheToolNotKnownAnErrorOnTheFlowAfterIsListedPastTheCap() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS; i++) {
      AdHocResults.recordUncaughtErrorOn(performance, null, "danach", "danach", "E" + i, false);
    }
    AdHocResults.recordUncaughtErrorOn(performance, null, "buchen", "buchen", "X", false);
    AdHocResults.recordUncaughtErrorOn(performance, null, "buchen", "buchen", "F", false,
        true);
    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    String note = AdHocResults.describeEnd(gathered(), shown);

    assertThat((List<?>) shown.get("uncaughtErrors"))
        .hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS + 2)
        .anySatisfy(one -> assertThat(((Map<?, ?>) one).get("errorCode")).isEqualTo("F"));
    assertThat(shown.get("uncaughtErrorsNotListed")).isNull();
    assertThat(note).contains("on the sequence flow after it");
  }

  /** At another activity, the same error at it and on a flow leaving it is one entry. */
  @Test
  public void theSameErrorAtAnotherActivityAndOnItsFlowIsCountedAsOne() {
    ExecutionEntity performance = performance();
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "danach", "danach", "E", false);
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "danach", "danach", "E", false,
        true);
    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    AdHocResults.describeEnd(gathered(), shown);

    assertThat((List<?>) shown.get("uncaughtErrors")).singleElement()
        .satisfies(one -> assertThat(((Map<?, ?>) one).get("times")).isEqualTo(2));
  }

  /**
   * An error on the flow after the tool is not the tool's own end: the error the tool ended in
   * itself is listed past the cap all the same.
   */
  @Test
  public void anErrorOnTheFlowAfterTheToolIsNotItsOwnEnd() {
    ExecutionEntity performance = performance();
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "buchen", "buchen", "F", false,
        true);
    for (int i = 1; i < AdHocResults.MAX_UNCAUGHT_ERRORS; i++) {
      AdHocResults.recordUncaughtErrorOn(performance, "buchen", "i" + i, "buchen", "E" + i,
          false);
    }
    AdHocResults.recordUncaughtErrorOn(performance, "buchen", "buchen", "buchen", "ENDE", false);
    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    AdHocResults.describeEnd(gathered(), shown);

    assertThat((List<?>) shown.get("uncaughtErrors"))
        .hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS + 1)
        .anySatisfy(one -> assertThat(((Map<?, ?>) one).get("errorCode")).isEqualTo("ENDE"));
  }

  /** A tool still running past the cap: its result carries the count of the errors not listed. */
  @Test
  public void aRunningToolsResultCarriesTheErrorsNotListed() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS + 3; i++) {
      AdHocResults.recordUncaughtErrorOn(performance, "buchen", "i" + i, "buchen", "E" + i, false);
    }
    Map<String, Object> into = new LinkedHashMap<String, Object>();

    String note = AdHocResults.describeInterruption(performance, "buchen", into);

    assertThat(into.get("uncaughtErrorsNotListed")).isEqualTo(3);
    assertThat((List<?>) into.get("uncaughtErrors")).hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS);
    assertThat(note).startsWith("'buchen' has not finished:")
        .contains("how many times in all is in uncaughtErrorsNotListed");
  }

  private static Map<String, Object> uncaught(String thrownAt, String within) {
    Map<String, Object> uncaught = new TreeMap<String, Object>();
    uncaught.put("thrownAt", thrownAt);
    uncaught.put("within", within);
    uncaught.put("errorCode", "E");
    return uncaught;
  }

  private static Map<String, Object> gathered(Object interruptedBy) {
    Map<String, Object> gathered = new TreeMap<String, Object>();
    gathered.put("activityId", "buchen");
    gathered.put("interruptedBy", interruptedBy);
    return gathered;
  }

  private Map<String, Object> describe() {
    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    AdHocResults.describeEnd(gathered(), shown);
    return shown;
  }

  /** A performance of a tool: its parent is the execution of an agentic scope. */
  private ExecutionEntity performance() {
    ProcessDefinitionEntity definition = new ProcessDefinitionEntity();
    definition.setId("agent:1");
    ActivityImpl scope = definition.createActivity("adHoc");
    scope.getProperties().set(AdHocToolDescriptor.CATALOG, new ArrayList<AdHocToolDescriptor>());
    ExecutionEntity scopeExecution = mock(ExecutionEntity.class);
    when(scopeExecution.getActivity()).thenReturn(scope);
    ExecutionEntity performance = mock(ExecutionEntity.class);
    when(performance.getParent()).thenReturn(scopeExecution);
    when(performance.getVariableLocal(anyString()))
        .thenAnswer(call -> variables.get((String) call.getArguments()[0]));
    doAnswer(call -> {
      Object value = call.getArguments()[1];
      variables.put((String) call.getArguments()[0],
          value instanceof ObjectValue ? ((ObjectValue) value).getValue() : value);
      return null;
    }).when(performance).setVariableLocal(anyString(), any());
    return performance;
  }
}
