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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.apache.cloudstack.backup.Backup;
import org.apache.cloudstack.backup.BackupManager;
import org.apache.cloudstack.backup.BackupVO;
import org.apache.cloudstack.backup.dao.BackupDao;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolDetailsDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner.Silent;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.hypervisor.Hypervisor;
import com.cloud.storage.DiskOfferingVO;
import com.cloud.storage.Storage;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeDetailVO;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.DiskOfferingDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.storage.dao.VolumeDetailsDao;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.VMInstanceDao;

@RunWith(Silent.class)
public class AlletraBackupProviderTest {

    private AlletraBackupProvider provider;
    private FakeAlletraWsapiClient wsapi;

    @Mock
    private BackupDao backupDao;
    @Mock
    private VolumeDao volumeDao;
    @Mock
    private VolumeDetailsDao volumeDetailsDao;
    @Mock
    private PrimaryDataStoreDao storagePoolDao;
    @Mock
    private StoragePoolDetailsDao storagePoolDetailsDao;
    @Mock
    private BackupManager backupManager;
    @Mock
    private VMInstanceDao vmInstanceDao;
    @Mock
    private DiskOfferingDao diskOfferingDao;

    @Before
    public void setUp() {
        provider = new AlletraBackupProvider();
        provider.setBackupDao(backupDao);
        provider.setVolumeDao(volumeDao);
        provider.setVolumeDetailsDao(volumeDetailsDao);
        provider.setStoragePoolDao(storagePoolDao);
        provider.setStoragePoolDetailsDao(storagePoolDetailsDao);
        provider.setBackupManager(backupManager);
        provider.setVmInstanceDao(vmInstanceDao);
        provider.setDiskOfferingDao(diskOfferingDao);
        wsapi = new FakeAlletraWsapiClient("https://array.example/api/v1");
        wsapi.addVolume("root-vv", "WWN1");
        wsapi.addVolume("data-vv", "WWN2");
        provider.setClientFactory(details -> wsapi);
    }

    @Test
    public void getNameIsAlletramp() {
        Assert.assertEquals("alletramp", provider.getName());
        Assert.assertEquals("alletra-virtual-copy", provider.listBackupOfferings(1L).get(0).getUuid());
        Assert.assertNull(provider.listRestorePoints(null));
        Assert.assertTrue(provider.supportsInstanceFromBackup());
        Assert.assertFalse(provider.willDeleteBackupsOnOfferingRemoval());
        Assert.assertFalse(provider.crossZoneInstanceCreationEnabled(null));
    }

    @Test
    public void restoreRefusesRunningVm() {
        VirtualMachine vm = mockVm(VirtualMachine.State.Running);
        Backup backup = mock(Backup.class);
        try {
            provider.restoreVMFromBackup(vm, backup);
            Assert.fail("expected running refuse");
        } catch (CloudRuntimeException e) {
            Assert.assertTrue(e.getMessage().contains("Running"));
        }
    }

    @Test
    public void restoringVolumesAreInventoried() {
        Assert.assertTrue(AlletraBackupProvider.includeVolumeForBackup(Volume.State.Ready));
        Assert.assertTrue(AlletraBackupProvider.includeVolumeForBackup(Volume.State.Restoring));
        Assert.assertFalse(AlletraBackupProvider.includeVolumeForBackup(Volume.State.Destroy));
    }

    @Test
    public void restoreRefusesDiskCountMismatch() {
        VirtualMachine vm = mockVm(VirtualMachine.State.Stopped);
        Backup backup = mock(Backup.class);
        AlletraBackupGeneration gen = AlletraBackupGeneration.of("avs1", "as1", Arrays.asList(
                new AlletraBackupGeneration.Member("u-root", "root-vv", "root-vv-@1@")));
        when(backup.getBackedUpVolumes()).thenReturn(Collections.singletonList(mock(Backup.VolumeInfo.class)));
        when(backup.getExternalId()).thenReturn(gen.toJson());
        when(volumeDao.findByInstance(1L)).thenReturn(Arrays.asList(mock(VolumeVO.class), mock(VolumeVO.class)));
        try {
            provider.restoreVMFromBackup(vm, backup);
            Assert.fail("expected disk-count refuse");
        } catch (CloudRuntimeException e) {
            Assert.assertTrue(e.getMessage().toLowerCase().contains("different number of disks"));
        }
    }

