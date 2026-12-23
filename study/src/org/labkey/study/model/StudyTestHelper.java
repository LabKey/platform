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
package org.labkey.study.model;

import org.jetbrains.annotations.Nullable;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.security.User;
import org.labkey.api.study.TimepointType;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;

import java.util.Date;
import java.util.Objects;

/** Study and dataset fixtures for server-side tests */
public class StudyTestHelper
{
    public static final String KEY_FIELD = "KeyField";

    private StudyTestHelper()
    {
    }

    /** Creates a study in a new child of the junit container; the caller deletes the study's container */
    public static StudyImpl createStudy(User user, TimepointType timepointType)
    {
        Container c = ContainerManager.createContainer(JunitUtil.getTestContainer(), GUID.makeHash(), user);
        StudyImpl study = new StudyImpl(c, "Junit Study");
        study.setTimepointType(timepointType);
        study.setStartDate(new Date());
        study.setSecurityType(SecurityType.BASIC_WRITE);
        return StudyManager.getInstance().createTestStudy(user, study);
    }

    /** @param keyType type of the KEY_FIELD to add, or null to leave the dataset without that field */
    public static DatasetDefinition createDataset(StudyImpl study, User user, @Nullable PropertyType keyType, DatasetDefinition.Builder builder) throws Exception
    {
        DatasetDefinition def = builder.setStudy(study).build();
        StudyManager.getInstance().createDatasetDefinition(user, def);
        if (keyType != null)
        {
            Domain domain = Objects.requireNonNull(getDataset(study, def.getDatasetId()).getDomain(true));
            DomainProperty p = domain.addProperty();
            p.setName(KEY_FIELD);
            p.setPropertyURI(domain.getTypeURI() + "." + KEY_FIELD);
            p.setRangeURI(keyType.getTypeUri());
            domain.save(user);
        }
        return getDataset(study, def.getDatasetId());
    }

    private static DatasetDefinition getDataset(StudyImpl study, int datasetId)
    {
        return Objects.requireNonNull(StudyManager.getInstance().getDatasetDefinition(study, datasetId));
    }
}
