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

import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.labkey.api.admin.FolderImportContext;
import org.labkey.api.admin.StaticLoggerGetter;
import org.labkey.api.assay.AbstractTsvAssayProvider;
import org.labkey.api.assay.AssayDomainService;
import org.labkey.api.assay.AssayService;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DbScope;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.ObjectProperty;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.ProtocolParameter;
import org.labkey.api.exp.api.ExpData;
import org.labkey.api.exp.api.ExpDataClass;
import org.labkey.api.exp.api.ExpExperiment;
import org.labkey.api.exp.api.ExpMaterial;
import org.labkey.api.exp.api.ExpObject;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpRun;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.exp.api.SampleTypeTestHelper;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.exp.xar.LSIDRelativizer;
import org.labkey.api.gwt.client.assay.model.GWTProtocol;
import org.labkey.api.pipeline.PipeRoot;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.security.User;
import org.labkey.api.test.TestTimeout;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ViewBackgroundInfo;
import org.labkey.api.writer.MemoryVirtualFile;
import org.labkey.experiment.CompressedInputStreamXarSource;
import org.labkey.experiment.XarExporter;
import org.labkey.experiment.XarReader;
import org.labkey.experiment.api.ExperimentServiceImpl;
import org.labkey.experiment.xar.FolderXarImporterFactory;
import org.labkey.experiment.xar.XarExportSelection;
import org.labkey.folder.xml.FolderDocument;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static java.util.Collections.emptyList;
import static org.labkey.experiment.samples.SampleDataTestHelper.insertSample;
import static org.labkey.experiment.samples.SampleDataTestHelper.insertSource;
import static org.labkey.experiment.samples.SampleDataTestHelper.names;

/**
 * GH Issue 1754: round trips runs whose outputs are in a subfolder and whose parents and types are in the project.
 * The target folders already hold the types and rows, without lineage, as they would once every folder's data is imported.
 */
@TestTimeout(TestTimeout.DEFAULT * 5)
public class CrossFolderRunXarTestCase extends Assert
{
    private static final Logger LOG = LogHelper.getLogger(CrossFolderRunXarTestCase.class, "Cross-folder run XAR test");

    // AbstractPlateBasedAssayProvider.PLATE_TEMPLATE_SUFFIX, which this module can't reference
    private static final String PLATE_TEMPLATE_SUFFIX = "#PlateTemplate";

    private static final String SOURCE_PROJECT = "CrossFolderRunXarTest Source";
    private static final String TARGET_PROJECT = "CrossFolderRunXarTest Target";
    private static final String SUBFOLDER = "Sub";

    private static final String SAMPLE_TYPE = "CrossFolderSamples";
    private static final String SOURCE_ONLY_SAMPLE_TYPE = "CrossFolderSourceOnlySamples";
    private static final String DATA_CLASS = "CrossFolderSources";

    private static final String PARENT_SAMPLE = "ParentSample";
    private static final String PARENT_SOURCE = "ParentSource";
    private static final String UNKNOWN_TYPE_PARENT = "UnknownTypeParent";
    private static final String CHILD_OF_SAMPLE = "ChildOfSample";
    private static final String CHILD_OF_SOURCE = "ChildOfSource";
    private static final String CHILD_OF_UNKNOWN_TYPE = "ChildOfUnknownType";
    private static final String ALIQUOT = "Aliquot";

    private static User _user;
    private static Container _sourceSub;
    private static Container _targetProject;
    private static Container _targetSub;
    private static ExpSampleType _sourceSampleType;
    private static ExpSampleType _targetSampleType;
    private static ExpDataClass _targetDataClass;

