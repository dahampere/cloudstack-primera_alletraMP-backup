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

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * VV-set membership, CG snapshot, member-snap discovery, delete, promote.
 * Never exports the set.
 */
public class AlletraVolumeSetClient {
    public static final int ACTION_ADD_MEMBERS = 1;
    public static final int ACTION_REMOVE_MEMBERS = 2;
    public static final int ACTION_PROMOTE_VIRTUAL_COPY = 4;
    public static final long BYTES_IN_MIB = 1048576L;
    private static final long TASK_WAIT_MS = 10L * 60L * 1000L;
    private static final Logger LOGGER = LogManager.getLogger(AlletraVolumeSetClient.class);

    private final AlletraWsapiClient wsapi;

    public AlletraVolumeSetClient(AlletraWsapiClient wsapi) {
        this.wsapi = wsapi;
    }

    public String canonicalUrl() {
        return wsapi.canonicalUrl();
    }

    public boolean setExists(String name) {
        return getSet(name) != null;
    }

    public JsonNode getSet(String name) {
        return wsapi.get("/volumesets/" + name);
    }

    public void createEmptySet(String name, String comment) {
        AlletraNaming.requireGenerated(name);
        if (setExists(name)) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("name", name);
        body.put("setmembers", new ArrayList<String>());
        if (comment != null) {
            body.put("comment", comment);
        }
        wsapi.post("/volumesets", body);
        LOGGER.info("Created VV-set {} (not exported)", name);
    }

    public void deleteSet(String name) {
        if (name == null || name.isEmpty()) {
            return;
        }
        wsapi.delete("/volumesets/" + name);
    }

    public List<String> getMembers(String name) {
        JsonNode set = getSet(name);
        if (set == null) {
            throw new CloudRuntimeException("VV-set not found: " + name);
        }
        return stringList(set.get("setmembers"));
    }

    public ReconcileResult reconcile(String vvset, Collection<String> desiredVvNames) {
        if (!setExists(vvset)) {
            createEmptySet(vvset, "ACS alletramp");
        }
        List<String> current = getMembers(vvset);
        Set<String> desired = new LinkedHashSet<String>(desiredVvNames);
        List<String> removed = new ArrayList<String>();
        List<String> added = new ArrayList<String>();
        for (String member : current) {
            if (!desired.contains(member)) {
                changeMembers(vvset, ACTION_REMOVE_MEMBERS, List.of(member));
                removed.add(member);
            }
        }
        Set<String> afterRemove = new LinkedHashSet<String>(getMembers(vvset));
        for (String want : desired) {
            if (!afterRemove.contains(want)) {
                try {
                    changeMembers(vvset, ACTION_ADD_MEMBERS, List.of(want));
                } catch (RuntimeException e) {
                    String msg = e.getMessage() == null ? "" : e.getMessage();
                    if (msg.contains("already belongs") || msg.contains("\"code\":29")) {
                        List<String> owners = setsContaining(want);
                        if (owners.contains(vvset)) {
                            LOGGER.info("VV {} already in target set {}", want, vvset);
                        } else {
                            throw new CloudRuntimeException("VV " + want + " already belongs to VV set "
                                    + owners + " (Alletra allows one set per VV). Delete that leftover set "
                                    + "(not the VVs), then retry. Target set is " + vvset + ".", e);
                        }
                    } else {
                        throw e;
                    }
                }
                added.add(want);
            }
        }
        List<String> finalMembers = getMembers(vvset);
        if (finalMembers.size() != desired.size() || !new LinkedHashSet<String>(finalMembers).containsAll(desired)) {
            throw new CloudRuntimeException("VV-set " + vvset + " members " + finalMembers
                    + " do not match ACS disk list " + desired);
        }
        return new ReconcileResult(added, removed, finalMembers);
    }

