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
package org.cibseven.bpm.engine.cdi.test.impl.el;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.lang.reflect.Proxy;

import jakarta.el.ELContext;
import jakarta.enterprise.inject.spi.BeanManager;

import org.cibseven.bpm.engine.cdi.impl.el.CdiResolver;
import org.cibseven.bpm.engine.cdi.impl.util.BeanManagerLookup;
import org.cibseven.bpm.engine.impl.el.ProcessEngineElContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link CdiResolver} does not depend on {@link BeanManager#getELResolver()}, which Quarkus ArC
 * does not implement (CIB7-3041). The bean manager of these tests throws
 * {@link UnsupportedOperationException} there, as ArC does, and fails on any other call.
 */
public class CdiResolverTest {

  protected BeanManager previousBeanManager;
  protected CdiResolver resolver;
  protected ELContext context;

  @BeforeEach
  public void setUp() {
    previousBeanManager = BeanManagerLookup.localInstance;
    BeanManagerLookup.localInstance = (BeanManager) Proxy.newProxyInstance(
        BeanManager.class.getClassLoader(),
        new Class<?>[] { BeanManager.class },
        (proxy, method, args) -> {
          switch (method.getName()) {
            case "getELResolver":
              throw new UnsupportedOperationException();
            case "toString":
              return "BeanManager without ELResolver";
            case "hashCode":
              return System.identityHashCode(proxy);
            case "equals":
              return proxy == args[0];
            default:
              throw new AssertionError("unexpected call of BeanManager#" + method.getName());
          }
        });

    resolver = new CdiResolver();
    context = new ProcessEngineElContext(null, resolver);
  }

  @AfterEach
  public void tearDown() {
    BeanManagerLookup.localInstance = previousBeanManager;
  }

  @Test
  public void shouldNotResolveMethodInvocation() {
    assertThatCode(() -> {
      Object result = resolver.invoke(context, "a base", "length", new Class<?>[0], new Object[0]);
      assertThat(result).isNull();
    }).doesNotThrowAnyException();

    assertThat(context.isPropertyResolved()).isFalse();
  }

  @Test
  public void shouldNotResolveType() {
    assertThatCode(() -> assertThat(resolver.getType(context, "a base", "property")).isNull())
        .doesNotThrowAnyException();

    assertThat(context.isPropertyResolved()).isFalse();
  }

  @Test
  public void shouldNotResolveCommonPropertyType() {
    assertThatCode(() -> assertThat(resolver.getCommonPropertyType(context, "a base")).isNull())
        .doesNotThrowAnyException();

    assertThat(context.isPropertyResolved()).isFalse();
  }

  @Test
  public void shouldNotResolveReadOnly() {
    assertThatCode(() -> assertThat(resolver.isReadOnly(context, "a base", "property")).isFalse())
        .doesNotThrowAnyException();

    assertThat(context.isPropertyResolved()).isFalse();
  }

  @Test
  public void shouldNotResolveSetValue() {
    assertThatCode(() -> resolver.setValue(context, "a base", "property", "a value"))
        .doesNotThrowAnyException();

    assertThat(context.isPropertyResolved()).isFalse();
  }

}
