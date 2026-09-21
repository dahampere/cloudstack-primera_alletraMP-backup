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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.inject.Inject;

import org.apache.cloudstack.backup.Backup;
import org.apache.cloudstack.backup.BackupManager;
import org.apache.cloudstack.backup.BackupOffering;
import org.apache.cloudstack.backup.BackupProvider;
import org.apache.cloudstack.backup.BackupVO;
import org.apache.cloudstack.backup.dao.BackupDao;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolDetailsDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.cloud.hypervisor.Hypervisor;
import com.cloud.offering.DiskOffering;
import com.cloud.storage.Storage;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeDetailVO;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.DiskOfferingDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.storage.dao.VolumeDetailsDao;
import com.cloud.utils.Pair;
import com.cloud.utils.component.AdapterBase;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.VMInstanceDao;
import com.fasterxml.jackson.databind.JsonNode;

public class AlletraBackupProvider extends AdapterBase implements BackupProvider {
    public static final String PROVIDER_NAME = "alletramp";
    private static final String EXTERNAL_NAME = "external_name";
    private static final Logger LOGGER = LogManager.getLogger(AlletraBackupProvider.class);

    @Inject
    private BackupDao backupDao;
    @Inject
    private VolumeDao volumeDao;
    @Inject
    private VolumeDetailsDao volumeDetailsDao;
    @Inject
    private PrimaryDataStoreDao storagePoolDao;
    @Inject
    private StoragePoolDetailsDao storagePoolDetailsDao;
    @Inject
    private BackupManager backupManager;
    @Inject
    private VMInstanceDao vmInstanceDao;
    @Inject
    private DiskOfferingDao diskOfferingDao;

    private final ConcurrentHashMap<String, AlletraWsapiClient> clients = new ConcurrentHashMap<String, AlletraWsapiClient>();
    private ClientFactory clientFactory = AlletraWsapiHttpClient::fromPoolDetails;

    public interface ClientFactory {
        AlletraWsapiClient create(Map<String, String> poolDetails);
    }

    void setClientFactory(ClientFactory clientFactory) {
        this.clientFactory = clientFactory;
    }

    void setBackupDao(BackupDao backupDao) {
        this.backupDao = backupDao;
    }

    void setVolumeDao(VolumeDao volumeDao) {
        this.volumeDao = volumeDao;
    }

    void setVolumeDetailsDao(VolumeDetailsDao volumeDetailsDao) {
        this.volumeDetailsDao = volumeDetailsDao;
    }

    void setStoragePoolDao(PrimaryDataStoreDao storagePoolDao) {
        this.storagePoolDao = storagePoolDao;
    }

    void setStoragePoolDetailsDao(StoragePoolDetailsDao storagePoolDetailsDao) {
        this.storagePoolDetailsDao = storagePoolDetailsDao;
    }

    void setBackupManager(BackupManager backupManager) {
        this.backupManager = backupManager;
    }

    void setVmInstanceDao(VMInstanceDao vmInstanceDao) {
        this.vmInstanceDao = vmInstanceDao;
    }

    void setDiskOfferingDao(DiskOfferingDao diskOfferingDao) {
        this.diskOfferingDao = diskOfferingDao;
    }

    @Override
    public Boolean crossZoneInstanceCreationEnabled(BackupOffering backupOffering) {
        return false;
    }

    @Override
    public String getName() {
        return PROVIDER_NAME;
    }

    @Override
    public String getDescription() {
        return "HPE Alletra/Primera Virtual Copy consistency-group snapshots";
    }

    @Override
    public List<BackupOffering> listBackupOfferings(Long zoneId) {
        return Collections.singletonList(new AlletraBackupOffering());
    }

    @Override
    public boolean isValidProviderOffering(Long zoneId, String uuid) {
        return AlletraBackupOffering.EXTERNAL_ID.equals(uuid);
    }

