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
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.annotations.Expose;

/**
 * Persisted on {@code backups.external_id} ({@code varchar(255)}). Only
 * {@code vvset}, {@code snapset}, {@code snaps[]} are written; member uuid
 * mapping is discovered from WSAPI {@code copyOf} on restore.
 */
public class AlletraBackupGeneration {
    public static final int MAX_EXTERNAL_ID = 255;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping()
            .excludeFieldsWithoutExposeAnnotation().create();
    private static final Pattern VVSET = Pattern.compile("\"vvset\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNAPSET = Pattern.compile("\"snapset\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SNAPS = Pattern.compile("\"snaps\"\\s*:\\s*\\[([^\\]]*)\\]");

    @Expose
    private String vvset;
    @Expose
    private String snapset;
    @Expose
    private List<String> snaps = new ArrayList<String>();
    private List<Member> members = new ArrayList<Member>();

    public static class Member {
        private String volumeUuid;
        private String vv;
        private String snap;

        public Member() {
        }

        public Member(String volumeUuid, String vv, String snap) {
            this.volumeUuid = volumeUuid;
            this.vv = vv;
            this.snap = snap;
        }

        public String getVolumeUuid() {
            return volumeUuid;
        }

        public void setVolumeUuid(String volumeUuid) {
            this.volumeUuid = volumeUuid;
        }

        public String getVv() {
            return vv;
        }

        public void setVv(String vv) {
            this.vv = vv;
        }

        public String getSnap() {
            return snap;
        }

        public void setSnap(String snap) {
            this.snap = snap;
        }
    }

    public String getVvset() {
        return vvset;
    }

    public void setVvset(String vvset) {
        this.vvset = vvset;
    }

    public String getSnapset() {
        return snapset;
    }

    public void setSnapset(String snapset) {
        this.snapset = snapset;
    }

    public List<String> getSnaps() {
        return snaps == null ? Collections.emptyList() : snaps;
    }

    public void setSnaps(List<String> snaps) {
        this.snaps = snaps == null ? new ArrayList<String>() : snaps;
    }

    public List<Member> getMembers() {
        return members == null ? Collections.emptyList() : members;
    }

    public void setMembers(List<Member> members) {
        this.members = members == null ? new ArrayList<Member>() : members;
    }

    public List<String> snapNamesForDelete() {
        if (snaps != null && !snaps.isEmpty()) {
            return new ArrayList<String>(snaps);
        }
        List<String> names = new ArrayList<String>();
        if (members != null) {
            for (Member m : members) {
                if (m != null && m.getSnap() != null && !m.getSnap().isEmpty()) {
                    names.add(m.getSnap());
                }
            }
        }
        return names;
    }

    public String toJson() {
        if (vvset == null || vvset.isEmpty()) {
            throw new IllegalArgumentException("generation missing vvset");
        }
        if (snapNamesForDelete().isEmpty()) {
            throw new IllegalArgumentException("generation has no snap names");
        }
        AlletraBackupGeneration compact = new AlletraBackupGeneration();
        compact.setVvset(vvset);
        compact.setSnapset(snapset);
        compact.setSnaps(snapNamesForDelete());
        String json = GSON.toJson(compact);
        if (json.length() > MAX_EXTERNAL_ID) {
            throw new IllegalArgumentException("generation JSON exceeds backups.external_id ("
                    + MAX_EXTERNAL_ID + "): " + json.length());
        }
        return json;
    }

    public static AlletraBackupGeneration fromJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new IllegalArgumentException("backup externalId is empty");
        }
        try {
            AlletraBackupGeneration gen = GSON.fromJson(json, AlletraBackupGeneration.class);
            if (isUsable(gen)) {
                return gen;
            }
        } catch (JsonParseException e) {
            AlletraBackupGeneration salvaged = salvageTruncated(json);
            if (salvaged != null) {
                return salvaged;
            }
            throw new IllegalArgumentException("backup externalId is not an Alletra generation: " + json, e);
        }
        AlletraBackupGeneration salvaged = salvageTruncated(json);
        if (salvaged != null) {
            return salvaged;
        }
        throw new IllegalArgumentException("backup externalId is not an Alletra generation: " + json);
    }

    static AlletraBackupGeneration salvageTruncated(String json) {
        Matcher vv = VVSET.matcher(json);
        Matcher snaps = SNAPS.matcher(json);
        if (!vv.find() || !snaps.find()) {
            return null;
        }
        AlletraBackupGeneration gen = new AlletraBackupGeneration();
        gen.setVvset(vv.group(1));
        Matcher ss = SNAPSET.matcher(json);
        if (ss.find()) {
            gen.setSnapset(ss.group(1));
        }
        List<String> names = new ArrayList<String>();
        Matcher one = Pattern.compile("\"([^\"]+)\"").matcher(snaps.group(1));
        while (one.find()) {
            names.add(one.group(1));
        }
        gen.setSnaps(names);
        return isUsable(gen) ? gen : null;
    }

    private static boolean isUsable(AlletraBackupGeneration gen) {
        return gen != null && gen.getVvset() != null && !gen.getVvset().isEmpty()
                && !gen.snapNamesForDelete().isEmpty();
    }

    public static AlletraBackupGeneration of(String vvset, String snapset, List<Member> members) {
        AlletraBackupGeneration gen = new AlletraBackupGeneration();
        gen.setVvset(vvset);
        gen.setSnapset(snapset);
        List<Member> copy = members == null ? new ArrayList<Member>() : new ArrayList<Member>(members);
        gen.setMembers(copy);
        List<String> snaps = new ArrayList<String>();
        for (Member m : copy) {
            if (m != null && m.getSnap() != null && !m.getSnap().isEmpty()) {
                snaps.add(m.getSnap());
            }
        }
        gen.setSnaps(snaps);
        return gen;
    }
}