    @BeforeClass
    public static void setup() throws Exception
    {
        _user = TestContext.get().getUser();

        JunitUtil.deleteProjects(List.of(SOURCE_PROJECT, TARGET_PROJECT));
        Container sourceProject = ContainerManager.ensureContainer(SOURCE_PROJECT, _user);
        _sourceSub = ContainerManager.ensureContainer(sourceProject, SUBFOLDER, _user);
        _targetProject = ContainerManager.ensureContainer(TARGET_PROJECT, _user);
        _targetSub = ContainerManager.ensureContainer(_targetProject, SUBFOLDER, _user);

        _sourceSampleType = createTypesAndParents(sourceProject);
        ExpSampleType sourceOnlyType = SampleTypeTestHelper.create(sourceProject, _user, SOURCE_ONLY_SAMPLE_TYPE);
        insertSample(sourceProject, sourceOnlyType, UNKNOWN_TYPE_PARENT, Map.of());

        insertSample(_sourceSub, _sourceSampleType, CHILD_OF_SAMPLE, Map.of(ExpMaterial.MATERIAL_INPUTS_PREFIX + SAMPLE_TYPE, PARENT_SAMPLE));
        insertSample(_sourceSub, _sourceSampleType, CHILD_OF_SOURCE, Map.of(ExpData.DATA_INPUTS_PREFIX + DATA_CLASS, PARENT_SOURCE));
        insertSample(_sourceSub, _sourceSampleType, CHILD_OF_UNKNOWN_TYPE, Map.of(ExpMaterial.MATERIAL_INPUTS_PREFIX + SOURCE_ONLY_SAMPLE_TYPE, UNKNOWN_TYPE_PARENT));
        insertSample(_sourceSub, _sourceSampleType, ALIQUOT, Map.of(ExpMaterial.ALIQUOTED_FROM_INPUT, PARENT_SAMPLE));

        _targetSampleType = createTypesAndParents(_targetProject);
        _targetDataClass = ExperimentService.get().getDataClass(_targetProject, DATA_CLASS);
        for (String name : List.of(CHILD_OF_SAMPLE, CHILD_OF_SOURCE, CHILD_OF_UNKNOWN_TYPE, ALIQUOT))
            insertSample(_targetSub, _targetSampleType, name, Map.of());
    }

    @AfterClass
    public static void cleanup()
    {
        // Statics outlive the test; MemTracker flags anything they still reference
        _sourceSampleType = null;
        _targetSampleType = null;
        _targetDataClass = null;
        _sourceSub = null;
        _targetProject = null;
        _targetSub = null;
        _user = null;

        JunitUtil.deleteProjects(List.of(SOURCE_PROJECT, TARGET_PROJECT));
    }

    private static ExpSampleType createTypesAndParents(Container project) throws Exception
    {
        ExpSampleType sampleType = SampleTypeTestHelper.create(project, _user, SAMPLE_TYPE);
        insertSample(project, sampleType, PARENT_SAMPLE, Map.of());

        ExperimentServiceImpl.get().createDataClass(project, _user, DATA_CLASS, null, emptyList(), emptyList(), null, null);
        insertSource(project, DATA_CLASS, PARENT_SOURCE, Map.of());

        return sampleType;
    }

    private static @NotNull ExpMaterial getSample(Container c, ExpSampleType sampleType, String name)
    {
        List<? extends ExpMaterial> samples = sampleType.getSamplesByName(c, List.of(name));
        assertEquals("samples named " + name + " in " + c.getPath(), 1, samples.size());
        return samples.getFirst();
    }

    private static ExpProtocol createPlateDesign(Container c, String name, String plateObjectId)
    {
        String folder = "Folder-" + c.getRowId();
        String lsid = new Lsid(AbstractTsvAssayProvider.GPAT_PROTOCOL_LSID_PREFIX, folder, name).toString();
        ExpProtocol protocol = ExperimentService.get().createExpProtocol(c, ExpProtocol.ApplicationType.ExperimentRun, name, lsid);
        String propertyURI = lsid + PLATE_TEMPLATE_SUFFIX;
        String plateLsid = new Lsid("PlateTemplate", folder, plateObjectId).toString();
        protocol.setObjectProperties(Map.of(propertyURI, new ObjectProperty(lsid, c, propertyURI, plateLsid)));
        protocol.save(_user);
        return protocol;
    }

