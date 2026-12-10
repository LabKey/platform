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
package org.labkey.api.exp.property;

import org.apache.commons.beanutils.BeanUtils;
import org.apache.commons.beanutils.ConvertUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.assay.AbstractAssayProvider;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.collections.CaseInsensitiveLinkedHashMap;
import org.labkey.api.collections.IntHashMap;
import org.labkey.api.collections.LongHashMap;
import org.labkey.api.data.BatchSize;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.ColumnRenderPropertiesImpl;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.ConditionalFormat;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.ContainerService;
import org.labkey.api.data.DatabaseIdentifier;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.NameGenerator;
import org.labkey.api.data.PHI;
import org.labkey.api.data.PropertyStorageSpec;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SchemaTableInfo;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableInfo.IndexDefinition;
import org.labkey.api.data.TableSelector;
import org.labkey.api.defaults.DefaultValueService;
import org.labkey.api.exp.ChangePropertyDescriptorException;
import org.labkey.api.exp.DomainDescriptor;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.LsidManager;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.PropertyDescriptor;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.TemplateInfo;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.SampleTypeDomainKind;
import org.labkey.api.exp.api.StorageProvisioner;
import org.labkey.api.exp.query.ExpSchema;
import org.labkey.api.gwt.client.AuditBehaviorType;
import org.labkey.api.gwt.client.DefaultScaleType;
import org.labkey.api.gwt.client.FacetingBehaviorType;
import org.labkey.api.gwt.client.LockedPropertyType;
import org.labkey.api.gwt.client.model.GWTConditionalFormat;
import org.labkey.api.gwt.client.model.GWTDomain;
import org.labkey.api.gwt.client.model.GWTIndex;
import org.labkey.api.gwt.client.model.GWTPropertyDescriptor;
import org.labkey.api.gwt.client.model.GWTPropertyValidator;
import org.labkey.api.gwt.client.model.PropertyValidatorType;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.DefaultSchema;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.PropertyValidationError;
import org.labkey.api.query.QueryException;
import org.labkey.api.query.QuerySchema;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.SchemaKey;
import org.labkey.api.query.SimpleValidationError;
import org.labkey.api.query.UserSchema;
import org.labkey.api.query.ValidationException;
import org.labkey.api.security.User;
import org.labkey.api.usageMetrics.ExperimentMetricArea;
import org.labkey.api.usageMetrics.SimpleMetricsService;
import org.labkey.api.util.DateUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JdbcUtil;
import org.labkey.api.util.JsonUtil;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.StringExpression;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.TestContext;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.data.xml.ColumnType;
import org.labkey.data.xml.ConditionalFormatType;
import org.labkey.data.xml.TableType;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.labkey.api.data.BatchSize.Kind.ROWS;
import static org.labkey.api.data.ColumnRenderPropertiesImpl.TEXT_CHOICE_CONCEPT_URI;
import static org.labkey.api.dataiterator.DetailedAuditLogDataIterator.AuditConfigs.AuditBehavior;
import static org.labkey.api.exp.PropertyType.CALCULATED_CONCEPT_URI;
import static org.labkey.api.util.StringExpressionFactory.SUBSTITUTION_EXP_PATTERN;

public class DomainUtil
{
    private static final Logger LOG = LogManager.getLogger(DomainUtil.class);
    public static final String ILLEGAL_DOMAIN_NAME_CHARSET = "<>[]{};,`\"~!@#$%^*=|?\\";
    public static final Set<String> ILLEGAL_PROPERTY_NAMES = Set.of("*"); // Issue 53416

    /** The field-naming rules enforced by {@link #validateProperties}, named so callers can tally them. GH Issue 1589. */
    public enum FieldNameRule
    {
        starName,
        substitutionToken,
        newlineInName,
        reservedPrefix,
        reservedName,
        namingPatternConflict,
        duplicateName,
        duplicateImportAlias,
        importAliasVsFieldName,
        importAliasVsReservedName,
        duplicateLabel,
        labelVsFieldName,
        labelVsImportAlias,
        labelVsReservedName,
        labelVsSystemField
    }

    // GH Issue 1783: Sample Types surface this column as "Folder", leaving "Container" claimed only by a system import alias, so a field labeled "Container" outranks it and is overwritten with the row's container.
    public static final Set<String> SYSTEM_FIELD_NAMES = Collections.unmodifiableSet(getNamesAndLabels(List.of("Container")));

    private DomainUtil()
    {
    }

    public static String getFormattedDefaultValue(User user, DomainProperty property, Object defaultValue)
    {
        return getFormattedDefaultValue(user, property, defaultValue, false);
    }

    public static String getFormattedDefaultValue(User user, DomainProperty property, Object defaultValue, boolean validateOnly)
    {
        if (defaultValue == null || (defaultValue instanceof String && StringUtils.isBlank((String)defaultValue)))
            return "[none]";
        if (defaultValue instanceof Date defaultDate)
        {
            if (property.getFormat() != null)
                return DateUtil.formatDateTime(defaultDate, property.getFormat());
            else
                return DateUtil.formatDate(property.getContainer(), defaultDate);
        }
        else if (AbstractAssayProvider.PARTICIPANT_VISIT_RESOLVER_PROPERTY_NAME.equalsIgnoreCase(property.getName()))
        {
            // ParticipantVisitResolver default value may be stored as a simple string, or it may be JSON encoded. If JSON encoded, it may have
            // addition nested properties containing ThawList list settings.
            try
            {
                Map<String, String> decodedVals = JsonUtil.DEFAULT_MAPPER.readValue(defaultValue.toString(), Map.class);
                String stringValue = decodedVals.get("stringValue");
                if (stringValue != null)
                    return stringValue;
                // Fall through below to return defaultValue.toString();
            }
            catch (Exception e)
            {
                LOG.debug("Failed to parse JSON for default value. It may predate JSON encoding for thaw list.", e);
                // And then fall through below to return defaultValue.toString();
            }
        }
        else if (property.getLookup() != null)
        {
            Container lookupContainer = property.getLookup().getContainer();
            if (lookupContainer == null)
                lookupContainer = property.getContainer();
            UserSchema schema = QueryService.get().getUserSchema(user, lookupContainer, property.getLookup().getSchemaKey());
            if (schema != null)
            {
                TableInfo table = schema.getTable(property.getLookup().getQueryName());
                if (table != null)
                {
                    List<String> pks = table.getPkColumnNames();
                    String pkCol = pks.get(0);
                    if ((pkCol.equalsIgnoreCase("container") || pkCol.equalsIgnoreCase("containerid")) && pks.size() == 2)
                        pkCol = pks.get(1);
                    if (pkCol != null)
                    {
                        ColumnInfo pkColumnInfo = table.getColumn(pkCol);
                        if (!pkColumnInfo.getClass().equals(defaultValue.getClass()))
                            defaultValue = pkColumnInfo.convert(defaultValue.toString());

                        if (!validateOnly)
                        {
                            SimpleFilter filter = new SimpleFilter(FieldKey.fromParts(pkCol), defaultValue);
                            Object value = new TableSelector(table, Collections.singleton(table.getTitleColumn()), filter, null).getObject(Object.class);

                            if (value != null)
                                return value.toString();
                        }
                    }
                }
            }
        }
        return defaultValue.toString();
    }

    @Nullable
    private static QuerySchema resolveLookupSchema(User user, Container c, GWTPropertyDescriptor p, Map<Container, DefaultSchema> defaultSchemaMap)
    {
        Container lookupContainer = p.getLookupContainer() == null ? c : ContainerService.get().getForPath(p.getLookupContainer());

        if (null == lookupContainer)
            return null;

        // Saving default schema for use again if there are multiple lookups from the same schema
        DefaultSchema defaultSchema = defaultSchemaMap.computeIfAbsent(lookupContainer, lc -> DefaultSchema.get(user, lc));

        return DefaultSchema.resolve(defaultSchema, SchemaKey.fromString(p.getLookupSchema()));
    }

    private static boolean isSameScope(QuerySchema schema, DbScope scope)
    {
        return null == schema.getDbSchema() || schema.getDbSchema().getScope() == scope;
    }

    private static boolean isValidPdLookup(User user, Container c, GWTPropertyDescriptor p, Map<Container, DefaultSchema> defaultSchemaMap, DbScope domainScope)
    {
        QuerySchema schema = resolveLookupSchema(user, c, p, defaultSchemaMap);

        if (null == schema || !isSameScope(schema, domainScope))
            return false;

        // Only checking names here to avoid creating tableinfo each time. Avoids potential infinite loop.
        CaseInsensitiveHashSet tableNames;
        if (schema instanceof UserSchema us)
        {
            // Issue 49511: Valid lookups for custom queries
            tableNames = new CaseInsensitiveHashSet(us.getTableAndQueryNames(true));
        }
        else
        {
            tableNames = new CaseInsensitiveHashSet(schema.getTableNames());
        }

        return tableNames.contains(p.getLookupQuery());
    }

    @Nullable
    public static GWTDomain<GWTPropertyDescriptor> getDomainDescriptor(User user, String typeURI, Container domainContainer, boolean skipPKCol /*skip querying for tableInfo for sample type and dataclass name previews*/)
    {
        DomainDescriptor dd = OntologyManager.getDomainDescriptor(typeURI, domainContainer);
        if (null == dd)
            return null;

        Domain domain = PropertyService.get().getDomain(dd.getDomainId());
        if (domain == null)
            return null;

        return getDomainDescriptor(domainContainer, user, domain, skipPKCol);
    }

    @Nullable
    public static GWTDomain<GWTPropertyDescriptor> getDomainDescriptor(User user, String typeURI, Container domainContainer)
    {
        return getDomainDescriptor(user, typeURI, domainContainer, false);
    }

    @NotNull
    public static GWTDomain<GWTPropertyDescriptor> getDomainDescriptor(User user, @NotNull Domain domain)
    {
        return getDomainDescriptor(domain.getContainer(), user, domain);
    }

    @NotNull
    public static GWTDomain<GWTPropertyDescriptor> getDomainDescriptor(Container container, User user, @NotNull Domain domain)
    {
        return getDomainDescriptor(container, user, domain, false);
    }

