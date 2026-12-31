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
package org.labkey.api.reports;

import org.apache.commons.io.FilenameUtils;
import org.labkey.api.settings.AppProps;
import org.labkey.vfs.FileLike;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Set;

/** A script engine that runs against a copy of the working directory elsewhere, so scripts must name files by their path in the copy. */
public interface RemoteWorkingDirScriptEngine
{
    String getRemotePath(FileLike localFile);

    /** In dev mode the runner is a local container, where loopback is the container itself, so point it at the Docker host. */
    static String serverUrlForRunner(String serverUrl)
    {
        if (!AppProps.getInstance().isDevMode())
            return serverUrl;
        try
        {
            URI uri = new URI(serverUrl);
            if (uri.getHost() == null || !Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost().toLowerCase()))
                return serverUrl;
            return new URI(uri.getScheme(), uri.getUserInfo(), "host.docker.internal", uri.getPort(), uri.getPath(), uri.getQuery(), uri.getFragment()).toString();
        }
        catch (URISyntaxException e)
        {
            return serverUrl;
        }
    }

    /** The runner unpacks the working directory into a fresh directory, so only paths relative to it survive the trip. */
    static String relativePath(FileLike workingDir, Path localFile)
    {
        Path relative = workingDir.toNioPathForRead().relativize(localFile).normalize();
        if (relative.startsWith(".."))
            throw new IllegalArgumentException("'" + localFile.getFileName() + "' is outside the working directory, so the remote runner cannot see it");
        return "./" + FilenameUtils.separatorsToUnix(relative.toString());
    }
}
