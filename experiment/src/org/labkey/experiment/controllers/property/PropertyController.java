/*
 * Copyright (c) 2008-2026 LabKey Corporation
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

package org.labkey.experiment.controllers.property;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.impl.SimpleBeanPropertyFilter;
import org.apache.commons.lang3.StringUtils;
import org.apache.poi.util.IOUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.action.AbstractFileUploadAction;
import org.labkey.api.action.Action;
import org.labkey.api.action.ActionType;
import org.labkey.api.action.ApiResponse;
import org.labkey.api.action.ApiSimpleResponse;
import org.labkey.api.action.ApiUsageException;
import org.labkey.api.action.ExportAction;
import org.labkey.api.action.Marshal;
import org.labkey.api.action.Marshaller;
import org.labkey.api.action.MutatingApiAction;
import org.labkey.api.action.ReadOnlyApiAction;
import org.labkey.api.action.SimpleViewAction;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.collections.IntHashMap;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerService;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.DbSchemaType;
import org.labkey.api.data.ExpDataFileConverter;
import org.labkey.api.data.NameExpressionValidationResult;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.defaults.DefaultValueService;
import org.labkey.api.exp.ChangePropertyDescriptorException;
import org.labkey.api.exp.Identifiable;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.LsidManager;
import org.labkey.api.exp.ObjectProperty;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.TemplateInfo;
import org.labkey.api.exp.api.ExperimentJSONConverter;
import org.labkey.api.exp.api.ExperimentUrls;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainKind;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.DomainTemplate;
import org.labkey.api.exp.property.DomainTemplateGroup;
import org.labkey.api.exp.property.DomainUtil;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.gwt.client.model.GWTDomain;
import org.labkey.api.gwt.client.model.GWTPropertyDescriptor;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleHtmlView;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.pipeline.PipeRoot;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.ValidationError;
import org.labkey.api.query.ValidationException;
import org.labkey.api.reader.ColumnDescriptor;
import org.labkey.api.reader.DataLoader;
import org.labkey.api.reader.DataLoaderFactory;
import org.labkey.api.reader.ExcelFormatException;
import org.labkey.api.reader.TabLoader;
import org.labkey.api.security.ActionNames;
import org.labkey.api.security.RequiresNoPermission;
import org.labkey.api.security.RequiresPermission;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.FileType;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.JavaScriptFragment;
import org.labkey.api.util.JsonUtil;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.ResponseHelper;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.URLHelper;
import org.labkey.api.util.UnexpectedException;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.JspView;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.RedirectException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.writer.PrintWriters;
import org.labkey.experiment.api.VocabularyDomainKind;
import org.labkey.experiment.exp.api.DomainKindDesign;
import org.labkey.experiment.util.SessionTempFileHolder;
import org.labkey.vfs.FileLike;
import org.labkey.vfs.FileSystemLike;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.ModelAndView;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.util.Collections.emptySet;

public class PropertyController extends SpringActionController
{
    private static final DefaultActionResolver _actionResolver = new DefaultActionResolver(PropertyController.class);

    public static final String UNRECOGNIZED_FILE_TYPE_ERROR = "Unrecognized file type. Please upload a .xls, .xlsx, .tsv, .csv or .txt file";

    private static final PropertyService _propertyService = PropertyService.get();

    public PropertyController()
    {
        setActionResolver(_actionResolver);
    }

    @RequiresNoPermission //Real permissions will be enforced by the DomainKind
    public static class EditDomainAction extends SimpleViewAction<DomainForm>
    {
        private Domain _domain;

        @Override
        public ModelAndView getView(DomainForm form, BindException errors)
        {
            // Try to get existing domain from form.
            _domain = form.getDomain();

            if (_domain == null)
            {
                if (!form.isCreateOrEdit())
                {
                    throw new NotFoundException("Domain not found");
                }

                // Domain wasn't found, let's create a new one.
                String domainURI = form.getDomainURI();
                if (domainURI == null && form.getSchemaName() != null && form.getQueryName() != null)
                {
                    domainURI = PropertyService.get().getDomainURI(form.getSchemaName(), form.getQueryName(), getContainer(), getUser());

                    if (domainURI == null)
                    {
                        throw new NotFoundException("The query '" + form.getQueryName() + "' in the '" + form.getSchemaName() + "' schema does not support editable fields.");
                    }
                }

                if (domainURI == null)
                {
                    throw new NotFoundException("Can't create domain without DomainURI or schemaName/queryName pair.");
                }

                DomainKind<?> kind = PropertyService.get().getDomainKind(domainURI);
                if (kind == null)
                {
                    throw new NotFoundException("Domain kind not found");
                }

                if (!kind.canCreateDefinition(getUser(), getContainer()))
                {
                    throw new UnauthorizedException();
                }
                Lsid domainLSID = new Lsid(domainURI);
                _domain = PropertyService.get().createDomain(getContainer(), domainURI, form.getQueryName() != null ? form.getQueryName() : domainLSID.getObjectId());

                // save the domain so that we ensure it exists before we try to edit it
                try (var ignored = SpringActionController.ignoreSqlUpdates())
                {
                    _domain.save(getUser());
                }
                catch (ChangePropertyDescriptorException e)
                {
                    throw UnexpectedException.wrap(e);
                }

                // re-fetch the domain so that we can redirect using the saved domainId
                _domain = PropertyService.get().getDomain(getContainer(), domainURI);
                ActionURL redirectURL = urlProvider(ExperimentUrls.class).getDomainEditorURL(getContainer(), _domain);
                URLHelper returnUrl = getViewContext().getActionURL().getReturnUrl();
                if (returnUrl != null)
                    redirectURL.addReturnUrl(returnUrl);
                throw new RedirectException(redirectURL);
            }
            else
            {
                if (!_domain.getDomainKind().canEditDefinition(getUser(), _domain))
                {
                    throw new UnauthorizedException();
                }
            }

            return ModuleHtmlView.get(ModuleLoader.getInstance().getModule("core"), ModuleHtmlView.getGeneratedViewPath("domainDesigner"));
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            setHelpTopic("propertyFields");
            _domain.getDomainKind().addNavTrail(root, getContainer(), getUser());
            root.addChild("Edit Fields in " + _domain.getLabel());
        }
    }

    @Marshal(Marshaller.Jackson)
    @RequiresPermission(ReadPermission.class) //Real permissions will be enforced later on by the DomainKind
    public static class CreateDomainAction extends MutatingApiAction<DomainApiForm>
    {
        //Keeping both request and response object mappers to avoid serialization/deserialization issues
        //as not sure if request object mapper is needed
        @Override
        protected ObjectMapper createRequestObjectMapper()
        {
            ObjectMapper mapper = JsonUtil.DEFAULT_MAPPER.copy();
            _propertyService.configureObjectMapper(mapper, null);
            return mapper;
        }

        @Override
        public void validateForm(DomainApiForm form, Errors errors)
        {
            form.validate(getContainer(), getUser(), false);
        }

        @Override
        public ApiResponse execute(DomainApiForm form, BindException errors) throws Exception
        {
            GWTDomain<GWTPropertyDescriptor> newDomain = form.getDomainDesign();
            Domain domain = null;
            List<Domain> domains = null;

            String kindName = form.getKind() == null ? form.getDomainKind() : form.getKind();
            String domainGroup = form.getDomainGroup();
            String domainName = StringUtils.trimToNull(form.getDomainName());

            if (domainGroup != null)
            {
                String moduleName = form.getModule();
                String domainTemplate = form.getDomainTemplate();

                boolean createDomain = form.isCreateDomain();
                boolean importData = form.isImportData();

                DomainTemplateGroup templateGroup;
                if (moduleName != null)
                {
                    Module module = ModuleLoader.getInstance().getModule(moduleName);
                    if (module == null)
                        throw new NotFoundException("Module '" + moduleName + "' for domain template group not found");
                    templateGroup = DomainTemplateGroup.get(module, domainGroup);
                }
                else
                    templateGroup = DomainTemplateGroup.get(getContainer(), domainGroup);

                if (templateGroup == null)
                    throw new NotFoundException("Domain template group '" + domainGroup + "' not found");

                if (templateGroup.hasErrors())
                {
                    errors.reject(ERROR_MSG, "Domain template group '" + domainGroup + "' has errors: " + StringUtils.join(templateGroup.getErrors(), "\n"));
                    return null;
                }

                if (domainTemplate != null)
                {
                    DomainTemplate template = templateGroup.getTemplate(domainTemplate, kindName, true);
                    if (template == null)
                        throw new NotFoundException("Domain template '" + domainTemplate + "' " + (kindName != null ? "of kind '" + kindName + "' " : "") + "not found in template group '" + domainGroup + "'");

                    if (template.hasErrors())
                    {
                        errors.reject(ERROR_MSG, "Domain template '" + domainTemplate + "' has errors: " + StringUtils.join(template.getErrors(), "\n"));
                        return null;
                    }

                    // CONSIDER: Include imported row count in response
                    domain = template.createAndImport(getContainer(), getUser(), domainName, createDomain, importData);
                }
                else
                {
                    domains = templateGroup.createAndImport(getContainer(), getUser(), /*TODO: allow specifying a domain name for each template?, */ createDomain, importData);
                }
            }
            else if (kindName != null)
            {
                domain = DomainUtil.createDomain(kindName, newDomain, form.getOptionsProperties(), getContainer(), getUser(), domainName, null, false);
            }
            else
            {
                throw new ApiUsageException("Domain template or domain design required");
            }


            ApiSimpleResponse resp = new ApiSimpleResponse();
            if (domain != null)
            {
                Map<String, Object> map = convertDomainToApiResponse(DomainUtil.getDomainDescriptor(getUser(), domain));
                resp.putAll(map);
            }
            else if (domains != null)
            {
                List<Map<String, Object>> resps = new ArrayList<>();
                for (Domain d : domains)
                {
                    resps.add(convertDomainToApiResponse(DomainUtil.getDomainDescriptor(getUser(), d)));
                }
                resp.put("domains", resps);
            }
            else
            {
                // Domain will be null if we requested to import data only
                // CONSIDER: Include imported row count in response
                resp = new ApiSimpleResponse();
            }

            resp.put("success", true);
            return resp;
        }
    }

    /**
     * @deprecated Use {@link GetDomainDetailsAction}
     * Only here for backwards compatibility to resolve requests and redirect.
     * //TODO: Deprecate/update docs
     */
    @Deprecated (since = "20.3")
    @Marshal(Marshaller.Jackson)
    @RequiresPermission(ReadPermission.class)
    public static class GetDomainAction extends ReadOnlyApiAction<DomainApiForm>
    {
        @Override
        protected ObjectMapper createResponseObjectMapper()
        {
            ObjectMapper mapper = JsonUtil.DEFAULT_MAPPER.copy();
            _propertyService.configureObjectMapper(mapper, null);
            return mapper;
        }

        @Override
        public Object execute(DomainApiForm form, BindException errors)
        {
            String queryName = form.getQueryName();
            String schemaName = form.getSchemaName();
            Integer domainId = form.getDomainId();

            return getDomain(schemaName, queryName, domainId, getContainer(), getUser());
        }
    }

    /**
     * If DomainKind specific properties are available, then json response is of this format:
     *  {
     *      "domainKindName":
     *      "options": {}
     *      "domainDesign": {}
     *  }
     *  Otherwise, json response is of this format:
     *  {
     *      "domainDesign": {}
     *  }
     */

    @Marshal(Marshaller.Jackson)
    @RequiresPermission(ReadPermission.class)
    public static class GetDomainDetailsAction  extends ReadOnlyApiAction<DomainApiForm>
    {
        @Override
        protected ObjectMapper createResponseObjectMapper()
        {
            ObjectMapper mapper = JsonUtil.DEFAULT_MAPPER.copy();
            _propertyService.configureObjectMapper(mapper, null);
            return mapper;
        }

        @Override
        public Object execute(DomainApiForm form, BindException errors)
        {
            DomainKindDesign domainKindDesign = new DomainKindDesign();
            String queryName = form.getQueryName();
            String schemaName = form.getSchemaName();
            Integer domainId = form.getDomainId();

            // allow for this action to be used to get a domain design template for a given domain kind
            // this is for the specific domain designer create cases which need to know properties
            // like getDomainKind().allowAttachmentProperties()
            if (form.getDomainKind() != null)
            {
                DomainKind<?> kind = PropertyService.get().getDomainKindByName(form.getDomainKind());
                if (kind != null)
                {
                    domainKindDesign.setDomainDesign(DomainUtil.getTemplateDomainForDomainKind(kind));
                    domainKindDesign.setDomainKindName(kind.getKindName());
                    domainKindDesign.setOptions(kind.getDomainKindProperties(null, getContainer(), getUser()));
                    return domainKindDesign;
                }
            }

            GWTDomain<?> gwtDomain = getDomain(schemaName, queryName, domainId, getContainer(), getUser());
            Domain domain = PropertyService.get().getDomain(getContainer(), gwtDomain.getDomainURI());
            if (null != domain && null != domain.getDomainKind())
            {
                domainKindDesign.setDomainDesign(gwtDomain);
                domainKindDesign.setDomainKindName(domain.getDomainKind().getKindName());
                domainKindDesign.setOptions(domain.getDomainKind().getDomainKindProperties(gwtDomain, getContainer(), getUser()));
                return domainKindDesign;
            }
            return gwtDomain;
        }
    }

    @Marshal(Marshaller.Jackson)
    @RequiresPermission(ReadPermission.class)
    public static class GetDomainNamePreviewsAction  extends ReadOnlyApiAction<DomainApiForm>
    {
        @Override
        protected ObjectMapper createResponseObjectMapper()
        {
            ObjectMapper mapper = JsonUtil.DEFAULT_MAPPER.copy();
            _propertyService.configureObjectMapper(mapper, null);
            return mapper;
        }

        @Override
        public Object execute(DomainApiForm form, BindException errors)
        {
            String queryName = form.getQueryName();
            String schemaName = form.getSchemaName();
            Integer domainId = form.getDomainId();

            GWTDomain<?> gwtDomain = getDomain(schemaName, queryName, domainId, getContainer(), getUser());
            Domain domain = PropertyService.get().getDomain(getContainer(), gwtDomain.getDomainURI());

            ApiSimpleResponse resp = new ApiSimpleResponse();
            resp.put("success", true);
            List<String> previews = domain.getDomainKind().getDomainNamePreviews(schemaName, queryName, getContainer(), getUser());
            resp.put("previews", previews);
            return resp;
        }
    }

    @Marshal(Marshaller.Jackson)
    @RequiresPermission(ReadPermission.class)
    public static class ValidateNameExpressionsAction extends ReadOnlyApiAction<DomainApiForm>
    {
        @Override
        protected ObjectMapper createRequestObjectMapper()
        {
            ObjectMapper mapper = JsonUtil.DEFAULT_MAPPER.copy();
            _propertyService.configureObjectMapper(mapper, null);
            return mapper;
        }

        @Override
        public Object execute(DomainApiForm form, BindException errors)
        {
            NameExpressionValidationResult results = form.validate(getContainer(), getUser(), true);

            ApiSimpleResponse resp = new ApiSimpleResponse();
            resp.put("success", true);
            if (results != null)
            {
                resp.put("errors", results.errors());
                resp.put("warnings", results.warnings());
                resp.put("previews", results.previews());
            }
            return resp;
        }
    }

    @Marshal(Marshaller.Jackson)
    @RequiresPermission(ReadPermission.class)
    public static class ValidateDomainAndFieldNamesAction extends ReadOnlyApiAction<DomainApiForm>
    {
        @Override
        protected ObjectMapper createRequestObjectMapper()
        {
            ObjectMapper mapper = JsonUtil.DEFAULT_MAPPER.copy();
            _propertyService.configureObjectMapper(mapper, null);
            return mapper;
        }

        @Override
        public Object execute(DomainApiForm form, BindException errors)
        {
            GWTDomain<GWTPropertyDescriptor> domainDesign = form.getDomainDesign();
            String kindName = form.getKind() == null ? form.getDomainKind() : form.getKind();
            DomainKind kind = PropertyService.get().getDomainKindByName(kindName);
            if (kind == null)
                throw new IllegalArgumentException("No domain kind matches name '" + kindName + "'");

            // try using the DomainKind to generate a domain URI, if it supports it. default to using a fake / representative URI
            String typeURI = null;
            try
            {
                typeURI = kind.generateDomainURI("schemaName", "queryName", getContainer(), getUser());
            }
            catch (AssertionError ignored) {} // no-op if the DomainKind does not support generateDomainURI()
            if (typeURI == null)
                typeURI = "urn:lsid:labkey.com:" + kindName + ".Folder-21085:Test+Domain+Name-115c61b7-4faa-103e-8e7f-a47ad552213c";

            Domain domain = PropertyService.get().createDomain(getContainer(), typeURI, "queryName");

            boolean checkFieldNames = !domainDesign.getFields().isEmpty();
            boolean checkDomainName = domainDesign.getName() != null;

            ApiSimpleResponse resp = new ApiSimpleResponse();
            ValidationException results = new ValidationException();
            if (checkFieldNames)
            {
                results = DomainUtil.validateProperties(null, domainDesign, kind, null, getUser());
                for (GWTPropertyDescriptor field : domainDesign.getFields())
                {
                    try
                    {
                        field.setPropertyURI(DomainUtil.createUniquePropertyURI(typeURI, "1000", new CaseInsensitiveHashSet()));
                        DomainProperty dp = DomainUtil.addProperty(domain, field, new HashMap<>(), new CaseInsensitiveHashSet(), results);
                        OntologyManager.validatePropertyDescriptor(dp.getPropertyDescriptor());
                    }
                    catch (ChangePropertyDescriptorException e)
                    {
                        results.addFieldError(field.getName(), e.getMessage());
                    }
                }
            }
            if (checkDomainName)
            {
                try
                {
                    kind.validateDomainName(getContainer(), getUser(), null, domainDesign.getName());
                    String nameError = DomainUtil.validateDomainName(domainDesign.getName(), kindName, kind.supportsNamingPattern());
                    if (nameError != null)
                        results.addGlobalError(nameError);
                }
                catch (Exception e)
                {
                    results.addGlobalError(e.getMessage());
                }
            }

            resp.put("success", !results.hasErrors());
            if (results.hasErrors())
                resp.put("errors", results.getErrors());
            return resp;
        }
    }

    @Marshal(Marshaller.Jackson)
    @RequiresPermission(ReadPermission.class) //Real permissions will be enforced later on by the DomainKind
    public static class SaveDomainAction extends MutatingApiAction<DomainApiForm>
    {
        //Keeping both request and response object mappers to avoid serialization/deserialization issues
        //as not sure if request object mapper is needed
        @Override
        protected ObjectMapper createRequestObjectMapper()
        {
            ObjectMapper mapper = JsonUtil.DEFAULT_MAPPER.copy();
            _propertyService.configureObjectMapper(mapper, null);
            return mapper;
        }

        @Override
        protected ObjectMapper createResponseObjectMapper()
        {
            return this.createRequestObjectMapper();
        }

        @Override
        public void validateForm(DomainApiForm form, Errors errors)
        {
            GWTDomain<?> newDomain = form.getDomainDesign();
            if (newDomain == null)
                throw new NotFoundException("No domainDesign provided.");

            if (newDomain.getDomainId() == -1 || newDomain.getDomainURI() == null)
                throw new IllegalArgumentException("DomainId and domainURI are required in updated domainDesign.");

            form.validate(getContainer(), getUser(), false);
        }

        @Override
        public Object execute(DomainApiForm form, BindException errors)
        {
            GWTDomain<?> newDomain = form.getDomainDesign();
            GWTDomain<?> originalDomain = getDomain(form.getSchemaName(), form.getQueryName(), form.getDomainId(), getContainer(), getUser());

            boolean includeWarnings = form.includeWarnings();
            boolean hasErrors = false;

            ValidationException updateErrors = updateDomain(originalDomain, newDomain, form.getOptions(), getContainer(), getUser(), includeWarnings, form.getAuditUserComment());

            for (ValidationError ve : updateErrors.getErrors())
            {
                if (ve.getSeverity().equals(ValidationException.SEVERITY.ERROR))
                    hasErrors = true;
            }

            if (hasErrors || includeWarnings)
                updateErrors.setBindExceptionErrors(errors, ERROR_MSG, includeWarnings);

            Domain domain = PropertyService.get().getDomain(getContainer(), newDomain.getDomainURI());
            ApiSimpleResponse resp = new ApiSimpleResponse();
            if (domain != null)
            {
                Map<String, Object> map = convertDomainToApiResponse(DomainUtil.getDomainDescriptor(getUser(), domain));
                resp.putAll(map);
            }

            resp.put("success", true);
            return resp;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class UpdateDomainApiForm
    {
        private int domainId;
        private String domainName;
        private boolean includeWarnings;
        private List<Integer> deleteFields;
        private List<GWTPropertyDescriptor> updateFields;
        private List<GWTPropertyDescriptor> createFields;

        public int getDomainId()
        {
            return domainId;
        }

        public void setDomainId(int domainId)
        {
            this.domainId = domainId;
        }

        public String getDomainName()
        {
            return domainName;
        }

        public void setDomainName(String domainName)
        {
            this.domainName = domainName;
        }

        public boolean isIncludeWarnings()
        {
            return includeWarnings;
        }

        public void setIncludeWarnings(boolean includeWarnings)
        {
            this.includeWarnings = includeWarnings;
        }

        public List<Integer> getDeleteFields()
        {
            return deleteFields;
        }

        public void setDeleteFields(List<Integer> deleteFields)
        {
            this.deleteFields = deleteFields;
        }

        public List<GWTPropertyDescriptor> getUpdateFields()
        {
            return updateFields;
        }

        public void setUpdateFields(List<GWTPropertyDescriptor> updateFields)
        {
            this.updateFields = updateFields;
        }

        public List<GWTPropertyDescriptor> getCreateFields()
        {
            return createFields;
        }

        public void setCreateFields(List<GWTPropertyDescriptor> createFields)
        {
            this.createFields = createFields;
        }
    }

    @Marshal(Marshaller.Jackson)
    @RequiresPermission(ReadPermission.class) //Real permissions will be enforced later on by the DomainKind
    public static class UpdateDomainAction extends MutatingApiAction<UpdateDomainApiForm>
    {
        Domain _domain;

        //Keeping both request and response object mappers to avoid serialization/deserialization issues
        //as not sure if request object mapper is needed
        @Override
        protected ObjectMapper createRequestObjectMapper()
        {
            ObjectMapper mapper = JsonUtil.DEFAULT_MAPPER.copy();
            _propertyService.configureObjectMapper(mapper, null);
            return mapper;
        }

        @Override
        protected ObjectMapper createResponseObjectMapper()
        {
            return this.createRequestObjectMapper();
        }

        @Override
        public void validateForm(UpdateDomainApiForm form, Errors errors)
        {
            if (form.getDomainId() == 0 && form.getDomainName() == null)
            {
                errors.reject(ERROR_REQUIRED, "Either domainId or domainName is required.");
                return;
            }

            _domain = PropertyService.get().getDomain(form.getDomainId());
            if (_domain == null && form.getDomainName() != null)
            {
                Set<String> nameSet = new HashSet<>();
                nameSet.add(form.getDomainName());
                List<? extends Domain> domains = PropertyService.get().getDomains(getContainer(), getUser(), null, nameSet, false);
                if (domains.size() > 1)
                {
                    errors.rejectValue("domainName", ERROR_MSG, "more than one domain for the domain name " + form.getDomainName());
                }

                if (domains.size() == 1)
                    _domain = domains.getFirst();
            }

            if (_domain == null)
                throw new NotFoundException("Could not find domain " + form.getDomainId() + ".");

            if (!getContainer().equals(_domain.getContainer()))
                throw new NotFoundException("Could not find domain " + form.getDomainId() + " in container '" + getContainer().getPath() + "'");
        }

        // Update fields from server
        private List<GWTPropertyDescriptor> getPropertyDescriptors(@NotNull Domain domain, @NotNull List<GWTPropertyDescriptor> fields)
        {
            List<GWTPropertyDescriptor> serverFields = new ArrayList<>();
            Map<DomainProperty, Object> defaults = DefaultValueService.get().getDefaultValues(getContainer(), domain, getUser());

            for (GWTPropertyDescriptor createField : fields)
            {
                Optional<? extends DomainProperty> found = domain.getProperties().stream().filter(property -> property.getName().equalsIgnoreCase(createField.getName())).findFirst();
                if (found.isPresent())
                {
                    GWTPropertyDescriptor pd = DomainUtil.getPropertyDescriptor(found.get());
                    Object defaultValue = defaults.get(found.get());
                    if (defaultValue != null)
                        pd.setDefaultValue(String.valueOf(defaultValue));

                    serverFields.add(pd);
                }
            }

            return serverFields;
        }

        @Override
        public Object execute(UpdateDomainApiForm form, BindException errors) throws Exception
        {
            GWTDomain<GWTPropertyDescriptor> originalDomain = DomainUtil.getDomainDescriptor(getUser(), _domain);
            GWTDomain<GWTPropertyDescriptor> newDomain = DomainUtil.getDomainDescriptor(getUser(), _domain);

            // apply changes from the form to the domain.
            // DomainUtil.updateDomainDescriptor() will calculate the inverse when diffing the domains.

            if (form.deleteFields != null && !form.deleteFields.isEmpty())
            {
                newDomain.getFields().removeIf(field -> form.getDeleteFields().contains(field.getPropertyId()));
            }

            if (form.updateFields != null && !form.updateFields.isEmpty())
            {
                OUTER: for (var updateField : form.updateFields)
                {
                    if (updateField.getPropertyId() <= 0)
                    {
                        errors.reject(ERROR_MSG, "propertyId required for updated field '" + updateField.getName() + "'");
                        continue;
                    }

                    // find and replace the field
                    // CONSIDER: only update field values that are present in the request
                    for (var i = 0; i < newDomain.getFields().size(); i++)
                    {
                        var existingField = newDomain.getFields().get(i);
                        if (updateField.getPropertyId() > 0 && updateField.getPropertyId() == existingField.getPropertyId())
                        {
                            newDomain.getFields().set(i, updateField);
                            break OUTER;
                        }
                    }
                }
            }

            if (form.createFields != null && !form.createFields.isEmpty())
            {
                newDomain.getFields().addAll(form.createFields);
            }

            boolean includeWarnings = form.isIncludeWarnings();
            boolean hasErrors = false;

            ValidationException updateErrors = updateDomain(originalDomain, newDomain, null, getContainer(), getUser(), includeWarnings, null);
            for (ValidationError ve : updateErrors.getErrors())
            {
                if (ve.getSeverity().equals(ValidationException.SEVERITY.ERROR))
                    hasErrors = true;
            }

            if (hasErrors || includeWarnings)
                updateErrors.setBindExceptionErrors(errors, ERROR_MSG, includeWarnings);


            // Get updated domain from cache
            Domain domain = PropertyService.get().getDomain(getContainer(), originalDomain.getDomainURI());

            // Get created and updated fields from server for return from api. Purposely not returning
            // the whole domain as it could have hundreds of fields.
            List<GWTPropertyDescriptor> createFields = null;
            List<GWTPropertyDescriptor> updateFields = null;
            if (domain != null)
            {
                if (form.createFields != null)
                    createFields = getPropertyDescriptors(domain, form.createFields);

                if (form.updateFields != null)
                    updateFields = getPropertyDescriptors(domain, form.updateFields);
            }

            ApiSimpleResponse resp = new ApiSimpleResponse();
            resp.put("success", true);

            // echo back fields
            resp.put("createFields", createFields);
            resp.put("updateFields", updateFields);
            resp.put("deleteFields", form.deleteFields);
            return resp;
        }

    }

    @Marshal(Marshaller.Jackson)
    @RequiresPermission(ReadPermission.class)
    public static class DeleteDomainAction extends MutatingApiAction<DomainApiForm>
    {
        @Override
        public Object execute(DomainApiForm form, BindException errors)
        {
            String queryName = form.getQueryName();
            String schemaName = form.getSchemaName();

            deleteDomain(schemaName, queryName, getContainer(), getUser(), form.getAuditUserComment());
            return success("Domain deleted");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DomainApiForm
    {
        private String kind;
        private String domainKind;
        private String domainName;
        private String module;
        private String domainGroup;
        private String domainTemplate;
        private boolean createDomain = true;
        private boolean importData = true;
        private GWTDomain<GWTPropertyDescriptor> domainDesign;
        private JSONObject options;
        private String containerPath;
        private String schemaName;
        private String queryName;
        private Integer domainId;
        private boolean includeWarnings;
        private String auditUserComment;

        public Integer getDomainId()
        {
            return domainId;
        }

        @SuppressWarnings("unused")
        public void setDomainId(Integer domainId)
        {
            this.domainId = domainId;
        }

        public String getSchemaName()
        {
            return schemaName;
        }

        @SuppressWarnings("unused")
        public void setSchemaName(String schemaName)
        {
            this.schemaName = schemaName;
        }

        public String getQueryName()
        {
            return queryName;
        }

        @SuppressWarnings("unused")
        public void setQueryName(String queryName)
        {
            this.queryName = queryName;
        }

        public String getKind()
        {
            return kind;
        }

        @SuppressWarnings("unused")
        public void setKind(String kind)
        {
            this.kind = kind;
        }

        public String getDomainKind()
        {
            return StringUtils.trimToNull(domainKind);
        }

        @SuppressWarnings("unused")
        public void setDomainKind(String domainKind)
        {
            this.domainKind = domainKind;
        }

        public String getDomainName()
        {
            return domainName;
        }

        @SuppressWarnings("unused")
        public void setDomainName(String domainName)
        {
            this.domainName = domainName;
        }

        public String getModule()
        {
            return module;
        }

        @SuppressWarnings("unused")
        public void setModule(String module)
        {
            this.module = module;
        }

        public String getDomainGroup()
        {
            return domainGroup;
        }

        @SuppressWarnings("unused")
        public void setDomainGroup(String domainGroup)
        {
            this.domainGroup = domainGroup;
        }

        public String getDomainTemplate()
        {
            return domainTemplate;
        }

        @SuppressWarnings("unused")
        public void setDomainTemplate(String domainTemplate)
        {
            this.domainTemplate = domainTemplate;
        }

        public boolean isCreateDomain()
        {
            return createDomain;
        }

        @SuppressWarnings("unused")
        public void setCreateDomain(boolean createDomain)
        {
            this.createDomain = createDomain;
        }

        public boolean isImportData()
        {
            return importData;
        }

        @SuppressWarnings("unused")
        public void setImportData(boolean importData)
        {
            this.importData = importData;
        }

        public GWTDomain<GWTPropertyDescriptor> getDomainDesign()
        {
            return domainDesign;
        }

        @SuppressWarnings("unused")
        public void setDomainDesign(GWTDomain<GWTPropertyDescriptor> domainDesign)
        {
            this.domainDesign = domainDesign;
        }

        public JSONObject getOptions()
        {
            return options;
        }

        @SuppressWarnings("unused")
        public void setOptions(JSONObject options)
        {
            this.options = options;
        }

        public String getContainerPath()
        {
            return containerPath;
        }

        @SuppressWarnings("unused")
        public void setContainerPath(String containerPath)
        {
            this.containerPath = containerPath;
        }

        public boolean includeWarnings()
        {
            return includeWarnings;
        }

        @SuppressWarnings("unused")
        public void setIncludeWarnings(boolean includeWarnings)
        {
            this.includeWarnings = includeWarnings;
        }

        @JsonIgnore
        private Map<String, Object> optionsProperties;

        public String getAuditUserComment()
        {
            return auditUserComment;
        }

        public void setAuditUserComment(String auditUserComment)
        {
            this.auditUserComment = auditUserComment;
        }

        /**
         * Convenience method to cache options map
         */
        @JsonIgnore
        public Map<String, Object> getOptionsProperties()
        {
            if (optionsProperties == null)
            {
                JSONObject jsOptions = getOptions();
                optionsProperties = Collections.unmodifiableMap(jsOptions == null ? new HashMap<>() : jsOptions.toMap());
            }

            return optionsProperties;
        }

        @JsonIgnore
        public @Nullable NameExpressionValidationResult validate(Container container, User user, boolean validateNameExpressionOnly)
        {
            // Issue 39995: validate form options for non-template case
            if (getDomainGroup() != null)
                return null;

            String kindName = getKind() == null ? getDomainKind() : getKind();
            DomainKind kind = null;
            GWTDomain<?> design = getDomainDesign();

            if (kindName != null)
            {
                kind = PropertyService.get().getDomainKindByName(kindName);
            }
            else if (design != null)
            {
                kind = PropertyService.get().getDomainKind(design.getDomainURI());
            }

            if (kind == null)
                throw new IllegalArgumentException("No domain kind matches name '" + kindName + "'");

            //Name and description fields are supplied through the GWTDomain
            String name = null;
            Domain domain = null;

            //TODO not a fan of doing this conversion in multiple locations
            ObjectMapper mapper = JsonUtil.createDefaultMapper();
            Object options = mapper.convertValue(getOptionsProperties(), kind.getTypeClass());

            if (design != null)
            {
                if (validateNameExpressionOnly)
                    return kind.validateNameExpressions(options, design, container);

                name = StringUtils.trimToNull(design.getName());
                domain = PropertyService.get().getDomain(container, design.getDomainURI());
            }


            kind.validateOptions(container, user, options, name, domain, design);

            return null;
        }
    }

    /**
     * Infer the fields from the uploaded file and return the array of fields in a format that can
     * be used in the CreateDomainAction.
     */
    @Marshal(Marshaller.Jackson)
    @RequiresPermission(ReadPermission.class)
    @ActionNames("inferDomain, getFilePreview")
    public static class InferDomainAction extends ReadOnlyApiAction<InferDomainForm>
    {
        @Override
        public void validateForm(InferDomainForm form, Errors errors)
        {
            // expect to either have a file posted or a param with the file id/path
            if (!(getViewContext().getRequest() instanceof MultipartHttpServletRequest) && form.getFile() == null)
                errors.reject(ERROR_REQUIRED, "Either a file is required to be posted or the id/path to a file that exists on the server must be supplied.");
        }

        //Keeping both request and response object mappers to avoid serialization/deserialization issues
        //as not sure if request object mapper is needed
        @Override
        protected ObjectMapper createRequestObjectMapper()
        {
            ObjectMapper mapper = JsonUtil.DEFAULT_MAPPER.copy();
            _propertyService.configureObjectMapper(mapper, null);
            return mapper;
        }

        @Override
        protected ObjectMapper createResponseObjectMapper()
        {
            return createRequestObjectMapper();
        }

        @Override
        public Object execute(InferDomainForm form, BindException errors) throws Exception
        {
            Map<String, MultipartFile> fileMap = getFileMap();
            File file = form.getFile() != null ? ExpDataFileConverter.convert(form.getFile()) : null;
            FileType guessFormat = form.isGuessFormatAsTSV() ? TabLoader.TSV_FILE_TYPE : null;
            DataLoader loader = null;

            try
            {
                PipeRoot pipelineRoot = PipelineService.get().findPipelineRoot(getContainer());
                // Allow preview only for files under the pipeline root.
                if (file != null && file.exists() && pipelineRoot != null && pipelineRoot.isUnderRoot(file) )
                {
                    loader = DataLoader.get().createLoader(file, null, true, null, guessFormat);
                }
                else if (fileMap.size() == 1)
                {
                    Optional<MultipartFile> opt = fileMap.values().stream().findAny();
                    MultipartFile postedFile = opt.orElse(null);
                    if (postedFile != null)
                        loader = DataLoader.get().createLoader(postedFile, true, null, guessFormat);
                }
                else
                {
                    throw new IllegalArgumentException("Unable to find a posted file or the file for the posted id/path.");
                }

                return getInferDomainResponse(loader, form);
            }
            finally
            {
                IOUtils.closeQuietly(loader);
            }
        }

        private ApiSimpleResponse getInferDomainResponse(DataLoader loader, InferDomainForm form) throws IOException
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            Integer numLinesToInclude = form.getNumLinesToInclude();
            boolean checkCommentLineCount = form.isCheckCommentLineCount();
            String domainKindName = form.getDomainKindName();
            Collection<String> distinctValueColumns = form.getDistinctValueColumns();

            List<GWTPropertyDescriptor> fields = new ArrayList<>();
            List<GWTPropertyDescriptor> reservedFields = new ArrayList<>();
            DomainKind<?> domainKind = domainKindName == null ? null : PropertyService.get().getDomainKindByName(domainKindName);
            Set<String> reservedNames = domainKind == null ? Collections.emptySet() : domainKind.getReservedPropertyNames(null, getUser());

            Set<String> reservedPrefixes = domainKind == null ? Collections.emptySet() : domainKind.getReservedPropertyNamePrefixes();

            if (loader != null)
            {
                ColumnDescriptor[] columns = loader.getColumns();
                for (ColumnDescriptor col : columns)
                {
                    GWTPropertyDescriptor prop = new GWTPropertyDescriptor(col.getColumnName(), col.getRangeURI());
                    prop.setContainer(getContainer().getId());
                    prop.setMvEnabled(col.isMvEnabled());
                    String colName = col.getColumnName().toLowerCase();
                    if (reservedNames.contains(colName) || reservedPrefixes.stream().anyMatch(prefix -> colName.startsWith(prefix.toLowerCase())))
                        reservedFields.add(prop);
                    else
                        fields.add(prop);

                }

                if (numLinesToInclude != null)
                {
                    response.put("data", loader.getFirstNLines(numLinesToInclude));
                }
                if (checkCommentLineCount)
                {
                    response.put("commentLineCount", loader.getCommentLineCount());
                }
                if (distinctValueColumns != null && !distinctValueColumns.isEmpty())
                {
                    response.put("distinctValues", getDistinctValues(loader, distinctValueColumns));
                }
            }

            response.put("fields", fields);
            response.put("reservedFields", reservedFields);
            return response;
        }

        /**
         * Iterate through the data and get the distinct values for the specified columns.
         * Response is a map of column name to set of distinct string values, for those columns
         * that have at least one non-null value.
         */
        private Map<String, Set<String>> getDistinctValues(DataLoader loader, Collection<String> colKeys) throws IOException
        {
            Map<String, Set<String>> distinctValuesMap = new HashMap<>();
            try (var iter = loader.iterator())
            {
                while (iter.hasNext())
                {
                    Map<String, Object> values = iter.next();
                    if (values == null)
                        continue;

                    for (String key : colKeys)
                    {
                        if (values.containsKey(key))
                        {
                            Object val = values.get(key);
                            distinctValuesMap.computeIfAbsent(key, k -> new CaseInsensitiveHashSet()).add(val == null ? null : val.toString());
                        }
                    }
                }
            }
            return distinctValuesMap;
        }
    }

    public static class InferDomainForm
    {
        // TODO should -1 allow you to get all data?
        private Integer _numLinesToInclude;
        private Object _file;
        private String _domainKindName;
        private boolean _guessFormatAsTSV;
        private boolean _checkCommentLineCount;
        private @Nullable Collection<String> _distinctValueColumns;

        public Integer getNumLinesToInclude()
        {
            return _numLinesToInclude;
        }

        public void setNumLinesToInclude(Integer numLinesToInclude)
        {
            _numLinesToInclude = numLinesToInclude;
        }

        public Object getFile()
        {
            return _file;
        }

        public void setFile(Object file)
        {
            _file = file;
        }

        public String getDomainKindName()
        {
            return _domainKindName;
        }

        public void setDomainKindName(String domainKindName)
        {
            _domainKindName = domainKindName;
        }

        public boolean isGuessFormatAsTSV()
        {
            return _guessFormatAsTSV;
        }

        public void setGuessFormatAsTSV(boolean guessFormatAsTSV)
        {
            _guessFormatAsTSV = guessFormatAsTSV;
        }

        public boolean isCheckCommentLineCount()
        {
            return _checkCommentLineCount;
        }

        public void setCheckCommentLineCount(boolean checkCommentLineCount)
        {
            _checkCommentLineCount = checkCommentLineCount;
        }

        public @Nullable Collection<String> getDistinctValueColumns()
        {
            return _distinctValueColumns;
        }

        public void setDistinctValueColumns(@Nullable Collection<String> distinctValueColumns)
        {
            _distinctValueColumns = distinctValueColumns;
        }
    }

    /**
     * Stores a file sent by the client in a temp file and puts it in the session
     * for later use by gwt services
     */
    @RequiresPermission(AdminPermission.class)
    public static class UploadFileForInferencingAction extends AbstractFileUploadAction<AbstractFileUploadAction.FileUploadForm>
    {
        private static final String SESSION_ATTR_NAME = "org.labkey.domain.tempFile";

        @Override
        protected FileLike getTargetFile(String filename) throws IOException
        {
            int dotIndex = filename.lastIndexOf(".");
            if (dotIndex < 0)
            {
                throw new UploadException(UNRECOGNIZED_FILE_TYPE_ERROR, HttpServletResponse.SC_BAD_REQUEST);
            }
            String suffix = filename.substring(dotIndex).toLowerCase();
            String prefix = filename.substring(0, dotIndex);
            if (prefix.length() < 3)
            {
                // File.createTempFile() requires that the prefix be at least three characters long
                prefix = "prefix-" + prefix;  
            }
            FileLike tempFile = FileUtil.createTempFileLike(prefix, suffix);
            tempFile.toNioPathForRead().toFile().deleteOnExit();
            return tempFile;
        }

        @Override
        public String getResponse(FileUploadForm form, Map<String, Pair<FileLike, String>> files) throws IOException
        {
            if (files.isEmpty())
            {
                throw new UploadException("No file(s) uploaded, or the uploaded file was empty", 400);
            }
            if (files.size() > 1)
            {
                StringBuilder message = new StringBuilder();
                String separator = "";
                for (Pair<FileLike, String> fileStringPair : files.values())
                {
                    message.append(separator);
                    separator = ", ";
                    message.append(fileStringPair.getValue());
                }
                throw new UploadException("Only one file is supported, but " + files.size() + " were uploaded: " + message, 400);
            }
            // Store the file in the session, and delete it when the session expires
            HttpSession session = getViewContext().getSession();

            // If we've already got one in the session, delete the temp file
            SessionTempFileHolder oldFileHolder =
                (SessionTempFileHolder)session.getAttribute(SESSION_ATTR_NAME);
            if (oldFileHolder != null)
                oldFileHolder.getFile().delete();

            session.setAttribute(SESSION_ATTR_NAME, new SessionTempFileHolder(files.values().iterator().next().getKey()));

            return "Success";
        }
    }

    @RequiresPermission(ReadPermission.class)
    public static class InferPropertiesAction extends ExportAction<InferForm>
    {
        @Override
        public void export(InferForm inferForm, HttpServletResponse response, BindException errors) throws Exception
        {
            ResponseHelper.resetContent(response);
            response.setContentType("text/html");

            try (OutputStream out = response.getOutputStream(); PrintWriter writer = PrintWriters.getPrintWriter(out))
            {
                String data;

                try
                {
                    if ("file".equals(inferForm.getSource()))
                    {
                        data = getDataFromFile(writer);
                        if (data == null)
                            return; // We'll already have written out the error
                    }
                    else // tsv
                    {
                        TabLoader dataLoader = new TabLoader(inferForm.getTsvText(), true);
                        data = getData(dataLoader);
                    }

                    writer.write("Success:");
                    data = PageFlowUtil.filter(data);
                    data = data.replaceAll("\r|\n", "<br>");
                    data = data.replaceAll("\t", "<hr>");
                    writer.write(data);
                    writer.flush();
                }
                catch (Exception e)
                {
                    error(writer, e.getMessage());
                }
            }
        }

        // Note: caller must close writer
        private String getDataFromFile(Writer writer) throws IOException
        {
            Map<String, MultipartFile> fileMap = getFileMap();
            if (fileMap.isEmpty())
            {
                error(writer, "No file uploaded");
                return null;
            }

            //noinspection unchecked
            Iterator<String> nameIterator = fileMap.keySet().iterator();
            String formElementName = nameIterator.next();
            MultipartFile file = fileMap.get(formElementName);
            String filename = file.getOriginalFilename();
            int dotIndex = filename.lastIndexOf(".");
            if (dotIndex < 0)
            {
                error(writer, UNRECOGNIZED_FILE_TYPE_ERROR);
                return null;
            }
            String suffix = filename.substring(dotIndex).toLowerCase();
            String prefix = filename.substring(0, dotIndex);

            File rawTempFile = FileUtil.createTempFile(prefix, suffix);
            rawTempFile.deleteOnExit();
            FileLike tempFile = FileSystemLike.wrapFile(rawTempFile);

            try
            {
                try (InputStream input = file.getInputStream(); OutputStream output = tempFile.openOutputStream())
                {
                    byte[] buffer = new byte[1024];
                    int len;
                    while ((len = input.read(buffer)) > 0)
                        output.write(buffer, 0, len);

                    output.flush();
                }

                try (DataLoader dataLoader = getDataLoader(tempFile))
                {
                    if (dataLoader == null)
                    {
                        error(writer, UNRECOGNIZED_FILE_TYPE_ERROR);
                        return null;
                    }

                    return getData(dataLoader);
                }
            }
            catch (ExcelFormatException efe)
            {
                error(writer, efe.getMessage());
                return null;
            }
            catch (IOException ioe)
            {
                ExceptionUtil.logExceptionToMothership(getViewContext().getRequest(), ioe);
                error(writer, ioe.getMessage());
                return null;
            }
            finally
            {
                tempFile.delete();
            }
        }

        private String getData(DataLoader dataLoader) throws IOException
        {
            ColumnDescriptor[] columns = dataLoader.getColumns();
            StringBuilder sb = new StringBuilder();

            sb.append("Property").append("\t");
            sb.append("RangeURI").append("\t\n");

            for (ColumnDescriptor column : columns)
            {
                sb.append(getStringValue(column.name)).append("\t");
                sb.append(column.getRangeURI()).append("\t\n");
            }
            sb.setLength(sb.length() - 1); // remove last return char
            return sb.toString();
        }

        private void error(Writer writer, String message) throws IOException
        {
            writer.write(PageFlowUtil.filter(message));
            writer.flush();
        }

        private String getStringValue(Object o)
        {
            if (o == null)
                return "";
            return o.toString();
        }

        private DataLoader getDataLoader(FileLike tempFile) throws IOException
        {
            DataLoaderFactory factory = DataLoader.get().findFactory(tempFile, null);
            if (factory == null)
                return null;

            return factory.createLoader(tempFile.openInputStream(), true);
        }
    }

    public static class InferForm
    {
        private String source;
        private String tsvText;

        public String getSource()
        {
            return source;
        }

        public void setSource(String source)
        {
            this.source = source;
        }

        public String getTsvText()
        {
            return tsvText;
        }

        public void setTsvText(String tsvText)
        {
            this.tsvText = tsvText;
        }
    }

    /** @return Errors encountered during the save attempt */
    @NotNull
    private static ValidationException updateDomain(GWTDomain<? extends GWTPropertyDescriptor> original, GWTDomain<? extends GWTPropertyDescriptor> update,
                                            @Nullable JSONObject options, Container container, User user, boolean includeWarnings, @Nullable String auditUserComment)
    {
        DomainKind kind = PropertyService.get().getDomainKind(original.getDomainURI());
        if (kind == null)
            throw new IllegalArgumentException("No domain kind matches URI '" + original.getDomainURI() + "'.");

        Domain domain = PropertyService.get().getDomain(container, original.getDomainURI());
        if (domain == null)
            throw new NotFoundException("No domain matches URI '" + original.getDomainURI() + "'.");

        if (!kind.canEditDefinition(user, domain))
            throw new UnauthorizedException("You don't have permission to edit this domain.");
        if (original.getName() != null && update.getName() != null && !original.getName().equals(update.getName()))
        {
            String domainNameError = DomainUtil.validateDomainName(StringUtils.trimToEmpty(update.getName()), kind.getKindName(), kind.supportsNamingPattern());
            if (domainNameError != null)
                throw new IllegalArgumentException(domainNameError);
        }

        if (JSONObject.class == kind.getTypeClass())
        {
            return kind.updateDomain(original, update, options, container, user, includeWarnings, auditUserComment);
        }
        else
        {
            Object domainKindProps = null;
            if (null != options)
            {
                ObjectMapper mapper = JsonUtil.createDefaultMapper();
                domainKindProps = mapper.convertValue(options, kind.getTypeClass());
            }
            return kind.updateDomain(original, update, domainKindProps, container, user, includeWarnings, auditUserComment);
        }
    }

    private static void deleteDomain(String schemaName, String queryName, Container container, User user, @Nullable String auditUserComment)
    {
        String domainURI = PropertyService.get().getDomainURI(schemaName, queryName, container, user);
        if (domainURI == null)
            throw new NotFoundException("Could not find domain for schemaName=" + schemaName + ", queryName=" + queryName);

        DomainKind<?> kind = PropertyService.get().getDomainKind(domainURI);
        if (kind == null)
            throw new IllegalArgumentException("No domain kind matches URI '" + domainURI + "'");

        var expScope = DbSchema.get("exp", DbSchemaType.Module).getScope();
        expScope.executeWithRetry((tx) ->
        {

            Domain d = PropertyService.get().getDomain(container, domainURI);
            if (d == null)
                throw new NotFoundException("Could not find domain for " + domainURI);

            if (!kind.canDeleteDefinition(user, d))
                throw new UnauthorizedException("You don't have permission to delete this domain");

            kind.deleteDomain(user, d, auditUserComment);
            return true;
        });
    }

    @NotNull
    private static GWTDomain<?> getDomain(String schemaName, String queryName, Integer domainId, @NotNull Container container, @NotNull User user) throws NotFoundException
    {
        if ((schemaName == null || queryName == null) && domainId == null)
        {
            throw new IllegalArgumentException("domainId or schemaName and queryName are required" );
        }

        GWTDomain<?> domain;
        if (domainId != null)
        {
            Domain dom = PropertyService.get().getDomain(domainId);
            if (dom == null)
                throw new NotFoundException("Could not find domain for " + domainId + ".");

            if (!container.equals(dom.getContainer())) // issue 38502
                throw new NotFoundException("Could not find domain for " + domainId + " in container '" + container.getPath() + "'.");

            DomainKind<?> kind = dom.getDomainKind();
            if (null != kind && !kind.canReadDefinition(user, dom))
                throw new NotFoundException("Could not find domain for " + domainId + " in container '" + container.getPath() + "'.");

            domain = DomainUtil.getDomainDescriptor(user, dom);
        }
        else
        {
            String domainURI = PropertyService.get().getDomainURI(schemaName, queryName, container, user);
            domain = DomainUtil.getDomainDescriptor(user, domainURI, container);

            if (domain == null)
                throw new NotFoundException("Could not find domain for schemaName=" + schemaName + ", queryName=" + queryName + ".");
        }

        return domain;
    }

    private static Map<String, Object> convertDomainToApiResponse(@NotNull GWTDomain<?> domain)
    {
        ObjectMapper om = JsonUtil.createDefaultMapper();
        _propertyService.configureObjectMapper(om, null);
        try
        {
            return om.convertValue(domain, Map.class);
        }
        catch (Exception e)
        {
            throw UnexpectedException.wrap(e);
        }
    }

    public static JavaScriptFragment convertDomainToJson(@NotNull GWTDomain<?> domain)
    {
        ObjectMapper om = JsonUtil.createDefaultMapper();
        _propertyService.configureObjectMapper(om, null);
        try
        {
            return JavaScriptFragment.unsafe(om.writeValueAsString(domain));
        }
        catch (Exception e)
        {
            throw UnexpectedException.wrap(e);
        }
    }

    public static class CompareWithTemplateModel
    {
        public String queryName;
        public String schemaName;
        public GWTDomain<?> domain;
        public GWTDomain<?> template;
        public TemplateInfo info;
    }

    @RequiresPermission(AdminPermission.class)
    public static class CompareWithTemplateAction extends SimpleViewAction<DomainForm>
    {
        @Override
        public ModelAndView getView(DomainForm form, BindException errors)
        {
            // NOTE could use just domainId or domainURI, but SaveDomain expects schema and query
            String schema = form.getSchemaName();
            String query = form.getQueryName();
            if (StringUtils.isBlank(schema) || StringUtils.isBlank(query))
                throw new IllegalArgumentException("schemaName and queryName required");

            GWTDomain<?> gwt = getDomain(schema, query, null, getContainer(), getUser());
            Domain domain = form.getDomain();

            if (null == domain)
                throw new NotFoundException("Domain not found");
            if (!domain.getContainer().hasPermission(getUser(), AdminPermission.class))
                throw new UnauthorizedException();

            DomainKind<?> kind = domain.getDomainKind();
            if (kind == null)
                throw new NotFoundException("Domain kind not found for domain '" + domain.getName() + "': " + domain.getTypeURI());

            String kindName = kind.getKindName();
            TemplateInfo info = domain.getTemplateInfo();

            DomainTemplate template = DomainTemplate.findTemplate(info, kindName);
            GWTDomain<?> gwtFromTemplate = null;
            if (template != null)
                gwtFromTemplate = template.getDomain();

            CompareWithTemplateModel model = new CompareWithTemplateModel();
            model.schemaName = form.getSchemaName();
            model.queryName = form.getQueryName();
            model.domain = gwt;
            model.template = gwtFromTemplate;
            model.info = info;
            return new JspView<>("/org/labkey/experiment/controllers/property/templateUpdate.jsp", model);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
        }
    }

    @RequiresPermission(ReadPermission.class)
    @Action(ActionType.SelectMetaData.class)
    @Marshal(Marshaller.Jackson)
    public class ListDomainsAction extends ReadOnlyApiAction<ContainerDomainForm>
    {
        boolean includeFields;
        boolean includeProjectAndShared;

        @Override
        protected ObjectMapper createRequestObjectMapper()
        {
            ObjectMapper mapper = JsonUtil.DEFAULT_MAPPER.copy();
            _propertyService.configureObjectMapper(mapper, null);
            return mapper;
        }

        @Override
        protected ObjectMapper createResponseObjectMapper()
        {
            ObjectMapper mapper = JsonUtil.DEFAULT_MAPPER.copy();

            if (!includeFields)
            {
               _propertyService.configureObjectMapper(mapper, SimpleBeanPropertyFilter.serializeAllExcept("fields","indices"));
            }
            else
            {
                _propertyService.configureObjectMapper(mapper, null);
            }
            return mapper;
        }

        @Override
        public Object execute(ContainerDomainForm containerDomainForm, BindException errors)
        {
            includeFields = containerDomainForm.isIncludeFields();
            includeProjectAndShared = containerDomainForm.isIncludeProjectAndShared();

            Container c = containerDomainForm.getContainerPath() == null ? getContainer():
                    ContainerService.get().getForPath(containerDomainForm.getContainerPath());

            return success(listDomains(c, getUser(), containerDomainForm, includeProjectAndShared));
        }
    }

    private List<GWTDomain<?>> listDomains(Container c, User user, ContainerDomainForm form, boolean includeProjectAndShared)
    {
        Stream<? extends Domain> domains;
        Set<String> domainKinds = emptySet();
        Set<String> domainNames = emptySet();

        if (form.getDomainKinds() != null && !form.getDomainKinds().isEmpty())
        {
            domainKinds = form.getDomainKinds();
        }
        if (form.getDomainNames() != null && !form.getDomainNames().isEmpty())
        {
            domainNames = form.getDomainNames();
        }
        domains = PropertyService.get().getDomainsStream(c, user, domainKinds, domainNames, includeProjectAndShared);

        return domains.map(d -> DomainUtil.getDomainDescriptor(getUser(), d)).collect(Collectors.toList());
    }



    public static class ContainerDomainForm
    {
        boolean includeFields = false;
        boolean includeProjectAndShared = false;
        String containerPath;
        Set<String> domainKinds;
        Set<String> domainNames;
        String apiVersion;

        public String getApiVersion()
        {
            return apiVersion;
        }

        public void setApiVersion(String apiVersion)
        {
            this.apiVersion = apiVersion;
        }

        public boolean isIncludeFields()
        {
            return includeFields;
        }

        public void setIncludeFields(boolean includeFields)
        {
            this.includeFields = includeFields;
        }

        public String getContainerPath()
        {
            return containerPath;
        }

        public void setContainerPath(String containerPath)
        {
            this.containerPath = containerPath;
        }

        public Set<String> getDomainKinds()
        {
            return domainKinds;
        }

        public void setDomainKinds(Set<String> domainKinds)
        {
            this.domainKinds = domainKinds;
        }

        public Set<String> getDomainNames()
        {
            return domainNames;
        }

        public void setDomainNames(Set<String> domainNames)
        {
            this.domainNames = domainNames;
        }

        public boolean isIncludeProjectAndShared()
        {
            return includeProjectAndShared;
        }

        public void setIncludeProjectAndShared(boolean includeProjectAndShared)
        {
            this.includeProjectAndShared = includeProjectAndShared;
        }
    }

    @RequiresPermission(ReadPermission.class)
    @Action(ActionType.SelectMetaData.class)
    @Marshal(Marshaller.Jackson)
    public static class GetPropertiesAction extends ReadOnlyApiAction<GetPropertiesForm>
    {
        @Override
        public void validateForm(GetPropertiesForm form, Errors errors)
        {
            if (form.getPropertyIds() != null && form.getPropertyURIs() != null)
            {
                errors.reject(ERROR_REQUIRED, "Either propertyIds or propertyURIs may be specified but not both");
                return;
            }

            if (form.getPropertyIds() != null || form.getPropertyURIs() != null)
            {
                String propType = form.getPropertyIds() != null ? "propertyIds" : "propertyURIs";
                if (form.getDomainIds() != null || form.getDomainKinds() != null || form.getFilters() != null || form.getSearch() != null)
                {
                    errors.reject(ERROR_MSG, propType + " can't be specified with domainIds, domainKinds, search, filters");
                }
            }
        }

        @Override
        public Object execute(GetPropertiesForm form, BindException errors) throws Exception
        {
            long totalCount;  // totalCount of all rows with no maxRows or offset applied. Used for paging.
            Set<Domain> domains = null;

            List<GWTPropertyDescriptor> gwtProps;
            if (form.getPropertyIds() != null && !form.getPropertyIds().isEmpty())
            {
                gwtProps = form.getPropertyIds().stream()
                        .filter(Objects::nonNull)
                        .map(OntologyManager::getPropertyDescriptor)
                        .filter(Objects::nonNull)
                        .filter(pd -> getContainer().equals(pd.getContainer()))
                        .map(DomainUtil::getPropertyDescriptor)
                        .collect(Collectors.toList());

                totalCount = gwtProps.size();
            }
            else if (form.getPropertyURIs() != null && !form.getPropertyURIs().isEmpty())
            {
                gwtProps = form.getPropertyURIs().stream()
                        .filter(Objects::nonNull)
                        .map(uri -> OntologyManager.getPropertyDescriptor(uri, getContainer()))
                        .filter(Objects::nonNull)
                        .map(DomainUtil::getPropertyDescriptor)
                        .collect(Collectors.toList());

                totalCount = gwtProps.size();
            }
            else
            {
                SimpleFilter filter = null;
                if (form.getFilters() != null && !form.getFilters().isEmpty())
                {
                    filter = new SimpleFilter();

                    // Reparent the URL filter columns to be relative from the "propertyId" lookup used
                    // in the query (e.g. from "query.column~op=value" to "query.propertyId/column~op=value"),
                    // create filter clauses, and them to the filter collection.
                    form.getFilters()
                            .stream()
                            .filter(s -> s.startsWith("query."))
                            .filter(s -> s.contains("~") && s.contains("="))
                            .map(s -> {
                                // extract the column name and prefix it with "propertyId/"
                                int tilde = s.indexOf("~");
                                String columnName = s.substring("query.".length(), tilde);
                                return "query.propertyId/" + columnName + s.substring(tilde);
                            })
                            .map(SimpleFilter::createFilterFromParameter)
                            .filter(Objects::nonNull)
                            .forEach(filter::addAllClauses);
                }

                domains = OntologyManager.getDomains(getContainer(), getUser(), form.getDomainIds(), form.getDomainKinds(), form.getDomainNames());

                gwtProps = OntologyManager.getPropertyDescriptors(getContainer(), getUser(), domains, form.getSearch(), filter, form.getSort(), form.getMaxRows(), form.getOffset())
                        .stream()
                        .map(DomainUtil::getPropertyDescriptor)
                        .collect(Collectors.toList());

                totalCount = OntologyManager.getPropertyDescriptorsRowCount(getContainer(), getUser(),
                        domains, form.getSearch(), filter);
            }

            // If we have the selected domains, then align the default values
            if (domains != null)
            {
                Map<Integer, Object> defaultValues = new IntHashMap<>();
                for (Domain domain : domains)
                {
                    Map<DomainProperty, Object> defaults = DefaultValueService.get().getDefaultValues(getContainer(), domain, getUser());
                    defaultValues.putAll(defaults.entrySet().stream().collect(Collectors.toMap(e -> e.getKey().getPropertyId(), Map.Entry::getValue)));
                }

                for (GWTPropertyDescriptor gwtProp : gwtProps)
                {
                    Object defaultValue = defaultValues.get(gwtProp.getPropertyId());
                    if (defaultValue != null)
                        gwtProp.setDefaultValue(String.valueOf(defaultValue));
                }
            }

            ApiSimpleResponse response = new ApiSimpleResponse();
            response.put("properties", gwtProps);
            response.put("totalCount", totalCount);

            return success(response);
        }
    }

    public static class GetPropertiesForm
    {
        private List<Integer> propertyIds;
        private List<String> propertyURIs;
        private Set<Integer> domainIds;
        private Set<String> domainKinds;
        private Set<String> domainNames;
        private List<String> filters;
        private @Nullable String search;
        private String sort;
        private Integer maxRows;
        private Long offset;

        public List<Integer> getPropertyIds()
        {
            return propertyIds;
        }

        public void setPropertyIds(List<Integer> propertyIds)
        {
            this.propertyIds = propertyIds;
        }

        public List<String> getPropertyURIs()
        {
            return propertyURIs;
        }

        public void setPropertyURIs(List<String> propertyURIs)
        {
            this.propertyURIs = propertyURIs;
        }

        public Set<Integer> getDomainIds()
        {
            return domainIds;
        }

        public void setDomainIds(Set<Integer> domainIds)
        {
            this.domainIds = domainIds;
        }

        public Set<String> getDomainKinds()
        {
            return domainKinds;
        }

        public void setDomainKinds(Set<String> domainKinds)
        {
            this.domainKinds = domainKinds;
        }

        public Set<String> getDomainNames()
        {
            return domainNames;
        }

        public void setDomainNames(Set<String> domainNames)
        {
            this.domainNames = domainNames;
        }

        public @Nullable String getSearch()
        {
            return search;
        }

        public void setSearch(@Nullable String search)
        {
            this.search = search;
        }

        public List<String> getFilters()
        {
            return filters;
        }

        public void setFilters(List<String> filters)
        {
            this.filters = filters;
        }

        public String getSort()
        {
            return sort;
        }

        public void setSort(String sort)
        {
            this.sort = sort;
        }

        public Integer getMaxRows()
        {
            return maxRows;
        }

        public void setMaxRows(Integer maxRows)
        {
            this.maxRows = maxRows;
        }

        public Long getOffset()
        {
            return offset;
        }

        public void setOffset(Long offset)
        {
            this.offset = offset;
        }
    }

    @RequiresPermission(ReadPermission.class)
    @Action(ActionType.SelectMetaData.class)
    @Marshal(Marshaller.Jackson)
    public static class PropertyUsagesAction extends ReadOnlyApiAction<PropertyUsagesForm>
    {
        @Override
        protected ObjectMapper createResponseObjectMapper()
        {
            ObjectMapper om = JsonUtil.DEFAULT_MAPPER.copy();

            ExperimentJSONConverter.Settings settings = ExperimentJSONConverter.DEFAULT_SETTINGS.withIncludeInputsAndOutputs(false);

            SimpleModule module = new SimpleModule();
            module.addSerializer(Identifiable.class, new ExperimentJSONConverter.IdentifiableSerializer(Identifiable.class, getUser(), settings));
            om.registerModule(module);

            return om;
        }

        @Override
        public void validateForm(PropertyUsagesForm form, Errors errors)
        {
            if (form.getPropertyIds() != null & form.getPropertyURIs() != null)
            {
                errors.reject(ERROR_REQUIRED, "Either propertyIds or propertyURIs may be specified but not both");
            }
            if (form.getPropertyIds() == null && form.getPropertyURIs() == null)
            {
                errors.reject(ERROR_REQUIRED, "Either propertyIds or propertyURIs is required");
            }
        }

        @Override
        public Object execute(PropertyUsagesForm form, BindException errors) throws Exception
        {
            List<OntologyManager.PropertyUsages> usages = null;
            if (form.getPropertyIds() != null)
            {
                usages = OntologyManager.findPropertyUsagesByIds(getUser(), getContainer(), form.getPropertyIds(), form.maxUsageCount);
            }
            else if (form.getPropertyURIs() != null)
            {
                usages = OntologyManager.findPropertyUsages(getUser(), getContainer(), form.getPropertyURIs(), form.maxUsageCount);
            }

            return success(usages);
        }
    }

    public static class PropertyUsagesForm
    {
        private Integer maxUsageCount = 5;
        private List<Integer> propertyIds;
        private List<String> propertyURIs;

        public Integer getMaxUsageCount()
        {
            return maxUsageCount;
        }

        public void setMaxUsageCount(Integer maxUsageCount)
        {
            this.maxUsageCount = maxUsageCount;
        }

        public List<Integer> getPropertyIds()
        {
            return propertyIds;
        }

        public void setPropertyIds(List<Integer> propertyIds)
        {
            this.propertyIds = propertyIds;
        }

        public List<String> getPropertyURIs()
        {
            return propertyURIs;
        }

        public void setPropertyURIs(List<String> propertyURIs)
        {
            this.propertyURIs = propertyURIs;
        }

    }

    public static class TestCase extends Assert
    {
        Domain createVocabDomain() throws ValidationException
        {
            Container c = JunitUtil.getTestContainer();
            User user = TestContext.get().getUser();
            var gwtDomain = new GWTDomain<>();
            String domainName = "TestVocabularyDomain";
            gwtDomain.setName(domainName);

            List<GWTPropertyDescriptor> gwtProps = new ArrayList<>();

            GWTPropertyDescriptor prop1 = new GWTPropertyDescriptor();
            prop1.setRangeURI("int");
            prop1.setName("testIntField");
            prop1.setDimension(true);

            GWTPropertyDescriptor prop2 = new GWTPropertyDescriptor();
            prop2.setRangeURI("string");
            prop2.setName("testStringField");
            prop2.setDescription("howdy");
            prop2.setDimension(false);

            gwtProps.add(prop1);
            gwtProps.add(prop2);

            gwtDomain.setFields(gwtProps);

            return DomainUtil.createDomain(VocabularyDomainKind.KIND_NAME, gwtDomain, null, c, user, domainName, null, false);
        }

        @Test
        public void testGetDomains() throws ValidationException
        {
            Container c = JunitUtil.getTestContainer();
            User user = TestContext.get().getUser();
            Domain domain = createVocabDomain();

            Set<String> domainKinds = new HashSet<>();
            domainKinds.add(VocabularyDomainKind.KIND_NAME);

            List<? extends Domain> vocabDomains = PropertyService.get().getDomains(c, user, domainKinds, null, false);

            boolean found = vocabDomains.stream().anyMatch(d -> d.getTypeId() == domain.getTypeId());
            assertTrue("Vocabulary Domain Not found.", found);
        }

        @Test
        public void testGetProperties() throws ValidationException
        {
            Container c = JunitUtil.getTestContainer();
            User user = TestContext.get().getUser();
            Domain domain = createVocabDomain();

            var props = domain.getProperties().stream().map(DomainProperty::getPropertyDescriptor).collect(Collectors.toSet());

            // find by domainIds
            Set<Domain> domains = OntologyManager.getDomains(c, user, Set.of(domain.getTypeId()), null, null);
            var pds = OntologyManager.getPropertyDescriptors(c, user, domains,null, null, null, null, null);
            assertEquals(domain.getProperties().size(), pds.size());

            // find by domainKinds
            domains = OntologyManager.getDomains(c, user, null, Set.of(VocabularyDomainKind.KIND_NAME), null);
            pds = OntologyManager.getPropertyDescriptors(c, user, domains, null, null, null, null, null);
            assertFalse(pds.isEmpty());
            assertTrue(pds.containsAll(props)); // there may be other VocabularyDomains in the test container

            // find by domainNames
            domains = OntologyManager.getDomains(c, user, null, null, Set.of("TestVocabularyDomain"));
            pds = OntologyManager.getPropertyDescriptors(c, user, domains, null, null, null, null, null);
            assertFalse(pds.isEmpty());
            assertTrue(pds.containsAll(props)); // there may be other VocabularyDomains in the test container

            // find by domainId and search term
            domains = OntologyManager.getDomains(c, user, Set.of(domain.getTypeId()), null, null);
            pds = OntologyManager.getPropertyDescriptors(c, user, domains,"howdy", null, null, null, null);
            assertEquals(1, pds.size());
            assertEquals("testStringField", pds.getFirst().getName());

            // find by domainId and property descriptor feature
            domains = OntologyManager.getDomains(c, user, Set.of(domain.getTypeId()), null, null);
            pds = OntologyManager.getPropertyDescriptors(c, user, domains, null, new SimpleFilter(FieldKey.fromParts("propertyId", "dimension"), true), null, null, null);
            assertEquals(1, pds.size());
            assertEquals("testIntField", pds.getFirst().getName());

            // pagination
            domains = OntologyManager.getDomains(c, user, Set.of(domain.getTypeId()), null, null);
            pds = OntologyManager.getPropertyDescriptors(c, user, domains, null, null, null, 1, 1L);
            assertEquals(1, pds.size());
            // sorted by propertyId, testStringField is after testIntField
            assertEquals("testStringField", pds.getFirst().getName());

            long totalCount = OntologyManager.getPropertyDescriptorsRowCount(c, user, domains, null, null);
            assertEquals(domain.getProperties().size(), totalCount);
        }

        @Test
        public void testPropertyUsages() throws Exception
        {
            Container c = JunitUtil.getTestContainer();
            User user = TestContext.get().getUser();
            Domain domain = createVocabDomain();

            var intProp = domain.getPropertyByName("testIntField");
            var stringProp = domain.getPropertyByName("testStringField");

            // create object and attach a property
            Lsid.LsidBuilder lsidBuilder = new Lsid.LsidBuilder("JUnitTest", null);

            // register a silly LsidHandler for our test namespace
            LsidManager.get().registerHandler("JUnitTest", new LsidManager.OntologyObjectLsidHandler());

            // create some exp.object and attach properties
            Lsid a1Lsid = lsidBuilder.setObjectId("A1").build();
            long a1ObjectId = OntologyManager.ensureObject(c, a1Lsid.toString());
            Identifiable a1 = LsidManager.get().getObject(a1Lsid);
            assertNotNull(a1);
            OntologyManager.insertProperties(c, user, a1Lsid.toString(), true, true,
                    new ObjectProperty(a1Lsid.toString(), c, intProp.getPropertyURI(), 300),
                    new ObjectProperty(a1Lsid.toString(), c, stringProp.getPropertyURI(), "hello"));

            // find usages
            var allUsages = OntologyManager.findPropertyUsages(user, c, List.of(intProp.getPropertyURI(), stringProp.getPropertyURI()), 0);
            assertEquals(2, allUsages.size());
            assertEquals(intProp.getPropertyId(), allUsages.get(0).propertyId);
            assertEquals(stringProp.getPropertyId(), allUsages.get(1).propertyId);
            assertEquals(1, allUsages.get(0).usageCount);
            assertEquals(0, allUsages.get(0).objects.size());

            var intPropUsages = OntologyManager.findPropertyUsages(user, intProp.getPropertyDescriptor(), 1);
            assertEquals(1, intPropUsages.usageCount);
            assertEquals(1, intPropUsages.objects.size());
            assertEquals(a1Lsid.toString(), intPropUsages.objects.getFirst().getLSID());
        }
    }
}
