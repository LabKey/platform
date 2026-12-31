/*
 * Copyright (c) 2005-2026 Fred Hutchinson Cancer Research Center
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
package org.labkey.experiment.api;

import org.apache.commons.beanutils.BeanUtils;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.exp.ObjectProperty;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.ProtocolParameter;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpProtocolInput;
import org.labkey.api.util.Pair;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Bean class for the exp.protocol table.
 * User: migra
 * Date: Jun 14, 2005
 */
public class Protocol extends IdentifiableEntity
{
    private static final Pattern LSID_FOLDER_ID_PATTERN = Pattern.compile("^(urn:lsid:[^:]+:[^:]+\\.Folder-)\\d+");

    private String _applicationType;
    private String _contact;
    private String _instrument;
    private Integer _maxInputDataPerInstance;
    private Integer _maxInputMaterialPerInstance;
    private String _outputDataDirTemplate;
    private String _outputDataFileTemplate;
    private String _outputDataLSIDTemplate;
    private String _outputDataNameTemplate;
    private Integer _outputDataPerInstance;
    private String _outputDataType;
    private String _outputMaterialLSIDTemplate;
    private String _outputMaterialNameTemplate;
    private Integer _outputMaterialPerInstance;
    private String _outputMaterialType;
    private String _protocolDescription;
    private String _software;
    private String _contactId;
    private Map<String, ProtocolParameter> _protocolParameters;
    private Map<String, ObjectProperty> _objectProperties;
    private List<? extends ExpProtocolInputImpl> _protocolInputs;
    private ExpProtocol.Status _status;

    public Protocol()
    {
        
    }

    public Protocol(Protocol copyFrom)
    {
        try
        {
            BeanUtils.copyProperties(this, copyFrom);
        }
        catch (IllegalAccessException | InvocationTargetException e)
        {
            throw new RuntimeException(e);
        }

    }

    public String getApplicationType()
    {
        return _applicationType;
    }

    public void setApplicationType(String applicationType)
    {
        _applicationType = applicationType;
    }

    public String getContact()
    {
        return _contact;
    }

    public void setContact(String contact)
    {
        _contact = contact;
    }

    public String getInstrument()
    {
        return _instrument;
    }

    public void setInstrument(String instrument)
    {
        _instrument = instrument;
    }

    public Integer getMaxInputDataPerInstance()
    {
        return _maxInputDataPerInstance;
    }

    public void setMaxInputDataPerInstance(Integer maxInputDataPerInstance)
    {
        _maxInputDataPerInstance = maxInputDataPerInstance;
    }

    public Integer getMaxInputMaterialPerInstance()
    {
        return _maxInputMaterialPerInstance;
    }

    public void setMaxInputMaterialPerInstance(Integer maxInputMaterialPerInstance)
    {
        _maxInputMaterialPerInstance = maxInputMaterialPerInstance;
    }

    public String getOutputDataDirTemplate()
    {
        return _outputDataDirTemplate;
    }

    public void setOutputDataDirTemplate(String outputDataDirTemplate)
    {
        _outputDataDirTemplate = outputDataDirTemplate;
    }

    public String getOutputDataFileTemplate()
    {
        return _outputDataFileTemplate;
    }

    public void setOutputDataFileTemplate(String outputDataFileTemplate)
    {
        _outputDataFileTemplate = outputDataFileTemplate;
    }

    public String getOutputDataLSIDTemplate()
    {
        return _outputDataLSIDTemplate;
    }

    public void setOutputDataLSIDTemplate(String outputDataLSIDTemplate)
    {
        _outputDataLSIDTemplate = outputDataLSIDTemplate;
    }

    public String getOutputDataNameTemplate()
    {
        return _outputDataNameTemplate;
    }

    public void setOutputDataNameTemplate(String outputDataNameTemplate)
    {
        _outputDataNameTemplate = outputDataNameTemplate;
    }

    public Integer getOutputDataPerInstance()
    {
        return _outputDataPerInstance;
    }

    public void setOutputDataPerInstance(Integer outputDataPerInstance)
    {
        _outputDataPerInstance = outputDataPerInstance;
    }

    public String getOutputDataType()
    {
        return _outputDataType;
    }

    public void setOutputDataType(String outputDataType)
    {
        _outputDataType = outputDataType;
    }

    public String getOutputMaterialLSIDTemplate()
    {
        return _outputMaterialLSIDTemplate;
    }

    public void setOutputMaterialLSIDTemplate(String outputMaterialLSIDTemplate)
    {
        _outputMaterialLSIDTemplate = outputMaterialLSIDTemplate;
    }

    public String getOutputMaterialNameTemplate()
    {
        return _outputMaterialNameTemplate;
    }

    public void setOutputMaterialNameTemplate(String outputMaterialNameTemplate)
    {
        _outputMaterialNameTemplate = outputMaterialNameTemplate;
    }

    public Integer getOutputMaterialPerInstance()
    {
        return _outputMaterialPerInstance;
    }

    public void setOutputMaterialPerInstance(Integer outputMaterialPerInstance)
    {
        _outputMaterialPerInstance = outputMaterialPerInstance;
    }

