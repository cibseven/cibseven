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

import java.lang.reflect.Field;
import java.util.function.Function;

import org.cibseven.connect.ai.agent.AgentConnectorConstants;

/**
 * Shields a test from the server defaults of the machine it runs on: the default model and
 * default reasoning effort, as system properties or environment variables, and
 * {@code OPENAI_BASE_URL}. {@link #isolate()} saves the current state and clears it;
 * {@link #restore()} puts back exactly what was there before.
 */
final class ServerDefaultsIsolation {

  private static final String[] PROPERTIES = {
      AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY,
      AgentConnectorConstants.DEFAULT_MODEL_PROPERTY };

  private final String[] previousProperties = new String[PROPERTIES.length];
  private final Function<String, String> previousConstantsEnv;
  private final Function<String, String> previousSettingsEnv;

  private ServerDefaultsIsolation() {
    for (int i = 0; i < PROPERTIES.length; i++) {
      previousProperties[i] = System.getProperty(PROPERTIES[i]);
    }
    previousConstantsEnv = constantsEnvReader();
    previousSettingsEnv = ConnectorSettings.ENV_READER;
  }

  /** Saves the current state, then clears the properties and hides the environment. */
  static ServerDefaultsIsolation isolate() {
    ServerDefaultsIsolation isolation = new ServerDefaultsIsolation();
    for (String property : PROPERTIES) {
      System.clearProperty(property);
    }
    setConstantsEnvReader(name -> null);
    ConnectorSettings.ENV_READER = name -> null;
    return isolation;
  }

  /** Puts back the properties and environment readers saved by {@link #isolate()}. */
  void restore() {
    for (int i = 0; i < PROPERTIES.length; i++) {
      if (previousProperties[i] == null) {
        System.clearProperty(PROPERTIES[i]);
      } else {
        System.setProperty(PROPERTIES[i], previousProperties[i]);
      }
    }
    setConstantsEnvReader(previousConstantsEnv);
    ConnectorSettings.ENV_READER = previousSettingsEnv;
  }

  /** Replaces {@code AgentConnectorConstants.ENV_READER}, package-private in another package. */
  static void setConstantsEnvReader(Function<String, String> reader) {
    try {
      constantsEnvField().set(null, reader);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  @SuppressWarnings("unchecked")
  private static Function<String, String> constantsEnvReader() {
    try {
      return (Function<String, String>) constantsEnvField().get(null);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Field constantsEnvField() throws NoSuchFieldException {
    Field field = AgentConnectorConstants.class.getDeclaredField("ENV_READER");
    field.setAccessible(true);
    return field;
  }
}