    private static byte[] exportRuns(String... outputNames) throws Exception
    {
        XarExportSelection selection = new XarExportSelection();
        for (String name : outputNames)
        {
            ExpRun run = getSample(_sourceSub, _sourceSampleType, name).getRun();
            assertNotNull("source " + name + " should have a run", run);
            assertEquals("container of the source run for " + name, _sourceSub, run.getContainer());
            selection.addRuns(List.of(run));
        }
        return export(selection);
    }

    private static byte[] export(XarExportSelection selection) throws Exception
    {
        XarExporter exporter = new XarExporter(LSIDRelativizer.FOLDER_RELATIVE, selection, _user, AbstractExpFolderWriter.XAR_RUNS_XML_NAME, LOG, _sourceSub);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        exporter.writeAsArchive(out);
        return out.toByteArray();
    }

    private static XarReader importRuns(byte[] xar, boolean linkExistingOnly) throws Exception
    {
        PipeRoot pipeRoot = PipelineService.get().findPipelineRoot(_targetSub);
        assertNotNull("expected a pipeline root for " + _targetSub.getPath(), pipeRoot);

        FolderDocument folderDoc = FolderDocument.Factory.newInstance();
        folderDoc.addNewFolder();
        FolderImportContext ctx = new FolderImportContext(_user, _targetSub, folderDoc, null, new StaticLoggerGetter(LOG), new MemoryVirtualFile());

        CompressedInputStreamXarSource source = new CompressedInputStreamXarSource(new ByteArrayInputStream(xar),
                pipeRoot.getRootFileLike().resolveChild(AbstractExpFolderWriter.XAR_RUNS_NAME), null, null, _user, _targetSub, ctx.getXarJobIdContext());
        source.init();
        XarReader reader = new FolderXarImporterFactory.FolderExportXarReader(source, null, ctx);
        reader.setStrictValidateExistingSampleType(false);
        reader.setResolveTypesFromProject(true);
        reader.setLinkExistingOnly(linkExistingOnly);
        reader.parseAndLoad(false, null);
        return reader;
    }

    private static Set<Long> rowIds(Collection<? extends ExpObject> objects)
    {
        return objects.stream().map(ExpObject::getRowId).collect(Collectors.toSet());
    }

    /** Collected rather than asserted one at a time, so a single run reports every difference */
    private static void addProblem(List<String> problems, String description, Object expected, Object actual)
    {
        if (!expected.equals(actual))
            problems.add(description + ": expected " + expected + " but was " + actual);
    }

    private static List<String> findTypeProblems()
    {
        List<String> problems = new ArrayList<>();
        addProblem(problems, "sample types created in the subfolder", Set.of(), names(SampleTypeService.get().getSampleTypes(_targetSub, false)));
        addProblem(problems, "data classes created in the subfolder", Set.of(), names(ExperimentService.get().getDataClasses(_targetSub, false)));
        addProblem(problems, "domains created in the subfolder", Set.of(), domainNames(_targetSub));
        return problems;
    }

    private static Set<String> domainNames(Container c)
    {
        return PropertyService.get().getDomains(c).stream().map(Domain::getName).collect(Collectors.toSet());
    }

    private static List<String> findLineageProblems(String outputName, Set<Long> materialParents, Set<Long> dataParents)
    {
        ExpRun run = getSample(_targetSub, _targetSampleType, outputName).getRun();
        if (run == null)
            return List.of(outputName + " has no run");

        List<String> problems = new ArrayList<>();
        addProblem(problems, outputName + " run container", _targetSub.getPath(), run.getContainer().getPath());
        addProblem(problems, outputName + " parent sample RowIds", materialParents, rowIds(run.getMaterialInputs().keySet()));
        addProblem(problems, outputName + " parent source RowIds", dataParents, rowIds(run.getDataInputs().keySet()));
        return problems;
    }