    @NotNull
    public static GWTDomain<GWTPropertyDescriptor> getDomainDescriptor(Container container, User user, @NotNull Domain domain, boolean skipPKCols)
    {
        DomainKind<?> domainKind = domain.getDomainKind();
        if (domainKind == null)
            throw new IllegalStateException("Could not find a DomainKind for " + domain.getTypeURI());

        TableInfo tableInfo = null;
        Set<String> pkColumnNames = Collections.emptySet();
        List<GWTPropertyDescriptor> calculatedFields = Collections.emptyList();

        // FIXME: This is not a good pattern and the flag is poorly named given the side-effects. It is rather adhoc
        // what is included with this flag and can have a significant processing performance impact (which seems to be
        // why it was introduced) depending on its value.
        if (!skipPKCols)
        {
            tableInfo = domainKind.getTableInfo(user, container, domain, null);
            if (null != tableInfo)
            {
                pkColumnNames = new CaseInsensitiveHashSet(tableInfo.getPkColumns().stream().map(ColumnInfo::getColumnName).collect(Collectors.toSet()));
                calculatedFields = getCalculatedFieldsForTableInfo(tableInfo);
            }
        }

        ArrayList<GWTPropertyDescriptor> fields = new ArrayList<>();
        Map<Container, DefaultSchema> lookupDefaultSchemaMap = null;
        Map<DomainProperty, Object> defaultValues = DefaultValueService.get().getDefaultValues(container, domain);
        CaseInsensitiveHashSet mandatoryProperties = new CaseInsensitiveHashSet(domainKind.getMandatoryPropertyNames(domain));

        for (DomainProperty prop : domain.getProperties())
        {
            GWTPropertyDescriptor field = getPropertyDescriptor(prop);

            Object defaultValue = defaultValues.get(prop);
            String formattedDefaultValue = getFormattedDefaultValue(user, prop, defaultValue);
            field.setDefaultDisplayValue(formattedDefaultValue);
            field.setDefaultValue(ConvertUtils.convert(defaultValue));

            // Set valid lookup flag for display in UI
            if (prop.getLookup() != null)
            {
                if (null == lookupDefaultSchemaMap)
                    lookupDefaultSchemaMap = new HashMap<>();

                field.setLookupIsValid(isValidPdLookup(user, container, field, lookupDefaultSchemaMap, getDomainScope(domainKind)));
            }

            //set property as PK
            if (pkColumnNames.contains(field.getName()))
            {
                field.setIsPrimaryKey(true);
            }

            //partially lock mandatory properties (ex. for issues, specimen domains)
            if (mandatoryProperties.contains(field.getName()))
            {
                field.setLockType(LockedPropertyType.PartiallyLocked.name());
            }

            //fully lock shared columns or columns not in the same container (ex. for dataset domain)
            if (!field.getContainer().equalsIgnoreCase(container.getId()))
            {
                field.setLockType(LockedPropertyType.FullyLocked.name());
            }

            fields.add(field);
        }

        // add calculated columns to the list of properties
        fields.addAll(calculatedFields);

        GWTDomain<GWTPropertyDescriptor> gwtDomain = getDomain(domain);
        gwtDomain.setFields(fields);

        // Handle reserved property names
        Set<String> reservedProperties = domainKind.getReservedPropertyNames(domain, user);
        gwtDomain.setReservedFieldNames(new CaseInsensitiveHashSet(reservedProperties));
        gwtDomain.setReservedFieldNamePrefixes(domainKind.getReservedPropertyNamePrefixes());
        gwtDomain.setMandatoryFieldNames(mandatoryProperties);
        gwtDomain.setExcludeFromExportFieldNames(new CaseInsensitiveHashSet(domainKind.getAdditionalProtectedPropertyNames(domain)));
        gwtDomain.setProvisioned(domain.isProvisioned());
        gwtDomain.setDefaultValueOptions(domainKind.getDefaultValueOptions(domain), domainKind.getDefaultDefaultType(domain));

        gwtDomain.setSchemaName(domainKind.getMetaDataSchemaName());
        gwtDomain.setQueryName(domainKind.getMetaDataTableName());
        gwtDomain.setDomainKindName(domainKind.getKindName());
        if (null != domain.getTemplateInfo())
        {
            TemplateInfo t = domain.getTemplateInfo();
            gwtDomain.setTemplateDescription(t.getModuleName() + ": " + t.getTemplateGroupName() + "#" + t.getTableName());
        }

        // if not set via domain kind, provide the public schemaName and queryName for the domain
        if (gwtDomain.getSchemaName() == null && gwtDomain.getQueryName() == null && tableInfo != null)
        {
            gwtDomain.setSchemaName(tableInfo.getPublicSchemaName());
            gwtDomain.setQueryName(tableInfo.getPublicName());
        }

        gwtDomain.setDisabledSystemFields(domain.getDisabledSystemFields());

        if (domainKind.allowUniqueConstraintProperties())
        {
            SchemaTableInfo schemaTableInfo = StorageProvisioner.get().getSchemaTableInfo(domain);
            List<IndexDefinition> allIndices = schemaTableInfo.getAllIndices();
            if (!allIndices.isEmpty())
            {
                List<GWTIndex> indices = allIndices.stream()
                    .filter(index -> !index.indexType().equals(TableInfo.IndexType.Primary))
                    .map(index -> new GWTIndex(index.columns().stream().map(ColumnInfo::getColumnName).toList(), index.indexType().isUnique()))
                    .toList();

                gwtDomain.setIndices(indices);
            }
        }

        return gwtDomain;
    }

    // get calculated fields (i.e. those with value expressions) for a tableInfo from the related XML metadata
    private static @NotNull List<GWTPropertyDescriptor> getCalculatedFieldsForTableInfo(@NotNull TableInfo tableInfo)
    {
        ArrayList<QueryException> errors = new ArrayList<>();
        Collection<TableType> metadata = QueryService.get().findMetadataOverride(tableInfo.getUserSchema(), tableInfo.getName(), false, false, errors, null);
        if (metadata == null)
            return Collections.emptyList();

        // use the last metadata in the collection since module based metadata is added first and DB based metadata is added last
        TableType xmlTable = metadata.stream().reduce((first, second) -> second).orElse(null);

        if (xmlTable != null && xmlTable.isSetColumns())
        {
            List<GWTPropertyDescriptor> calculatedFields = new ArrayList<>();
            for (ColumnType col : xmlTable.getColumns().getColumnArray())
            {
                if (col.getValueExpression() != null)
                {
                    GWTPropertyDescriptor propDesc = getPropertyDescriptor(col);
                    propDesc.setConceptURI(CALCULATED_CONCEPT_URI);

                    ColumnInfo colInfo = tableInfo.getColumn(propDesc.getName());
                    if (colInfo != null)
                    {
                        PropertyType type = PropertyType.getFromJdbcType(colInfo.getJdbcType(), false);
                        if (type != null) // Issue 51204
                            propDesc.setRangeURI(type.getTypeUri());
                    }

                    calculatedFields.add(propDesc);
                }
            }

            return calculatedFields;
        }

        return Collections.emptyList();
    }

    public static List<FieldKey> getCalculatedFieldsForDefaultView(@NotNull TableInfo tableInfo)
    {
        List<FieldKey> calculatedFieldKeys = new ArrayList<>();
        for (GWTPropertyDescriptor calculatedField : DomainUtil.getCalculatedFieldsForTableInfo(tableInfo))
        {
            if (!calculatedField.isHidden())
                calculatedFieldKeys.add(FieldKey.fromParts(calculatedField.getName()));
        }
        return calculatedFieldKeys;
    }

    public static boolean allowMultiChoice(DomainKind<?> kind)
    {
        return kind.allowMultiChoiceProperties();
    }

    private static GWTDomain<GWTPropertyDescriptor> getDomain(Domain dd)
    {
        GWTDomain<GWTPropertyDescriptor> gwtDomain = new GWTDomain<>();

        gwtDomain.set_Ts(JdbcUtil.rowVersionToString(dd.get_Ts()));
        gwtDomain.setDomainId(dd.getTypeId());
        gwtDomain.setDomainURI(dd.getTypeURI());
        gwtDomain.setName(dd.getName());
        gwtDomain.setDescription(dd.getDescription());
        gwtDomain.setContainer(dd.getContainer().getId());
        gwtDomain.setProvisioned(dd.isProvisioned());
        gwtDomain.setDisabledSystemFields(dd.getDisabledSystemFields());
        DomainKind<?> kind = dd.getDomainKind();
        if (kind != null)
        {
            gwtDomain.setAllowAttachmentProperties(kind.allowAttachmentProperties());
            gwtDomain.setAllowFileLinkProperties(kind.allowFileLinkProperties());
            gwtDomain.setAllowTextChoiceProperties(kind.allowTextChoiceProperties());
            gwtDomain.setAllowTextChoiceValueRenames(kind.allowTextChoiceValueRenames());
            gwtDomain.setAllowMultiChoiceProperties(allowMultiChoice(kind));
            gwtDomain.setAllowSampleSubjectProperties(kind.allowSampleSubjectProperties());
            gwtDomain.setAllowTimepointProperties(kind.allowTimepointProperties());
            gwtDomain.setAllowUniqueConstraintProperties(kind.allowUniqueConstraintProperties());
            gwtDomain.setAllowCalculatedFields(kind.allowCalculatedFields());
            gwtDomain.setShowDefaultValueSettings(kind.showDefaultValueSettings());
            gwtDomain.setInstructions(kind.getDomainEditorInstructions());
            gwtDomain.setSupportsPhiLevel(kind.supportsPhiLevel());
        }
        return gwtDomain;
    }

    public static GWTDomain<GWTPropertyDescriptor> getTemplateDomainForDomainKind(DomainKind<?> kind)
    {
        GWTDomain<GWTPropertyDescriptor> gwtDomain = new GWTDomain<>();
        gwtDomain.setDomainKindName(kind.getKindName());
        gwtDomain.setAllowAttachmentProperties(kind.allowAttachmentProperties());
        gwtDomain.setAllowFileLinkProperties(kind.allowFileLinkProperties());
        gwtDomain.setAllowTextChoiceProperties(kind.allowTextChoiceProperties());
        gwtDomain.setAllowTextChoiceValueRenames(kind.allowTextChoiceValueRenames());
        gwtDomain.setAllowMultiChoiceProperties(allowMultiChoice(kind));
        gwtDomain.setAllowSampleSubjectProperties(kind.allowSampleSubjectProperties());
        gwtDomain.setAllowTimepointProperties(kind.allowTimepointProperties());
        gwtDomain.setShowDefaultValueSettings(kind.showDefaultValueSettings());
        gwtDomain.setAllowUniqueConstraintProperties(kind.allowUniqueConstraintProperties());
        gwtDomain.setAllowCalculatedFields(kind.allowCalculatedFields());
        gwtDomain.setInstructions(kind.getDomainEditorInstructions());
        gwtDomain.setDefaultValueOptions(kind.getDefaultValueOptions(null), kind.getDefaultDefaultType(null));
        return gwtDomain;
    }

    public static GWTPropertyDescriptor getPropertyDescriptor(DomainProperty prop)
    {
        return getPropertyDescriptor(prop, false);
    }

    public static GWTPropertyDescriptor getPropertyDescriptor(PropertyDescriptor prop)
    {
        return getPropertyDescriptor(prop, false);
    }

    public static GWTPropertyDescriptor getPropertyDescriptor(DomainProperty prop, boolean copy)
    {
        return getPropertyDescriptor(prop.getPropertyDescriptor(), copy);
    }

    public static GWTPropertyDescriptor getPropertyDescriptor(PropertyDescriptor prop, boolean copy)
    {
        GWTPropertyDescriptor gwtProp = new GWTPropertyDescriptor();

        if (!copy)
        {
            gwtProp.setPropertyId(prop.getPropertyId());
            gwtProp.setPropertyURI(prop.getPropertyURI());
        }
        gwtProp.setDescription(prop.getDescription());
        gwtProp.setFormat(prop.getFormat());
        gwtProp.setLabel(prop.getLabel());
        gwtProp.setConceptURI(prop.getConceptURI());
        gwtProp.setName(prop.getName());
        gwtProp.setContainer(prop.getContainer().getId());
        gwtProp.setRangeURI(prop.getPropertyType() != null ? prop.getPropertyType().getTypeUri() : prop.getRangeURI());
        gwtProp.setRequired(prop.isRequired());
        gwtProp.setHidden(prop.isHidden());
        gwtProp.setShownInInsertView(prop.isShownInInsertView());
        gwtProp.setShownInUpdateView(prop.isShownInUpdateView());
        gwtProp.setShownInDetailsView(prop.isShownInDetailsView());
        gwtProp.setDimension(prop.isDimension());
        gwtProp.setMeasure(prop.isMeasure());
        gwtProp.setRecommendedVariable(prop.isRecommendedVariable());
        gwtProp.setDefaultScale(prop.getDefaultScale().name());
        gwtProp.setMvEnabled(prop.isMvEnabled());
        gwtProp.setFacetingBehaviorType(prop.getFacetingBehaviorType().name());
        gwtProp.setPHI(prop.getPHI().name());
        gwtProp.setExcludeFromShifting(prop.isExcludeFromShifting());
        gwtProp.setDefaultValueType(prop.getDefaultValueTypeEnum());
        gwtProp.setImportAliases(prop.getImportAliases());
        StringExpression url = prop.getURL();
        gwtProp.setURL(url == null ? null : url.toString());
        gwtProp.setURLTarget(prop.getURLTarget());
        gwtProp.setScale(prop.getScale());
        gwtProp.setRedactedText(prop.getRedactedText());
        gwtProp.setPrincipalConceptCode(prop.getPrincipalConceptCode());
        gwtProp.setSourceOntology(prop.getSourceOntology());
        gwtProp.setConceptSubtree(prop.getConceptSubtree());
        gwtProp.setConceptImportColumn(prop.getConceptImportColumn());
        gwtProp.setConceptLabelColumn(prop.getConceptLabelColumn());
        gwtProp.setDerivationDataScope(prop.getDerivationDataScope());
        gwtProp.setScannable(prop.isScannable());

        List<GWTPropertyValidator> validators = new ArrayList<>();
        for (PropertyValidatorDef pv : prop.getValidators())
        {
            GWTPropertyValidator gpv = new GWTPropertyValidator();
            Lsid lsid = new Lsid(pv.getTypeURI());

            if (!copy)
                gpv.setRowId(pv.getRowId());
            gpv.setName(pv.getName());
            gpv.setDescription(pv.getDescription());
            gpv.setExpression(pv.getExpressionValue());
            gpv.setType(PropertyValidatorType.getType(lsid.getObjectId()));
            gpv.setErrorMessage(pv.getErrorMessage());

            Map<String, String> properties = new HashMap<>(pv.getProperties());
            // add in the TextChoice validValues here so that the client side code doesn't have to do the same
            // parsing of the validator expression (i.e., sorting, trimming, removing duplicates, etc.)
            if (PropertyValidatorType.TextChoice.equals(gpv.getType()))
            {
                List<String> validValues = PropertyService.get().getTextChoiceValidatorOptions(pv);
                properties.put("validValues", PageFlowUtil.joinValuesToString(validValues, '|'));
            }
            gpv.setProperties(properties);

            validators.add(gpv);
        }
        gwtProp.setPropertyValidators(validators);

        List<GWTConditionalFormat> formats = new ArrayList<>();
        for (ConditionalFormat format : prop.getConditionalFormats())
        {
            formats.add(new GWTConditionalFormat(format));
        }
        gwtProp.setConditionalFormats(formats);

        if (prop.getLookup() != null)
        {
            gwtProp.setLookupContainer(prop.getLookup().getContainer() == null ? null : prop.getLookup().getContainer().getPath());
            gwtProp.setLookupQuery(prop.getLookup().getQueryName());
            var key = prop.getLookup().getSchemaKey();
            if (null != key)
               gwtProp.setLookupSchema(key.toString());
        }
        return gwtProp;
    }

