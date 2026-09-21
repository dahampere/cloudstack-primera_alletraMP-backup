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

import java.net.MalformedURLException;
import java.net.URL;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Primera/Alletra object names are at most 31 characters. Names this class
 * generates stay under that; array-generated member snaps are discovered,
 * not guessed.
 */
public final class AlletraNaming {
    public static final int MAX_NAME = 31;
    public static final String VVSET_PREFIX = "avs";
    public static final String SNAPSET_PREFIX = "as";
    public static final String CLONE_PREFIX = "ac";
    public static final String COUNT_PATTERN = "@count@";
    private static final Pattern ADDRESS_IN_PATH = Pattern.compile("(?i)(?:^|[;\\s])address=([^;]+)");
    private static final Pattern COUNT_SUFFIX = Pattern.compile("^(.*)-@([^@]+)@$");

    private AlletraNaming() {
    }

    public static String compactUuid(String uuid, int n) {
        if (n < 1) {
            throw new IllegalArgumentException("uuid fragment length must be positive");
        }
        String hex = uuid == null ? "" : uuid.replace("-", "").toLowerCase(Locale.ROOT);
        if (hex.length() < n) {
            StringBuilder sb = new StringBuilder(hex);
            while (sb.length() < n) {
                sb.append('0');
            }
            return sb.substring(0, n);
        }
        return hex.substring(0, n);
    }

    public static String vvsetName(String vmUuid) {
        return requireGenerated(VVSET_PREFIX + compactUuid(vmUuid, 12));
    }

    public static String snapsetName(String vmUuid, String generationId) {
        return requireGenerated(SNAPSET_PREFIX + compactUuid(vmUuid, 10) + compactUuid(generationId, 10));
    }

    /**
     * New VV for a clone restore ({@code restoreBackedUpVolume}). 14 characters.
     */
    public static String cloneVvName(String volumeUuid) {
        return requireGenerated(CLONE_PREFIX + compactUuid(volumeUuid, 12));
    }

    /**
     * Adaptive datastore path used by the Alletra volume plugin. No VLUN connid
     * yet; ACS attach on start adds that.
     */
    public static String fiberChannelPath(String wwn, String vvName) {
        String address = wwn == null ? "" : wwn.toLowerCase(Locale.ROOT);
        String name = vvName == null ? "" : vvName;
        return "type=FIBERWWN; address=" + address + "; providerName=" + name + "; providerID=;";
    }

    /**
     * WSAPI {@code POST /volumesets/… createSnapshot} {@code parameters.name}
     * is a VV name <em>pattern</em>, not a literal. Alletra MP returns 137
     * ({@code INVALID_INPUT_VV_PATTERN}) unless the string contains
     * {@code @count@} or {@code @vvname@}. Cinder uses {@code <snapset>-@count@}.
     * Expanded names stay ≤ 31 ({@code as} + 20 hex + {@code -} + digits).
     */
    public static String memberSnapPattern(String snapsetName) {
        requireGenerated(snapsetName);
        String pattern = snapsetName + "-" + COUNT_PATTERN;
        if (pattern.length() > MAX_NAME) {
            throw new IllegalArgumentException("Alletra snap pattern exceeds " + MAX_NAME + " characters: " + pattern);
        }
        return pattern;
    }

    public static String expandedMemberSnap(String snapsetName, int index) {
        return snapsetName + "-" + index;
    }

    /**
     * Cinder-style member name {@code <vv>-@<count>@}. Used only as a mapping
     * hint; live snap names still come from WSAPI after createSnapshot.
     */
    public static String memberSnapName(String vvName, String countToken) {
        if (vvName == null || vvName.isEmpty() || countToken == null || countToken.isEmpty()) {
            throw new IllegalArgumentException("vv name and count token are required");
        }
        return vvName + "-@" + countToken + "@";
    }

    public static String countTokenFromMemberSnap(String memberSnapName) {
        if (memberSnapName == null) {
            return null;
        }
        Matcher m = COUNT_SUFFIX.matcher(memberSnapName);
        return m.matches() ? m.group(2) : null;
    }

    public static String parentHintFromMemberSnap(String memberSnapName) {
        if (memberSnapName == null) {
            return null;
        }
        Matcher m = COUNT_SUFFIX.matcher(memberSnapName);
        return m.matches() ? m.group(1) : null;
    }

    public static String requireGenerated(String name) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Alletra object name is empty");
        }
        if (name.length() > MAX_NAME) {
            throw new IllegalArgumentException("Alletra object name exceeds " + MAX_NAME + " characters: " + name);
        }
        return name;
    }

    public static String wwnFromPath(String path) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        Matcher m = ADDRESS_IN_PATH.matcher(path);
        if (m.find()) {
            String wwn = m.group(1).trim();
            return wwn.isEmpty() ? null : wwn;
        }
        return null;
    }

    /**
     * Pool details store CPG on the {@code api_url} query string
     * ({@code ?cpg=SSD_r6&hostset=…}), not as a separate {@code cpg} key.
     */
    public static String queryParam(String url, String key) {
        if (url == null || key == null || key.isEmpty()) {
            return null;
        }
        int q = url.indexOf('?');
        if (q < 0 || q == url.length() - 1) {
            return null;
        }
        for (String tok : url.substring(q + 1).split("&")) {
            int eq = tok.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            if (key.equalsIgnoreCase(tok.substring(0, eq))) {
                String value = tok.substring(eq + 1);
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }

    public static String cpgFromPoolDetails(Map<String, String> details) {
        if (details == null) {
            return null;
        }
        String cpg = firstNonEmpty(details.get("cpg"), details.get("CPG"));
        if (cpg == null) {
            cpg = queryParam(details.get("api_url"), "cpg");
        }
        return cpg;
    }

    public static String snapCpgFromPoolDetails(Map<String, String> details) {
        if (details == null) {
            return null;
        }
        String snap = firstNonEmpty(details.get("snapCpg"), details.get("snapCPG"));
        if (snap == null) {
            snap = queryParam(details.get("api_url"), "snapCpg");
        }
        if (snap == null) {
            snap = queryParam(details.get("api_url"), "snapcpg");
        }
        return snap == null ? cpgFromPoolDetails(details) : snap;
    }

    private static String firstNonEmpty(String a, String b) {
        if (a != null && !a.isEmpty()) {
            return a;
        }
        if (b != null && !b.isEmpty()) {
            return b;
        }
        return null;
    }

    /**
     * Array identity for mixed-pool checks: scheme, host, port, path. Query
     * (cpg/hostset) is stripped so two CPGs on one WSAPI URL are the same array.
     */
    public static String canonicalApiUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            throw new IllegalArgumentException("WSAPI URL is required");
        }
        try {
            URL u = new URL(url.trim());
            String protocol = u.getProtocol() == null ? "https" : u.getProtocol().toLowerCase(Locale.ROOT);
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            int port = u.getPort();
            if (port <= 0) {
                port = "http".equals(protocol) ? 80 : 443;
            }
            String path = u.getPath() == null ? "" : u.getPath();
            while (path.endsWith("/") && path.length() > 1) {
                path = path.substring(0, path.length() - 1);
            }
            return protocol + "://" + host + ":" + port + path;
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException("Invalid WSAPI URL: " + url, e);
        }
    }
}
