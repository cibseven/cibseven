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
package org.cibseven.bpm.engine.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;

import org.cibseven.bpm.engine.BadUserRequestException;
import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.filter.Filter;
import org.cibseven.bpm.engine.impl.TaskQueryImpl;
import org.cibseven.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.cibseven.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.cibseven.bpm.engine.impl.persistence.entity.FilterEntity;
import org.cibseven.bpm.engine.rest.dto.runtime.FilterDto;
import org.cibseven.bpm.engine.rest.dto.task.TaskQueryDto;
import org.cibseven.bpm.engine.rest.impl.FilterRestServiceImpl;
import org.cibseven.bpm.engine.rest.impl.TaskRestServiceImpl;
import org.cibseven.bpm.engine.rest.mapper.JacksonConfigurator;
import org.cibseven.bpm.engine.rest.sub.runtime.impl.FilterResourceImpl;
import org.cibseven.bpm.engine.task.Task;
import org.cibseven.bpm.engine.test.mock.Mocks;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;

/**
 * Expressions in {@code orQueries} against a real in-memory engine, driven through the REST
 * layer: request bodies are deserialized with the REST object mapper and handed to the real
 * resource implementations ({@code POST /task}, {@code POST /task/count},
 * {@code POST /filter/create}, {@code PUT /filter/{id}}, {@code GET|POST /filter/{id}/list}
 * and {@code /count}). The REST tests with mocked
 * services cannot show this, because the checks happen inside the engine. A bean with a side
 * effect ({@code ${evaluationMarker.hit()}}) shows whether an expression was evaluated.
 */
public class TaskOrQueriesExpressionValidationTest {

  protected static final String OR_QUERIES_WITH_MARKER =
      "{\"orQueries\":[{\"dueAfterExpression\":\"${evaluationMarker.hit()}\"}]}";

  public static class EvaluationMarker {
    public static final AtomicInteger HITS = new AtomicInteger();

    public Date hit() {
      HITS.incrementAndGet();
      return new Date();
    }
  }

  /** The deployed resource, bound to the test engine instead of a looked-up one. */
  static class TaskRestServiceOnTestEngine extends TaskRestServiceImpl {
    TaskRestServiceOnTestEngine(ObjectMapper mapper) {
      super(null, mapper);
    }

    @Override
    protected ProcessEngine getProcessEngine() {
      return engine;
    }
  }

  static class FilterRestServiceOnTestEngine extends FilterRestServiceImpl {
    FilterRestServiceOnTestEngine(ObjectMapper mapper) {
      super(null, mapper);
    }

    @Override
    protected ProcessEngine getProcessEngine() {
      return engine;
    }
  }

  /** The /filter/{id} sub-resource. */
  static class FilterResourceOnTestEngine extends FilterResourceImpl {
    FilterResourceOnTestEngine(ObjectMapper mapper, String filterId) {
      super(null, mapper, filterId, "");
    }

    @Override
    protected ProcessEngine getProcessEngine() {
      return engine;
    }
  }

  static ProcessEngine engine;
  static ProcessEngineConfigurationImpl config;
  static ObjectMapper mapper;

  @BeforeAll
  static void startEngine() {
    config = (ProcessEngineConfigurationImpl) new StandaloneInMemProcessEngineConfiguration()
        .setJdbcUrl("jdbc:h2:mem:TaskOrQueriesExpressionValidationTest;DB_CLOSE_DELAY=-1")
        .setDatabaseSchemaUpdate("create-drop")
        .setJobExecutorActivate(false)
        .setProcessEngineName("TaskOrQueriesExpressionValidationTest");
    config.setDbMetricsReporterActivate(false);
    engine = config.buildProcessEngine();
    mapper = JacksonConfigurator.configureObjectMapper();
  }

  @AfterAll
  static void stopEngine() {
    engine.close();
  }

  @BeforeEach
  void setUp() {
    Mocks.register("evaluationMarker", new EvaluationMarker());
    EvaluationMarker.HITS.set(0);
    // the shipped defaults
    config.setEnableExpressionsInAdhocQueries(false);
    config.setEnableExpressionsInStoredQueries(true);
    config.setEnableFilterExpressionWhitelist(true);
  }

  @AfterEach
  void tearDown() {
    for (Filter filter : engine.getFilterService().createFilterQuery().list()) {
      engine.getFilterService().deleteFilter(filter.getId());
    }
    Mocks.reset();
  }