    @Test
    public void takeBackupPersistsGenerationAndIgnoresQuiesce() {
        VMInstanceVO vm = mockVm(VirtualMachine.State.Running);
        when(vm.getBackupExternalId()).thenReturn("avs1");
        VolumeVO root = volume(11L, "u-root", Volume.Type.ROOT, "root-vv");
        VolumeVO data = volume(12L, "u-data", Volume.Type.DATADISK, "data-vv");
        when(volumeDao.findByInstance(1L)).thenReturn(Arrays.asList(root, data));
        StoragePoolVO pool = mock(StoragePoolVO.class);
        when(pool.getId()).thenReturn(10L);
        when(pool.getStorageProviderName()).thenReturn("AlletraMP");
        when(storagePoolDao.findById(10L)).thenReturn(pool);
        Map<String, String> details = new HashMap<String, String>();
        details.put("api_url", "https://array.example/api/v1");
        details.put("api_username", "u");
        details.put("api_password", "p");
        when(storagePoolDetailsDao.listDetailsKeyPairs(10L)).thenReturn(details);
        com.cloud.storage.VolumeDetailVO rootDetail = detail("root-vv");
        com.cloud.storage.VolumeDetailVO dataDetail = detail("data-vv");
        when(volumeDetailsDao.findDetails(eq(11L), eq("external_name")))
                .thenReturn(Collections.singletonList(rootDetail));
        when(volumeDetailsDao.findDetails(eq(12L), eq("external_name")))
                .thenReturn(Collections.singletonList(dataDetail));
        when(backupManager.getBackupNameFromVM(vm)).thenReturn("vm-backup");
        when(backupManager.getBackupDetailsFromVM(vm)).thenReturn(Collections.emptyMap());
        when(backupManager.createVolumeInfoFromVolumes(any())).thenReturn("[]");
        when(backupDao.persist(any(BackupVO.class))).thenAnswer(inv -> {
            BackupVO row = inv.getArgument(0);
            ReflectionTestUtils.setField(row, "id", 99L);
            return row;
        });
        when(backupDao.update(eq(99L), any(BackupVO.class))).thenReturn(true);

        provider.takeBackup(vm, Boolean.TRUE);

        BackupVO updated = captureUpdatedBackup();
        AlletraBackupGeneration gen = AlletraBackupGeneration.fromJson(updated.getExternalId());
        Assert.assertEquals(2, gen.snapNamesForDelete().size());
        Assert.assertEquals(Backup.Status.BackedUp, updated.getStatus());
        Assert.assertEquals(2 * AlletraVolumeSetClient.BYTES_IN_MIB, updated.getSize().longValue());
        Assert.assertTrue(wsapi.hasVolume(gen.snapNamesForDelete().get(0)));
        Assert.assertTrue(wsapi.hasVolume(gen.snapNamesForDelete().get(1)));
    }

    @Test
    public void cloneVolumeCreatesNewVvWithoutPromotingOriginal() {
        VMInstanceVO vm = mockVm(VirtualMachine.State.Running);
        setupTwoDiskOriginal(vm);
        provider.takeBackup(vm, Boolean.FALSE);
        BackupVO taken = captureUpdatedBackup();
        AlletraBackupGeneration gen = AlletraBackupGeneration.fromJson(taken.getExternalId());
        String rootSnap = gen.snapNamesForDelete().get(0);
        Assert.assertTrue(wsapi.hasVolume(rootSnap));

        DiskOfferingVO offering = new DiskOfferingVO(7L, "do", "do", Storage.ProvisioningType.THIN, false, null, false,
                false, false, false, null, null);
        StoragePoolVO destPool = pool();
        VolumeVO originalRoot = volume(11L, "u-root", Volume.Type.ROOT, "root-vv");
        when(diskOfferingDao.findByUuid("do-uuid")).thenReturn(offering);
        when(storagePoolDao.findByUuid("ds")).thenReturn(destPool);
        when(volumeDao.findByUuid("u-root")).thenReturn(originalRoot);
        when(volumeDao.persist(any(VolumeVO.class))).thenAnswer(inv -> {
            VolumeVO row = inv.getArgument(0);
            ReflectionTestUtils.setField(row, "id", 50L);
            return row;
        });

        Backup.VolumeInfo info = new Backup.VolumeInfo("u-root", "type=FIBERWWN; address=WWN1", Volume.Type.ROOT,
                1024L, 0L, "do-uuid", null, null);
        Pair<Boolean, String> result = provider.restoreBackedUpVolume(taken, info, "10.0.0.1", "ds",
                new Pair<String, VirtualMachine.State>("vm", VirtualMachine.State.Stopped));

        Assert.assertTrue(result.first());
        Assert.assertNotNull(result.second());
        String destVv = AlletraNaming.cloneVvName(result.second());
        Assert.assertTrue(wsapi.hasVolume(destVv));
        Assert.assertTrue(wsapi.hasVolume("root-vv"));
        Assert.assertTrue(wsapi.hasVolume(rootSnap));
        Assert.assertEquals(0, wsapi.promoteCount());
        Assert.assertTrue(wsapi.exportedSets().isEmpty());
    }