    /**
     * CG snapshot of the set, then discover member snap names from WSAPI.
     * On any failure after the POST, delete leftover snaps so there is no half generation.
     */
    public AlletraBackupGeneration createCgSnapshot(String vvset, String snapsetName,
            List<AlletraDiskInventory.Disk> disks) {
        AlletraNaming.requireGenerated(snapsetName);
        String pattern = AlletraNaming.memberSnapPattern(snapsetName);
        List<String> desired = new ArrayList<String>();
        for (AlletraDiskInventory.Disk disk : disks) {
            desired.add(disk.vvName);
        }
        AlletraWsapiClient.Result result;
        try {
            Map<String, Object> parameters = new LinkedHashMap<String, Object>();
            parameters.put("name", pattern);
            parameters.put("addToSet", snapsetName);
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("action", "createSnapshot");
            body.put("parameters", parameters);
            result = wsapi.post("/volumesets/" + vvset, body);
        } catch (RuntimeException e) {
            throw new CloudRuntimeException("CG snapshot of VV-set " + vvset + " failed", e);
        }
        String actualSnapset = snapsetNameFromResponse(result, vvset, snapsetName);
        try {
            JsonNode snapset = waitForSet(actualSnapset);
            List<String> snapNames = stringList(snapset == null ? null : snapset.get("setmembers"));
            if (snapNames.isEmpty()) {
                throw new CloudRuntimeException("CG snapshot " + actualSnapset + " returned no member snaps");
            }
            if (snapNames.size() != disks.size()) {
                throw new CloudRuntimeException("CG snapshot " + actualSnapset + " has " + snapNames.size()
                        + " member snaps, expected " + disks.size());
            }
            List<AlletraBackupGeneration.Member> members = mapSnapsToDisks(disks, snapNames);
            return AlletraBackupGeneration.of(vvset, actualSnapset, members);
        } catch (RuntimeException e) {
            LOGGER.error("CG snapshot {} failed after create; deleting leftover snaps", actualSnapset, e);
            deleteSnapsetQuietly(actualSnapset);
            throw e instanceof CloudRuntimeException ? (CloudRuntimeException) e
                    : new CloudRuntimeException("CG snapshot of VV-set " + vvset + " failed", e);
        }
    }

    public void deleteGeneration(AlletraBackupGeneration generation) {
        // Alletra MP lab: DELETE /volumes/{snap} while the snap is still a
        // snapset member returns 34 IN_USE. Remove the set first (members stay),
        // then delete the snap VVs.
        if (generation.getSnapset() != null) {
            wsapi.delete("/volumesets/" + generation.getSnapset());
        }
        List<String> remaining = new ArrayList<String>();
        for (String snap : generation.snapNamesForDelete()) {
            wsapi.delete("/volumes/" + snap);
            if (getVolume(snap) != null) {
                remaining.add(snap);
            }
        }
        if (!remaining.isEmpty()) {
            throw new CloudRuntimeException("Failed to delete all snaps of generation; leftover: " + remaining);
        }
        if (generation.getSnapset() != null && getSet(generation.getSnapset()) != null) {
            throw new CloudRuntimeException("Failed to delete snapset " + generation.getSnapset());
        }
    }

    /**
     * Promote every snap onto its parent VV. Stops at the first failure (VM
     * must stay Stopped). Does not un-promote snaps that already succeeded.
     */
    public void revertGeneration(AlletraBackupGeneration generation) {
        List<String> snaps = generation.snapNamesForDelete();
        List<String> done = new ArrayList<String>();
        for (String snap : snaps) {
            try {
                promote(snap);
                done.add(snap);
            } catch (RuntimeException e) {
                throw new CloudRuntimeException("In-place restore failed after promoting " + done.size()
                        + " of " + snaps.size() + " snaps (succeeded=" + done + ", failed=" + snap
                        + "). Leave the VM Stopped; do not start it.", e);
            }
        }
    }

