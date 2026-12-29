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

package org.labkey.query.controllers;

import org.jetbrains.annotations.NotNull;
import org.json.XML;
import org.labkey.api.action.HasBindParameters;
import org.labkey.api.query.SchemaKey;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewForm;
import org.springframework.beans.MutablePropertyValues;
import org.springframework.beans.PropertyValues;
import org.springframework.validation.BindException;

import static org.labkey.api.action.BaseViewAction.springBindParameters;
import static org.labkey.api.query.QueryDefinition.DEFAULT_METADATA_TEXT;

public class SourceForm extends ViewForm implements HasBindParameters
{
    public String schemaName;
    public String queryName;
    public String ff_queryText;
    public String ff_metadataText;

    // Query properties, edited alongside the source by the React editor. Null means "not supplied, leave alone",
    // which is what the properties-less callers rely on.
    public String name;
    public String description;
    public Boolean inheritable;
    public Boolean hidden;

    private boolean _metadataTextSupplied = false;

    public SourceForm()
    {
    }

    public SourceForm(ViewContext context)
    {
        setViewContext(context);
    }

    public String getSchemaName()
    {
        return schemaName;
    }

    public SchemaKey getSchemaKey()
    {
        if (null == schemaName)
            return null;
        return SchemaKey.fromString(schemaName);
    }

    public void setSchemaName(String schemaName)
    {
        this.schemaName = schemaName;
    }

    public String getQueryName()
    {
        return queryName;
    }

    public void setQueryName(String queryName)
    {
        this.queryName = queryName;
    }

    public void setFf_queryText(String text)
    {
        ff_queryText = PageFlowUtil.wafDecode(text);
    }

    public void setFf_metadataText(String text)
    {
        _metadataTextSupplied = true;
        ff_metadataText = PageFlowUtil.wafDecode(text);
    }

    /**
     * Whether the caller sent ff_metadataText at all. A null value means "clear the metadata", so a caller that
     * simply doesn't manage metadata has to be distinguishable from one clearing it.
     */
    public boolean hasMetadataText()
    {
        return _metadataTextSupplied;
    }
    public String getName()
    {
        return name;
    }

    public void setName(String name)
    {
        this.name = name;
    }

    public String getDescription()
    {
        return description;
    }

    public void setDescription(String description)
    {
        this.description = description;
    }

    public Boolean getInheritable()
    {
        return inheritable;
    }

    public void setInheritable(Boolean inheritable)
    {
        this.inheritable = inheritable;
    }

    public Boolean getHidden()
    {
        return hidden;
    }

    public void setHidden(Boolean hidden)
    {
        this.hidden = hidden;
    }

    /**
     * @param queryName the query's canonical name. Not getQueryName(): lookup is case-insensitive, so the URL can
     * spell it differently, and metadata whose tableName never matches the real name fails every later save.
     */
    public String getDefaultMetadataText(String queryName)
    {
        return String.format(DEFAULT_METADATA_TEXT, XML.escape(queryName));
    }

    @Override
    public @NotNull BindException bindParameters(PropertyValues pvs)
    {
        MutablePropertyValues mps = new MutablePropertyValues(pvs);
        // handle query.queryName
        if (pvs.contains("query.queryName"))
            mps.addPropertyValue("queryName",pvs.getPropertyValue("query.queryName").getValue());
        return springBindParameters(this, "form", mps);
    }
}