    @Test
    public void cloneVolumeFallsBackToOriginalPoolWhenTargetRootIsNfs() {
        VMInstanceVO vm = mockVm(VirtualMachine.State.Running);
        setupTwoDiskOriginal(vm);
        provider.takeBackup(vm, Boolean.FALSE);
        BackupVO taken = captureUpdatedBackup();

        DiskOfferingVO offering = new DiskOfferingVO(7L, "do", "do", Storage.ProvisioningType.THIN, false, null, false,
                false, false, false, null, null);
        StoragePoolVO nfs = mock(StoragePoolVO.class);
        when(nfs.getId()).thenReturn(99L);
        when(nfs.getStorageProviderName()).thenReturn("DefaultPrimary");
        VolumeVO originalRoot = volume(11L, "u-root", Volume.Type.ROOT, "root-vv");
        when(diskOfferingDao.findByUuid("do-uuid")).thenReturn(offering);
        when(storagePoolDao.findByUuid("nfs-ds")).thenReturn(nfs);
        when(volumeDao.findByUuid("u-root")).thenReturn(originalRoot);
        when(volumeDao.persist(any(VolumeVO.class))).thenAnswer(inv -> {
            VolumeVO row = inv.getArgument(0);
            ReflectionTestUtils.setField(row, "id", 51L);
            return row;
        });

        Backup.VolumeInfo info = new Backup.VolumeInfo("u-root", "type=FIBERWWN; address=WWN1", Volume.Type.ROOT,
                1024L, 0L, "do-uuid", null, null);
        Pair<Boolean, String> result = provider.restoreBackedUpVolume(taken, info, "10.0.0.1", "nfs-ds",
                new Pair<String, VirtualMachine.State>("log-collector", VirtualMachine.State.Stopped));
        Assert.assertTrue(result.second(), result.first());
        Assert.assertTrue(wsapi.hasVolume(AlletraNaming.cloneVvName(result.second())));
        Assert.assertEquals(0, wsapi.promoteCount());
    }

    @Test
    public void cloneVolumeReturnsErrorMessageInsteadOfThrowing() {
        VMInstanceVO vm = mockVm(VirtualMachine.State.Running);
        setupTwoDiskOriginal(vm);
        provider.takeBackup(vm, Boolean.FALSE);
        BackupVO taken = captureUpdatedBackup();
        wsapi.failNextCopy();

        DiskOfferingVO offering = new DiskOfferingVO(7L, "do", "do", Storage.ProvisioningType.THIN, false, null, false,
                false, false, false, null, null);
        StoragePoolVO destPool = pool();
        VolumeVO originalRoot = volume(11L, "u-root", Volume.Type.ROOT, "root-vv");
        when(diskOfferingDao.findByUuid("do-uuid")).thenReturn(offering);
        when(storagePoolDao.findByUuid("ds")).thenReturn(destPool);
        when(volumeDao.findByUuid("u-root")).thenReturn(originalRoot);

        Backup.VolumeInfo info = new Backup.VolumeInfo("u-root", "type=FIBERWWN; address=WWN1", Volume.Type.ROOT,
                1024L, 0L, "do-uuid", null, null);
        Pair<Boolean, String> result = provider.restoreBackedUpVolume(taken, info, "10.0.0.1", "ds",
                new Pair<String, VirtualMachine.State>("vm", VirtualMachine.State.Stopped));
        Assert.assertFalse(result.first());
        Assert.assertTrue(result.second(), result.second().contains("injected copy failure"));
        Assert.assertEquals(0, wsapi.promoteCount());
    }

