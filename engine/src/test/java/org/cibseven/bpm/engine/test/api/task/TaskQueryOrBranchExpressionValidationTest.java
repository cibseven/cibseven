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
package org.cibseven.bpm.engine.test.api.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.cibseven.bpm.engine.BadUserRequestException;
import org.cibseven.bpm.engine.FilterService;
import org.cibseven.bpm.engine.TaskService;
import org.cibseven.bpm.engine.filter.Filter;
import org.cibseven.bpm.engine.impl.TaskQueryImpl;
import org.cibseven.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.cibseven.bpm.engine.impl.persistence.entity.FilterEntity;
import org.cibseven.bpm.engine.task.TaskQuery;
import org.cibseven.bpm.engine.test.mock.Mocks;
import org.cibseven.bpm.engine.test.util.ProcessEngineTestRule;
import org.cibseven.bpm.engine.test.util.ProvidedProcessEngineRule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Expressions in or() branches of task queries go through the same validators as the
 * top-level criteria (ad-hoc switch, stored-query switch, expression allow-list), on every
 * execution path and before they are evaluated. A bean with a side effect
 * ({@code ${evaluationMarker.hit()}}) shows whether an expression was evaluated.
 */
public class TaskQueryOrBranchExpressionValidationTest {

  protected static final String MARKER_EXPRESSION = "${evaluationMarker.hit()}";
  // harmless reflection probe; returns "java.lang.String" if it is ever evaluated
  protected static final String REFLECTION_EXPRESSION = "${''.getClass().getName()}";

  public static class EvaluationMarker {
    public static final AtomicInteger HITS = new AtomicInteger();

    public Date hit() {
      HITS.incrementAndGet();
      return new Date();
    }
  }

  @RegisterExtension
  @Order(1) protected ProvidedProcessEngineRule engineRule = new ProvidedProcessEngineRule();
  @RegisterExtension
  @Order(2) protected ProcessEngineTestRule testRule = new ProcessEngineTestRule(engineRule);

  protected ProcessEngineConfigurationImpl config;
  protected TaskService taskService;
  protected FilterService filterService;

  protected boolean adhocBefore;
  protected boolean storedBefore;
  protected boolean allowListBefore;

  @BeforeEach
  public void setUp() {
    config = engineRule.getProcessEngineConfiguration();
    taskService = engineRule.getTaskService();
    filterService = engineRule.getFilterService();

    adhocBefore = config.isEnableExpressionsInAdhocQueries();
    storedBefore = config.isEnableExpressionsInStoredQueries();
    allowListBefore = config.isEnableFilterExpressionWhitelist();

    // run with the shipped defaults, whatever an earlier test on the shared engine left behind
    config.setEnableExpressionsInAdhocQueries(false);
    config.setEnableExpressionsInStoredQueries(true);
    config.setEnableFilterExpressionWhitelist(true);

    Mocks.register("evaluationMarker", new EvaluationMarker());
    EvaluationMarker.HITS.set(0);
  }

  @AfterEach
  public void tearDown() {
    config.setEnableExpressionsInAdhocQueries(adhocBefore);
    config.setEnableExpressionsInStoredQueries(storedBefore);
    config.setEnableFilterExpressionWhitelist(allowListBefore);
    // all filters, also one a regression might have saved unexpectedly
    for (Filter filter : filterService.createFilterQuery().list()) {
      filterService.deleteFilter(filter.getId());
    }
    Mocks.reset();
  }

  // ---------------------------------------------------------------- ad-hoc queries

  @Test
  public void shouldRejectOrBranchExpressionOnEveryExecutionPath() {
    List<Consumer<TaskQuery>> executions = List.of(
        TaskQuery::list, TaskQuery::count, q -> q.listPage(0, 10), TaskQuery::singleResult,
        TaskQuery::unlimitedList);

    for (Consumer<TaskQuery> execution : executions) {
      TaskQuery query = taskService.createTaskQuery()
          .or().dueAfterExpression(MARKER_EXPRESSION).endOr();

      assertThatThrownBy(() -> execution.accept(query))
          .isInstanceOf(BadUserRequestException.class)
          .hasMessageContaining("Expressions are forbidden in adhoc queries");
    }
    assertNotEvaluated();
  }

