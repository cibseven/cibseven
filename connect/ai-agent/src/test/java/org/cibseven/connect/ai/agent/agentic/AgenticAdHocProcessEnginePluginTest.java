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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.impl.cfg.AbstractProcessEnginePlugin;
import org.cibseven.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.cibseven.bpm.engine.impl.cfg.ProcessEnginePlugin;
import org.cibseven.bpm.engine.impl.interceptor.Command;
import org.cibseven.bpm.engine.impl.interceptor.CommandExecutor;
import org.cibseven.bpm.engine.impl.interceptor.CommandInterceptor;
import org.cibseven.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.cibseven.connect.plugin.impl.ConnectProcessEnginePlugin;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * The engine says at start when it lacks the function {@code toolParameter} (CIB7-2136), which
 * the connect plugin registers: an older connect plugin beside this connector would otherwise
 * show up only as a bare parse error at deployment.
 */
public class AgenticAdHocProcessEnginePluginTest {

  /** This plugin without the connect plugin's registration, as beside an older connect plugin. */
  @Test
  public void anEngineWithoutTheFunctionSaysSoAtStart() {
    ListAppender<ILoggingEvent> log = errorsDuring(
        new AgenticAdHocProcessEnginePlugin(), "agentic-plugin-without-function");

    assertThat(log.list).anySatisfy(event -> {
      assertThat(event.getLevel()).isEqualTo(Level.ERROR);
      assertThat(event.getFormattedMessage())
          .contains("'toolParameter' is not registered")
          .contains("ConnectProcessEnginePlugin");
    });
  }

  /**
   * Through the connect plugin, as in every distribution, the function is there. The plugin ran,
   * found by the connect plugin: without it nothing would check, and nothing would be said.
   */
  @Test
  public void anEngineThroughTheConnectPluginSaysNothing() {
    StandaloneInMemProcessEngineConfiguration configuration =
        configuration(new ConnectProcessEnginePlugin(), "agentic-plugin-through-connect");
    ListAppender<ILoggingEvent> log = errorsDuring(configuration);

    assertThat(configuration.getCustomPostBPMNParseListeners())
        .as("its parse listener, added before the engine's init")
        .hasAtLeastOneElementOfType(AgenticAdHocParseListener.class);
    assertThat(configuration.getFailedJobCommandFactory())
        .as("its retry of a failed turn, set after the engine's init")
        .isInstanceOf(AgenticTurnFailedJobCommandFactory.class);
    assertThat(log.list).noneMatch(event -> event.getLevel() == Level.ERROR);
  }

