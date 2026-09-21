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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.cloud.storage.Volume;
import com.cloud.utils.exception.CloudRuntimeException;

/**
 * Ready ROOT + DATADISK volumes on one Primera/AlletraMP array. ISO/SWAP skipped.
 */
public final class AlletraDiskInventory {
    public static final Set<String> ARRAY_PROVIDERS;
    static {
        Set<String> providers = new LinkedHashSet<String>();
        providers.add("AlletraMP");
        providers.add("Primera");
        ARRAY_PROVIDERS = Collections.unmodifiableSet(providers);
    }

    public static final class Disk {
        public final long volumeId;
        public final String uuid;
        public final Volume.Type type;
        public final long poolId;
        public final String provider;
        public final String canonicalApiUrl;
        public final String vvName;
        public final String wwn;
        public final long sizeBytes;

        public Disk(long volumeId, String uuid, Volume.Type type, long poolId, String provider,
                String canonicalApiUrl, String vvName, String wwn, long sizeBytes) {
            this.volumeId = volumeId;
            this.uuid = uuid;
            this.type = type;
            this.poolId = poolId;
            this.provider = provider;
            this.canonicalApiUrl = canonicalApiUrl;
            this.vvName = vvName;
            this.wwn = wwn;
            this.sizeBytes = sizeBytes;
        }
    }

    private final List<Disk> disks;
    private final String canonicalApiUrl;

    private AlletraDiskInventory(List<Disk> disks, String canonicalApiUrl) {
        this.disks = Collections.unmodifiableList(disks);
        this.canonicalApiUrl = canonicalApiUrl;
    }

    public List<Disk> disks() {
        return disks;
    }

    public String canonicalApiUrl() {
        return canonicalApiUrl;
    }

    public List<String> vvNames() {
        List<String> names = new ArrayList<String>();
        for (Disk disk : disks) {
            names.add(disk.vvName);
        }
        return names;
    }

    public long protectedSizeBytes() {
        long sum = 0L;
        for (Disk disk : disks) {
            sum += disk.sizeBytes;
        }
        return sum;
    }

    public static boolean isDataDisk(Volume.Type type) {
        return Volume.Type.ROOT.equals(type) || Volume.Type.DATADISK.equals(type);
    }

    public static boolean isArrayProvider(String provider) {
        return provider != null && ARRAY_PROVIDERS.contains(provider);
    }

    public static AlletraDiskInventory ofReadyDataDisks(List<Disk> input) {
        if (input == null) {
            throw new CloudRuntimeException("VM has no volumes to back up");
        }
        List<Disk> data = new ArrayList<Disk>();
        for (Disk disk : input) {
            if (disk == null || disk.type == null) {
                continue;
            }
            if (Volume.Type.ISO.equals(disk.type) || Volume.Type.SWAP.equals(disk.type)) {
                continue;
            }
            if (!isDataDisk(disk.type)) {
                continue;
            }
            data.add(disk);
        }
        if (data.isEmpty()) {
            throw new CloudRuntimeException("VM has no Ready ROOT/DATADISK volumes on Primera/AlletraMP");
        }
        String url = data.get(0).canonicalApiUrl;
        String provider = data.get(0).provider;
        if (!isArrayProvider(provider)) {
            throw new CloudRuntimeException("Backup requires Primera or AlletraMP disks, found provider " + provider);
        }
        if (url == null || url.isEmpty()) {
            throw new CloudRuntimeException("Alletra/Primera pool is missing api_url");
        }
        for (Disk disk : data) {
            if (!isArrayProvider(disk.provider)) {
                throw new CloudRuntimeException("Mixed-pool VM: disk " + disk.uuid + " is on provider "
                        + disk.provider + ", not Primera/AlletraMP");
            }
            if (!url.equals(disk.canonicalApiUrl)) {
                throw new CloudRuntimeException("Mixed-array VM: disks span WSAPI URLs " + url + " and "
                        + disk.canonicalApiUrl);
            }
            if (disk.vvName == null || disk.vvName.isEmpty()) {
                throw new CloudRuntimeException("Volume " + disk.uuid + " has no Alletra VV name");
            }
        }
        return new AlletraDiskInventory(data, url);
    }
}
