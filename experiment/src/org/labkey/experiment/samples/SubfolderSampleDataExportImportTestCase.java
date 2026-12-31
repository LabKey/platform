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
package org.labkey.experiment.samples;

import org.apache.logging.log4j.Level;
import org.jetbrains.annotations.NotNull;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.labkey.api.admin.FolderArchiveDataTypes;
import org.labkey.api.admin.FolderExportContext;
import org.labkey.api.admin.FolderImportContext;
import org.labkey.api.admin.FolderImporter;
import org.labkey.api.admin.StaticLoggerGetter;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.TableSelector;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.ExpData;
import org.labkey.api.exp.api.ExpDataClass;
import org.labkey.api.exp.api.ExpMaterial;
import org.labkey.api.exp.api.ExpObject;
import org.labkey.api.exp.api.ExpRun;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.exp.api.SampleTypeTestHelper;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.exp.query.ExpSchema;
import org.labkey.api.gwt.client.model.GWTPropertyDescriptor;
import org.labkey.api.qc.DataState;
import org.labkey.api.qc.DataStateManager;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryUpdateServiceTestUtil;
import org.labkey.api.security.User;
import org.labkey.api.test.CapturingLogger;
import org.labkey.api.test.TestTimeout;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.TestContext;
import org.labkey.api.view.ViewBackgroundInfo;
import org.labkey.api.writer.MemoryVirtualFile;
import org.labkey.api.writer.VirtualFile;
import org.labkey.experiment.api.ExpProvisionedTableTestHelper;
import org.labkey.experiment.api.ExperimentServiceImpl;
import org.labkey.experiment.xar.XarImportContext;
import org.labkey.folder.xml.FolderDocument;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static java.util.Collections.emptyList;
import static org.labkey.experiment.samples.SampleDataTestHelper.insertSample;
import static org.labkey.experiment.samples.SampleDataTestHelper.insertSource;
import static org.labkey.experiment.samples.SampleDataTestHelper.names;

/** GH Issue 1754: round trips a subfolder's samples and sources whose types are defined in the project */
@TestTimeout(TestTimeout.DEFAULT * 5)
public class SubfolderSampleDataExportImportTestCase extends Assert
{
    private static final String SOURCE_PROJECT = "SubfolderSampleDataTest Source";
    private static final String TARGET_PROJECT = "SubfolderSampleDataTest Target";
    private static final String TARGET_WITHOUT_SAMPLE_TYPE = "SubfolderSampleDataTest No Sample Type";
    private static final String TARGET_WITHOUT_DATA_CLASS = "SubfolderSampleDataTest No Data Class";
    private static final String TARGET_WITHOUT_TYPES = "SubfolderSampleDataTest No Types";
    private static final String TARGET_WITH_FOLDER_TYPES = "SubfolderSampleDataTest Folder Types";
    private static final String TARGET_WITHOUT_FIELD = "SubfolderSampleDataTest No Field";
    private static final String REQUIRED_PARENT_SOURCE_PROJECT = "SubfolderSampleDataTest Required Parent Source";
    private static final String REQUIRED_PARENT_TARGET_PROJECT = "SubfolderSampleDataTest Required Parent Target";
    private static final String LINEAGE_SOURCE_PROJECT = "SubfolderSampleDataTest Lineage Source";
    private static final String LINEAGE_TARGET_PROJECT = "SubfolderSampleDataTest Lineage Target";
    private static final String MISSING_PARENT_PROJECT = "SubfolderSampleDataTest Missing Parent";
    private static final String REQUIRED_LINEAGE_SOURCE_PROJECT = "SubfolderSampleDataTest Required Lineage Source";
    private static final String REQUIRED_LINEAGE_TARGET_PROJECT = "SubfolderSampleDataTest Required Lineage Target";
    private static final String FAILED_FOLDER_PROJECT = "SubfolderSampleDataTest Failed Folder";
    private static final List<String> PROJECTS = List.of(SOURCE_PROJECT, TARGET_PROJECT, TARGET_WITHOUT_SAMPLE_TYPE, TARGET_WITHOUT_DATA_CLASS, TARGET_WITHOUT_TYPES,
        TARGET_WITH_FOLDER_TYPES, TARGET_WITHOUT_FIELD, REQUIRED_PARENT_SOURCE_PROJECT, REQUIRED_PARENT_TARGET_PROJECT,
        LINEAGE_SOURCE_PROJECT, LINEAGE_TARGET_PROJECT, MISSING_PARENT_PROJECT, REQUIRED_LINEAGE_SOURCE_PROJECT, REQUIRED_LINEAGE_TARGET_PROJECT,
        FAILED_FOLDER_PROJECT);
    private static final String SUBFOLDER = "Sub";
    private static final String SIBLING_SUBFOLDER = "Zsibling";

