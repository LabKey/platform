/*
 * Copyright (c) 2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.labkey.experiment.samples;

import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.data.Container;
import org.labkey.api.exp.api.ExpObject;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.SampleTypeTestHelper;
import org.labkey.api.query.QueryUpdateServiceTestUtil;
import org.labkey.api.security.User;
import org.labkey.api.util.TestContext;
import org.labkey.experiment.api.ExpProvisionedTableTestHelper;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Inserts samples and sources for the export and import tests */
class SampleDataTestHelper
{
    static void insertSample(Container c, ExpSampleType sampleType, String name, Map<String, Object> values) throws Exception
    {
        SampleTypeTestHelper.insert(c, TestContext.get().getUser(), sampleType, List.of(createRow(name, values)));
    }

    static void insertSource(Container c, String dataClass, String name, Map<String, Object> values) throws Exception
    {
        User user = TestContext.get().getUser();
        QueryUpdateServiceTestUtil.insert(
            QueryUpdateServiceTestUtil.getTable(user, c, ExpProvisionedTableTestHelper.expDataSchemaKey, dataClass),
            user, c, List.of(createRow(name, values)));
    }

    private static Map<String, Object> createRow(String name, Map<String, Object> values)
    {
        Map<String, Object> row = new CaseInsensitiveHashMap<>(values);
        row.put("Name", name);
        return row;
    }

    static Set<String> names(Collection<? extends ExpObject> objects)
    {
        return objects.stream().map(ExpObject::getName).collect(Collectors.toSet());
    }
}
