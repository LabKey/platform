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
package org.labkey.core;

import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceResult;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.json.JSONArray;
import org.json.JSONObject;
import org.labkey.api.collections.LabKeyCollectors;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.mcp.DocumentationService;
import org.labkey.api.mcp.McpService;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.products.Product;
import org.labkey.api.products.ProductRegistry;
import org.labkey.api.security.RequiresNoPermission;
import org.labkey.api.security.RequiresPermission;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.Permission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.roles.Role;
import org.labkey.api.security.roles.RoleManager;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.LookAndFeelProperties;
import org.labkey.api.settings.ProductConfiguration;
import org.labkey.api.study.Study;
import org.labkey.api.study.StudyService;
import org.labkey.api.util.HtmlString;
import org.labkey.api.view.ActionURL;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.apache.commons.lang3.StringUtils.isNotBlank;

public class CoreMcp implements McpService.McpImpl
{
    @Tool(description = "Search the LabKey documentation for chunks of text semantically similar to a natural language query. " +
            "Each result is an excerpt from a larger document, not the full document -- multiple results may come from the same " +
            "source document. Returns each chunk's content, metadata (title, source URL, content type), a similarity score, and " +
            "an id identifying the source document; pass that id to retrieveDocument to fetch the entire document.")
    @RequiresNoPermission
    String searchDocumentation(ToolContext context,
            @ToolParam(description = "Natural language search query describing what you're looking for") String query,
            @ToolParam(required = false, description = "Maximum number of results to return, defaults to 5") Integer topK)
    {
        return DocumentationService.get(context).searchDocumentation(query, topK);
    }

    @Tool(description = "Return the entire document from the LabKey documentation using the `id` as returned by `searchDocumentation`.")
    @RequiresNoPermission
    String retrieveDocument(ToolContext context,
            @ToolParam(description = "Id of the document to return") String id)
    {
        return DocumentationService.get(context).retrieveDocument(id);
    }

    @Tool(description = "This tool provides useful context information about the current user (name, userid), webserver " +
        "(name, url, description), and current container/folder (name, path, url, description) once the container is set via setContainer.")
    @RequiresPermission(ReadPermission.class)
    String whereAmIWhoAmITalkingTo(ToolContext context)
    {
        var cu = getContext(context);
        User user = cu.getUser();
        Container folder = cu.getContainer();
        AppProps appProps = AppProps.getInstance();
        Study study = null != StudyService.get() ? Objects.requireNonNull(StudyService.get()).getStudy(folder) : null;
        LookAndFeelProperties laf = LookAndFeelProperties.getInstance(folder);

        JSONObject userObj = new JSONObject();
        userObj.put("userId", user.getUserId());
        userObj.put("displayName", user.getDisplayName(user));
        if (isNotBlank(user.getFirstName()))
            userObj.put("firstName", user.getFirstName());
        userObj.put("permissionsRestrictions", user.getPermissionsRestrictions());

        JSONObject folderObj = new JSONObject();
        folderObj.put("name", folder.getName());
        folderObj.put("path", folder.getPath());
        folderObj.put("startUrl", folder.getStartURL(user).getURIString());
        if (isNotBlank(folder.getDescription()))
            folderObj.put("description", folder.getDescription());
        if (null != study)
        {
            var studyDescription = study.getDescriptionHtml();
            if (!HtmlString.isBlank(studyDescription))
            {
                folderObj.put("studyDescription", new JSONObject(Map.of("contentType", "text/html", "content", studyDescription.toString())));
            }
        }

        JSONObject siteObj = new JSONObject();
        siteObj.put("name", appProps.getServerName());
        siteObj.put("baseServerUrl", appProps.getBaseServerUrl());
        siteObj.put("description", laf.getDescription());
        siteObj.put("homePageUrl", appProps.getHomePageUrl());

        return new JSONObject(Map.of(
            "user", userObj,
            "currentFolder", folderObj,
            "site", siteObj
        )).toString();
    }

    @Tool(description = "List the current user's own roles and permissions in the current container, plus their site-wide roles. " +
        "Use this to tell whether the user can do something that requires a specific role or permission, such as administering the folder or editing data.")
    @RequiresPermission(ReadPermission.class)
    String getMyPermissions(ToolContext context)
    {
        var cu = getContext(context);
        User user = cu.getUser();
        Container container = cu.getContainer();

        List<String> permissions = SecurityManager.getPermissions(container, user, Set.of())
            .map(RoleManager::getPermission)
            .filter(Objects::nonNull)
            .map(Permission::getName)
            .distinct()
            .sorted()
            .toList();

        return new JSONObject(Map.of(
            "folder", container.getPath(),
            "roles", roleNames(container, user),
            "permissions", permissions,
            "siteRoles", roleNames(ContainerManager.getRoot(), user)
        )).toString();
    }