    public String getOutputMaterialType()
    {
        return _outputMaterialType;
    }

    public void setOutputMaterialType(String outputMaterialType)
    {
        _outputMaterialType = outputMaterialType;
    }

    public String getProtocolDescription()
    {
        return _protocolDescription;
    }

    public void setProtocolDescription(String protocolDescription)
    {
        _protocolDescription = protocolDescription;
    }

    public String getSoftware()
    {
        return _software;
    }

    public void setSoftware(String software)
    {
        _software = software;
    }

    public String toString()
    {
        return getName();
    }

    public String getContactId()
    {
        return _contactId;
    }

    public void setContactId(String contactId)
    {
        _contactId = contactId;
    }

    public ExpProtocol.Status getStatus()
    {
        return _status;
    }

    public void setStatus(ExpProtocol.Status status)
    {
        _status = status;
    }

    public List<Difference> diff(Protocol other, @Nullable Pair<Pattern, Pattern> lsidIgnorePatterns)
    {
        List<Difference> result = new ArrayList<>();
        diff(_applicationType, other._applicationType, "Application Type", result);
        diff(_contact, other._contact, "Contact", result);
        diff(_contactId, other._contactId, "Contact Id", result);
        diff(_instrument, other._instrument, "Instrument", result);
        diff(_maxInputDataPerInstance, other._maxInputDataPerInstance, "Max Input Data Per Instance", result);
        diff(_maxInputMaterialPerInstance, other._maxInputMaterialPerInstance, "Max Input Material Per Instance", result);
        diff(_outputDataDirTemplate, other._outputDataDirTemplate, "Output Data Dir Template", result);
        diff(_outputDataFileTemplate, other._outputDataFileTemplate, "Output Data File Template", result);
        diff(_outputDataLSIDTemplate, other._outputDataLSIDTemplate, "Output Data LSID Template", result);
        diff(_outputDataNameTemplate, other._outputDataNameTemplate, "Output Data Name Template", result);
        diff(_outputDataPerInstance, other._outputDataPerInstance, "Output Data Per Instance", result);
        diff(_outputDataType, other._outputDataType, "Output Data Type", result);
        diff(_outputMaterialLSIDTemplate, other._outputMaterialLSIDTemplate, "Output Material LSID Template", result);
        diff(_outputMaterialNameTemplate, other._outputMaterialNameTemplate, "Output Material Name Template", result);
        diff(_outputMaterialPerInstance, other._outputMaterialPerInstance, "Output Material Per Instance", result);
        diff(_outputMaterialType, other._outputMaterialType, "Output Material Type", result);
        diff(_protocolDescription, other._protocolDescription, "Protocol Description", result);
        diff(_software, other._software, "Software", result);
        diff(getName(), other.getName(), "Name", result);
        diff(getContainer(), other.getContainer(), "Container", result);
        diff(_status, other.getStatus(), "Status", result);

        // Diff the protocol parameters
        Map<String, ProtocolParameter> thisParams = retrieveProtocolParameters();
        Map<String, ProtocolParameter> otherParams = other.retrieveProtocolParameters();
        if (!diff(thisParams.keySet(), otherParams.keySet(), "Set of ProtocolParameters", result))
        {
            for(ProtocolParameter thisParam : thisParams.values())
            {
                ProtocolParameter otherParam = otherParams.get(thisParam.getOntologyEntryURI());
                diff(thisParam.getName(), otherParam.getName(), "ProtocolParameter " + thisParam.getOntologyEntryURI() + " name", result);
                diff(thisParam.getValueType(), otherParam.getValueType(), "ProtocolParameter " + thisParam.getOntologyEntryURI() + " type", result);
                // As XAR text, since a XAR's values are trimmed and its dates have no milliseconds
                String thisValue = StringUtils.trim(thisParam.getXmlBeanValue());
                // XarExporter rewrites LSID values, so they never match the original
                if (thisValue == null || !thisValue.startsWith("urn:lsid:"))
                    diff(thisValue, StringUtils.trim(otherParam.getXmlBeanValue()), "ProtocolParameter " + thisParam.getOntologyEntryURI() + " value", result);
            }
        }

        Map<String, ObjectProperty> thisProps = retrieveObjectProperties();
        Map<String, ObjectProperty> otherProps = other.retrieveObjectProperties();
        diffProperties(thisProps, otherProps, getLSID(), result, lsidIgnorePatterns);

        return result;
    }

