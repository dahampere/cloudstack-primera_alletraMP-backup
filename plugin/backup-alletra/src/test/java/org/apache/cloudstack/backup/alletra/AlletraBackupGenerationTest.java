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
import org.junit.Test;

public class AlletraBackupGenerationTest {

    @Test
    public void roundTripMapsUuidsToSnapNames() {
        List<AlletraBackupGeneration.Member> members = Arrays.asList(
                new AlletraBackupGeneration.Member("uuid-root", "vv-root", "vv-root-@1@"),
                new AlletraBackupGeneration.Member("uuid-data", "vv-data", "vv-data-@1@"));
        AlletraBackupGeneration gen = AlletraBackupGeneration.of("avsabc", "asabc", members);
        Assert.assertEquals(2, gen.getSnaps().size());
        String json = gen.toJson();
        Assert.assertTrue(json.length() <= AlletraBackupGeneration.MAX_EXTERNAL_ID);
        Assert.assertFalse(json.contains("members"));
        AlletraBackupGeneration parsed = AlletraBackupGeneration.fromJson(json);
        Assert.assertEquals("avsabc", parsed.getVvset());
        Assert.assertEquals("asabc", parsed.getSnapset());
        Assert.assertEquals(Arrays.asList("vv-root-@1@", "vv-data-@1@"), parsed.snapNamesForDelete());
    }

    @Test
    public void salvageTruncatedExternalIdFromVarchar255() {
        String truncated = "{\"vvset\":\"avsb9f3e805c5a7\",\"snapset\":\"asb9f3e805c5b29a0ed2ac\","
                + "\"snaps\":[\"asb9f3e805c5b29a0ed2ac-0\",\"asb9f3e805c5b29a0ed2ac-1\"],"
                + "\"members\":[{\"volumeUuid\":\"933a9a52-21dc-4061-8253-6dd024b5d502\","
                + "\"vv\":\"vol-26-16-33-1026\",\"snap\":\"asb9f3e805c5b29a0ed2ac-0\"},{\"vol";
        AlletraBackupGeneration gen = AlletraBackupGeneration.fromJson(truncated);
        Assert.assertEquals("avsb9f3e805c5a7", gen.getVvset());
        Assert.assertEquals("asb9f3e805c5b29a0ed2ac", gen.getSnapset());
        Assert.assertEquals(Arrays.asList("asb9f3e805c5b29a0ed2ac-0", "asb9f3e805c5b29a0ed2ac-1"),
                gen.snapNamesForDelete());
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectEmptySnaps() {
        AlletraBackupGeneration gen = new AlletraBackupGeneration();
        gen.setVvset("avsabc");
        gen.toJson();
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectMalformedExternalId() {
        AlletraBackupGeneration.fromJson("not-json");
    }
}