    /**
     * Physical copy of a snap onto {@code destVv}. Never promotes the parent.
     * Online copy creates dest (clone restore to a new ACS volume). Offline
     * copy overwrites an existing dest (create-instance-from-backup onto the
     * new VM's already-prepared VVs).
     */
    public JsonNode physicalCopy(String sourceSnap, String destVv, String destCpg, String snapCpg,
            boolean destExists) {
        if (sourceSnap == null || sourceSnap.isEmpty()) {
            throw new CloudRuntimeException("physical copy source snap is empty");
        }
        AlletraNaming.requireGenerated(destVv);
        if (getVolume(sourceSnap) == null) {
            throw new CloudRuntimeException("Source snap not found for clone restore: " + sourceSnap);
        }
        JsonNode dest = getVolume(destVv);
        if (destExists) {
            if (dest == null) {
                throw new CloudRuntimeException("Clone restore dest VV does not exist: " + destVv);
            }
        } else if (dest != null) {
            throw new CloudRuntimeException("Clone restore dest VV already exists: " + destVv);
        }
        Map<String, Object> parameters = new LinkedHashMap<String, Object>();
        parameters.put("destVolume", destVv);
        if (destExists) {
            parameters.put("online", Boolean.FALSE);
            parameters.put("priority", 1);
        } else {
            if (destCpg == null || destCpg.isEmpty()) {
                JsonNode source = getVolume(sourceSnap);
                destCpg = source == null ? null : source.path("userCPG").asText(null);
            }
            if (destCpg == null || destCpg.isEmpty()) {
                throw new CloudRuntimeException("Online clone restore requires dest CPG");
            }
            parameters.put("online", Boolean.TRUE);
            parameters.put("destCPG", destCpg);
            if (snapCpg != null && !snapCpg.isEmpty()) {
                parameters.put("snapCPG", snapCpg);
            }
            // WSAPI 29: "-online requires -tpvv or -reduce". Match the source
            // snap (3 = reduce/DECO). ACS guest size can be <16 GiB while the
            // array VV is already 16 GiB.
            JsonNode source = getVolume(sourceSnap);
            int provisioning = source == null ? -1 : source.path("provisioningType").asInt(-1);
            if (provisioning == 3) {
                parameters.put("tpvv", Boolean.FALSE);
                parameters.put("reduce", Boolean.TRUE);
            } else {
                parameters.put("tpvv", Boolean.TRUE);
                parameters.put("reduce", Boolean.FALSE);
            }
        }
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("action", "createPhysicalCopy");
        body.put("parameters", parameters);
        AlletraWsapiClient.Result result;
        try {
            result = wsapi.post("/volumes/" + sourceSnap, body);
        } catch (RuntimeException e) {
            throw new CloudRuntimeException("Physical copy of snap " + sourceSnap + " to " + destVv + " failed", e);
        }
        String taskId = taskId(result == null ? null : result.body);
        if (taskId != null) {
            waitForTask(taskId, "copy " + sourceSnap + " to " + destVv);
        }
        JsonNode copied = getVolume(destVv);
        if (copied == null) {
            throw new CloudRuntimeException("Physical copy reported success but dest VV is missing: " + destVv);
        }
        LOGGER.info("Physical copy of snap {} to {} (online={})", sourceSnap, destVv, !destExists);
        return copied;
    }

    public void deleteVolumeQuietly(String vvName) {
        if (vvName == null || vvName.isEmpty()) {
            return;
        }
        try {
            wsapi.delete("/volumes/" + vvName);
        } catch (RuntimeException e) {
            LOGGER.warn("Could not delete leftover clone VV {}: {}", vvName, e.getMessage());
        }
    }

    /**
     * Snap in this generation whose {@code copyOf} is {@code parentVv}.
     */
    public String snapForParent(AlletraBackupGeneration generation, String parentVv) {
        if (parentVv == null || parentVv.isEmpty()) {
            throw new CloudRuntimeException("Cannot map clone restore: parent VV name is empty");
        }
        List<String> snaps = generation.snapNamesForDelete();
        for (String snap : snaps) {
            JsonNode vol = getVolume(snap);
            if (vol != null && parentVv.equals(vol.path("copyOf").asText(null))) {
                return snap;
            }
        }
        throw new CloudRuntimeException("No snap in generation maps to parent VV " + parentVv
                + " (snaps=" + snaps + ")");
    }

    public boolean setContains(String vvset, String vvName) {
        if (vvset == null || vvset.isEmpty() || vvName == null || !setExists(vvset)) {
            return false;
        }
        return getMembers(vvset).contains(vvName);
    }

    public String wwnOf(JsonNode volume) {
        if (volume == null) {
            return null;
        }
        String wwn = volume.path("wwn").asText(null);
        return wwn == null || wwn.isEmpty() ? null : wwn;
    }

    public JsonNode getVolume(String name) {
        return wsapi.get("/volumes/" + name);
    }

    public JsonNode findVolumeByWwn(String wwn) {
        if (wwn == null || wwn.isEmpty()) {
            return null;
        }
        JsonNode node = queryVolume("wwn EQ " + wwn);
        if (node == null && !wwn.equals(wwn.toUpperCase())) {
            node = queryVolume("wwn EQ " + wwn.toUpperCase());
        }
        if (node == null && !wwn.equals(wwn.toLowerCase())) {
            node = queryVolume("wwn EQ " + wwn.toLowerCase());
        }
        return node;
    }

    public String resolveVolumeName(String externalName, String wwn) {
        if (externalName != null && !externalName.isEmpty()) {
            JsonNode vol = getVolume(externalName);
            if (vol != null && vol.has("name")) {
                return vol.get("name").asText();
            }
        }
        JsonNode byWwn = findVolumeByWwn(wwn);
        if (byWwn != null && byWwn.has("name")) {
            return byWwn.get("name").asText();
        }
        throw new CloudRuntimeException("Unable to resolve Alletra VV name (external_name=" + externalName
                + ", wwn=" + wwn + ")");
    }

