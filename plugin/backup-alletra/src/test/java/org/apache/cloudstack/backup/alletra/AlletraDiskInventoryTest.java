// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// with the License.  You may obtain a copy of the License at
//
//   http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.
package org.apache.cloudstack.backup.alletra;

import java.util.Arrays;

import org.junit.Assert;
import org.junit.Test;

import com.cloud.storage.Volume;
import com.cloud.utils.exception.CloudRuntimeException;

public class AlletraDiskInventoryTest {

    private AlletraDiskInventory.Disk disk(String uuid, Volume.Type type, String provider, String url, String vv) {
        return new AlletraDiskInventory.Disk(1L, uuid, type, 10L, provider, url, vv, "wwn", 1024L);
    }

    @Test
    public void skipsIsoAndKeepsRootAndData() {
        AlletraDiskInventory inv = AlletraDiskInventory.ofReadyDataDisks(Arrays.asList(
                disk("iso", Volume.Type.ISO, "AlletraMP", "https://a:443/api/v1", "iso-vv"),
                disk("root", Volume.Type.ROOT, "AlletraMP", "https://a:443/api/v1", "root-vv"),
                disk("data", Volume.Type.DATADISK, "AlletraMP", "https://a:443/api/v1", "data-vv")));
        Assert.assertEquals(2, inv.disks().size());
        Assert.assertEquals(Arrays.asList("root-vv", "data-vv"), inv.vvNames());
    }

    @Test(expected = CloudRuntimeException.class)
    public void mixedWsapiUrlFails() {
        AlletraDiskInventory.ofReadyDataDisks(Arrays.asList(
                disk("root", Volume.Type.ROOT, "AlletraMP", "https://a:443/api/v1", "root-vv"),
                disk("data", Volume.Type.DATADISK, "AlletraMP", "https://b:443/api/v1", "data-vv")));
    }

    @Test(expected = CloudRuntimeException.class)
    public void nfsPlusAlletraFails() {
        AlletraDiskInventory.ofReadyDataDisks(Arrays.asList(
                disk("root", Volume.Type.ROOT, "AlletraMP", "https://a:443/api/v1", "root-vv"),
                disk("data", Volume.Type.DATADISK, "NFS", "https://a:443/api/v1", "nfs-vol")));
    }

    @Test
    public void primeraAndAlletraMpOnSameUrlOk() {
        AlletraDiskInventory inv = AlletraDiskInventory.ofReadyDataDisks(Arrays.asList(
                disk("root", Volume.Type.ROOT, "Primera", "https://a:443/api/v1", "root-vv"),
                disk("data", Volume.Type.DATADISK, "AlletraMP", "https://a:443/api/v1", "data-vv")));
        Assert.assertEquals(2, inv.disks().size());
    }
}
