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
package org.labkey.core.reports;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONObject;
import org.labkey.api.docker.DockerService;
import org.labkey.api.files.FileContentService;
import org.labkey.api.pipeline.file.PathMapper;
import org.labkey.api.premium.PremiumFeatureNotEnabledException;
import org.labkey.api.premium.PremiumService;
import org.labkey.api.query.ValidationException;
import org.labkey.api.reports.ExternalScriptEngine;
import org.labkey.api.reports.ExternalScriptEngineDefinition;
import org.labkey.api.reports.ExternalScriptEngineDefinition.EngineKind;
import org.labkey.api.reports.ExternalScriptEngineDefinition.Type;
import org.labkey.api.reports.ExternalScriptEngineFactory;
import org.labkey.api.reports.LabKeyScriptEngineManager;
import org.labkey.api.reports.LabKeyScriptEngineManager.EngineContext;
import org.labkey.api.reports.ScriptEngineProvider;
import org.labkey.api.reports.ScriptEngineProvider.Description;
import org.labkey.api.reports.ScriptEngineProviderRegistry;
import org.labkey.api.reports.report.ExternalScriptEngineReport;
import org.labkey.api.reports.report.ScriptEngineReport;
import org.labkey.api.reports.report.r.RReport;
import org.labkey.api.reports.report.r.RScriptEngineFactory;
import org.labkey.api.reports.report.r.RemoteRNotEnabledException;
import org.labkey.api.reports.report.r.RserveScriptEngine;
import org.labkey.api.rstudio.RStudioService;
import org.labkey.api.security.User;
import org.labkey.api.settings.OptionalFeatureService;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.core.reports.report.python.PythonScriptEngine;
import org.labkey.core.reports.report.r.RDockerScriptEngineFactory;
import org.labkey.core.reports.report.r.RserveScriptEngineFactory;
import org.springframework.validation.Errors;

import javax.script.ScriptEngine;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.labkey.api.action.SpringActionController.ERROR_MSG;

public final class CoreScriptEngineProviders
{
    private static final Logger LOG = LogHelper.getLogger(CoreScriptEngineProviders.class, "Unavailable script engines");

    private CoreScriptEngineProviders()
    {
    }

    public static void register()
    {
        ScriptEngineProviderRegistry registry = ScriptEngineProviderRegistry.get();

        Function<ExternalScriptEngineDefinition, ScriptEngine> external = def -> new ExternalScriptEngineFactory(def).getScriptEngine();

        registry.register(Type.R, EngineKind.LOCAL, new LocalProvider(def -> new RScriptEngineFactory(def).getScriptEngine(), () -> localDescription("New R Engine", rLocalTemplate(), null)));
        registry.register(Type.R, EngineKind.RSERVE, new RserveProvider());
        registry.register(Type.R, EngineKind.DOCKER, new RDockerProvider());
        registry.register(Type.Python, EngineKind.LOCAL, new LocalProvider(PythonScriptEngine::new, () -> localDescription("New Python Engine", template("Python Scripting Engine", Type.Python, EngineKind.LOCAL, "Python", "py"), null)));
        registry.register(Type.Perl, EngineKind.LOCAL, new LocalProvider(external, () -> localDescription("New Perl Engine", perlTemplate(),
                LabKeyScriptEngineManager.get().getEngineDefinitions(Type.Perl).isEmpty() ? null : "A Perl engine is already configured")));
        registry.register(Type.External, EngineKind.LOCAL, new LocalProvider(external, () -> localDescription("New External Engine", template("External", Type.External, EngineKind.LOCAL, null, null), null)));
        registry.register(Type.Jupyter, EngineKind.REMOTE, new JupyterProvider());
    }

    private static final String THIS_SERVER = "This server";
    private static final String R_OUTPUT_FILE = ExternalScriptEngine.SCRIPT_NAME_REPLACEMENT + ".Rout";

    private static Description localDescription(String menuLabel, Map<String, Object> template, @Nullable String unavailableReason)
    {
        return new Description(menuLabel, THIS_SERVER, "local", unavailableReason, template);
    }

    private static Map<String, Object> template(String name, Type type, EngineKind kind, @Nullable String languageName, @Nullable String extensions)
    {
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("name", name);
        template.put("type", type.name());
        template.put("kind", kind.name());
        if (languageName != null)
            template.put("languageName", languageName);
        if (extensions != null)
            template.put("extensions", extensions);
        template.put("external", true);
        template.put("enabled", true);

        return template;
    }

