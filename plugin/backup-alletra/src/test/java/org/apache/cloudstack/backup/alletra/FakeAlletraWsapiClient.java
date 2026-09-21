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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.cloud.utils.exception.CloudRuntimeException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * In-memory WSAPI for unit tests. Never treats a volumeset as exported.
 */
public class FakeAlletraWsapiClient implements AlletraWsapiClient {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String url;
    private final Map<String, ObjectNode> sets = new LinkedHashMap<String, ObjectNode>();
    private final Map<String, ObjectNode> volumes = new LinkedHashMap<String, ObjectNode>();
    private int snapCount = 0;
    private boolean failNextSnapshot;
    private int failPromoteOn = -1;
    private int promoteCount;
    private boolean snapshotCreatesNoMembers;
    private boolean failNextCopy;
    private final List<String> exportedSets = new ArrayList<String>();
    private final List<String> copiedTo = new ArrayList<String>();

    public FakeAlletraWsapiClient(String url) {
        this.url = AlletraNaming.canonicalApiUrl(url);
    }

    public void addVolume(String name, String wwn) {
        ObjectNode vol = MAPPER.createObjectNode();
        vol.put("name", name);
        vol.put("wwn", wwn);
        volumes.put(name, vol);
    }

    public void failNextSnapshot() {
        failNextSnapshot = true;
    }

    public void failPromoteOn(int n) {
        failPromoteOn = n;
        promoteCount = 0;
    }

    public void snapshotCreatesNoMembers() {
        snapshotCreatesNoMembers = true;
    }

    public boolean hasVolume(String name) {
        return volumes.containsKey(name);
    }

    public boolean hasSet(String name) {
        return sets.containsKey(name);
    }

    public List<String> exportedSets() {
        return exportedSets;
    }

    public int promoteCount() {
        return promoteCount;
    }

    public List<String> copiedTo() {
        return copiedTo;
    }

    public void failNextCopy() {
        failNextCopy = true;
    }

    @Override
    public String canonicalUrl() {
        return url;
    }

    @Override
    public JsonNode get(String path) {
        if (path.equals("/volumesets") || path.startsWith("/volumesets?")) {
            ObjectNode wrapper = MAPPER.createObjectNode();
            ArrayNode members = wrapper.putArray("members");
            for (ObjectNode set : sets.values()) {
                members.add(set);
            }
            wrapper.put("total", sets.size());
            return wrapper;
        }
        if (path.startsWith("/volumesets/")) {
            return sets.get(path.substring("/volumesets/".length()));
        }
        if (path.startsWith("/volumes?query=")) {
            return queryVolume(path);
        }
        if (path.startsWith("/volumes/")) {
            return volumes.get(path.substring("/volumes/".length()));
        }
        if (path.startsWith("/cpgs/")) {
            ObjectNode cpg = MAPPER.createObjectNode();
            cpg.put("name", path.substring("/cpgs/".length()));
            ObjectNode usr = cpg.putObject("usrUsage");
            usr.put("rawUsedMiB", 10);
            ObjectNode growth = cpg.putObject("sDGrowth");
            growth.put("limitMiB", 100);
            return cpg;
        }
        return null;
    }