    @Override
    public boolean assignVMToBackupOffering(VirtualMachine vm, BackupOffering backupOffering) {
        if (!Hypervisor.HypervisorType.KVM.equals(vm.getHypervisorType())) {
            LOGGER.warn("alletramp supports KVM only, refusing VM {}", vm);
            return false;
        }
        AlletraDiskInventory inventory = inventoryFor(vm);
        String vvset = AlletraNaming.vvsetName(vm.getUuid());
        AlletraVolumeSetClient sets = volumeSetClient(inventory);
        sets.createEmptySet(vvset, "ACS alletramp vm=" + vm.getUuid());
        if (vm instanceof VMInstanceVO) {
            ((VMInstanceVO) vm).setBackupExternalId(vvset);
        }
        return true;
    }

    @Override
    public boolean removeVMFromBackupOffering(VirtualMachine vm) {
        List<Backup> leftovers = backupDao.listByVmId(vm.getDataCenterId(), vm.getId());
        if (leftovers != null && !leftovers.isEmpty()) {
            LOGGER.info("Leaving {} backup generations on the array for VM {}; vvset kept", leftovers.size(), vm);
            return true;
        }
        String vvset = vm.getBackupExternalId();
        if (vvset == null || vvset.isEmpty()) {
            vvset = AlletraNaming.vvsetName(vm.getUuid());
        }
        try {
            AlletraDiskInventory inventory = inventoryFor(vm);
            volumeSetClient(inventory).deleteSet(vvset);
        } catch (RuntimeException e) {
            LOGGER.warn("Could not delete empty vvset {} for VM {}: {}", vvset, vm, e.getMessage());
        }
        return true;
    }

    @Override
    public boolean willDeleteBackupsOnOfferingRemoval() {
        return false;
    }

    @Override
    public Pair<Boolean, Backup> takeBackup(VirtualMachine vm, Boolean quiesceVM) {
        if (Boolean.TRUE.equals(quiesceVM)) {
            LOGGER.info("Ignoring quiesceVM for alletramp (ACS quiesce is NAS-only; crash-consistent CG is the A bar)");
        }
        AlletraDiskInventory inventory = inventoryFor(vm);
        String vvset = vm.getBackupExternalId();
        if (vvset == null || vvset.isEmpty()) {
            vvset = AlletraNaming.vvsetName(vm.getUuid());
        }
        AlletraVolumeSetClient sets = volumeSetClient(inventory);
        sets.reconcile(vvset, inventory.vvNames());

        BackupVO backup = newBackupRow(vm, vvset);
        backup = backupDao.persist(backup);
        String snapset = AlletraNaming.snapsetName(vm.getUuid(), backup.getUuid());
        try {
            AlletraBackupGeneration generation = sets.createCgSnapshot(vvset, snapset, inventory.disks());
            long cow = 0L;
            boolean anyCow = false;
            for (String snap : generation.snapNamesForDelete()) {
                long bytes = sets.snapCowBytes(snap);
                if (bytes > 0L) {
                    anyCow = true;
                    cow += bytes;
                }
            }
            backup.setExternalId(generation.toJson());
            backup.setSize(anyCow ? cow : 0L);
            backup.setProtectedSize(inventory.protectedSizeBytes());
            backup.setStatus(Backup.Status.BackedUp);
            List<Volume> volumes = new ArrayList<Volume>(volumeDao.findByInstance(vm.getId()));
            backup.setBackedUpVolumes(backupManager.createVolumeInfoFromVolumes(volumes));
            backup.setDetails(backupManager.getBackupDetailsFromVM(vm));
            if (!backupDao.update(backup.getId(), backup)) {
                throw new CloudRuntimeException("Failed to persist backup row after CG snapshot");
            }
            return new Pair<Boolean, Backup>(true, backup);
        } catch (RuntimeException e) {
            LOGGER.error("takeBackup failed for VM {}, removing incomplete generation", vm, e);
            try {
                AlletraBackupGeneration leftover = new AlletraBackupGeneration();
                leftover.setVvset(vvset);
                leftover.setSnapset(snapset);
                leftover.setSnaps(Collections.emptyList());
                if (sets.setExists(snapset)) {
                    leftover.setSnaps(sets.getMembers(snapset));
                    sets.deleteGeneration(leftover);
                }
            } catch (RuntimeException cleanup) {
                LOGGER.error("Failed to delete leftover snaps after takeBackup error: {}", cleanup.getMessage());
            }
            backup.setStatus(Backup.Status.Failed);
            backupDao.remove(backup.getId());
            throw e instanceof CloudRuntimeException ? (CloudRuntimeException) e
                    : new CloudRuntimeException("Failed to take Alletra CG backup", e);
        }
    }

