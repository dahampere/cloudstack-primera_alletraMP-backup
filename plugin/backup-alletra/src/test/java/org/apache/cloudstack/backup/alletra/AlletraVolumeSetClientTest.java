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
import java.util.List;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import com.cloud.storage.Volume;
import com.cloud.utils.exception.CloudRuntimeException;

public class AlletraVolumeSetClientTest {
    private FakeAlletraWsapiClient wsapi;
    private AlletraVolumeSetClient client;

    @Before
    public void setUp() {
        wsapi = new FakeAlletraWsapiClient("https://array.example/api/v1");
        wsapi.addVolume("root-vv", "WWN1");
        wsapi.addVolume("data-vv", "WWN2");
        client = new AlletraVolumeSetClient(wsapi);
    }

    @Test
    public void reconcileAddsAndRemovesMembersWithoutExport() {
        client.createEmptySet("avs1", "test");
        client.reconcile("avs1", Arrays.asList("root-vv", "data-vv"));
        Assert.assertEquals(Arrays.asList("root-vv", "data-vv"), client.getMembers("avs1"));
        client.reconcile("avs1", Arrays.asList("root-vv", "data-vv", "third-vv"));
        Assert.assertEquals(3, client.getMembers("avs1").size());
        client.reconcile("avs1", Arrays.asList("root-vv"));
        Assert.assertEquals(Arrays.asList("root-vv"), client.getMembers("avs1"));
        Assert.assertTrue(wsapi.exportedSets().isEmpty());
    }

    @Test
    public void cgSnapshotDiscoversCountTokenNamesAndMapsDisks() {
        client.createEmptySet("avs1", "test");
        client.reconcile("avs1", Arrays.asList("root-vv", "data-vv"));
        AlletraBackupGeneration gen = client.createCgSnapshot("avs1", "asgen1", disks());
        Assert.assertEquals("avs1", gen.getVvset());
        Assert.assertEquals("asgen1", gen.getSnapset());
        Assert.assertEquals(2, gen.snapNamesForDelete().size());
        Assert.assertEquals("asgen1-0", gen.getMembers().get(0).getSnap());
        Assert.assertEquals("asgen1-1", gen.getMembers().get(1).getSnap());
        Assert.assertEquals("root-vv", gen.getMembers().get(0).getVv());
        Assert.assertEquals("7", AlletraNaming.countTokenFromMemberSnap("root-vv-@7@"));
    }

    @Test
    public void deleteGenerationIsAllOrNothing() {
        client.createEmptySet("avs1", "test");
        client.reconcile("avs1", Arrays.asList("root-vv", "data-vv"));
        AlletraBackupGeneration gen = client.createCgSnapshot("avs1", "asgen1", disks());
        client.deleteGeneration(gen);
        Assert.assertFalse(wsapi.hasSet("asgen1"));
        Assert.assertFalse(wsapi.hasVolume("asgen1-0"));
        Assert.assertFalse(wsapi.hasVolume("asgen1-1"));
        Assert.assertTrue(wsapi.hasSet("avs1"));
    }

    @Test
    public void snapshotFailureLeavesNoLeftoverSnaps() {
        client.createEmptySet("avs1", "test");
        client.reconcile("avs1", Arrays.asList("root-vv", "data-vv"));
        wsapi.snapshotCreatesNoMembers();
        try {
            client.createCgSnapshot("avs1", "asbad", disks());
            Assert.fail("expected failure");
        } catch (CloudRuntimeException e) {
            Assert.assertFalse(wsapi.hasSet("asbad"));
        }
    }

    @Test
    public void injectedSnapshotFailureDoesNotCreateSnapset() {
        client.createEmptySet("avs1", "test");
        client.reconcile("avs1", Arrays.asList("root-vv", "data-vv"));
        wsapi.failNextSnapshot();
        try {
            client.createCgSnapshot("avs1", "asbad", disks());
            Assert.fail("expected failure");
        } catch (CloudRuntimeException e) {
            Assert.assertFalse(wsapi.hasSet("asbad"));
        }
    }

