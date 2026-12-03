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