    @Override
    public boolean deleteBackup(Backup backup, boolean forced) {
        AlletraBackupGeneration generation = AlletraBackupGeneration.fromJson(backup.getExternalId());
        VirtualMachine vm = vmInstanceDao.findByIdIncludingRemoved(backup.getVmId());
        AlletraVolumeSetClient sets = volumeSetClient(inventoryFor(vm));
        sets.deleteGeneration(generation);
        return backupDao.remove(backup.getId());
    }

    @Override
    public boolean restoreVMFromBackup(VirtualMachine vm, Backup backup) {
        // Framework restoreBackup already requires Stopped, then transitions to
        // Restoring *before* calling the provider. Refuse live guests only.
        VirtualMachine.State state = vm.getState();
        if (state == VirtualMachine.State.Running || state == VirtualMachine.State.Starting
                || state == VirtualMachine.State.Stopping || state == VirtualMachine.State.Migrating) {
            throw new CloudRuntimeException("In-place Alletra restore requires the VM to be Stopped; state="
                    + state);
        }
        List<Backup.VolumeInfo> backed = backup.getBackedUpVolumes();
        List<VolumeVO> current = volumeDao.findByInstance(vm.getId());
        if (backed == null || current.size() != backed.size()) {
            throw new CloudRuntimeException("Unable to restore VM with the current backup as the backup has different number of disks as the VM");
        }
        AlletraDiskInventory inventory = inventoryFor(vm);
        if (inventory.disks().size() != AlletraBackupGeneration.fromJson(backup.getExternalId()).snapNamesForDelete().size()) {
            throw new CloudRuntimeException("Unable to restore VM with the current backup as the backup has different number of disks as the VM");
        }
        AlletraBackupGeneration generation = AlletraBackupGeneration.fromJson(backup.getExternalId());
        volumeSetClient(inventory).revertGeneration(generation);
        return true;
    }

    @Override
    public Pair<Boolean, String> restoreBackupToVM(VirtualMachine vm, Backup backup, String hostIp, String dataStoreUuid) {
        List<Backup.VolumeInfo> backed = backup.getBackedUpVolumes();
        List<VolumeVO> destVolumes = volumeDao.findByInstance(vm.getId());
        if (backed == null || destVolumes == null || destVolumes.size() != backed.size()) {
            throw new CloudRuntimeException("Unable to create Instance from backup as the backup has a different number of disks than the Instance");
        }
        List<Backup.VolumeInfo> backedSorted = new ArrayList<Backup.VolumeInfo>(backed);
        List<VolumeVO> destSorted = new ArrayList<VolumeVO>(destVolumes);
        backedSorted.sort(Comparator.comparingLong(AlletraBackupProvider::deviceIdOf));
        destSorted.sort(Comparator.comparingLong(AlletraBackupProvider::deviceIdOf));

        AlletraBackupGeneration generation = AlletraBackupGeneration.fromJson(backup.getExternalId());
        AlletraDiskInventory inventory = inventoryFor(vm);
        AlletraVolumeSetClient sets = volumeSetClient(inventory);
        List<String> done = new ArrayList<String>();
        for (int i = 0; i < destSorted.size(); i++) {
            VolumeVO dest = destSorted.get(i);
            Backup.VolumeInfo info = backedSorted.get(i);
            String destVv = resolveVvName(sets, dest);
            refuseProductionDest(sets, generation, destVv);
            String parentVv = resolveParentVv(sets, info);
            String snap = sets.snapForParent(generation, parentVv);
            try {
                sets.physicalCopy(snap, destVv, null, null, true);
                done.add(destVv);
            } catch (RuntimeException e) {
                throw new CloudRuntimeException("Clone restore failed after copying " + done.size()
                        + " of " + destSorted.size() + " disks (succeeded dest VVs=" + done
                        + ", failed dest=" + destVv + "). Original VM was not promoted. Leave this Instance Stopped.",
                        e);
            }
        }
        return new Pair<Boolean, String>(true, null);
    }