    public long snapCowBytes(String snapName) {
        JsonNode vol = getVolume(snapName);
        if (vol == null) {
            return 0L;
        }
        JsonNode space = vol.get("snapshotSpace");
        if (space != null && space.has("usedMiB")) {
            return space.get("usedMiB").asLong() * BYTES_IN_MIB;
        }
        if (vol.has("totalUsedMiB")) {
            return vol.get("totalUsedMiB").asLong() * BYTES_IN_MIB;
        }
        return 0L;
    }

    public Pair<Long, Long> cpgCapacity(String cpgName) {
        if (cpgName == null || cpgName.isEmpty()) {
            return new Pair<Long, Long>(0L, 0L);
        }
        JsonNode cpg = wsapi.get("/cpgs/" + cpgName);
        if (cpg == null) {
            return new Pair<Long, Long>(0L, 0L);
        }
        long used = 0L;
        long total = 0L;
        JsonNode usr = cpg.get("usrUsage");
        if (usr != null && usr.has("rawUsedMiB")) {
            used = usr.get("rawUsedMiB").asLong() * BYTES_IN_MIB;
        }
        JsonNode sdGrowth = cpg.get("sDGrowth");
        if (sdGrowth != null && sdGrowth.has("limitMiB")) {
            total = sdGrowth.get("limitMiB").asLong() * BYTES_IN_MIB;
        }
        if (total == 0L && cpg.has("totalSpaceMiB")) {
            total = cpg.get("totalSpaceMiB").asLong() * BYTES_IN_MIB;
        }
        return new Pair<Long, Long>(used, total);
    }

    public static String lastPathSegment(String location) {
        if (location == null || location.isEmpty()) {
            return null;
        }
        try {
            String path = URI.create(location).getPath();
            if (path == null || path.isEmpty()) {
                return null;
            }
            int slash = path.lastIndexOf('/');
            return slash >= 0 ? path.substring(slash + 1) : path;
        } catch (IllegalArgumentException e) {
            int slash = location.lastIndexOf('/');
            return slash >= 0 ? location.substring(slash + 1) : location;
        }
    }

    List<String> setsContaining(String vvName) {
        List<String> owners = new ArrayList<String>();
        JsonNode list = wsapi.get("/volumesets");
        JsonNode members = list == null ? null : list.get("members");
        if (members == null || !members.isArray()) {
            return owners;
        }
        for (JsonNode set : members) {
            if (set == null) {
                continue;
            }
            String name = set.path("name").asText(null);
            if (name == null) {
                continue;
            }
            if (stringList(set.get("setmembers")).contains(vvName)) {
                owners.add(name);
            }
        }
        return owners;
    }

