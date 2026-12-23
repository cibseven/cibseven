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
package org.cibseven.bpm.engine.impl.batch;

import org.cibseven.bpm.engine.impl.util.ImmutablePair;

/**
 * Maps the id of a batch element (left: deployment id, right: element id) and
 * additionally carries the tenant id of the element. The tenant id is
 * informational, it is not part of {@link #equals(Object)}.
 */
public class DeploymentIdMapping extends ImmutablePair<String, String> {

  private static final long serialVersionUID = 1L;

  protected final String tenantId;

  public DeploymentIdMapping(String deploymentId, String elementId, String tenantId) {
    super(deploymentId, elementId);
    this.tenantId = tenantId;
  }

  /**
   * @return the tenant id of the element itself, which can differ from the
   *         tenant id of its deployment (see <code>TenantIdProvider</code>)
   */
  public String getTenantId() {
    return tenantId;
  }

}