    @Override
    public Pair<Boolean, String> restoreBackedUpVolume(Backup backup, Backup.VolumeInfo backupVolumeInfo, String hostIp,
            String dataStoreUuid, Pair<String, VirtualMachine.State> vmNameAndState) {
        // BackupManagerImpl swallows provider exceptions in the host/datastore
        // retry loop and surfaces result.second() only. Never throw from here.
        try {
            if (backupVolumeInfo == null) {
                return new Pair<Boolean, String>(false, "Backup volume metadata is missing");
            }
            StoragePoolVO pool = resolveAlletraPool(dataStoreUuid, backupVolumeInfo);
            if (pool == null) {
                return new Pair<Boolean, String>(false,
                        "Clone restore requires an Alletra/Primera datastore (got " + dataStoreUuid
                                + "). Target VM ROOT pool is used by ACS; falling back to the original volume pool also failed.");
            }
            Map<String, String> details = storagePoolDetailsDao.listDetailsKeyPairs(pool.getId());
            AlletraVolumeSetClient sets = volumeSetClient(clientFor(details));
            AlletraBackupGeneration generation = AlletraBackupGeneration.fromJson(backup.getExternalId());
            String parentVv = resolveParentVv(sets, backupVolumeInfo);
            String snap = sets.snapForParent(generation, parentVv);

            DiskOffering diskOffering = backupVolumeInfo.getDiskOfferingId() == null ? null
                    : diskOfferingDao.findByUuid(backupVolumeInfo.getDiskOfferingId());
            if (diskOffering == null) {
                return new Pair<Boolean, String>(false, "Disk offering not found for restored volume "
                        + backupVolumeInfo.getUuid());
            }
            String volumeUUID = UUID.randomUUID().toString();
            String destVv = AlletraNaming.cloneVvName(volumeUUID);
            String destCpg = AlletraNaming.cpgFromPoolDetails(details);
            String snapCpg = AlletraNaming.snapCpgFromPoolDetails(details);
            JsonNode copied = sets.physicalCopy(snap, destVv, destCpg, snapCpg, false);
            try {
                persistClonedVolume(backup, backupVolumeInfo, diskOffering, pool, volumeUUID, destVv,
                        sets.wwnOf(copied));
            } catch (RuntimeException e) {
                sets.deleteVolumeQuietly(destVv);
                return new Pair<Boolean, String>(false,
                        "Clone VV " + destVv + " was created but ACS volume persist failed: " + e.getMessage());
            }
            return new Pair<Boolean, String>(true, volumeUUID);
        } catch (RuntimeException e) {
            LOGGER.error("restoreBackedUpVolume failed for volume {}",
                    backupVolumeInfo == null ? null : backupVolumeInfo.getUuid(), e);
            return new Pair<Boolean, String>(false, cloneError(e));
        }
    }

    @Override
    public boolean supportsInstanceFromBackup() {
        return true;
    }

    @Override
    public void syncBackupMetrics(Long zoneId) {
        // Size is snap CoW when WSAPI reports it, else 0. Never provisioned TiB.
    }

    @Override
    public List<Backup.RestorePoint> listRestorePoints(VirtualMachine vm) {
        // null = skip ACS out-of-band sync. An empty list means "provider has
        // zero restore points" and BackupManagerImpl.syncBackups deletes every
        // ACS backup row for the VM without calling deleteBackup (NAS/dummy
        // return null). Alletra generations are created in takeBackup.
        return null;
    }