  @Test
  void shouldShipWithTheExpectedDefaults() {
    StandaloneInMemProcessEngineConfiguration defaults = new StandaloneInMemProcessEngineConfiguration();
    assertThat(defaults.isEnableExpressionsInAdhocQueries()).isFalse();
    assertThat(defaults.isEnableExpressionsInStoredQueries()).isTrue();
    assertThat(defaults.isEnableFilterExpressionWhitelist()).isTrue();
  }

  @Test
  void shouldRejectExpressionInOrQueriesOfTaskQuery() throws Exception {
    TaskQueryDto dto = mapper.readValue(OR_QUERIES_WITH_MARKER, TaskQueryDto.class);
    assertThat(dto.getOrQueries()).hasSize(1);

    TaskRestServiceOnTestEngine rest = new TaskRestServiceOnTestEngine(mapper);

    assertThatThrownBy(() -> rest.queryTasks(dto, null, null))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");
    assertThatThrownBy(() -> rest.queryTasks(dto, 0, 10))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");
    assertThatThrownBy(() -> rest.queryTasksCount(dto))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");

    assertNotEvaluated();
  }

  @Test
  void shouldRejectTopLevelExpressionOfTaskQuery() throws Exception {
    TaskQueryDto dto = mapper.readValue("{\"dueAfterExpression\":\"${evaluationMarker.hit()}\"}", TaskQueryDto.class);

    assertThatThrownBy(() -> new TaskRestServiceOnTestEngine(mapper).queryTasks(dto, null, null))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");
    assertNotEvaluated();
  }

  @Test
  void shouldRejectReflectionExpressionInOrQueries() throws Exception {
    TaskQueryDto dto = mapper.readValue(
        "{\"orQueries\":[{\"assigneeExpression\":\"${''.getClass().getName()}\"}]}", TaskQueryDto.class);

    assertThatThrownBy(() -> new TaskRestServiceOnTestEngine(mapper).queryTasks(dto, null, null))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");
  }

  @Test
  void shouldApplyAllowListInOrQueriesWhenAdhocExpressionsAreEnabled() throws Exception {
    config.setEnableExpressionsInAdhocQueries(true);
    TaskQueryDto dto = mapper.readValue(
        "{\"orQueries\":[{\"name\":\"x\"},{\"assigneeExpression\":\"${evaluationMarker.hit()}\"}]}", TaskQueryDto.class);

    assertThatThrownBy(() -> new TaskRestServiceOnTestEngine(mapper).queryTasks(dto, null, null))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("is not allowed in task query criteria");
    assertNotEvaluated();
  }

  /** POST /filter/create: an expression in an or() branch is rejected like a top-level one. */
  @Test
  void shouldRejectFilterWithExpressionInOrQueriesOnCreate() throws Exception {
    FilterDto filterDto = mapper.readValue("{\"resourceType\":\"Task\",\"name\":\"aFilterName\","
        + "\"query\":{\"orQueries\":[{\"name\":\"x\"},{\"assigneeExpression\":\"${evaluationMarker.hit()}\"}]}}",
        FilterDto.class);

    assertThatThrownBy(() -> new FilterRestServiceOnTestEngine(mapper).createFilter(filterDto))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("is not allowed in task query criteria");
    assertThat(engine.getFilterService().createFilterQuery().filterName("aFilterName").count()).isZero();
    assertNotEvaluated();
  }

  @Test
  void shouldCreateFilterWithAllowListedExpressionInOrQueries() throws Exception {
    FilterDto filterDto = mapper.readValue("{\"resourceType\":\"Task\",\"name\":\"aFilterName\","
        + "\"query\":{\"orQueries\":[{\"name\":\"x\",\"assigneeExpression\":\"${currentUser()}\"}]}}",
        FilterDto.class);

    FilterDto created = new FilterRestServiceOnTestEngine(mapper).createFilter(filterDto);

    assertThat(created.getId()).isNotNull();
    assertThat(countAsDemoWithOneTaskAssignedToDemo(created.getId())).isEqualTo(1);
  }

  /** PUT /filter/{id}: an expression in an or() branch is rejected on update as well. */
  @Test
  void shouldRejectFilterUpdateWithExpressionInOrQueries() throws Exception {
    Filter filter = engine.getFilterService().newTaskFilter("aFilterName")
        .setQuery(engine.getTaskService().createTaskQuery().taskName("x"));
    engine.getFilterService().saveFilter(filter);

    FilterDto update = mapper.readValue("{\"resourceType\":\"Task\",\"name\":\"aNewFilterName\","
        + "\"query\":{\"orQueries\":[{\"name\":\"x\"},{\"assigneeExpression\":\"${evaluationMarker.hit()}\"}]}}",
        FilterDto.class);

    assertThatThrownBy(() -> new FilterResourceOnTestEngine(mapper, filter.getId()).updateFilter(update))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("is not allowed in task query criteria");

    // the stored filter is unchanged
    Filter storedFilter = engine.getFilterService().getFilter(filter.getId());
    TaskQueryImpl storedQuery = storedFilter.getQuery();
    assertThat(storedFilter.getName()).isEqualTo("aFilterName");
    assertThat(storedQuery.getQueries()).hasSize(1);
    assertThat(storedQuery.getExpressions()).isEmpty();
    assertNotEvaluated();
  }