  /** The root checks its or() branches before the query type is asked to execute. */
  @Test
  public void shouldRejectOrBranchExpressionOnListIdsAndDeploymentIdMappings() {
    TaskQueryImpl query = (TaskQueryImpl) taskService.createTaskQuery()
        .or().dueAfterExpression(MARKER_EXPRESSION).endOr();

    assertThatThrownBy(query::listIds)
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");
    assertThatThrownBy(query::listDeploymentIdMappings)
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");
    assertNotEvaluated();
  }

  /** Every *Expression criterion of TaskQueryImpl, in a branch added like the REST layer does. */
  @Test
  public void shouldRejectEveryExpressionCriterionInOrBranchAddedLikeRest() throws Exception {
    List<Method> expressionSetters = expressionSetters();
    assertThat(expressionSetters).hasSizeGreaterThan(10);

    for (Method setter : expressionSetters) {
      TaskQueryImpl root = (TaskQueryImpl) taskService.createTaskQuery();
      TaskQueryImpl branch = new TaskQueryImpl();
      branch.setOrQueryActive();
      setter.invoke(branch, MARKER_EXPRESSION);
      root.addOrQuery(branch);

      assertThatThrownBy(root::list)
          .as(setter.getName())
          .isInstanceOf(BadUserRequestException.class)
          .hasMessageContaining("Expressions are forbidden in adhoc queries");
    }
    assertNotEvaluated();
  }

  @Test
  public void shouldRejectExpressionInSecondOrBranch() {
    TaskQueryImpl root = (TaskQueryImpl) taskService.createTaskQuery();
    TaskQueryImpl harmless = new TaskQueryImpl();
    harmless.setOrQueryActive();
    harmless.taskName("a");
    root.addOrQuery(harmless);
    TaskQueryImpl withExpression = new TaskQueryImpl();
    withExpression.setOrQueryActive();
    withExpression.dueAfterExpression(MARKER_EXPRESSION);
    root.addOrQuery(withExpression);

    assertThatThrownBy(root::count)
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");
    assertNotEvaluated();
  }

  @Test
  public void shouldRejectReflectionExpressionInOrBranch() {
    TaskQuery query = taskService.createTaskQuery().or().taskAssigneeExpression(REFLECTION_EXPRESSION).endOr();

    assertThatThrownBy(query::list)
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");
  }

  /** Ad-hoc expressions switched on: the allow-list still applies inside or() branches. */
  @Test
  public void shouldApplyAllowListToOrBranchesWhenAdhocExpressionsAreEnabled() {
    config.setEnableExpressionsInAdhocQueries(true);

    TaskQueryImpl root = (TaskQueryImpl) taskService.createTaskQuery();
    TaskQueryImpl branch = new TaskQueryImpl();
    branch.setOrQueryActive();
    branch.dueAfterExpression(MARKER_EXPRESSION);
    root.addOrQuery(branch);

    assertThatThrownBy(root::list)
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("is not allowed in task query criteria");

    assertThatThrownBy(() -> taskService.createTaskQuery().or().taskAssigneeExpression(MARKER_EXPRESSION).endOr().count())
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("is not allowed in task query criteria");
    assertNotEvaluated();
  }

  // ---------------------------------------------------------------- stored filters

  @Test
  public void shouldRejectFilterWithOrBranchExpressionOnSave() {
    FilterEntity filter = (FilterEntity) filterService.newTaskFilter("aFilterName")
        .setQuery(taskService.createTaskQuery().or().dueAfterExpression(MARKER_EXPRESSION).endOr());

    assertThatThrownBy(() -> filterService.saveFilter(filter))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("is not allowed in task query criteria");
    assertThat(filterService.createFilterQuery().filterName("aFilterName").count()).isZero();
    assertNotEvaluated();
  }