    @Override
    public Backup createNewBackupEntryForRestorePoint(Backup.RestorePoint restorePoint, VirtualMachine vm) {
        return null;
    }

    @Override
    public Pair<Long, Long> getBackupStorageStats(Long zoneId) {
        long used = 0L;
        long total = 0L;
        List<StoragePoolVO> pools = storagePoolDao.listByDataCenterId(zoneId);
        if (pools == null) {
            return new Pair<Long, Long>(0L, 0L);
        }
        for (StoragePoolVO pool : pools) {
            if (!AlletraDiskInventory.isArrayProvider(pool.getStorageProviderName())) {
                continue;
            }
            try {
                Map<String, String> details = storagePoolDetailsDao.listDetailsKeyPairs(pool.getId());
                AlletraWsapiClient client = clientFor(details);
                String snapCpg = AlletraNaming.snapCpgFromPoolDetails(details);
                Pair<Long, Long> cpg = new AlletraVolumeSetClient(client).cpgCapacity(snapCpg);
                used += cpg.first();
                total += cpg.second();
            } catch (RuntimeException e) {
                LOGGER.warn("Unable to read snap CPG stats for pool {}: {}", pool, e.getMessage());
            }
        }
        return new Pair<Long, Long>(used, total);
    }

    @Override
    public void syncBackupStorageStats(Long zoneId) {
        getBackupStorageStats(zoneId);
    }

    AlletraDiskInventory inventoryFor(VirtualMachine vm) {
        List<VolumeVO> volumes = volumeDao.findByInstance(vm.getId());
        List<AlletraDiskInventory.Disk> disks = new ArrayList<AlletraDiskInventory.Disk>();
        if (volumes == null) {
            return AlletraDiskInventory.ofReadyDataDisks(disks);
        }
        for (VolumeVO volume : volumes) {
            if (volume == null || !includeVolumeForBackup(volume.getState())) {
                continue;
            }
            if (!AlletraDiskInventory.isDataDisk(volume.getVolumeType())) {
                continue;
            }
            StoragePoolVO pool = storagePoolDao.findById(volume.getPoolId());
            if (pool == null) {
                throw new CloudRuntimeException("Volume " + volume.getUuid() + " has no storage pool");
            }
            Map<String, String> details = storagePoolDetailsDao.listDetailsKeyPairs(pool.getId());
            String apiUrl = details == null ? null : details.get(AlletraWsapiHttpClient.API_URL_KEY);
            String canonical = apiUrl == null ? null : AlletraNaming.canonicalApiUrl(apiUrl);
            String externalName = detailValue(volume.getId(), EXTERNAL_NAME);
            String wwn = AlletraNaming.wwnFromPath(volume.getPath());
            String vvName = externalName;
            if ((vvName == null || vvName.isEmpty()) && wwn != null) {
                try {
                    vvName = volumeSetClient(clientFor(details)).resolveVolumeName(null, wwn);
                } catch (RuntimeException e) {
                    LOGGER.debug("WWN lookup for volume {} failed: {}", volume.getUuid(), e.getMessage());
                }
            }
            disks.add(new AlletraDiskInventory.Disk(volume.getId(), volume.getUuid(), volume.getVolumeType(),
                    pool.getId(), pool.getStorageProviderName(), canonical, vvName, wwn,
                    volume.getSize() == null ? 0L : volume.getSize()));
        }
        return AlletraDiskInventory.ofReadyDataDisks(disks);
    }

    static boolean includeVolumeForBackup(Volume.State state) {
        return Volume.State.Ready.equals(state) || Volume.State.Restoring.equals(state);
    }

    AlletraVolumeSetClient volumeSetClient(AlletraDiskInventory inventory) {
        Map<String, String> details = detailsForUrl(inventory);
        return volumeSetClient(clientFor(details));
    }