    private void diffProperties(Map<String, ObjectProperty> thisProps, Map<String, ObjectProperty> otherProps, String uri, List<Difference> result, @Nullable Pair<Pattern, Pattern> lsidIgnorePatterns)
    {
        Set<String> thisKeys = thisProps.keySet();
        Set<String> otherKeys = otherProps.keySet();
        Map<String, String> thisKeysMap = new HashMap<>(); // full lsid, cleaned lsid
        Map<String, String> otherKeysMap = new HashMap<>(); // cleaned lsid, full lsid
        if (lsidIgnorePatterns != null) // on folder/assay import, ${XarJobId} is added to lsid, which might result in lsid differences in protocols
        {
            for (String thisKey : thisKeys)
            {
                thisKeysMap.put(thisKey, lsidIgnorePatterns.first.matcher(thisKey).replaceAll(""));
            }
            for (String otherKey : otherKeys)
            {
                otherKeysMap.put(lsidIgnorePatterns.second.matcher(otherKey).replaceAll(""), otherKey);
            }
            thisKeys = new HashSet<>(thisKeysMap.values());
            otherKeys = otherKeysMap.keySet();
        }
        if (!diff(thisKeys, otherKeys, "Properties for " + uri, result))
        {
            for (String propertyURI : thisProps.keySet())
            {
                ObjectProperty thisProp = thisProps.get(propertyURI);
                String otherURI = propertyURI;
                if (lsidIgnorePatterns != null)
                {
                    String uriKey = thisKeysMap.get(propertyURI);
                    otherURI = otherKeysMap.get(uriKey);
                }
                ObjectProperty otherProp = otherProps.get(otherURI);
                diff(thisProp.getPropertyType(), otherProp.getPropertyType(), "Properties type for " + thisProp.getPropertyURI() + " of " + uri, result);

                if (thisProp.getPropertyType() == PropertyType.RESOURCE)
                {
                    Map<String, ObjectProperty> thisChildren = thisProp.retrieveChildProperties();
                    Map<String, ObjectProperty> otherChildren = otherProp.retrieveChildProperties();
                    diffProperties(thisChildren, otherChildren, thisProp.getStringValue(), result, lsidIgnorePatterns);
                }
                else
                {
                    diff(thisProp.getDateTimeValue(), otherProp.getDateTimeValue(), "DateTime value for '" + thisProp.getPropertyURI() + "' of '" + uri + "'", result);
                    diff(thisProp.getFloatValue(), otherProp.getFloatValue(), "Float value for property ;" + thisProp.getPropertyURI() + "' of '" + uri + "'", result);
                    String thisValue = thisProp.getStringValue();
                    String otherValue = otherProp.getStringValue();
                    if (lsidIgnorePatterns != null)
                    {
                        // An LSID value, such as a plate template's, is resolved to the importing folder rather than the design's
                        thisValue = removeLsidFolderId(thisValue);
                        otherValue = removeLsidFolderId(otherValue);
                    }
                    if (lsidIgnorePatterns == null || !propertyURI.equals(thisProp.getStringValue()))
                        diff(thisValue, otherValue, "String value for property '" + thisProp.getPropertyURI() + "' of '" + uri + "'", result);
//                    diff(thisProp.getTextValue(), otherProp.getTextValue(), "Text value for " + thisProp.getPropertyURI() + " of " + uri, result);
                }
            }
        }

    }

    private static @Nullable String removeLsidFolderId(@Nullable String value)
    {
        return value == null ? null : LSID_FOLDER_ID_PATTERN.matcher(value).replaceFirst("$1");
    }

    public Map<String, ObjectProperty> retrieveObjectProperties()
    {
        if (_objectProperties == null)
        {
            _objectProperties = Collections.unmodifiableMap(OntologyManager.getPropertyObjects(getContainer(), getLSID()));
        }
        return _objectProperties;
    }

    public void storeObjectProperties(Map<String, ObjectProperty> props)
    {
        if (props == null)
        {
            _objectProperties = null;
        }
        else
        {
            Map<String, ObjectProperty> newParams = new HashMap<>(props);
            _objectProperties = Collections.unmodifiableMap(newParams);
        }
    }

    public void storeProtocolParameters(Collection<ProtocolParameter> protocolParameters)
    {
        Map<String, ProtocolParameter> newParams = new HashMap<>();
        for (ProtocolParameter param : protocolParameters)
        {
            newParams.put(param.getOntologyEntryURI(), param);
        }
        _protocolParameters = Collections.unmodifiableMap(newParams);
    }

    public Map<String, ProtocolParameter> retrieveProtocolParameters()
    {
        if (_protocolParameters == null)
        {
            _protocolParameters = Collections.unmodifiableMap(ExperimentServiceImpl.get().getProtocolParameters(getRowId()));
        }
        return _protocolParameters;
    }

    public void storeProtocolInputs(Collection<? extends ExpProtocolInput> protocolInputs)
    {
        if (protocolInputs == null)
        {
            _protocolInputs = null;
        }
        else
        {
            List<ExpProtocolInputImpl> inputs = protocolInputs.stream().filter(i -> i instanceof ExpProtocolInputImpl).map(i -> (ExpProtocolInputImpl) i).collect(Collectors.toList());
            _protocolInputs = Collections.unmodifiableList(inputs);
        }
    }

    public List<? extends ExpProtocolInputImpl> retrieveProtocolInputs()
    {
        if (_protocolInputs == null)
        {
            _protocolInputs = Collections.unmodifiableList(ExperimentServiceImpl.get().getProtocolInputs(getRowId()));
        }
        return _protocolInputs;
    }

    @Override
    public @Nullable ExpProtocolImpl getExpObject()
    {
        return new ExpProtocolImpl(this);
    }
}