    @Override
    public Result post(String path, Object body) {
        JsonNode json = MAPPER.valueToTree(body);
        if ("/volumesets".equals(path)) {
            String name = json.get("name").asText();
            ObjectNode set = MAPPER.createObjectNode();
            set.put("name", name);
            set.set("setmembers", MAPPER.createArrayNode());
            sets.put(name, set);
            return new Result(set, "/volumesets/" + name);
        }
        if (path.startsWith("/volumesets/")) {
            String vvset = path.substring("/volumesets/".length());
            if (json.has("action") && "createSnapshot".equals(json.get("action").asText())) {
                if (failNextSnapshot) {
                    failNextSnapshot = false;
                    throw new CloudRuntimeException("injected snapshot failure");
                }
                JsonNode params = json.get("parameters");
                String pattern = params.get("name").asText();
                if (!pattern.contains("@count@") && !pattern.contains("@vvname@")) {
                    throw new CloudRuntimeException(
                            "WSAPI POST failed HTTP 400 {\"code\":137,\"desc\":\"Invalid volume pattern specified\"}");
                }
                String snapset = params.has("addToSet") ? params.get("addToSet").asText() : pattern;
                snapCount++;
                ArrayNode members = MAPPER.createArrayNode();
                ObjectNode source = sets.get(vvset);
                if (source == null) {
                    throw new CloudRuntimeException("vvset not found: " + vvset);
                }
                if (!snapshotCreatesNoMembers) {
                    int index = 0;
                    for (JsonNode member : source.get("setmembers")) {
                        String vv = member.asText();
                        String snap = pattern.replace("@count@", String.valueOf(index)).replace("@vvname@", vv);
                        index++;
                        ObjectNode snapVol = MAPPER.createObjectNode();
                        snapVol.put("name", snap);
                        snapVol.put("copyOf", vv);
                        snapVol.put("provisioningType", 3);
                        snapVol.put("userCPG", "SSD_r6");
                        ObjectNode space = snapVol.putObject("snapshotSpace");
                        space.put("usedMiB", 1);
                        volumes.put(snap, snapVol);
                        members.add(snap);
                    }
                }
                ObjectNode set = MAPPER.createObjectNode();
                set.put("name", snapset);
                set.set("setmembers", members);
                sets.put(snapset, set);
                ObjectNode response = MAPPER.createObjectNode();
                ArrayNode links = response.putArray("links");
                ObjectNode self = links.addObject();
                self.put("href", "https://array.example/api/v1/volumesets/" + vvset);
                self.put("rel", "self");
                ObjectNode containing = links.addObject();
                containing.put("href", "https://array.example/api/v1/volumesets/" + snapset);
                containing.put("rel", "vvsetContainingSnapshots");
                // Location of the POST is the parent set (rel=self). Snapset is the other link.
                return new Result(response, "/volumesets/" + vvset);
            }
        }
        if (path.startsWith("/volumes/")) {
            String source = path.substring("/volumes/".length());
            if (!volumes.containsKey(source)) {
                throw new CloudRuntimeException("source volume not found: " + source);
            }
            if (json.has("action") && "createPhysicalCopy".equals(json.get("action").asText())) {
                if (failNextCopy) {
                    failNextCopy = false;
                    throw new CloudRuntimeException("injected copy failure");
                }
                JsonNode params = json.get("parameters");
                String dest = params.get("destVolume").asText();
                boolean online = params.path("online").asBoolean(false);
                if (online && !params.path("tpvv").asBoolean(false) && !params.path("reduce").asBoolean(false)) {
                    throw new CloudRuntimeException(
                            "WSAPI POST failed HTTP 400 {\"code\":29,\"desc\":\"createvvcopy: -online requires -tpvv or -reduce\"}");
                }
                if (online && volumes.containsKey(dest)) {
                    throw new CloudRuntimeException("dest already exists for online copy: " + dest);
                }
                if (!online && !volumes.containsKey(dest)) {
                    throw new CloudRuntimeException("dest missing for offline copy: " + dest);
                }
                if (!volumes.containsKey(dest)) {
                    ObjectNode destVol = MAPPER.createObjectNode();
                    destVol.put("name", dest);
                    destVol.put("wwn", "WWN-" + dest);
                    destVol.put("copyOf", source);
                    volumes.put(dest, destVol);
                }
                copiedTo.add(dest);
                ObjectNode ok = MAPPER.createObjectNode();
                ok.put("status", 1);
                return new Result(ok, "/volumes/" + dest);
            }
        }
        throw new CloudRuntimeException("unsupported POST " + path);
    }

    @Override
    public Result put(String path, Object body) {
        JsonNode json = MAPPER.valueToTree(body);
        if (path.startsWith("/volumesets/")) {
            String name = path.substring("/volumesets/".length());
            ObjectNode set = sets.get(name);
            if (set == null) {
                throw new CloudRuntimeException("vvset not found: " + name);
            }
            int action = json.get("action").asInt();
            ArrayNode members = (ArrayNode) set.get("setmembers");
            for (JsonNode m : json.get("setmembers")) {
                if (action == AlletraVolumeSetClient.ACTION_ADD_MEMBERS) {
                    String vv = m.asText();
                    for (Map.Entry<String, ObjectNode> e : sets.entrySet()) {
                        if (e.getKey().equals(name)) {
                            continue;
                        }
                        List<String> other = new ArrayList<String>();
                        for (JsonNode n : e.getValue().withArray("setmembers")) {
                            other.add(n.asText());
                        }
                        if (other.contains(vv)) {
                            throw new CloudRuntimeException(
                                    "WSAPI PUT failed HTTP 400 {\"code\":29,\"desc\":\"VV " + vv
                                            + " already belongs to a VV set\"}");
                        }
                    }
                    members.add(vv);
                } else if (action == AlletraVolumeSetClient.ACTION_REMOVE_MEMBERS) {
                    ArrayNode next = MAPPER.createArrayNode();
                    for (JsonNode existing : members) {
                        if (!existing.asText().equals(m.asText())) {
                            next.add(existing);
                        }
                    }
                    set.set("setmembers", next);
                    members = next;
                }
            }
            return new Result(set, null);
        }
        if (path.startsWith("/volumes/")) {
            if (json.has("action") && json.get("action").asInt() == AlletraVolumeSetClient.ACTION_PROMOTE_VIRTUAL_COPY) {
                promoteCount++;
                if (failPromoteOn > 0 && promoteCount == failPromoteOn) {
                    throw new CloudRuntimeException("injected promote failure");
                }
                ObjectNode ok = MAPPER.createObjectNode();
                ok.put("status", 1);
                return new Result(ok, null);
            }
        }
        throw new CloudRuntimeException("unsupported PUT " + path);
    }

    @Override
    public void delete(String path) {
        if (path.startsWith("/volumesets/")) {
            sets.remove(path.substring("/volumesets/".length()));
            return;
        }
        if (path.startsWith("/volumes/")) {
            volumes.remove(path.substring("/volumes/".length()));
        }
    }

    @Override
    public void close() {
    }

    private JsonNode queryVolume(String path) {
        String query = path.substring(path.indexOf("query=") + 6).replace("%22", "").replace("%20", " ");
        if (query.startsWith("wwn EQ ")) {
            String wwn = query.substring("wwn EQ ".length());
            ObjectNode wrapper = MAPPER.createObjectNode();
            ArrayNode members = wrapper.putArray("members");
            for (ObjectNode vol : volumes.values()) {
                if (wwn.equalsIgnoreCase(vol.path("wwn").asText())) {
                    members.add(vol);
                }
            }
            return wrapper;
        }
        return null;
    }
}