    public static GWTPropertyDescriptor getPropertyDescriptor(ColumnType columnXml)
    {
        GWTPropertyDescriptor gwtProp = new GWTPropertyDescriptor();
        gwtProp.setName(columnXml.getColumnName());

        if (columnXml.isSetColumnTitle())
            gwtProp.setLabel(columnXml.getColumnTitle());
        if (columnXml.isSetPropertyURI())
            gwtProp.setPropertyURI(columnXml.getPropertyURI());
        if (columnXml.isSetRangeURI())
        {
            PropertyType pt = PropertyType.getFromURI(columnXml.getRangeURI(),null,null);
            if (null != pt)
                gwtProp.setRangeURI(pt.getTypeUri());
            else
                gwtProp.setRangeURI(columnXml.getRangeURI());
        }
        if (columnXml.isSetIsHidden())
            gwtProp.setHidden(columnXml.getIsHidden());
        if (columnXml.isSetFk())
        {
            gwtProp.setLookupContainer(columnXml.getFk().getFkFolderPath());
            gwtProp.setLookupSchema(columnXml.getFk().getFkDbSchema());
            gwtProp.setLookupQuery(columnXml.getFk().getFkTable());
        }

        // issue 25278: don't allow conceptURI lookups for attachment columns
        if (columnXml.isSetConceptURI() && !PropertyType.ATTACHMENT.getTypeUri().equals(gwtProp.getRangeURI()))
            gwtProp.setConceptURI(columnXml.getConceptURI());

        // Display properties
        if (columnXml.isSetDescription())
            gwtProp.setDescription(columnXml.getDescription());
        // TODO: Include null value behavior
        if (columnXml.isSetUrl())
            gwtProp.setURL(columnXml.getUrl().getStringValue());
        if (columnXml.isSetUrlTarget())
            gwtProp.setURLTarget(columnXml.getUrlTarget());
        if (columnXml.isSetShownInInsertView())
            gwtProp.setShownInInsertView(columnXml.getShownInInsertView());
        if (columnXml.isSetShownInUpdateView())
            gwtProp.setShownInUpdateView(columnXml.getShownInUpdateView());
        if (columnXml.isSetShownInDetailsView())
            gwtProp.setShownInDetailsView(columnXml.getShownInDetailsView());

        // Format properties
        if (columnXml.isSetFormatString())
            gwtProp.setFormat(columnXml.getFormatString());
        if (columnXml.isSetConditionalFormats())
        {
            List<GWTConditionalFormat> formats = new ArrayList<>();
            for (ConditionalFormatType formatType : columnXml.getConditionalFormats().getConditionalFormatArray())
            {
                GWTConditionalFormat gwtFormat = new GWTConditionalFormat();
                gwtFormat.setBold(formatType.getBold());
                gwtFormat.setItalic(formatType.getItalics());
                gwtFormat.setStrikethrough(formatType.getStrikethrough());
                gwtFormat.setTextColor(formatType.getTextColor());
                gwtFormat.setBackgroundColor(formatType.getBackgroundColor());
                gwtFormat.setFilter(ConditionalFormat.buildFilterQueryString(formatType.getFilters())); // GitHub Issue #1056
                formats.add(gwtFormat);
            }
            gwtProp.setConditionalFormats(formats);
        }

        // Validator properties
        if (columnXml.isSetNullable())
            gwtProp.setRequired(!columnXml.getNullable());
        // TODO gwtProp.setPropertyValidators();

        // Reporting properties
        if (columnXml.isSetMeasure())
            gwtProp.setMeasure(columnXml.getMeasure());
        if (columnXml.isSetDimension())
            gwtProp.setDimension(columnXml.getDimension());
        if (columnXml.isSetRecommendedVariable())
            gwtProp.setRecommendedVariable(columnXml.getRecommendedVariable());
        if (columnXml.isSetDefaultScale())
            gwtProp.setDefaultScale(columnXml.getDefaultScale().toString());
        if (columnXml.isSetFacetingBehavior())
            gwtProp.setFacetingBehaviorType(columnXml.getFacetingBehavior().toString());

        // Advanced properties
        if (columnXml.isSetIsMvEnabled())
            gwtProp.setMvEnabled(columnXml.getIsMvEnabled());
        // TODO gwtProp.setDefaultValueType();
        if (columnXml.isSetDefaultValue())
            gwtProp.setDefaultValue(columnXml.getDefaultValue());
        if (columnXml.isSetImportAliases())
            gwtProp.setImportAliases(StringUtils.join(columnXml.getImportAliases().getImportAliasArray(), ","));
        if (columnXml.isSetProtected())  // column is removed from LabKey but need to support old archives, see spec #28920
        {
            if (columnXml.getProtected())
                gwtProp.setPHI(PHI.Limited.toString());  // always convert protected to limited PHI; may be overridden by getPhi(), though
        }
        if (columnXml.isSetPhi())
            gwtProp.setPHI(columnXml.getPhi().toString());
        if (columnXml.isSetExcludeFromShifting())
            gwtProp.setExcludeFromShifting(columnXml.getExcludeFromShifting());
        if (columnXml.isSetScale())
            gwtProp.setScale(columnXml.getScale());
        if (columnXml.isSetScannable())
            gwtProp.setScannable(columnXml.getScannable());
        if (columnXml.isSetDerivationDataScope())
            gwtProp.setDerivationDataScope(columnXml.getDerivationDataScope().toString());
        if (columnXml.isSetValueExpression())
            gwtProp.setValueExpression(columnXml.getValueExpression());

        return gwtProp;
    }

    public static Domain createDomain(DomainTemplate template, Container container, User user, @Nullable String domainName) throws ValidationException
    {
        return createDomain(template, container, user, domainName, false);
    }

    public static Domain createDomain(DomainTemplate template, Container container, User user, @Nullable String domainName, boolean forUpdate) throws ValidationException
    {
        return createDomain(template.getDomainKind(), template.getDomain(), template.getOptions(), container, user, domainName, template.getTemplateInfo(), forUpdate);
    }

    public static Domain createDomain(
        String kindName,
        GWTDomain<?> domain,
        Map<String, Object> arguments,
        Container container,
        User user,
        @Nullable String domainName,
        @Nullable TemplateInfo templateInfo,
        boolean forUpdate) throws ValidationException
    {
        // Create a copy of the GWTDomain to ensure the template's Domain is not modified
        domain = new GWTDomain<>(domain);

        DomainKind kind = PropertyService.get().getDomainKindByName(kindName);
        if (kind == null)
            throw new IllegalArgumentException("No domain kind matches name '" + kindName + "'");

        if (!kind.canCreateDefinition(user, container))
            throw new UnauthorizedException("You don't have permission to create a new domain");


        if (domainName != null)
            domain.setName(StringUtils.trimToEmpty(domainName));
        else
            domain.setName(StringUtils.trimToEmpty(domain.getName()));

        if (domain.getName() != null)
        {
            String domainNameError = validateDomainName(domain.getName(), kind.getKindName(), kind.supportsNamingPattern());
            if (!StringUtils.isEmpty(domainNameError))
                throw new IllegalArgumentException(domainNameError);
        }

        // Issue 48810: if not creating from templateInfo, validate reserved field names based on domainKind
        boolean strictFieldValidation = arguments != null ? (Boolean) arguments.getOrDefault("strictFieldValidation", true) : true;
        DomainKind<?> validateDomainKind = templateInfo == null && strictFieldValidation ? kind : null;

        ValidationException ve = DomainUtil.validateProperties(null, domain, validateDomainKind, null, user);
        validateLookupScopes(domain, null, getDomainScope(kind), container, user, ve);
        if (ve.hasErrors())
        {
            throw new ValidationException(ve);
        }

        arguments = kind.processArguments(container, user, arguments);
        Object options = JsonUtil.DEFAULT_MAPPER.convertValue(arguments, kind.getTypeClass());
        Domain created = kind.createDomain(domain, options, container, user, templateInfo, forUpdate);

        if (created == null)
            throw new RuntimeException("Failed to created domain for kind '" + kind.getKindName() + "' using domain name '" + domainName + "'");
        return created;
    }

    @NotNull
    public static ValidationException updateDomainDescriptor(GWTDomain<? extends GWTPropertyDescriptor> orig, GWTDomain<? extends GWTPropertyDescriptor> update, Container container, User user)
    {
        return updateDomainDescriptor(orig, update, container, user, false, null);
    }

    @NotNull
    public static ValidationException updateDomainDescriptor(GWTDomain<? extends GWTPropertyDescriptor> orig, GWTDomain<? extends GWTPropertyDescriptor> update, Container container, User user, boolean updateDomainName, @Nullable String auditComment)
    {
        return updateDomainDescriptor(orig, update, container, user, updateDomainName, auditComment, null, null, null);
    }