    AlletraVolumeSetClient volumeSetClient(AlletraWsapiClient client) {
        return new AlletraVolumeSetClient(client);
    }

    private Map<String, String> detailsForUrl(AlletraDiskInventory inventory) {
        AlletraDiskInventory.Disk disk = inventory.disks().get(0);
        Map<String, String> details = storagePoolDetailsDao.listDetailsKeyPairs(disk.poolId);
        if (details == null || details.get(AlletraWsapiHttpClient.API_URL_KEY) == null) {
            throw new CloudRuntimeException("Alletra/Primera pool is missing WSAPI details");
        }
        return details;
    }

    private AlletraWsapiClient clientFor(Map<String, String> details) {
        String url = AlletraNaming.canonicalApiUrl(details.get(AlletraWsapiHttpClient.API_URL_KEY));
        return clients.computeIfAbsent(url, key -> clientFactory.create(details));
    }

    private String detailValue(long volumeId, String key) {
        List<VolumeDetailVO> list = volumeDetailsDao.findDetails(volumeId, key);
        if (list == null || list.isEmpty()) {
            return null;
        }
        return list.get(0).getValue();
    }

    private void persistClonedVolume(Backup backup, Backup.VolumeInfo backupVolumeInfo, DiskOffering diskOffering,
            StoragePoolVO pool, String volumeUUID, String destVv, String wwn) {
        long size = backupVolumeInfo.getSize() != null ? backupVolumeInfo.getSize() : 0L;
        VolumeVO original = volumeDao.findByUuid(backupVolumeInfo.getUuid());
        if (original == null) {
            original = volumeDao.findByUuidIncludingRemoved(backupVolumeInfo.getUuid());
        }
        String volumeName = original != null && original.getName() != null ? original.getName()
                : backupVolumeInfo.getUuid();
        VolumeVO restored = new VolumeVO(Volume.Type.DATADISK, null, backup.getZoneId(),
                backup.getDomainId(), backup.getAccountId(), diskOffering.getId(), diskOffering.getProvisioningType(),
                size, backupVolumeInfo.getMinIops(), backupVolumeInfo.getMaxIops(), null);
        restored.setName("RestoredVol-" + volumeName);
        restored.setUpdated(new Date());
        restored.setUuid(volumeUUID);
        restored.setRemoved(null);
        restored.setDisplayVolume(true);
        restored.setPoolId(pool.getId());
        restored.setPoolType(pool.getPoolType());
        restored.setPath(AlletraNaming.fiberChannelPath(wwn, destVv));
        restored.setState(Volume.State.Copying);
        restored.setSize(size);
        restored.setDiskOfferingId(diskOffering.getId());
        restored.setFormat(Storage.ImageFormat.RAW);
        VolumeVO persisted = volumeDao.persist(restored);
        if (persisted == null) {
            throw new CloudRuntimeException("Unable to persist restored volume " + volumeUUID);
        }
        volumeDetailsDao.persist(new VolumeDetailVO(persisted.getId(), EXTERNAL_NAME, destVv, true));
        volumeDetailsDao.persist(new VolumeDetailVO(persisted.getId(), "path", persisted.getPath(), true));
    }

    private StoragePoolVO resolvePool(String dataStoreUuid) {
        if (dataStoreUuid == null || dataStoreUuid.isEmpty()) {
            return null;
        }
        StoragePoolVO pool = storagePoolDao.findByUuid(dataStoreUuid);
        if (pool != null) {
            return pool;
        }
        List<StoragePoolVO> named = storagePoolDao.findPoolByName(dataStoreUuid);
        if (named == null || named.isEmpty()) {
            return null;
        }
        return named.get(0);
    }

