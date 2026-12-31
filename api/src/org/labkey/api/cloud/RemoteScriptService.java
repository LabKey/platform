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
package org.labkey.api.cloud;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.services.ServiceRegistry;
import org.labkey.vfs.FileLike;

import java.io.FileFilter;
import java.io.IOException;

/**
 * Runs a script in a remote container over HTTP.
 *
 * The working directory is staged to object storage and handed to the runner as presigned URLs, so the runner holds no
 * credentials: each URL is scoped to a single object and expires.
 */
public interface RemoteScriptService
{
    static @Nullable RemoteScriptService get()
    {
        return ServiceRegistry.get().getService(RemoteScriptService.class);
    }

    static void setInstance(RemoteScriptService impl)
    {
        ServiceRegistry.get().registerService(RemoteScriptService.class, impl);
    }

    boolean isEnabled();

    /**
     * Tar {@code localWorkingDir}, run {@code scriptFile} against it in the remote runner, and unpack the result back
     * over {@code localWorkingDir}.
     *
     * The runner picks an interpreter from the script's extension, so this is not R-specific; an extension it does not
     * recognize is an error rather than a default.
     *
     * @param scriptFile      the script to run, already written into the working directory
     * @param localWorkingDir working directory on this server
     * @param inputFiles      which files in the working directory to send
     * @return how the script itself ended; a failure to stage or reach the runner throws instead
     */
    Result execute(FileLike scriptFile, String localWorkingDir, @Nullable FileFilter inputFiles)
            throws IOException;

    /**
     * @param status     "ok", "script_error" or "timeout"
     * @param returnCode the interpreter's exit code; null when it was killed for running too long
     */
    record Result(@NotNull String status, @Nullable Integer returnCode)
    {
        public boolean succeeded()
        {
            return "ok".equals(status);
        }
    }
}
