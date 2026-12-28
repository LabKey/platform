/*
 * Copyright (c) 2018-2026 LabKey Corporation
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
package org.labkey.api.util;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.io.IOUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.vfs.FileLike;
import org.labkey.vfs.FileSystemLike;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Utility to tar a working directory and untar it again, for scripts that run in a container or on a remote runner.
 */
public class DirectoryArchive
{
    private static final Logger LOG = LogHelper.getLogger(DirectoryArchive.class, "Archiving of script working directories");

    /** How to treat entries that are links or name something outside the destination. */
    public enum UnsafeEntries
    {
        /** Fail the extraction. */
        REJECT,
        /** Log and skip them, so the script's other output survives. Absolute names are written beneath the destination. */
        SKIP
    }

    /** The archive exceeds {@link #MAX_EXTRACTED_BYTES} or {@link #MAX_EXTRACTED_ENTRIES}, so the extracted output is incomplete. */
    public static class LimitExceededException extends IOException
    {
        private LimitExceededException(String message)
        {
            super(message);
        }
    }

    private DirectoryArchive()
    {
    }

    /**
     * Tar {@code directory} into {@code target}.
     *
     * @param filter which files to include, at any depth; null for all
     * @param prefix directory to name the entries beneath; empty to name them relative to {@code directory}
     */
    public static void create(FileLike directory, @Nullable Predicate<FileLike> filter, String prefix, File target) throws IOException
    {
        try (OutputStream fos = new BufferedOutputStream(new FileOutputStream(target));
             TarArchiveOutputStream tar = new TarArchiveOutputStream(fos))
        {
            // Long working-directory paths are routine, and the default mode throws for names over 100 bytes.
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            // The default mode throws for files of 8 GB and up.
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            addDirectory(tar, directory, filter, prefix);
            tar.finish();
        }
    }

    private static void addDirectory(TarArchiveOutputStream tar, FileLike dir, @Nullable Predicate<FileLike> filter, String prefix) throws IOException
    {
        for (FileLike child : dir.getChildren())
        {
            // Joining an empty prefix would name the entry "/script.r", which extract rejects as an absolute path.
            String entryName = prefix.isEmpty() ? child.getName() : prefix + "/" + child.getName();

            if (child.isDirectory())
            {
                // isDirectory() follows the link, so recursing here would walk out of the working directory --
                // and a link to any ancestor would recurse until the stack or the disk gave out.
                if (!Files.isSymbolicLink(child.toNioPathForRead()))
                    addDirectory(tar, child, filter, entryName);
                continue;
            }
            // A link to a file is dereferenced below, which preserves the content the script expects. A broken one
            // is not a file, and opening it would fail the whole job.
            if (!child.isFile())
                continue;
            if (filter != null && !filter.test(child))
                continue;

            TarArchiveEntry entry = new TarArchiveEntry(entryName);
            entry.setSize(child.getSize());
            entry.setModTime(child.getLastModified());
            tar.putArchiveEntry(entry);
            try (InputStream in = child.openInputStream())
            {
                IOUtils.copy(in, tar);
            }
            tar.closeArchiveEntry();
        }
    }

    /**
     * The script author decides how much the run writes, so the archive is bounded here rather than trusted. Without
     * a cap one report can fill the appserver's disk, which takes down every application on the host. Override for a
     * deployment that legitimately produces more.
     */
    public static final long MAX_EXTRACTED_BYTES = Long.getLong("labkey.directoryArchive.maxBytes", 1L << 30);
    public static final int MAX_EXTRACTED_ENTRIES = Integer.getInteger("labkey.directoryArchive.maxEntries", 10_000);

