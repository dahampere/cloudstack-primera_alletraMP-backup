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

import org.junit.Assert;
import org.junit.Test;

public class AlletraNamingTest {

    private static final String VM = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
    private static final String BACKUP = "11111111-2222-3333-4444-555555555555";

    @Test
    public void namesStayWithin31AndUseUuidFragment() {
        String vvset = AlletraNaming.vvsetName(VM);
        String snapset = AlletraNaming.snapsetName(VM, BACKUP);
        Assert.assertTrue(vvset.length() <= AlletraNaming.MAX_NAME);
        Assert.assertTrue(snapset.length() <= AlletraNaming.MAX_NAME);
        Assert.assertTrue(vvset.startsWith(AlletraNaming.VVSET_PREFIX));
        Assert.assertTrue(snapset.startsWith(AlletraNaming.SNAPSET_PREFIX));
        Assert.assertTrue(vvset.contains(AlletraNaming.compactUuid(VM, 12)));
        Assert.assertTrue(snapset.contains(AlletraNaming.compactUuid(BACKUP, 10)));
        Assert.assertNotEquals(AlletraNaming.vvsetName("ffffffff-ffff-ffff-ffff-ffffffffffff"), vvset);
        Assert.assertNotEquals(AlletraNaming.snapsetName(VM, "99999999-9999-9999-9999-999999999999"), snapset);
        String pattern = AlletraNaming.memberSnapPattern(snapset);
        Assert.assertTrue(pattern.contains(AlletraNaming.COUNT_PATTERN));
        Assert.assertTrue(pattern.length() <= AlletraNaming.MAX_NAME);
        Assert.assertEquals(snapset + "-0", AlletraNaming.expandedMemberSnap(snapset, 0));
        Assert.assertTrue(AlletraNaming.expandedMemberSnap(snapset, 0).length() <= AlletraNaming.MAX_NAME);
        String clone = AlletraNaming.cloneVvName(BACKUP);
        Assert.assertTrue(clone.length() <= AlletraNaming.MAX_NAME);
        Assert.assertTrue(clone.startsWith(AlletraNaming.CLONE_PREFIX));
        Assert.assertNotEquals(AlletraNaming.cloneVvName(VM), clone);
        Assert.assertEquals("type=FIBERWWN; address=60002ac0; providerName=ac1; providerID=;",
                AlletraNaming.fiberChannelPath("60002AC0", "ac1"));
    }

    @Test
    public void countTokenRoundTrip() {
        String snap = AlletraNaming.memberSnapName("vol-1-2-3", "7");
        Assert.assertEquals("vol-1-2-3-@7@", snap);
        Assert.assertEquals("7", AlletraNaming.countTokenFromMemberSnap(snap));
        Assert.assertEquals("vol-1-2-3", AlletraNaming.parentHintFromMemberSnap(snap));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectOverlongGeneratedName() {
        AlletraNaming.requireGenerated("abcdefghijklmnopqrstuvwxyz0123456789");
    }

    @Test
    public void wwnFromFiberChannelPath() {
        String path = "type=FIBERWWN; address=60002AC0000000000000000A0001ABCD";
        Assert.assertEquals("60002AC0000000000000000A0001ABCD", AlletraNaming.wwnFromPath(path));
    }

    @Test
    public void canonicalUrlStripsQueryAndSlash() {
        String a = AlletraNaming.canonicalApiUrl("https://ARRAY.example:443/api/v1/?cpg=foo");
        String b = AlletraNaming.canonicalApiUrl("https://array.example/api/v1");
        Assert.assertEquals(a, b);
        Assert.assertEquals("https://array.example:443/api/v1", a);
        java.util.Map<String, String> details = new java.util.HashMap<String, String>();
        details.put("api_url", "https://172.30.1.99:443/api/v1?cpg=SSD_r6&hostset=cs-nodes&api_skiptlsvalidation=true");
        Assert.assertEquals("SSD_r6", AlletraNaming.queryParam(details.get("api_url"), "cpg"));
        Assert.assertEquals("SSD_r6", AlletraNaming.cpgFromPoolDetails(details));
        Assert.assertEquals("SSD_r6", AlletraNaming.snapCpgFromPoolDetails(details));
    }
}