    private static final String SAMPLE_TYPE = "SubfolderDataSamples";
    private static final String DATA_CLASS = "SubfolderDataSources";
    private static final String OTHER_DATA_CLASS = "SubfolderDataOtherSources";
    private static final String NOTES_FIELD = "Notes";

    private static final String PROJECT_SAMPLE = "ProjectSample";
    private static final String PROJECT_SAMPLE_NOTES = "project sample notes";
    private static final String PROJECT_SAMPLE_ALIAS = "project-sample-alias";
    private static final String CHILD_NOTES = "child notes";
    private static final String SOURCE = "Source";
    private static final String CHILD_SOURCE = "ChildSource";
    private static final String SAMPLE = "Sample";
    private static final String CHILD_SAMPLE = "ChildSample";
    private static final String ALIQUOT = "Aliquot";
    private static final String CHILD_OF_PROJECT_SAMPLE = "ChildOfProjectSample";

    private static final String SIBLING_SAMPLE = "SiblingSample";
    private static final String CHILD_OF_SIBLING_SAMPLE = "ChildOfSiblingSample";
    private static final String PROJECT_SAMPLE_ALIQUOT = "ProjectSampleAliquot";
    private static final String ALIQUOT_OF_ALIQUOT = "AliquotOfAliquot";
    private static final String SAMPLE_WITH_CHILD_SOURCE = "SampleWithChildSource";
    private static final String LOCKED_STATUS = "SubfolderDataLocked";

    private static final Set<String> SUBFOLDER_SOURCES = Set.of(SOURCE, CHILD_SOURCE);
    private static final Set<String> SUBFOLDER_SAMPLES = Set.of(SAMPLE, CHILD_SAMPLE, ALIQUOT, CHILD_OF_PROJECT_SAMPLE);

    private static User _user;
    private static MemoryVirtualFile _archive;

    @BeforeClass
    public static void setup() throws Exception
    {
        _user = TestContext.get().getUser();

        JunitUtil.deleteProjects(PROJECTS);
        Folders source = createFolders(SOURCE_PROJECT);

        createDataClass(source.project());
        insertSource(source.sub(), DATA_CLASS, SOURCE, Map.of(NOTES_FIELD, "source notes"));
        insertSource(source.sub(), DATA_CLASS, CHILD_SOURCE, Map.of(ExpData.DATA_INPUTS_PREFIX + DATA_CLASS, SOURCE));

        ExpSampleType sampleType = createSampleType(source.project());
        insertSample(source.project(), sampleType, PROJECT_SAMPLE, Map.of(NOTES_FIELD, PROJECT_SAMPLE_NOTES, "Alias", PROJECT_SAMPLE_ALIAS));
        insertSample(source.sub(), sampleType, SAMPLE, Map.of(NOTES_FIELD, "sample notes", ExpData.DATA_INPUTS_PREFIX + DATA_CLASS, SOURCE));
        insertSample(source.sub(), sampleType, CHILD_SAMPLE, Map.of(ExpMaterial.MATERIAL_INPUTS_PREFIX + SAMPLE_TYPE, SAMPLE));
        insertSample(source.sub(), sampleType, ALIQUOT, Map.of(ExpMaterial.ALIQUOTED_FROM_INPUT, SAMPLE));
        insertSample(source.sub(), sampleType, CHILD_OF_PROJECT_SAMPLE, Map.of(NOTES_FIELD, CHILD_NOTES, ExpMaterial.MATERIAL_INPUTS_PREFIX + SAMPLE_TYPE, PROJECT_SAMPLE));

        _archive = export(source.sub());
    }

    @AfterClass
    public static void cleanup()
    {
        // Statics outlive the test; MemTracker flags anything they still reference
        _archive = null;
        _user = null;

        JunitUtil.deleteProjects(PROJECTS);
    }

    private record Folders(Container project, Container sub) {}

    private static Folders createFolders(String projectName)
    {
        assertTrue("add " + projectName + " to PROJECTS so that it gets deleted", PROJECTS.contains(projectName));
        Container project = ContainerManager.ensureContainer(projectName, _user);
        return new Folders(project, ContainerManager.ensureContainer(project, SUBFOLDER, _user));
    }

    private static GWTPropertyDescriptor notesProperty()
    {
        return new GWTPropertyDescriptor(NOTES_FIELD, PropertyType.STRING.getTypeUri());
    }

    private static ExpSampleType createSampleType(Container project) throws Exception
    {
        return SampleTypeTestHelper.create(project, _user, SAMPLE_TYPE, notesProperty());
    }

    private static ExpDataClass createDataClass(Container project) throws Exception
    {
        return createDataClass(project, DATA_CLASS);
    }

    private static ExpDataClass createDataClass(Container project, String name) throws Exception
    {
        return ExperimentServiceImpl.get().createDataClass(project, _user, name, null, List.of(notesProperty()), emptyList(), null, null);
    }

