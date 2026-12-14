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
import org.labkey.api.query.ValidationException;

/**
 * A save would take a job, template or task past a {@link WorkflowLimit}. The limit's error field is set on the
 * error so API clients can detect it from errors[].field; as a ValidationException it returns HTTP 400.
 */
public class WorkflowLimitException extends ValidationException
{
    private final WorkflowLimit _limit;
    private final long _count;

    /**
     * @param subject what the limit applies to, as shown to the user, e.g. "Job J-12" or "Task 'Extraction'"
     * @param count the total the request would reach
     */
    public WorkflowLimitException(@NotNull WorkflowLimit limit, @NotNull String subject, long count)
    {
        this(limit, count, formatMessage(limit, subject, count));
    }

    private WorkflowLimitException(@NotNull WorkflowLimit limit, long count, @NotNull String message)
    {
        super(message, limit.getErrorField());
        _limit = limit;
        _count = count;
    }

    /**
     * A template already past a limit (saved before limits existed) can't be used to create a job or be copied.
     * @param subject what is over the limit, e.g. "Job template 'T1'" or "Task 'Extraction' in job template 'T1'"
     * @param count what the template holds now
     */
    public static @NotNull WorkflowLimitException forTemplate(@NotNull WorkflowLimit limit, @NotNull String subject, long count)
    {
        return new WorkflowLimitException(limit, count, String.format("%s has %,d %s, more than the limit of %,d. Reduce the template before creating a job from it or copying it.",
                subject, count, limit.getNounPlural(), limit.getMax()));
    }

    public static @NotNull String formatMessage(@NotNull WorkflowLimit limit, @NotNull String subject, long count)
    {
        return String.format("%s can have at most %,d %s. This change would bring it to %,d.", subject, limit.getMax(), limit.getNounPlural(), count);
    }

    public @NotNull WorkflowLimit getLimit()
    {
        return _limit;
    }

    public long getCount()
    {
        return _count;
    }
}
