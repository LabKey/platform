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
package org.labkey.api.attachments;

import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.data.TableInfo;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.query.QueryService;
import org.labkey.api.util.FileNameUniquifier;
import org.labkey.api.util.FileUtil;
import org.labkey.api.writer.VirtualFile;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/** Exports a table's attachment-column files in the layout AttachmentDataIterator reads on import */
public class AttachmentArchiveWriter
{
    private AttachmentArchiveWriter()
    {
    }

    /**
     * Writes each attachment column's files to {@code dir/dirName/<column name>/}.
     * Import pairs uniquified file names to TSV rows by position, so filter and sort must match the TSV's.
     */
    public static void write(TableInfo table, Predicate<ColumnInfo> exportable, ColumnInfo parentIdColumn, Function<String, AttachmentParent> parentFactory,
                             @Nullable SimpleFilter filter, @Nullable Sort sort, VirtualFile dir, String dirName, Logger log) throws SQLException, IOException
    {
        Domain domain = table.getDomain();
        if (null == domain)
            return;

        List<ColumnInfo> attachmentColumns = new ArrayList<>();
        for (DomainProperty prop : domain.getProperties())
        {
            if (prop.getPropertyDescriptor().getPropertyType() == PropertyType.ATTACHMENT)
            {
                ColumnInfo column = table.getColumn(prop.getName());
                if (exportable.test(column))
                    attachmentColumns.add(column);
            }
        }

        if (attachmentColumns.isEmpty())
            return;

        VirtualFile tableDir = dir.getDir(dirName);
        Map<String, FileNameUniquifier> uniquifiers = new HashMap<>();
        for (ColumnInfo column : attachmentColumns)
            uniquifiers.put(column.getName(), new FileNameUniquifier());

        List<ColumnInfo> selectColumns = new ArrayList<>(attachmentColumns);
        selectColumns.addFirst(parentIdColumn);

        try (ResultSet rs = QueryService.get().getSelectBuilder(table).columns(selectColumns).filter(filter).sort(sort).select())
        {
            while (rs.next())
            {
                String parentId = rs.getString(1);
                AttachmentParent parent = parentFactory.apply(parentId);
                int sqlColumn = 2;

                for (ColumnInfo column : attachmentColumns)
                {
                    String filename = rs.getString(sqlColumn++);
                    if (null == filename)
                        continue;

                    String columnName = column.getName();
                    // Take the slot even if the file is missing; import still counts this row
                    String archiveName = uniquifiers.get(columnName).uniquify(filename);

                    try (InputStream is = AttachmentService.get().getInputStream(parent, filename); OutputStream os = tableDir.getDir(columnName).getOutputStream(archiveName))
                    {
                        FileUtil.copyData(is, os);
                    }
                    catch (FileNotFoundException e)
                    {
                        log.warn("Skipping missing attachment '{}' in column '{}' of {} for {}", filename, columnName, table.getName(), parentId);
                    }
                }
            }
        }
    }
}
