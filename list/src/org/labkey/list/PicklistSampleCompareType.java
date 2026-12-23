/*
 * Copyright (c) 2021-2026 LabKey Corporation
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
package org.labkey.list;

import org.jetbrains.annotations.NotNull;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.exp.list.ListDefinition;
import org.labkey.api.exp.list.ListService;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.security.User;
import org.labkey.api.util.Pair;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

public class PicklistSampleCompareType extends CompareType
{
    private static final String SAMPLE_ID_COLUMN_NAME = "SampleID";

    public PicklistSampleCompareType()
    {
        super("Samples for picklist", "picklistsamples", "PICKLIST_SAMPLES", true, " matches picklist ", null);
    }

    @Override
    public SimpleFilter.FilterClause createFilterClause(@NotNull FieldKey fieldKey, Object value)
    {
        final String listName = value.toString();
        final User user = (User) QueryService.get().getEnvironment(QueryService.Environment.USER);
        final Container container = (Container) QueryService.get().getEnvironment(QueryService.Environment.CONTAINER);
        if (user == null || container == null)
            return new SimpleFilter.FalseClause();

        ListDefinition listDef = ListService.get().getList(container, listName, true);
        if (listDef == null || !listDef.isPicklist() || !listDef.isVisible(user))
            return new SimpleFilter.FalseClause();

        ContainerFilter cf = ListService.get().getPicklistContainerFilter(container, user, listDef);
        TableInfo listTable = listDef.getTable(user, container, cf);
        if (listTable == null)
            return new SimpleFilter.FalseClause();

        ColumnInfo sampleIdColumn = listTable.getColumn(SAMPLE_ID_COLUMN_NAME);
        if (sampleIdColumn == null)
            return new SimpleFilter.FalseClause();

        // The query table applies the picklist's container filter and permissions.
        Collection<Integer> sampleIds = new TableSelector(listTable, Collections.singleton(sampleIdColumn.getName()))
                .getCollection(Integer.class).stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        return new PicklistSamplesClause(this, fieldKey, listName, container, sampleIds);
    }

    private static class PicklistSamplesClause extends SimpleFilter.InClause
    {
        private final CompareType _compareType;
        private final String _listName;
        private final Container _container;

        PicklistSamplesClause(CompareType compareType, FieldKey fieldKey, String listName, Container container, Collection<Integer> sampleIds)
        {
            super(fieldKey, sampleIds);
            _compareType = compareType;
            _listName = listName;
            _container = container;
        }

        @Override
        public CompareType getCompareType()
        {
            return _compareType;
        }

        /** Keeps the URL as the picklist's name rather than expanding to every sample id */
        @Override
        public Map.Entry<String, String> toURLParam(String dataRegionPrefix)
        {
            return new Pair<>(dataRegionPrefix + getFieldKey() + SimpleFilter.SEPARATOR_CHAR + _compareType.getPreferredUrlKey(), _listName);
        }

        @Override
        public void appendFilterText(StringBuilder sb, SimpleFilter.ColumnNameFormatter formatter)
        {
            appendFilterValueText(sb, formatter);
        }

        @Override
        protected int appendFilterValueText(StringBuilder sb, SimpleFilter.ColumnNameFormatter formatter)
        {
            int result = sb.length();
            sb.append(formatter.format(getFieldKey())).append(" matches picklist ").append(_listName);
            return result;
        }

        @Override
        public boolean equals(Object o)
        {
            return o instanceof PicklistSamplesClause that && getFieldKey().equals(that.getFieldKey()) && _listName.equals(that._listName) && _container.equals(that._container);
        }

        @Override
        public int hashCode()
        {
            return Objects.hash(getFieldKey(), _listName, _container);
        }
    }
}
