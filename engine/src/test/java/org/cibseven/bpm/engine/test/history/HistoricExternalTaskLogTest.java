/*
 * Copyright Camunda Services GmbH and/or licensed to Camunda Services GmbH
 * under one or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information regarding copyright
 * ownership. Camunda licenses this file to you under the Apache License,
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
package org.cibseven.bpm.engine.test.history;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.assertj.core.api.Assertions.fail;
import static org.cibseven.bpm.engine.test.api.runtime.migration.models.builder.DefaultExternalTaskModelBuilder.DEFAULT_TOPIC;
import static org.cibseven.bpm.engine.test.api.runtime.migration.models.builder.DefaultExternalTaskModelBuilder.createDefaultExternalTaskModel;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.cibseven.bpm.engine.ExternalTaskService;
import org.cibseven.bpm.engine.HistoryService;
import org.cibseven.bpm.engine.ProcessEngineConfiguration;
import org.cibseven.bpm.engine.ProcessEngineException;
import org.cibseven.bpm.engine.RuntimeService;
import org.cibseven.bpm.engine.delegate.DelegateExecution;
import org.cibseven.bpm.engine.delegate.JavaDelegate;
import org.cibseven.bpm.engine.externaltask.ExternalTask;
import org.cibseven.bpm.engine.externaltask.LockedExternalTask;
import org.cibseven.bpm.engine.history.HistoricActivityInstance;
import org.cibseven.bpm.engine.history.HistoricExternalTaskLog;
import org.cibseven.bpm.engine.history.HistoricProcessInstance;
import org.cibseven.bpm.engine.impl.persistence.entity.ExternalTaskEntity;
import org.cibseven.bpm.engine.impl.util.ClockUtil;
import org.cibseven.bpm.engine.repository.ProcessDefinition;
import org.cibseven.bpm.engine.runtime.ProcessInstance;
import org.cibseven.bpm.engine.test.ProcessEngineRule;
import org.cibseven.bpm.engine.test.RequiredHistoryLevel;
import org.cibseven.bpm.engine.test.api.authorization.util.AuthorizationTestRule;
import org.cibseven.bpm.engine.test.util.ProcessEngineTestRule;
import org.cibseven.bpm.engine.test.util.ProvidedProcessEngineRule;
import org.cibseven.bpm.model.bpmn.Bpmn;
import org.cibseven.bpm.model.bpmn.BpmnModelInstance;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.AfterEach;

@RequiredHistoryLevel(ProcessEngineConfiguration.HISTORY_FULL)
public class HistoricExternalTaskLogTest {

  protected final String WORKER_ID = "aWorkerId";
  protected final String ERROR_MESSAGE = "This is an error!";
  protected final String ERROR_DETAILS = "These are the error details!";
  protected final long LOCK_DURATION = 5 * 60L * 1000L;

  @RegisterExtension
  @Order(1) protected ProcessEngineRule engineRule = new ProvidedProcessEngineRule();
  @RegisterExtension
  @Order(2) protected AuthorizationTestRule authRule = new AuthorizationTestRule(engineRule);
  @RegisterExtension
  @Order(3) protected ProcessEngineTestRule testRule = new ProcessEngineTestRule(engineRule);

  protected ProcessInstance processInstance;
  protected RuntimeService runtimeService;
  protected HistoryService historyService;
  protected ExternalTaskService externalTaskService;

  @BeforeEach
  public void setUp() {
    runtimeService = engineRule.getRuntimeService();
    historyService = engineRule.getHistoryService();
    externalTaskService = engineRule.getExternalTaskService();
  }

  @AfterEach
  public void tearDown() {
    List<ExternalTask> list = externalTaskService.createExternalTaskQuery().workerId(WORKER_ID).list();
    for (ExternalTask externalTask : list) {
      externalTaskService.unlock(externalTask.getId());
    }
    ClockUtil.reset();
  }

  @Test
  public void testHistoricExternalTaskLogCreateProperties() {

    // given
    ExternalTask task = startExternalTaskProcess();

    // when
    HistoricExternalTaskLog log = historyService
      .createHistoricExternalTaskLogQuery()
      .creationLog()
      .singleResult();

    // then
    assertHistoricLogPropertiesAreProperlySet(task, log);
    assertEquals(null, log.getWorkerId());
    assertLogIsInCreatedState(log);

  }

  @Test
  public void testHistoricExternalTaskLogFailedProperties() {

    // given
    ExternalTask task = startExternalTaskProcess();
    reportExternalTaskFailure(task.getId());
    task = externalTaskService.createExternalTaskQuery().singleResult();

    // when
    HistoricExternalTaskLog log = historyService
      .createHistoricExternalTaskLogQuery()
      .failureLog()
      .singleResult();

    // then
    assertHistoricLogPropertiesAreProperlySet(task, null, log);
    assertEquals(WORKER_ID, log.getWorkerId());
    assertLogIsInFailedState(log);

  }

  @Test
  public void testHistoricExternalTaskLogSuccessfulProperties() {

    // given
    ExternalTask task = startExternalTaskProcess();
    completeExternalTask(task.getId());

    // when
    HistoricExternalTaskLog log = historyService
      .createHistoricExternalTaskLogQuery()
      .successLog()
      .singleResult();

    // then
    assertHistoricLogPropertiesAreProperlySet(task, log);
    assertEquals(WORKER_ID, log.getWorkerId());
    assertLogIsInSuccessfulState(log);

  }

  @Test
  public void testHistoricExternalTaskLogDeletedProperties() {

    // given
    ExternalTask task = startExternalTaskProcess();
    runtimeService.deleteProcessInstance(task.getProcessInstanceId(), "Dummy reason for deletion!");

    // when
    HistoricExternalTaskLog log = historyService
      .createHistoricExternalTaskLogQuery()
      .deletionLog()
      .singleResult();

    // then
    assertHistoricLogPropertiesAreProperlySet(task, log);
    assertEquals(null, log.getWorkerId());
    assertLogIsInDeletedState(log);

  }

  @Test
  public void testRetriesAndWorkerIdWhenFirstFailureAndThenComplete() {

    // given
    ExternalTask task = startExternalTaskProcess();
    reportExternalTaskFailure(task.getId());
    completeExternalTask(task.getId());

    // when
    HistoricExternalTaskLog log = historyService
      .createHistoricExternalTaskLogQuery()
      .successLog()
      .singleResult();

    // then
    assertEquals(WORKER_ID, log.getWorkerId());
    assertEquals(Integer.valueOf(1), log.getRetries());
    assertLogIsInSuccessfulState(log);
  }

  @Test
  public void testErrorDetails() {
    // given
    ExternalTask task = startExternalTaskProcess();
    reportExternalTaskFailure(task.getId());

    // when
    String failedHistoricExternalTaskLogId = historyService
      .createHistoricExternalTaskLogQuery()
      .failureLog()
      .singleResult()
      .getId();

    // then
    String stacktrace = historyService.getHistoricExternalTaskLogErrorDetails(failedHistoricExternalTaskLogId);
    assertNotNull(stacktrace);
    assertEquals(ERROR_DETAILS, stacktrace);
  }

  @Test
  public void testErrorDetailsWithTwoDifferentErrorsThrown() {
    // given
    ExternalTask task = startExternalTaskProcess();
    String firstErrorDetails = "Dummy error details!";
    String secondErrorDetails = ERROR_DETAILS;
    reportExternalTaskFailure(task.getId(), ERROR_MESSAGE, firstErrorDetails);
    ensureEnoughTimePassedByForTimestampOrdering();
    reportExternalTaskFailure(task.getId(), ERROR_MESSAGE, secondErrorDetails);

    // when
    List<HistoricExternalTaskLog> list = historyService
      .createHistoricExternalTaskLogQuery()
      .failureLog()
      .orderByTimestamp()
      .asc()
      .list();

    String firstFailedLogId = list.get(0).getId();
    String secondFailedLogId = list.get(1).getId();

    // then
    String stacktrace1 = historyService.getHistoricExternalTaskLogErrorDetails(firstFailedLogId);
    String stacktrace2 = historyService.getHistoricExternalTaskLogErrorDetails(secondFailedLogId);
    assertNotNull(stacktrace1);
    assertNotNull(stacktrace2);
    assertEquals(firstErrorDetails, stacktrace1);
    assertEquals(secondErrorDetails, stacktrace2);
  }


  @Test
  public void testGetExceptionStacktraceForNonexistentExternalTaskId() {
    try {
      historyService.getHistoricExternalTaskLogErrorDetails("foo");
      fail("ProcessEngineException expected");
    } catch (ProcessEngineException re) {
      String expectedMessage = "No historic external task log found with id foo";
      assertTrue(re.getMessage().contains(expectedMessage));
    }
  }

  @Test
  public void testGetExceptionStacktraceForNullExternalTaskId() {
    try {
      historyService.getHistoricExternalTaskLogErrorDetails(null);
      fail("ProcessEngineException expected");
    } catch (ProcessEngineException re) {
      String expectedMessage = "historicExternalTaskLogId is null";
      assertTrue(re.getMessage().contains(expectedMessage));
    }
  }

  @Test
  public void testErrorMessageTruncation() {
    // given
    String exceptionMessage = createStringOfLength(1000);
    ExternalTask task = startExternalTaskProcess();
    reportExternalTaskFailure(task.getId(), exceptionMessage, ERROR_DETAILS);

    // when
    HistoricExternalTaskLog failedLog = historyService
      .createHistoricExternalTaskLogQuery()
      .failureLog()
      .singleResult();

    String errorMessage = failedLog.getErrorMessage();
    String expectedErrorMessage = exceptionMessage.substring(0, ExternalTaskEntity.MAX_EXCEPTION_MESSAGE_LENGTH);

    // then
    assertNotNull(failedLog);
    assertEquals(ExternalTaskEntity.MAX_EXCEPTION_MESSAGE_LENGTH, errorMessage.length());
    assertEquals(expectedErrorMessage, errorMessage);

  }

  // helper

  protected void assertLogIsInCreatedState(HistoricExternalTaskLog log) {
    assertTrue(log.isCreationLog());
    assertFalse(log.isFailureLog());
    assertFalse(log.isFetchedLog());
    assertFalse(log.isSuccessLog());
    assertFalse(log.isDeletionLog());
  }

  protected void assertLogIsInFailedState(HistoricExternalTaskLog log) {
    assertFalse(log.isCreationLog());
    assertTrue(log.isFailureLog());
    assertFalse(log.isFetchedLog());
    assertFalse(log.isSuccessLog());
    assertFalse(log.isDeletionLog());
  }

  protected void assertLogIsInSuccessfulState(HistoricExternalTaskLog log) {
    assertFalse(log.isCreationLog());
    assertFalse(log.isFailureLog());
    assertFalse(log.isFetchedLog());
    assertTrue(log.isSuccessLog());
    assertFalse(log.isDeletionLog());
  }

  protected void assertLogIsInFetchedState(HistoricExternalTaskLog log) {
    assertFalse(log.isCreationLog());
    assertFalse(log.isFailureLog());
    assertTrue(log.isFetchedLog());
    assertFalse(log.isSuccessLog());
    assertFalse(log.isDeletionLog());
  }

  protected void assertLogIsInDeletedState(HistoricExternalTaskLog log) {
    assertFalse(log.isCreationLog());
    assertFalse(log.isFailureLog());
    assertFalse(log.isFetchedLog());
    assertFalse(log.isSuccessLog());
    assertTrue(log.isDeletionLog());
  }

  protected void assertHistoricLogPropertiesAreProperlySet(ExternalTask task, HistoricExternalTaskLog log) {
    assertHistoricLogPropertiesAreProperlySet(task, task.getRetries(), log);
  }

  protected void assertHistoricLogPropertiesAreProperlySet(ExternalTask task, Integer retries, HistoricExternalTaskLog log) {
    assertNotNull(log);
    assertNotNull(log.getId());
    assertNotNull(log.getTimestamp());

    assertEquals(task.getId(), log.getExternalTaskId());
    assertEquals(task.getActivityId(), log.getActivityId());
    assertEquals(task.getActivityInstanceId(), log.getActivityInstanceId());
    assertEquals(task.getTopicName(), log.getTopicName());
    assertEquals(retries, log.getRetries());
    assertEquals(task.getExecutionId(), log.getExecutionId());
    assertEquals(task.getProcessInstanceId(), log.getProcessInstanceId());
    assertEquals(task.getProcessDefinitionId(), log.getProcessDefinitionId());
    assertEquals(task.getProcessDefinitionKey(), log.getProcessDefinitionKey());
    assertEquals(task.getPriority(), log.getPriority());
  }

  protected void completeExternalTask(String externalTaskId) {
    externalTaskService.fetchAndLock(100, WORKER_ID, false)
      .topic(DEFAULT_TOPIC, LOCK_DURATION)
      .execute();
    externalTaskService.complete(externalTaskId, WORKER_ID);
  }

  protected void reportExternalTaskFailure(String externalTaskId) {
    reportExternalTaskFailure(externalTaskId, ERROR_MESSAGE, ERROR_DETAILS);
  }

  protected void reportExternalTaskFailure(String externalTaskId, String errorMessage, String errorDetails) {
    externalTaskService.fetchAndLock(100, WORKER_ID, false)
      .topic(DEFAULT_TOPIC, LOCK_DURATION)
      .execute();
    externalTaskService.handleFailure(externalTaskId, WORKER_ID, errorMessage, errorDetails, 1, 0L);
  }

  protected ExternalTask startExternalTaskProcess() {
    BpmnModelInstance oneExternalTaskProcess = createDefaultExternalTaskModel().build();
    ProcessDefinition sourceProcessDefinition = testRule.deployAndGetDefinition(oneExternalTaskProcess);
    ProcessInstance pi = runtimeService.startProcessInstanceById(sourceProcessDefinition.getId());
    return externalTaskService.createExternalTaskQuery().processInstanceId(pi.getId()).singleResult();
  }

  protected String createStringOfLength(int count) {
    return repeatString(count, "a");
  }

  protected String repeatString(int count, String with) {
    return new String(new char[count]).replace("\0", with);
  }

  protected void ensureEnoughTimePassedByForTimestampOrdering() {
    long timeToAddInSeconds = 5 * 1000L;
    Date nowPlus5Seconds = new Date(ClockUtil.getCurrentTime().getTime() + timeToAddInSeconds);
    ClockUtil.setCurrentTime(nowPlus5Seconds);
  }

  @Test
  public void testHistoricExternalTaskLogFetchedProperties() {

    // given
    ExternalTask task = startExternalTaskProcess();
    fetchExternalTasks();

    // when
    HistoricExternalTaskLog log = historyService
      .createHistoricExternalTaskLogQuery()
      .fetchedLog()
      .singleResult();

    // then
    assertHistoricLogPropertiesAreProperlySet(task, log);
    assertEquals(WORKER_ID, log.getWorkerId());
    assertLogIsInFetchedState(log);
  }

  @Test
  public void testNoFetchedLogWithoutFetch() {

    // given
    startExternalTaskProcess();

    // when
    long count = historyService
      .createHistoricExternalTaskLogQuery()
      .fetchedLog()
      .count();

    // then
    assertEquals(0, count);
  }

  @Test
  public void testFetchedLogIsWrittenForEveryFetch() {

    // given a task that is fetched, fails and is fetched again
    ExternalTask task = startExternalTaskProcess();
    reportExternalTaskFailure(task.getId());       // fetch #1 + failure (retries = 1)
    ensureEnoughTimePassedByForTimestampOrdering();
    fetchExternalTasks();                          // fetch #2

    // when
    List<HistoricExternalTaskLog> logs = historyService
      .createHistoricExternalTaskLogQuery()
      .fetchedLog()
      .orderByTimestamp().asc()
      .list();

    // then there is one fetched log per fetch
    assertEquals(2, logs.size());
    for (HistoricExternalTaskLog log : logs) {
      assertLogIsInFetchedState(log);
      assertEquals(WORKER_ID, log.getWorkerId());
      assertEquals(task.getId(), log.getExternalTaskId());
    }

    // and each one carries the retries at the time of the fetch
    assertNull(logs.get(0).getRetries());
    assertEquals(Integer.valueOf(1), logs.get(1).getRetries());
  }

  @Test
  public void testFetchedLogInLifecycleOrder() {

    // given
    ExternalTask task = startExternalTaskProcess();
    ensureEnoughTimePassedByForTimestampOrdering();
    fetchExternalTasks();
    ensureEnoughTimePassedByForTimestampOrdering();
    externalTaskService.complete(task.getId(), WORKER_ID);

    // when
    List<HistoricExternalTaskLog> logs = historyService
      .createHistoricExternalTaskLogQuery()
      .externalTaskId(task.getId())
      .orderByTimestamp().asc()
      .list();

    // then: created -> fetched -> successful
    assertEquals(3, logs.size());
    assertLogIsInCreatedState(logs.get(0));
    assertLogIsInFetchedState(logs.get(1));
    assertLogIsInSuccessfulState(logs.get(2));
  }

  @Test
  public void testFetchedLogOnlyForFetchedTasks() {

    // given two tasks, only one is fetched
    ExternalTask fetchedTask = startExternalTaskProcess();
    ExternalTask otherTask = startExternalTaskProcess();

    externalTaskService.fetchAndLock(1, WORKER_ID, false)
      .topic(DEFAULT_TOPIC, LOCK_DURATION)
      .execute();

    // when
    List<HistoricExternalTaskLog> logs = historyService
      .createHistoricExternalTaskLogQuery()
      .fetchedLog()
      .list();

    // then exactly one fetched log exists, for one of the two tasks
    assertEquals(1, logs.size());
    String loggedTaskId = logs.get(0).getExternalTaskId();
    assertTrue(loggedTaskId.equals(fetchedTask.getId()) || loggedTaskId.equals(otherTask.getId()));
  }

  /**
   * fetchAndLock nested in a delegate runs in the command context of the enclosing process.
   * Writing the locks early must not flush the pending history of that process: its end
   * times would then never be written.
   */
  @Test
  public void testFetchInDelegateKeepsHistoryOfEnclosingProcess() {

    // given an external task to fetch
    ExternalTask task = startExternalTaskProcess();

    // and a process whose service task fetches it
    BpmnModelInstance fetchingProcess = Bpmn.createExecutableProcess("fetchingProcess")
        .startEvent()
        .serviceTask("fetchingTask")
          .camundaClass(FetchAndLockDelegate.class.getName())
        .endEvent()
        .done();
    testRule.deploy(fetchingProcess);

    // when
    String processInstanceId = runtimeService.startProcessInstanceByKey("fetchingProcess").getId();

    // then the task is fetched
    HistoricExternalTaskLog log = historyService.createHistoricExternalTaskLogQuery()
        .fetchedLog()
        .singleResult();
    assertNotNull(log);
    assertEquals(task.getId(), log.getExternalTaskId());
    assertEquals(WORKER_ID, log.getWorkerId());

    // and the history of the enclosing process is complete
    HistoricProcessInstance historicProcessInstance = historyService.createHistoricProcessInstanceQuery()
        .processInstanceId(processInstanceId)
        .singleResult();
    assertNotNull(historicProcessInstance.getEndTime());

    HistoricActivityInstance fetchingTask = historyService.createHistoricActivityInstanceQuery()
        .processInstanceId(processInstanceId)
        .activityId("fetchingTask")
        .singleResult();
    assertNotNull(fetchingTask.getEndTime());
  }

  /**
   * A failure with error details reported in the same command before the fetch: the error
   * details are a new byte array that the task references. Writing the lock early must
   * insert it first, otherwise the UPDATE of the task violates the foreign key, which is
   * handled like a lost lock, and the failure is lost.
   */
  @Test
  public void testFailureAndFetchInSameCommandKeepsFailure() {

    // given a fetched task whose lock expired
    ExternalTask task = startExternalTaskProcess();
    fetchExternalTasks();
    ClockUtil.setCurrentTime(new Date(ClockUtil.getCurrentTime().getTime() + LOCK_DURATION + 1000L));

    // when the worker reports a failure and fetches the task again in one command
    List<LockedExternalTask> fetched = engineRule.getProcessEngineConfiguration()
        .getCommandExecutorTxRequired()
        .execute(commandContext -> {
          externalTaskService.handleFailure(task.getId(), WORKER_ID, ERROR_MESSAGE, ERROR_DETAILS, 1, 0L);
          return externalTaskService.fetchAndLock(1, WORKER_ID)
              .topic(DEFAULT_TOPIC, LOCK_DURATION)
              .execute();
        });

    // then the task is fetched
    assertEquals(1, fetched.size());
    assertEquals(task.getId(), fetched.get(0).getId());

    // and the failure is kept
    ExternalTask failedTask = externalTaskService.createExternalTaskQuery().externalTaskId(task.getId()).singleResult();
    assertEquals(ERROR_MESSAGE, failedTask.getErrorMessage());
    assertEquals(Integer.valueOf(1), failedTask.getRetries());
    assertEquals(WORKER_ID, failedTask.getWorkerId());
    assertEquals(ERROR_DETAILS, externalTaskService.getExternalTaskErrorDetails(task.getId()));

    // and both fetches and the failure are logged
    assertEquals(2, historyService.createHistoricExternalTaskLogQuery().fetchedLog().count());
    HistoricExternalTaskLog failureLog = historyService.createHistoricExternalTaskLogQuery()
        .failureLog()
        .singleResult();
    assertEquals(ERROR_DETAILS, historyService.getHistoricExternalTaskLogErrorDetails(failureLog.getId()));
  }

  public static class FetchAndLockDelegate implements JavaDelegate {
    @Override
    public void execute(DelegateExecution execution) {
      List<LockedExternalTask> tasks = execution.getProcessEngineServices().getExternalTaskService()
          .fetchAndLock(1, "aWorkerId")
          .topic(DEFAULT_TOPIC, 5 * 60L * 1000L)
          .execute();
      assertEquals(1, tasks.size());
    }
  }

  @Test
  public void testNoFetchedLogWhenOwnerLocksAgain() {

    // given a task locked by the worker
    ExternalTask task = startExternalTaskProcess();
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // when the same worker locks it again while the lock is still valid
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // then the lock is only extended, no second 'fetched' entry
    assertEquals(1, historyService.createHistoricExternalTaskLogQuery().fetchedLog().count());
  }

  @Test
  public void testNoFetchedLogWhenOwnerLocksFetchedTaskAgain() {

    // given a task fetched by the worker
    ExternalTask task = startExternalTaskProcess();
    fetchExternalTasks();

    // when the worker extends the lock through lock(...)
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // then
    assertEquals(1, historyService.createHistoricExternalTaskLogQuery().fetchedLog().count());
  }

  @Test
  public void testFetchedLogWhenOwnerLocksAgainAfterExpiry() {

    // given a task locked by the worker
    ExternalTask task = startExternalTaskProcess();
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // when the lock expired and the worker locks the task again
    ClockUtil.setCurrentTime(new Date(ClockUtil.getCurrentTime().getTime() + LOCK_DURATION + 1000L));
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // then it counts as a new fetch
    assertEquals(2, historyService.createHistoricExternalTaskLogQuery().fetchedLog().count());
  }

  @Test
  public void testFetchedLogWhenOtherWorkerLocksAfterExpiry() {

    // given a task locked by another worker
    ExternalTask task = startExternalTaskProcess();
    externalTaskService.lock(task.getId(), "anotherWorkerId", LOCK_DURATION);

    // when the lock expired and the worker locks the task
    ClockUtil.setCurrentTime(new Date(ClockUtil.getCurrentTime().getTime() + LOCK_DURATION + 1000L));
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // then both locks are logged
    // (compared as a set: the sort order of worker ids depends on the database collation)
    List<HistoricExternalTaskLog> logs = historyService.createHistoricExternalTaskLogQuery()
        .fetchedLog()
        .list();
    assertEquals(2, logs.size());
    Set<String> workerIds = new HashSet<>();
    for (HistoricExternalTaskLog log : logs) {
      workerIds.add(log.getWorkerId());
    }
    assertEquals(new HashSet<>(Arrays.asList(WORKER_ID, "anotherWorkerId")), workerIds);
  }

  @Test
  public void testFetchedLogWhenLockedById() {

    // given
    ExternalTask task = startExternalTaskProcess();

    // when
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // then
    HistoricExternalTaskLog log = historyService
      .createHistoricExternalTaskLogQuery()
      .fetchedLog()
      .singleResult();

    assertHistoricLogPropertiesAreProperlySet(task, log);
    assertEquals(WORKER_ID, log.getWorkerId());
    assertLogIsInFetchedState(log);
  }

  /**
   * After a failure the task keeps the worker id until the retry pause ends, so it looks
   * locked by that worker. Locking it during the pause starts a new attempt: without a
   * 'fetched' entry its processing time could not be read from the log.
   */
  @Test
  public void testFetchedLogWhenOwnerLocksDuringRetryPause() {

    // given a fetched task that failed with a retry pause
    ExternalTask task = startExternalTaskProcess();
    ensureEnoughTimePassedByForTimestampOrdering();
    fetchExternalTasks();
    ensureEnoughTimePassedByForTimestampOrdering();
    failWithRetryPause(task.getId());

    // when the worker locks it during the pause
    ensureEnoughTimePassedByForTimestampOrdering();
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // then the new attempt is logged
    List<HistoricExternalTaskLog> logs = historyService.createHistoricExternalTaskLogQuery()
        .externalTaskId(task.getId())
        .orderByTimestamp().asc()
        .list();
    assertEquals(4, logs.size());
    assertLogIsInCreatedState(logs.get(0));
    assertLogIsInFetchedState(logs.get(1));
    assertLogIsInFailedState(logs.get(2));
    assertLogIsInFetchedState(logs.get(3));
    assertEquals(WORKER_ID, logs.get(3).getWorkerId());
  }

  @Test
  public void testNoFetchedLogWhenOwnerExtendsLockAfterRetryPause() {

    // given a task that failed with a retry pause and was locked again during the pause
    ExternalTask task = startExternalTaskProcess();
    fetchExternalTasks();
    failWithRetryPause(task.getId());
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // when the worker locks it once more while working on the new attempt
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // then the lock is only extended: one 'fetched' entry per attempt
    assertEquals(2, historyService.createHistoricExternalTaskLogQuery().fetchedLog().count());
  }

  @Test
  public void testNoFetchedLogWhenOwnerExtendsLockOfRetriedAttempt() {

    // given a task that failed and was fetched again after the pause
    ExternalTask task = startExternalTaskProcess();
    reportExternalTaskFailure(task.getId());       // fetch #1 + failure
    ensureEnoughTimePassedByForTimestampOrdering();
    fetchExternalTasks();                          // fetch #2

    // when the worker extends the lock of the second attempt
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // then
    assertEquals(2, historyService.createHistoricExternalTaskLogQuery().fetchedLog().count());
  }

  @Test
  public void testFetchedLogWhenFailureAndLockInSameCommand() {

    // given a fetched task
    ExternalTask task = startExternalTaskProcess();
    fetchExternalTasks();

    // when the worker reports a failure and locks the task again in one command,
    // so the 'failed' entry is not yet written to the database
    engineRule.getProcessEngineConfiguration()
        .getCommandExecutorTxRequired()
        .execute(commandContext -> {
          failWithRetryPause(task.getId());
          externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);
          return null;
        });

    // then the new attempt is logged
    assertEquals(2, historyService.createHistoricExternalTaskLogQuery().fetchedLog().count());
  }

  /**
   * A failure logged before the task was ever logged as 'fetched' (written before 3.0 or
   * below history level FULL) must not make a held lock look like a retry pause.
   */
  @Test
  public void testFailureBeforeFirstFetchedLogIsIgnored() {

    // given a task that failed before its fetch was logged
    ExternalTask task = startExternalTaskProcess();
    fetchExternalTasks();
    externalTaskService.handleFailure(task.getId(), WORKER_ID, ERROR_MESSAGE, ERROR_DETAILS, 1, 0L);
    deleteFetchedLogs(task.getId());

    // and that was fetched again after the pause
    ensureEnoughTimePassedByForTimestampOrdering();
    fetchExternalTasks();

    // when the worker extends the lock
    externalTaskService.lock(task.getId(), WORKER_ID, LOCK_DURATION);

    // then only the fetch is logged
    assertEquals(1, historyService.createHistoricExternalTaskLogQuery().fetchedLog().count());
  }

  protected void failWithRetryPause(String externalTaskId) {
    externalTaskService.handleFailure(externalTaskId, WORKER_ID, ERROR_MESSAGE, ERROR_DETAILS, 1, 10 * LOCK_DURATION);
  }

  protected void deleteFetchedLogs(String externalTaskId) {
    List<HistoricExternalTaskLog> fetchedLogs = historyService.createHistoricExternalTaskLogQuery()
        .externalTaskId(externalTaskId)
        .fetchedLog()
        .list();
    // the table prefix is set when the tests run with -Pdb-table-prefix
    String tablePrefix = engineRule.getProcessEngineConfiguration().getDatabaseTablePrefix();
    engineRule.getProcessEngineConfiguration()
        .getCommandExecutorTxRequired()
        .execute(commandContext -> {
          Connection connection = commandContext.getDbSqlSession().getSqlSession().getConnection();
          try (PreparedStatement delete = connection.prepareStatement("DELETE FROM " + tablePrefix + "ACT_HI_EXT_TASK_LOG WHERE ID_ = ?")) {
            for (HistoricExternalTaskLog log : fetchedLogs) {
              delete.setString(1, log.getId());
              delete.executeUpdate();
            }
          } catch (SQLException e) {
            throw new ProcessEngineException(e);
          }
          return null;
        });
  }

  protected void fetchExternalTasks() {
    externalTaskService.fetchAndLock(100, WORKER_ID, false)
      .topic(DEFAULT_TOPIC, LOCK_DURATION)
      .execute();
  }
}