    private static Map<String, Object> rLocalTemplate()
    {
        Map<String, Object> template = template("R Scripting Engine", Type.R, EngineKind.LOCAL, "R", "R,r");
        template.put("exeCommand", RReport.DEFAULT_R_CMD);
        if (!StringUtils.isEmpty(RReport.getDefaultRPath()))
            template.put("exePath", RReport.getDefaultRPath());
        template.put("outputFileName", R_OUTPUT_FILE);
        return template;
    }

    private static Map<String, Object> perlTemplate()
    {
        Map<String, Object> template = template("Perl Scripting Engine", Type.Perl, EngineKind.LOCAL, "Perl", "pl");
        if (!StringUtils.isEmpty(ExternalScriptEngineReport.getDefaultPerlPath()))
            template.put("exePath", ExternalScriptEngineReport.getDefaultPerlPath());
        return template;
    }

    private record LocalProvider(Function<ExternalScriptEngineDefinition, ScriptEngine> factory, Supplier<Description> description) implements ScriptEngineProvider
    {
        @Override
        public @NotNull Description describe()
        {
            return description.get();
        }

        @Override
        public boolean isAvailable()
        {
            return true;
        }

        @Override
        public void ensureAvailable(@NotNull ExternalScriptEngineDefinition def)
        {
        }

        @Override
        public @Nullable ScriptEngine create(@NotNull ExternalScriptEngineDefinition def)
        {
            return factory.apply(def);
        }

        @Override
        public void validate(@NotNull ExternalScriptEngineDefinition def, @NotNull Errors errors)
        {
            if (StringUtils.isBlank(def.getExePath()))
            {
                errors.rejectValue("exePath", ERROR_MSG, "The program location cannot be empty");
                return;
            }

            File exe = new File(def.getExePath());
            if (!exe.exists())
                errors.rejectValue("exePath", ERROR_MSG, "The program location: '" + def.getExePath() + "' does not exist");
            if (exe.isDirectory())
                errors.rejectValue("exePath", ERROR_MSG, "Please specify the entire path to the program, not just the directory (e.g., 'c:/Program Files/R/R-2.7.1/bin/R.exe')");
        }
    }

    private static class RserveProvider implements ScriptEngineProvider
    {
        @Override
        public @NotNull Description describe()
        {
            Map<String, Object> template = template("Remote R Scripting Engine", Type.R, EngineKind.RSERVE, "R", "R,r");
            template.put("machine", RReport.DEFAULT_R_MACHINE);
            template.put("port", RReport.DEFAULT_R_PORT);
            template.put("exeCommand", RReport.DEFAULT_RSERVE_CMD);
            template.put("outputFileName", R_OUTPUT_FILE);

            List<Map<String, String>> paths = new ArrayList<>();
            paths.add(Map.of("localURI", ScriptEngineReport.getDefaultTempRoot().toURI().toString(), "remoteURI", ""));
            if (FileContentService.get() != null)
                paths.add(Map.of("localURI", FileContentService.get().getSiteDefaultRoot().toURI().toString(), "remoteURI", ""));
            template.put("pathMap", Map.of("localIgnoreCase", FileUtil.isCaseInsensitiveFileSystem(), "remoteIgnoreCase", false, "paths", paths));

            return new Description("New Rserve Engine", "Rserve", "rserve", isAvailable() ? null : "Rserve requires the premium module", template);
        }

        @Override
        public boolean isAvailable()
        {
            return PremiumService.get().isRemoteREnabled();
        }

        @Override
        public void ensureAvailable(@NotNull ExternalScriptEngineDefinition def)
        {
            if (!isAvailable())
            {
                RemoteRNotEnabledException ex = new RemoteRNotEnabledException(def);
                LOG.error(ex.getMessage());
                throw ex;
            }
        }

        @Override
        public @Nullable ScriptEngine create(@NotNull ExternalScriptEngineDefinition def)
        {
            return new RserveScriptEngineFactory(def).getScriptEngine();
        }

        @Override
        public void toJSON(@NotNull ExternalScriptEngineDefinition def, @NotNull Map<String, Object> record)
        {
            record.put("machine", def.getMachine());
            record.put("port", String.valueOf(def.getPort()));
            record.put("fileExchange", def.getFileExchange());
            PathMapper pathMap = def.getPathMap();
            record.put("pathMap", pathMap != null ? pathMap.toJSON() : null);
            record.put("user", def.getUser());
            // never send the password
        }

