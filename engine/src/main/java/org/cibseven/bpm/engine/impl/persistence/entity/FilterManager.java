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
package org.cibseven.bpm.engine.impl.persistence.entity;

import static org.cibseven.bpm.engine.authorization.Authorization.ANY;
import static org.cibseven.bpm.engine.authorization.Permissions.CREATE;
import static org.cibseven.bpm.engine.authorization.Permissions.DELETE;
import static org.cibseven.bpm.engine.authorization.Permissions.READ;
import static org.cibseven.bpm.engine.authorization.Permissions.UPDATE;
import static org.cibseven.bpm.engine.authorization.Resources.FILTER;
import static org.cibseven.bpm.engine.impl.util.EnsureUtil.ensureNotNull;

import java.util.List;

import org.cibseven.bpm.engine.filter.Filter;
import org.cibseven.bpm.engine.impl.AbstractQuery;
import org.cibseven.bpm.engine.impl.ExpressionWhitelistValidator;
import org.cibseven.bpm.engine.impl.QueryValidators.StoredQueryValidator;
import org.cibseven.bpm.engine.impl.TaskQueryImpl;
import org.cibseven.bpm.engine.impl.Validator;
import org.cibseven.bpm.engine.impl.filter.FilterQueryImpl;
import org.cibseven.bpm.engine.impl.persistence.AbstractManager;

/**
 * @author Sebastian Menski
 */
public class FilterManager extends AbstractManager {

  public Filter createNewFilter(String resourceType) {
    checkAuthorization(CREATE, FILTER, ANY);
    return new FilterEntity(resourceType);
  }

  public Filter insertOrUpdateFilter(Filter filter) {

    AbstractQuery<?, ?> query = filter.getQuery();
    validateStoredQuery(query, StoredQueryValidator.get());
    // reject expressions that resolve arbitrary functions/beans, not just the on/off toggle above
    validateStoredQuery(query, ExpressionWhitelistValidator.get());

    if (filter.getId() == null) {
      checkAuthorization(CREATE, FILTER, ANY);
      getDbEntityManager().insert((FilterEntity) filter);
      createDefaultAuthorizations(filter);
    }
    else {
      checkAuthorization(UPDATE, FILTER, filter.getId());
      getDbEntityManager().merge((FilterEntity) filter);
    }

    return filter;
  }

  protected void validateStoredQuery(AbstractQuery<?, ?> query, Validator<AbstractQuery<?, ?>> validator) {
    query.validate(validator);
    // An or() branch set as the filter's query is stored together with all or() branches of its
    // root (see JsonTaskQueryConverter), so check them as well (CIB7-2968).
    if (query instanceof TaskQueryImpl && ((TaskQueryImpl) query).isOrQueryActive()) {
      for (TaskQueryImpl branch : ((TaskQueryImpl) query).getQueries()) {
        if (branch != null && branch.isOrQueryActive()) {
          validator.validate(branch);
        }
      }
    }
  }

  public void deleteFilter(String filterId) {
    checkAuthorization(DELETE, FILTER, filterId);

    FilterEntity filter = findFilterByIdInternal(filterId);
    ensureNotNull("No filter found for filter id '" + filterId + "'", "filter", filter);

    // delete all authorizations for this filter id
    deleteAuthorizations(FILTER, filterId);
    // delete the filter itself
    getDbEntityManager().delete(filter);
  }

  public FilterEntity findFilterById(String filterId) {
    ensureNotNull("Invalid filter id", "filterId", filterId);
    checkAuthorization(READ, FILTER, filterId);
    return findFilterByIdInternal(filterId);
  }

  protected FilterEntity findFilterByIdInternal(String filterId) {
    return getDbEntityManager().selectById(FilterEntity.class, filterId);
  }

  @SuppressWarnings("unchecked")
  public List<Filter> findFiltersByQueryCriteria(FilterQueryImpl filterQuery) {
    configureQuery(filterQuery, FILTER);
    return getDbEntityManager().selectList("selectFilterByQueryCriteria", filterQuery);
  }

  public long findFilterCountByQueryCriteria(FilterQueryImpl filterQuery) {
    configureQuery(filterQuery, FILTER);
    return (Long) getDbEntityManager().selectOne("selectFilterCountByQueryCriteria", filterQuery);
  }

  // authorization utils /////////////////////////////////

  protected void createDefaultAuthorizations(Filter filter) {
    if(isAuthorizationEnabled()) {
      saveDefaultAuthorizations(getResourceAuthorizationProvider().newFilter(filter));
    }
  }
}