    private static Set<Long> parentSample()
    {
        return Set.of(getSample(_targetProject, _targetSampleType, PARENT_SAMPLE).getRowId());
    }

    private static Set<Long> parentSource()
    {
        ExpData source = ExperimentService.get().getExpData(_targetDataClass, PARENT_SOURCE);
        assertNotNull("expected the target project's source", source);
        return Set.of(source.getRowId());
    }

    private static void assertNoProblems(List<String> problems)
    {
        assertTrue(String.join("\n", problems), problems.isEmpty());
    }

    /** Never committed, so each test starts from the rows that setup() created */
    private static DbScope.Transaction beginRolledBackImport()
    {
        return ExperimentService.get().getSchema().getScope().ensureTransaction();
    }

    private static void assertLinked(String output, Set<Long> materialParents, Set<Long> dataParents) throws Exception
    {
        byte[] xar = exportRuns(output);
        try (DbScope.Transaction _ = beginRolledBackImport())
        {
            importRuns(xar, true);

            List<String> problems = findTypeProblems();
            problems.addAll(findLineageProblems(output, materialParents, dataParents));
            assertNoProblems(problems);
        }
    }

    /** The reader exactly as folder import calls it for a subfolder */
    @Test
    public void archiveTypesResolveToProject() throws Exception
    {
        byte[] xar = exportRuns(CHILD_OF_SAMPLE, CHILD_OF_SOURCE, ALIQUOT);
        try (DbScope.Transaction _ = beginRolledBackImport())
        {
            importRuns(xar, false);

            List<String> problems = findTypeProblems();
            problems.addAll(findLineageProblems(CHILD_OF_SAMPLE, parentSample(), Set.of()));
            problems.addAll(findLineageProblems(CHILD_OF_SOURCE, Set.of(), parentSource()));
            problems.addAll(findLineageProblems(ALIQUOT, parentSample(), Set.of()));
            assertNoProblems(problems);
        }
    }

    @Test
    public void sampleParentInProject() throws Exception
    {
        assertLinked(CHILD_OF_SAMPLE, parentSample(), Set.of());
    }

    @Test
    public void sourceParentInProject() throws Exception
    {
        assertLinked(CHILD_OF_SOURCE, Set.of(), parentSource());
    }

    @Test
    public void aliquotParentInProject() throws Exception
    {
        byte[] xar = exportRuns(ALIQUOT);
        try (DbScope.Transaction _ = beginRolledBackImport())
        {
            importRuns(xar, true);

            List<String> problems = findTypeProblems();
            problems.addAll(findLineageProblems(ALIQUOT, parentSample(), Set.of()));

            ExpMaterial parent = getSample(_targetProject, _targetSampleType, PARENT_SAMPLE);
            ExpMaterial aliquot = getSample(_targetSub, _targetSampleType, ALIQUOT);
            addProblem(problems, "aliquot parent LSID", parent.getLSID(), aliquot.getAliquotedFromLSID());
            addProblem(problems, "aliquot root RowId", parent.getRowId(), aliquot.getRootMaterialRowId());
            assertNoProblems(problems);
        }
    }

    /** The plate's LSID is a property value, so it names the importing folder and not the project */
    @Test
    public void plateDesignResolvesToProject() throws Exception
    {
        Container sourceProject = _sourceSub.getProject();
        assertNotNull("expected a project for " + _sourceSub.getPath(), sourceProject);
        XarExportSelection samePlate = new XarExportSelection();
        samePlate.addProtocolIds(createPlateDesign(sourceProject, "SamePlate", "plate1").getRowId());
        XarExportSelection otherPlate = new XarExportSelection();
        otherPlate.addProtocolIds(createPlateDesign(sourceProject, "OtherPlate", "plate1").getRowId());
        createPlateDesign(_targetProject, "SamePlate", "plate1");
        createPlateDesign(_targetProject, "OtherPlate", "plate2");

        importRuns(export(samePlate), false);
        assertNull("design created in the subfolder", ExperimentServiceImpl.get().getExpProtocol(_targetSub, "SamePlate"));

        byte[] otherPlateXar = export(otherPlate);
        assertThrows(ExperimentException.class, () -> importRuns(otherPlateXar, false));
    }