    @Test
    public void partialPromoteStopsAndLeavesVmStoppedContract() {
        client.createEmptySet("avs1", "test");
        client.reconcile("avs1", Arrays.asList("root-vv", "data-vv"));
        AlletraBackupGeneration gen = client.createCgSnapshot("avs1", "asgen1", disks());
        wsapi.failPromoteOn(2);
        try {
            client.revertGeneration(gen);
            Assert.fail("expected failure");
        } catch (CloudRuntimeException e) {
            Assert.assertTrue(e.getMessage().contains("Leave the VM Stopped"));
            Assert.assertTrue(e.getMessage().contains("1 of 2"));
        }
    }

    @Test
    public void addFailsIfVvAlreadyInAnotherSet() {
        client.createEmptySet("avs-phase0", "leftover");
        client.reconcile("avs-phase0", Arrays.asList("root-vv", "data-vv"));
        client.createEmptySet("avs1", "acs");
        try {
            client.reconcile("avs1", Arrays.asList("root-vv", "data-vv"));
            Assert.fail("expected conflict");
        } catch (CloudRuntimeException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("avs-phase0"));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("already belongs"));
        }
    }

    @Test
    public void physicalCopyCreatesDestAndDoesNotPromote() {
        client.createEmptySet("avs1", "test");
        client.reconcile("avs1", Arrays.asList("root-vv", "data-vv"));
        AlletraBackupGeneration gen = client.createCgSnapshot("avs1", "asgen1", disks());
        String snap = client.snapForParent(gen, "root-vv");
        com.fasterxml.jackson.databind.JsonNode dest = client.physicalCopy(snap, "acroot1", null, null, false);
        Assert.assertEquals("acroot1", dest.get("name").asText());
        Assert.assertTrue(wsapi.hasVolume("acroot1"));
        Assert.assertTrue(wsapi.hasVolume("root-vv"));
        Assert.assertTrue(wsapi.hasVolume(snap));
        Assert.assertEquals(0, wsapi.promoteCount());
        Assert.assertTrue(wsapi.exportedSets().isEmpty());
    }

    @Test
    public void physicalCopyOfflineRequiresExistingDest() {
        client.createEmptySet("avs1", "test");
        client.reconcile("avs1", Arrays.asList("root-vv", "data-vv"));
        AlletraBackupGeneration gen = client.createCgSnapshot("avs1", "asgen1", disks());
        String snap = client.snapForParent(gen, "root-vv");
        try {
            client.physicalCopy(snap, "missing-dest", null, null, true);
            Assert.fail("expected missing dest");
        } catch (CloudRuntimeException e) {
            Assert.assertTrue(e.getMessage().contains("does not exist"));
        }
        Assert.assertEquals(0, wsapi.promoteCount());
    }

    @Test
    public void lastPathSegmentFromLocation() {
        Assert.assertEquals("asgen1", AlletraVolumeSetClient.lastPathSegment("/api/v1/volumesets/asgen1"));
    }

    @Test
    public void snapsetLinkIsVvsetContainingSnapshotsNotSelf() {
        com.fasterxml.jackson.databind.node.ObjectNode body = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        com.fasterxml.jackson.databind.node.ArrayNode links = body.putArray("links");
        com.fasterxml.jackson.databind.node.ObjectNode self = links.addObject();
        self.put("href", "https://172.30.1.99/api/v1/volumesets/avs-phase0");
        self.put("rel", "self");
        com.fasterxml.jackson.databind.node.ObjectNode snaps = links.addObject();
        snaps.put("href", "https://172.30.1.99/api/v1/volumesets/as-phase0-1");
        snaps.put("rel", "vvsetContainingSnapshots");
        String href = AlletraVolumeSetClient.linkHref(body, "vvsetContainingSnapshots");
        Assert.assertEquals("as-phase0-1", AlletraVolumeSetClient.lastPathSegment(href));
        Assert.assertNotEquals("avs-phase0", AlletraVolumeSetClient.lastPathSegment(href));
    }

    private List<AlletraDiskInventory.Disk> disks() {
        return Arrays.asList(
                new AlletraDiskInventory.Disk(1L, "u-root", Volume.Type.ROOT, 10L, "AlletraMP",
                        wsapi.canonicalUrl(), "root-vv", "WWN1", 10L),
                new AlletraDiskInventory.Disk(2L, "u-data", Volume.Type.DATADISK, 10L, "AlletraMP",
                        wsapi.canonicalUrl(), "data-vv", "WWN2", 20L));
    }
}
