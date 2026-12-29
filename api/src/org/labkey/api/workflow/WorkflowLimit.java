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
package org.labkey.api.workflow;

import org.jetbrains.annotations.NotNull;

/**
 * Fixed size limits on workflow jobs, templates and tasks. Kanban 2260.
 */
public enum WorkflowLimit
{
    Tasks(50, "tasks"),
    TemplateFields(25, "custom fields"),
    Samples(50_000, "samples"),
    Sources(5_000, "sources"),
    NotifyList(10, "users or groups to notify"),
    AssayDesigns(25, "assay designs"),
    AssayRuns(100, "assay runs"),
    Attachments(10, "attachments");

    public static final String ERROR_FIELD_PREFIX = "workflowLimit.";

    private final int _max;
    private final String _nounPlural;

    WorkflowLimit(int max, String nounPlural)
    {
        _max = max;
        _nounPlural = nounPlural;
    }

    public int getMax()
    {
        return _max;
    }

    public @NotNull String getNounPlural()
    {
        return _nounPlural;
    }

    /** The errors[].field value API clients match on, e.g. "workflowLimit.Samples". */
    public @NotNull String getErrorField()
    {
        return ERROR_FIELD_PREFIX + name();
    }

    public boolean isExceededBy(long count)
    {
        return count > _max;
    }
}