    private static MemoryVirtualFile export(Container c) throws Exception
    {
        CapturingLogger log = new CapturingLogger();
        MemoryVirtualFile root = new MemoryVirtualFile();
        Set<String> dataTypes = Set.of(FolderArchiveDataTypes.DATA_CLASS_DESIGNS, FolderArchiveDataTypes.DATA_CLASS_DATA,
                FolderArchiveDataTypes.SAMPLE_TYPE_DESIGNS, FolderArchiveDataTypes.SAMPLE_TYPE_DATA);
        FolderExportContext ctx = new FolderExportContext(_user, c, dataTypes, "new", new StaticLoggerGetter(log));
        // ExperimentModule's order: the source TSVs would otherwise cache ${AutoFileLSID} as the sources' LSID in the sample runs
        for (AbstractExpFolderWriter writer : List.of(new SampleTypeFolderWriter.SampleTypeDataWriter(), new DataClassFolderWriter.DataClassDataWriter()))
        {
            writer.initialize(ctx);
            writer.write(c, ctx, root);
        }
        assertEquals("problems logged by the export", List.of(), log.getMessages(Level.WARN));
        return root;
    }

    private static CapturingLogger importArchive(Container c) throws Exception
    {
        return importArchive(c, _archive);
    }

    private static CapturingLogger importArchive(Container c, MemoryVirtualFile archive) throws Exception
    {
        CapturingLogger log = new CapturingLogger();
        importArchive(createImportContext(c, archive, log), archive);
        return log;
    }

    private static FolderImportContext createImportContext(Container c, MemoryVirtualFile archive, CapturingLogger log)
    {
        FolderDocument folderDoc = FolderDocument.Factory.newInstance();
        folderDoc.addNewFolder();
        return new FolderImportContext(_user, c, folderDoc, null, new StaticLoggerGetter(log), archive);
    }

    private static void importArchive(FolderImportContext ctx, MemoryVirtualFile archive) throws Exception
    {
        DataClassFolderImporter.get().process(null, ctx, archive);
        new SampleTypeFolderImporter.Factory().create().process(null, ctx, archive);
    }

    private record FolderArchive(Container target, MemoryVirtualFile archive) {}

    /** Imports the folders in order, then runs the final step as a folder import job does */
    private static CapturingLogger importFolders(FolderArchive... folders) throws Exception
    {
        CapturingLogger log = new CapturingLogger();
        FolderImporter statusImporter = new SampleStatusFolderImporter.Factory().create();
        FolderImportContext rootCtx = null;
        for (FolderArchive folder : folders)
        {
            FolderImportContext ctx = createImportContext(folder.target(), folder.archive(), log);
            if (rootCtx == null)
            {
                rootCtx = ctx;
                rootCtx.enablePostProcess();
            }
            else
                rootCtx.addSubfolderContext(ctx);

            importArchive(ctx, folder.archive());
            statusImporter.process(null, ctx, folder.archive());
        }
        assertNotNull("no folders to import", rootCtx);
        assertEquals("job warnings", List.of(), List.copyOf(statusImporter.postProcess(rootCtx, folders[0].archive())));
        return log;
    }

    private static DataState createLockedStatus(Container project)
    {
        DataState state = new DataState();
        state.setContainer(project);
        state.setLabel(LOCKED_STATUS);
        state.setStateType(ExpSchema.SampleStateType.Locked.name());
        return DataStateManager.getInstance().insertState(_user, state);
    }

    private static Set<String> getSampleNames(Container c, String sampleLsid)
    {
        SimpleFilter filter = SimpleFilter.createContainerFilter(c);
        filter.addCondition(FieldKey.fromParts("CpasType"), sampleLsid);
        return Set.copyOf(new TableSelector(ExperimentService.get().getTinfoMaterial().getColumn("Name"), filter, null).getArrayList(String.class));
    }

    private static Set<String> getSourceNames(Container c, ExpDataClass dataClass)
    {
        SimpleFilter filter = SimpleFilter.createContainerFilter(c);
        filter.addCondition(FieldKey.fromParts("ClassId"), dataClass.getRowId());
        return Set.copyOf(new TableSelector(ExperimentService.get().getTinfoData().getColumn("Name"), filter, null).getArrayList(String.class));
    }

    private static @NotNull ExpMaterial getSample(Container c, ExpSampleType sampleType, String name)
    {
        ExpMaterial sample = sampleType.getSample(c, name);
        assertNotNull("expected sample " + name + " in " + c.getPath(), sample);
        return sample;
    }

    private static @NotNull ExpData getSource(Container project, String name)
    {
        ExpDataClass dataClass = ExperimentService.get().getDataClass(project, DATA_CLASS);
        assertNotNull("expected data class " + DATA_CLASS + " in " + project.getPath(), dataClass);
        ExpData source = ExperimentService.get().getExpData(dataClass, name);
        assertNotNull("expected source " + name, source);
        return source;
    }