    /**
     * ACS {@code restoreBackupVolumeAndAttachToVM} passes the <em>target</em>
     * VM's ROOT pool. That is NFS when attaching an Alletra clone to a
     * TrueNAS guest. Prefer an Alletra/Primera pool: the given datastore if
     * it is one, else the original backup volume's pool.
     */
    StoragePoolVO resolveAlletraPool(String dataStoreUuid, Backup.VolumeInfo backupVolumeInfo) {
        StoragePoolVO pool = resolvePool(dataStoreUuid);
        if (pool != null && AlletraDiskInventory.isArrayProvider(pool.getStorageProviderName())) {
            return pool;
        }
        VolumeVO original = backupVolumeInfo == null ? null : volumeDao.findByUuid(backupVolumeInfo.getUuid());
        if (original == null && backupVolumeInfo != null) {
            original = volumeDao.findByUuidIncludingRemoved(backupVolumeInfo.getUuid());
        }
        if (original != null && original.getPoolId() != null) {
            StoragePoolVO fromOriginal = storagePoolDao.findById(original.getPoolId());
            if (fromOriginal != null && AlletraDiskInventory.isArrayProvider(fromOriginal.getStorageProviderName())) {
                LOGGER.info("Clone restore datastore {} is not Alletra; using original volume pool {}",
                        dataStoreUuid, fromOriginal);
                return fromOriginal;
            }
        }
        return null;
    }

    private static String cloneError(Throwable e) {
        StringBuilder sb = new StringBuilder();
        Throwable cur = e;
        while (cur != null) {
            String msg = cur.getMessage();
            if (msg != null && !msg.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append(": ");
                }
                sb.append(msg);
            }
            cur = cur.getCause();
        }
        return sb.length() == 0 ? e.toString() : sb.toString();
    }

    private String resolveParentVv(AlletraVolumeSetClient sets, Backup.VolumeInfo info) {
        VolumeVO original = volumeDao.findByUuid(info.getUuid());
        if (original == null) {
            original = volumeDao.findByUuidIncludingRemoved(info.getUuid());
        }
        String external = original == null ? null : detailValue(original.getId(), EXTERNAL_NAME);
        String wwn = original == null ? null : AlletraNaming.wwnFromPath(original.getPath());
        if (wwn == null) {
            wwn = AlletraNaming.wwnFromPath(info.getPath());
        }
        return sets.resolveVolumeName(external, wwn);
    }

    private String resolveVvName(AlletraVolumeSetClient sets, VolumeVO volume) {
        String external = detailValue(volume.getId(), EXTERNAL_NAME);
        String wwn = AlletraNaming.wwnFromPath(volume.getPath());
        return sets.resolveVolumeName(external, wwn);
    }

    private void refuseProductionDest(AlletraVolumeSetClient sets, AlletraBackupGeneration generation, String destVv) {
        if (sets.setContains(generation.getVvset(), destVv)) {
            throw new CloudRuntimeException("Refusing to copy onto production VV " + destVv
                    + " in vvset " + generation.getVvset() + ". In-place restore is restoreBackup, not clone.");
        }
    }

    private static long deviceIdOf(Backup.VolumeInfo info) {
        return info == null || info.getDeviceId() == null ? Long.MAX_VALUE : info.getDeviceId();
    }

    private static long deviceIdOf(VolumeVO volume) {
        return volume == null || volume.getDeviceId() == null ? Long.MAX_VALUE : volume.getDeviceId();
    }

    private BackupVO newBackupRow(VirtualMachine vm, String vvset) {
        BackupVO backup = new BackupVO();
        backup.setVmId(vm.getId());
        backup.setExternalId("{\"vvset\":\"" + vvset + "\",\"snaps\":[]}");
        backup.setType("FULL");
        backup.setDate(new Date());
        backup.setSize(0L);
        backup.setProtectedSize(0L);
        backup.setStatus(Backup.Status.BackingUp);
        backup.setBackupOfferingId(vm.getBackupOfferingId());
        backup.setAccountId(vm.getAccountId());
        backup.setDomainId(vm.getDomainId());
        backup.setZoneId(vm.getDataCenterId());
        backup.setName(backupManager.getBackupNameFromVM(vm));
        backup.setDetails(backupManager.getBackupDetailsFromVM(vm));
        return backup;
    }
}
