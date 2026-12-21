/*
 * Copyright (c) 2026 LabKey Corporation. All rights reserved. No portion of this work may be reproduced
 * in any form or by any electronic or mechanical means without written permission from LabKey Corporation.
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
public interface    RemoteWorkingDirScriptEngine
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