    @Test
    public void cloneToNewVmCopiesOntoDestVvsNotProduction() {
        VMInstanceVO source = mockVm(VirtualMachine.State.Running);
        setupTwoDiskOriginal(source);
        provider.takeBackup(source, Boolean.FALSE);
        BackupVO taken = captureUpdatedBackup();
        AlletraBackupGeneration gen = AlletraBackupGeneration.fromJson(taken.getExternalId());

        wsapi.addVolume("dest-root", "WWN-DEST-ROOT");
        wsapi.addVolume("dest-data", "WWN-DEST-DATA");
        VMInstanceVO destVm = mockVm(VirtualMachine.State.Stopped);
        when(destVm.getId()).thenReturn(2L);
        VolumeVO destRoot = volume(21L, "u-dest-root", Volume.Type.ROOT, "dest-root");
        VolumeVO destData = volume(22L, "u-dest-data", Volume.Type.DATADISK, "dest-data");
        when(destRoot.getDeviceId()).thenReturn(0L);
        when(destData.getDeviceId()).thenReturn(1L);
        when(volumeDao.findByInstance(2L)).thenReturn(Arrays.asList(destRoot, destData));
        VolumeDetailVO destRootDetail = detail("dest-root");
        VolumeDetailVO destDataDetail = detail("dest-data");
        when(volumeDetailsDao.findDetails(eq(21L), eq("external_name")))
                .thenReturn(Collections.singletonList(destRootDetail));
        when(volumeDetailsDao.findDetails(eq(22L), eq("external_name")))
                .thenReturn(Collections.singletonList(destDataDetail));

        Backup backup = mock(Backup.class);
        when(backup.getExternalId()).thenReturn(gen.toJson());
        when(backup.getBackedUpVolumes()).thenReturn(Arrays.asList(
                new Backup.VolumeInfo("u-root", "type=FIBERWWN; address=WWN1", Volume.Type.ROOT, 1024L, 0L, "do-uuid",
                        null, null),
                new Backup.VolumeInfo("u-data", "type=FIBERWWN; address=WWN2", Volume.Type.DATADISK, 1024L, 1L,
                        "do-uuid", null, null)));

        Pair<Boolean, String> result = provider.restoreBackupToVM(destVm, backup, "10.0.0.1", "ds");
        Assert.assertTrue(result.first());
        Assert.assertTrue(wsapi.copiedTo().contains("dest-root"));
        Assert.assertTrue(wsapi.copiedTo().contains("dest-data"));
        Assert.assertFalse(wsapi.copiedTo().contains("root-vv"));
        Assert.assertTrue(wsapi.hasVolume("root-vv"));
        Assert.assertTrue(wsapi.hasVolume("data-vv"));
        Assert.assertEquals(0, wsapi.promoteCount());
    }