    private static ExpProtocol createParameterDesign(Container c, String name, String parameterValue)
    {
        ExpProtocol protocol = ExperimentService.get().createExpProtocol(c, ExpProtocol.ApplicationType.ExperimentRun, name,
                new Lsid(AbstractTsvAssayProvider.GPAT_PROTOCOL_LSID_PREFIX, "Folder-" + c.getRowId(), name).toString());
        ProtocolParameter parameter = new ProtocolParameter();
        parameter.setName("Setting");
        parameter.setOntologyEntryURI("urn:CrossFolderRunXarTest:Setting");
        parameter.setValue(PropertyType.STRING, parameterValue);
        protocol.setProtocolParameters(List.of(parameter));
        protocol.save(_user);
        return protocol;
    }

    @Test
    public void designParametersMustMatch() throws Exception
    {
        Container sourceProject = _sourceSub.getProject();
        assertNotNull("expected a project for " + _sourceSub.getPath(), sourceProject);
        XarExportSelection same = new XarExportSelection();
        // The XAR's value is trimmed
        same.addProtocolIds(createParameterDesign(sourceProject, "SameParameter", "value ").getRowId());
        XarExportSelection different = new XarExportSelection();
        different.addProtocolIds(createParameterDesign(sourceProject, "DifferentParameter", "value").getRowId());
        createParameterDesign(_targetProject, "SameParameter", "value ");
        createParameterDesign(_targetProject, "DifferentParameter", "other value");

        importRuns(export(same), false);
        assertNull("design created in the subfolder", ExperimentServiceImpl.get().getExpProtocol(_targetSub, "SameParameter"));

        byte[] differentXar = export(different);
        assertThrows(ExperimentException.class, () -> importRuns(differentXar, false));
    }

    /** The run can't load when one of its outputs already has parents, so the other output's type is reported as incomplete */
    @Test
    public void partialLineageIsIncomplete() throws Exception
    {
        String linked = "LinkedOutput";
        String unlinked = "UnlinkedOutput";
        Container sourceProject = _sourceSub.getProject();
        assertNotNull("expected a project for " + _sourceSub.getPath(), sourceProject);
        insertSample(_sourceSub, _sourceSampleType, linked, Map.of());
        insertSample(_sourceSub, _sourceSampleType, unlinked, Map.of());
        ExperimentService.get().deriveSamples(
            Map.of(getSample(sourceProject, _sourceSampleType, PARENT_SAMPLE), "Sample"),
            Map.of(getSample(_sourceSub, _sourceSampleType, linked), "Sample", getSample(_sourceSub, _sourceSampleType, unlinked), "Sample"),
            new ViewBackgroundInfo(_sourceSub, _user, null), LOG);
        insertSample(_targetSub, _targetSampleType, linked, Map.of(ExpMaterial.MATERIAL_INPUTS_PREFIX + SAMPLE_TYPE, PARENT_SAMPLE));
        insertSample(_targetSub, _targetSampleType, unlinked, Map.of());

        byte[] xar = exportRuns(linked);
        try (DbScope.Transaction _ = beginRolledBackImport())
        {
            assertEquals("incomplete types", Set.of(_targetSampleType.getLSID()), importRuns(xar, true).getIncompleteTypeLsids());
            assertNull("run for " + unlinked, getSample(_targetSub, _targetSampleType, unlinked).getRun());
        }

        ExperimentService.get().deriveSamples(
            Map.of(getSample(_targetProject, _targetSampleType, PARENT_SAMPLE), "Sample"),
            Map.of(getSample(_targetSub, _targetSampleType, unlinked), "Sample"),
            new ViewBackgroundInfo(_targetSub, _user, null), LOG);
        try (DbScope.Transaction _ = beginRolledBackImport())
        {
            assertEquals("incomplete types when every output has parents", Set.of(), importRuns(xar, true).getIncompleteTypeLsids());
        }
    }