    /** @return Errors encountered during the save attempt */
    @NotNull
    public static ValidationException updateDomainDescriptor(GWTDomain<? extends GWTPropertyDescriptor> orig, GWTDomain<? extends GWTPropertyDescriptor> update, Container container, User user,
                                                             boolean updateDomainName, @Nullable String auditComment, @Nullable String auditUserComment, @Nullable Map<String, Object> oldProps, @Nullable Map<String, Object> newProps)
    {
        LOG.info("Updating domain descriptor for {}", orig.getName());
        assert orig.getDomainURI().equals(update.getDomainURI());

        // Issue 52824: when updating, remove domain descriptor from cache so others don't see a descriptor from the cache in a partially updated state
        Domain d = PropertyService.get().getDomain(container, update.getDomainURI(), true);
        if (null == d)
        {
            ValidationException validationException = new ValidationException();
            validationException.addError(new SimpleValidationError("Domain not found: " + update.getDomainURI()));
            return validationException;
        }

        var lockSchema = ExperimentService.get().getSchema();
        if (lockSchema.getScope().isTransactionActive())
            d.lockForUpdateDelete(lockSchema);

        DomainKind<?> kind = d.getDomainKind();
        ValidationException validationException = validateProperties(d, update, kind, orig, user);
        validateLookupScopes(update, orig, getDomainScope(kind), d.getContainer(), user, validationException);

        if (validationException.hasErrors())
        {
            return validationException;
        }

        if (!kind.canEditDefinition(user, d))
        {
            validationException.addError(new SimpleValidationError("Unauthorized"));
            return validationException;
        }

        if (newProps == null)
            newProps = new LinkedHashMap<>();
        if (oldProps == null)
            oldProps = new LinkedHashMap<>();

        String updatedName = update.getName();
        if (updateDomainName && !d.getName().equals(updatedName))
        {
            oldProps.put("Name", d.getName());
            newProps.put("Name", updatedName);
            updatedName = StringUtils.trimToEmpty(updatedName);
            String domainNameError = validateDomainName(updatedName, kind.getKindName(), kind.supportsNamingPattern());
            if (!StringUtils.isEmpty(domainNameError))
            {
                validationException.addError(new SimpleValidationError(domainNameError));
                return validationException;
            }
            DefaultValueService.get().clearDefaultValues(d.getContainer(), d); // default values exp.objects will be re-created
            d.setName(updatedName);
        }

        List<String> oldDisabledSystemFields = d.getDisabledSystemFields();
        if (oldDisabledSystemFields != null && !oldDisabledSystemFields.isEmpty())
            oldProps.put("DisabledSystemFields", oldDisabledSystemFields);
        List<String> disabledSystemFieldsUpdate = kind.getDisabledSystemFields(update.getDisabledSystemFields());
        if (disabledSystemFieldsUpdate != null && !disabledSystemFieldsUpdate.isEmpty())
            newProps.put("DisabledSystemFields", disabledSystemFieldsUpdate);

        d.setDisabledSystemFields(disabledSystemFieldsUpdate);

        Set<PropertyStorageSpec.Index> baseIndices = kind.getPropertyIndices(d);
        List<String> oldIndices = GWTIndex.toStringVals(orig.getIndices(), baseIndices);
        if (oldIndices != null && !oldIndices.isEmpty())
            oldProps.put("Indices", oldIndices);
        List<String> newIndices = GWTIndex.toStringVals(update.getIndices(), baseIndices);
        if (newIndices != null && !newIndices.isEmpty())
            newProps.put("Indices", newIndices);

        // NOTE that DomainImpl.save() does an optimistic concurrency check, but we still need to check here.
        // This code is diff'ing two GWTDomains and applying those changes to Domain d.  We need to make sure we're
        // applying the diff's the matching Domain version.
        String currentTs = JdbcUtil.rowVersionToString(d.get_Ts());
        if (!Strings.CI.equals(currentTs,orig.get_Ts()))
        {
            validationException.addError(new SimpleValidationError("The domain has been edited by another user, you may need to refresh and try again."));
            return validationException;
        }

        //error if mandatory field name is not the same as orig or has been removed in updated domain
        String missingMandatoryField = getMissingMandatoryField(update.getFields(), orig.getFields());
        if (StringUtils.isNotEmpty(missingMandatoryField))
        {
            validationException.addError(new SimpleValidationError("Mandatory field '" + missingMandatoryField + "' not found, it may have been removed or renamed. Unable to update domain."));
            return validationException;
        }

        // validate names
        // look for swapped names

        // first delete properties
        Set<Integer> s = new HashSet<>();
        for (GWTPropertyDescriptor pd : orig.getFields())
            s.add(pd.getPropertyId());
        for (GWTPropertyDescriptor pd : update.getFields())
        {
            s.remove(pd.getPropertyId());
        }

        //replace update's locked fields with the orig for the same propertyId regardless of what we get from client
        replaceLockedFields(getLockedFields(orig.getFields()), (List<GWTPropertyDescriptor>) update.getFields(true));

        int deletedCount = 0;
        for (int id : s)
        {
            if (id <= 0)
                continue;
            DomainProperty p = d.getProperty(id);
            if (null == p)
                continue;
            p.delete();
            deletedCount++;
        }
        // If we're deleting all fields, set flag to potentially delete all data first.
        // "All fields" is defined to be the original property-driven field count, minus any that are known to be non-deleteable through the domain editor
        // Namely, that's the List key field.
        if (deletedCount > 0 && deletedCount == (orig.getFields().size() - kind.getAdditionalProtectedProperties(d).size()))
            d.setShouldDeleteAllData(true);

        Map<DomainProperty, Object> defaultValues = new HashMap<>();
        Map<DomainProperty, List<Map<String, Object>>> textChoiceValueUpdates = new HashMap<>();

        TableInfo domainTable = null;

        // and now update properties
        for (GWTPropertyDescriptor pd : update.getFields())
        {
            if (pd.getPropertyId() <= 0)
                continue;
            GWTPropertyDescriptor old = null;
            for (GWTPropertyDescriptor t : orig.getFields())
            {
                if (t.getPropertyId() == pd.getPropertyId())
                {
                    old = t;
                    break;
                }
            }
            // UNDONE: DomainProperty does not support all PropertyDescriptor fields
            DomainProperty p = d.getProperty(pd.getPropertyId());
            if (p == null)
            {
                String errorMsg = "Column " + pd.getName() + " not found (id: " + pd.getPropertyId() + "), it was probably deleted. Please reload the designer and attempt the edit again.";
                validationException.addError(new PropertyValidationError(errorMsg, pd.getName(), pd.getPropertyId()));
                return validationException;
            }

            defaultValues.put(p, pd.getDefaultValue());

            if (old == null)
                continue;
            var textChoiceUpdates = updatePropertyValidators(p, old, pd);
            List<Map<String, Object>> propTextChoiceValueUpdates = textChoiceUpdates.first;
            List<String> deletedValues = textChoiceUpdates.second;
            if (propTextChoiceValueUpdates != null && !propTextChoiceValueUpdates.isEmpty())
            {
                if (PropertyType.MULTI_CHOICE.getTypeUri().equals(old.getRangeURI()) || PropertyType.MULTI_CHOICE.getTypeUri().equals(pd.getRangeURI()))
                {
                    // GitHub Issue 923: Renamed text choice option while converting MV to SV text choice results in bad values
                    validationException.addError(new SimpleValidationError("Text choice value updates are not supported for multi-choice field: " + p.getName()));
                    return validationException;
                }
                if (!kind.allowTextChoiceValueRenames())
                {
                    // GitHub Issue 1928
                    validationException.addError(new SimpleValidationError("Renaming in-use text choice values is not supported for this domain type: " + p.getName()));
                    return validationException;
                }
                textChoiceValueUpdates.put(p, propTextChoiceValueUpdates);
            }

            // GitHub Issue 949: Text choice value can be deleted if usage is added after loading designer
            if (!deletedValues.isEmpty())
            {
                // using ContainerFilter.EVERYTHING to account for /Shared domains
                if (domainTable == null)
                    domainTable = d.getDomainKind().getTableInfo(user, d.getContainer(), d, ContainerFilter.getUnsafeEverythingFilter());

                if (domainTable != null)
                {
                    // if was regular text choice, then we just check the property value
                    if (TEXT_CHOICE_CONCEPT_URI.equals(old.getConceptURI()))
                    {
                        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts(p.getName()), deletedValues, CompareType.IN);
                        if (new TableSelector(domainTable, filter, null).exists())
                        {
                            validationException.addError(new SimpleValidationError("One or more values cannot be removed from the text choice list because they are in use: " + StringUtils.join(deletedValues, ", ")));
                            return validationException;
                        }
                    }
                    else if (PropertyType.MULTI_CHOICE.getTypeUri().equals(old.getRangeURI()))
                    {
                        var column = domainTable.getColumn(p.getName());

                        if (column != null)
                        {
                            var dialect = domainTable.getSchema().getSqlDialect();
                            DatabaseIdentifier columnId = p.getPropertyDescriptor().getLegalSelectName(dialect);
                            SQLFragment deletedArray = SQLFragment.unsafe("CAST(? AS TEXT[])").add(deletedValues.toArray(new String[0]));
                            SQLFragment columnFrag = new SQLFragment().appendIdentifier(columnId);

                            SQLFragment sql = SQLFragment.unsafe("SELECT 1 FROM ")
                                    .append(domainTable)
                                    .unsafeAppend(" WHERE ")
                                    .append(dialect.array_some_in_array(columnFrag, deletedArray));

                            if (new SqlSelector(domainTable.getSchema().getScope(), sql).exists())
                            {
                                validationException.addError(new SimpleValidationError("One or more values cannot be removed from the multi-choice list because they are in use: " + StringUtils.join(deletedValues, ", ")));
                                return validationException;
                            }
                        }
                    }

                }

            }
            if (old.equals(pd))
                continue;

            _copyProperties(p, pd, validationException);
        }

        // Need to ensure that any new properties are given a unique PropertyURI.  See #8329
        Set<String> propertyUrisInUse = new CaseInsensitiveHashSet();

        for (GWTPropertyDescriptor pd : update.getFields())
            if (!StringUtils.isEmpty(pd.getPropertyURI()))
                propertyUrisInUse.add(pd.getPropertyURI());

        // now add properties
        for (GWTPropertyDescriptor pd : update.getFields())
        {
            addProperty(d, pd, defaultValues, propertyUrisInUse, validationException);
        }

        try
        {
            if (validationException.getErrors().isEmpty())
            {
                // Reorder the properties based on what we got from GWT
                Map<String, DomainProperty> dps = new HashMap<>();
                for (DomainProperty dp : d.getProperties())
                {
                    dps.put(dp.getPropertyURI(), dp);
                }
                int index = 0;
                for (GWTPropertyDescriptor pd : update.getFields())
                {
                    DomainProperty dp = dps.get(pd.getPropertyURI());
                    d.setPropertyIndex(dp, index++);
                }

                d.save(user, auditComment, auditUserComment, oldProps, newProps, orig.getCalculatedFields(), update.getCalculatedFields());
                // Rebucket the hash map with the real property ids
                defaultValues = new HashMap<>(defaultValues);
                try
                {
                    DefaultValueService.get().setDefaultValues(d.getContainer(), defaultValues);
                }
                catch (ExperimentException e)
                {
                    validationException.addError(new SimpleValidationError(e.getMessage() == null ? e.toString() : e.getMessage()));
                }

                // Text Choice validator updates to existing / in use values
                for (Map.Entry<DomainProperty, List<Map<String, Object>>> entry : textChoiceValueUpdates.entrySet())
                {
                    for (Map<String, Object> valueUpdate : entry.getValue())
                        updateTextChoiceValueRows(d, user, entry.getKey(), valueUpdate, validationException);
                    if (!validationException.getErrors().isEmpty())
                        return validationException;
                }
                if (!textChoiceValueUpdates.isEmpty())
                    SimpleMetricsService.get().increment(ExperimentMetricArea.TEXT_CHOICE, "renames");

                // update indices - add missing and drop those that aren't included in domain info
                if (kind.allowUniqueConstraintProperties() && update.getIndices() != null)
                {
                    d.setPropertyIndices(update.getIndices(), null);
                    StorageProvisioner.get().ensureTableIndices(d);
                }
            }
        }
        catch (IllegalStateException | ChangePropertyDescriptorException x)
        {
            validationException.addError(new SimpleValidationError(x.getMessage() == null ? x.toString() : x.getMessage()));
        }

