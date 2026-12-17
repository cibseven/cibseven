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
package org.cibseven.bpm.engine.cdi.impl.el;

import jakarta.el.ELContext;
import jakarta.el.ELResolver;
import jakarta.enterprise.inject.spi.BeanManager;
import org.cibseven.bpm.engine.cdi.impl.util.BeanManagerLookup;
import org.cibseven.bpm.engine.cdi.impl.util.ProgrammaticBeanLookup;


/**
 * Resolves CDI beans by name for the first member of an expression, e.g. the bean in
 * {@code ${bean.method()}}. Everything else is left to the other resolvers of the composite
 * resolver: the resolver of {@link BeanManager#getELResolver()} resolves nothing beyond bean
 * names in Weld and OpenWebBeans, and Quarkus ArC does not implement that method (CIB7-3041).
 *
 * @author Daniel Meyer
 */
public class CdiResolver extends ELResolver {

  protected BeanManager getBeanManager() {
    return BeanManagerLookup.getBeanManager();
  }

  @Override
  public Class< ? > getCommonPropertyType(ELContext context, Object base) {
    return null;
  }

  @Override
  public Class< ? > getType(ELContext context, Object base, Object property) {
    return null;
  }

  @Override
  public Object getValue(ELContext context, Object base, Object property) {
    //we need to resolve a bean only for the first "member" of expression, e.g. bean.property1.property2
    if (base == null) {
      Object result = ProgrammaticBeanLookup.lookup(property.toString(), getBeanManager());
      if (result != null) {
        context.setPropertyResolved(true);
      }
      return result;
    } else {
      return null;
    }
  }

  @Override
  public boolean isReadOnly(ELContext context, Object base, Object property) {
    return false;
  }

  @Override
  public void setValue(ELContext context, Object base, Object property, Object value) {
    // not resolved here, same as in Weld and OpenWebBeans
  }

  @Override
  public Object invoke(ELContext context, Object base, Object method, java.lang.Class< ? >[] paramTypes, Object[] params) {
    // not resolved here; JuelBeanELResolver performs the call
    return null;
  }

  /**
   * @deprecated no longer used by this class; Quarkus ArC does not implement
   *             {@link BeanManager#getELResolver()} and CDI 4.1 deprecates it for removal.
   */
  @Deprecated(forRemoval = true)
  @SuppressWarnings("removal")
  protected jakarta.el.ELResolver getWrappedResolver() {
    BeanManager beanManager = getBeanManager();
    jakarta.el.ELResolver resolver = beanManager.getELResolver();
    return resolver;
  }

  /** @deprecated no longer used by this class, see {@link #getWrappedResolver()}. */
  @Deprecated(forRemoval = true)
  protected jakarta.el.ELContext wrapContext(ELContext context) {
    return new ElContextDelegate(context, getWrappedResolver());
  }

}
