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
package org.cibseven.bpm.engine.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Validator handling of {@link TaskQueryImpl} that needs no process engine.
 */
public class TaskQueryImplValidatorTest {

  /** Distinguishable validators; identity hash codes make a HashSet order them at random. */
  static class NamedValidator implements Validator<AbstractQuery<?, ?>> {
    final String name;

    NamedValidator(String name) {
      this.name = name;
    }

    @Override
    public void validate(AbstractQuery<?, ?> query) {
    }

    @Override
    public String toString() {
      return name;
    }
  }

  @Test
  public void shouldKeepValidatorOrderWhenExtending() {
    // given
    TaskQueryImpl query = new TaskQueryImpl();
    List<Validator<AbstractQuery<?, ?>>> expectedOrder = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      NamedValidator validator = new NamedValidator("validator" + i);
      query.addValidator(validator);
      expectedOrder.add(validator);
    }

    // when
    TaskQueryImpl extendedQuery = (TaskQueryImpl) query.extend(new TaskQueryImpl());

    // then: the order decides which message a caller sees when several validators reject
    assertThat(new ArrayList<>(extendedQuery.validators)).containsExactlyElementsOf(expectedOrder);
  }

  @Test
  public void shouldPassValidatorsToOrBranchesInOrder() {
    // given
    TaskQueryImpl query = new TaskQueryImpl();
    TaskQueryImpl branch = new TaskQueryImpl();
    branch.setOrQueryActive();
    query.addOrQuery(branch);
    List<Validator<AbstractQuery<?, ?>>> expectedOrder = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      NamedValidator validator = new NamedValidator("validator" + i);
      query.addValidator(validator);
      expectedOrder.add(validator);
    }

    // then
    assertThat(new ArrayList<>(query.validators)).containsExactlyElementsOf(expectedOrder);
    assertThat(new ArrayList<>(branch.validators)).containsExactlyElementsOf(expectedOrder);
  }
}