    /** A run whose parent type isn't in the target is skipped, and the other runs still load */
    @Test
    public void missingParentTypeSkipsRun() throws Exception
    {
        byte[] xar = exportRuns(CHILD_OF_UNKNOWN_TYPE, CHILD_OF_SAMPLE);
        try (DbScope.Transaction _ = beginRolledBackImport())
        {
            importRuns(xar, true);

            List<String> problems = findTypeProblems();
            problems.addAll(findLineageProblems(CHILD_OF_SAMPLE, parentSample(), Set.of()));
            if (getSample(_targetSub, _targetSampleType, CHILD_OF_UNKNOWN_TYPE).getRun() != null)
                problems.add(CHILD_OF_UNKNOWN_TYPE + " should not have a run");
            assertNoProblems(problems);
        }
    }

    private static ExpProtocol createAssayDesign(String name) throws Exception
    {
        AssayDomainService service = AssayService.get().createAssayDomainService(_user, _sourceSub);
        GWTProtocol design = service.getAssayTemplate("General");
        design.setName(name);
        service.saveChanges(design, true);
        ExpProtocol protocol = ExperimentServiceImpl.get().getExpProtocol(_sourceSub, name);
        assertNotNull("expected assay design " + name, protocol);
        return protocol;
    }

    /** Each run is in a batch of its own, as it would be when imported through the UI */
    private static ExpRun createAssayRun(ExpProtocol design, String name, ExpMaterial input) throws Exception
    {
        PipeRoot pipeRoot = PipelineService.get().findPipelineRoot(_sourceSub);
        assertNotNull("expected a pipeline root for " + _sourceSub.getPath(), pipeRoot);

        ExpRun run = ExperimentService.get().createExperimentRun(_sourceSub, name);
        run.setProtocol(design);
        run.setFilePathRoot(pipeRoot.getRootFileLike());
        run = ExperimentService.get().saveSimpleExperimentRun(run, Map.of(input, "Sample"), Map.of(), Map.of(), Map.of(), Map.of(),
                new ViewBackgroundInfo(_sourceSub, _user, null), LOG, false);

        ExpExperiment batch = ExperimentService.get().createExpExperiment(_sourceSub, batchName(design, name));
        batch.setBatchProtocol(design);
        batch.save(_user);
        batch.addRuns(_user, run);
        return run;
    }

    /** A batch's LSID comes from its name, so the name has to be unique in the folder */
    private static String batchName(ExpProtocol design, String runName)
    {
        return design.getName() + " " + runName;
    }

    private static byte[] exportAssay(ExpProtocol design, ExpRun... runs) throws Exception
    {
        XarExportSelection selection = new XarExportSelection();
        selection.addProtocolIds(design.getRowId());
        selection.addRuns(List.of(runs));
        return export(selection);
    }

    private static List<? extends ExpRun> getImportedRuns(ExpProtocol sourceDesign)
    {
        ExpProtocol design = ExperimentServiceImpl.get().getExpProtocol(_targetSub, sourceDesign.getName());
        assertNotNull("expected assay design " + sourceDesign.getName() + " in " + _targetSub.getPath(), design);
        return ExperimentService.get().getExpRuns(_targetSub, design, null);
    }