    private static @NotNull ExpRun getRun(Container c, ExpSampleType sampleType, String name)
    {
        ExpRun run = getSample(c, sampleType, name).getRun();
        assertNotNull("expected " + name + " to have a derivation run", run);
        assertEquals("container of the run for " + name, c, run.getContainer());
        return run;
    }

    private static void assertNoTypes(Container c)
    {
        assertEquals("sample types created in " + c.getPath(), Set.of(), names(SampleTypeService.get().getSampleTypes(c, false)));
        assertEquals("data classes created in " + c.getPath(), Set.of(), names(ExperimentService.get().getDataClasses(c, false)));
        assertEquals("domains created in " + c.getPath(), 0, PropertyService.get().getDomains(c).size());
    }

    private static void assertLogged(CapturingLogger log, Level level, String text)
    {
        assertTrue("expected " + level + " message with: " + text, log.getMessages(level).stream().anyMatch(message -> message.contains(text)));
    }

    private static void assertNoSamples(Container c)
    {
        assertFalse("samples in " + c.getPath(), new TableSelector(ExperimentService.get().getTinfoMaterial(), SimpleFilter.createContainerFilter(c), null).exists());
    }

    private static void assertNoSources(Container c)
    {
        SimpleFilter filter = SimpleFilter.createContainerFilter(c);
        filter.addCondition(FieldKey.fromParts("ClassId"), null, CompareType.NONBLANK);
        assertFalse("sources in " + c.getPath(), new TableSelector(ExperimentService.get().getTinfoData(), filter, null).exists());
    }

    private static void assertSources(Container c, ExpDataClass dataClass)
    {
        assertEquals("sources in the subfolder", SUBFOLDER_SOURCES, getSourceNames(c, dataClass));
        assertEquals("sources in the project", Set.of(), getSourceNames(dataClass.getContainer(), dataClass));

        ExpData childSource = ExperimentService.get().getExpData(dataClass, CHILD_SOURCE);
        assertNotNull("expected source " + CHILD_SOURCE, childSource);
        ExpRun run = childSource.getRun();
        assertNotNull("expected " + CHILD_SOURCE + " to have a derivation run", run);
        assertEquals("parents of " + CHILD_SOURCE, Set.of(SOURCE), names(run.getDataInputs().keySet()));
        assertEquals(NOTES_FIELD + " of " + SOURCE, "source notes", new TableSelector(
                QueryUpdateServiceTestUtil.getTable(_user, c, ExpProvisionedTableTestHelper.expDataSchemaKey, DATA_CLASS).getColumn(NOTES_FIELD),
                new SimpleFilter(FieldKey.fromParts("Name"), SOURCE), null).getObject(String.class));
    }

    @Test
    public void archiveFiles()
    {
        VirtualFile sampleDir = _archive.getDir(SampleTypeFolderWriter.DEFAULT_DIRECTORY);
        assertEquals("sample files", Set.of(
                SampleTypeFolderWriter.SAMPLE_TYPE_PREFIX + SAMPLE_TYPE + ".tsv",
                SampleTypeFolderWriter.SAMPLE_STATUS_PREFIX + SAMPLE_TYPE + ".tsv",
                AbstractExpFolderWriter.XAR_RUNS_NAME,
                AbstractExpFolderWriter.XAR_CROSS_FOLDER_RUNS_NAME), Set.copyOf(sampleDir.list()));

        VirtualFile sourceDir = _archive.getDir(DataClassFolderWriter.DEFAULT_DIRECTORY);
        assertEquals("source files", Set.of(
                DataClassFolderWriter.DATA_CLASS_PREFIX + DATA_CLASS + ".tsv",
                AbstractExpFolderWriter.XAR_RUNS_NAME), Set.copyOf(sourceDir.list()));
    }

    /** The user exporting a subfolder may not be able to read the folders its parents are in */
    @Test
    public void parentDetailsAreNotExported() throws Exception
    {
        String xarXml = null;
        try (ZipInputStream zip = new ZipInputStream(_archive.getDir(SampleTypeFolderWriter.DEFAULT_DIRECTORY).getInputStream(AbstractExpFolderWriter.XAR_CROSS_FOLDER_RUNS_NAME)))
        {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry())
            {
                if (entry.getName().equals(AbstractExpFolderWriter.XAR_CROSS_FOLDER_RUNS_NAME + ".xml"))
                    xarXml = new String(zip.readAllBytes(), StandardCharsets.UTF_8);
            }
        }

