/*
 * Copyright (c) 2017-2026 LabKey Corporation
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
package org.labkey.api.files;

import org.jetbrains.annotations.NotNull;
import org.labkey.api.attachments.AttachmentParentType;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.SQLFragment;

public class FileSystemAttachmentType implements AttachmentParentType
{
    private static final FileSystemAttachmentType INSTANCE = new FileSystemAttachmentType();

    public static FileSystemAttachmentType get()
    {
        return INSTANCE;
    }

    private FileSystemAttachmentType()
    {
    }

    @Override
    public @NotNull String getUniqueName()
    {
        return "FileSystem";
    }

    @Override
    public @NotNull SQLFragment getSelectEntityIdContainerAndDescriptionSql()
    {
        // A folder's default file root has no MappedDirectories row; its attachments use the container's EntityId
        return SQLFragment.unsafe("SELECT EntityId, Container, Name AS Description FROM ").append(CoreSchema.getInstance().getMappedDirectories(), "md")
            .unsafeAppend(" UNION ALL ").append(PARENT_CONTAINER_SQL);
    }
}