        @Override
        public boolean supportsContext(@NotNull ExternalScriptEngineDefinition def, @NotNull EngineContext context)
        {
            return context == EngineContext.report || !RserveScriptEngine.requiresCopyFiles(def);
        }

        @Override
        public void validate(@NotNull ExternalScriptEngineDefinition def, @NotNull Errors errors)
        {
            PathMapper pathMap = def.getPathMap();
            ValidationException bindErrors = pathMap != null ? pathMap.getValidationErrors() : null;
            if (bindErrors != null && bindErrors.hasErrors())
                bindErrors.getErrors().forEach(e -> errors.rejectValue("pathMap", ERROR_MSG, e.getMessage()));
        }
    }

    private static class RDockerProvider implements ScriptEngineProvider
    {
        @Override
        public @NotNull Description describe()
        {
            Map<String, Object> template = template("R Docker Scripting Engine", Type.R, EngineKind.DOCKER, "R", "R,r");
            template.put("outputFileName", R_OUTPUT_FILE);
            template.put("sandboxed", true);
            template.put("pandocEnabled", true);
            template.put("dockerImageConfig", new JSONObject(Map.of("imageName", "labkey/rsandbox", "mount", "/home/docker")).toString());

            return new Description("New R Docker Engine", "Docker", "docker", isAvailable() ? null : "R in Docker requires Docker and the R Docker sandbox optional feature", template);
        }

        @Override
        public boolean isAvailable()
        {
            DockerService ds = DockerService.get();
            return ds != null && ds.isDockerEnabled() && OptionalFeatureService.get().isFeatureEnabled(RStudioService.R_DOCKER_SANDBOX);
        }

        // Callers read a null engine as "no R engine configured", so unavailable Docker returns null from create() instead
        @Override
        public void ensureAvailable(@NotNull ExternalScriptEngineDefinition def)
        {
        }

        @Override
        public @Nullable ScriptEngine create(@NotNull ExternalScriptEngineDefinition def)
        {
            return new RDockerScriptEngineFactory(def).getScriptEngine();
        }

        @Override
        public void toJSON(@NotNull ExternalScriptEngineDefinition def, @NotNull Map<String, Object> record)
        {
            record.put("dockerImageRowId", def.getDockerImageRowId());
            record.put("dockerImageConfig", def.getDockerImageConfig());
        }

        @Override
        public void beforeSave(@NotNull ExternalScriptEngineDefinition def, @NotNull User user)
        {
            try
            {
                ((ExternalScriptEngineDefinitionImpl) def).saveDockerImageConfig(user);
            }
            catch (IOException e)
            {
                throw new UncheckedIOException(e);
            }
        }
    }

    private static class JupyterProvider implements ScriptEngineProvider
    {
        @Override
        public @NotNull Description describe()
        {
            Map<String, Object> template = template("Jupyter Report Engine", Type.Jupyter, EngineKind.REMOTE, "Python", "ipynb");
            template.put("sandboxed", true);

            return new Description("New Jupyter Report Engine", "Jupyter service", "jupyter", isAvailable() ? null : "Jupyter reports require the premium module", template);
        }

        @Override
        public boolean isAvailable()
        {
            return PremiumService.get().isEnabled();
        }

        @Override
        public void ensureAvailable(@NotNull ExternalScriptEngineDefinition def)
        {
            if (!isAvailable())
            {
                LOG.error("Jupyter Report engine [{}] requested, but premium module not available/enabled.", def.getName());
                throw new PremiumFeatureNotEnabledException("Jupyter Reports are not available. Please talk to your account representative for additional information.");
            }
        }

        @Override
        public @Nullable ScriptEngine create(@NotNull ExternalScriptEngineDefinition def)
        {
            return new ExternalScriptEngineFactory(def).getScriptEngine();
        }

        @Override
        public void toJSON(@NotNull ExternalScriptEngineDefinition def, @NotNull Map<String, Object> record)
        {
            record.put("remoteUrl", def.getRemoteUrl());
        }

        @Override
        public void validate(@NotNull ExternalScriptEngineDefinition def, @NotNull Errors errors)
        {
            if (def.getRemoteUrl() == null)
                return;

            try
            {
                URI.create(def.getRemoteUrl()).toURL();
            }
            catch (IllegalArgumentException | MalformedURLException e)
            {
                errors.rejectValue("remoteUrl", ERROR_MSG, e.getMessage());
            }
        }
    }
}