    @Tool(description = """
        Tell which LabKey product the user is working in and what their edition includes. Call this at the start \
        of a conversation and again after the user moves to another folder. Returns:
        - `folderProduct`: the application the current folder belongs to (`SampleManager`, `LIMS`, or `Biologics`), or null \
        when the folder isn't an application folder, such as Home.
        - `serverProduct`: the product edition the server is licensed for, as `key` (`sampleManagerStarter`, \
        `sampleManagerProfessional`, `limsStarter`, `limsEnterprise`, or `biologics`) and display `name`. It can differ from \
        `folderProduct`, for example a Sample Manager folder on a Biologics server, and it still applies in non-application folders.
        - `features`: the features enabled on this server. Only describe features on this list.
        - `appOnly`: true when users can only use the application and can't reach the LabKey Server interface. When true, never \
        give steps that are done in LabKey Server.
        Use this instead of inferring the product from installed modules; LabKey Server's core modules are installed everywhere.""")
    @RequiresPermission(ReadPermission.class)
    String getProductInfo(ToolContext context)
    {
        Container container = getContext(context).getContainer();

        // Same fallback as ProductRegistry.getProductFeatureSet(): the configured product, else the highest enabled one
        Product serverProduct = new ProductConfiguration().getCurrentProduct();
        if (serverProduct == null)
            serverProduct = ProductRegistry.getProducts(true, false).stream().filter(Product::isEnabled).findFirst().orElse(null);

        JSONObject result = new JSONObject();
        // Matches the client's isLKSSupportEnabled()
        ModuleLoader loader = ModuleLoader.getInstance();
        result.put("appOnly", !loader.hasModule("Premium") && !loader.hasModule("Biologics"));
        result.put("folderProduct", Objects.requireNonNullElse(ProductRegistry.get().getPrimaryApplicationId(container), JSONObject.NULL));

        if (serverProduct == null)
        {
            result.put("serverProduct", JSONObject.NULL);
            result.put("features", List.of());
        }
        else
        {
            result.put("serverProduct", new JSONObject(Map.of("key", serverProduct.getKey(), "name", serverProduct.getName())));
            result.put("features", serverProduct.getFeatureFlags().stream().sorted().toList());
        }

        return result.toString();
    }

    private static List<String> roleNames(Container container, User user)
    {
        return SecurityManager.getEffectiveRoles(container, user)
            .map(Role::getName)
            .distinct()
            .sorted()
            .toList();
    }

    @Tool(description = "List the hierarchical path for every container in the server where the user has read permissions.")
    @RequiresNoPermission
    String listContainers(ToolContext toolContext)
    {
        return ContainerManager.getAllChildren(ContainerManager.getRoot(), getUser(toolContext), ReadPermission.class)
            .stream()
            .map(container -> StringUtils.stripStart(container.getPath(), "/")) // No leading slash since typing that brings up custom shortcuts
            .collect(LabKeyCollectors.toJSONArray())
            .toString();
    }

    @Tool(description = "Every tool in this MCP requires a container path, e.g. MyProject/MyFolder. A container is also called a folder or project. " +
        "Please prompt the user for a container path and use this tool to save the path for this MCP session. The user can also change the container " +
        "during the session using this tool. The user must have read permissions in the container, in other words, the path must be on the list that " +
        "the listContainers tool returns. Don't suggest a leading slash on the path because typing a slash in some LLM clients triggers custom shortcuts. " +
        "Alternately, the user may provide a LabKey server URL like http://localhost:8080/StudyVerifyProject/My%20Study/project-begin.view. " +
        "The container path is encoded in the URL and can be accepted as a valid parameter.")
    @RequiresNoPermission // Because we don't have a container yet, but the tool will verify read permission before setting the container
    String setContainer(ToolContext context, @ToolParam(description = "Container path, e.g. MyProject/MyFolder") String containerPath)
    {
        final String message;

        Container container = ContainerManager.getForPath(containerPath);

        if (null == container && (containerPath.startsWith("http://") || containerPath.startsWith("https://")))
        {
            try
            {
                var url = new ActionURL(containerPath);
                container = ContainerManager.getForURL(url);
            }
            catch (IllegalArgumentException _)
            {
            }
        }

        // Must exist and user must have read permission to set a container. Note: Send the same message in either
        // case to prevent information exposure.
        if (container == null || !container.hasPermission(getUser(context), ReadPermission.class))
        {
            message = "That's not a valid container path. Try using listContainers to see the valid options.";
        }
        else
        {
            McpService.get().saveSessionContainer(context, container);
            message = "Container has been set to " + container.getPath();
        }

        return message;
    }


