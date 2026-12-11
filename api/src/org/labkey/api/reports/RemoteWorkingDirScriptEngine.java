/*
 * Copyright (c) 2026 LabKey Corporation. All rights reserved. No portion of this work may be reproduced
 * in any form or by any electronic or mechanical means without written permission from LabKey Corporation.
 */
package org.labkey.api.reports;

import org.apache.commons.io.FilenameUtils;
import org.labkey.vfs.FileLike;

import java.nio.file.Path;

/** A script engine that runs against a copy of the working directory elsewhere, so scripts must name files by their path in the copy. */
public interface RemoteWorkingDirScriptEngine
{
    String getRemotePath(FileLike localFile);

    /** The runner unpacks the working directory into a fresh directory, so only paths relative to it survive the trip. */
    static String relativePath(FileLike workingDir, Path localFile)
    {
        Path relative = workingDir.toNioPathForRead().relativize(localFile).normalize();
        if (relative.startsWith(".."))
            throw new IllegalArgumentException("'" + localFile.getFileName() + "' is outside the working directory, so the remote runner cannot see it");
        return "./" + FilenameUtils.separatorsToUnix(relative.toString());
    }
}