        return validationException;
    }

    // Issue 51321: check reserved domain name: First, All
    public static @Nullable String validateReservedName(@NotNull String domainName, @NotNull String kindName)
    {
        if ("First".equalsIgnoreCase(domainName) || "All".equalsIgnoreCase(domainName))
            return kindName + " name '" + domainName + "' is a reserved name.";
        return null;
    }

    public static @Nullable String validateDomainName(@NotNull String domainName, String kindName, boolean supportsNamingPattern)
    {
        String prefix = "Invalid " + kindName + " name '" + domainName + "'. ";

        if (StringUtils.isBlank(domainName))
            return kindName + " name must not be blank.";

        char start = domainName.charAt(0);
        if (!Character.isLetterOrDigit(start))
            return prefix + kindName + " name must start with a letter or a number.";

        String legalCharacterCheck = StringUtilsLabKey.validateLegalNames(domainName, ILLEGAL_DOMAIN_NAME_CHARSET, kindName + " name");
        if (legalCharacterCheck != null)
            return prefix + legalCharacterCheck;

        if (supportsNamingPattern)
        {
            String invalidPattenError = NameGenerator.validateFieldKeyConflict(domainName);
            if (invalidPattenError != null)
                return prefix + invalidPattenError;
        }

        return null;
    }

    private static String getMissingMandatoryField(List<? extends GWTPropertyDescriptor> updatedFields,
                                                   List<? extends GWTPropertyDescriptor> origFields)
    {
        Map<String, ? extends GWTPropertyDescriptor> updatedFieldsMap = updatedFields.stream().collect(Collectors.toMap(GWTPropertyDescriptor::getName, e -> e));
        Set<String> updatedFieldNames = new CaseInsensitiveHashSet(updatedFieldsMap.keySet());

        Map<String, ? extends GWTPropertyDescriptor> origFieldsMap = origFields.stream().filter(e -> e.getLockType().equalsIgnoreCase(LockedPropertyType.PartiallyLocked.name())).collect(Collectors.toMap(GWTPropertyDescriptor::getName, e -> e));
        Set<String> origMandatoryFieldNames = new CaseInsensitiveHashSet(origFieldsMap.keySet());

        for (String mandatoryField : origMandatoryFieldNames)
        {
            if (!updatedFieldNames.contains(mandatoryField))
            {
                return mandatoryField;
            }
        }
        return null;
    }

    private static Set<GWTPropertyDescriptor> getLockedFields(List<? extends GWTPropertyDescriptor> origFields)
    {
        Set<GWTPropertyDescriptor> locked = new HashSet<>();
        for (GWTPropertyDescriptor pd : origFields)
        {
            //if a column is fully locked
            if (pd.getLockType().equalsIgnoreCase(LockedPropertyType.FullyLocked.name()))
            {
                locked.add(pd);
            }
        }
        return locked;
    }

    private static void replaceLockedFields(Set<GWTPropertyDescriptor> lockedFields, List<GWTPropertyDescriptor> updateFields)
    {
        Map<Integer, GWTPropertyDescriptor> origLockedFieldMap = getLockedPropertyIdMap(lockedFields);
        ListIterator<GWTPropertyDescriptor> updateFieldsIterator = updateFields.listIterator(); //using an iterator to avoid ConcurrentModificationException

        //replace locked field that came from the client
        while (updateFieldsIterator.hasNext())
        {
            GWTPropertyDescriptor pd = updateFieldsIterator.next();
            int propertyId = pd.getPropertyId();
            if (pd.getValueExpression() == null && origLockedFieldMap.containsKey(propertyId))
            {
                updateFieldsIterator.set(origLockedFieldMap.get(propertyId));
            }
        }
    }

    private static Map<Integer, GWTPropertyDescriptor> getLockedPropertyIdMap(Set<? extends GWTPropertyDescriptor> lockedFields)
    {
        Map<Integer, GWTPropertyDescriptor> lockedFieldMap = new IntHashMap<>();
        for (GWTPropertyDescriptor lockedField : lockedFields)
        {
            lockedFieldMap.put(lockedField.getPropertyId(), lockedField);
        }
        return lockedFieldMap;
    }

    public static DomainProperty addProperty(Domain domain, GWTPropertyDescriptor pd, Map<DomainProperty, Object> defaultValues, Set<String> propertyUrisInUse, ValidationException errors)
    {
        if (pd.getPropertyId() > 0)
            return null;

        LOG.debug("Adding property for {}", pd.getName());
        if (StringUtils.isEmpty(pd.getPropertyURI()))
        {
            String newPropertyURI = createUniquePropertyURI(domain.getTypeURI(), null, propertyUrisInUse);
            assert !propertyUrisInUse.contains(newPropertyURI) : "Attempting to assign an existing PropertyURI to a new property";
            pd.setPropertyURI(newPropertyURI);
            propertyUrisInUse.add(newPropertyURI);
        }

        // UNDONE: DomainProperty does not support all PropertyDescriptor fields
        DomainProperty p = domain.addProperty();
        LOG.debug("Property added as string property");
        defaultValues.put(p, pd.getDefaultValue());
        _copyProperties(p, pd, errors);
        LOG.debug("Properties copied from {} to {}", pd, p.getPropertyDescriptor());
        updatePropertyValidators(p, null, pd);

        return p;
    }

    public static String createUniquePropertyURI(String typeURI)
    {
        return createUniquePropertyURI(typeURI, null, new CaseInsensitiveHashSet());
    }

    public static String createUniquePropertyURI(String typeURI, @Nullable String propSuffix, Set<String> propertyUrisInUse)
    {
        // Don't use long property names in URIs as it can create strings that are longer than the DB column length when encoded (Issue 53586)
        if (propSuffix == null)
            propSuffix = String.valueOf(LsidManager.getLsidPrefixDbSeq("Property", 1).next());
        else
            propSuffix = Lsid.encodePart(propSuffix);

        String base = typeURI + "#" + propSuffix;
        String candidateURI = base;
        int i = 0;

        while (propertyUrisInUse.contains(candidateURI))
        {
            i++;
            candidateURI = base + i;
        }

        return candidateURI;
    }

    private static void _copyProperties(DomainProperty to, GWTPropertyDescriptor from, ValidationException errors)
    {
        // avoid problems with setters that depend on rangeURI being set
        to.setRangeURI(from.getRangeURI());

        try
        {
            BeanUtils.copyProperties(to, from);
        }
        catch (IllegalAccessException | InvocationTargetException e)
        {
            throw new RuntimeException(e);
        }

        if (to.getPropertyDescriptor().getPropertyType() == null)
        {
            String msg = "Unrecognized type '" + from.getRangeURI() + "' for property '" + from.getName() + "'";
            if (errors == null)
                throw new IllegalArgumentException(msg);
            errors.addError(new PropertyValidationError(msg, from.getName(), from.getPropertyId()));
            return;
        }

        if (from.getLookupQuery() != null)
        {
            String containerId = from.getLookupContainer();
            Container c = null;
            containerId = StringUtils.trimToNull(containerId);
            if (containerId != null)
            {
                if (GUID.isGUID(containerId))
                    c = ContainerManager.getForId(containerId);
                if (null == c)
                    c = ContainerManager.getForPath(containerId);
                if (c == null)
                {
                    String msg = "Lookup for "+ from.getName() + " target Container not found: " + containerId;
                    if (errors == null)
                        throw new RuntimeException(msg);
                    errors.addError(new PropertyValidationError(msg, from.getName(), from.getPropertyId()));
                }
            }
            Lookup lu = new Lookup(c, SchemaKey.fromString(from.getLookupSchema()), from.getLookupQuery());
            to.setLookup(lu);
        }
        else
        {
            to.setLookup(null);
        }

        List<ConditionalFormat> formats = new ArrayList<>();
        for (GWTConditionalFormat format : from.getConditionalFormats())
        {
            ConditionalFormat fmt = new ConditionalFormat(format);
            String msg = fmt.validateFormat(to.getPropertyDescriptor());
            if (msg != null)
            {
                if (errors == null)
                    throw new RuntimeException(msg);
                errors.addError(new PropertyValidationError(msg, from.getName(), from.getPropertyId()));
                return;
            }
            formats.add(fmt);
        }
        to.setConditionalFormats(formats);

        // If the incoming DomainProperty specifies its dimension/measure state, respect that value.  Otherwise we need
        // to infer the correct value. This is necessary for code paths like the dataset creation wizard which does not
        // (and should not, for simplicity reasons) provide the user with the option to specify dimension/measure status
        // at the time that the property descriptors are created.
        if (from.isSetDimension())
            to.setDimension(from.isDimension());
        else
            to.setDimension(ColumnRenderPropertiesImpl.inferIsDimension(from.getName(), from.getLookupQuery() != null, from.isHidden()));
        if (from.isSetMeasure())
            to.setMeasure(from.isMeasure());
        else
        {
            Type type = Type.getTypeByXsdType(from.getRangeURI());
            to.setMeasure(ColumnRenderPropertiesImpl.inferIsMeasure(from.getName(), from.getLabel(), type != null && type.isNumeric(),
                                                                false, from.getLookupQuery() != null, from.isHidden()));
        }

        if (from.isRecommendedVariable())
            to.setRecommendedVariable(from.isRecommendedVariable());

        if (from.getDefaultScale() != null)
            to.setDefaultScale(DefaultScaleType.valueOf(from.getDefaultScale()));

        if (from.getFacetingBehaviorType() != null)
        {
            FacetingBehaviorType type = FacetingBehaviorType.valueOf(from.getFacetingBehaviorType());
            to.setFacetingBehavior(type);
        }

        if (from.getPHI() != null)
        {
            PHI type = PHI.valueOf(from.getPHI());
            to.setPhi(type);
        }

        if (from.isExcludeFromShifting())
            to.setExcludeFromShifting(from.isExcludeFromShifting());

        if (from.getScale() != null)
            to.setScale(from.getScale());

        if (from.getDefaultValueType() != null)
            to.setDefaultValueType(from.getDefaultValueType().toString());

        if (from.isScannable())
            to.setScannable(from.isScannable());

        if (from.getDerivationDataScope() != null)
            to.setDerivationDataScope(from.getDerivationDataScope());
    }

    // Returns list of value updates and list of deleted values for text choice validators.  Only returns if we have an oldPd to compare to, otherwise we don't know what the deleted values are.
    private static @NotNull Pair<List<Map<String, Object>>, List<String>> updatePropertyValidators(DomainProperty dp, @Nullable GWTPropertyDescriptor oldPd, GWTPropertyDescriptor newPd)
    {
        Map<Long, GWTPropertyValidator> newProps = new LongHashMap<>();
        List<Map<String, Object>> valueUpdates = new ArrayList<>();
        List<String> deletedValues = new ArrayList<>();

        PropertyDescriptor oldPropertyDescriptor = dp.getPropertyDescriptor().clone();
        boolean hasChange = false;
        for (GWTPropertyValidator v : newPd.getPropertyValidators())
        {
            if (v.getRowId() != 0)
                newProps.put(v.getRowId(), v);
            else
            {
                Lsid lsid = DefaultValidatorKind.createValidatorURI(v.getType());
                PropertyValidatorDef pv = PropertyService.get().createValidator(lsid.toString());

                _copyValidator(pv, v);
                dp.addValidator(pv);
                hasChange = true;
            }

            if (v.getExtraProperties() != null && v.getExtraProperties().containsKey("valueUpdates"))
            {
                if (!v.getExtraProperties().get("valueUpdates").isEmpty())
                    valueUpdates.add(v.getExtraProperties().get("valueUpdates"));
            }
        }

        if (oldPd != null)
        {
            List<GWTPropertyValidator> deleted = new ArrayList<>();
            for (GWTPropertyValidator v : oldPd.getPropertyValidators())
            {
                GWTPropertyValidator prop = newProps.get(v.getRowId());
                if (v.equals(prop))
                    newProps.remove(v.getRowId());
                else if (prop == null)
                {
                    deleted.add(v);
                    hasChange = true;
                }
            }

            // update any new or changed
            for (PropertyValidatorDef pv : dp.getValidators())
            {
                var gpv = newProps.get(pv.getRowId());
                if (gpv == null)
                    continue;

                boolean hasExpressionChange = !Objects.equals(pv.getExpressionValue(), gpv.getExpression());
                if (hasExpressionChange && PropertyValidatorType.TextChoice.equals(gpv.getType()))
                {
                    List<String> oldValidValues = PropertyService.get().getTextChoiceValidatorOptions(pv);

                    List<String> newValidValues = PageFlowUtil.splitStringToValues(gpv.getExpression(), '|');
                    deletedValues = new ArrayList<>(oldValidValues);
                    deletedValues.removeAll(newValidValues);
                    // Exclude renamed oldValidValues from deletedValues — their keys in valueUpdates are the old names
                    for (Map<String, Object> update : valueUpdates)
                        deletedValues.removeAll(update.keySet());
                }
                boolean change = _copyValidator(pv, gpv);

                hasChange = hasChange || change;
            }

            // deal with removed validators
            for (GWTPropertyValidator gpv : deleted)
                dp.removeValidator(gpv.getRowId());
        }

        if (hasChange)
            dp.setOldPropertyDescriptor(oldPropertyDescriptor); // mark dirty as needed

        return Pair.of(valueUpdates, deletedValues);
    }

    private static void updateTextChoiceValueRows(Domain domain, User user, DomainProperty prop, Map<String, Object> valueUpdates, ValidationException errors)
    {
        if (domain != null && domain.getDomainKind() != null)
        {
            String propName = prop.getName();
            // GitHub Issue 1014: Text choice value update doesn't update aliquot's aliquot-specific field values
            boolean isParentOnlyField = StringUtils.isEmpty(prop.getDerivationDataScope())
                    || ExpSchema.DerivationDataScopeType.ParentOnly.name().equalsIgnoreCase(prop.getDerivationDataScope());
            // using ContainerFilter.EVERYTHING to account for /Shared domains
            TableInfo domainTable = domain.getDomainKind().getTableInfo(user, domain.getContainer(), domain, ContainerFilter.getUnsafeEverythingFilter());
            if (domainTable != null && domainTable.getUpdateService() != null)
            {
                List<ColumnInfo> columns = new ArrayList<>(domainTable.getPkColumns());
                ColumnInfo propCol = domainTable.getColumn(propName);
                if (propCol == null)
                {
                    errors.addError(new PropertyValidationError("Property column not found", propName));
                    return;
                }
                columns.add(propCol);
                ColumnInfo containerCol = domainTable.getContainerFieldKey() != null ? domainTable.getColumn(domainTable.getContainerFieldKey()) : null;
                if (containerCol != null)
                    columns.add(containerCol);

                SimpleFilter filter = new SimpleFilter(new SimpleFilter.InClause(propCol.getFieldKey(), valueUpdates.keySet()));
                // filter out aliquots for sample type domain
                if (domain.getDomainKind() instanceof SampleTypeDomainKind && isParentOnlyField)
                    filter.addCondition(FieldKey.fromParts("IsAliquot"), false);

                Map<String, TableInfo> containerTables = new HashMap<>();
                BatchValidationException batchErrors = new BatchValidationException();
                // The transaction makes the PostgreSQL driver use a cursor; the cursor's snapshot reads each row once with its original value, so a -> b, b -> c (or a swap) can't double map
                try (DbScope.Transaction transaction = domainTable.getSchema().getScope().ensureTransaction();
                     Stream<Map<String, Object>> stream = new TableSelector(domainTable, columns, filter, null).uncachedMapStream())
                {
                    int batchSize = BatchSize.get(ROWS);
                    List<Map<String, Object>> batch = new ArrayList<>(batchSize);
                    Iterator<Map<String, Object>> iter = stream.iterator();
                    long rowCount = 0;
                    while (iter.hasNext())
                    {
                        Map<String, Object> rsRow = iter.next();
                        rowCount++;
                        var valueRow = new CaseInsensitiveHashMap<>();
                        for (ColumnInfo col : columns)
                            valueRow.put(col.getName(), col.getValue(rsRow));
                        valueRow.put(propCol.getName(), valueUpdates.get((String) propCol.getValue(rsRow)));
                        batch.add(valueRow);

                        if (batch.size() == batchSize || !iter.hasNext())
                        {
                            updateTextChoiceValueBatch(domain, user, domainTable, containerCol, containerTables, batch, batchErrors);
                            if (batchErrors.hasErrors())
                                throw batchErrors;
                            batch = new ArrayList<>(batchSize);
                        }
                    }
                    transaction.commit();
                    SimpleMetricsService.get().increment(ExperimentMetricArea.TEXT_CHOICE, getTextChoiceRenameMetric(rowCount));
                }
                catch (Exception e)
                {
                    errors.addError(new PropertyValidationError(e.getMessage(), propName));
                }
            }
        }
    }

    private static String getTextChoiceRenameMetric(long rowCount)
    {
        if (rowCount == 0)
            return "rename0";
        if (rowCount <= 1_000)
            return "rename1to1000";
        if (rowCount <= 10_000)
            return "rename1001to10000";
        if (rowCount <= 100_000)
            return "rename10001to100000";
        return "renameOver100000";
    }

    private static void updateTextChoiceValueBatch(Domain domain, User user, TableInfo domainTable, @Nullable ColumnInfo containerCol, Map<String, TableInfo> containerTables,
                                                   List<Map<String, Object>> batch, BatchValidationException batchErrors) throws Exception
    {
        if (containerCol == null)
        {
            domainTable.getUpdateService().updateRows(user, domain.getContainer(), batch, batch, batchErrors, Map.of(AuditBehavior, AuditBehaviorType.DETAILED), null);
            return;
        }

        Map<String, List<Map<String, Object>>> rowsByContainer = batch.stream().collect(Collectors.groupingBy(row -> (String) row.get(containerCol.getName())));
        for (Map.Entry<String, List<Map<String, Object>>> entry : rowsByContainer.entrySet())
        {
            // GitHub Issue 924: Updating Single Text choice values errors when there are child folders
            Container dataContainer = ContainerManager.getForId(entry.getKey());
            TableInfo table = containerTables.computeIfAbsent(entry.getKey(),
                    id -> domain.getDomainKind().getTableInfo(user, dataContainer, domain, ContainerFilter.getUnsafeEverythingFilter()));
            List<Map<String, Object>> rows = entry.getValue();
            table.getUpdateService().updateRows(user, dataContainer, rows, rows, batchErrors, Map.of(AuditBehavior, AuditBehaviorType.DETAILED), null);
        }
    }

    private static boolean _copyValidator(PropertyValidatorDef pv, GWTPropertyValidator gpv)
    {
        boolean hasChange = false;
        if (pv != null && gpv != null)
        {
            hasChange = !Objects.equals(pv.getName(), gpv.getName());
            pv.setName(gpv.getName());
            hasChange = hasChange || !Objects.equals(pv.getDescription(), gpv.getDescription());
            pv.setDescription(gpv.getDescription());
            hasChange = hasChange || !Objects.equals(pv.getExpressionValue(), gpv.getExpression());
            pv.setExpressionValue(gpv.getExpression());
            hasChange = hasChange || !Objects.equals(pv.getErrorMessage(), gpv.getErrorMessage());
            pv.setErrorMessage(gpv.getErrorMessage());

            hasChange = hasChange || !Objects.equals(PageFlowUtil.toQueryString(pv.getProperties().entrySet()), PageFlowUtil.toQueryString(gpv.getProperties().entrySet()));
            for (Map.Entry<String, String> entry : gpv.getProperties().entrySet())
            {
                pv.setProperty(entry.getKey(), entry.getValue());
            }
        }

        return hasChange;
    }

    // GitHub Issue 955: limit option length to 200
    private static final int TEXT_CHOICE_MAX_VALUE_LENGTH = 200;
    // GitHub Issue 988: don't allow json array like values for text choice options
    private static final Pattern JSON_FILTER_VALUE_PATTERN = Pattern.compile("\\{json:\\s*\\[.*]}", Pattern.DOTALL);

    /**
     * Validate text choice options for a field. Returns an error message if invalid, or null if valid.
     */
    private static @Nullable String validateTextChoiceOptions(GWTPropertyDescriptor field)
    {
        for (GWTPropertyValidator validator : field.getPropertyValidators())
        {
            if (PropertyValidatorType.TextChoice.equals(validator.getType()))
            {
                String expression = validator.getExpression();
                List<String> options = PageFlowUtil.splitStringToValues(expression != null ? expression : "", '|');
                for (String option : options)
                {
                    if (option.length() > TEXT_CHOICE_MAX_VALUE_LENGTH)
                    {
                        return "Text choice value for field '" + field.getName() + "' must not exceed " + TEXT_CHOICE_MAX_VALUE_LENGTH + " characters: '" + StringUtils.abbreviate(option, 50) + "'";
                    }
                    if (JSON_FILTER_VALUE_PATTERN.matcher(option).matches())
                    {
                        return "Text choice value for field '" + field.getName() + "' must not use the reserved format '{json:[...]}': '" + StringUtils.abbreviate(option, 50) + "'";
                    }
                    // GitHub Issue 951: Multi-line values converted to text choices lose multi-line editability
                    if (StringUtils.containsAny(option, "\n\r"))
                    {
                        return "Text choice value for field '" + field.getName() + "' must not be multi-line: '" + StringUtils.abbreviate(option, 50) + "'";
                    }
                }
            }
        }
        return null;
    }

    private static String getDomainErrorMessage(@Nullable GWTDomain<?> domain, String message)
    {
        if (domain != null && domain.getName() != null)
        {
            return domain.getName() + " -- " + message;
        }

        return message;
    }

    /**
     * Validate domain property descriptors for things like duplicate names, missing names, and check against required fields.
     * @param domain The updated domain to validate
     * @return List of errors strings found during the validation
     */
    public static ValidationException validateProperties(@Nullable Domain domain, @NotNull GWTDomain<?> updates, @Nullable DomainKind domainKind, @Nullable GWTDomain<?> orig, @Nullable User user)
    {
        Set<String> reservedNames = null != domainKind ? domainKind.getReservedPropertyNames(domain, user, domain == null)
                : updates.getReservedFieldNames();
        Set<String> reservedPrefixes = (null != domain && null != domainKind) ? domainKind.getReservedPropertyNamePrefixes() : updates.getReservedFieldNamePrefixes();
        boolean allowMultiChoice = domainKind != null ? allowMultiChoice(domainKind) : updates.isAllowMultiChoiceProperties();
        boolean supportsNamingPattern = domainKind != null && domainKind.supportsNamingPattern();

        Set<String> systemFieldNames = null != domainKind ? getNamesAndLabels(domainKind.getSystemImportAliases()) : Set.of();

        Map<Integer, String> propertyIdNameMap = getOriginalFieldPropertyIdNameMap(orig);
        ValidationException ve = validateProperties(updates, reservedNames, reservedPrefixes, systemFieldNames, allowMultiChoice, supportsNamingPattern,
                propertyIdNameMap, null);
        if (ve.hasErrors() || domainKind == null)
            return ve;

        Integer maxFieldCount = domainKind.getMaxFieldCount(domain);
        if (maxFieldCount == null)
            return ve;
        List<? extends GWTPropertyDescriptor> fields = updates.getFields();
        // a field whose property id isn't in the original domain is new, including one posted with an id on create
        boolean addsFields = fields.stream().anyMatch(field -> propertyIdNameMap == null || !propertyIdNameMap.containsKey(field.getPropertyId()));
        if (addsFields && fields.size() > maxFieldCount)
            return domainKind.getMaxFieldCountError(domain, updates, maxFieldCount, fields.size());
        return ve;
    }

    /**
     * Applies the field-naming rules to an already-resolved rule set, so a caller that has no {@link Domain} can run
     * them. GH Issue 1589: the nightly scan over stored domains resolves the reserved names itself and passes a
     * {@code tally} to count violations by {@link FieldNameRule}; {@code tally} is null on the save path.
     *
     * GH Issue 1783: {@code systemFieldNames} is {@link DomainKind#getSystemImportAliases()} run through
     * {@link #getNamesAndLabels}, so it is empty for a kind whose built-in columns claim their own tokens by name. A
     * label matching one is counted; only {@link #SYSTEM_FIELD_NAMES} is rejected, for every kind.
     */
    public static ValidationException validateProperties(@NotNull GWTDomain<?> updates, @NotNull Set<String> reservedNameSet,
            @NotNull Set<String> reservedPrefixes, @NotNull Set<String> systemFieldNames, boolean allowMultiChoice, boolean supportsNamingPattern,
            @Nullable Map<Integer, String> propertyIdNameMap, @Nullable BiConsumer<FieldNameRule, GWTPropertyDescriptor> tally)
    {
        Set<String> reservedNames = new CaseInsensitiveHashSet(reservedNameSet);
        Map<String, Integer> namePropertyIdMap = new CaseInsensitiveHashMap<>();
        // GH Issue 1257: import alias -> the fields declaring it.
        Map<String, List<GWTPropertyDescriptor>> importAliasMap = new CaseInsensitiveLinkedHashMap<>();
        // GH Issue 1589: explicit label -> the fields carrying it.
        Map<String, List<GWTPropertyDescriptor>> labelMap = new CaseInsensitiveLinkedHashMap<>();
        Set<String> fieldNames = new CaseInsensitiveHashSet();
        ValidationException exception = new ValidationException();

        for (GWTPropertyDescriptor field : updates.getFields(true))
        {
            String name = field.getName();

            if (null == name || name.trim().isEmpty())
            {
                exception.addError(new SimpleValidationError(getDomainErrorMessage(updates, "Please provide a name for each field.")));
                continue;
            }

            fieldNames.add(name);

            // GH Issue 1257: Collect alias to field list mapping. convertToSet() is case-sensitive, so dedupe the field's
            // own aliases here to keep case variants ("abc, ABC") from looking like two fields claiming one alias. Iterate
            // the parsed values rather than a CaseInsensitiveHashSet so the alias keeps the casing the user entered.
            Set<String> fieldAliases = new CaseInsensitiveHashSet();
            for (String alias : ColumnRenderPropertiesImpl.convertToSet(field.getImportAliases()))
            {
                // an alias that repeats the field's name is redundant but not ambiguous, so skip it
                if (!alias.equalsIgnoreCase(name) && fieldAliases.add(alias))
                    importAliasMap.computeIfAbsent(alias, k -> new ArrayList<>()).add(field);
            }

            // Only an explicitly set label counts. A label derived from the field name is not something anyone chose,
            // and the only way to resolve a collision on one is to rename the field.
            String label = StringUtils.trimToNull(field.getLabel());
            // A label repeating its own field's name is redundant but not ambiguous.
            if (label != null && !label.equalsIgnoreCase(name))
                labelMap.computeIfAbsent(label, k -> new ArrayList<>()).add(field);

            if (ILLEGAL_PROPERTY_NAMES.contains(name.trim()))
            {
                tally(tally, FieldNameRule.starName, field);
                exception.addError(new SimpleValidationError(getDomainErrorMessage(updates, "The field name '" + name + "' is not allowed.")));
            }

            if (!allowMultiChoice && PropertyType.MULTI_CHOICE.getTypeUri().equals(field.getRangeURI()))
            {
                exception.addError(new SimpleValidationError(getDomainErrorMessage(updates, "The field '" + name + "' does not support multiple values.")));
                continue;
            }

            if (PropertyType.MULTI_CHOICE.getTypeUri().equals(field.getRangeURI()) || TEXT_CHOICE_CONCEPT_URI.equals(field.getConceptURI()))
            {
                String textChoiceError = validateTextChoiceOptions(field);
                if (textChoiceError != null)
                {
                    exception.addFieldError(name, getDomainErrorMessage(updates, textChoiceError));
                    continue;
                }
            }

            Matcher expMatcher = SUBSTITUTION_EXP_PATTERN.matcher(name);
            if (expMatcher.find())
            {
                tally(tally, FieldNameRule.substitutionToken, field);
                exception.addFieldError(name, getDomainErrorMessage(updates, "The '${}' substitution token is reserved for system use."));
                continue;
            }

            // Issue 52746: SM Import: Newlines in field names on import
            if (StringUtils.containsAny(name, "\t\n\r"))
            {
                tally(tally, FieldNameRule.newlineInName, field);
                exception.addFieldError(name, getDomainErrorMessage(updates, "Field name may not contain 'tab', 'new line', or 'return' characters."));
                continue;
            }

            if (!reservedPrefixes.isEmpty())
            {
                String lcName = name.toLowerCase();
                Optional<String> reservedPrefix = reservedPrefixes.stream().filter(prefix -> lcName.startsWith(prefix.toLowerCase())).findAny();
                if (reservedPrefix.isPresent())
                {
                    tally(tally, FieldNameRule.reservedPrefix, field);
                    exception.addFieldError(name, getDomainErrorMessage(updates, "The prefix '" + reservedPrefix.get() + "' is reserved for system use."));
                    continue;
                }
            }

            if (reservedNames.contains(name))
            {
                //check if a new field is a reserved field or an existing field is updated to a reserved field
                String origFieldName = (null != propertyIdNameMap ? propertyIdNameMap.get(field.getPropertyId()) : null);
                if (field.getPropertyId() <= 0 || !name.equalsIgnoreCase(origFieldName))
                {
                    tally(tally, FieldNameRule.reservedName, field);
                    exception.addFieldError(name, getDomainErrorMessage(updates, ("'" + name + "' is a reserved field name in '" + updates.getName() + "'.")));
                }
                continue;
            }

            if (supportsNamingPattern)
            {
                String nameSyntaxError = NameGenerator.validateFieldKeyConflict(name);
                if (nameSyntaxError != null)
                {
                    tally(tally, FieldNameRule.namingPatternConflict, field);
                    exception.addFieldError(name, nameSyntaxError);
                    continue;
                }
            }

            if (namePropertyIdMap.containsKey(name))
            {
                tally(tally, FieldNameRule.duplicateName, field);
                String errorMsg = getDomainErrorMessage(updates, "The field name '" + name + "' is already taken. Please provide a unique name for each field.");
                PropertyValidationError propertyValidationError = new PropertyValidationError(errorMsg, name, field.getPropertyId());
                exception.addError(propertyValidationError);
            }
            else
                namePropertyIdMap.put(name, field.getPropertyId());

            if (field.getValueExpression() != null && field.getValueExpression().trim().length() > 4000)
            {
                exception.addFieldError(name, getDomainErrorMessage(updates, "The value expression for '" + name
                        + "' is too long (" + field.getValueExpression().trim().length() + " characters). Please limit to 4000 characters."));
            }
        }

        // GH Issue 1257: import aliases must be unique across the domain and must not collide with a field name, since
        // ImportAliasable.Helper.createImportMap() resolves names, labels, and aliases into one case-insensitive map.
        importAliasMap.forEach((alias, fields) -> {
            String names = "'" + fields.stream().map(GWTPropertyDescriptor::getName).sorted().collect(Collectors.joining("', '")) + "'";

            if (fields.size() > 1)
            {
                fields.forEach(f -> tally(tally, FieldNameRule.duplicateImportAlias, f));
                addFieldErrors(exception, updates, fields, "Duplicate import alias '" + alias + "' for fields " + names + ".");
            }

            if (fieldNames.contains(alias))
            {
                fields.forEach(f -> tally(tally, FieldNameRule.importAliasVsFieldName, f));
                addFieldErrors(exception, updates, fields, "Import alias '" + alias + "' on field" + (fields.size() == 1 ? " " : "s ") + names + " conflicts with a field name.");
            }

            // GH Issue 1474: 'Container' should not be allowed as valid Import Alias
            if (reservedNames.contains(alias))
            {
                fields.forEach(f -> tally(tally, FieldNameRule.importAliasVsReservedName, f));
                addFieldErrors(exception, updates, fields, "Import alias '" + alias + "' on field" + (fields.size() == 1 ? " " : "s ") + names + " conflicts with a reserved field name.");
            }
        });

        // GH Issue 1589: ImportAliasable.Helper.createImportMap resolves propertyURI, name, label and import alias into
        // one case-insensitive map at precedence propertyURI < idFromName < alias < label < name, so a label that ties with
        // any of them silently loses the token or steals it. These are counted rather than rejected, since the
        // configurations save successfully today; the one exception is SYSTEM_FIELD_NAMES below.
        labelMap.forEach((label, fields) -> {
            if (fields.size() > 1)
                fields.forEach(f -> tally(tally, FieldNameRule.duplicateLabel, f));

            // A name outranks a label, so these fields' labels are unreachable at import.
            if (fieldNames.contains(label))
                fields.forEach(f -> tally(tally, FieldNameRule.labelVsFieldName, f));

            // A label outranks an alias, so here the colliding alias is the unreachable one. One field owning both its
            // own label and the matching alias resolves to that field either way, so it is redundant, not ambiguous.
            List<GWTPropertyDescriptor> aliasFields = importAliasMap.get(label);
            if (aliasFields != null && !isSameSingleField(fields, aliasFields))
                fields.forEach(f -> tally(tally, FieldNameRule.labelVsImportAlias, f));

            if (reservedNames.contains(label))
                fields.forEach(f -> tally(tally, FieldNameRule.labelVsReservedName, f));

            // GH Issue 1783: counted for every token the kind claims only through a system alias, since the collision is
            // invisible in the designer -- the column it loses to is on screen under another name.
            if (systemFieldNames.contains(label) || SYSTEM_FIELD_NAMES.contains(label))
                fields.forEach(f -> tally(tally, FieldNameRule.labelVsSystemField, f));

            // "Container" is refused outright, and not grandfathered: a stored one has to be renamed before the domain
            // can be saved again.
            if (SYSTEM_FIELD_NAMES.contains(label))
            {
                String names = "'" + fields.stream().map(GWTPropertyDescriptor::getName).sorted().collect(Collectors.joining("', '")) + "'";
                addFieldErrors(exception, updates, fields, "Label '" + label + "' on field" + (fields.size() == 1 ? " " : "s ") + names + " conflicts with a system field name.");
            }
        });

        return exception;
    }

    private static boolean isSameSingleField(List<GWTPropertyDescriptor> a, List<GWTPropertyDescriptor> b)
    {
        return a.size() == 1 && b.size() == 1 && a.get(0) == b.get(0);
    }

    private static DbScope getDomainScope(DomainKind<?> kind)
    {
        return Objects.requireNonNullElse(kind.getScope(), DbScope.getLabKeyScope());
    }

    // GH Issue 438: a lookup join can't span data sources. Unchanged lookups are skipped so an existing bad one doesn't block unrelated edits.
    private static void validateLookupScopes(GWTDomain<?> updates, @Nullable GWTDomain<?> orig, DbScope domainScope, Container c, User user, ValidationException errors)
    {
        Map<Integer, GWTPropertyDescriptor> origFields = null == orig ? Map.of() : orig.getFields().stream()
            .collect(Collectors.toMap(GWTPropertyDescriptor::getPropertyId, f -> f, (a, b) -> a));
        Map<Container, DefaultSchema> defaultSchemaMap = new HashMap<>();

        for (GWTPropertyDescriptor field : updates.getFields(true))
        {
            if (StringUtils.isBlank(field.getLookupSchema()) || StringUtils.isBlank(field.getLookupQuery()) || !isLookupChanged(field, origFields.get(field.getPropertyId())))
                continue;

            QuerySchema schema = resolveLookupSchema(user, c, field, defaultSchemaMap);
            if (null != schema && !isSameScope(schema, domainScope))
                errors.addFieldError(field.getName(), getDomainErrorMessage(updates, "Field '" + field.getName() + "' can't look up '" + field.getLookupSchema() + "." + field.getLookupQuery() + "' because it is in a different data source."));
        }
    }

    private static boolean isLookupChanged(GWTPropertyDescriptor field, @Nullable GWTPropertyDescriptor origField)
    {
        return null == origField
            || !Strings.CI.equals(field.getLookupContainer(), origField.getLookupContainer())
            || !Strings.CI.equals(field.getLookupSchema(), origField.getLookupSchema())
            || !Strings.CI.equals(field.getLookupQuery(), origField.getLookupQuery());
    }

    private static void tally(@Nullable BiConsumer<FieldNameRule, GWTPropertyDescriptor> tally, FieldNameRule rule, GWTPropertyDescriptor field)
    {
        if (tally != null)
            tally.accept(rule, field);
    }

    /** Anchor the error on every field named in it so the designer can highlight each one. */
    private static void addFieldErrors(ValidationException exception, GWTDomain<?> updates, List<GWTPropertyDescriptor> fields, String message)
    {
        for (GWTPropertyDescriptor field : fields)
            exception.addError(new PropertyValidationError(getDomainErrorMessage(updates, message), field.getName(), field.getPropertyId()));
    }

    @Nullable
    private static Map<Integer, String> getOriginalFieldPropertyIdNameMap(@Nullable GWTDomain<?> orig)
    {
        if (null != orig)
        {
            IntHashMap<String> propertyIdMap = new IntHashMap<>();

            for (GWTPropertyDescriptor origField : orig.getFields())
            {
                propertyIdMap.put(origField.getPropertyId(), origField.getName());
            }
            return propertyIdMap;
        }
        return null;
    }

    public static Set<String> getNameAndLabels(String name)
    {
        Set<String> values = new CaseInsensitiveHashSet();
        values.add(name);
        String label = ColumnInfo.labelFromName(name);
        values.add(label);
        values.add(label.replaceAll("\\s", ""));
        return values;
    }

    public static Set<String> getNamesAndLabels(Collection<String> names)
    {
        Set<String> values = new CaseInsensitiveHashSet();
        for (String name : names)
        {
            values.add(name);
            String label = ColumnInfo.labelFromName(name);
            values.add(label);
            values.add(label.replaceAll("\\s", ""));
        }
        return values;
    }

    /** GH Issue 1257: import alias validation in {@link #validateProperties}. */
    public static class ImportAliasTestCase extends Assert
    {
        private static final String FIELD_ONE = "AliasFieldOne";
        private static final String FIELD_TWO = "AliasFieldTwo";
        private static final String FIELD_THREE = "AliasFieldThree";

        private static GWTPropertyDescriptor field(String name, @Nullable String importAliases)
        {
            GWTPropertyDescriptor pd = new GWTPropertyDescriptor(name, PropertyType.STRING.getTypeUri());
            pd.setImportAliases(importAliases);
            return pd;
        }

        /**
         * Validate with a null DomainKind and no original domain so the surrounding name/reserved-name checks stay out of
         * the way, and with no domain name so messages carry no "&lt;domainName&gt; -- " prefix.
         */
        private static ValidationException validate(GWTPropertyDescriptor... fields)
        {
            GWTDomain<GWTPropertyDescriptor> domain = new GWTDomain<>();
            domain.setFields(Arrays.asList(fields));
            return validateProperties(null, domain, null, null, null);
        }

        @Test
        public void aliasesWithNoOverlapAreAllowed()
        {
            ValidationException errors = validate(
                    field(FIELD_ONE, "one, uno"),
                    field(FIELD_TWO, "two"),
                    field(FIELD_THREE, null));
            assertFalse("Non-overlapping import aliases should validate: " + errors.getAllErrors(), errors.hasErrors());
        }

        @Test
        public void aliasRepeatingItsOwnFieldNameIsAllowed()
        {
            // Redundant, but resolves to the same field, so there is nothing ambiguous to reject
            ValidationException errors = validate(field(FIELD_ONE, FIELD_ONE), field(FIELD_TWO, FIELD_TWO.toLowerCase()));
            assertFalse("A field's import alias may repeat its own name: " + errors.getAllErrors(), errors.hasErrors());
        }

        @Test
        public void caseVariantsWithinOneFieldCountOnce()
        {
            // convertToSet() is case-sensitive, so "dupe, DUPE" parses to two aliases that collapse to one for this check
            ValidationException errors = validate(field(FIELD_ONE, "dupe, DUPE"), field(FIELD_TWO, null));
            assertFalse("Case variants of one alias on a single field are not a duplicate: " + errors.getAllErrors(), errors.hasErrors());
        }

        @Test
        public void messageEchoesTheAliasAsEntered()
        {
            // Reported back to the user, so it must not be normalized to the lower case the comparison uses
            ValidationException errors = validate(field(FIELD_ONE, "MixedCaseAlias"), field(FIELD_TWO, "mixedcasealias"));
            assertEquals(List.of("Duplicate import alias 'MixedCaseAlias' for fields '" + FIELD_ONE + "', '" + FIELD_TWO + "'."),
                    errors.getFieldErrors(FIELD_ONE));
        }

        @Test
        public void duplicateAliasAcrossFieldsIsRejected()
        {
            ValidationException errors = validate(field(FIELD_TWO, "shared"), field(FIELD_ONE, "shared"));
            // Field names in the message are sorted, so they do not depend on the order the fields were declared in
            String expected = "Duplicate import alias 'shared' for fields '" + FIELD_ONE + "', '" + FIELD_TWO + "'.";
            assertEquals("Error should be anchored on the first field", List.of(expected), errors.getFieldErrors(FIELD_TWO));
            assertEquals("Error should be anchored on the second field", List.of(expected), errors.getFieldErrors(FIELD_ONE));
        }

        @Test
        public void duplicateAliasAcrossFieldsIgnoresCase()
        {
            ValidationException errors = validate(field(FIELD_ONE, "shared"), field(FIELD_TWO, "SHARED"));
            // The message reports the alias as first encountered, which is the earlier field's spelling
            String expected = "Duplicate import alias 'shared' for fields '" + FIELD_ONE + "', '" + FIELD_TWO + "'.";
            assertEquals(List.of(expected), errors.getFieldErrors(FIELD_ONE));
            assertEquals(List.of(expected), errors.getFieldErrors(FIELD_TWO));
        }

        @Test
        public void aliasConflictingWithFieldNameIsRejected()
        {
            ValidationException errors = validate(field(FIELD_ONE, FIELD_TWO), field(FIELD_TWO, null));
            assertEquals(List.of("Import alias '" + FIELD_TWO + "' on field '" + FIELD_ONE + "' conflicts with a field name."),
                    errors.getFieldErrors(FIELD_ONE));
            assertTrue("The conflict belongs to the field declaring the alias, not the field being named",
                    errors.getFieldErrors(FIELD_TWO).isEmpty());
        }

        @Test
        public void aliasConflictingWithFieldNameIgnoresCase()
        {
            ValidationException errors = validate(field(FIELD_ONE, FIELD_TWO.toLowerCase()), field(FIELD_TWO, null));
            assertEquals(List.of("Import alias '" + FIELD_TWO.toLowerCase() + "' on field '" + FIELD_ONE + "' conflicts with a field name."),
                    errors.getFieldErrors(FIELD_ONE));
        }

        @Test
        public void aliasConflictingWithALaterFieldNameIsRejected()
        {
            // The alias is declared before the field it collides with, so the check cannot run field-by-field
            ValidationException errors = validate(field(FIELD_ONE, FIELD_THREE), field(FIELD_TWO, null), field(FIELD_THREE, null));
            assertEquals(List.of("Import alias '" + FIELD_THREE + "' on field '" + FIELD_ONE + "' conflicts with a field name."),
                    errors.getFieldErrors(FIELD_ONE));
        }

        @Test
        public void aliasThatIsBothDuplicatedAndAFieldNameReportsBoth()
        {
            ValidationException errors = validate(field(FIELD_ONE, FIELD_THREE), field(FIELD_TWO, FIELD_THREE), field(FIELD_THREE, null));
            List<String> expected = List.of(
                    "Duplicate import alias '" + FIELD_THREE + "' for fields '" + FIELD_ONE + "', '" + FIELD_TWO + "'.",
                    "Import alias '" + FIELD_THREE + "' on fields '" + FIELD_ONE + "', '" + FIELD_TWO + "' conflicts with a field name.");
            assertEquals(expected, errors.getFieldErrors(FIELD_ONE));
            assertEquals(expected, errors.getFieldErrors(FIELD_TWO));
        }

        @Test
        public void multipleAliasesPerFieldWithDuplicatesAndTrickyChars()
        {
            String aliasWithBlanks = "with blanks";
            String aliasWithComma = "with, comma";
            String trickyChars = "\u00C5\u00E4"; // Angstrom + a-umlaut
            ValidationException errors = validate(field(FIELD_ONE, trickyChars + "," + "\"" + aliasWithComma + "\"" + "," + aliasWithBlanks),
                    field(FIELD_TWO,  "\"" + aliasWithComma + "\"" ), field(FIELD_THREE, trickyChars + " \"" + aliasWithComma + "\""));
            List<String> expected = List.of(
                    "Duplicate import alias '" + trickyChars + "' for fields '" + FIELD_ONE + "', '" + FIELD_THREE + "'.",
                    "Duplicate import alias '" + aliasWithComma + "' for fields '" + FIELD_ONE + "', '" + FIELD_THREE + "', '" + FIELD_TWO + "'.");
            assertEquals(expected, errors.getFieldErrors(FIELD_ONE));
            expected = List.of(
                    "Duplicate import alias '" + aliasWithComma + "' for fields '" + FIELD_ONE + "', '" + FIELD_THREE + "', '" + FIELD_TWO + "'.");
            assertEquals(expected, errors.getFieldErrors(FIELD_TWO));
            expected = List.of(
                    "Duplicate import alias '" + trickyChars + "' for fields '" + FIELD_ONE + "', '" + FIELD_THREE + "'.",
                    "Duplicate import alias '" + aliasWithComma + "' for fields '" + FIELD_ONE + "', '" + FIELD_THREE + "', '" + FIELD_TWO + "'.");
            assertEquals(expected, errors.getFieldErrors(FIELD_THREE));
        }

        @Test
        public void blankFieldNameDoesNotBreakAliasChecking()
        {
            // A nameless field is reported on its own and must not reach the alias map, where it would have no name to report
            ValidationException errors = validate(field(null, "shared"), field("   ", "shared"), field(FIELD_ONE, "shared"));
            assertEquals("Each nameless field should be reported once",
                    List.of("Please provide a name for each field.", "Please provide a name for each field."),
                    errors.getGlobalErrorStrings());
            assertTrue("Only one named field declares the alias, so it is not a duplicate: " + errors.getAllErrors(),
                    errors.getFieldErrors(FIELD_ONE).isEmpty());
        }
    }

    /**
     * GH Issue 1783: counting a label that matches an import alias the kind supplies for a built-in column. The rule
     * never rejects, so these assert the tally rather than an error.
     */
    public static class SystemFieldLabelTestCase extends Assert
    {
        private static final String FIELD_ONE = "LabelFieldOne";
        private static final String FIELD_TWO = "LabelFieldTwo";
        private static final int STORED_ID = 7;

        private static GWTPropertyDescriptor field(String name, @Nullable String label, int propertyId)
        {
            GWTPropertyDescriptor pd = new GWTPropertyDescriptor(name, PropertyType.STRING.getTypeUri());
            pd.setLabel(label);
            pd.setPropertyId(propertyId);
            return pd;
        }

        private static GWTDomain<GWTPropertyDescriptor> domain(GWTPropertyDescriptor... fields)
        {
            GWTDomain<GWTPropertyDescriptor> domain = new GWTDomain<>();
            domain.setFields(Arrays.asList(fields));
            return domain;
        }

        /** Counts labelVsSystemField, with no reserved names or prefixes so only the label rules are in play. */
        private static int tallyFor(Set<String> systemFieldNames, GWTPropertyDescriptor... fields)
        {
            int[] count = {0};
            validateProperties(domain(fields), Set.of(), Set.of(), systemFieldNames, true, false,
                    null, (rule, _) -> { if (rule == FieldNameRule.labelVsSystemField) count[0]++; });
            return count[0];
        }

        /** The save path, which passes no tally. {@code orig} is what the domain holds today, if anything. */
        private static ValidationException errorsFor(Set<String> systemFieldNames, @Nullable GWTDomain<GWTPropertyDescriptor> orig,
                GWTPropertyDescriptor... fields)
        {
            return validateProperties(domain(fields), Set.of(), Set.of(), systemFieldNames, true, false,
                    getOriginalFieldPropertyIdNameMap(orig), null);
        }

        @Test
        public void aLabelMatchingAnAliasTheKindSuppliesIsCounted()
        {
            // The sample type and data class kinds supply "comment" too, for the column shown as "Flag"
            Set<String> supplied = getNamesAndLabels(List.of("container", "comment"));
            assertEquals(1, tallyFor(supplied, field(FIELD_ONE, "Container", 0)));
            assertEquals(1, tallyFor(supplied, field(FIELD_ONE, "Comment", 0)));
        }

        @Test
        public void everyFieldCarryingTheLabelIsCounted()
        {
            assertEquals(2, tallyFor(getNamesAndLabels(List.of("Container")),
                    field(FIELD_ONE, "Container", STORED_ID), field(FIELD_TWO, "Container", 0)));
        }

        @Test
        public void containerIsCountedEvenForAKindSupplyingNoAliases()
        {
            // Lists, datasets and assay domains name the column "Container" outright, so there is no hidden alias to
            // lose to -- but the label is just as unusable, and it is rejected for every kind
            assertEquals(1, tallyFor(Set.of(), field(FIELD_ONE, "Container", 0)));
            assertEquals(0, tallyFor(Set.of(), field(FIELD_ONE, "Comment", 0)));
        }

        @Test
        public void containerLabelIsRejected()
        {
            ValidationException errors = errorsFor(Set.of(), null, field(FIELD_ONE, "Container", 0));
            assertEquals(List.of("Label 'Container' on field '" + FIELD_ONE + "' conflicts with a system field name."),
                    errors.getFieldErrors(FIELD_ONE));
        }

        @Test
        public void storedLabelIsStillRejected()
        {
            // Re-saving a domain configured before this check is refused: the field is losing its value on every write
            GWTDomain<GWTPropertyDescriptor> orig = domain(field(FIELD_ONE, "Container", STORED_ID));
            ValidationException errors = errorsFor(Set.of(), orig, field(FIELD_ONE, "Container", STORED_ID), field(FIELD_TWO, null, 0));
            assertEquals(List.of("Label 'Container' on field '" + FIELD_ONE + "' conflicts with a system field name."),
                    errors.getFieldErrors(FIELD_ONE));
        }

        @Test
        public void storedAndNewFieldsWithTheLabelAreBothReported()
        {
            GWTDomain<GWTPropertyDescriptor> orig = domain(field(FIELD_ONE, "Container", STORED_ID));
            ValidationException errors = errorsFor(Set.of(), orig, field(FIELD_ONE, "Container", STORED_ID), field(FIELD_TWO, "Container", 0));
            String expected = "Label 'Container' on fields '" + FIELD_ONE + "', '" + FIELD_TWO + "' conflicts with a system field name.";
            assertEquals(expected, errors.getFieldErrors(FIELD_ONE).get(0));
            assertEquals(expected, errors.getFieldErrors(FIELD_TWO).get(0));
        }

        @Test
        public void anAliasTheKindSuppliesIsCountedButNotRejected()
        {
            // Only "Container" is refused; "comment" and anything else a kind claims stays a metric
            ValidationException errors = errorsFor(getNamesAndLabels(List.of("container", "comment")), null,
                    field(FIELD_ONE, "Comment", 0));
            assertFalse("A kind-supplied alias other than Container is counted, never rejected: " + errors.getAllErrors(),
                    errors.hasErrors());
        }
    }

    public static class LookupScopeTestCase extends Assert
    {
        private static final String FIELD_NAME = "LookupField";
        private static final int PROPERTY_ID = 1;

        // Stands in for an external data source; core.Users lives in the LabKey DB
        private static final DbScope OTHER_SCOPE = new DbScope() {};

        private static GWTPropertyDescriptor lookup(int propertyId, @Nullable String schema, @Nullable String query)
        {
            GWTPropertyDescriptor pd = new GWTPropertyDescriptor(FIELD_NAME, PropertyType.INTEGER.getTypeUri());
            pd.setPropertyId(propertyId);
            pd.setLookupSchema(schema);
            pd.setLookupQuery(query);
            return pd;
        }

        private static List<String> validate(GWTPropertyDescriptor field, @Nullable GWTPropertyDescriptor origField, DbScope domainScope)
        {
            ValidationException errors = new ValidationException();
            validateLookupScopes(SystemFieldLabelTestCase.domain(field), null == origField ? null : SystemFieldLabelTestCase.domain(origField), domainScope, JunitUtil.getTestContainer(), TestContext.get().getUser(), errors);
            return errors.getFieldErrors(FIELD_NAME);
        }

        private record Case(String description, GWTPropertyDescriptor field, @Nullable GWTPropertyDescriptor origField, DbScope scope, int expectedErrors) {}

        @Test
        public void testLookupScopes()
        {
            GWTPropertyDescriptor newUsers = lookup(0, "core", "Users");
            GWTPropertyDescriptor storedUsers = lookup(PROPERTY_ID, "core", "Users");
            for (Case c : List.of(
                new Case("same data source", newUsers, null, DbScope.getLabKeyScope(), 0),
                // Case-only differences don't count as a change
                new Case("unchanged lookup", storedUsers, lookup(PROPERTY_ID, "Core", "users"), OTHER_SCOPE, 0),
                new Case("changed lookup", storedUsers, lookup(PROPERTY_ID, "core", "Containers"), OTHER_SCOPE, 1),
                new Case("lookup added", storedUsers, lookup(PROPERTY_ID, null, null), OTHER_SCOPE, 1),
                // New fields arrive with propertyId 0, so they never match an original field and are always validated
                new Case("new field", newUsers, storedUsers, OTHER_SCOPE, 1),
                new Case("no query", lookup(0, "core", null), null, OTHER_SCOPE, 0),
                // Some UIs (e.g. SND's package editor) send "" for fields without a lookup
                new Case("empty lookup", lookup(0, "", ""), null, OTHER_SCOPE, 0),
                new Case("unresolvable schema", lookup(0, "noSuchSchema", "Users"), null, OTHER_SCOPE, 0)))
                assertEquals(c.description(), c.expectedErrors(), validate(c.field(), c.origField(), c.scope()).size());

            assertEquals(List.of("Field '" + FIELD_NAME + "' can't look up 'core.Users' because it is in a different data source."),
                    validate(newUsers, null, OTHER_SCOPE));
        }
    }
}
