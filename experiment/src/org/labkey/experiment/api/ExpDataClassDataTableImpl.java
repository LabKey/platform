/*
 * Copyright (c) 2015-2026 LabKey Corporation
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

import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.beanutils.converters.IntegerConverter;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.attachments.AttachmentParentFactory;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.collections.Sets;
import org.labkey.api.compliance.TableRules;
import org.labkey.api.compliance.TableRulesManager;
import org.labkey.api.data.BaseColumnInfo;
import org.labkey.api.data.ColumnHeaderType;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.FieldKeyRowMap;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.MutableColumnInfo;
import org.labkey.api.data.PHI;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.data.UnionContainerFilter;
import org.labkey.api.data.UpdateableTableInfo;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.dataiterator.AttachmentDataIterator;
import org.labkey.api.dataiterator.CachingDataIterator;
import org.labkey.api.dataiterator.DataClassDataIteratorTransformer;
import org.labkey.api.dataiterator.CoerceDataIterator;
import org.labkey.api.dataiterator.DataClassUpdateAddColumnsDataIterator;
import org.labkey.api.dataiterator.DataIterator;
import org.labkey.api.dataiterator.DataIteratorBuilder;
import org.labkey.api.dataiterator.DataIteratorContext;
import org.labkey.api.dataiterator.DataIteratorUtil;
import org.labkey.api.dataiterator.DetailedAuditLogDataIterator;
import org.labkey.api.dataiterator.LoggingDataIterator;
import org.labkey.api.dataiterator.NameExpressionDataIterator;
import org.labkey.api.dataiterator.SimpleTranslator;
import org.labkey.api.dataiterator.StandardDataIteratorBuilder;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.MvColumn;
import org.labkey.api.exp.PropertyColumn;
import org.labkey.api.exp.PropertyDescriptor;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.ExpData;
import org.labkey.api.exp.api.ExpDataClass;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.ExperimentUrls;
import org.labkey.api.exp.api.NameExpressionOptionService;
import org.labkey.api.exp.api.StorageProvisioner;
import org.labkey.api.exp.property.ConceptURIVocabularyDomainProvider;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.DomainUtil;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.exp.query.ExpDataClassDataTable;
import org.labkey.api.exp.query.ExpDataTable;
import org.labkey.api.exp.query.ExpSchema;
import org.labkey.api.gwt.client.AuditBehaviorType;
import org.labkey.api.query.AbstractQueryImportAction;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.DefaultQueryUpdateService;
import org.labkey.api.query.DetailsURL;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.InvalidKeyException;
import org.labkey.api.query.PropertyForeignKey;
import org.labkey.api.query.QueryException;
import org.labkey.api.query.QueryForeignKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.QueryUpdateService;
import org.labkey.api.query.QueryUpdateServiceException;
import org.labkey.api.query.QueryUrls;
import org.labkey.api.query.RowIdForeignKey;
import org.labkey.api.query.UserIdForeignKey;
import org.labkey.api.query.UserSchema;
import org.labkey.api.query.ValidationException;
import org.labkey.api.query.column.BuiltInColumnTypes;
import org.labkey.api.search.SearchService;
import org.labkey.api.security.User;
import org.labkey.api.security.UserPrincipal;
import org.labkey.api.security.permissions.DataClassReadPermission;
import org.labkey.api.security.permissions.InsertPermission;
import org.labkey.api.security.permissions.MediaReadPermission;
import org.labkey.api.security.permissions.MoveEntitiesPermission;
import org.labkey.api.security.permissions.Permission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.study.assay.FileLinkDisplayColumn;
import org.labkey.api.usageMetrics.ExperimentMetricArea;
import org.labkey.api.usageMetrics.SimpleMetricsService;
import org.labkey.api.util.CachingSupplier;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.StringExpressionFactory;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.ViewContext;
import org.labkey.api.workflow.WorkflowService;
import org.labkey.data.xml.TableType;
import org.labkey.experiment.ExpDataIterators;
import org.labkey.experiment.ExpDataIterators.AliasDataIteratorBuilder;
import org.labkey.experiment.ExpDataIterators.PersistDataIteratorBuilder;
import org.labkey.experiment.controllers.exp.ExperimentController;
import org.labkey.experiment.dataiterator.DropColumnsDataIterator;
import org.labkey.experiment.lineage.LineageMethod;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.labkey.api.dataiterator.DataIteratorUtil.DUPLICATE_COLUMN_IN_DATA_ERROR;
import static org.labkey.api.exp.api.ExpRunItem.PARENT_IMPORT_ALIAS_MAP_PROP;
import static org.labkey.api.exp.query.ExpDataClassDataTable.Column.Name;
import static org.labkey.api.exp.query.ExpDataClassDataTable.Column.QueryableInputs;
import static org.labkey.api.exp.query.ExpDataClassDataTable.Column.RowId;
import static org.labkey.api.exp.query.ExpDataClassDataTable.Column.LSID;
import static org.labkey.api.query.DefaultQueryUpdateService.getKeyColumnAliasForUpdate;
import static org.labkey.experiment.ExpDataIterators.incrementCounts;

public class ExpDataClassDataTableImpl extends ExpRunItemTableImpl<ExpDataClassDataTable.Column> implements ExpDataClassDataTable
{
    private final @NotNull ExpDataClassImpl _dataClass;
    private final Supplier<TableInfo> _dataClassDataTableSupplier;
    public static final String DATA_COUNTER_SEQ_PREFIX = "DataNameGenCounter-";

    public static final Set<String> DATA_CLASS_ALT_MERGE_KEYS;
    private static final Set<String> ALLOWED_IMPORT_HEADERS;
    static {
        DATA_CLASS_ALT_MERGE_KEYS = new HashSet<>(Arrays.asList(Column.ClassId.name(), Name.name()));
        ALLOWED_IMPORT_HEADERS = new HashSet<>(Arrays.asList("description", "flag", "comment", "alias", "datafileurl"));
    }

    private Map<String/*domain name*/, DataClassVocabularyProviderProperties> _vocabularyDomainProviders;

    public ExpDataClassDataTableImpl(String name, UserSchema schema, ContainerFilter cf, @NotNull ExpDataClassImpl dataClass)
    {
        super(name, ExperimentService.get().getTinfoData(), schema, ExpDataClassDataTable.Column.class, cf);
        _dataClass = dataClass;
        _dataClassDataTableSupplier = new CachingSupplier<>(_dataClass::getTinfo);
        addAllowablePermission(InsertPermission.class);
        addAllowablePermission(UpdatePermission.class);
        addAllowablePermission(MoveEntitiesPermission.class);
        ActionURL url = PageFlowUtil.urlProvider(ExperimentUrls.class).getImportDataURL(getContainer(), _dataClass.getName());
        setImportURL(new DetailsURL(url));

        // Filter exp.data to only those rows that are members of the DataClass
        addCondition(new SimpleFilter(FieldKey.fromParts("classId"), _dataClass.getRowId()));

        setAllowedInsertOption(QueryUpdateService.InsertOption.MERGE);
    }

    @Override
    public Domain getDomain()
    {
        return getDomain(false);
    }

    @Override
    public Domain getDomain(boolean forUpdate)
    {
        return _dataClass.getDomain(forUpdate);
    }

    @Override
    @NotNull
    public AuditBehaviorType getDefaultAuditBehavior()
    {
        return AuditBehaviorType.DETAILED;
    }

    @Override
    @NotNull
    public Set<String> getExtraDetailedUpdateAuditFields()
    {
        ExpSchema.DataClassCategoryType categoryType = ExpSchema.DataClassCategoryType.fromString(_dataClass.getCategory());
        if (categoryType != null)
            return categoryType.additionalAuditFields;

        return Collections.emptySet();
    }

    @Override
    protected ColumnInfo resolveColumn(String name)
    {
        ColumnInfo result = super.resolveColumn(name);
        if (result == null)
        {
            if (QueryableInputs.name().equalsIgnoreCase(name))
            {
                result = createColumn(QueryableInputs.name(), QueryableInputs);
            }
        }
        return result;
    }

    @Override
    public MutableColumnInfo createColumn(String alias, Column column)
    {
        switch (column)
        {
            case RowId ->
            {
                var c = wrapColumn(alias, getRealTable().getColumn("RowId"));
                // When no sorts are added by views, QueryServiceImpl.createDefaultSort() adds the primary key's default sort direction
                c.setSortDirection(Sort.SortDirection.DESC);
                c.setFk(new RowIdForeignKey(c));
                c.setKeyField(true);
                c.setHidden(true);
                return c;
            }
            case LSID ->
            {
                var c = wrapColumn(alias, getRealTable().getColumn("LSID"));
                c.setHidden(true);
                c.setShownInInsertView(false);
                c.setShownInUpdateView(false);
                c.setUserEditable(false);
                c.setCalculated(true); // So DataIterator won't consider the column as required. See c.isRequiredForInsert()
                return c;
            }
            case Name ->
            {
                var c = wrapColumn(alias, getRealTable().getColumn(column.name()));
                String nameExpression = _dataClass.getNameExpression();
                c.setNameExpression(nameExpression);
                c.setNullable(nameExpression != null);

                // shut off this field in insert and update views if user-specified names are not allowed
                if (!NameExpressionOptionService.get().getAllowUserSpecificNamesValue(getContainer()))
                {
                    c.setShownInInsertView(false);
                    c.setShownInUpdateView(false);
                }
                return c;
            }
            case Created, Modified, Description ->
            {
                return wrapColumn(alias, getRealTable().getColumn(column.name()));
            }
            case CreatedBy, ModifiedBy ->
            {
                var c = wrapColumn(alias, getRealTable().getColumn(column.name()));
                c.setFk(new UserIdForeignKey(getUserSchema()));
                c.setShownInInsertView(false);
                c.setShownInUpdateView(false);
                c.setUserEditable(false);
                return c;
            }
            case ClassId, DataClass ->
            {
                var c = wrapColumn(alias, getRealTable().getColumn("classId"));
                c.setFk(new QueryForeignKey(QueryForeignKey.from(getUserSchema(), getContainerFilter()).schema(ExpSchema.SCHEMA_NAME).to(ExpSchema.TableType.DataClasses.name(), "RowId", "Name"))
                {
                    @Override
                    protected ContainerFilter getLookupContainerFilter()
                    {
                        // Issue 45664: Data Class metadata not available in query when querying cross-folder
                        // Same as CurrentPlusProjectAndShared except it includes the DataClass' container as well.
                        Set<Container> containers = new HashSet<>();
                        containers.add(_dataClass.getContainer());
                        containers.add(getContainer());
                        if (getContainer().getProject() != null)
                            containers.add(getContainer().getProject());
                        containers.add(ContainerManager.getSharedContainer());
                        ContainerFilter cf = new ContainerFilter.CurrentPlusExtras(_userSchema.getContainer(), _userSchema.getUser(), containers);

                        if (null != _containerFilter && _containerFilter.getType() != ContainerFilter.Type.Current)
                            cf = new UnionContainerFilter(_containerFilter, cf);
                        return cf;
                    }
                });
                c.setShownInInsertView(false);
                c.setShownInUpdateView(false);
                c.setUserEditable(false);
                return c;
            }
            case Flag ->
            {
                return createFlagColumn(Column.Flag.toString());
            }
            case Folder ->
            {
                var c = wrapColumn(alias, getRealTable().getColumn("Container"));
                c.setLabel("Folder");
                c.setShownInDetailsView(false);
                return c;
            }
            case Alias ->
            {
                return createAliasColumn(alias, ExperimentService.get()::getTinfoDataAliasMap);
            }
            case Inputs ->
            {
                return createLineageColumn(this, alias, true, false);
            }
            case QueryableInputs ->
            {
                return createLineageColumn(this, alias, true, true);
            }
            case Outputs ->
            {
                return createLineageColumn(this, alias, false, false);
            }
            case DataFileUrl ->
            {
                var dataFileUrl = wrapColumn(alias, getRealTable().getColumn("DataFileUrl"));
                dataFileUrl.setUserEditable(false);
                dataFileUrl.setHidden(true);
                DetailsURL url = new DetailsURL(new ActionURL(ExperimentController.ShowFileAction.class, getContainer()), Collections.singletonMap("rowId", "rowId"));
                dataFileUrl.setDisplayColumnFactory(new FileLinkDisplayColumn.Factory(url, getContainer(), FieldKey.fromParts("RowId")));
                return dataFileUrl;
            }
            case Properties ->
            {
                return createPropertiesColumn(alias);
            }
            default -> throw new IllegalArgumentException("Unknown column " + column);
        }
    }

    @Override
    protected void populateColumns()
    {
        UserSchema schema = getUserSchema();

        if (_dataClass.getDescription() != null)
            setDescription(_dataClass.getDescription());
        else
            setDescription("Contains one row per registered data in the " + _dataClass.getName() + " data class");

        LinkedHashSet<FieldKey> defaultVisible = new LinkedHashSet<>();
        defaultVisible.add(FieldKey.fromParts(Column.Name));

        addContainerColumn(Column.Folder, null);
        if (getContainer().hasProductFolders())
            defaultVisible.add(FieldKey.fromParts(Column.Folder));

        defaultVisible.add(FieldKey.fromParts(Column.Flag));

        addColumn(Column.LSID);
        var rowIdCol = addColumn(Column.RowId);
        var nameCol = addColumn(Column.Name);

        String nameExpression = _dataClass.getNameExpression();
        if (!StringUtils.isEmpty(nameExpression))
        {
            String nameExpressionPreview = getExpNameExpressionPreview(getUserSchema().getSchemaName(), _dataClass.getName(), getUserSchema().getUser());
            String nameDesc = ExpMaterialTableImpl.appendNameExpressionDescription(nameCol.getDescription(), nameExpression, nameExpressionPreview);
            nameCol.setDescription(nameDesc);
        }

        addColumn(Column.Created);
        addColumn(Column.CreatedBy);
        addColumn(Column.Modified);
        addColumn(Column.ModifiedBy);
        addColumn(Column.Flag);
        addColumn(Column.ClassId);
        addColumn(Column.DataClass);
        addColumn(Column.Description);
        addColumn(Column.Alias);

        //TODO: may need to expose ExpData.Run as well

        FieldKey lsidFieldKey = FieldKey.fromParts(Column.LSID.name());

        Supplier<Map<DomainProperty, Object>> defaultsSupplier = null;

        // Add the domain columns
        // It is not true that getDomain() does not return null
        if (null != getDomain())
        {
            TableInfo extTable = _dataClassDataTableSupplier.get();
            Set<String> skipCols = CaseInsensitiveHashSet.of("lsid", "rowid", "name");
            for (ColumnInfo col : extTable.getColumns())
            {
                // Don't include PHI columns in full text search index
                // CONSIDER: Can we move this to a base class? Maybe in .addColumn()
                if (schema.getUser().isSearchUser() && !col.getPHI().isLevelAllowed(PHI.NotPHI))
                    continue;

                // Skip the lookup column itself, LSID, and exp.data.rowid -- it is added above
                String colName = col.getName();
                if (skipCols.contains(colName))
                    continue;

                if (colName.equalsIgnoreCase("genid"))
                {
                    ((BaseColumnInfo) col).setHidden(true);
                    ((BaseColumnInfo) col).setUserEditable(false);
                    ((BaseColumnInfo) col).setShownInDetailsView(false);
                    ((BaseColumnInfo) col).setShownInInsertView(false);
                    ((BaseColumnInfo) col).setShownInUpdateView(false);
                }
                String newName = col.getName();
                for (int i = 0; null != getColumn(newName); i++)
                    newName = newName + i;

                if (col.isMvIndicatorColumn())
                    continue;

                // Can't use addWrapColumn here since 'col' isn't from the parent table
                var wrapped = wrapColumnFromJoinedTable(col.getName(), col);
                if (col.isHidden())
                    wrapped.setHidden(true);

                // Copy the property descriptor settings to the wrapped column.
                // NOTE: The column must be configured before calling .addColumn() where the PHI ComplianceTableRules will be applied to the column.
                String propertyURI = col.getPropertyURI();
                DomainProperty dp = propertyURI != null ? _dataClass.getDomain().getPropertyByURI(propertyURI) : null;
                PropertyDescriptor pd = (null == dp) ? null : dp.getPropertyDescriptor();
                if (dp != null && pd != null)
                {
                    defaultsSupplier = PropertyColumn.copyAttributes(_userSchema.getUser(), wrapped, dp, getContainer(), lsidFieldKey, getContainerFilter(), defaultsSupplier);
                    wrapped.setFieldKey(FieldKey.fromParts(dp.getName()));

                    if (pd.getPropertyType() == PropertyType.ATTACHMENT)
                    {
                        configureAttachmentURL(wrapped);
                    }

                    if (wrapped.isMvEnabled())
                    {
                        // The column in the physical table has a "_MVIndicator" suffix, but we want to expose
                        // it with a "MVIndicator" suffix (no underscore)
                        var mvCol = StorageProvisioner.get().getMvIndicatorColumn(extTable, dp.getPropertyDescriptor(), "No MV column found for: " + dp.getName());
                        var wrappedMvCol = wrapColumnFromJoinedTable(wrapped.getName() + MvColumn.MV_INDICATOR_SUFFIX, mvCol);
                        wrappedMvCol.setHidden(true);
                        wrappedMvCol.setMvIndicatorColumn(true);

                        addColumn(wrappedMvCol);
                        wrappedMvCol.getFieldKey();
                        wrapped.setMvColumnName(wrappedMvCol.getFieldKey());
                    }
                }

                addColumn(wrapped);

                if (isVisibleByDefault(col))
                    defaultVisible.add(FieldKey.fromParts(col.getName()));
            }
        }

        addColumn(Column.DataFileUrl);

        List<FieldKey> vocabularyDomainFields = addVocabularyDomainFields();
        defaultVisible.addAll(vocabularyDomainFields);

        List<FieldKey> calculatedFieldKeys = DomainUtil.getCalculatedFieldsForDefaultView(this);
        defaultVisible.addAll(calculatedFieldKeys);

        addColumn(Column.Properties);

        ColumnInfo colInputs = addColumn(Column.Inputs);
        addMethod("Inputs", new LineageMethod(colInputs, true), Set.of(colInputs.getFieldKey()));

        ColumnInfo colOutputs = addColumn(Column.Outputs);
        addMethod("Outputs", new LineageMethod(colOutputs, false), Set.of(colOutputs.getFieldKey()));

        MutableColumnInfo lineageLookup = ClosureQueryHelper.createAncestorLookupColumnInfo(this, _rootTable.getColumn("rowid"), _dataClass, false);
        addColumn(lineageLookup);

        ActionURL gridUrl = new ActionURL(ExperimentController.ShowDataClassAction.class, getContainer());
        gridUrl.addParameter("rowId", _dataClass.getRowId());
        setGridURL(new DetailsURL(gridUrl));

        ActionURL actionURL = new ActionURL(ExperimentController.ShowDataAction.class, getContainer());
        DetailsURL detailsURL = new DetailsURL(actionURL, Collections.singletonMap("rowId", "rowId"));
        setDetailsURL(detailsURL);

        rowIdCol.setURL(detailsURL);
        nameCol.setURL(detailsURL);

        if (canUserAccessPhi())
        {
            ActionURL deleteUrl = ExperimentController.ExperimentUrlsImpl.get().getDeleteDatasURL(getContainer(), null);
            setDeleteURL(new DetailsURL(deleteUrl));
        }
        else
        {
            setImportURL(LINK_DISABLER);
            setInsertURL(LINK_DISABLER);
            setUpdateURL(LINK_DISABLER);
        }

        setTitleColumn("Name");
        setDefaultVisibleColumns(defaultVisible);

        addExpObjectMethod();
    }

    private void configureAttachmentURL(MutableColumnInfo col)
    {
        ActionURL url = new ActionURL(ExperimentController.DataClassAttachmentDownloadAction.class, getUserSchema().getContainer())
                .addParameter("lsid", "${LSID}")
                .addParameter("name", "${" + PageFlowUtil.encode(col.getName()) + "}");
        if (FileLinkDisplayColumn.AS_ATTACHMENT_FORMAT.equalsIgnoreCase(col.getFormat()))
        {
            col.setURLTarget(null);
        }
        else
        {
            url.addParameter("inline", true);
            col.setURLTarget("_blank");
        }
        col.setURL(StringExpressionFactory.createURL(url));
    }

    @Override
    public void overlayMetadata(Collection<TableType> metadata, UserSchema schema, Collection<QueryException> errors)
    {
        super.overlayMetadata(metadata, schema, errors);

        // Reset URLs in case the XML metadata changed the view/download format option for the file
        for (MutableColumnInfo col : getMutableColumns())
        {
            if (col.getPropertyType() == PropertyType.ATTACHMENT)
            {
                configureAttachmentURL(col);
            }
        }
    }

    private Map<String, DataClassVocabularyProviderProperties> getVocabularyDomainProviders()
    {
        if (_vocabularyDomainProviders != null)
            return _vocabularyDomainProviders;

        TableInfo extTable = _dataClassDataTableSupplier.get();
        _vocabularyDomainProviders = new CaseInsensitiveHashMap<>();

        for (ColumnInfo col : extTable.getColumns())
        {
            String conceptURI = col.getConceptURI();
            if (!StringUtils.isEmpty(conceptURI))
            {
                ConceptURIVocabularyDomainProvider conceptURIVocabularyDomainProvider = PropertyService.get().getConceptUriVocabularyDomainProvider(conceptURI);
                if (conceptURIVocabularyDomainProvider != null)
                {
                    String domainName = conceptURIVocabularyDomainProvider.getDomainName(col.getName(), _dataClass);
                    String domainURI = conceptURIVocabularyDomainProvider.getDomainURI(col.getName(), _dataClass);
                    if (StringUtils.isEmpty(domainName) || StringUtils.isEmpty(domainURI))
                        continue;

                    Domain domain = PropertyService.get().getDomain(getContainer(), domainURI);
                    if (domain == null)
                        continue;

                    String propertyColumnName = getVocabularyDomainColumnName(domain);
                    _vocabularyDomainProviders.put(domainName, new DataClassVocabularyProviderProperties(col.getName(), col.getLabel(), propertyColumnName, conceptURIVocabularyDomainProvider));

                }
            }
        }

        return _vocabularyDomainProviders;
    }

    @Override
    public ColumnInfo getExpObjectColumn()
    {
        var ret = wrapColumn("ExpDataClassTableImpl_object_", _rootTable.getColumn("objectid"));
        ret.setConceptURI(BuiltInColumnTypes.EXPOBJECTID_CONCEPT_URI);
        return ret;
    }

    @Override
    protected PropertyForeignKey getDomainColumnForeignKey(Domain domain)
    {
        return new PropertyForeignKey(_userSchema, getContainerFilter(), domain)
        {
            @Override
            public void decorateColumn(MutableColumnInfo columnInfo, PropertyDescriptor pd)
            {
                super.decorateColumn(columnInfo, pd);
                if (pd.getPropertyType() == PropertyType.ATTACHMENT)
                {
                    columnInfo.setURL(StringExpressionFactory.createURL(
                            new ActionURL(ExperimentController.DataClassAttachmentDownloadAction.class, getContainer())
                                    .addParameter("lsid", "${LSID}")
                                    .addParameter("name", "${" + PageFlowUtil.encode(columnInfo.getName()) + "}")));

                }

                DataClassVocabularyProviderProperties fieldVocabularyDomainProvider = getVocabularyDomainProviders().get(domain.getName());
                if (fieldVocabularyDomainProvider != null)
                    fieldVocabularyDomainProvider.conceptURIVocabularyDomainProvider().decorateColumn(columnInfo, pd, _userSchema.getContainer());
            }

            @Override
            protected @NotNull FieldKey decideColumnName(@NotNull ColumnInfo parent, @NotNull String displayField, @NotNull PropertyDescriptor pd)
            {
                DataClassVocabularyProviderProperties fieldVocabularyDomainProvider = getVocabularyDomainProviders().get(domain.getName());
                if (fieldVocabularyDomainProvider != null)
                    return fieldVocabularyDomainProvider.conceptURIVocabularyDomainProvider().getColumnFieldKey(parent, pd);

                return super.decideColumnName(parent, displayField, pd);
          }

        };
    }

    public String getVocabularyDomainColumnName(Domain domain)
    {
        return domain.getName().replaceAll(" ", "") + domain.getTypeId();
    }

    private List<FieldKey> addVocabularyDomainFields()
    {
        List<FieldKey> domainFields = new ArrayList<>();

        List<? extends Domain> domains = PropertyService.get().getDomains(getContainer(), getUserSchema().getUser(), new VocabularyDomainKind(), true);
        for (Domain domain : domains)
        {
            String columnName = getVocabularyDomainColumnName(domain);
            var col = this.addDomainColumns(domain, columnName);
            col.setLabel(domain.getName());
            col.setDescription("Properties from " + domain.getLabel(getContainer()));

            DataClassVocabularyProviderProperties fieldVocabularyDomainProvider = getVocabularyDomainProviders().get(domain.getName());
            if (fieldVocabularyDomainProvider != null)
            {
                col.setLabel(fieldVocabularyDomainProvider.conceptURIVocabularyDomainProvider().getDomainLabel(fieldVocabularyDomainProvider.sourceColumnLabel()));
                List<FieldKey> fieldKeys = fieldVocabularyDomainProvider.conceptURIVocabularyDomainProvider().addLookupColumns(_dataClass, this, col, fieldVocabularyDomainProvider.sourceColumnName());
                if (fieldKeys != null)
                    domainFields.addAll(fieldKeys);
            }
        }

        return domainFields;
    }

    @NotNull
    @Override
    public SQLFragment getFromSQL(String alias)
    {
        return getFromSQL(alias, null);
    }

    @Override
    public SQLFragment getFromSQLExpanded(String alias, Set<FieldKey> selectedColumns)
    {
        checkReadBeforeExecute();
        TableInfo provisioned = _dataClassDataTableSupplier.get();
        SqlDialect dialect = _rootTable.getSqlDialect();

        Set<String> dataCols = new CaseInsensitiveHashSet(_rootTable.getColumnNameSet());

        // all columns from dataclass property table except key columns
        Set<String> pCols = new CaseInsensitiveHashSet(provisioned.getColumnNameSet());
        pCols.remove("name");
        pCols.remove("rowId");

        boolean hasProvisionedColumns = containsProvisionedColumns(selectedColumns, pCols);

        SQLFragment sql = new SQLFragment();
        sql.unsafeAppend("(SELECT * FROM\n");
        sql.unsafeAppend("(SELECT ");
        SQLFragment.SqlSeparator comma = SQLFragment.sep("", ", ");
        for (String dataCol : dataCols)
        {
            sql.append(comma.next());
            sql.unsafeAppend("d.").appendIdentifier(dialect.makeDatabaseIdentifier(dataCol));
        }

        if (hasProvisionedColumns)
        {
            for (String pCol : pCols)
            {
                sql.append(comma.next());
                sql.append(provisioned.getColumn(pCol).getValueSql("p"));
            }
        }
        sql.unsafeAppend(" FROM ");
        sql.append(_rootTable, "d");
        if (hasProvisionedColumns)
            sql.unsafeAppend(" INNER JOIN ").append(provisioned, "p").unsafeAppend(" ON d.RowId = p.rowId");
        String subAlias = getSqlDialect().truncate(alias + "_dc_sub", 0);
        sql.unsafeAppend(") ").appendIdentifier(subAlias);
        sql.unsafeAppend("\n");

        // WHERE
        Map<FieldKey, ColumnInfo> columnMap = Table.createColumnMap(getFromTable(), getFromTable().getColumns());
        SQLFragment filterFrag = getFilter().getSQLFragment(_rootTable.getSqlDialect(), subAlias, columnMap);
        sql.unsafeAppend("\n").append(filterFrag).unsafeAppend(") ").appendIdentifier(alias);

        return getTransformedFromSQL(sql);
    }

    @Override
    public boolean supportTableRules() // intentional override
    {
        return true;
    }

    @Override
    protected @NotNull TableRules findTableRules()
    {
        return TableRulesManager.get().getTableRules(_dataClass.getContainer(), getUserSchema().getUser(), getUserSchema().getContainer());
    }

    private static final Set<String> DEFAULT_HIDDEN_COLS = new CaseInsensitiveHashSet("Container", "Created", "CreatedBy", "ModifiedBy", "Modified", "Owner", "EntityId", "RowId");

    private boolean isVisibleByDefault(ColumnInfo col)
    {
        return (!col.isHidden() && !col.isUnselectable() && !DEFAULT_HIDDEN_COLS.contains(col.getName()));
    }

    public ExpDataClass getDataClass()
    {
        return _dataClass;
    }

    @Override
    public List<Pair<String, String>> getImportTemplates(ViewContext ctx)
    {
        List<Pair<String, String>> templates = super.getImportTemplates(ctx);

        Set<String> excludeColumns = new HashSet<>();
        for (String vocabularyDomainName : getVocabularyDomainProviders().keySet())
        {
            DataClassVocabularyProviderProperties fieldVocabularyDomainProvider = getVocabularyDomainProviders().get(vocabularyDomainName);
            if (fieldVocabularyDomainProvider != null)
            {
                excludeColumns.addAll(fieldVocabularyDomainProvider.conceptURIVocabularyDomainProvider().getImportTemplateExcludeColumns(fieldVocabularyDomainProvider.vocabularyDomainName()));
            }
        }

        if (!excludeColumns.isEmpty())
        {
            ActionURL url = PageFlowUtil.urlProvider(QueryUrls.class).urlCreateExcelTemplate(ctx.getContainer(), getPublicSchemaName(), getName());
            url.addParameter("headerType", ColumnHeaderType.ImportField.name());
            for (String excludeKey : excludeColumns)
                url.addParameter("excludeColumn", excludeKey);
            url.addParameter("excludeColumn", "Flag");
            url.addParameter("filenamePrefix", this.getName());
            if (templates.getFirst().first.equals(DOWNLOAD_TEMPLATE_LABEL))
                templates.set(0, Pair.of(DOWNLOAD_TEMPLATE_LABEL, url.toString()));
            else
                templates.addFirst(Pair.of(DOWNLOAD_TEMPLATE_LABEL, url.toString()));
        }


        return templates;
    }

    @NotNull
    @Override
    public List<IndexDefinition> getUniqueIndices()
    {
        List<IndexDefinition> indices = new ArrayList<>(super.getUniqueIndices());
        indices.addAll(wrapTableIndices(_dataClassDataTableSupplier.get()));
        return Collections.unmodifiableList(indices);
    }

    @NotNull
    @Override
    public List<IndexDefinition> getAllIndices()
    {
        List<IndexDefinition> indices = new ArrayList<>(super.getAllIndices());
        indices.addAll(wrapTableIndices(_dataClassDataTableSupplier.get()));
        return Collections.unmodifiableList(indices);
    }

    @Override
    public boolean hasDbTriggers()
    {
        return super.hasDbTriggers() || _dataClassDataTableSupplier.get().hasDbTriggers();
    }

    @Override
    public boolean hasPermission(@NotNull UserPrincipal user, @NotNull Class<? extends Permission> perm)
    {
        if (perm == ReadPermission.class)
            return getContainer().hasPermission(user, getReadPermissionClass());
        return super.hasPermission(user, perm);
    }

    /**
     * Issue 49452: Apply the appropriate data class read permission to the container filter so that folder filters
     * do not include unauthorized rows.
     */
    @Override
    protected SimpleFilter.FilterClause getContainerFilterClause(ContainerFilter filter, FieldKey fieldKey)
    {
        return filter.createFilterClause(getSchema(), fieldKey, getReadPermissionClass());
    }

    private @NotNull Class<? extends Permission> getReadPermissionClass()
    {
        return _dataClass != null && _dataClass.isMedia() ? MediaReadPermission.class : DataClassReadPermission.class;
    }

    //
    // UpdatableTableInfo
    //

    @Nullable
    @Override
    public CaseInsensitiveHashMap<String> remapSchemaColumns()
    {
        if (null != getRealTable().getColumn("container") && null != getColumn("folder"))
        {
            CaseInsensitiveHashMap<String> m = new CaseInsensitiveHashMap<>();
            m.put("container", "folder");
            return m;
        }
        return null;
    }

    @Override
    public @Nullable Set<String> getAltMergeKeys(DataIteratorContext context)
    {
        return DATA_CLASS_ALT_MERGE_KEYS;
    }

    @Override
    public @Nullable Set<String> getExistingRecordKeyColumnNames(DataIteratorContext context, Map<String, Integer> colNameMap)
    {
        Set<String> keyColumnNames = new CaseInsensitiveHashSet();

        if (context.getInsertOption().allowUpdate)
        {
            if (context.getInsertOption().updateOnly)
            {
                // For UPDATE: prefer RowId, else require Name (with ClassId)
                if (colNameMap.containsKey(Column.RowId.name()))
                    keyColumnNames.add(Column.RowId.name());
                else if (colNameMap.containsKey(Name.name()))
                {
                    keyColumnNames.add(Column.ClassId.name());
                    keyColumnNames.add(Name.name());
                }
                else
                    throw new IllegalArgumentException("Either RowId or Name is required to update DataClass Data.");
            }
            else
            {
                // For MERGE: use merge keys (ClassId + Name)
                keyColumnNames.addAll(DATA_CLASS_ALT_MERGE_KEYS);
            }
        }

        return keyColumnNames.isEmpty() ? null : keyColumnNames;
    }

    @Override
    public @Nullable Set<String> getExistingRecordSharedKeyColumnNames()
    {
        return CaseInsensitiveHashSet.of(Column.ClassId.name());
    }

    @Override
    @NotNull
    public List<Set<String>> getAdditionalRequiredInsertColumns()
    {
        if (getDataClass() == null)
            return Collections.emptyList();

        try
        {
            return getRequiredParentImportFields(getDataClass().getRequiredImportAliases());
        }
        catch (IOException e)
        {
            return Collections.emptyList();
        }
    }

    @Override
    public DataIteratorBuilder persistRows(DataIteratorBuilder data, DataIteratorContext context)
    {
        TableInfo propertiesTable = _dataClassDataTableSupplier.get();
        try
        {
            PersistDataIteratorBuilder step0 = new ExpDataIterators.PersistDataIteratorBuilder(data, this, propertiesTable, _dataClass, getUserSchema().getContainer(), getUserSchema().getUser(), _dataClass.getImportAliases());
            ExperimentServiceImpl experimentServiceImpl = ExperimentServiceImpl.get();
            final var scope = propertiesTable.getSchema().getScope();
            SearchService.TaskIndexingQueue queue = SearchService.get().defaultTask().getQueue(getContainer(), SearchService.PRIORITY.modified);
            step0.setIndexFunction(searchIndexDataKeys -> scope.addCommitTask(() ->
            {
                List<Long> orderedRowIds = searchIndexDataKeys.orderedRowIds();
                // Issue 51263: order by RowId to reduce deadlock
                ListUtils.partition(orderedRowIds, 100).forEach(sublist ->
                        queue.addRunnable((q) ->
                                scope.executeWithRetryReadOnly(tx -> {
                                    for (ExpDataImpl expData : experimentServiceImpl.getExpDatas(sublist))
                                        expData.index(q, this);
                                    return (Void) null;
                                }))
                );

                List<String> lsids = searchIndexDataKeys.lsids();
                ListUtils.partition(lsids, 100).forEach(sublist ->
                        queue.addRunnable((q) ->
                                scope.executeWithRetryReadOnly(tx -> {
                                    for (ExpDataImpl expData : experimentServiceImpl.getExpDatasByLSID(sublist))
                                        expData.index(q, this);
                                    return (Void) null;
                                }))
                );

            }, DbScope.CommitTaskOption.POSTCOMMIT));


            DataIteratorBuilder builder = LoggingDataIterator.wrap(step0);
            UserSchema userSchema = getUserSchema();
            builder = LoggingDataIterator.wrap(new AliasDataIteratorBuilder(builder, userSchema.getContainer(), userSchema.getUser(), ExperimentService.get().getTinfoDataAliasMap(), _dataClass, false));
            WorkflowService workService = WorkflowService.get();
            if (workService != null)
            {
                Long actionId = (Long) context.getConfigParameter(WorkflowService.WorkflowConfigs.ActionId);
                if (context.getInsertOption().allowUpdate)
                    workService.checkSourceUpdate(actionId);
                else if (actionId != null)
                {
                    if (workService.actionWillAddSources(actionId))
                        builder = workService.getSourceCreationDataIteratorBuilder(builder, userSchema.getContainer(), userSchema.getUser());

                    builder = workService.getActionAuditDataIteratorBuilder(builder, userSchema.getContainer(), userSchema.getUser());
                }
            }
            return builder;
        }
        catch (IOException e)
        {
            throw new UncheckedIOException(e);
        }
    }

    private class PreTriggerDataIteratorBuilder implements DataIteratorBuilder
    {
        private static final int BATCH_SIZE = 100;

        private DataIteratorContext _context;
        private final DataIteratorBuilder _in;

        public PreTriggerDataIteratorBuilder(@NotNull DataIteratorBuilder in, DataIteratorContext context)
        {
            _context = context;
            _in = in;
        }

        private static boolean isReservedHeader(String name)
        {
            for (ExpDataTable.Column column : ExpDataTable.Column.values()) // use ExpDataTable instead of ExpDataClassDataTable for a larger set of reserved fields
            {
                if (column.name().equalsIgnoreCase(name))
                    return !ALLOWED_IMPORT_HEADERS.contains(column.name().toLowerCase());
            }
            return false;
        }

        @Override
        public DataIterator getDataIterator(DataIteratorContext context)
        {
            _context = context;
            return DataIteratorUtil.wrapOrClose(_in, context, input -> build(input, context));
        }

        /** Returning null here (after adding an error) or throwing leaves `input` to be closed by wrapOrClose. */
        private DataIterator build(DataIterator input, DataIteratorContext context)
        {
            boolean isMerge = context.getInsertOption() == QueryUpdateService.InsertOption.MERGE;
            boolean isUpdate = context.getInsertOption() == QueryUpdateService.InsertOption.UPDATE;

            var drop = new CaseInsensitiveHashSet();
            var keysCheck = new CaseInsensitiveHashSet();
            for (int i = 1; i <= input.getColumnCount(); i++)
            {
                String name = input.getColumnInfo(i).getName();

                boolean isContainerField = name.equalsIgnoreCase("Container") || name.equalsIgnoreCase("Folder");
                if (isContainerField)
                {
                    drop.add(name);
                    continue;
                }

                if (ExpDataTable.Column.Name.name().equalsIgnoreCase(name))
                {
                    keysCheck.add(ExpDataTable.Column.Name.name());
                }
                else if (isReservedHeader(name))
                {
                    if (ExpDataTable.Column.RowId.name().equalsIgnoreCase(name))
                    {
                        keysCheck.add(ExpDataTable.Column.RowId.name());
                        if (isUpdate)
                            continue;

                        if (isMerge)
                        {
                            context.getErrors().addRowError(new ValidationException("RowId is not accepted when merging data. Specify only the data name instead.", Column.RowId.name()));
                            return null;
                        }
                    }

                    if (ExpDataTable.Column.LSID.name().equalsIgnoreCase(name))
                        keysCheck.add(ExpDataTable.Column.LSID.name());
                    drop.add(name);
                }

                else if (Column.ClassId.name().equalsIgnoreCase(name))
                    drop.add(name);
            }

            if ((isMerge || isUpdate) && keysCheck.size() == 1 && keysCheck.contains(LSID.name()))
            {
                String message = String.format("LSID is no longer accepted as a key for data %s. Specify a RowId or Name instead.", isMerge ? "merge" : "update");
                context.getErrors().addRowError(new ValidationException(message, LSID.name()));
                return null;
            }

            if (!drop.isEmpty())
                input = new DropColumnsDataIterator(input, drop);

            final Container c = getContainer();
            final ExperimentService svc = ExperimentService.get();

            SimpleTranslator step0 = new SimpleTranslator(input, context);
            step0.setDebugName("step0");

            TableInfo expData = svc.getTinfoData();

            // Ensure we have a dataClass column and it is of the right value
            ColumnInfo classIdCol = expData.getColumn("classId");
            step0.addColumn(classIdCol, new SimpleTranslator.ConstantColumn(_dataClass.getRowId()));

            // Ensure we have a cpasType column and it is of the right value
            ColumnInfo cpasTypeCol = expData.getColumn("cpasType");
            step0.addColumn(cpasTypeCol, new SimpleTranslator.ConstantColumn(_dataClass.getLSID()));

            Map<String, Integer> columnNameMap = DataIteratorUtil.createColumnNameMap(input);

            if (context.getInsertOption() == QueryUpdateService.InsertOption.UPDATE)
            {
                String keyColumnAlias = getKeyColumnAliasForUpdate(expData, columnNameMap);
                if (keyColumnAlias == null)
                {
                    context.getErrors().addRowError(new ValidationException(String.format(DUPLICATE_COLUMN_IN_DATA_ERROR, ExpDataTable.Column.RowId.name())));
                    return null;
                }

                boolean shouldAddLsidColumn = getCustomTableConfigBoolean(ExperimentService.QueryOptions.AddLsidColForDataClassUpdate);

                // add lsid column (for Attachment) but need to re-query it
                boolean hasAttachmentCol = false;
                if (!shouldAddLsidColumn)
                {
                    for (String columnName : columnNameMap.keySet())
                    {
                        ColumnInfo checkAttachmentCol = getColumn(columnName);
                        if (checkAttachmentCol != null)
                        {
                            if (checkAttachmentCol.getPropertyType() == PropertyType.ATTACHMENT)
                            {
                                hasAttachmentCol = true;
                                break;
                            }
                        }
                    }
                }

                if (shouldAddLsidColumn || hasAttachmentCol)
                {
                    step0.addNullColumn(Column.LSID.name(), JdbcType.VARCHAR);
                    step0.selectAll();
                    DataIterator updateStep1 = applyDataClassTransformer(step0, columnNameMap, context);
                    if (context.getErrors().hasErrors())
                        return null;
                    var added = new DataClassUpdateAddColumnsDataIterator(new CachingDataIterator(updateStep1), context, expData, c ,_dataClass.getRowId(), keyColumnAlias);
                    return LoggingDataIterator.wrap(added);
                }

                step0.selectAll();
                DataIterator updateStep1 = applyDataClassTransformer(step0, columnNameMap, context);
                if (context.getErrors().hasErrors())
                    return null;
                return LoggingDataIterator.wrap(updateStep1);
            }

            step0.selectAll(Sets.newCaseInsensitiveHashSet("lsid", "dataClass", "genId")); //TODO can this be moved up?

            // Ensure we have a name column -- makes the NameExpressionDataIterator easier
            if (!columnNameMap.containsKey("name"))
            {
                ColumnInfo nameCol = expData.getColumn("name");
                step0.addColumn(nameCol, (Supplier<String>)() -> null);
            }

            if (Boolean.TRUE.equals(context.getSelectIds()) && !columnNameMap.containsKey(RowId.name()))
            {
                step0.addNullColumn(RowId.name(), JdbcType.INTEGER);
            }

            ColumnInfo lsidCol = expData.getColumn("lsid");

            // TODO: validate dataFileUrl column, it will be saved later

            // Generate LSID before inserting
            step0.addColumn(lsidCol, (Supplier<String>) () -> svc.generateGuidLSID(c, ExpData.class));

            // auto gen a sequence number for genId - reserve BATCH_SIZE numbers at a time so we don't select the next sequence value for every row
            ColumnInfo genIdCol = _dataClass.getTinfo().getColumn(FieldKey.fromParts("genId"));
            final int batchSize = _context.getInsertOption().batch ? BATCH_SIZE : 1;
            step0.addSequenceColumn(genIdCol, _dataClass.getContainer(), ExpDataClassImpl.SEQUENCE_PREFIX, _dataClass.getRowId(), batchSize, _dataClass.getMinGenId());

            DataIteratorBuilder step1 = applyDataClassTransformer(step0, columnNameMap, context);
            if (context.getErrors().hasErrors())
                return null;

            // Table Counters
            ExpDataClassDataTableImpl queryTable = ExpDataClassDataTableImpl.this;
            var counterDIB = ExpDataIterators.CounterDataIteratorBuilder.create(step1, _dataClass.getContainer(), queryTable, ExpDataClassImpl.SEQUENCE_PREFIX, _dataClass.getRowId());
            DataIterator di;

            // Generate names
            if (_dataClass.getNameExpression() != null)
            {
                step0.addColumn(new BaseColumnInfo("nameExpression", JdbcType.VARCHAR), (Supplier<String>) _dataClass::getNameExpression);

                // Don't create CounterDataIterator until 'nameExpression' has been added
                di = LoggingDataIterator.wrap(counterDIB.getDataIterator(context));

//              CoerceDataIterator to handle the lookup/alternatekeys functionality of loadRows(),
//              TODO check if this covers all the functionality, in particular how is alternateKeyCandidates used?
                di = LoggingDataIterator.wrap(new CoerceDataIterator(di, context, ExpDataClassDataTableImpl.this, false));
                context.setWithLookupRemapping(false);
                TableInfo dataClassTInfo = ExpDataClassDataTableImpl.this;
                if (c.hasProductFolders() && !c.isProject())
                {
                    // Issue 46939: Naming Patterns for Not Working in Sub Projects
                    User user = getUserSchema().getUser();
                    ContainerFilter cf = new ContainerFilter.CurrentPlusProjectAndShared(c, user); // use lookup CF
                    dataClassTInfo = QueryService.get().getUserSchema(user, c, "exp.data").getTable(getName(), cf);
                }

                Map<String, String> importAliasMap = null;
                try
                {
                    importAliasMap = _dataClass.getImportAliases();
                }
                catch (IOException e)
                {
                    // do nothing
                }
                Map<String, String> finalImportAliasMap = importAliasMap;
                di = LoggingDataIterator.wrap(new NameExpressionDataIterator(di, context, dataClassTInfo, getContainer(), _dataClass.getMaxDataCounterFunction(), DATA_COUNTER_SEQ_PREFIX + _dataClass.getRowId() + "-", importAliasMap)
                        .setAllowUserSpecifiedNames(NameExpressionOptionService.get().getAllowUserSpecificNamesValue(getContainer()))
                        .addExtraPropsFn(() -> {
                            Map<String, Object> props = new HashMap<>();
                            props.put(PARENT_IMPORT_ALIAS_MAP_PROP, finalImportAliasMap);
                            props.put(NameExpressionOptionService.FOLDER_PREFIX_TOKEN, StringUtils.trimToEmpty(NameExpressionOptionService.get().getExpressionPrefix(c)));

                            return props;
                        })
                );
            }
            else
            {
                di = counterDIB.getDataIterator(context);
            }

            return LoggingDataIterator.wrap(di.getDataIterator(context));
        }

        private DataIterator applyDataClassTransformer(SimpleTranslator step0, Map<String, Integer> columnNameMap, DataIteratorContext context)
        {
            DataClassDataIteratorTransformer transformer = ExperimentService.get().getDataClassDataIteratorTransformer(_dataClass.getName());
            if (transformer == null || !transformer.prepareTranslator(step0, columnNameMap, context))
                return step0;

            return LoggingDataIterator.wrap(transformer.wrapDataIterator(step0, context));
        }
    }

    @Nullable
    @Override
    public QueryUpdateService getUpdateService()
    {
        return new DataClassDataUpdateService(this);
    }

    class DataClassDataUpdateService extends DefaultQueryUpdateService
    {
        IntegerConverter _converter = new IntegerConverter();
        final ExpDataClassDataTableImpl _expDataClassDataTableImpl;

        public DataClassDataUpdateService(ExpDataClassDataTableImpl table)
        {
            super(table, table.getRealTable());
            _expDataClassDataTableImpl = table;
            // Note that this class actually overrides createImportDIB(), so currently we're not looking at this flag.
            _enableExistingRecordsDataIterator = false;
        }

        @Override
        protected PartitionKeyColumns getPartitionKeyColumns()
        {
            return new PartitionKeyColumns(ExpDataTable.Column.RowId.name(), ExpDataTable.Column.Name.name());
        }

        @Override
        protected DataIteratorBuilder preTriggerDataIterator(DataIteratorBuilder in, DataIteratorContext context)
        {
            return new PreTriggerDataIteratorBuilder(in, context);
        }

        @Override
        public int importRows(User user, Container container, DataIteratorBuilder rows, BatchValidationException errors, @Nullable Map<Enum,Object> configParameters, Map<String, Object> extraScriptContext)
        {
            return _importRowsUsingDIB(user, container, rows, null, getDataIteratorContext(errors, InsertOption.IMPORT, configParameters), extraScriptContext);
        }

        @Override
        public int mergeRows(User user, Container container, DataIteratorBuilder rows, BatchValidationException errors, @Nullable Map<Enum, Object> configParameters, Map<String, Object> extraScriptContext)
        {
            return _importRowsUsingDIB(user, container, rows, null, getDataIteratorContext(errors, InsertOption.MERGE, configParameters), extraScriptContext);
        }

        @Override
        public Map<String, Object> moveRows(User user, Container container, Container targetContainer, List<Map<String, Object>> rows, BatchValidationException errors, @Nullable Map<Enum, Object> configParameters, @Nullable Map<String, Object> extraScriptContext) throws BatchValidationException, QueryUpdateServiceException
        {
            Map<String, Integer> allContainerResponse = new HashMap<>();

            AuditBehaviorType auditType = configParameters != null ? (AuditBehaviorType) configParameters.get(DetailedAuditLogDataIterator.AuditConfigs.AuditBehavior) : null;
            String auditUserComment = configParameters != null ? (String) configParameters.get(DetailedAuditLogDataIterator.AuditConfigs.AuditUserComment) : null;

            Map<Container, List<ExpData>> containerObjects = getDataClassObjectsForMoveRows(targetContainer, rows, errors);
            if (!errors.hasErrors() && containerObjects != null)
            {
                for (Container c : containerObjects.keySet())
                {
                    if (!c.hasPermission(user, MoveEntitiesPermission.class))
                        throw new UnauthorizedException("You do not have permission to move sources out of '" + c.getName() + "'.");

                    try
                    {
                        Map<String, Integer> response = ExperimentServiceImpl.get().moveDataClassObjects(containerObjects.get(c), c, targetContainer, user, errors, auditUserComment, auditType);
                        incrementCounts(allContainerResponse, response);
                    }
                    catch (ExperimentException e)
                    {
                        throw new QueryUpdateServiceException(e);
                    }
                }

                SimpleMetricsService.get().increment(ExperimentMetricArea.MOVE_ENTITIES, "sources");
            }
            return new HashMap<>(allContainerResponse);
        }


        private Map<Container, List<ExpData>> getDataClassObjectsForMoveRows(Container targetContainer, List<Map<String, Object>> rows, BatchValidationException errors)
        {
            Set<Long> dataIds = rows.stream().map(row -> MapUtils.getLong(row,RowId.name())).collect(Collectors.toSet());
            if (dataIds.isEmpty())
            {
                errors.addRowError(new ValidationException("Source IDs must be specified for the move operation."));
                return null;
            }

            List<? extends ExpData> dataClassObjects = ExperimentServiceImpl.get().getExpDatas(dataIds);
            if (dataClassObjects.size() != dataIds.size())
            {
                errors.addRowError(new ValidationException("Unable to find all sources for the move operation."));
                return null;
            }

            // Filter out materials already in the target container
            dataClassObjects = dataClassObjects
                    .stream().filter(dataObject -> dataObject.getContainer().getEntityId() != targetContainer.getEntityId()).toList();

            Map<Container, List<ExpData>> containerObjects = new HashMap<>();
            dataClassObjects.forEach(dataClassObject -> {
                if (!containerObjects.containsKey(dataClassObject.getContainer()))
                    containerObjects.put(dataClassObject.getContainer(), new ArrayList<>());
                containerObjects.get(dataClassObject.getContainer()).add(dataClassObject);
            });

            return containerObjects;
        }

        @Override
        public List<Map<String, Object>> insertRows(User user, Container container, List<Map<String, Object>> rows, BatchValidationException errors, @Nullable Map<Enum, Object> configParameters, Map<String, Object> extraScriptContext)
        {
            InsertOption insertOption = InsertOption.INSERT;
            // allow caller to use InsertOption.IMPORT to useImportAliases
            if (configParameters != null && configParameters.get(AbstractQueryImportAction.Params.insertOption) instanceof InsertOption option)
                insertOption = option;
            return super._insertRowsUsingDIB(user, container, rows, getDataIteratorContext(errors, insertOption, configParameters), extraScriptContext);
        }

        @Override
        public Map<Integer, Map<String, Object>> getExistingRows(User user, Container container, Map<Integer, Map<String, Object>> keys, boolean verifyNoCrossFolderData, boolean verifyExisting, @Nullable Set<String> columns) throws SQLException, QueryUpdateServiceException, InvalidKeyException
        {
            Map<Integer, Map<String, Object>> dataRows = super.getExistingRows(user, container, keys, verifyNoCrossFolderData, verifyExisting, columns);
            boolean hasParentInput = false;
            if (_dataClass != null && columns != null && !columns.isEmpty())
            {
                try
                {
                    Map<String, String> importAliases = _dataClass.getImportAliases();
                    for (String col : columns)
                    {
                        if (ExperimentService.isInputOutputColumn(col) || Strings.CI.equals("parent",col) || importAliases.containsKey(col))
                        {
                            hasParentInput = true;
                            break;
                        }
                    }
                }
                catch (IOException ignored)
                {
                }
            }

            if (!hasParentInput)
                return dataRows;

            Set<String> lsids = new HashSet<>();
            for (Map<String, Object> dataRow : dataRows.values())
                lsids.add((String) dataRow.get("lsid"));
            List<ExpDataImpl> seeds = ExperimentServiceImpl.get().getExpDatasByLSID(lsids);

            ExperimentServiceImpl.get().addRowsParentsFields(new HashSet<>(seeds), dataRows, user, container);

            return dataRows;
        }

        @Override
        protected Map<String, Object> getRow(User user, Container container, Map<String, Object> keys) throws InvalidKeyException, SQLException
        {
            return getRow(user, container, keys, false);
        }

        @Override
        public List<Map<String, Object>> deleteRows(User user, Container container, List<Map<String, Object>> keys, @Nullable Map<Enum, Object> configParameters, @Nullable Map<String, Object> extraScriptContext)
                throws QueryUpdateServiceException, SQLException, InvalidKeyException, BatchValidationException
        {
            verifyNoCrossFolderDeletes(user, container, keys);
            return super.deleteRows(user, container, keys, configParameters, extraScriptContext);
        }

        /**
         * GH Issue 1809: getRow() is scoped to the request folder, so a row in another folder would be dropped from the
         * delete without a word. Report those rows instead. Delete only -- the shared lookup path keeps its old behavior.
         */
        private void verifyNoCrossFolderDeletes(User user, Container container, List<Map<String, Object>> keys)
                throws BatchValidationException
        {
            Set<Long> rowIds = new HashSet<>();
            Set<String> lsids = new HashSet<>();
            Set<String> names = new HashSet<>();
            List<Object> keyValues = new ArrayList<>(keys.size());
            for (Map<String, Object> key : keys)
            {
                Map<String, Object> aliased = new CaseInsensitiveHashMap<>(key);
                aliasColumns(_columnMapping, aliased);
                Long rowId = (Long) JdbcType.BIGINT.convert(aliased.get(Column.RowId.name()));
                String lsid = (String) JdbcType.VARCHAR.convert(aliased.get(Column.LSID.name()));
                String name = (String) JdbcType.VARCHAR.convert(aliased.get(Name.name()));
                if (null != rowId)
                    rowIds.add(rowId);
                else if (null != lsid)
                    lsids.add(lsid);
                else if (null != name)
                    names.add(name);
                keyValues.add(rowId != null ? rowId : (lsid != null ? lsid : name));
            }

            // exp.data carries no container filter, so rows the user cannot read are found here and reported rather than dropped
            Map<Object, Container> containersByKey = new HashMap<>();
            selectDataContainers(Column.RowId, rowIds, false, containersByKey);
            selectDataContainers(Column.LSID, lsids, false, containersByKey);
            selectDataContainers(Column.Name, names, true, containersByKey);

            BatchValidationException errors = new BatchValidationException();
            for (int i = 0; i < keys.size(); i++)
            {
                // absent means no such row anywhere, which super.deleteRows already ignores
                Container rowContainer = containersByKey.get(keyValues.get(i));
                if (null == rowContainer || container.equals(rowContainer))
                    continue;

                // only name a folder the user is allowed to see
                String where = rowContainer.hasPermission(user, getReadPermissionClass()) ? rowContainer.getPath() : "another folder";
                ValidationException vex = new ValidationException("Data is from a different folder: " + where + ".");
                errors.addRowError(vex.fillIn(getQueryTable().getPublicSchemaName(), getQueryTable().getName(), keys.get(i), i));
            }
            if (errors.hasErrors())
                throw errors;
        }

        /** exp.data enforces UNIQUE(classId, name), so every key type resolves to at most one row. */
        private <T> void selectDataContainers(Column keyColumn, Collection<T> values, boolean scopeToDataClass, Map<Object, Container> containersByKey)
        {
            if (values.isEmpty())
                return;

            SimpleFilter filter = new SimpleFilter(FieldKey.fromParts(keyColumn.name()), values, CompareType.IN);
            if (scopeToDataClass)
                filter.addCondition(FieldKey.fromParts("ClassId"), _dataClass.getRowId());

            new TableSelector(ExperimentService.get().getTinfoData(),
                    CaseInsensitiveHashSet.of(keyColumn.name(), "Container"), filter, null)
                    .forEachMap(row -> {
                        Container c = ContainerManager.getForId((String) row.get("Container"));
                        if (null == c)
                            return;
                        // exp.data.RowId comes back as Integer; the keys were converted to Long
                        Object keyValue = Column.RowId == keyColumn ? JdbcType.BIGINT.convert(row.get(keyColumn.name())) : row.get(keyColumn.name());
                        containersByKey.put(keyValue, c);
                    });
        }

        @Override
        public List<Map<String, Object>> getRows(User user, Container container, List<Map<String, Object>> keys)
                throws SQLException, InvalidKeyException
        {
            if (!hasPermission(user, ReadPermission.class))
                throw new UnauthorizedException("You do not have permission to read data from this table.");

            List<Map<String, Object>> result = new ArrayList<>(keys.size());
            for (Map<String, Object> row : keys)
            {
                Map<String, Object> materialMap = getDataMap(row, user, container, true, false);
                if (materialMap != null)
                    result.add(materialMap);
            }
            return result;
        }

        /* This class overrides getRow() in order to support getRow() using "rowid" or "lsid" */
        @Override
        protected Map<String, Object> getRow(User user, Container container, Map<String, Object> keys, boolean allowCrossContainer) throws InvalidKeyException, SQLException
        {
            aliasColumns(_columnMapping, keys);

            Long rowId = (Long)JdbcType.BIGINT.convert(keys.get(Column.RowId.name()));
            String lsid = (String)JdbcType.VARCHAR.convert(keys.get(Column.LSID.name()));
            String name = (String)JdbcType.VARCHAR.convert(keys.get(Name.name()));

            if (null == rowId && null == lsid && null == name)
                throw new InvalidKeyException("Value must be supplied for key field 'rowid' or 'lsid' or 'name'", keys);

            return getDataMap(keys, user, container, allowCrossContainer, true);
        }

        @Override
        protected Map<String, Object> _select(Container container, Object[] keys) throws ConversionException
        {
            throw new IllegalStateException();
        }

        @Nullable protected Map<String, Object> getDataMap(Map<String, Object> keys, User user, Container container, boolean allowCrossContainer, boolean addInputs) throws SQLException, InvalidKeyException
        {
            Long rowId = (Long)JdbcType.BIGINT.convert(keys.get(Column.RowId.name()));
            String lsid = (String)JdbcType.VARCHAR.convert(keys.get(Column.LSID.name()));
            String name = (String)JdbcType.VARCHAR.convert(keys.get(Name.name()));
            Long classId = (Long)JdbcType.BIGINT.convert(keys.get(Column.ClassId.name()));

            if (classId == null)
                classId = _dataClass.getRowId();

            if (null == rowId && null == lsid && null == name)
                return null;

            // Issue 52886: Use queryTable here, not raw database table, so the rows are from the user schema with names
            // as expected to match row inserts and other querySchema data
            SimpleFilter filter = new SimpleFilter();
            if (null != rowId)
                filter.addCondition(Column.ClassId.fieldKey(), classId)
                        .addCondition(Column.RowId.fieldKey(), rowId);
            else if (null != lsid)
                filter.addCondition(Column.LSID.fieldKey(), lsid);
            else
                filter.addCondition(Column.ClassId.fieldKey(), classId)
                        .addCondition(Column.Name.fieldKey(), name);
            if (!allowCrossContainer)
                filter.addCondition(Column.Folder.fieldKey(), container.getEntityId());

            TableInfo queryTable = getQueryTable();
            TableSelector selector = new TableSelector(queryTable, filter, null);

            Map<String, Object> dataRow = null;
            try (var results = selector.getResults()) {
                if (results.next())
                {
                    dataRow = FieldKeyRowMap.toNameMap(results.getFieldKeyRowMap());
                }
            }

            if (dataRow == null && allowCrossContainer)
            {
                // data not found from queryTable but exist in exp.data, which happens when users lack of permission to data's container
                if (new TableSelector(ExperimentService.get().getTinfoData(), Collections.singleton(ExpDataTable.Column.RowId.name()), filter, null).exists())
                {
                    String keyDisplay = name != null ? name : (rowId != null ? "{RowId=" + rowId + "}" : lsid);
                    throw new InvalidKeyException("Data does not exist in " + container.getName() + ": '" + keyDisplay + "'.");
                }
            }

            if (!addInputs)
                return dataRow;

            ExperimentService experimentService = ExperimentService.get();
            ExpData seed = null;
            if (lsid != null && (rowId == null || rowId <= 0))
                seed = experimentService.getExpData(lsid);
            else if (rowId != null && rowId > 0)
                seed = experimentService.getExpData(_dataClass, rowId);
            else if (name != null)
                seed = experimentService.getExpData(_dataClass, name);
            if (null == seed)
                return dataRow;

            ExperimentServiceImpl.get().addParentsFields(seed, dataRow, user, container);

            return dataRow;
        }


        @Override
        protected Map<String, Object> updateRow(User user, Container container, Map<String, Object> row, @NotNull Map<String, Object> oldRow, boolean allowOwner, boolean retainCreation)
        {
            throw new UnsupportedOperationException("updateRow() is no longer supported for dataclass");
        }

        @Override
        protected Map<String, Object> _update(User user, Container c, Map<String, Object> row, Map<String, Object> oldRow, Object[] keys)
        {
            throw new UnsupportedOperationException("_update() is no longer supported for dataclass");
        }

        @Override
        public List<Map<String, Object>> updateRows(User user, Container container, List<Map<String, Object>> rows, List<Map<String, Object>> oldKeys, BatchValidationException errors, @Nullable Map<Enum, Object> configParameters, Map<String, Object> extraScriptContext) throws BatchValidationException
        {
            if (rows == null || rows.isEmpty())
                return Collections.emptyList();

            List<Map<String, Object>> results;
            Map<Enum, Object> finalConfigParameters = configParameters == null ? new HashMap<>() : configParameters;
            recordDataIteratorUsed(finalConfigParameters);

            try
            {
                results = getSchema().getScope().executeWithRetry(tx ->
                        updateRowsUsingPartitionedDIB(tx, user, container, rows, errors, finalConfigParameters, extraScriptContext));
            }
            catch (DbScope.RetryPassthroughException retryException)
            {
                retryException.rethrow(BatchValidationException.class);
                throw retryException.throwRuntimeException();
            }

            return results;
        }

        @Override
        protected void _delete(Container c, Map<String, Object> row) throws InvalidKeyException
        {
            String lsid = (String)row.get("lsid");
            if (lsid == null)
                throw new InvalidKeyException("lsid required to delete row");

            // NOTE: The provisioned table row will be deleted in ExperimentServiceImpl.deleteDataByRowIds()
            //Table.delete(getDbTable(), new SimpleFilter(FieldKey.fromParts("lsid"), lsid));
            ExpData data = ExperimentService.get().getExpData(lsid);
            data.delete(getUserSchema().getUser());

            ExperimentServiceImpl.get().deleteDataClassAttachments(c, Collections.singletonList(lsid));
        }

        @Override
        protected int truncateRows(User user, Container container)
        {
            return ExperimentServiceImpl.get().truncateDataClass(_dataClass, user, container, null);
        }

        @Override
        protected Domain getDomain()
        {
            return _dataClass.getDomain();
        }

        @Override
        public void configureDataIteratorContext(DataIteratorContext context)
        {
            if (context.getInsertOption().allowUpdate)
                context.putConfigParameter(QueryUpdateService.ConfigParameters.CheckForCrossProjectData, true);
            if (context.getInsertOption() == InsertOption.IMPORT || context.getInsertOption() == InsertOption.MERGE)
                context.setSelectIds(true); // select rowId because provisioned expdataclass.rowId and QueryUpdateAuditEvent.rowPk needs actual rowId
            else if (context.getSelectIds() == null && context.getInsertOption() == InsertOption.UPDATE)
                context.setSelectIds(false); // for update, don't add RowId if it wasn't in the input (without setSelectIds(false), rowId col will be added if table.hasTriggers by TableInsertUpdateDataIterator
        }

        @Override
        protected void preImportDIBValidation(@Nullable DataIteratorBuilder in, @Nullable Collection<String> inputColumns)
        {
            ExperimentServiceImpl.get().checkDuplicateParentColumns(in, inputColumns, _dataClass);
        }

        @Override
        public DataIteratorBuilder createImportDIB(User user, Container container, DataIteratorBuilder data, DataIteratorContext context)
        {
            StandardDataIteratorBuilder standard = StandardDataIteratorBuilder.forInsert(getQueryTable(), data, container, user, context);
            DataIteratorBuilder dib = ((UpdateableTableInfo)getQueryTable()).persistRows(standard, context);
            dib = AttachmentDataIterator.getAttachmentDataIteratorBuilder(getQueryTable(), dib, user, context.getInsertOption().batch ? getAttachmentDirectory() : null,
                    container, getAttachmentParentFactory(), FieldKey.fromParts(Column.LSID));

            dib = getConceptURIVocabularyDomainDataIteratorBuilder(user, container, dib);

            dib = DetailedAuditLogDataIterator.getDataIteratorBuilder(getQueryTable(), dib, context.getInsertOption(), user, container, null);

            return dib;
        }

        private DataIteratorBuilder getConceptURIVocabularyDomainDataIteratorBuilder(User user, Container container, DataIteratorBuilder data)
        {
            for (DomainProperty property : getDomain().getProperties())
            {
                if (StringUtils.isEmpty(property.getConceptURI()))
                    continue;

                ConceptURIVocabularyDomainProvider conceptURIVocabularyDomainProvider = PropertyService.get().getConceptUriVocabularyDomainProvider(property.getConceptURI());

                if (conceptURIVocabularyDomainProvider != null)
                    return conceptURIVocabularyDomainProvider.getDataIteratorBuilder(data, _dataClass, getAttachmentParentFactory(), container, user);
            }

            return data;
        }

        @Override
        protected AttachmentParentFactory getAttachmentParentFactory()
        {
            return (entityId, c) -> new ExpDataClassAttachmentParent(c, Lsid.parse(entityId));
        }

    }
}
