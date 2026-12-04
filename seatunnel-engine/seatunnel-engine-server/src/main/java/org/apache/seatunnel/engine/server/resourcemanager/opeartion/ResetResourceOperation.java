/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.seatunnel.engine.server.resourcemanager.opeartion;

import org.apache.seatunnel.engine.server.SeaTunnelServer;
import org.apache.seatunnel.engine.server.serializable.ResourceDataSerializerHook;

import com.hazelcast.nio.ObjectDataInput;
import com.hazelcast.nio.ObjectDataOutput;
import com.hazelcast.nio.serialization.IdentifiedDataSerializable;
import com.hazelcast.spi.impl.operationservice.Operation;

import java.io.EOFException;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Tells a worker to reconcile its slot table with the master's view after a master failover.
 *
 * <p>The operation no longer wipes the worker's slot table. It carries the ids of the jobs the
 * master considers live, and the worker uses that view (plus its own running task contexts) to
 * recycle only assignments whose owner job is gone. An assignment owned by a live job is left
 * untouched so the restored master can keep using it.
 */
public class ResetResourceOperation extends Operation implements IdentifiedDataSerializable {

    /**
     * Job ids the sending master still tracks as non-terminal.
     *
     * <p>{@code null} means the sender did not provide a view (an older master, or the collection
     * failed). The worker then keeps every assignment: a missed reclamation is recoverable, while
     * dropping a live assignment kills a running job.
     */
    private Set<Long> liveJobIds;

    public ResetResourceOperation() {}

    public ResetResourceOperation(Set<Long> liveJobIds) {
        this.liveJobIds = liveJobIds;
    }

    public Set<Long> getLiveJobIds() {
        return liveJobIds == null ? null : Collections.unmodifiableSet(liveJobIds);
    }

    @Override
    public void run() throws Exception {
        SeaTunnelServer server = getService();
        server.getSlotService().reset(liveJobIds);
    }

    @Override
    public String getServiceName() {
        return SeaTunnelServer.SERVICE_NAME;
    }

    @Override
    public int getFactoryId() {
        return ResourceDataSerializerHook.FACTORY_ID;
    }

    @Override
    public int getClassId() {
        return ResourceDataSerializerHook.RESET_RESOURCE_TYPE;
    }

    @Override
    protected void writeInternal(ObjectDataOutput out) throws IOException {
        super.writeInternal(out);
        // An absent view is a distinct state from an empty one: absent means "keep everything",
        // empty means "every assignment is reclaimable".
        out.writeBoolean(liveJobIds != null);
        if (liveJobIds == null) {
            return;
        }
        out.writeInt(liveJobIds.size());
        for (Long jobId : liveJobIds) {
            out.writeLong(jobId);
        }
    }

    @Override
    protected void readInternal(ObjectDataInput in) throws IOException {
        super.readInternal(in);
        // Older masters send this operation with no extension after the base fields. Treat that
        // as "no view" and keep every assignment instead of failing the read.
        boolean hasView;
        try {
            hasView = in.readBoolean();
        } catch (EOFException e) {
            liveJobIds = null;
            return;
        }
        if (!hasView) {
            liveJobIds = null;
            return;
        }
        int size = in.readInt();
        Set<Long> ids = new HashSet<>(Math.max(16, size * 2));
        for (int i = 0; i < size; i++) {
            ids.add(in.readLong());
        }
        liveJobIds = ids;
    }
}