    // TODO replace/augment with available feature list
    @Tool(description = "List the modules installed on this server, this may be useful in inferring the available functionality. For instance, " +
            "the presence of the `premium` module implies the availability of premium features.")
    @RequiresNoPermission
    public String listModules(ToolContext context)
    {
        JSONArray modules = new JSONArray();
        ModuleLoader.getInstance().getModules().stream()
                .map(module -> {
                    JSONObject obj = new JSONObject();
                    obj.put("name", module.getName());
                    if (StringUtils.isNotEmpty(module.getLabel()))
                        obj.put("label", module.getLabel());
                    return obj;
                })
                .forEach(modules::put);
        return new JSONObject(Map.of("modules",modules)).toString();
    }


    @McpResource(
        uri = "resource://org/labkey/core/FileBasedModules.md",
        mimeType = "application/markdown",
        name = "File-Based Module Development Guide",
        description = "Required reading before building file-based modules. Covers module.properties, directory structure, web parts, SQL queries, reports, and deployment.")
    public ReadResourceResult getFileBasedModuleDevelopmentGuide() throws IOException
    {
        incrementResourceRequestCount("File-Based Modules");
        String markdown = IOUtils.resourceToString("org/labkey/core/FileBasedModules.md", null, CoreModule.class.getClassLoader());
        return new ReadResourceResult(List.of(
            new McpSchema.TextResourceContents(
                "resource://org/labkey/core/FileBasedModules.md",
                "application/markdown",
                markdown
            )
        ));
    }

    @McpResource(
            uri = "resource://org/labkey/core/DataAnalysis_Python.md",
            mimeType = "application/markdown",
            name = "Python Data Analysis Development Guide",
            description = "Required reading before writing Python scripts. Covers APIWrapper setup, .netrc auth, select_rows, execute_sql, QueryFilter, and pandas workflows.")
    public ReadResourceResult getPythonDataAnalysisGuide() throws IOException
    {
        incrementResourceRequestCount("Python Data Analysis");
        String markdown = IOUtils.resourceToString("org/labkey/core/DataAnalysis_Python.md", null, CoreModule.class.getClassLoader());
        return new ReadResourceResult(List.of(
                new McpSchema.TextResourceContents(
                        "resource://org/labkey/core/DataAnalysis_Python.md",
                        "application/markdown",
                        markdown
                )
        ));
    }

    @McpResource(
            uri = "resource://org/labkey/core/DataAnalysis_R.md",
            mimeType = "application/markdown",
            name = "R Data Analysis Development Guide",
            description = "Required reading before writing R scripts. Covers Rlabkey setup, .netrc auth, labkey.selectRows, labkey.executeSql, makeFilter, and data frame workflows.")
    public ReadResourceResult getRDataAnalysisGuide() throws IOException
    {
        incrementResourceRequestCount("R Data Analysis");
        String markdown = IOUtils.resourceToString("org/labkey/core/DataAnalysis_R.md", null, CoreModule.class.getClassLoader());
        return new ReadResourceResult(List.of(
                new McpSchema.TextResourceContents(
                        "resource://org/labkey/core/DataAnalysis_R.md",
                        "application/markdown",
                        markdown
                )
        ));
    }

    @McpResource(
            uri = "resource://org/labkey/core/AssayTransformScripts.md",
            mimeType = "application/markdown",
            name = "Assay Transform Script Development Guide",
            description = "Required reading before writing an assay transform or validation script in Python or R. Covers the runProperties.tsv contract, substitution tokens, transformed data and properties, error and warning reporting, and local testing.")
    public ReadResourceResult getAssayTransformScriptsGuide() throws IOException
    {
        incrementResourceRequestCount("Assay Transform Scripts");
        String markdown = IOUtils.resourceToString("org/labkey/core/AssayTransformScripts.md", null, CoreModule.class.getClassLoader());
        return new ReadResourceResult(List.of(
                new McpSchema.TextResourceContents(
                        "resource://org/labkey/core/AssayTransformScripts.md",
                        "application/markdown",
                        markdown
                )
        ));
    }

    @McpResource(
            uri = "resource://org/labkey/core/Reports.md",
            mimeType = "application/markdown",
            name = "LabKey Reports: Converting a Script Guide",
            description = "Required reading before converting an R or Python/Jupyter analysis script into a saved LabKey Report. Covers data-bound vs standalone reports, the R substitution-token/knitr model, the Jupyter report_config.json/ReportConfig model, report authorization, and UI-saved vs file-based module reports.")
    public ReadResourceResult getReportsGuide() throws IOException
    {
        incrementResourceRequestCount("Reports");
        String markdown = IOUtils.resourceToString("org/labkey/core/Reports.md", null, CoreModule.class.getClassLoader());
        return new ReadResourceResult(List.of(
                new McpSchema.TextResourceContents(
                        "resource://org/labkey/core/Reports.md",
                        "application/markdown",
                        markdown
                )
        ));
    }
}