    @Test
    public void cloneToProductionVvsetIsRefused() {
        VMInstanceVO source = mockVm(VirtualMachine.State.Running);
        setupTwoDiskOriginal(source);
        provider.takeBackup(source, Boolean.FALSE);
        BackupVO taken = captureUpdatedBackup();
        AlletraBackupGeneration gen = AlletraBackupGeneration.fromJson(taken.getExternalId());

        Backup backup = mock(Backup.class);
        when(backup.getExternalId()).thenReturn(gen.toJson());
        when(backup.getBackedUpVolumes()).thenReturn(Arrays.asList(
                new Backup.VolumeInfo("u-root", "type=FIBERWWN; address=WWN1", Volume.Type.ROOT, 1024L, 0L, "do-uuid",
                        null, null),
                new Backup.VolumeInfo("u-data", "type=FIBERWWN; address=WWN2", Volume.Type.DATADISK, 1024L, 1L,
                        "do-uuid", null, null)));
        VolumeVO root = volume(11L, "u-root", Volume.Type.ROOT, "root-vv");
        VolumeVO data = volume(12L, "u-data", Volume.Type.DATADISK, "data-vv");
        when(root.getDeviceId()).thenReturn(0L);
        when(data.getDeviceId()).thenReturn(1L);
        when(volumeDao.findByInstance(1L)).thenReturn(Arrays.asList(root, data));

        try {
            provider.restoreBackupToVM(source, backup, "10.0.0.1", "ds");
            Assert.fail("expected refuse production dest");
        } catch (CloudRuntimeException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("production VV"));
        }
        Assert.assertEquals(0, wsapi.promoteCount());
        Assert.assertTrue(wsapi.copiedTo().isEmpty());
    }

    private void setupTwoDiskOriginal(VMInstanceVO vm) {
        when(vm.getBackupExternalId()).thenReturn("avs1");
        VolumeVO root = volume(11L, "u-root", Volume.Type.ROOT, "root-vv");
        VolumeVO data = volume(12L, "u-data", Volume.Type.DATADISK, "data-vv");
        when(root.getDeviceId()).thenReturn(0L);
        when(data.getDeviceId()).thenReturn(1L);
        when(volumeDao.findByInstance(vm.getId())).thenReturn(Arrays.asList(root, data));
        StoragePoolVO pool = pool();
        when(storagePoolDao.findById(10L)).thenReturn(pool);
        Map<String, String> details = new HashMap<String, String>();
        details.put("api_url", "https://array.example/api/v1");
        details.put("api_username", "u");
        details.put("api_password", "p");
        details.put("cpg", "ssd");
        details.put("snapCpg", "ssd");
        when(storagePoolDetailsDao.listDetailsKeyPairs(10L)).thenReturn(details);
        VolumeDetailVO rootDetail = detail("root-vv");
        VolumeDetailVO dataDetail = detail("data-vv");
        when(volumeDetailsDao.findDetails(eq(11L), eq("external_name")))
                .thenReturn(Collections.singletonList(rootDetail));
        when(volumeDetailsDao.findDetails(eq(12L), eq("external_name")))
                .thenReturn(Collections.singletonList(dataDetail));
        when(backupManager.getBackupNameFromVM(vm)).thenReturn("vm-backup");
        when(backupManager.getBackupDetailsFromVM(vm)).thenReturn(Collections.emptyMap());
        when(backupManager.createVolumeInfoFromVolumes(any())).thenReturn("[]");
        when(backupDao.persist(any(BackupVO.class))).thenAnswer(inv -> {
            BackupVO row = inv.getArgument(0);
            ReflectionTestUtils.setField(row, "id", 99L);
            return row;
        });
        when(backupDao.update(eq(99L), any(BackupVO.class))).thenReturn(true);
    }

    private StoragePoolVO pool() {
        StoragePoolVO pool = mock(StoragePoolVO.class);
        when(pool.getId()).thenReturn(10L);
        when(pool.getStorageProviderName()).thenReturn("AlletraMP");
        when(pool.getPoolType()).thenReturn(Storage.StoragePoolType.FiberChannel);
        when(pool.getUuid()).thenReturn("ds");
        return pool;
    }

    private BackupVO captureUpdatedBackup() {
        org.mockito.ArgumentCaptor<BackupVO> captor = org.mockito.ArgumentCaptor.forClass(BackupVO.class);
        org.mockito.Mockito.verify(backupDao).update(anyLong(), captor.capture());
        return captor.getValue();
    }

    private VMInstanceVO mockVm(VirtualMachine.State state) {
        VMInstanceVO vm = mock(VMInstanceVO.class);
        when(vm.getId()).thenReturn(1L);
        when(vm.getUuid()).thenReturn("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        when(vm.getState()).thenReturn(state);
        when(vm.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        when(vm.getDataCenterId()).thenReturn(1L);
        when(vm.getAccountId()).thenReturn(1L);
        when(vm.getDomainId()).thenReturn(1L);
        when(vm.getBackupOfferingId()).thenReturn(1L);
        return vm;
    }

    private VolumeVO volume(long id, String uuid, Volume.Type type, String vv) {
        VolumeVO vol = mock(VolumeVO.class);
        when(vol.getId()).thenReturn(id);
        when(vol.getUuid()).thenReturn(uuid);
        when(vol.getVolumeType()).thenReturn(type);
        when(vol.getState()).thenReturn(Volume.State.Ready);
        when(vol.getPoolId()).thenReturn(10L);
        when(vol.getSize()).thenReturn(1024L);
        when(vol.getPath()).thenReturn("type=FIBERWWN; address=WWN");
        return vol;
    }

    private com.cloud.storage.VolumeDetailVO detail(String value) {
        com.cloud.storage.VolumeDetailVO d = mock(com.cloud.storage.VolumeDetailVO.class);
        when(d.getValue()).thenReturn(value);
        return d;
    }
}