        assertNotNull("no XML in " + AbstractExpFolderWriter.XAR_CROSS_FOLDER_RUNS_NAME, xarXml);
        for (String expected : List.of(PROJECT_SAMPLE, CHILD_NOTES))
            assertTrue("expected in the archive: " + expected, xarXml.contains(expected));
        for (String unexpected : List.of(PROJECT_SAMPLE_NOTES, PROJECT_SAMPLE_ALIAS))
            assertFalse("not expected in the archive: " + unexpected, xarXml.contains(unexpected));
    }

    @Test
    public void rowsUseProjectTypes() throws Exception
    {
        Folders target = createFolders(TARGET_PROJECT);
        ExpDataClass dataClass = createDataClass(target.project());
        ExpSampleType sampleType = createSampleType(target.project());
        insertSample(target.project(), sampleType, PROJECT_SAMPLE, Map.of());

        CapturingLogger log = importArchive(target.sub());

        assertEquals("errors logged by the import", List.of(), log.getMessages(Level.ERROR));
        assertNoTypes(target.sub());
        assertSources(target.sub(), dataClass);

        assertEquals("samples in the subfolder", SUBFOLDER_SAMPLES, getSampleNames(target.sub(), sampleType.getLSID()));
        assertEquals("samples in the project", Set.of(PROJECT_SAMPLE), getSampleNames(target.project(), sampleType.getLSID()));
        assertEquals(NOTES_FIELD + " of " + SAMPLE, "sample notes", new TableSelector(SampleTypeTestHelper.getTable(target.sub(), _user, sampleType).getColumn(NOTES_FIELD),
                new SimpleFilter(FieldKey.fromParts("Name"), SAMPLE), null).getObject(String.class));

        assertEquals("source parents of " + SAMPLE, Set.of(SOURCE), names(getRun(target.sub(), sampleType, SAMPLE).getDataInputs().keySet()));
        assertEquals("sample parents of " + CHILD_SAMPLE, Set.of(SAMPLE), names(getRun(target.sub(), sampleType, CHILD_SAMPLE).getMaterialInputs().keySet()));
        assertEquals("sample parents of " + ALIQUOT, Set.of(SAMPLE), names(getRun(target.sub(), sampleType, ALIQUOT).getMaterialInputs().keySet()));
        assertEquals("aliquoted from LSID of " + ALIQUOT, getSample(target.sub(), sampleType, SAMPLE).getLSID(), getSample(target.sub(), sampleType, ALIQUOT).getAliquotedFromLSID());

        assertNull("lineage with a parent in the project needs the final step", getSample(target.sub(), sampleType, CHILD_OF_PROJECT_SAMPLE).getRun());
        assertLogged(log, Level.WARN, AbstractExpFolderWriter.XAR_CROSS_FOLDER_RUNS_NAME);
    }

    @Test
    public void missingSampleTypeSkipsItsData() throws Exception
    {
        Folders target = createFolders(TARGET_WITHOUT_SAMPLE_TYPE);
        ExpDataClass dataClass = createDataClass(target.project());

        CapturingLogger log = importArchive(target.sub());

        assertLogged(log, Level.ERROR, SampleTypeFolderWriter.SAMPLE_TYPE_PREFIX + SAMPLE_TYPE + ".tsv");
        assertNoTypes(target.sub());
        assertNoSamples(target.sub());
        assertSources(target.sub(), dataClass);
    }

    /** The sample runs archive also declares the data class, so importing it would create the data class */
    @Test
    public void missingDataClassSkipsSampleRuns() throws Exception
    {
        Folders target = createFolders(TARGET_WITHOUT_DATA_CLASS);
        ExpSampleType sampleType = createSampleType(target.project());

        CapturingLogger log = importArchive(target.sub());

        assertLogged(log, Level.ERROR, DataClassFolderWriter.DATA_CLASS_PREFIX + DATA_CLASS + ".tsv");
        assertNoTypes(target.sub());
        assertNoSources(target.sub());
        assertEquals("samples in the subfolder", SUBFOLDER_SAMPLES, getSampleNames(target.sub(), sampleType.getLSID()));
        assertNull("run for " + SAMPLE, getSample(target.sub(), sampleType, SAMPLE).getRun());
    }

    @Test
    public void projectWithoutTypesSkipsData() throws Exception
    {
        Container project = createFolders(TARGET_WITHOUT_TYPES).project();

        CapturingLogger log = importArchive(project);

        assertLogged(log, Level.ERROR, SampleTypeFolderWriter.SAMPLE_TYPE_PREFIX + SAMPLE_TYPE + ".tsv");
        assertLogged(log, Level.ERROR, DataClassFolderWriter.DATA_CLASS_PREFIX + DATA_CLASS + ".tsv");
        assertNoTypes(project);
        assertNoSamples(project);
        assertNoSources(project);
    }

    @Test
    public void rowsUseFolderTypes() throws Exception
    {
        Folders target = createFolders(TARGET_WITH_FOLDER_TYPES);
        ExpDataClass dataClass = createDataClass(target.sub());
        ExpSampleType sampleType = createSampleType(target.sub());

        CapturingLogger log = importArchive(target.sub());

        assertEquals("errors logged by the import", List.of(), log.getMessages(Level.ERROR));
        assertNoTypes(target.project());
        assertEquals("sources in the subfolder", SUBFOLDER_SOURCES, getSourceNames(target.sub(), dataClass));
        assertEquals("samples in the subfolder", SUBFOLDER_SAMPLES, getSampleNames(target.sub(), sampleType.getLSID()));
    }

    @Test
    public void missingFieldIsLogged() throws Exception
    {
        Folders target = createFolders(TARGET_WITHOUT_FIELD);
        createDataClass(target.project());
        SampleTypeTestHelper.create(target.project(), _user, SAMPLE_TYPE);

        CapturingLogger log = importArchive(target.sub());

        assertLogged(log, Level.WARN, "'" + SAMPLE_TYPE + "' has no field '" + NOTES_FIELD + "'");
    }

    @Test
    public void skippedRunsSkipRequiredParentCheck() throws Exception
    {
        Folders source = createFolders(REQUIRED_PARENT_SOURCE_PROJECT);
        createDataClass(source.project());
        createDataClass(source.project(), OTHER_DATA_CLASS);
        insertSource(source.sub(), OTHER_DATA_CLASS, "OtherSource", Map.of());
        insertSource(source.sub(), DATA_CLASS, CHILD_SOURCE, Map.of(ExpData.DATA_INPUTS_PREFIX + OTHER_DATA_CLASS, "OtherSource"));

        Folders target = createFolders(REQUIRED_PARENT_TARGET_PROJECT);
        ExpDataClass dataClass = createDataClass(target.project());
        dataClass.setImportAliasMap(Map.of("Parent", Map.of("inputType", ExpData.DATA_INPUTS_PREFIX + OTHER_DATA_CLASS, "required", true)));
        dataClass.save(_user);

        CapturingLogger log = importArchive(target.sub(), export(source.sub()));

        assertLogged(log, Level.ERROR, DataClassFolderWriter.DATA_CLASS_PREFIX + OTHER_DATA_CLASS + ".tsv");
        assertEquals("sources in the subfolder", Set.of(CHILD_SOURCE), getSourceNames(target.sub(), dataClass));
    }

    @Test
    public void lineageBetweenFolders() throws Exception
    {
        Folders source = createFolders(LINEAGE_SOURCE_PROJECT);
        Container sourceSibling = ContainerManager.ensureContainer(source.project(), SIBLING_SUBFOLDER, _user);
        ExpSampleType sourceType = createSampleType(source.project());
        insertSample(source.project(), sourceType, PROJECT_SAMPLE, Map.of());
        insertSample(source.sub(), sourceType, CHILD_OF_PROJECT_SAMPLE, Map.of(ExpMaterial.MATERIAL_INPUTS_PREFIX + SAMPLE_TYPE, PROJECT_SAMPLE));
        insertSample(source.sub(), sourceType, PROJECT_SAMPLE_ALIQUOT, Map.of(ExpMaterial.ALIQUOTED_FROM_INPUT, PROJECT_SAMPLE));
        insertSample(source.sub(), sourceType, ALIQUOT_OF_ALIQUOT, Map.of(ExpMaterial.ALIQUOTED_FROM_INPUT, PROJECT_SAMPLE_ALIQUOT));
        insertSample(source.sub(), sourceType, SIBLING_SAMPLE, Map.of());
        insertSample(source.sub(), sourceType, CHILD_OF_SIBLING_SAMPLE, Map.of(ExpMaterial.MATERIAL_INPUTS_PREFIX + SAMPLE_TYPE, SIBLING_SAMPLE));
        // Only a move creates lineage between sibling subfolders
        SampleTypeService.get().moveSamples(List.of(getSample(source.sub(), sourceType, SIBLING_SAMPLE)), source.sub(), sourceSibling, _user, null, null);
        ExpMaterial lockedAliquot = getSample(source.sub(), sourceType, PROJECT_SAMPLE_ALIQUOT);
        lockedAliquot.setSampleStateId(createLockedStatus(source.project()).getRowId());
        lockedAliquot.save(_user);
        createDataClass(source.project());
        insertSource(source.project(), DATA_CLASS, SOURCE, Map.of());
        insertSource(source.project(), DATA_CLASS, CHILD_SOURCE, Map.of());
        insertSample(source.project(), sourceType, SAMPLE_WITH_CHILD_SOURCE, Map.of());
        ExpData childSource = getSource(source.project(), CHILD_SOURCE);
        ExperimentService.get().derive(Map.of(), Map.of(getSource(source.project(), SOURCE), "Source"),
                Map.of(getSample(source.project(), sourceType, SAMPLE_WITH_CHILD_SOURCE), "Sample"), Map.of(childSource, "Source"),
                new ViewBackgroundInfo(source.project(), _user, null), new CapturingLogger());
        // Moves the run too, but not its sample
        ExperimentServiceImpl.get().moveDataClassObjects(List.of(childSource), source.project(), source.sub(), _user, new BatchValidationException(), null, null);

        Folders target = createFolders(LINEAGE_TARGET_PROJECT);
        Container sibling = ContainerManager.ensureContainer(target.project(), SIBLING_SUBFOLDER, _user);
        ExpSampleType sampleType = createSampleType(target.project());
        createDataClass(target.project());
        createLockedStatus(target.project());

        CapturingLogger log = importFolders(
                new FolderArchive(target.project(), export(source.project())),
                new FolderArchive(target.sub(), export(source.sub())),
                new FolderArchive(sibling, export(sourceSibling)));

        assertEquals("problems logged by the import", List.of(), log.getMessages(Level.WARN));
        assertNoTypes(target.sub());
        assertNoTypes(sibling);
        assertEquals("samples in the project", Set.of(PROJECT_SAMPLE, SAMPLE_WITH_CHILD_SOURCE), getSampleNames(target.project(), sampleType.getLSID()));
        assertEquals("samples in the sibling", Set.of(SIBLING_SAMPLE), getSampleNames(sibling, sampleType.getLSID()));
        assertEquals("samples in the subfolder", Set.of(CHILD_OF_PROJECT_SAMPLE, PROJECT_SAMPLE_ALIQUOT, ALIQUOT_OF_ALIQUOT, CHILD_OF_SIBLING_SAMPLE),
                getSampleNames(target.sub(), sampleType.getLSID()));

        Map.of(
            CHILD_OF_PROJECT_SAMPLE, PROJECT_SAMPLE,
            PROJECT_SAMPLE_ALIQUOT, PROJECT_SAMPLE,
            ALIQUOT_OF_ALIQUOT, PROJECT_SAMPLE_ALIQUOT,
            CHILD_OF_SIBLING_SAMPLE, SIBLING_SAMPLE
        ).forEach((child, parent) ->
            assertEquals("sample parents of " + child, Set.of(getSample(target.project(), sampleType, parent).getRowId()),
                    getRun(target.sub(), sampleType, child).getMaterialInputs().keySet().stream().map(ExpObject::getRowId).collect(Collectors.toSet())));

        ExpData importedChildSource = getSource(target.project(), CHILD_SOURCE);
        assertEquals("folder of " + CHILD_SOURCE, target.sub(), importedChildSource.getContainer());
        ExpRun mixedRun = getRun(target.project(), sampleType, SAMPLE_WITH_CHILD_SOURCE);
        assertEquals("source parents of " + SAMPLE_WITH_CHILD_SOURCE, Set.of(SOURCE), names(mixedRun.getDataInputs().keySet()));
        assertEquals("run of " + CHILD_SOURCE, mixedRun, importedChildSource.getRun());

        ExpMaterial root = getSample(target.project(), sampleType, PROJECT_SAMPLE);
        for (String aliquot : List.of(PROJECT_SAMPLE_ALIQUOT, ALIQUOT_OF_ALIQUOT))
            assertEquals("root of " + aliquot, (Long) root.getRowId(), getSample(target.sub(), sampleType, aliquot).getRootMaterialRowId());
        Map.of(PROJECT_SAMPLE_ALIQUOT, PROJECT_SAMPLE, ALIQUOT_OF_ALIQUOT, PROJECT_SAMPLE_ALIQUOT).forEach((aliquot, parent) ->
            assertEquals("aliquoted from LSID of " + aliquot, getSample(target.project(), sampleType, parent).getLSID(), getSample(target.sub(), sampleType, aliquot).getAliquotedFromLSID()));
        assertEquals("aliquot count of " + PROJECT_SAMPLE, 2, root.getAliquotCount());
        assertEquals("status of " + PROJECT_SAMPLE_ALIQUOT, LOCKED_STATUS, getSample(target.sub(), sampleType, PROJECT_SAMPLE_ALIQUOT).getStateLabel());
    }

    @Test
    public void missingParentSampleIsLogged() throws Exception
    {
        Folders target = createFolders(MISSING_PARENT_PROJECT);
        createDataClass(target.project());
        ExpSampleType sampleType = createSampleType(target.project());

        CapturingLogger log = importFolders(new FolderArchive(target.sub(), _archive));

        assertEquals("errors logged by the import", List.of(), log.getMessages(Level.ERROR));
        assertLogged(log, Level.WARN, PROJECT_SAMPLE);
        assertEquals("samples in the subfolder", SUBFOLDER_SAMPLES, getSampleNames(target.sub(), sampleType.getLSID()));
        assertEquals("samples in the project", Set.of(), getSampleNames(target.project(), sampleType.getLSID()));
        assertNull("run for " + CHILD_OF_PROJECT_SAMPLE, getSample(target.sub(), sampleType, CHILD_OF_PROJECT_SAMPLE).getRun());
        assertEquals("aliquot count of " + SAMPLE, 1, getSample(target.sub(), sampleType, SAMPLE).getAliquotCount());
    }

    /** A folder import job runs the final step even when a folder fails */
    @Test
    public void failedFolderIsLeftOutOfFinalStep() throws Exception
    {
        Folders target = createFolders(FAILED_FOLDER_PROJECT);
        Container sibling = ContainerManager.ensureContainer(target.project(), SIBLING_SUBFOLDER, _user);
        createDataClass(target.project());
        ExpSampleType sampleType = createSampleType(target.project());
        insertSample(target.project(), sampleType, PROJECT_SAMPLE, Map.of());

        MemoryVirtualFile badArchive = export(target.project());
        try (OutputStream out = badArchive.getDir(SampleTypeFolderWriter.DEFAULT_DIRECTORY).getOutputStream(AbstractExpFolderWriter.XAR_RUNS_NAME))
        {
            out.write("not a XAR".getBytes(StandardCharsets.UTF_8));
        }

        CapturingLogger log = new CapturingLogger();
        FolderImportContext rootCtx = createImportContext(target.sub(), _archive, log);
        rootCtx.enablePostProcess();
        importArchive(rootCtx, _archive);
        FolderImportContext siblingCtx = createImportContext(sibling, badArchive, log);
        rootCtx.addSubfolderContext(siblingCtx);
        assertThrows(Exception.class, () -> importArchive(siblingCtx, badArchive));
        assertEquals("sample types to finish", List.of(), List.copyOf(XarImportContext.getOrAdd(siblingCtx).getSampleTypes()));

        List<String> importErrors = log.getMessages(Level.ERROR);
        new SampleStatusFolderImporter.Factory().create().postProcess(rootCtx, _archive);
        assertEquals("errors logged by the final step", importErrors, log.getMessages(Level.ERROR));
        assertEquals("sample parents of " + CHILD_OF_PROJECT_SAMPLE, Set.of(PROJECT_SAMPLE),
                names(getRun(target.sub(), sampleType, CHILD_OF_PROJECT_SAMPLE).getMaterialInputs().keySet()));
        assertNoSamples(sibling);
    }

    @Test
    public void requiredParentsAreCheckedAfterAllFolders() throws Exception
    {
        String childSource = "OtherSource";
        Folders source = createFolders(REQUIRED_LINEAGE_SOURCE_PROJECT);
        Container sourceSibling = ContainerManager.ensureContainer(source.project(), SIBLING_SUBFOLDER, _user);
        createDataClass(source.project());
        createDataClass(source.project(), OTHER_DATA_CLASS);
        insertSource(source.project(), DATA_CLASS, SOURCE, Map.of());
        insertSource(source.sub(), OTHER_DATA_CLASS, childSource, Map.of(ExpData.DATA_INPUTS_PREFIX + DATA_CLASS, SOURCE));
        insertSource(sourceSibling, OTHER_DATA_CLASS, "Orphan", Map.of());
        insertSample(sourceSibling, createSampleType(source.project()), SIBLING_SAMPLE, Map.of());

        Folders target = createFolders(REQUIRED_LINEAGE_TARGET_PROJECT);
        Container sibling = ContainerManager.ensureContainer(target.project(), SIBLING_SUBFOLDER, _user);
        createDataClass(target.project());
        ExpDataClass otherDataClass = createDataClass(target.project(), OTHER_DATA_CLASS);
        Map<String, Map<String, Object>> requiredParent = Map.of("Parent", Map.of("inputType", ExpData.DATA_INPUTS_PREFIX + DATA_CLASS, "required", true));
        otherDataClass.setImportAliasMap(requiredParent);
        otherDataClass.save(_user);
        ExpSampleType sampleType = createSampleType(target.project());
        sampleType.setImportAliasMap(requiredParent);
        sampleType.save(_user);

        CapturingLogger log = importFolders(new FolderArchive(sibling, export(sourceSibling)));
        assertEquals("errors logged by the import", 2, log.getMessages(Level.ERROR).size());
        for (String type : List.of(SAMPLE_TYPE, OTHER_DATA_CLASS))
            assertLogged(log, Level.ERROR, "'" + DATA_CLASS + "' cannot be required as a parent type of '" + type + "'");

        // The sibling's rows aren't part of this import
        log = importFolders(new FolderArchive(target.project(), export(source.project())), new FolderArchive(target.sub(), export(source.sub())));
        assertEquals("problems logged by the import", List.of(), log.getMessages(Level.WARN));
        ExpData child = ExperimentService.get().getExpData(otherDataClass, childSource);
        assertNotNull("expected source " + childSource, child);
        assertNotNull("expected " + childSource + " to have a derivation run", child.getRun());
        assertEquals("parents of " + childSource, Set.of(SOURCE), names(child.getRun().getDataInputs().keySet()));
    }
}