    private void changeMembers(String vvset, int action, List<String> members) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("action", action);
        body.put("setmembers", members);
        wsapi.put("/volumesets/" + vvset, body);
    }

    private void promote(String snapName) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("action", ACTION_PROMOTE_VIRTUAL_COPY);
        body.put("online", Boolean.TRUE);
        body.put("priority", 2);
        AlletraWsapiClient.Result result = wsapi.put("/volumes/" + snapName, body);
        String taskId = taskId(result.body);
        if (taskId != null) {
            waitForTask(taskId, "promote " + snapName);
        }
    }

    private String taskId(JsonNode body) {
        if (body == null) {
            return null;
        }
        if (body.has("taskid")) {
            return body.get("taskid").asText();
        }
        if (body.has("id")) {
            return body.get("id").asText();
        }
        return null;
    }

    private void waitForTask(String taskId, String description) {
        long deadline = System.currentTimeMillis() + TASK_WAIT_MS;
        JsonNode status = null;
        while (System.currentTimeMillis() <= deadline) {
            status = wsapi.get("/tasks/" + taskId + "?view=excludeDetail");
            if (status != null && isFinished(status)) {
                if (!isSuccess(status)) {
                    throw new CloudRuntimeException(description + " failed, task " + taskId + ": " + status);
                }
                return;
            }
            try {
                Thread.sleep(2000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CloudRuntimeException(description + " interrupted", e);
            }
        }
        throw new CloudRuntimeException(description + " timed out, last status=" + status);
    }

    private boolean isFinished(JsonNode status) {
        if (status.has("finished")) {
            return status.get("finished").asBoolean();
        }
        int code = status.has("status") ? status.get("status").asInt(-1) : -1;
        // PrimeraTaskStatus: 1=DONE, 2=ACTIVE, 3=CANCELLED, 4=FAILED
        return code != 2 && code != -1;
    }

    private boolean isSuccess(JsonNode status) {
        int code = status.has("status") ? status.get("status").asInt(-1) : -1;
        if (code == 3 || code == 4) {
            return false;
        }
        return code == 1 || !status.has("status");
    }

    private JsonNode waitForSet(String name) {
        JsonNode set = getSet(name);
        if (set != null) {
            return set;
        }
        long deadline = System.currentTimeMillis() + 30_000L;
        while (System.currentTimeMillis() <= deadline) {
            try {
                Thread.sleep(500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            set = getSet(name);
            if (set != null) {
                return set;
            }
        }
        return getSet(name);
    }

    private void deleteSnapsetQuietly(String snapset) {
        try {
            JsonNode set = getSet(snapset);
            List<String> snaps = set == null ? new ArrayList<String>() : stringList(set.get("setmembers"));
            // Alletra MP: DELETE /volumes/{snap} while the snap is still a
            // snapset member returns 34 IN_USE. Drop the set first.
            wsapi.delete("/volumesets/" + snapset);
            for (String snap : snaps) {
                wsapi.delete("/volumes/" + snap);
            }
        } catch (RuntimeException e) {
            LOGGER.warn("Cleanup of failed generation {} was incomplete: {}", snapset, e.getMessage());
        }
    }

    private List<AlletraBackupGeneration.Member> mapSnapsToDisks(List<AlletraDiskInventory.Disk> disks,
            List<String> snapNames) {
        List<String> remaining = new ArrayList<String>(snapNames);
        List<AlletraBackupGeneration.Member> members = new ArrayList<AlletraBackupGeneration.Member>();
        for (AlletraDiskInventory.Disk disk : disks) {
            String match = null;
            String prefix = disk.vvName + "-@";
            for (String snap : remaining) {
                if (snap.startsWith(prefix) && snap.endsWith("@")) {
                    match = snap;
                    break;
                }
            }
            if (match == null) {
                for (String snap : remaining) {
                    JsonNode vol = getVolume(snap);
                    if (vol != null && vol.has("copyOf") && disk.vvName.equals(vol.get("copyOf").asText())) {
                        match = snap;
                        break;
                    }
                }
            }
            if (match == null) {
                throw new CloudRuntimeException("No member snap found for VV " + disk.vvName + " in " + snapNames);
            }
            remaining.remove(match);
            members.add(new AlletraBackupGeneration.Member(disk.uuid, disk.vvName, match));
        }
        if (!remaining.isEmpty()) {
            throw new CloudRuntimeException("Unmapped member snaps in generation: " + remaining);
        }
        return members;
    }

    private JsonNode queryVolume(String query) {
        String encoded = "%22" + query.replace(" ", "%20") + "%22";
        JsonNode node = wsapi.get("/volumes?query=" + encoded);
        if (node == null) {
            return null;
        }
        if (node.has("members") && node.get("members").isArray()) {
            if (node.get("members").size() == 0) {
                return null;
            }
            return node.get("members").get(0);
        }
        if (node.has("name")) {
            return node;
        }
        return node;
    }

    /**
     * Alletra MP lab (10.5.60.36): POST body links are
     * {@code rel=self} → parent vvset, {@code rel=vvsetContainingSnapshots} → addToSet.
     * Do not take {@code self} / Location if it names the production set.
     */
    private String snapsetNameFromResponse(AlletraWsapiClient.Result result, String parentVvset, String requested) {
        String fromRel = lastPathSegment(linkHref(result == null ? null : result.body, "vvsetContainingSnapshots"));
        if (usableSnapset(fromRel, parentVvset)) {
            return fromRel;
        }
        String fromLoc = lastPathSegment(result == null ? null : result.location);
        if (usableSnapset(fromLoc, parentVvset)) {
            return fromLoc;
        }
        return requested;
    }

    private static boolean usableSnapset(String name, String parentVvset) {
        return name != null && !name.isEmpty() && !name.equals(parentVvset);
    }

    static String linkHref(JsonNode body, String rel) {
        if (body == null || !body.has("links") || !body.get("links").isArray()) {
            return null;
        }
        for (JsonNode link : body.get("links")) {
            if (link != null && rel.equals(link.path("rel").asText(null))) {
                String href = link.path("href").asText(null);
                return href == null || href.isEmpty() ? null : href;
            }
        }
        return null;
    }

    private static List<String> stringList(JsonNode node) {
        List<String> out = new ArrayList<String>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode n : node) {
            if (n != null && !n.isNull()) {
                out.add(n.asText());
            }
        }
        return out;
    }

    public static final class ReconcileResult {
        public final List<String> added;
        public final List<String> removed;
        public final List<String> members;

        public ReconcileResult(List<String> added, List<String> removed, List<String> members) {
            this.added = added;
            this.removed = removed;
            this.members = members;
        }
    }
}