  @Test
  void shouldUpdateFilterWithAllowListedExpressionInOrQueries() throws Exception {
    Filter filter = engine.getFilterService().newTaskFilter("aFilterName")
        .setQuery(engine.getTaskService().createTaskQuery().taskName("x"));
    engine.getFilterService().saveFilter(filter);

    FilterDto update = mapper.readValue("{\"resourceType\":\"Task\",\"name\":\"aFilterName\","
        + "\"query\":{\"orQueries\":[{\"name\":\"x\",\"assigneeExpression\":\"${currentUser()}\"}]}}",
        FilterDto.class);

    new FilterResourceOnTestEngine(mapper, filter.getId()).updateFilter(update);

    TaskQueryImpl storedQuery = engine.getFilterService().getFilter(filter.getId()).getQuery();
    assertThat(storedQuery.getQueries()).hasSize(2);
    assertThat(countAsDemoWithOneTaskAssignedToDemo(filter.getId())).isEqualTo(1);
  }

  /** POST /filter/{id}/list and /count with orQueries in the extending query. */
  @Test
  void shouldRejectFilterExtendedByExpressionInOrQueries() {
    Filter filter = engine.getFilterService().newTaskFilter("aFilterName")
        .setQuery(engine.getTaskService().createTaskQuery().taskName("x"));
    engine.getFilterService().saveFilter(filter);
    FilterResourceOnTestEngine resource = new FilterResourceOnTestEngine(mapper, filter.getId());

    assertThatThrownBy(() -> resource.queryJsonList(OR_QUERIES_WITH_MARKER, null, null))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");
    assertThatThrownBy(() -> resource.queryCount(OR_QUERIES_WITH_MARKER))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("Expressions are forbidden in adhoc queries");
    assertNotEvaluated();
  }

  /** GET /filter/{id}/list and /count of a filter stored before or() branches were checked on save. */
  @Test
  void shouldRejectAlreadyStoredFilterWithExpressionInOrQueriesOnExecution() {
    FilterEntity filter = (FilterEntity) engine.getFilterService().newTaskFilter("aFilterName")
        .setQuery(engine.getTaskService().createTaskQuery()
            .or().taskName("x").dueAfterExpression("${evaluationMarker.hit()}").endOr());
    config.getCommandExecutorTxRequired().execute(commandContext -> {
      commandContext.getDbEntityManager().insert(filter);
      return null;
    });
    FilterResourceOnTestEngine resource = new FilterResourceOnTestEngine(mapper, filter.getId());

    assertThatThrownBy(() -> resource.executeJsonList(null, null))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("is not allowed in task query criteria");
    assertThatThrownBy(() -> resource.queryCount(null))
        .isInstanceOf(BadUserRequestException.class)
        .hasMessageContaining("is not allowed in task query criteria");
    assertNotEvaluated();
  }

  /** Control: with both query protections switched off the same body is evaluated. */
  @Test
  void shouldEvaluateExpressionInOrQueriesWhenProtectionIsSwitchedOff() throws Exception {
    config.setEnableExpressionsInAdhocQueries(true);
    config.setEnableFilterExpressionWhitelist(false);
    TaskQueryDto dto = mapper.readValue(OR_QUERIES_WITH_MARKER, TaskQueryDto.class);

    new TaskRestServiceOnTestEngine(mapper).queryTasks(dto, null, null);

    assertThat(EvaluationMarker.HITS.get()).isEqualTo(1);
  }

  /** Counts the filter as user demo while exactly one task, assigned to demo, exists. */
  protected long countAsDemoWithOneTaskAssignedToDemo(String filterId) {
    Task task = engine.getTaskService().newTask();
    task.setAssignee("demo");
    engine.getTaskService().saveTask(task);
    engine.getIdentityService().setAuthenticatedUserId("demo");
    try {
      return engine.getFilterService().count(filterId);
    } finally {
      engine.getIdentityService().clearAuthentication();
      engine.getTaskService().deleteTask(task.getId(), true);
    }
  }

  protected void assertNotEvaluated() {
    assertThat(EvaluationMarker.HITS.get()).as("expression was evaluated").isZero();
  }
}
