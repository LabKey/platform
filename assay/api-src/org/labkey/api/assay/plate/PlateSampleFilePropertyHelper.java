/*
 * Copyright (c) 2010-2026 LabKey Corporation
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
package org.labkey.api.assay.plate;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.io.IOUtils;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.assay.AssayDataCollector;
import org.labkey.api.assay.AssayFileWriter;
import org.labkey.api.assay.actions.AssayRunUploadForm;
import org.labkey.api.assay.actions.PlateUploadForm;
import org.labkey.api.assay.nab.NabUrls;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.audit.provider.FileSystemAuditProvider;
import org.labkey.api.data.Container;
import org.labkey.api.data.DataRegion;
import org.labkey.api.data.RenderContext;
import org.labkey.api.data.SimpleDisplayColumn;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.pipeline.PipeRoot;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.reader.ColumnDescriptor;
import org.labkey.api.reader.DataLoader;
import org.labkey.api.reader.DataLoaderService;
import org.labkey.api.reader.ExcelLoader;
import org.labkey.api.security.User;
import org.labkey.api.study.assay.SampleMetadataInputFormat;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.JavaScriptFragment;
import org.labkey.api.util.LinkBuilder;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.InputBuilder;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.InsertView;
import org.labkey.api.view.template.PageConfig;
import org.labkey.api.writer.HtmlWriter;
import org.labkey.vfs.FileLike;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.labkey.api.util.DOM.Attribute.style;
import static org.labkey.api.util.DOM.DIV;
import static org.labkey.api.util.DOM.SCRIPT;
import static org.labkey.api.util.DOM.TABLE;
import static org.labkey.api.util.DOM.TD;
import static org.labkey.api.util.DOM.TR;
import static org.labkey.api.util.DOM.cl;
import static org.labkey.api.util.DOM.id;

public class PlateSampleFilePropertyHelper extends PlateSamplePropertyHelper
{
    private static final String SAMPLE_FILE_INPUT_NAME = "__sampleMetadataFile__";
    public static final String SAMPLE_WELLGROUP_COLUMN = "SampleWellGroup";
    public static final String PLATELOCATION_COLUMN = "PlateLocation";

    private final Container _container;
    private final SampleMetadataInputFormat _metadataInputFormat;

    protected ExpProtocol _protocol;
    protected Map<String, Map<DomainProperty, String>> _sampleProperties;
    protected String _metadataNoun = "Sample";
    protected String _wellGroupColumnName = SAMPLE_WELLGROUP_COLUMN;
    private FileLike _metadataFile;

    public PlateSampleFilePropertyHelper(Container container, ExpProtocol protocol, List<? extends DomainProperty> domainProperties, Plate template, SampleMetadataInputFormat inputFormat)
    {
        super(domainProperties, template);
        _container = container;
        _protocol = protocol;
        _metadataInputFormat = inputFormat;
    }

    private MultipartFile getMetadataFile(HttpServletRequest request)
    {
        if (request instanceof MultipartHttpServletRequest)
        {
            String entryKeyToFind;
            if (_metadataInputFormat == SampleMetadataInputFormat.FILE_BASED)
            {
                entryKeyToFind = SAMPLE_FILE_INPUT_NAME;
            }
            else if (_metadataInputFormat == SampleMetadataInputFormat.COMBINED)
            {
                entryKeyToFind = AssayDataCollector.PRIMARY_FILE;
            }
            else
                return null;

            var fileMap = PageFlowUtil.getFileMap(request);
            for (Map.Entry<String, MultipartFile> entry : fileMap.entrySet())
            {
                if (entryKeyToFind.equals(entry.getKey()))
                {
                    MultipartFile multipartFile = entry.getValue();
                    if (!multipartFile.isEmpty())
                        return multipartFile;
                }
            }
        }
        return null;
    }

    // Returns a map from sample wellgroup name to the properties of that sample.
    @Override
    public Map<String, Map<DomainProperty, String>> getPostedPropertyValues(HttpServletRequest request) throws ExperimentException
    {
        Map<String, Map<DomainProperty, String>> sampleProperties = getSampleProperties(request);
        if (sampleProperties == null || sampleProperties.isEmpty())
            throw new ExperimentException(_metadataNoun + " metadata must be provided.");
        return new HashMap<>(sampleProperties);
    }

    protected FileLike getSampleMetadata(HttpServletRequest request) throws ExperimentException
    {
        if (_metadataFile != null)
            return _metadataFile;

        if (METADATA_PROVIDER_OPTION_PREVUPLOAD.equals(request.getParameter(METADATA_PROVIDER_INPUT_NAME)))
        {
            String relativePath = request.getParameter(METADATA_PREVUPLOAD_LOCATION);
            PipeRoot pipelineRoot = PipelineService.get().findPipelineRoot(_container);
            _metadataFile = pipelineRoot.resolvePathToFileLike(relativePath);
            return _metadataFile;
        }

        if (_metadataInputFormat == SampleMetadataInputFormat.COMBINED &&
                PRIMARY_PREV_UPLOAD.equals(request.getParameter(DATA_COLLECTOR_NAME)))
        {
            String relativePath = request.getParameter(PRIMARY_PREV_UPLOAD_PATH);
            PipeRoot pipelineRoot = PipelineService.get().findPipelineRoot(_container);
            _metadataFile = pipelineRoot.resolvePathToFileLike(relativePath);
            return _metadataFile;
        }

        // Assume that this is a new upload.
        MultipartFile metadata = getMetadataFile(request);
        if (metadata == null)
            return null;

        try
        {
            FileLike uploadDirectory = AssayFileWriter.ensureUploadDirectory(_container);
            _metadataFile = FileUtil.findUniqueFileName(metadata.getOriginalFilename(), uploadDirectory);
            try (BufferedOutputStream fos = new BufferedOutputStream(_metadataFile.openOutputStream());
                InputStream is = metadata.getInputStream())
            {
                IOUtils.copy(is, fos);
            }
            List<String> script = PageFlowUtil.findScriptInUploadedFile((User) request.getUserPrincipal(), _metadataFile);
            if (!script.isEmpty())
                throw new ExperimentException(PageFlowUtil.uploadedScriptMessage(metadata.getOriginalFilename(), script));
            FileSystemAuditProvider.FileSystemAuditEvent event = new FileSystemAuditProvider.FileSystemAuditEvent(_container, "Adding sample metadata file " + metadata.getOriginalFilename() + ".");
            event.setProvidedFileName(metadata.getOriginalFilename());
            event.setFile(_metadataFile.getName());
            event.setDirectory(_metadataFile.getParent().toNioPathForRead().toFile().getPath());
            AuditLogService.get().addEvent(null, event);
        }
        catch (IOException e)
        {
            throw new RuntimeException(e);
        }

        return _metadataFile;
    }

    private boolean domainPropertiesEqual(List<? extends DomainProperty> first, List<? extends DomainProperty> second)
    {
        if (first == second)
            return true;
        if (first == null || second == null)
            return false;
        if (first.size() != second.size())
            return false;
        Set<DomainProperty> firstSet = new HashSet<>(first);
        Set<DomainProperty> secondSet = new HashSet<>(second);
        return firstSet.equals(secondSet);
    }

    @Override
    public void setDomainProperties(List<? extends DomainProperty> domainProperties)
    {
        // short-circuit if the new properties are equal to the old properties; helpful for high-throughput NAb since
        // there are many samples and property lookup can be expensive.
        if (!domainPropertiesEqual(_domainProperties, domainProperties))
        {
            super.setDomainProperties(domainProperties);
            // Force recalculation of sample properties if our set of domain properties changes:
            _sampleProperties = null;
        }
    }

    @Override
    public Map<String, Map<DomainProperty, String>> getSampleProperties(HttpServletRequest request) throws ExperimentException
    {
        if (_sampleProperties != null)
            return _sampleProperties;

        FileLike metadataFile = getSampleMetadata(request);
        if (metadataFile == null)
            return null;

        Map<String, Map<DomainProperty, String>> allProperties = new HashMap<>();
        try (DataLoader loader = DataLoaderService.get().createLoader(metadataFile, null, true, null, ExcelLoader.FILE_TYPE))
        {
            Map<String, WellGroup> sampleGroupNames = getSampleWellGroupNameMap();

            boolean hasSampleNameCol = false;
            ColumnDescriptor[] columns = loader.getColumns();
            for (int col = 0; col < columns.length && !hasSampleNameCol; col++)
                hasSampleNameCol = _wellGroupColumnName.equals(columns[col].name);
            if (!hasSampleNameCol)
                throw new ExperimentException("Sample metadata file does not contain required column \"" + _wellGroupColumnName + "\".");

            for (Map<String, Object> row : loader)
            {
                String wellGroupName = (String) row.get(_wellGroupColumnName);
                WellGroup wellgroup = wellGroupName != null ? sampleGroupNames.get(wellGroupName) : null;
                if (wellgroup == null)
                {
                    throw new ExperimentException("Well group name \"" + (wellGroupName != null ? wellGroupName : "") +
                            "\" does not match any " + _metadataNoun + " well groups defined in plate template \"" + _template.getName() + "\"");
                }

                validateMetadataRow(row, wellGroupName, wellgroup);

                Map<DomainProperty, String> sampleProperties = allProperties.computeIfAbsent(wellgroup.getName(), k -> new HashMap<>());

                for (DomainProperty property : _domainProperties)
                {
                    Object value = getValue(row, property);
                    String strVal = value != null ? value.toString() : null;

                    if (sampleProperties.containsKey(property) && !Objects.equals(sampleProperties.get(property), strVal)) {
                        throw new ExperimentException("Well group \"" + wellGroupName + "\" was specified more than once in the sample metadata file.");
                    }

                    sampleProperties.put(property, strVal);
                }
            }
        }
        catch (IOException e)
        {
            throw new ExperimentException("Unable to parse sample properties file. Please verify that the file is a valid TSV, CSV or Excel file.", e);
        }
        _sampleProperties = allProperties;
        return _sampleProperties;
    }

    protected void validateMetadataRow(Map<String, Object> row, String wellGroupName, WellGroup wellgroup) throws ExperimentException
    {
        String plateLocation = (String) row.get(PLATELOCATION_COLUMN);
        if (plateLocation != null && !plateLocation.equals(wellgroup.getPositionDescription()))
        {
            throw new ExperimentException("Well group \"" + wellGroupName + "\" is listed in plate location " +
                    plateLocation + ", but the stored plate template indicates that this group should be in location " +
                    wellgroup.getPositionDescription() + ". Please contact an administrator to correct the saved template " +
                    "if sample locations have changed on the plate.");
        }
    }

    public FileLike getMetadataFile()
    {
        return _metadataFile;
    }

    protected Object getValue(Map<String, Object> row, DomainProperty property)
    {
        Object value = row.get(property.getName());
        if (value != null)
            return value;
        for (String alias : property.getImportAliasSet())
        {
            value = row.get(alias);
            if (value != null)
                return value;
        }
        return null;
    }

    private static final String METADATA_PROVIDER_INPUT_NAME = "metadataFileProvider";
    private static final String METADATA_PROVIDER_OPTION_NEWUPLOAD = "newMetadataUpload";
    private static final String METADATA_PROVIDER_OPTION_PREVUPLOAD = "prevMetadataUpload";
    private static final String METADATA_PREVUPLOAD_LOCATION = "prevMetadataLocation";
    private static final String DATA_COLLECTOR_NAME = "dataCollectorName";
    private static final String PRIMARY_PREV_UPLOAD = "Previously uploaded files";
    private static final String PRIMARY_PREV_UPLOAD_PATH = "PreviouslyUploadedFilePaths";

    @Override
    public void addSampleColumns(InsertView view, User user, final AssayRunUploadForm<?> defaultValueContext, final boolean errorReshow)
    {
        final FileLike reshowFile;
        if (errorReshow)
            reshowFile = getMetadataFile();
        else if (defaultValueContext instanceof PlateUploadForm &&
                defaultValueContext.getReRunId() != null &&
                defaultValueContext.getProvider() instanceof PlateBasedAssayProvider)
        {
            int reRunId = defaultValueContext.getReRunId().intValue();
            reshowFile = ((PlateBasedAssayProvider) defaultValueContext.getProvider()).getSampleMetadataFile(defaultValueContext.getContainer(), reRunId);
        }
        else
            reshowFile = null;

        final boolean includesViruses = _template.getWellGroupCount(WellGroup.Type.VIRUS) > 0;

        DataRegion region = view.getDataRegion();
        region.addDisplayColumn(new SimpleDisplayColumn()
        {
            @Override
            public boolean isEditable()
            {
                return true;
            }

            @Override
            public void renderDetailsCaptionCell(RenderContext ctx, HtmlWriter out, @Nullable String cls)
            {
                if (_metadataInputFormat == SampleMetadataInputFormat.FILE_BASED)
                {
                    String nounV1 = includesViruses ? "Sample/Virus" : "Sample";
                    String nounV2 = includesViruses ? "Sample and virus" : "Sample";
                    PageFlowUtil.HelpPopupBuilder builder = PageFlowUtil.popupHelp(HtmlString.of(nounV2 + " metadata should be " +
                        "provided in a TSV, CSV or Excel file with one row per " + nounV1.toLowerCase() +
                        ". This information is used to determine data processing and to map " + nounV2.toLowerCase() +
                        " values to plate locations."), nounV1 + " Metadata");

                    TD(
                        cl(cls != null ? cls : "lk-form-label"),
                        nounV1 + " Metadata",
                        builder,
                        " *"
                    ).appendTo(out);
                }
            }

            @Override
            public void renderInputHtml(RenderContext ctx, HtmlWriter out, Object value)
            {
                if (_metadataInputFormat == SampleMetadataInputFormat.FILE_BASED)
                {
                    String nounV1 = includesViruses ? "Sample/Virus" : "Sample";
                    String nounV2 = includesViruses ? "Sample and virus" : "Sample";

                    out.write(nounV2 + " metadata should be uploaded in a TSV, CSV or Excel file with one row per " + nounV1.toLowerCase() + ".  ");
                    out.write(LinkBuilder.labkeyLink("Download template", PageFlowUtil.urlProvider(NabUrls.class).getSampleXLSTemplateURL(_container, _protocol)));
                    out.write(HtmlString.BR);

                    if (reshowFile != null)
                    {
                        PageConfig pageConfig = HttpView.currentPageConfig();
                        PipeRoot pipelineRoot = PipelineService.get().findPipelineRoot(ctx.getContainer());
                        String filePath = PageFlowUtil.filter(pipelineRoot.relativePath(reshowFile).replace('\\', '/'));

                        SCRIPT(
                            JavaScriptFragment.unsafe("""
                                function showMetadataPicker(showFilePicker) {
                                    document.getElementById('previousMetadataFileName').style.display = (showFilePicker ? 'none' : 'block');
                                    document.getElementById('newMetadataFileName').style.display = (!showFilePicker ? 'none' : 'block');
                                }""")
                        ).appendTo(out);

                        TABLE(
                            TR(
                                TD(InputBuilder.radio().id("optionPrevUpload").name(METADATA_PROVIDER_INPUT_NAME).value(METADATA_PROVIDER_OPTION_PREVUPLOAD).checked(true)),
                                TD("Use the metadata that was already uploaded to the server")
                            ),
                            TR(
                                TD(),
                                TD(
                                    DIV(
                                        id("previousMetadataFileName").at(style, "display:block"),
                                        reshowFile.getName()
                                    )
                                )
                            ),
                            TR(
                                TD(
                                    InputBuilder.hidden().name(METADATA_PREVUPLOAD_LOCATION).value(filePath),
                                    InputBuilder.radio().id("optionNewUpload").name(METADATA_PROVIDER_INPUT_NAME).value(METADATA_PROVIDER_OPTION_NEWUPLOAD)
                                ),
                                TD("Upload a data file")
                            ),
                            TR(
                                TD(),
                                TD(
                                    DIV(
                                        id("newMetadataFileName").at(style, "display:none"),
                                        InputBuilder.file().id(SAMPLE_FILE_INPUT_NAME).name(SAMPLE_FILE_INPUT_NAME).size(40).addStyle("border: none")
                                    )
                                )
                            )
                        ).appendTo(out);

                        pageConfig.addHandler("optionPrevUpload", "change", "showMetadataPicker(!this.checked);");
                        pageConfig.addHandler("optionNewUpload", "change", "showMetadataPicker(this.checked);");
                    }
                    else
                    {
                        TABLE(
                            TR(
                                TD(),
                                TD(
                                    InputBuilder.hidden().name(METADATA_PROVIDER_INPUT_NAME).value(METADATA_PROVIDER_OPTION_NEWUPLOAD),
                                    InputBuilder.file().name(SAMPLE_FILE_INPUT_NAME).size(40).addStyle("border: none")
                                )
                            )
                        ).appendTo(out);
                    }
                }
            }
        });
    }

    public SampleMetadataInputFormat getMetadataInputFormat()
    {
        return _metadataInputFormat;
    }
}