    /** Expects the design, its domains, and only these runs and their batches */
    private static List<String> findAssayProblems(ExpProtocol sourceDesign, String... runNames)
    {
        ExpProtocol design = ExperimentServiceImpl.get().getExpProtocol(_targetSub, sourceDesign.getName());
        if (design == null)
            return List.of("The assay design wasn't imported");

        List<String> problems = new ArrayList<>();
        addProblem(problems, "sample types created in the subfolder", Set.of(), names(SampleTypeService.get().getSampleTypes(_targetSub, false)));
        addProblem(problems, "domains created in the subfolder",
                domainNames(_sourceSub).stream().filter(name -> name.startsWith(sourceDesign.getName() + " ")).collect(Collectors.toSet()), domainNames(_targetSub));
        addProblem(problems, "design steps", sourceDesign.getSteps().size(), design.getSteps().size());
        addProblem(problems, "runs", Set.of(runNames), names(ExperimentService.get().getExpRuns(_targetSub, design, null)));
        addProblem(problems, "batches", Set.of(runNames).stream().map(name -> batchName(sourceDesign, name)).collect(Collectors.toSet()), names(design.getBatches(_targetSub)));
        return problems;
    }

    private static @NotNull ExpMaterial getSourceProjectSample(String sampleType, String name)
    {
        Container sourceProject = _sourceSub.getProject();
        assertNotNull("expected a project for " + _sourceSub.getPath(), sourceProject);
        return getSample(sourceProject, SampleTypeService.get().getSampleType(sourceProject, sampleType), name);
    }

    /** An assay run whose sample type is missing is skipped, without its batch, and the other runs still load */
    @Test
    public void missingTypeSkipsAssayRun() throws Exception
    {
        ExpProtocol design = createAssayDesign("MixedAssay");
        byte[] xar = exportAssay(design,
                createAssayRun(design, "Skipped", getSourceProjectSample(SOURCE_ONLY_SAMPLE_TYPE, UNKNOWN_TYPE_PARENT)),
                createAssayRun(design, "Loaded", getSourceProjectSample(SAMPLE_TYPE, PARENT_SAMPLE)));
        try (DbScope.Transaction _ = beginRolledBackImport())
        {
            importRuns(xar, true);

            List<String> problems = new ArrayList<>(findAssayProblems(design, "Loaded"));
            for (ExpRun run : getImportedRuns(design))
                addProblem(problems, run.getName() + " input sample RowIds", parentSample(), rowIds(run.getMaterialInputs().keySet()));
            assertNoProblems(problems);
        }
    }

    @Test
    public void assayDesignLoadsWithoutItsRuns() throws Exception
    {
        ExpProtocol design = createAssayDesign("SkippedAssay");
        byte[] xar = exportAssay(design, createAssayRun(design, "Skipped", getSourceProjectSample(SOURCE_ONLY_SAMPLE_TYPE, UNKNOWN_TYPE_PARENT)));
        try (DbScope.Transaction _ = beginRolledBackImport())
        {
            importRuns(xar, true);
            assertNoProblems(findAssayProblems(design));
        }
    }

    @Test
    public void assayDesignWithoutRunsLoads() throws Exception
    {
        ExpProtocol design = createAssayDesign("UnusedAssay");
        byte[] xar = exportAssay(design);
        try (DbScope.Transaction _ = beginRolledBackImport())
        {
            importRuns(xar, true);
            assertNoProblems(findAssayProblems(design));
        }
    }

    /** A material without a sample type isn't missing anything, so it's created as usual */
    @Test
    public void plainMaterialDoesNotSkipAssayRun() throws Exception
    {
        ExpMaterial material = ExperimentService.get().createExpMaterial(_sourceSub,
                new Lsid(ExpMaterial.DEFAULT_CPAS_TYPE, "Folder-" + _sourceSub.getRowId(), "PlainMaterial").toString(), "PlainMaterial");
        material.save(_user);
        ExpProtocol design = createAssayDesign("PlainMaterialAssay");
        byte[] xar = exportAssay(design, createAssayRun(design, "Loaded", material));
        try (DbScope.Transaction _ = beginRolledBackImport())
        {
            importRuns(xar, true);

            List<String> problems = new ArrayList<>(findAssayProblems(design, "Loaded"));
            for (ExpRun run : getImportedRuns(design))
                addProblem(problems, run.getName() + " inputs", Set.of("PlainMaterial"), names(run.getMaterialInputs().keySet()));
            assertNoProblems(problems);
        }
    }
}