  /** A filter stored before or() branches were checked on save. */
  @Test
  public void shouldRejectAlreadyStoredFilterWithOrBranchExpressionOnEveryExecutionPath() {
    String filterId = insertWithoutValidation(taskService.createTaskQuery().or().dueAfterExpression(MARKER_EXPRESSION).endOr());

    List<Consumer<String>> executions = List.of(
        filterService::list, filterService::count, id -> filterService.listPage(id, 0, 10),
        filterService::singleResult,
        // with an extending query, extend() carries the stored branches into a new query
        id -> filterService.list(id, taskService.createTaskQuery().taskName("x")),
        id -> filterService.count(id, taskService.createTaskQuery().or().taskName("y").endOr()));

    for (Consumer<String> execution : executions) {
      assertThatThrownBy(() -> execution.accept(filterId))
          .isInstanceOf(BadUserRequestException.class)
          .hasMessageContaining("is not allowed in task query criteria");
    }
    assertNotEvaluated();
  }

  @Test
  public void shouldRejectAlreadyStoredFilterWithOrBranchExpressionWhenStoredExpressionsDisabled() {
    String filterId = insertWithoutValidation(taskService.createTaskQuery().or().dueAfterExpression(MARKER_EXPRESSION).endOr());
    config.setEnableExpressionsInStoredQueries(false);

    assertThatThrownBy(() -> filterService.list(filterId))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in stored queries");
    assertNotEvaluated();
  }

  @Test
  public void shouldRejectFilterExtendedByOrBranchExpression() {
    FilterEntity filter = (FilterEntity) filterService.newTaskFilter("aFilterName")
        .setQuery(taskService.createTaskQuery().taskName("x"));
    filterService.saveFilter(filter);

    // Java API
    TaskQuery javaExtending = taskService.createTaskQuery().or().dueAfterExpression(MARKER_EXPRESSION).endOr();
    assertThatThrownBy(() -> filterService.list(filter.getId(), javaExtending))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");

    // like POST /filter/{id}/list with orQueries in the body
    TaskQueryImpl restExtending = (TaskQueryImpl) taskService.createTaskQuery();
    TaskQueryImpl branch = new TaskQueryImpl();
    branch.setOrQueryActive();
    branch.dueAfterExpression(MARKER_EXPRESSION);
    restExtending.addOrQuery(branch);
    assertThatThrownBy(() -> filterService.count(filter.getId(), restExtending))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");

    assertNotEvaluated();
  }

  // ---------------------------------------------------------------- control

  /**
   * Control: with both query protections switched off the or() branch expression is
   * evaluated, so the marker does detect evaluation and the rejections above are real.
   */
  @Test
  public void shouldEvaluateOrBranchExpressionWhenProtectionIsSwitchedOff() {
    config.setEnableExpressionsInAdhocQueries(true);
    config.setEnableFilterExpressionWhitelist(false);

    taskService.createTaskQuery().or().dueAfterExpression(MARKER_EXPRESSION).endOr().list();

    assertThat(EvaluationMarker.HITS.get()).isEqualTo(1);
  }

  // ---------------------------------------------------------------- helpers

  protected String insertWithoutValidation(TaskQuery query) {
    FilterEntity filter = (FilterEntity) filterService.newTaskFilter("aStoredFilterName").setQuery(query);
    config.getCommandExecutorTxRequired().execute(commandContext -> {
      commandContext.getDbEntityManager().insert(filter);
      return null;
    });
    return filter.getId();
  }

  protected List<Method> expressionSetters() {
    List<Method> result = new ArrayList<>();
    for (Method m : TaskQueryImpl.class.getDeclaredMethods()) {
      if (Modifier.isPublic(m.getModifiers()) && m.getName().endsWith("Expression")
          && m.getParameterCount() == 1 && m.getParameterTypes()[0] == String.class
          && TaskQuery.class.isAssignableFrom(m.getReturnType())) {
        result.add(m);
      }
    }
    return result;
  }

  protected void assertNotEvaluated() {
    assertThat(EvaluationMarker.HITS.get()).as("expression was evaluated").isZero();
  }
}