  /**
   * Interceptor lists set before, which take no additions and are one list for both chains: the
   * engine starts, and each chain has its own command start, once (CIB7-2438).
   */
  @Test
  public void anEngineWithFixedInterceptorListsStartsWithOneCommandStartPerChain() {
    StandaloneInMemProcessEngineConfiguration configuration =
        configuration(new ConnectProcessEnginePlugin(), "agentic-plugin-fixed-lists");
    List<CommandInterceptor> fixed = Collections.emptyList();
    configuration.setCustomPostCommandInterceptorsTxRequired(fixed);
    configuration.setCustomPostCommandInterceptorsTxRequiresNew(fixed);
    ListAppender<ILoggingEvent> log = errorsDuring(configuration);

    List<CommandInterceptor> required = configuration.getCommandInterceptorsTxRequired();
    List<CommandInterceptor> requiresNew = configuration.getCommandInterceptorsTxRequiresNew();
    assertThat(required).filteredOn(AgenticCommandStart.class::isInstance).hasSize(1);
    assertThat(requiresNew).filteredOn(AgenticCommandStart.class::isInstance).hasSize(1);
    assertThat(required.stream().filter(AgenticCommandStart.class::isInstance).findFirst().get())
        .isNotSameAs(requiresNew.stream().filter(AgenticCommandStart.class::isInstance)
            .findFirst().get());
    assertThat(log.list).noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN));
  }

  /** Every command start already in a list is replaced: one left would sit in both chains. */
  @Test
  public void everyCommandStartInAListIsReplaced() {
    AgenticCommandStart first = new AgenticCommandStart();
    AgenticCommandStart second = new AgenticCommandStart();
    List<CommandInterceptor> both = Arrays.<CommandInterceptor>asList(first, second);

    List<CommandInterceptor> chain = AgenticAdHocProcessEnginePlugin.withCommandStart(both);

    assertThat(chain).singleElement().isInstanceOf(AgenticCommandStart.class)
        .isNotSameAs(first).isNotSameAs(second);
  }

  /**
   * A plugin after this one that replaces the interceptor lists: the engine says so at start,
   * since BPMN errors are then attributed less precisely (CIB7-2438).
   */
  @Test
  public void anEngineWhoseCommandStartALaterPluginDroppedSaysSo() {
    StandaloneInMemProcessEngineConfiguration configuration =
        configuration(new ConnectProcessEnginePlugin(), "agentic-plugin-dropped-start");
    configuration.setProcessEnginePlugins(Arrays.<ProcessEnginePlugin>asList(
        new ConnectProcessEnginePlugin(), new AbstractProcessEnginePlugin() {
          @Override
          public void preInit(ProcessEngineConfigurationImpl c) {
            c.setCustomPostCommandInterceptorsTxRequired(new ArrayList<CommandInterceptor>());
          }
        }));
    ListAppender<ILoggingEvent> log = errorsDuring(configuration);

    assertThat(log.list).anySatisfy(event -> {
      assertThat(event.getLevel()).isEqualTo(Level.WARN);
      assertThat(event.getFormattedMessage()).contains("without AgenticCommandStart")
          .contains("by a task listener or a signalled delegate, may be lost or put on the wrong")
          .contains("add a new " + AgenticCommandStart.class.getName());
    });
  }

  /**
   * A command executor of its own, set on the configuration: the engine builds the lists but not
   * the chain, so the command start cannot be found and the engine says so (CIB7-2438).
   */
  @Test
  public void anEngineWithACommandExecutorOfItsOwnSaysSo() {
    StandaloneInMemProcessEngineConfiguration configuration =
        configuration(new ConnectProcessEnginePlugin(), "agentic-plugin-own-executor");
    configuration.setProcessEnginePlugins(Arrays.<ProcessEnginePlugin>asList(
        new ConnectProcessEnginePlugin(), new AbstractProcessEnginePlugin() {
          @Override
          public void preInit(ProcessEngineConfigurationImpl c) {
            c.setCommandExecutorTxRequired(new OwnCommandExecutor(c, true));
            c.setCommandExecutorTxRequiresNew(new OwnCommandExecutor(c, false));
          }
        }));
    ListAppender<ILoggingEvent> log = errorsDuring(configuration);

    assertThat(log.list).anySatisfy(event -> {
      assertThat(event.getLevel()).isEqualTo(Level.WARN);
      assertThat(event.getFormattedMessage())
          .contains("without AgenticCommandStart, or with a command executor in which it cannot"
              + " be found");
    });
  }

  /** The chain is followed to the command start; one that cannot be followed has none. */
  @Test
  public void theCommandStartIsLookedForAlongTheChain() {
    CommandInterceptor first = new CommandInterceptor() {
      @Override
      public <T> T execute(Command<T> command) {
        return next.execute(command);
      }
    };
    first.setNext(new AgenticCommandStart());
    assertThat(AgenticAdHocProcessEnginePlugin.runsCommandStart(first)).isTrue();

    first.setNext(first);
    assertThat(AgenticAdHocProcessEnginePlugin.runsCommandStart(first))
        .as("a loop ends the walk").isFalse();
    assertThat(AgenticAdHocProcessEnginePlugin.runsCommandStart(null)).isFalse();
  }

  /** Runs commands through the configured lists, linked only when first used. */
  protected static class OwnCommandExecutor implements CommandExecutor {
    private final ProcessEngineConfigurationImpl configuration;
    private final boolean required;
    private CommandExecutor chain;

    OwnCommandExecutor(ProcessEngineConfigurationImpl configuration, boolean required) {
      this.configuration = configuration;
      this.required = required;
    }

    @Override
    public synchronized <T> T execute(Command<T> command) {
      if (chain == null) {
        List<CommandInterceptor> interceptors = required
            ? configuration.getCommandInterceptorsTxRequired()
            : configuration.getCommandInterceptorsTxRequiresNew();
        for (int i = 0; i < interceptors.size() - 1; i++) {
          interceptors.get(i).setNext(interceptors.get(i + 1));
        }
        chain = interceptors.get(0);
      }
      return chain.execute(command);
    }
  }

  /** What this plugin logs while an engine with the given plugin is built. */
  protected static ListAppender<ILoggingEvent> errorsDuring(ProcessEnginePlugin plugin,
      String name) {
    return errorsDuring(configuration(plugin, name));
  }

  protected static StandaloneInMemProcessEngineConfiguration configuration(
      ProcessEnginePlugin plugin, String name) {
    StandaloneInMemProcessEngineConfiguration configuration =
        new StandaloneInMemProcessEngineConfiguration();
    configuration.setProcessEngineName(name);
    configuration.setJdbcUrl("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1");
    configuration.setJobExecutorActivate(false);
    configuration.setProcessEnginePlugins(Collections.singletonList(plugin));
    return configuration;
  }

  /** What this plugin logs while an engine of the configuration is built. */
  protected static ListAppender<ILoggingEvent> errorsDuring(
      StandaloneInMemProcessEngineConfiguration configuration) {
    Logger logger = (Logger) LoggerFactory.getLogger(AgenticAdHocProcessEnginePlugin.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);
    ProcessEngine engine = null;
    try {
      engine = configuration.buildProcessEngine();
    } finally {
      logger.detachAppender(appender);
      if (engine != null) {
        engine.close();
      }
    }
    return appender;
  }
}