    /**
     * Untar {@code in} beneath {@code destination}, reproducing the archived directory.
     *
     * The tar arrives from a container that executed customer script code, so both its entry names and its size are
     * untrusted input: nothing is written outside the destination, and the total is capped.
     *
     * @param stripTopLevel when the first entry is a directory, extract its children directly into {@code destination}
     */
    public static void extract(InputStream in, FileLike destination, boolean stripTopLevel, UnsafeEntries unsafeEntries) throws IOException
    {
        java.nio.file.Path root = destination.toNioPathForWrite();
        long budget = MAX_EXTRACTED_BYTES;
        int entries = 0;
        String topLevel = "";

        try (TarArchiveInputStream tar = new TarArchiveInputStream(new BufferedInputStream(in)))
        {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null)
            {
                String name = entry.getName();
                if (name.isEmpty())
                    continue;

                if (++entries > MAX_EXTRACTED_ENTRIES)
                    throw new LimitExceededException("Refusing to extract more than " + MAX_EXTRACTED_ENTRIES + " entries");

                if (stripTopLevel && entries == 1 && entry.isDirectory())
                {
                    topLevel = name.endsWith("/") ? name : name + "/";
                    continue;
                }

                // A link would let a later entry write through it to anywhere the appserver can reach.
                if (entry.isSymbolicLink() || entry.isLink())
                {
                    handleUnsafe(unsafeEntries, "link entry: " + name, null);
                    continue;
                }
                if (entry.isFIFO() || entry.isCharacterDevice() || entry.isBlockDevice())
                {
                    LOG.warn("Special file not extracted: {}", name);
                    continue;
                }

                String localName = name.startsWith(topLevel) ? name.substring(topLevel.length()) : name;
                if (unsafeEntries == UnsafeEntries.REJECT && localName.startsWith("/"))
                    throw new IOException("Refusing to extract entry outside the destination directory: " + name);

                FileLike target;
                try
                {
                    target = FileUtil.appendPath(destination, Path.parse(localName));
                }
                catch (IllegalArgumentException e)
                {
                    handleUnsafe(unsafeEntries, "entry outside the destination directory: " + name, e);
                    continue;
                }

                if (entry.isDirectory())
                {
                    target.mkdirs();
                    continue;
                }

                FileLike parent = target.getParent();
                parent.mkdirs();
                // appendPath() is lexical, so it cannot see a symlink already sitting in the destination.
                // Re-checking the created parent's real path closes that, and costs one stat per entry.
                if (!parent.toNioPathForWrite().toRealPath().startsWith(root.toRealPath()))
                {
                    handleUnsafe(unsafeEntries, "entry through a link out of the destination directory: " + name, null);
                    continue;
                }

                try (OutputStream out = target.openOutputStream())
                {
                    budget -= copyBounded(tar, out, budget);
                }
            }
        }
    }

    private static void handleUnsafe(UnsafeEntries unsafeEntries, String description, @Nullable Exception cause) throws IOException
    {
        if (unsafeEntries == UnsafeEntries.REJECT)
            throw new IOException("Refusing to extract " + description, cause);
        LOG.warn("Skipping {}", description);
    }

    /** Copies at most {@code budget} bytes, failing rather than truncating so a clipped result is never mistaken for a whole one. */
    private static long copyBounded(InputStream in, OutputStream out, long budget) throws IOException
    {
        byte[] buffer = new byte[8192];
        long written = 0;
        int read;
        while ((read = in.read(buffer)) != -1)
        {
            written += read;
            if (written > budget)
                throw new LimitExceededException("Refusing to extract more than " + MAX_EXTRACTED_BYTES + " bytes");
            out.write(buffer, 0, read);
        }
        return written;
    }

    public static class TestCase extends Assert
    {
        private File _src;
        private File _dest;
        private File _tar;

        @Before
        public void setUp() throws IOException
        {
            _src = FileUtil.createTempDirectoryFileLike("arch-src").toNioPathForWrite().toFile();
            _dest = FileUtil.createTempDirectoryFileLike("arch-dest").toNioPathForWrite().toFile();
            _tar = FileUtil.createTempFile("arch", ".tar");
        }

        @After
        public void tearDown() throws IOException
        {
            FileUtil.deleteDir(_src);
            FileUtil.deleteDir(_dest);
            Files.deleteIfExists(_tar.toPath());
        }

        @Test
        public void roundTripPreservesContentAndBinary() throws IOException
        {
            writeSource("script.R", "cat(\"hi\")");
            File nested = FileUtil.appendName(_src, "sub");
            FileUtil.mkdirs(nested);
            byte[] binary = new byte[]{0, 1, 2, (byte) 0xFF, 0x7F};
            Files.write(FileUtil.appendName(nested, "plot.png").toPath(), binary);

            create(root(_src), null, "", _tar);
            extractTar();

            assertEquals("cat(\"hi\")", readExtracted("script.R"));
            assertArrayEquals(binary, Files.readAllBytes(FileUtil.appendName(FileUtil.appendName(_dest, "sub"), "plot.png").toPath()));
        }

        @Test
        public void filterExcludesUnwantedFiles() throws IOException
        {
            writeSource("keep.R", "keep");
            writeSource("drop.tmp", "drop");

            create(root(_src), f -> f.getName().endsWith(".R"), "", _tar);
            extractTar();

            assertTrue(FileUtil.appendName(_dest, "keep.R").exists());
            assertFalse(FileUtil.appendName(_dest, "drop.tmp").exists());
        }

        /** Ids above 2097151, routine for directory-mapped and OpenShift accounts, don't fit the tar header. */
        @Test
        public void omitsServerAccountIds() throws IOException
        {
            writeSource("script.R", "content");
            create(root(_src), null, "", _tar);

            try (TarArchiveInputStream in = new TarArchiveInputStream(new FileInputStream(_tar)))
            {
                TarArchiveEntry entry = in.getNextEntry();
                assertEquals(0, entry.getLongUserId());
                assertEquals(0, entry.getLongGroupId());
            }
        }

        /** Docker unpacks at "/", so the prefix has to carry the whole path to the working directory. */
        @Test
        public void prefixesNestedEntriesOverTheDefaultNameLimit() throws IOException
        {
            File nested = FileUtil.appendName(_src, "sub");
            FileUtil.mkdirs(nested);
            Files.writeString(FileUtil.appendName(nested, "input.tsv").toPath(), "input");
            writeSource("script.R", "script");
            String prefix = "work/" + "d".repeat(120);

            create(root(_src), null, prefix, _tar);

            Map<String, String> contents = new HashMap<>();
            try (TarArchiveInputStream in = new TarArchiveInputStream(new FileInputStream(_tar)))
            {
                for (TarArchiveEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry())
                    contents.put(entry.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            assertEquals(Map.of(prefix + "/script.R", "script", prefix + "/sub/input.tsv", "input"), contents);
        }

        /** One bad entry from a Docker run must not cost the script its remaining output. */
        @Test
        public void skipsUnsafeEntriesAndStripsTopLevel() throws IOException
        {
            File wd = FileUtil.appendName(_dest, "wd");
            FileUtil.mkdirs(wd);
            try (TarArchiveOutputStream out = new TarArchiveOutputStream(new FileOutputStream(_tar)))
            {
                addEntry(out, new TarArchiveEntry("R_Sandbox/"), "");
                for (String name : List.of(
                        "R_Sandbox/../escape.txt",
                        "R_Sandbox/..\\escape.txt",
                        "R_Sandbox/sub/..\\..\\escape.txt",
                        "R_Sandbox/C:\\escape.txt",
                        "R_Sandbox/a\\b.txt",
                        "/abs.txt",
                        "R_Sandbox//sub/abs.txt"))
                {
                    addEntry(out, new TarArchiveEntry(name, true), name);
                }
                addEntry(out, linkEntry("R_Sandbox/symlink", TarConstants.LF_SYMLINK), "");
                addEntry(out, linkEntry("R_Sandbox/hardlink", TarConstants.LF_LINK), "");
                addEntry(out, new TarArchiveEntry("R_Sandbox/fifo", TarConstants.LF_FIFO), "");
                addEntry(out, new TarArchiveEntry("R_Sandbox/out.txt"), "out");
                addEntry(out, new TarArchiveEntry("R_Sandbox/sub/plot.png"), "plot");
            }

            // a file system rooted above wd, so absolute names resolved from the root would land outside wd
            try (InputStream in = new FileInputStream(_tar))
            {
                extract(in, root(_dest).resolveChild("wd"), true, UnsafeEntries.SKIP);
            }

            assertEquals("out", readExtracted("wd/out.txt"));
            assertEquals("plot", readExtracted("wd/sub/plot.png"));
            assertTrue(Files.isRegularFile(wd.toPath().resolve("abs.txt")));
            assertTrue(Files.isRegularFile(wd.toPath().resolve("sub/abs.txt")));
            for (String skipped : List.of("symlink", "hardlink", "fifo"))
                assertFalse(skipped, Files.exists(wd.toPath().resolve(skipped), LinkOption.NOFOLLOW_LINKS));
            // TarArchiveEntry rewrites '\' to '/' when built on Windows, so only Linux sees a '\' name here; vfsTestCase covers the Windows rejection
            if (File.separatorChar == '/')
                assertTrue(Files.isRegularFile(wd.toPath().resolve("a\\b.txt")));
            try (Stream<java.nio.file.Path> list = Files.list(_dest.toPath()))
            {
                assertEquals("Only the working directory should exist", List.of(wd.toPath()), list.toList());
            }
        }

        /** The runner returns a flat tar. Skipping those entries loses every result without reporting anything. */
        @Test
        public void extractsFlatEntriesFromAForeignTar() throws IOException
        {
            writeTar(new TarArchiveEntry("script.r.Rout"), "console output");
            extractTar();
            assertEquals("console output", readExtracted("script.r.Rout"));
        }

        /** An absolute entry would otherwise escape the destination entirely. */
        @Test
        public void rejectsAbsoluteEntry() throws IOException
        {
            // preserveAbsolutePath, or the constructor strips the leading slash and the absolute case cannot be
            // written at all. Python's tarfile preserves it, so the runner can produce one.
            assertRejected(new TarArchiveEntry("/etc/passwd", true), "pwned", "outside the destination");
        }

        /** The result tar comes back from a container that ran customer script code. */
        @Test
        public void rejectsPathTraversal() throws IOException
        {
            assertRejected(new TarArchiveEntry("work/../../escaped.txt"), "pwned", "outside the destination");
        }

        /** A link entry would let a later entry write through it to anywhere the appserver can reach. */
        @Test
        public void rejectsLinkEntry() throws IOException
        {
            assertRejected(linkEntry("escape", TarConstants.LF_SYMLINK), "", "link entry");
        }

        /**
         * The script author decides how much the run writes, so an unbounded extract lets one report fill the disk
         * and take down every application on the host.
         */
        @Test
        public void rejectsContentOverTheByteCap()
        {
            // MAX_EXTRACTED_BYTES is read into a static at class load, so the budget is exercised directly rather
            // than by building a gigabyte of tar.
            InputStream in = new ByteArrayInputStream("x".repeat(4096).getBytes(StandardCharsets.UTF_8));
            LimitExceededException e = assertThrows(LimitExceededException.class, () -> copyBounded(in, OutputStream.nullOutputStream(), 100));
            assertTrue(e.getMessage().contains("Refusing to extract more than"));
        }

        /**
         * File.isDirectory() follows a link, so without the guard the cyclic link below recurses until the stack or
         * the disk gives out. A link to a file still round-trips as that file's content.
         */
        @Test
        public void doesNotFollowSymlinksOutOfTheTree() throws IOException
        {
            try
            {
                writeSource("real.txt", "content");
                Files.createSymbolicLink(FileUtil.appendName(_src, "link.txt").toPath(), FileUtil.appendName(_src, "real.txt").toPath());
                Files.createSymbolicLink(FileUtil.appendName(_src, "loop").toPath(), _src.toPath());
                Files.createSymbolicLink(FileUtil.appendName(_src, "broken").toPath(), FileUtil.appendName(_src, "gone").toPath());

                create(root(_src), null, "", _tar);
                extractTar();

                assertEquals("content", readExtracted("real.txt"));
                assertEquals("a link to a file should arrive as that file's content", "content", readExtracted("link.txt"));
                assertFalse("a link to a directory must not be followed", FileUtil.appendName(_dest, "loop").exists());
                assertFalse("a broken link must not fail the archive", FileUtil.appendName(_dest, "broken").exists());
            }
            catch (UnsupportedOperationException | FileSystemException e)
            {
                // Creating symlinks needs a privilege this filesystem does not grant; nothing to assert.
            }
        }

        @Test
        public void copiesUpToTheBudget() throws IOException
        {
            byte[] payload = "hello".getBytes(StandardCharsets.UTF_8);
            assertEquals(payload.length, copyBounded(new ByteArrayInputStream(payload), OutputStream.nullOutputStream(), payload.length));
        }

        private void writeSource(String name, String content) throws IOException
        {
            Files.writeString(FileUtil.appendName(_src, name).toPath(), content);
        }

        private String readExtracted(String name) throws IOException
        {
            return Files.readString(FileUtil.appendPath(_dest, Path.parse(name)).toPath());
        }

        private static FileLike root(File dir)
        {
            return new FileSystemLike.Builder(dir).readwrite().root();
        }

        private static TarArchiveEntry linkEntry(String name, byte linkFlag)
        {
            TarArchiveEntry entry = new TarArchiveEntry(name, linkFlag);
            entry.setLinkName("/etc/passwd");
            return entry;
        }

        private static void addEntry(TarArchiveOutputStream out, TarArchiveEntry entry, String content) throws IOException
        {
            byte[] payload = content.getBytes(StandardCharsets.UTF_8);
            entry.setSize(payload.length);
            out.putArchiveEntry(entry);
            out.write(payload);
            out.closeArchiveEntry();
        }

        private void extractTar() throws IOException
        {
            try (InputStream in = new FileInputStream(_tar))
            {
                extract(in, root(_dest), false, UnsafeEntries.REJECT);
            }
        }

        private void writeTar(TarArchiveEntry entry, String content) throws IOException
        {
            try (TarArchiveOutputStream out = new TarArchiveOutputStream(new FileOutputStream(_tar)))
            {
                addEntry(out, entry, content);
            }
        }

        private void assertRejected(TarArchiveEntry entry, String content, String message) throws IOException
        {
            writeTar(entry, content);
            IOException e = assertThrows(IOException.class, this::extractTar);
            assertTrue(e.getMessage(), e.getMessage().contains(message));
        }
    }
}
