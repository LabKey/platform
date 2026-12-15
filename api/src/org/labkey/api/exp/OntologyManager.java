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
package org.labkey.api.exp;

import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.cache.BlockingCache;
import org.labkey.api.cache.Cache;
import org.labkey.api.cache.CacheLoader;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.collections.CaseInsensitiveMapWrapper;
import org.labkey.api.collections.IntHashMap;
import org.labkey.api.data.BatchSize;
import org.labkey.api.data.BeanObjectFactory;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.ColumnRenderPropertiesImpl;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.ConditionalFormat;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.ConvertHelper;
import org.labkey.api.data.DatabaseCache;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.DbSchemaType;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.DbScope.Transaction;
import org.labkey.api.data.ExceptionFramework;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.MultiChoice;
import org.labkey.api.data.MvUtil;
import org.labkey.api.data.ObjectFactory;
import org.labkey.api.data.Parameter;
import org.labkey.api.data.ParameterMapStatement;
import org.labkey.api.data.RemapCache;
import org.labkey.api.data.RuntimeSQLException;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SchemaNameCache;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.StatementUtils;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.data.UpdateableTableInfo;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.dataiterator.DataIterator;
import org.labkey.api.dataiterator.DataIteratorContext;
import org.labkey.api.dataiterator.DataIteratorUtil;
import org.labkey.api.dataiterator.MapDataIterator;
import org.labkey.api.defaults.DefaultValueService;
import org.labkey.api.exceptions.OptimisticConflictException;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.StorageProvisioner;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.PropertyValidatorDef;
import org.labkey.api.exp.property.Lookup;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.exp.property.SystemProperty;
import org.labkey.api.exp.property.ValidatorContext;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.PropertyValidationError;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.SchemaKey;
import org.labkey.api.query.ValidationError;
import org.labkey.api.query.ValidationException;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.test.TestTimeout;
import org.labkey.api.test.TestWhen;
import org.labkey.api.util.CPUTimer;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.HtmlStringBuilder;
import org.labkey.api.util.Pair;
import org.labkey.api.util.ResultSetUtil;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.TestContext;
import org.labkey.api.view.HttpView;

import java.sql.Array;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static java.util.Collections.emptySet;
import static java.util.Collections.unmodifiableCollection;
import static java.util.Collections.unmodifiableList;
import static java.util.Collections.unmodifiableMap;
import static java.util.stream.Collectors.joining;
import static org.labkey.api.data.BatchSize.Kind.ROWS;
import static org.labkey.api.util.IntegerUtils.asLong;

/**
 * Lots of static methods for dealing with domains and property descriptors. Tends to operate primarily on the bean-style
 * classes like {@link PropertyDescriptor} and {@link DomainDescriptor}. When possible, it's usually preferable to use
 * {@link PropertyService}, {@link Domain}, and {@link DomainProperty} instead as they tend to provide higher-level
 * abstractions.
 */
public class OntologyManager
{
    private static final Logger _log = LogManager.getLogger(OntologyManager.class);
    private static final Cache<PropertyMapKey, Map<String, ObjectProperty>> PROPERTY_MAP_CACHE = DatabaseCache.get(PropertyMapKey.class, getExpSchema().getScope(), 100000, "Property maps", new PropertyMapCacheLoader());
    private static final BlockingCache<String, Long> OBJECT_ID_CACHE = DatabaseCache.get(String.class, getExpSchema().getScope(), 2000, "ObjectIds", new ObjectIdCacheLoader());
    // Bulk deletes larger than this clear the object caches instead of removing each deleted URI
    private static final int MAX_TARGETED_CACHE_REMOVALS = 1000;
    private static final Cache<ProjectUriKey, PropertyDescriptor> PROP_DESCRIPTOR_CACHE = DatabaseCache.get(ProjectUriKey.class, getExpSchema().getScope(), 40000, "Property descriptors", new CacheLoader<>()
    {
        @Override
        public PropertyDescriptor load(@NotNull ProjectUriKey key, @Nullable Object argument)
        {
            PropertyDescriptor ret = null;
            String propertyURI = key.uri();
            Container c = ContainerManager.getForId(key.projectId());
            if (null != c)
            {
                Container proj = c.getProject();
                if (null == proj)
                    proj = c;
                _log.debug("Loading a property descriptor for key {} using project {}", key, proj);
                SQLFragment sql = SQLFragment.unsafe(" SELECT * FROM ").append(getTinfoPropertyDescriptor())
                    .unsafeAppend(" WHERE PropertyURI = ? AND Project IN (?,?)", propertyURI, proj, ContainerManager.getSharedContainer().getId());
                List<PropertyDescriptor> pdArray = new SqlSelector(getExpSchema(), sql).getArrayList(PropertyDescriptor.class);
                if (!pdArray.isEmpty())
                {
                    PropertyDescriptor pd = pdArray.get(0);

                    // if someone has explicitly inserted a descriptor with the same URI as an existing one,
                    // and one of the two is in the shared project, use the project-level descriptor.
                    if (pdArray.size() > 1)
                    {
                        _log.debug("Multiple PropertyDescriptors found for {}", propertyURI);
                        if (pd.getProject().equals(ContainerManager.getSharedContainer()))
                            pd = pdArray.get(1);
                    }
                    _log.debug("Loaded property descriptor {}", pd);
                    ret = pd;
                }
            }
            return ret;
        }
    });

    /** DomainURI, ContainerEntityId -> DomainDescriptor */
    private static final Cache<ProjectUriKey, DomainDescriptor> DOMAIN_DESCRIPTORS_BY_URI_CACHE = DatabaseCache.get(ProjectUriKey.class, getExpSchema().getScope(), 2000, CacheManager.UNLIMITED, "Domain descriptors by URI", (key, argument) -> {
        String domainURI = key.uri();
        Container c = ContainerManager.getForId(key.projectId());

        if (c == null)
        {
            return null;
        }

        return fetchDomainDescriptorFromDB(domainURI, c);
    });

    @Nullable
    private static DomainDescriptor fetchDomainDescriptorFromDB(String domainURI, Container c)
    {
        return fetchDomainDescriptorFromDB(domainURI, c, false);
    }

    /** Goes against the DB, bypassing the cache */
    @Nullable
    public static DomainDescriptor fetchDomainDescriptorFromDB(String uriOrName, Container c, boolean isName)
    {
        Container proj = c.getProject();
        if (null == proj)
            proj = c;

        SQLFragment sql = SQLFragment.unsafe(" SELECT * FROM ").append(getTinfoDomainDescriptor()).unsafeAppend(" WHERE ")
            .unsafeAppend(isName ? "Name" : "DomainURI").unsafeAppend(" = ? AND Project IN (?,?) ", uriOrName,
                proj,
                ContainerManager.getSharedContainer().getId());
        List<DomainDescriptor> ddList = new SqlSelector(getExpSchema(), sql).getArrayList(DomainDescriptor.class);

        if (ddList.size() > 1)
        {
            // if there are multiple descriptors with the same URI, prefer the first one that's not in the shared project
            _log.debug("Multiple DomainDescriptors found for {}", uriOrName);
            for (DomainDescriptor dd : ddList)
                if (!ContainerManager.getSharedContainer().equals(dd.getProject()))
                    return dd;
        }

        return ddList.isEmpty() ? null : ddList.getFirst();
    }

    private static final BlockingCache<Integer, DomainDescriptor> DOMAIN_DESC_BY_ID_CACHE = DatabaseCache.get(Integer.class, getExpSchema().getScope(), 2000, CacheManager.UNLIMITED, "Domain descriptors by ID", new DomainDescriptorLoader());
    private static final BlockingCache<ProjectUriKey, List<Pair<String, Boolean>>> DOMAIN_PROPERTIES_CACHE = DatabaseCache.get(ProjectUriKey.class, getExpSchema().getScope(), 5000, CacheManager.UNLIMITED, "Domain properties", new CacheLoader<>()
    {
        @Override
        public List<Pair<String, Boolean>> load(@NotNull ProjectUriKey key, @Nullable Object argument)
        {
            String typeURI = key.uri();
            Container c = ContainerManager.getForId(key.projectId());
            if (null == c)
                return Collections.emptyList();
            SQLFragment sql = SQLFragment.unsafe("SELECT PropertyURI, Required " +
                "FROM ").append(getTinfoPropertyDescriptor()).unsafeAppend(" PD\n" +
                "   INNER JOIN ").append(getTinfoPropertyDomain()).unsafeAppend(" PDM ON (PD.PropertyId = PDM.PropertyId)\n" +
                "   INNER JOIN ").append(getTinfoDomainDescriptor()).unsafeAppend(" DD ON (DD.DomainId = PDM.DomainId)\n" +
                "WHERE DD.DomainURI = ? AND DD.Project IN (?, ?) ORDER BY PDM.SortOrder, PD.PropertyId");

            sql.addAll(
                typeURI,
                // protect against null project, just double-up shared project
                c.isRoot() ? c.getId() : (c.getProject() == null ? ContainerManager.getSharedContainer().getProject().getId() : c.getProject().getId()),
                ContainerManager.getSharedContainer().getProject().getId()
            );

            return new SqlSelector(getExpSchema(), sql).mapStream()
                .map(map -> Pair.of((String)map.get("PropertyURI"), (Boolean)map.get("Required")))
                .toList();
        }
    });
    private static final Cache<Container, Map<String, DomainDescriptor>> DOMAIN_DESCRIPTORS_BY_CONTAINER_CACHE = DatabaseCache.get(Container.class, getExpSchema().getScope(), 2000, "Domain descriptors by container", (c, argument) -> {
        SQLFragment sql = SQLFragment.unsafe("SELECT * FROM ").append(getTinfoDomainDescriptor()).unsafeAppend(" WHERE Container = ?", c);

        Map<String, DomainDescriptor> dds = new LinkedHashMap<>();
        for (DomainDescriptor dd : new SqlSelector(getExpSchema(), sql).getArrayList(DomainDescriptor.class))
        {
            dds.putIfAbsent(dd.getDomainURI(), dd);
        }

        return unmodifiableMap(dds);
    });

    public static final String MV_INDICATOR_SUFFIX = "mvindicator";

    static public String PropertyOrderURI = "urn:exp.labkey.org/#PropertyOrder";
    /**
     * A comma-separated list of propertyID that indicates the sort order of the properties attached to an object.
     */
    static public SystemProperty PropertyOrder = new SystemProperty(PropertyOrderURI, PropertyType.STRING);

    static
    {
        BeanObjectFactory.Registry.register(ObjectProperty.class, new ObjectProperty.ObjectPropertyObjectFactory());
    }

    private OntologyManager()
    {
    }

    /**
     * @return map from PropertyURI to value
     */
    public static @NotNull Map<String, Object> getProperties(Container container, String parentLSID)
    {
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, ObjectProperty> propVals = getPropertyObjects(container, parentLSID);
        if (null != propVals)
        {
            for (Map.Entry<String, ObjectProperty> entry : propVals.entrySet())
            {
                m.put(entry.getKey(), entry.getValue().value());
            }
        }

        return m;
    }

    public static final int UPDATE_STATS_BATCH_COUNT = 1000;

    public static void insertTabDelimited(Container c,
                                          User user,
                                          @Nullable Long ownerObjectId,
                                          ImportHelper helper,
                                          Domain domain,
                                          DataIterator rows,
                                          boolean ensureObjects,
                                          @Nullable RowCallback rowCallback)
            throws SQLException, BatchValidationException
    {
        insertTabDelimited(c, user, ownerObjectId, helper, domain, rows, ensureObjects, new ValidatorContext(c, user), rowCallback);
    }

    /** @param validatorContext shared with the caller's own validation pass so lookup and pattern caches are reused */
    public static void insertTabDelimited(Container c,
                                          User user,
                                          @Nullable Long ownerObjectId,
                                          ImportHelper helper,
                                          Domain domain,
                                          DataIterator rows,
                                          boolean ensureObjects,
                                          ValidatorContext validatorContext,
                                          @Nullable RowCallback rowCallback)
            throws SQLException, BatchValidationException
    {
        List<PropertyDescriptor> properties = new ArrayList<>(domain.getProperties().size());
        for (DomainProperty prop : domain.getProperties())
        {
            properties.add(prop.getPropertyDescriptor());
        }
        insertTabDelimited(c, user, ownerObjectId, helper, properties, rows, ensureObjects, validatorContext, rowCallback);
    }

    public interface RowCallback
    {
        void rowProcessed(Map<String, Object> row, String lsid) throws BatchValidationException;

        default void complete() throws BatchValidationException
        {}

        default RowCallback chain(RowCallback other)
        {
            if (other == NO_OP_ROW_CALLBACK)
            {
                return this;
            }
            if (this == NO_OP_ROW_CALLBACK)
            {
                return other;
            }

            RowCallback original = this;

            return new RowCallback()
            {
                @Override
                public void rowProcessed(Map<String, Object> row, String lsid) throws BatchValidationException
                {
                    original.rowProcessed(row, lsid);
                    other.rowProcessed(row, lsid);
                }

                @Override
                public void complete() throws BatchValidationException
                {
                    original.complete();
                    other.complete();
                }
            };
        }
    }

    public static final RowCallback NO_OP_ROW_CALLBACK = (row, lsid) -> {};

    public static void insertTabDelimited(Container c,
                                          User user,
                                          @Nullable Long ownerObjectId,
                                          ImportHelper helper,
                                          List<PropertyDescriptor> descriptors,
                                          DataIterator rawRows,
                                          boolean ensureObjects,
                                          @Nullable RowCallback rowCallback)
            throws SQLException, BatchValidationException
    {
        insertTabDelimited(c, user, ownerObjectId, helper, descriptors, rawRows, ensureObjects, new ValidatorContext(c, user), rowCallback);
    }

    private static void insertTabDelimited(Container c,
                                           User user,
                                           @Nullable Long ownerObjectId,
                                           ImportHelper helper,
                                           List<PropertyDescriptor> descriptors,
                                           DataIterator rawRows,
                                           boolean ensureObjects,
                                           ValidatorContext validatorCache,
                                           @Nullable RowCallback rowCallback)
            throws SQLException, BatchValidationException
    {
        MapDataIterator rows = DataIteratorUtil.wrapMap(rawRows, false);

        rowCallback = rowCallback == null ? NO_OP_ROW_CALLBACK : rowCallback;

        CPUTimer total = new CPUTimer("insertTabDelimited");
        CPUTimer before = new CPUTimer("beforeImport");
        CPUTimer ensure = new CPUTimer("ensureObject");
        CPUTimer insert = new CPUTimer("insertProperties");

        assert total.start();
        assert getExpSchema().getScope().isTransactionActive();

        int maxPropsInBatch = BatchSize.get(ROWS);

        // Make sure we have enough rows to handle the overflow of the current row so we don't have to resize the list
        List<PropertyRow> propsToInsert = new ArrayList<>(maxPropsInBatch + descriptors.size());

        try
        {
            OntologyObject objInsert = new OntologyObject();
            objInsert.setContainer(c);
            if (ownerObjectId != null && ownerObjectId > 0)
                objInsert.setOwnerObjectId(ownerObjectId);

            List<ValidationError> errors = new ArrayList<>();
            Map<Integer, List<? extends PropertyValidatorDef>> validatorMap = new IntHashMap<>();

            // cache all the property validators for this upload
            for (PropertyDescriptor pd : descriptors)
            {
                List<? extends PropertyValidatorDef> validators = PropertyService.get().getPropertyValidators(pd);
                if (!validators.isEmpty())
                    validatorMap.put(pd.getPropertyId(), validators);
            }

            int rowCount = 0;
            int batchCount = 0;

            while (rows.next())
            {
                Map<String, Object> map = rows.getMap();
                // TODO: hack -- should exit and return cancellation status instead of throwing
                if (Thread.currentThread().isInterrupted())
                    throw new RuntimeException();

                assert before.start();

                Map<String, Object> modifiableMap = new HashMap<>(map);
                String lsid = helper.beforeImportObject(modifiableMap);
                map = Collections.unmodifiableMap(modifiableMap);

                if (lsid == null)
                {
                    throw new IllegalStateException("No LSID available");
                }

                assert before.stop();

                assert ensure.start();
                long objectId;
                if (ensureObjects)
                    objectId = ensureObject(c, lsid, ownerObjectId);
                else
                {
                    objInsert.setObjectURI(lsid);
                    Table.insert(null, getTinfoObject(), objInsert);
                    objectId = objInsert.getObjectId();
                }

                for (PropertyDescriptor pd : descriptors)
                {
                    Object value = map.get(pd.getPropertyURI());
                    if (null == value)
                    {
                        if (pd.isRequired())
                            throw new BatchValidationException(new ValidationException("Missing value for required property " + pd.getName()));
                        else
                        {
                            continue;
                        }
                    }
                    else
                    {
                        if (validatorMap.containsKey(pd.getPropertyId()))
                            validateProperty(validatorMap.get(pd.getPropertyId()), pd, new ObjectProperty(lsid, c, pd, value), errors, validatorCache);
                    }
                    try
                    {
                        PropertyRow row = new PropertyRow(objectId, pd, value, pd.getPropertyType());
                        propsToInsert.add(row);
                    }
                    catch (ConversionException e)
                    {
                        throw new BatchValidationException(new ValidationException(ConvertHelper.getStandardConversionErrorMessage(value, pd.getName(), pd.getPropertyType().getJavaType())));
                    }
                }
                assert ensure.stop();

                rowCount++;

                if (propsToInsert.size() > maxPropsInBatch)
                {
                    assert insert.start();
                    insertPropertiesBulk(c, propsToInsert, false);
                    helper.afterBatchInsert(rowCount);
                    assert insert.stop();
                    propsToInsert = new ArrayList<>(maxPropsInBatch + descriptors.size());

                    if (++batchCount % UPDATE_STATS_BATCH_COUNT == 0)
                    {
                        getExpSchema().getSqlDialect().updateStatistics(getTinfoObject());
                        getExpSchema().getSqlDialect().updateStatistics(getTinfoObjectProperty());
                        helper.updateStatistics(rowCount);
                    }
                }

                rowCallback.rowProcessed(map, lsid);
            }

            if (!errors.isEmpty())
                throw new BatchValidationException(new ValidationException(errors));

            assert insert.start();
            insertPropertiesBulk(c, propsToInsert, false);
            helper.afterBatchInsert(rowCount);
            rowCallback.complete();
            assert insert.stop();
        }
        catch (SQLException x)
        {
            SQLException next = x.getNextException();
            if (x instanceof java.sql.BatchUpdateException && null != next)
                x = next;
            _log.debug("Exception uploading: ", x);
            throw x;
        }

        assert total.stop();
        _log.debug("\t{}", total);
        _log.debug("\t{}", before);
        _log.debug("\t{}", ensure);
        _log.debug("\t{}", insert);
    }

    /**
     * As an incremental step of QueryUpdateService cleanup, this is a version of insertTabDelimited that works on a
     * tableInfo that implements UpdateableTableInfo. Does not support ownerObjectid.
     * <p>
     * This code is made complicated by the fact that while we are trying to move toward a TableInfo/ColumnInfo view
     * of the world, validators are attached to PropertyDescriptors. Also, missing value handling is attached
     * to PropertyDescriptors.
     * <p>
     * The original version of this method expects a data to be a map PropertyURI->value. This version will also
     * accept Name->value.
     * <p>
     * Name->Value is preferred, we are using TableInfo after all.
     */
    @Deprecated // switch to StandardDataIteratorBuilder and TableInsertDataIteratorBuilder
    public static void insertTabDelimited(TableInfo tableInsert,
                                          Container c,
                                          User user,
                                          UpdateableTableImportHelper helper,
                                          DataIterator rows,
                                          boolean autoFillDefaultColumns,
                                          Logger logger,
                                          RowCallback rowCallback)
            throws SQLException, BatchValidationException
    {
        insertTabDelimited(tableInsert, c, user, helper, rows, autoFillDefaultColumns, new ValidatorContext(c, user), logger, rowCallback);
    }

    /** @param validatorContext shared with the caller's own validation pass so lookup and pattern caches are reused */
    @Deprecated // switch to StandardDataIteratorBuilder and TableInsertDataIteratorBuilder
    public static void insertTabDelimited(TableInfo tableInsert,
                                          Container c,
                                          User user,
                                          UpdateableTableImportHelper helper,
                                          DataIterator rows,
                                          boolean autoFillDefaultColumns,
                                          ValidatorContext validatorContext,
                                          Logger logger,
                                          RowCallback rowCallback)
            throws SQLException, BatchValidationException
    {
        saveTabDelimited(tableInsert, c, user, helper, rows, logger, true, autoFillDefaultColumns, validatorContext, rowCallback);
    }

    @Deprecated // switch to StandardDataIteratorBuilder and TableInsertDataIteratorBuilder
    public static void updateTabDelimited(TableInfo tableInsert,
                                          Container c,
                                          User user,
                                          UpdateableTableImportHelper helper,
                                          DataIterator rows,
                                          boolean autoFillDefaultColumns,
                                          Logger logger)
            throws SQLException, BatchValidationException
    {
        saveTabDelimited(tableInsert, c, user, helper, rows, logger, false, autoFillDefaultColumns, new ValidatorContext(c, user), NO_OP_ROW_CALLBACK);
    }

    private static void saveTabDelimited(TableInfo table,
                                         Container c,
                                         User user,
                                         UpdateableTableImportHelper helper,
                                         DataIterator in,
                                         Logger logger,
                                         boolean insert,
                                         boolean autoFillDefaultColumns,
                                         ValidatorContext validatorCache,
                                         @Nullable RowCallback rowCallback)
            throws SQLException, BatchValidationException
    {
        if (!(table instanceof UpdateableTableInfo))
            throw new IllegalArgumentException();

        if (rowCallback == null)
        {
            rowCallback = NO_OP_ROW_CALLBACK;
        }

        DbScope scope = table.getSchema().getScope();

        assert scope.isTransactionActive();

        Domain d = table.getDomain();
        List<? extends DomainProperty> properties = null == d ? Collections.emptyList() : d.getProperties();

        Connection conn = null;
        ParameterMapStatement parameterMap = null;

        Map<String, Object> currentRow = null;

        // Only the row callback reads a row's RowId or LSID, so without one, inserts skip both and run in batches
        boolean batch = insert && rowCallback == NO_OP_ROW_CALLBACK;
        int batchSize = BatchSize.get(BatchSize.Kind.ROWS);

        MapDataIterator rows = DataIteratorUtil.wrapMap(in, false);
        try
        {
            conn = scope.getConnection();
            if (insert)
            {
                parameterMap = StatementUtils.insertStatement(conn, table, c, user, !batch, autoFillDefaultColumns);
                // The Spring default would bypass the RuntimeSQLException catch that unwraps a failed batch
                if (batch)
                    parameterMap.setExceptionFramework(ExceptionFramework.JDBC);
            }
            else
            {
                parameterMap = StatementUtils.updateStatement(conn, table, c, user, false, autoFillDefaultColumns);
            }
            List<ValidationError> errors = new ArrayList<>();

            Map<String, List<? extends PropertyValidatorDef>> validatorMap = new HashMap<>();
            Map<String, DomainProperty> propertiesMap = new HashMap<>();

            // cache all the property validators for this upload
            for (DomainProperty dp : properties)
            {
                propertiesMap.put(dp.getPropertyURI(), dp);
                List<? extends PropertyValidatorDef> validators = dp.getValidators();
                if (!validators.isEmpty())
                    validatorMap.put(dp.getPropertyURI(), validators);
            }

            List<ColumnInfo> columns = table.getColumns();
            PropertyType[] propertyTypes = new PropertyType[columns.size()];
            for (int i = 0; i < columns.size(); i++)
            {
                String propertyURI = columns.get(i).getPropertyURI();
                DomainProperty dp = null == propertyURI ? null : propertiesMap.get(propertyURI);
                PropertyDescriptor pd = null == dp ? null : dp.getPropertyDescriptor();
                if (null != pd)
                    propertyTypes[i] = pd.getPropertyType();
            }

            int rowCount = 0;

            while (rows.next())
            {

                currentRow = new CaseInsensitiveHashMap<>(rows.getMap());

                // TODO: hack -- should exit and return cancellation status instead of throwing
                if (Thread.currentThread().isInterrupted())
                    throw new RuntimeException();

                parameterMap.clearParameters();

                String lsid = helper.beforeImportObject(currentRow);
                currentRow.put("lsid", lsid);

                //
                // NOTE we validate based on columninfo/propertydescriptor
                // However, we bind by name, and there may be parameters that do not correspond to columninfo
                //

                for (int i = 0; i < columns.size(); i++)
                {
                    ColumnInfo col = columns.get(i);
                    if (col.isMvIndicatorColumn() || col.isRawValueColumn()) //TODO col.isNotUpdatableForSomeReasonSoContinue()
                        continue;
                    String propertyURI = col.getPropertyURI();
                    DomainProperty dp = null == propertyURI ? null : propertiesMap.get(propertyURI);
                    PropertyDescriptor pd = null == dp ? null : dp.getPropertyDescriptor();

                    Object value = currentRow.get(col.getName());
                    if (null == value)
                        value = currentRow.get(propertyURI);

                    if (null == value)
                    {
                        // TODO col.isNullable() doesn't seem to work here
                        if (null != pd && pd.isRequired())
                            throw new BatchValidationException(new ValidationException("Missing value for required property " + col.getName()));
                    }
                    else
                    {
                        if (null != pd)
                        {
                            try
                            {
                                // Use an ObjectProperty to unwrap MvFieldWrapper, do type conversion, etc
                                ObjectProperty objectProperty = new ObjectProperty(lsid, c, pd, value);
                                if (!validateProperty(validatorMap.get(propertyURI), pd, objectProperty, errors, validatorCache))
                                {
                                    throw new BatchValidationException(new ValidationException(errors));
                                }
                            }
                            catch (ConversionException e)
                            {
                                throw new BatchValidationException(new ValidationException(ConvertHelper.getStandardConversionErrorMessage(value, pd.getName(), pd.getJavaClass())));
                            }
                        }
                    }

                    // issue 19391: data from R uses "Inf" to represent infinity
                    if (JdbcType.DOUBLE.equals(col.getJdbcType()))
                    {
                        value = "Inf".equals(value) ? "Infinity" : value;
                        value = "-Inf".equals(value) ? "-Infinity" : value;
                    }

                    try
                    {
                        String key = col.getName();
                        if (!parameterMap.containsKey(key))
                            key = propertyURI;
                        if (null == propertyTypes[i])
                        {
                            // some built-in columns won't have parameters (createdby, etc)
                            if (parameterMap.containsKey(key))
                            {
                                assert !(value instanceof MvFieldWrapper);
                                // Handle type coercion for these built-in columns as well, though we don't need to
                                // worry about missing values
                                value = PropertyType.getFromClass(col.getJavaObjectClass()).convert(value);
                                parameterMap.put(key, value);
                            }
                        }
                        else
                        {
                            Pair<Object, String> p = new Pair<>(value, null);
                            convertValuePair(pd, propertyTypes[i], p);
                            parameterMap.put(key, p.first);
                            if (null != p.second)
                            {
                                FieldKey mvName = col.getMvColumnName();
                                if (mvName != null)
                                {
                                    String storageName = table.getColumn(mvName).getMetaDataIdentifier().getId();
                                    parameterMap.put(storageName, p.second);
                                }
                            }
                        }
                    }
                    catch (ConversionException e)
                    {
                        throw new ValidationException(ConvertHelper.getStandardConversionErrorMessage(value, pd.getName(), propertyTypes[i].getJavaType()));
                    }
                }

                helper.bindAdditionalParameters(currentRow, parameterMap);
                if (batch)
                {
                    parameterMap.addBatch();
                    if (++rowCount % batchSize == 0)
                        parameterMap.executeBatch();
                }
                else
                {
                    parameterMap.execute();
                    if (insert)
                    {
                        long rowId = parameterMap.getRowId();
                        currentRow.put("rowId", rowId);
                    }
                    lsid = helper.afterImportObject(currentRow);
                    if (lsid == null)
                    {
                        throw new IllegalStateException("No LSID available");
                    }
                    rowCallback.rowProcessed(currentRow, lsid);
                    rowCount++;
                }
            }

            if (batch && rowCount % batchSize != 0)
                parameterMap.executeBatch();

            if (!errors.isEmpty())
                throw new BatchValidationException(new ValidationException(errors));

            rowCallback.complete();

            helper.afterBatchInsert(rowCount);
            if (logger != null)
                logger.debug("inserted row {}.", rowCount);
        }
        catch (ValidationException e)
        {
            throw new BatchValidationException(e);
        }
        catch (RuntimeSQLException x)
        {
            // A failed batch's message embeds the statement and its parameter values, so surface the row's own error
            if (x.getSQLException() instanceof java.sql.BatchUpdateException b && null != b.getNextException())
                throw new RuntimeSQLException(b.getNextException());
            throw x;
        }
        catch (SQLException x)
        {
            SQLException next = x.getNextException();
            if (x instanceof java.sql.BatchUpdateException && null != next)
                x = next;
            _log.debug("Exception uploading: ", x);
            if (null != currentRow)
                _log.debug(currentRow.toString());
            throw x;
        }
        finally
        {
            if (null != parameterMap)
                parameterMap.close();
            if (null != conn)
                scope.releaseConnection(conn);
        }
    }

    // TODO: Consolidate with ColumnValidator
    public static boolean validateProperty(List<? extends PropertyValidatorDef> validators, PropertyDescriptor prop, ObjectProperty objectProperty,
                                           List<ValidationError> errors, ValidatorContext validatorCache)
    {
        boolean ret = true;

        boolean isArray = prop.getPropertyType() == PropertyType.MULTI_CHOICE;

        Object value = isArray ? objectProperty.arrayValue : objectProperty.getObjectValue();
        boolean isNull = value == null;

        // GitHub Issue 995: Unable to import assay run with required MVTC values
        if (isArray && value instanceof MultiChoice.Array array)
            isNull = array.isEmpty();

        if (prop.isRequired() && isNull && objectProperty.getMvIndicator() == null)
        {
            errors.add(new PropertyValidationError("Field '" + prop.getName() + "' is required", prop.getName()));
            ret = false;
        }

        // Check if the string is too long. Use either the PropertyDescriptor's scale or VARCHAR(4000) for ontology managed values
        if (!isArray)
        {
            int stringLengthLimit = prop.getScale() > 0 ? prop.getScale() : getTinfoObjectProperty().getColumn("StringValue").getScale();
            int stringLength = value == null ? 0 : value.toString().length();
            if (value != null && prop.isStringType() && stringLength > stringLengthLimit)
            {
                String s = stringLength <= 100 ? value.toString() : StringUtilsLabKey.leftSurrogatePairFriendly(value.toString(), 100);
                errors.add(new PropertyValidationError("Field '" + prop.getName() + "' is limited to " + stringLengthLimit + " characters, but the value is " + stringLength + " characters. (The value starts with '" + s + "...')", prop.getName()));
                ret = false;
            }
        }

        // TODO: check date is within postgres date range

        // Don't validate null values, #15683
        if (null != value && validators != null)
        {
            for (PropertyValidatorDef validator : validators)
                if (!validator.validate(prop, value, errors, validatorCache)) ret = false;
        }
        return ret;
    }

    public interface ImportHelper
    {
        /**
         * may modify map
         *
         * @return LSID for new or existing Object. Null indicates LSID is still unknown.
         */
        String beforeImportObject(Map<String, Object> map) throws SQLException;

        void afterBatchInsert(int currentRow);

        void updateStatistics(int currentRow);
    }


    public interface UpdateableTableImportHelper extends ImportHelper
    {
        /**
         * may be used to process attachments, for auditing, etc
         * Called only when rows insert one at a time, i.e. with a row callback; batched inserts skip it.
         * @return the LSID of the inserted row
         */
        String afterImportObject(Map<String, Object> map);

        /**
         * may set parameters directly for columns that are not exposed by tableinfo
         * e.g. "_key"
         * <p>
         * TODO maybe this can be handled declaratively? see UpdateableTableInfo
         */
        void bindAdditionalParameters(Map<String, Object> map, ParameterMapStatement target) throws ValidationException;
    }

    private record PropertyMapKey(@Nullable GUID containerId, @NotNull String objectLSID) {}

    @NotNull
    private static PropertyMapKey getPropertyMapCacheKey(@Nullable Container container, @NotNull String objectLSID)
    {
        return new PropertyMapKey(null == container ? null : container.getEntityId(), objectLSID);
    }

    /**
     * Get ordered map of property values for an object. The order of the properties in the
     * Map corresponds to the <code>PropertyOrder</code> property, if present.
     *
     * @return map from PropertyURI to ObjectProperty
     */
    public static Map<String, ObjectProperty> getPropertyObjects(@Nullable Container container, @NotNull String objectLSID)
    {
        PropertyMapKey cacheKey = getPropertyMapCacheKey(container, objectLSID);
        return PROPERTY_MAP_CACHE.get(cacheKey);
    }

    public static class PropertyMapCacheLoader implements CacheLoader<PropertyMapKey, Map<String, ObjectProperty>>
    {
        @Override
        public Map<String, ObjectProperty> load(@NotNull PropertyMapKey key, @Nullable Object argument)
        {
            GUID containerId = key.containerId();
            String objectLSID = key.objectLSID();

            SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("ObjectURI"), objectLSID);
            if (containerId != null)
            {
                filter.addCondition(FieldKey.fromParts("Container"), containerId.toString());
            }

            if (_log.isDebugEnabled())
            {
                try (ResultSet rs = new TableSelector(getTinfoObjectPropertiesView(), filter, null).getResultSet())
                {
                    ResultSetUtil.logData(rs);
                }
                catch (SQLException x)
                {
                    throw new RuntimeException(x);
                }
            }

            List<ObjectProperty> props = new TableSelector(getTinfoObjectPropertiesView(), filter, null).getArrayList(ObjectProperty.class);

            // check for a "PropertyOrder" value
            ObjectProperty propertyOrder = props.stream().filter(op -> PropertyOrderURI.equals(op.getPropertyURI())).findFirst().orElse(null);
            if (propertyOrder != null)
            {
                String order = propertyOrder.getStringValue();
                if (order != null)
                {
                    // CONSIDER: Store as a JSONArray of propertyURI instead of propertyId
                    String[] parts = order.split(",");
                    try
                    {
                        List<Integer> propertyIds = Arrays.stream(parts).map(s -> ConvertHelper.convert(s, Integer.class)).toList();

                        // Don't include the "PropertyOrder" property
                        props = new ArrayList<>(props);
                        props.remove(propertyOrder);

                        // Order by the index found in the PropertyOrder list, otherwise just stick it at the end
                        Comparator<ObjectProperty> comparator = (op1, op2) -> {
                            int i1 = propertyIds.indexOf(op1.getPropertyId());
                            if (i1 == -1)
                                i1 = propertyIds.size();

                            int i2 = propertyIds.indexOf(op2.getPropertyId());
                            if (i2 == -1)
                                i2 = propertyIds.size();
                            return i1 - i2;
                        };
                        props.sort(comparator);
                    }
                    catch (ConversionException e)
                    {
                        _log.warn("Failed to parse PropertyOrder integer list: {}", order);
                    }
                }
            }

            Map<String, ObjectProperty> m = new LinkedHashMap<>();
            for (ObjectProperty value : props)
            {
                m.put(value.getPropertyURI(), value);
            }

            return unmodifiableMap(m);
        }
    }

    public static void updateObjectPropertyOrder(User user, Container container, String objectLSID, List<PropertyDescriptor> properties)
            throws ValidationException
    {
        String ids = null;
        if (properties != null && !properties.isEmpty())
            ids = properties.stream().map(pd -> Integer.toString(pd.getPropertyId())).collect(joining(","));

        updateObjectProperty(user, container, PropertyOrder.getPropertyDescriptor(), objectLSID, ids, null, false);
    }

    /**
     * Moves the properties of an object from one container to another (used when the object is moving)
     * @param targetContainer the container to move the properties to
     * @param user the user doing the move
     * @param objectLSID the LSID of the object to which the properties are attached
     * @return number of properties moved
     */
    public static int updateContainer(Container targetContainer, User user, @NotNull String objectLSID)
    {
        return updateContainer(targetContainer, user, List.of(objectLSID));
    }

    public static int updateContainer(Container targetContainer, User user, @NotNull List<String> objectLSIDs)
    {
        return Table.updateContainer(getTinfoObject(), "objectURI", objectLSIDs, targetContainer, user, false);
    }

    /**
     * Get ordered list of the PropertyURI in {@link #PropertyOrder}, if present.
     */
    public static List<String> getObjectPropertyOrder(Container c, String objectLSID)
    {
        Map<String, ObjectProperty> props = getPropertyObjects(c, objectLSID);
        return new ArrayList<>(props.keySet());
    }

    public static long ensureObject(Container container, String objectURI)
    {
        return ensureObject(container, objectURI, (Long) null);
    }

    public static long ensureObject(Container container, String objectURI, String ownerURI)
    {
        Long ownerId = null;
        if (null != ownerURI)
            ownerId = ensureObject(container, ownerURI, (Long) null);
        return ensureObject(container, objectURI, ownerId);
    }

    public static long ensureObject(Container container, String objectURI, Long ownerId)
    {
        //TODO: (marki) Transact?
        Long objId = OBJECT_ID_CACHE.get(objectURI, container);

        if (null == objId)
        {
            OntologyObject obj = new OntologyObject();
            obj.setContainer(container);
            obj.setObjectURI(objectURI);
            if (ownerId != null && ownerId > 0)
                obj.setOwnerObjectId(ownerId);
            obj = Table.insert(null, getTinfoObject(), obj);
            objId = obj.getObjectId();
            OBJECT_ID_CACHE.remove(objectURI);
        }

        return objId;
    }

    private static class ObjectIdCacheLoader implements CacheLoader<String, Long>
    {
        @Override
        public Long load(@NotNull String objectURI, @Nullable Object argument)
        {
            Container container = (Container)argument;
            OntologyObject obj = getOntologyObject(container, objectURI);

            return obj == null ? null : obj.getObjectId();
        }
    }

    public static @Nullable OntologyObject getOntologyObject(Container container, String uri)
    {
        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("ObjectURI"), uri);
        if (container != null)
        {
            filter.addCondition(FieldKey.fromParts("Container"), container.getId());
        }
        return new TableSelector(getTinfoObject(), filter, null).getObject(OntologyObject.class);
    }

    // UNDONE: optimize (see deleteOntologyObjects(Integer[])
    public static void deleteOntologyObjects(Container c, String... uris)
    {
        if (uris.length == 0)
            return;

        try
        {
            DbSchema schema = getExpSchema();
            SqlExecutor executor = new SqlExecutor(schema);

            for (String uri : uris)
            {
                SQLFragment sql = getSqlDialect().execute(getExpSchema(), "deleteObject", SQLFragment.unsafe("?, ?", c.getId(), uri));
                executor.execute(sql);
            }
        }
        finally
        {
            // deleteObject also deletes owned objects, whose URIs aren't known here
            uncacheDeletedObjects(c, Arrays.asList(uris), true);
        }
    }

    public static int deleteOntologyObjects(DbSchema schema, SQLFragment objectUriSql, @Nullable Container c)
    {
        SQLFragment objectIdSQL = SQLFragment.unsafe("SELECT ObjectId FROM ")
            .append(getTinfoObject()).unsafeAppend("\n")
            .unsafeAppend(" WHERE ");
        if (c != null)
        {
            objectIdSQL.unsafeAppend(" Container = ?").add(c.getId());
            objectIdSQL.unsafeAppend(" AND ");
        }
        objectIdSQL.unsafeAppend("ObjectUri IN (");
        objectIdSQL.append(objectUriSql);
        objectIdSQL.unsafeAppend(")");
        return deleteOntologyObjectsByObjectIdSql(schema, objectIdSQL);
    }

    /**
     * Deletes the objects whose ObjectIds objectIdSql selects, along with their properties. Owned objects aren't
     * deleted, so a target that still owns one fails FK_Object_Object.
     */
    public static int deleteOntologyObjectsByObjectIdSql(DbSchema schema, SQLFragment objectIdSql)
    {
        if (!schema.getScope().equals(getExpSchema().getScope()))
            throw new UnsupportedOperationException("can only use with same DbScope");

        SqlDialect dialect = getExpSchema().getSqlDialect();
        List<PropertyMapKey> deletedKeys = new ArrayList<>();
        Set<GUID> untrackedContainers = new HashSet<>();

        // One statement: a CTE referenced twice is materialized, so the caller's SQL (possibly an expensive union) runs
        // once, and the FK from ObjectProperty is checked only after both deletes. The column alias matches by position.
        SQLFragment deleteSql = new SQLFragment();
        SQLFragment ids = deleteSql.addCommonTableExpressionRef(dialect, "ids", "ids",
                SQLFragment.unsafe("SELECT ObjectId FROM (").append(objectIdSql).unsafeAppend(") x (ObjectId)"));
        deleteSql.addCommonTableExpressionRef(dialect, "deletedProps", "deletedProps",
                SQLFragment.unsafe("DELETE FROM ").append(getTinfoObjectProperty()).unsafeAppend(" WHERE ObjectId IN (SELECT ObjectId FROM ").append(ids).unsafeAppend(")"));
        SQLFragment deleted = deleteSql.addCommonTableExpressionRef(dialect, "deleted", "deleted",
                SQLFragment.unsafe("DELETE FROM ").append(getTinfoObject()).unsafeAppend(" WHERE ObjectId IN (SELECT ObjectId FROM ").append(ids).unsafeAppend(") RETURNING ObjectURI, Container"));
        // Keys come from the DELETE itself so they match exactly what was removed. Counting first means a delete past
        // the limit never aggregates its URIs, which could otherwise reach millions.
        SQLFragment counted = deleteSql.addCommonTableExpressionRef(dialect, "counted", "counted",
                SQLFragment.unsafe("SELECT ObjectURI, Container, COUNT(*) OVER () AS TotalCount FROM ").append(deleted));
        deleteSql.unsafeAppend("SELECT Container, COUNT(*) AS DeletedCount, array_agg(CAST(ObjectURI AS VARCHAR)) FILTER (WHERE TotalCount <= ?) AS URIs").add(MAX_TARGETED_CACHE_REMOVALS)
                .unsafeAppend("\nFROM ").append(counted).unsafeAppend(" GROUP BY Container");

        int deletedCount = new SqlExecutor(getExpSchema()).executeWithResults(deleteSql, (rs, _) -> {
            int total = 0;
            while (rs.next())
            {
                GUID containerId = new GUID(rs.getString("Container"));
                total += rs.getInt("DeletedCount");
                Array uris = rs.getArray("URIs");
                if (uris == null)
                    untrackedContainers.add(containerId);
                else
                    Arrays.stream((String[]) uris.getArray()).forEach(uri -> deletedKeys.add(new PropertyMapKey(containerId, uri)));
            }
            return total;
        });
        uncacheDeletedObjects(deletedKeys, untrackedContainers);
        return deletedCount;
    }


    public static void deleteOntologyObjects(Container c, boolean deleteOwnedObjects, long... objectIds)
    {
        deleteOntologyObjects(c, deleteOwnedObjects, true, true, objectIds);
    }

    public static void deleteOntologyObjects(Container c, boolean deleteOwnedObjects, boolean deleteObjectProperties, boolean deleteObjects, long... objectIds)
    {
        if (objectIds.length == 0)
            return;

        try
        {
            deleteOntologyObjectsById(c, deleteOwnedObjects, deleteObjectProperties, deleteObjects, objectIds);
        }
        finally
        {
            uncacheDeletedObjects(c, List.of(), true);
        }
    }

    /** Deletes without clearing caches, so callers that know the deleted URIs can clear just those */
    private static void deleteOntologyObjectsById(Container c, boolean deleteOwnedObjects, boolean deleteObjectProperties, boolean deleteObjects, long... objectIds)
    {
        // if it's a long list, split it up
        if (objectIds.length > 1000)
        {
            int countBatches = objectIds.length / 1000;
            int lenBatch = 1 + objectIds.length / (countBatches + 1);

            for (int s = 0; s < objectIds.length; s += lenBatch)
            {
                long[] sub = new long[Math.min(lenBatch, objectIds.length - s)];
                System.arraycopy(objectIds, s, sub, 0, sub.length);
                deleteOntologyObjectsById(c, deleteOwnedObjects, deleteObjectProperties, deleteObjects, sub);
            }

            return;
        }

        SQLFragment objectIdInClause = new SQLFragment();
        getExpSchema().getSqlDialect().appendInClauseSql(objectIdInClause, Arrays.stream(objectIds).boxed().toList());

        if (deleteOwnedObjects)
        {
            // NOTE: owned objects should never be in a different container than the owner, that would be a problem
            SQLFragment sqlDeleteOwnedProperties = SQLFragment.unsafe("DELETE FROM ")
                .append(getTinfoObjectProperty())
                .unsafeAppend(" WHERE ObjectId IN (SELECT ObjectId FROM ")
                .append(getTinfoObject())
                .unsafeAppend(" WHERE Container = ? AND OwnerObjectId ")
                .add(c)
                .append(objectIdInClause)
                .unsafeAppend(")");

            new SqlExecutor(getExpSchema()).execute(sqlDeleteOwnedProperties);

            SQLFragment sqlDeleteOwnedObjects = SQLFragment.unsafe("DELETE FROM ")
                .append(getTinfoObject())
                .unsafeAppend(" WHERE Container = ? AND OwnerObjectId ")
                .add(c)
                .append(objectIdInClause);

            new SqlExecutor(getExpSchema()).execute(sqlDeleteOwnedObjects);
        }

        if (deleteObjectProperties)
        {
            deleteProperties(c, objectIdInClause);
        }

        if (deleteObjects)
        {
            SQLFragment sqlDeleteObjects = SQLFragment.unsafe("DELETE FROM ")
                .append(getTinfoObject())
                .unsafeAppend(" WHERE Container = ? AND ObjectId ")
                .add(c)
                .append(objectIdInClause);

            new SqlExecutor(getExpSchema()).execute(sqlDeleteObjects);
        }
    }


    public static void deleteOntologyObject(String objectURI, Container container, boolean deleteOwnedObjects)
    {
        OntologyObject ontologyObject = getOntologyObject(container, objectURI);

        if (null != ontologyObject)
        {
            try
            {
                deleteOntologyObjectsById(container, deleteOwnedObjects, true, true, ontologyObject.getObjectId());
            }
            finally
            {
                uncacheDeletedObjects(container, List.of(objectURI), deleteOwnedObjects);
            }
        }
    }


    public static OntologyObject getOntologyObject(long id)
    {
        return new TableSelector(getTinfoObject()).getObject(id, OntologyObject.class);
    }

    //todo: review this. this doesn't delete the underlying data objects. should it?
    public static void deleteObjectsOfType(String domainURI, Container container)
    {
        DomainDescriptor dd = null;
        if (null != domainURI)
            dd = getDomainDescriptor(domainURI, container);
        if (null == dd)
        {
            _log.debug("deleteObjectsOfType called on type not found in database:  {}", domainURI);
            return;
        }

        try (Transaction t = getExpSchema().getScope().ensureTransaction())
        {
            // until we set a domain on objects themselves, we need to create a list of objects to
            // delete based on existing entries in ObjectProperties before we delete the objectProperties
            // which we need to do before we delete the objects.
            // TODO: Doesn't handle the case when PropertyDescriptors are shared across domains
            SQLFragment selectObjectsToDelete = SQLFragment.unsafe("SELECT DISTINCT O.ObjectId " +
                    " FROM ").append(getTinfoObject()).unsafeAppend(" O " +
                    " INNER JOIN ").append(getTinfoObjectProperty()).unsafeAppend(" OP ON(O.ObjectId = OP.ObjectId) " +
                    " INNER JOIN ").append(getTinfoPropertyDomain()).unsafeAppend(" PDM ON (OP.PropertyId = PDM.PropertyId) " +
                    " INNER JOIN ").append(getTinfoDomainDescriptor()).unsafeAppend(" DD ON (PDM.DomainId = DD.DomainId) " +
                    " INNER JOIN ").append(getTinfoPropertyDescriptor()).unsafeAppend(" PD ON (PD.PropertyId = PDM.PropertyId) " +
                    " WHERE DD.DomainId = ").appendValue(dd.getDomainId()).unsafeAppend(
                    " AND PD.Container = DD.Container");
            Long[] objIdsToDelete = new SqlSelector(getExpSchema(), selectObjectsToDelete).getArray(Long.class);

            SqlDialect dialect = getExpSchema().getSqlDialect();
            List<Long> objIdsToDeleteList = Arrays.asList(objIdsToDelete);
            Long[] ownerObjIds = null;

            if (objIdsToDelete.length > 0)
            {
                //also need list of owner objects whose subobjects are going to be deleted
                // Seems cheaper but less correct to delete the subobjects then cleanup any owner objects with no children
                SQLFragment selectOwnerObjects = SQLFragment.unsafe("SELECT O.ObjectId FROM ").append(getTinfoObject()).unsafeAppend(" O " +
                        " WHERE ObjectId IN " +
                        " (SELECT DISTINCT SUBO.OwnerObjectId FROM ").append(getTinfoObject()).unsafeAppend(" SUBO " +
                        " WHERE SUBO.ObjectId")
                        .appendInClause(objIdsToDeleteList, dialect)
                        .unsafeAppend(" )");

                ownerObjIds = new SqlSelector(getExpSchema(), selectOwnerObjects).getArray(Long.class);
            }

            SQLFragment deleteTypePropsSql = SQLFragment.unsafe("DELETE FROM ").append(getTinfoObjectProperty()).unsafeAppend(
                    " WHERE PropertyId IN " +
                    " (SELECT PDM.PropertyId FROM ").append(getTinfoPropertyDomain()).unsafeAppend(" PDM " +
                    " INNER JOIN ").append(getTinfoPropertyDescriptor()).unsafeAppend(" PD ON (PDM.PropertyId = PD.PropertyId) " +
                    " INNER JOIN ").append(getTinfoDomainDescriptor()).unsafeAppend(" DD ON (PDM.DomainId = DD.DomainId) " +
                    " WHERE DD.DomainId = ").appendValue(dd.getDomainId()).unsafeAppend(
                    " AND PD.Container = DD.Container " +
                    " ) ");
            new SqlExecutor(getExpSchema()).execute(deleteTypePropsSql);

            if (objIdsToDelete.length > 0)
            {
                // now cleanup the object table entries from the list we made, but make sure they don't have
                // other properties attached to them
                SQLFragment deleteObjSql = SQLFragment.unsafe("DELETE FROM ").append(getTinfoObject()).unsafeAppend(" WHERE ObjectId")
                        .appendInClause(objIdsToDeleteList, dialect)
                        .unsafeAppend(" AND NOT EXISTS (SELECT * FROM ")
                                .append(getTinfoObjectProperty().getSQLName())
                                .unsafeAppend(" OP "
                                    + " WHERE  OP.ObjectId = ")
                                .append(getTinfoObject().getSQLName())
                                .unsafeAppend(".ObjectId)");
                new SqlExecutor(getExpSchema()).execute(deleteObjSql);

                if (ownerObjIds.length > 0)
                {
                    SQLFragment deleteOwnerSql = SQLFragment.unsafe("DELETE FROM ").append(getTinfoObject()).unsafeAppend(" WHERE ObjectId")
                            .appendInClause(Arrays.asList(ownerObjIds), dialect)
                            .unsafeAppend(" AND NOT EXISTS (SELECT * FROM ")
                                    .append(getTinfoObject().getSQLName())
                                    .unsafeAppend(" SUBO "
                                        + " WHERE SUBO.OwnerObjectId = ")
                                    .append(getTinfoObject().getSQLName())
                                    .unsafeAppend(".ObjectId)");
                    new SqlExecutor(getExpSchema()).execute(deleteOwnerSql);
                }
            }
            // whew!
            clearCaches();
            t.commit();
        }
    }

    public static void deleteDomain(String domainURI, Container container) throws DomainNotFoundException
    {
        DomainDescriptor dd = getDomainDescriptor(domainURI, container);
        String msg;

        if (null == dd)
            throw new DomainNotFoundException(domainURI);

        if (!dd.getContainer().getId().equals(container.getId()))
        {
            // this domain was not created in this folder. Allow if in the project-level root
            if (!dd.getProject().getId().equals(container.getId()))
            {
                msg = "DeleteDomain: Domain can only be deleted in original container or from the project root "
                        + "\nDomain: " + domainURI + " project " + dd.getProject().getName() + " original container " + dd.getContainer().getPath();
                _log.error(msg);
                throw new RuntimeException(msg);
            }
        }
        try (Transaction transaction = getExpSchema().getScope().ensureTransaction())
        {
            SQLFragment selectPDsToDelete = SQLFragment.unsafe("SELECT DISTINCT PDM.PropertyId " +
                    " FROM ").append(getTinfoPropertyDomain()).unsafeAppend(" PDM " +
                    " INNER JOIN ").append(getTinfoDomainDescriptor()).unsafeAppend(" DD ON (PDM.DomainId = DD.DomainId) " +
                    " WHERE DD.DomainId = ? ", dd.getDomainId());

            Integer[] pdIdsToDelete = new SqlSelector(getExpSchema(), selectPDsToDelete).getArray(Integer.class);

            SQLFragment deletePDMs = SQLFragment.unsafe("DELETE FROM ").append(getTinfoPropertyDomain()).unsafeAppend(
                    " WHERE DomainId =  " +
                    " (SELECT DD.DomainId FROM ").append(getTinfoDomainDescriptor()).unsafeAppend(" DD " +
                    " WHERE DD.DomainId = ? )", dd.getDomainId());
            new SqlExecutor(getExpSchema()).execute(deletePDMs);

            if (pdIdsToDelete.length > 0)
            {
                for (Integer id : pdIdsToDelete)
                {
                    PropertyService.get().deleteValidatorsAndFormats(container, id);
                }

                SQLFragment deletePDs = SQLFragment.unsafe("DELETE FROM ").append(getTinfoPropertyDescriptor()).unsafeAppend(" WHERE PropertyId")
                        .appendInClause(Arrays.asList(pdIdsToDelete), getExpSchema().getSqlDialect())
                        .unsafeAppend(" AND Container = ? ").add(dd.getContainer().getId())
                        .unsafeAppend("AND NOT EXISTS (SELECT * FROM ")
                                .append(getTinfoObjectProperty().getSQLName())
                                .unsafeAppend(" OP "
                                    + "WHERE OP.PropertyId = ")
                                .append(getTinfoPropertyDescriptor().getSQLName())
                                .unsafeAppend(".PropertyId) "
                                    + "AND NOT EXISTS (SELECT * FROM ")
                                .append(getTinfoPropertyDomain().getSQLName())
                                .unsafeAppend(" PDM "
                                    + "WHERE PDM.PropertyId = ")
                                .append(getTinfoPropertyDescriptor().getSQLName())
                                .unsafeAppend(".PropertyId)");

                new SqlExecutor(getExpSchema()).execute(deletePDs);
            }

            SQLFragment deleteDD = SQLFragment.unsafe("DELETE FROM ").append(getTinfoDomainDescriptor()).unsafeAppend(
                    " WHERE DomainId = ? ", dd.getDomainId()).unsafeAppend(
                    "AND NOT EXISTS (SELECT * FROM ").append(getTinfoPropertyDomain()).unsafeAppend(" PDM " +
                    "WHERE PDM.DomainId = ").append(getTinfoDomainDescriptor()).unsafeAppend(".DomainId)");

            new SqlExecutor(getExpSchema()).execute(deleteDD);
            clearCaches();

            transaction.commit();
        }
    }

    /** Deletes domains whose storage schema no loaded module claims and the database no longer has. GH Issue 1612. */
    public static int deleteDomainsWithMissingStorage()
    {
        Map<String, String> existingSchemas = SchemaNameCache.get().getSchemaNameMap(getExpSchema().getScope());
        Set<String> claimedSchemas = ModuleLoader.getInstance().getModules().stream()
            .flatMap(module -> module.getSchemaNames().stream())
            .collect(Collectors.toCollection(CaseInsensitiveHashSet::new));

        SQLFragment sql = new SQLFragment()
            .unsafeAppend("SELECT DISTINCT StorageSchemaName FROM ").append(getTinfoDomainDescriptor())
            .unsafeAppend(" WHERE StorageSchemaName IS NOT NULL");
        List<String> storageSchemas = new SqlSelector(getExpSchema(), sql).getArrayList(String.class);

        return deleteDomainsInStorageSchemas(findMissingSchemas(storageSchemas, existingSchemas, claimedSchemas));
    }

    private static List<String> findMissingSchemas(Collection<String> storageSchemas, Map<String, String> existingSchemas, Set<String> claimedSchemas)
    {
        return storageSchemas.stream()
            .filter(name -> !existingSchemas.containsKey(name) && !claimedSchemas.contains(name))
            .toList();
    }

    /**
     * Deletes every domain stored in these schemas, plus the property descriptors, validators, conditional formats, and
     * default values no other domain uses. Bypasses DomainKind, whose module may be gone, and leaves storage tables alone.
     * @return the number of domains deleted
     */
    public static int deleteDomainsInStorageSchemas(@NotNull Collection<String> schemaNames)
    {
        if (schemaNames.isEmpty())
            return 0;

        DbSchema schema = getExpSchema();
        SqlDialect dialect = schema.getSqlDialect();
        SqlExecutor executor = new SqlExecutor(schema);

        try (Transaction transaction = schema.getScope().ensureTransaction())
        {
            List<String> lowerSchemaNames = schemaNames.stream().map(name -> name.toLowerCase(Locale.ROOT)).toList();
            Set<Integer> domainIds = new SqlSelector(schema, new SQLFragment()
                .unsafeAppend("SELECT DomainId FROM ").append(getTinfoDomainDescriptor())
                .unsafeAppend(" WHERE ").appendInClause("LOWER(StorageSchemaName)", lowerSchemaNames, dialect))
                .fillSet(Integer.class, new HashSet<>());

            if (domainIds.isEmpty())
                return 0;

            Set<Integer> propertyIds = new SqlSelector(schema, new SQLFragment()
                .unsafeAppend("SELECT DISTINCT pdm.PropertyId FROM ").append(getTinfoPropertyDomain(), "pdm")
                .unsafeAppend(" WHERE ").appendInClause("pdm.DomainId", domainIds, dialect)
                .unsafeAppend(" AND NOT EXISTS (SELECT 1 FROM ").append(getTinfoPropertyDomain(), "other")
                .unsafeAppend(" WHERE other.PropertyId = pdm.PropertyId AND ").appendNotInClause("other.DomainId", domainIds, dialect)
                .unsafeAppend(")"))
                .fillSet(Integer.class, new HashSet<>());

            Set<Integer> allPropertyIds = new SqlSelector(schema, new SQLFragment()
                .unsafeAppend("SELECT DISTINCT PropertyId FROM ").append(getTinfoPropertyDomain())
                .unsafeAppend(" WHERE ").appendInClause("DomainId", domainIds, dialect))
                .fillSet(Integer.class, new HashSet<>());

            deleteDefaultValues(propertyIds, allPropertyIds);

            executor.execute(new SQLFragment()
                .unsafeAppend("DELETE FROM ").append(getTinfoPropertyDomain())
                .unsafeAppend(" WHERE ").appendInClause("DomainId", domainIds, dialect));

            // Values other than defaults mean something outside these domains still uses the property
            List<Integer> keptIds = new SqlSelector(schema, new SQLFragment()
                .unsafeAppend("SELECT DISTINCT PropertyId FROM ").append(getTinfoObjectProperty())
                .unsafeAppend(" WHERE ").appendInClause("PropertyId", propertyIds, dialect))
                .getArrayList(Integer.class);
            if (!keptIds.isEmpty())
            {
                propertyIds.removeAll(keptIds);
                List<String> examples = keptIds.stream().limit(10).map(OntologyManager::getPropertyDescriptor).filter(Objects::nonNull).map(PropertyDescriptor::getPropertyURI).toList();
                _log.warn("Kept {} property descriptors that still have values but no longer belong to a domain, e.g., {}", keptIds.size(), examples);
            }

            for (TableInfo table : List.of(schema.getTable("PropertyValidator"), schema.getTable("ConditionalFormat"), getTinfoPropertyDescriptor()))
            {
                executor.execute(new SQLFragment()
                    .unsafeAppend("DELETE FROM ").append(table)
                    .unsafeAppend(" WHERE ").appendInClause("PropertyId", propertyIds, dialect));
            }

            // exp.List references its domain without cascading; these rows went with the dropped list schema
            executor.execute(new SQLFragment()
                .unsafeAppend("DELETE FROM ").append(schema.getTable("List"))
                .unsafeAppend(" WHERE ").appendInClause("DomainId", domainIds, dialect));

            executor.execute(new SQLFragment()
                .unsafeAppend("DELETE FROM ").append(getTinfoDomainDescriptor())
                .unsafeAppend(" WHERE ").appendInClause("DomainId", domainIds, dialect));

            clearCaches();
            transaction.commit();

            _log.info("Deleted {} domains and {} property descriptors stored in schemas {}", domainIds.size(), propertyIds.size(), schemaNames);
            return domainIds.size();
        }
    }

    /**
     * Forms remember default values per folder and user; they're the only values expected on a deleted domain's properties.
     * An object holding an exclusive property belongs to a deleted domain, so its values for that domain's shared
     * properties go too. Values for properties outside the deleted domains stay, and keep their object alive.
     */
    private static void deleteDefaultValues(Collection<Integer> exclusivePropertyIds, Collection<Integer> allPropertyIds)
    {
        if (exclusivePropertyIds.isEmpty())
            return;

        DbSchema schema = getExpSchema();
        SqlDialect dialect = schema.getSqlDialect();

        List<Long> objectIds = new SqlSelector(schema, appendDefaultValueUriFilter(new SQLFragment()
            .unsafeAppend("SELECT DISTINCT o.ObjectId FROM ").append(getTinfoObject(), "o")
            .unsafeAppend(" INNER JOIN ").append(getTinfoObjectProperty(), "op").unsafeAppend(" ON op.ObjectId = o.ObjectId")
            .unsafeAppend(" WHERE ").appendInClause("op.PropertyId", exclusivePropertyIds, dialect)))
            .getArrayList(Long.class);

        if (objectIds.isEmpty())
            return;

        List<Long> ownerIds = new SqlSelector(schema, appendDefaultValueUriFilter(new SQLFragment()
            .unsafeAppend("SELECT DISTINCT o.ObjectId FROM ").append(getTinfoObject(), "o")
            .unsafeAppend(" INNER JOIN ").append(getTinfoObject(), "child").unsafeAppend(" ON child.OwnerObjectId = o.ObjectId")
            .unsafeAppend(" WHERE ").appendInClause("child.ObjectId", objectIds, dialect)))
            .getArrayList(Long.class);

        new SqlExecutor(schema).execute(new SQLFragment()
            .unsafeAppend("DELETE FROM ").append(getTinfoObjectProperty())
            .unsafeAppend(" WHERE ").appendInClause("ObjectId", objectIds, dialect)
            .unsafeAppend(" AND ").appendInClause("PropertyId", allPropertyIds, dialect));

        // Owners last, once their children are gone
        deleteEmptyObjects(objectIds);
        deleteEmptyObjects(ownerIds);
    }

    private static SQLFragment appendDefaultValueUriFilter(SQLFragment sql)
    {
        // Prefixes may be followed by a domain kind qualifier, and "UserDefaultValue" also matches its parent objects
        return sql.unsafeAppend(" AND (o.ObjectURI LIKE ? OR o.ObjectURI LIKE ?)")
            .add("%:" + DefaultValueService.DOMAIN_DEFAULT_VALUE_LSID_PREFIX + "%")
            .add("%:" + DefaultValueService.USER_DEFAULT_VALUE_LSID_PREFIX + "%");
    }

    private static void deleteEmptyObjects(Collection<Long> objectIds)
    {
        if (objectIds.isEmpty())
            return;

        TableInfo object = getTinfoObject();
        new SqlExecutor(getExpSchema()).execute(new SQLFragment()
            .unsafeAppend("DELETE FROM ").append(object)
            .unsafeAppend(" WHERE ").appendInClause("ObjectId", objectIds, getSqlDialect())
            .unsafeAppend(" AND NOT EXISTS (SELECT 1 FROM ").append(getTinfoObjectProperty(), "op")
            .unsafeAppend(" WHERE op.ObjectId = ").append(object).unsafeAppend(".ObjectId)")
            .unsafeAppend(" AND NOT EXISTS (SELECT 1 FROM ").append(object, "child")
            .unsafeAppend(" WHERE child.OwnerObjectId = ").append(object).unsafeAppend(".ObjectId)"));
    }


    public static void deleteAllObjects(Container c, User user) throws ValidationException
    {
        Container projectContainer = c.getProject();
        if (null == projectContainer)
            projectContainer = c;

        try (Transaction transaction = getExpSchema().getScope().ensureTransaction())
        {
            if (!c.equals(projectContainer))
            {
                copyDescriptors(c, projectContainer);
            }

            SqlExecutor executor = new SqlExecutor(getExpSchema());

            // Owned objects should be in same container, so this should work
            SQLFragment deleteObjPropSql = SQLFragment.unsafe("DELETE FROM ").append(getTinfoObjectProperty()).unsafeAppend(" WHERE  ObjectId IN (SELECT ObjectId FROM ").append(getTinfoObject()).unsafeAppend(" WHERE Container = ?)", c);
            int deleted = executor.execute(deleteObjPropSql);
            SQLFragment deleteObjSql = SQLFragment.unsafe("DELETE FROM ").append(getTinfoObject()).unsafeAppend(" WHERE Container = ?", c);
            _log.debug("Deleting from exp.object in container {}", c);
            deleted += executor.execute(deleteObjSql);

            // delete property validator references on property descriptors
            PropertyService.get().deleteValidatorsAndFormats(c);

            // Drop tables directly and allow bulk delete calls below to clean up rows in exp.propertydescriptor,
            // exp.domaindescriptor, etc
            SQLFragment selectSQL = SQLFragment.unsafe("SELECT * FROM ").append(getTinfoDomainDescriptor()).unsafeAppend(" WHERE Container = ?", c);
            Collection<DomainDescriptor> dds = new SqlSelector(getExpSchema(), selectSQL).getCollection(DomainDescriptor.class);
            for (DomainDescriptor dd : dds)
            {
                StorageProvisioner.get().drop(PropertyService.get().getDomain(dd.getDomainId()));
            }

            SQLFragment deletePropDomSqlPD = SQLFragment.unsafe("DELETE FROM ").append(getTinfoPropertyDomain()).unsafeAppend(" WHERE PropertyId IN (SELECT PropertyId FROM ").append(getTinfoPropertyDescriptor()).unsafeAppend(" WHERE Container = ?)", c);
            deleted += executor.execute(deletePropDomSqlPD);
            SQLFragment deletePropDomSqlDD = SQLFragment.unsafe("DELETE FROM ").append(getTinfoPropertyDomain()).unsafeAppend(" WHERE DomainId IN (SELECT DomainId FROM ").append(getTinfoDomainDescriptor()).unsafeAppend(" WHERE Container = ?)", c);
            deleted += executor.execute(deletePropDomSqlDD);
            SQLFragment deleteDomSql = SQLFragment.unsafe("DELETE FROM ").append(getTinfoDomainDescriptor()).unsafeAppend(" WHERE Container = ?", c);
            deleted += executor.execute(deleteDomSql);
            // now delete the prop descriptors that are referenced in this container only
            SQLFragment deletePropSql = SQLFragment.unsafe("DELETE FROM ").append(getTinfoPropertyDescriptor()).unsafeAppend(" WHERE Container = ?", c);
            deleted += executor.execute(deletePropSql);

            // Earlier container-delete steps uncache what they delete, so the server-wide clear is only needed for rows deleted here
            if (deleted > 0)
                clearCaches();
            transaction.commit();
        }
    }

    private static void copyDescriptors(final Container c, final Container project) throws ValidationException
    {
        _log.debug("OntologyManager.copyDescriptors  {} {}", c.getName(), project.getName());

        // if c is (was) a project, then nothing to do
        if (c.getId().equals(project.getId()))
            return;

        // check to see if any Properties defined in this folder are used in other folders.
        // if so we will make a copy of all PDs and DDs to ensure no orphans
        SQLFragment sql = SQLFragment.unsafe(" SELECT O.ObjectURI, O.Container, PD.PropertyId, PD.PropertyURI  " +
                " FROM ").append(getTinfoPropertyDescriptor()).unsafeAppend(" PD " +
                " INNER JOIN ").append(getTinfoObjectProperty()).unsafeAppend(" OP ON PD.PropertyId = OP.PropertyId" +
                " INNER JOIN ").append(getTinfoObject()).unsafeAppend(" O ON (O.ObjectId = OP.ObjectId) " +
                " WHERE PD.Container = ? " +
                " AND O.Container <> PD.Container ", c);

        final Map<String, ObjectProperty> mObjsUsingMyProps = new HashMap<>();
        final List<Integer> propIds = new ArrayList<>();

        if (_log.isDebugEnabled())
        {
            try (ResultSet rs = new SqlSelector(getExpSchema(), sql).getResultSet())
            {
                ResultSetUtil.logData(rs);
            }
            catch (SQLException x)
            {
                throw new RuntimeException(x);
            }
        }

        new SqlSelector(getExpSchema(), sql).forEach(rs -> {
            String objURI = rs.getString(1);
            String objContainer = rs.getString(2);
            Integer propId = rs.getInt(3);
            String propURI = rs.getString(4);

            propIds.add(propId);

            Map<String, ObjectProperty> mtemp = getPropertyObjects(ContainerManager.getForId(objContainer), objURI);

            if (null != mtemp)
            {
                for (Map.Entry<String, ObjectProperty> entry : mtemp.entrySet())
                {
                    entry.getValue().setPropertyId(0);
                    if (entry.getValue().getPropertyURI().equals(propURI))
                        mObjsUsingMyProps.put(entry.getKey(), entry.getValue());
                }
            }
        });

        // For each property that is referenced outside its container, get the
        // domains that it belongs to and the other properties in those domains
        // so we can make copies of those domains and properties
        // Restrict it to properties and domains also in the same container

        if (!mObjsUsingMyProps.isEmpty())
        {
            SqlDialect dialect = getExpSchema().getSqlDialect();
            SQLFragment myPropsSql = SQLFragment.unsafe("SELECT PD.PropertyURI, DD.DomainURI " +
                    " FROM ").append(getTinfoPropertyDescriptor()).unsafeAppend(" PD " +
                    " LEFT JOIN (").append(getTinfoPropertyDomain()).unsafeAppend(" PDM " +
                    " INNER JOIN ").append(getTinfoPropertyDomain()).unsafeAppend(" PDM2 ON (PDM.DomainId = PDM2.DomainId) " +
                    " INNER JOIN ").append(getTinfoDomainDescriptor()).unsafeAppend(" DD ON (DD.DomainId = PDM.DomainId)) " +
                    " ON (PD.PropertyId = PDM2.PropertyId) " +
                    " WHERE PDM.PropertyId")
                    .appendInClause(propIds, dialect)
                    .unsafeAppend(" OR PD.PropertyId")
                    .appendInClause(propIds, dialect);

            if (_log.isDebugEnabled())
            {
                try (ResultSet rs = new SqlSelector(getExpSchema(), myPropsSql).getResultSet())
                {
                    ResultSetUtil.logData(rs, _log);
                }
                catch (SQLException x)
                {
                    throw new RuntimeException(x);
                }
            }

            new SqlSelector(getExpSchema(), myPropsSql).forEach(rsMyProps -> {
                String propUri = rsMyProps.getString(1);
                String domUri = rsMyProps.getString(2);
                PropertyDescriptor pd = getPropertyDescriptor(propUri, c);

                if (pd.getContainer().getId().equals(c.getId()))
                {
                    _log.debug("Removing property descriptor from cache. Key: {} descriptor: {}", getCacheKey(pd), pd);
                    PROP_DESCRIPTOR_CACHE.remove(getCacheKey(pd));
                    DOMAIN_PROPERTIES_CACHE.clear();
                    pd.setContainer(project);
                    pd.setPropertyId(0);
                    pd = ensurePropertyDescriptor(pd);
                }

                if (null != domUri)
                {
                    DomainDescriptor dd = getDomainDescriptor(domUri, c);
                    if (dd.getContainer().getId().equals(c.getId()))
                    {
                        uncache(dd);
                        dd = dd.edit()
                            .setContainer(project)
                            .setDomainId(0)
                            .build();
                        dd = ensureDomainDescriptor(dd);
                        ensurePropertyDomain(pd, dd);
                    }
                }
            });

            clearCaches();

            // now unhook the objects that refer to my properties and rehook them to the properties in their own project
            for (ObjectProperty op : mObjsUsingMyProps.values())
            {
                deleteProperty(op.getObjectURI(), op.getPropertyURI(), op.getContainer(), c);
                insertProperties(op.getContainer(), op.getObjectURI(), op);
            }
        }
    }

    private static void uncache(DomainDescriptor dd)
    {
        DOMAIN_DESCRIPTORS_BY_URI_CACHE.remove(getURICacheKey(dd));
        DOMAIN_DESC_BY_ID_CACHE.remove(dd.getDomainId());
        DOMAIN_PROPERTIES_CACHE.remove(getURICacheKey(dd));
        DOMAIN_DESCRIPTORS_BY_CONTAINER_CACHE.remove(dd.getContainer());
    }


    public static void moveContainer(@NotNull final Container c, @NotNull Container oldParent, @NotNull Container newParent) throws SQLException
    {
        _log.debug("OntologyManager.moveContainer  {} {}->{}", c.getName(), oldParent.getName(), newParent.getName());

        final Container oldProject = oldParent.getProject();
        Container newProject = newParent.getProject();
        if (null == newProject) // if container is promoted to a project
            newProject = c.getProject();

        if ((null != oldProject) && oldProject.getId().equals(newProject.getId()))
        {
            //the folder is being moved within the same project. No problems here
            return;
        }

        try (Transaction transaction = getExpSchema().getScope().ensureTransaction())
        {
            clearCaches();

            if (_log.isDebugEnabled())
            {
                try (ResultSet rs = new SqlSelector(getExpSchema(), SQLFragment.unsafe("SELECT * FROM ").append(getTinfoPropertyDescriptor()).unsafeAppend(" WHERE Container=").appendValue(c)).getResultSet())
                {
                    ResultSetUtil.logData(rs, _log);
                }
            }

            // update project of any descriptors in folder just moved
            TableInfo pdTable = getTinfoPropertyDescriptor();
            SQLFragment pdUpdate = SQLFragment.unsafe("UPDATE ").append(pdTable).unsafeAppend(" SET Project = ? WHERE Container = ?", newProject, c);

            // TODO The IN clause is a temporary work around solution to avoid unique key violation error when moving study folders.
            // Issue 30477: exclude project level properties descriptors (such as Study) that already exist
            pdUpdate.unsafeAppend(" AND PropertyUri NOT IN (SELECT PropertyUri FROM ").append(pdTable).unsafeAppend(" WHERE Project = ? AND PropertyUri IN (SELECT PropertyUri FROM ", newProject)
                .append(pdTable).unsafeAppend(" WHERE Container = ?))", c);

            new SqlExecutor(getExpSchema()).execute(pdUpdate);

            if (_log.isDebugEnabled())
            {
                try (ResultSet rs = new SqlSelector(getExpSchema(), SQLFragment.unsafe("SELECT * FROM ").append(getTinfoDomainDescriptor()).unsafeAppend(" WHERE Container=").appendValue(c)).getResultSet())
                {
                    ResultSetUtil.logData(rs, _log);
                }
            }

            TableInfo ddTable = getTinfoDomainDescriptor();
            SQLFragment ddUpdate = SQLFragment.unsafe("UPDATE ").append(ddTable).unsafeAppend(" SET Project = ? WHERE Container = ?", newProject, c);

            // TODO The IN clause is a temporary work around solution to avoid unique key violation error when moving study folders.
            // Issue 30477: exclude project level domain descriptors (such as Study) that already exist
            ddUpdate.unsafeAppend(" AND DomainUri NOT IN (SELECT DomainUri FROM ").append(ddTable).unsafeAppend(" WHERE Project = ? AND DomainUri IN (SELECT DomainUri FROM ", newProject)
                .append(ddTable).unsafeAppend(" WHERE Container = ?))", c);

            new SqlExecutor(getExpSchema()).execute(ddUpdate);

            if (null == oldProject) // if container was a project & demoted I'm done
            {
                transaction.commit();
                return;
            }

            // this method makes sure I'm not getting rid of descriptors used by another folder
            // it is shared by ContainerDelete
            copyDescriptors(c, oldProject);

            // if my objects refer to project-scoped properties I need a copy of those properties
            SQLFragment sql = SQLFragment.unsafe(" SELECT O.ObjectURI, PD.PropertyURI, PD.PropertyId, PD.Container  " +
                    " FROM ").append(getTinfoPropertyDescriptor()).unsafeAppend(" PD " +
                    " INNER JOIN ").append(getTinfoObjectProperty()).unsafeAppend(" OP ON PD.PropertyId = OP.PropertyId" +
                    " INNER JOIN ").append(getTinfoObject()).unsafeAppend(" O ON (O.ObjectId = OP.ObjectId) " +
                    " WHERE O.Container = ? " +
                    " AND O.Container <> PD.Container " +
                    " AND PD.Project NOT IN (?,?) ", c, ContainerManager.getSharedContainer(), newProject);

            if (_log.isDebugEnabled())
            {
                try (ResultSet rs = new SqlSelector(getExpSchema(), sql).getResultSet())
                {
                    ResultSetUtil.logData(rs, _log);
                }
            }


            final Map<String, ObjectProperty> mMyObjsThatRefProjProps = new HashMap<>();
            final List<Integer> propIds = new ArrayList<>();

            new SqlSelector(getExpSchema(), sql).forEach(rs -> {
                String objURI = rs.getString(1);
                String propURI = rs.getString(2);
                Integer propId = rs.getInt(3);

                propIds.add(propId);

                Map<String, ObjectProperty> mtemp = getPropertyObjects(c, objURI);

                if (null != mtemp)
                {
                    for (Map.Entry<String, ObjectProperty> entry : mtemp.entrySet())
                    {
                        if (entry.getValue().getPropertyURI().equals(propURI))
                            mMyObjsThatRefProjProps.put(entry.getKey(), entry.getValue());
                    }
                }
            });

            // this sql gets all properties i ref and the domains they belong to and the
            // other properties in those domains
            //todo  what about materialsource ?
            if (!mMyObjsThatRefProjProps.isEmpty())
            {
                SQLFragment refdPropsSql = SQLFragment.unsafe("SELECT PD.PropertyURI, DD.DomainURI, PD.PropertyId " +
                        " FROM ").append(getTinfoPropertyDescriptor()).unsafeAppend(" PD " +
                        " LEFT JOIN (").append(getTinfoPropertyDomain()).unsafeAppend(" PDM " +
                        " INNER JOIN ").append(getTinfoPropertyDomain()).unsafeAppend(" PDM2 ON (PDM.DomainId = PDM2.DomainId) " +
                        " INNER JOIN ").append(getTinfoDomainDescriptor()).unsafeAppend(" DD ON (DD.DomainId = PDM.DomainId)) " +
                        " ON (PD.PropertyId = PDM2.PropertyId) " +
                        " WHERE PDM.PropertyId")
                        .appendInClause(propIds, getExpSchema().getSqlDialect());

                if (_log.isDebugEnabled())
                {
                    try (ResultSet rs = new SqlSelector(getExpSchema(), refdPropsSql).getResultSet())
                    {
                        ResultSetUtil.logData(rs, _log);
                    }
                }

                final Container fNewProject = newProject;

                new SqlSelector(getExpSchema(), refdPropsSql).forEach(rsPropsRefdByMe -> {
                    String propUri = rsPropsRefdByMe.getString(1);
                    String domUri = rsPropsRefdByMe.getString(2);
                    PropertyDescriptor pd = getPropertyDescriptor(propUri, oldProject);

                    if (null != pd)
                    {
                        // To prevent iterating over a property descriptor update more than once
                        // we check to make sure both the container and project are equivalent to the updated
                        // location
                        if (!pd.getContainer().equals(c) || !pd.getProject().equals(fNewProject))
                        {
                            pd.setContainer(c);
                            pd.setPropertyId(0);
                        }

                        pd = ensurePropertyDescriptor(pd);
                    }

                    if (null != domUri)
                    {
                        DomainDescriptor dd = getDomainDescriptor(domUri, oldProject);

                        // To prevent iterating over a domain descriptor update more than once
                        // we check to make sure both the container and project are equivalent to the updated
                        // location
                        if (!dd.getContainer().equals(c) || !dd.getProject().equals(fNewProject))
                        {
                            dd = dd.edit().setContainer(c).setDomainId(0).build();
                        }

                        dd = ensureDomainDescriptor(dd);
                        ensurePropertyDomain(pd, dd);
                    }
                });

                for (ObjectProperty op : mMyObjsThatRefProjProps.values())
                {
                    deleteProperty(op.getObjectURI(), op.getPropertyURI(), op.getContainer(), oldProject);
                    // Treat it as new so it's created in the target container as needed
                    op.setPropertyId(0);
                    insertProperties(op.getContainer(), op.getObjectURI(), op);
                }
                clearCaches();
            }

            transaction.commit();
        }
        catch (ValidationException ve)
        {
            throw new SQLException(ve.getMessage());
        }
    }

    private static PropertyDescriptor ensurePropertyDescriptor(String propertyURI, PropertyType type, String name, Container container)
    {
        PropertyDescriptor pdNew = new PropertyDescriptor(propertyURI, type, name, container);
        return ensurePropertyDescriptor(pdNew);
    }


    private static PropertyDescriptor ensurePropertyDescriptor(PropertyDescriptor pdIn)
    {
        if (null == pdIn.getContainer())
        {
            assert false : "Container should be set on PropertyDescriptor";
            pdIn.setContainer(ContainerManager.getSharedContainer());
        }

        PropertyDescriptor pd = getPropertyDescriptor(pdIn.getPropertyURI(), pdIn.getContainer());
        if (null == pd)
        {
            assert pdIn.getPropertyId() == 0;
            /* return 1 if inserted 0 if not inserted, uses OUT parameter for new PropertyDescriptor */
            PropertyDescriptor[] out = new PropertyDescriptor[1];
            int rowcount = insertPropertyIfNotExists(null, pdIn, out);
            pd = out[0];
            if (1 == rowcount && null != pd)
            {
                _log.debug("Removing property descriptor from cache. Key: {} descriptor: {}", getCacheKey(pd), pd);
                PROP_DESCRIPTOR_CACHE.remove(getCacheKey(pd));
                return pd;
            }
            if (null == pd)
            {
                throw OptimisticConflictException.create(Table.ERROR_DELETED);
            }
        }

        if (pd.equals(pdIn))
        {
            return pd;
        }
        else
        {
            List<String> colDiffs = comparePropertyDescriptors(pdIn, pd);

            if (colDiffs.isEmpty())
            {
                // if the descriptor differs by container only and the requested descriptor is in the project fldr
                if (!pdIn.getContainer().getId().equals(pd.getContainer().getId()) &&
                        pdIn.getContainer().getId().equals(pdIn.getProject().getId()))
                {
                    pdIn.setPropertyId(pd.getPropertyId());
                    pd = updatePropertyDescriptor(pdIn);
                }
                return pd;
            }

            // you are allowed to update if you are coming from the project root, or if  you are in the container
            // in which the descriptor was created
            boolean fUpdateIfExists = pdIn.getContainer().getId().equals(pd.getContainer().getId())
                    || pdIn.getContainer().getId().equals(pdIn.getProject().getId());


            boolean fMajorDifference = colDiffs.toString().contains("RangeURI") || colDiffs.toString().contains("PropertyType");

            String errmsg = "ensurePropertyDescriptor:  descriptor In different from Found for " + colDiffs +
                    "\n\t Descriptor In: " + pdIn +
                    "\n\t Descriptor Found: " + pd;

            if (fUpdateIfExists)
            {
                //todo:  pass list of cols to update
                pdIn.setPropertyId(pd.getPropertyId());
                pd = updatePropertyDescriptor(pdIn);
                if (fMajorDifference)
                    _log.debug(errmsg);
            }
            else
            {
                if (fMajorDifference)
                    _log.error(errmsg);
                else
                    _log.debug(errmsg);
            }
        }
        return pd;
    }


    private static int insertPropertyIfNotExists(User user, PropertyDescriptor pd, PropertyDescriptor[] out)
    {
        TableInfo t = getTinfoPropertyDescriptor();
        try (Connection conn = t.getSchema().getScope().getConnection();
            ParameterMapStatement stmt = getInsertStmt(conn, user, t, true))
        {
            ObjectFactory<PropertyDescriptor> f = ObjectFactory.Registry.getFactory(PropertyDescriptor.class);
            Map<String, Object> m = f.toMap(pd, null);
            stmt.putAll(m);
            int rowcount = stmt.execute();
            SQLFragment reselect = SQLFragment.unsafe("SELECT * FROM exp.propertydescriptor WHERE propertyuri=? AND container=?", pd.getPropertyURI(), pd.getContainer());
            out[0] = (new SqlSelector(getExpSchema(), reselect).getObject(PropertyDescriptor.class));
            return rowcount;
        }
        catch(SQLException sqlx)
        {
            throw ExceptionFramework.Spring.translate(getExpSchema().getScope(), "insertPropertyIfNotExists", sqlx);
        }
    }


    private static List<String> comparePropertyDescriptors(PropertyDescriptor pdIn, PropertyDescriptor pd)
    {
        List<String> colDiffs = new ArrayList<>();

        // if the returned pd is in a different project, it better be the shared project
        if (!pd.getProject().equals(pdIn.getProject()) && !pd.getProject().equals(ContainerManager.getSharedContainer()))
            colDiffs.add("Project");

        // check the pd values that can't change
        if (!pd.getRangeURI().equals(pdIn.getRangeURI()))
            colDiffs.add("RangeURI");
        if (!Objects.equals(pd.getPropertyType(), pdIn.getPropertyType()))
            colDiffs.add("PropertyType");

        if (pdIn.getPropertyId() != 0 && pd.getPropertyId() != pdIn.getPropertyId())
            colDiffs.add("PropertyId");

        if (!Objects.equals(pdIn.getName(), pd.getName()))
            colDiffs.add("Name");

        if (!Objects.equals(pdIn.getConceptURI(), pd.getConceptURI()))
            colDiffs.add("ConceptURI");

        if (!Objects.equals(pdIn.getDescription(), pd.getDescription()))
            colDiffs.add("Description");

        if (!Objects.equals(pdIn.getFormat(), pd.getFormat()))
            colDiffs.add("Format");

        if (!Objects.equals(pdIn.getLabel(), pd.getLabel()))
            colDiffs.add("Label");

        if (pdIn.isHidden() != pd.isHidden())
            colDiffs.add("IsHidden");

        if (pdIn.isMvEnabled() != pd.isMvEnabled())
            colDiffs.add("IsMvEnabled");

        if (!Objects.equals(pdIn.getLookupContainer(), pd.getLookupContainer()))
            colDiffs.add("LookupContainer");

        if (!Objects.equals(pdIn.getLookupSchema(), pd.getLookupSchema()))
            colDiffs.add("LookupSchema");

        if (!Objects.equals(pdIn.getLookupQuery(), pd.getLookupQuery()))
            colDiffs.add("LookupQuery");

        if (!Objects.equals(pdIn.getDerivationDataScope(), pd.getDerivationDataScope()))
            colDiffs.add("DerivationDataScope");

        if (!Objects.equals(pdIn.getSourceOntology(), pd.getSourceOntology()))
            colDiffs.add("SourceOntology");

        if (!Objects.equals(pdIn.getConceptImportColumn(), pd.getConceptImportColumn()))
            colDiffs.add("ConceptImportColumn");

        if (!Objects.equals(pdIn.getConceptLabelColumn(), pd.getConceptLabelColumn()))
            colDiffs.add("ConceptLabelColumn");

        if (!Objects.equals(pdIn.getPrincipalConceptCode(), pd.getPrincipalConceptCode()))
            colDiffs.add("PrincipalConceptCode");

        if (!Objects.equals(pdIn.getConceptSubtree(), pd.getConceptSubtree()))
            colDiffs.add("ConceptSubtree");

        if (pdIn.isScannable() != pd.isScannable())
            colDiffs.add("Scannable");

        return colDiffs;
    }

    public static DomainDescriptor ensureDomainDescriptor(String domainURI, String name, Container container)
    {
        String trimmedName = StringUtils.trimToNull(name);
        if (trimmedName == null)
            throw new IllegalArgumentException("Non-blank name is required.");
        DomainDescriptor dd = new DomainDescriptor.Builder(domainURI, container).setName(trimmedName).build();
        return ensureDomainDescriptor(dd);
    }

    /** Inserts or updates the domain as appropriate */
    @NotNull
    public static DomainDescriptor ensureDomainDescriptor(DomainDescriptor ddIn)
    {
        DomainDescriptor dd = null;
        // Try to find the previous version of the domain
        if (ddIn.getDomainId() > 0)
        {
            // Try checking the cache first for a value to compare against
            dd = getDomainDescriptor(ddIn.getDomainId());

            // Since we cache mutable objects, get a fresh copy from the DB if the cache returned the same object that
            // was passed in so we can do a diff against what's currently in the DB to see if we need to update
            if (dd == ddIn)
            {
                dd = new TableSelector(getTinfoDomainDescriptor()).getObject(ddIn.getDomainId(), DomainDescriptor.class);
            }
        }
        if (dd == null)
        {
            dd = getDomainDescriptor(ddIn.getDomainURI(), ddIn.getContainer());
        }

        if (null == dd)
        {
            try
            {
                DbSchema expSchema = getExpSchema();
                // ensureDomainDescriptor() shouldn't fail if there is a race condition, however Table.insert() will throw if row exists, so can't use that
                // also a constraint violation will kill any current transaction
                // CONSIDER to generalize add an option to check for existing row to Table.insert(ColumnInfo[] keyCols, Object[] keyValues)
                SQLFragment timestamp = expSchema.getSqlDialect().getSqlTypeNameAsSql(JdbcType.TIMESTAMP);
                String templateJson = null==ddIn.getTemplateInfo() ? null : ddIn.getTemplateInfo().toJSON();
                SQLFragment insert = SQLFragment.unsafe(
                        "INSERT INTO ").append(getTinfoDomainDescriptor())
                        .unsafeAppend(" (Name, DomainURI, Description, Container, Project, StorageTableName, StorageSchemaName, ModifiedBy, Modified, TemplateInfo, SystemFieldConfig)\n"
                                    + "SELECT ?,?,?,?,?,?,?,CAST(NULL AS INT),CAST(NULL AS ")
                                .append(timestamp)
                                .unsafeAppend("),?,?\n")
                        .addAll(ddIn.getName(), ddIn.getDomainURI(), ddIn.getDescription(), ddIn.getContainer(), ddIn.getProject(), ddIn.getStorageTableName(), ddIn.getStorageSchemaName(), templateJson, ddIn.getSystemFieldConfig())
                .unsafeAppend("WHERE NOT EXISTS (SELECT * FROM ").append(getTinfoDomainDescriptor(),"x").unsafeAppend(" WHERE x.DomainURI=? AND x.Project=?)\n")
                .add(ddIn.getDomainURI()).add(ddIn.getProject());
                // belt and suspenders approach to avoiding constraint violation exception
                insert.unsafeAppend(" ON CONFLICT ON CONSTRAINT uq_domaindescriptor DO NOTHING");
                int count;
                try (var tx = expSchema.getScope().ensureTransaction())
                {
                    count = new SqlExecutor(expSchema.getScope()).execute(insert);
                    tx.commit();
                }

                // alternately we could reselect rowid and then we wouldn't need this separate round trip
                dd = fetchDomainDescriptorFromDB(ddIn.getDomainURI(), ddIn.getContainer());
                if (count > 0)
                {
                    if (null == dd) // don't expect this
                        throw OptimisticConflictException.create(Table.ERROR_DELETED);
                    // We may have a cached miss that we need to clear
                    uncache(dd);
                    return dd;
                }
                // fall through to update case()
            }
            catch (RuntimeSQLException x)
            {
                // might be an optimistic concurrency problem see 16126
                dd = getDomainDescriptor(ddIn.getDomainURI(), ddIn.getContainer());
                if (null == dd)
                    throw x;
            }
        }

        if (!dd.deepEquals(ddIn))
        {
            DomainDescriptor ddToSave = ddIn.edit().setDomainId(dd.getDomainId()).build();
            dd = Table.update(null, getTinfoDomainDescriptor(), ddToSave, ddToSave.getDomainId());
            DOMAIN_DESCRIPTORS_BY_URI_CACHE.remove(getURICacheKey(ddIn));
            DOMAIN_DESCRIPTORS_BY_URI_CACHE.remove(getURICacheKey(dd));
            DOMAIN_DESC_BY_ID_CACHE.remove(dd.getDomainId());
            DOMAIN_PROPERTIES_CACHE.remove(getURICacheKey(ddIn));
            DOMAIN_DESCRIPTORS_BY_CONTAINER_CACHE.clear();
        }
        return dd;
    }

    private static void ensurePropertyDomain(PropertyDescriptor pd, DomainDescriptor dd)
    {
        ensurePropertyDomain(pd, dd, 0);
    }

    public static PropertyDescriptor ensurePropertyDomain(PropertyDescriptor pd, DomainDescriptor dd, int sortOrder)
    {
        if (null == pd)
            throw new IllegalArgumentException("Must supply a PropertyDescriptor");
        if (null == dd)
            throw new IllegalArgumentException("Must supply a DomainDescriptor");

        // Consider: We should check that the pd and dd have been persisted (aka have a non-zero id)

        if (!pd.getContainer().equals(dd.getContainer())
                && !pd.getProject().equals(ContainerManager.getSharedContainer()))
            throw new IllegalStateException("ensurePropertyDomain:  property " + pd.getPropertyURI() + " not in same container as domain " + dd.getDomainURI());

        SQLFragment sqlInsert = SQLFragment.unsafe("INSERT INTO ").append(getTinfoPropertyDomain()).unsafeAppend(" ( PropertyId, DomainId, Required, SortOrder ) " +
                " SELECT ?, ?, ?, ? WHERE NOT EXISTS (SELECT * FROM ").append(getTinfoPropertyDomain()).unsafeAppend(
                " WHERE PropertyId=? AND DomainId=?)");
        sqlInsert.add(pd.getPropertyId());
        sqlInsert.add(dd.getDomainId());
        sqlInsert.add(pd.isRequired());
        sqlInsert.add(sortOrder);
        sqlInsert.add(pd.getPropertyId());
        sqlInsert.add(dd.getDomainId());
        int count = new SqlExecutor(getExpSchema()).execute(sqlInsert);
        // if 0 rows affected, we should do an update to make sure required is correct
        if (count == 0)
        {
            SQLFragment sqlUpdate = SQLFragment.unsafe("UPDATE ").append(getTinfoPropertyDomain()).unsafeAppend(" SET Required = ?, SortOrder = ? WHERE PropertyId=? AND DomainId= ?");
            sqlUpdate.add(pd.isRequired());
            sqlUpdate.add(sortOrder);
            sqlUpdate.add(pd.getPropertyId());
            sqlUpdate.add(dd.getDomainId());
            new SqlExecutor(getExpSchema()).execute(sqlUpdate);
        }
        DOMAIN_PROPERTIES_CACHE.remove(getURICacheKey(dd));
        return pd;
    }


    private static void insertPropertiesBulk(Container container, List<? extends PropertyRow> props, boolean insertNullValues) throws SQLException
    {
        List<List<?>> floats = new ArrayList<>();
        List<List<?>> dates = new ArrayList<>();
        List<List<?>> strings = new ArrayList<>();
        List<List<?>> mvIndicators = new ArrayList<>();

        for (PropertyRow property : props)
        {
            if (null == property)
                continue;

            long objectId = property.getObjectId();
            int propertyId = property.getPropertyId();
            String mvIndicator = property.getMvIndicator();
            assert mvIndicator == null || MvUtil.isMvIndicator(mvIndicator, container) : "Attempt to insert an invalid missing value indicator: " + mvIndicator;

            if (null != property.getFloatValue())
                floats.add(Arrays.asList(objectId, propertyId, property.getFloatValue(), mvIndicator));
            else if (null != property.getDateTimeValue())
                dates.add(Arrays.asList(objectId, propertyId, new java.sql.Timestamp(property.getDateTimeValue().getTime()), mvIndicator));
            else if (null != property.getStringValue())
                strings.add(Arrays.asList(objectId, propertyId, property.getStringValue(), mvIndicator));
            else if (null != mvIndicator)
            {
                mvIndicators.add(Arrays.asList(objectId, propertyId, property.getTypeTag(), mvIndicator));
            }
            else if (insertNullValues)
            {
                strings.add(Arrays.asList(objectId, propertyId, null, null));
            }
        }

        assert getExpSchema().getScope().isTransactionActive();

        if (!dates.isEmpty())
        {
            SQLFragment sql = SQLFragment.unsafe("INSERT INTO ").append(getTinfoObjectProperty()).unsafeAppend(" (ObjectId, PropertyId, TypeTag, DateTimeValue, MvIndicator) VALUES (?,?,'d',?, ?)");
            Table.batchExecute(getExpSchema(), sql, dates);
        }

        if (!floats.isEmpty())
        {
            SQLFragment sql = SQLFragment.unsafe("INSERT INTO ").append(getTinfoObjectProperty()).unsafeAppend(" (ObjectId, PropertyId, TypeTag, FloatValue, MvIndicator) VALUES (?,?,'f',?, ?)");
            Table.batchExecute(getExpSchema(), sql, floats);
        }

        if (!strings.isEmpty())
        {
            SQLFragment sql = SQLFragment.unsafe("INSERT INTO ").append(getTinfoObjectProperty()).unsafeAppend(" (ObjectId, PropertyId, TypeTag, StringValue, MvIndicator) VALUES (?,?,'s',?, ?)");
            Table.batchExecute(getExpSchema(), sql, strings);
        }

        if (!mvIndicators.isEmpty())
        {
            SQLFragment sql = SQLFragment.unsafe("INSERT INTO ").append(getTinfoObjectProperty()).unsafeAppend(" (ObjectId, PropertyId, TypeTag, MvIndicator) VALUES (?,?,?,?)");
            Table.batchExecute(getExpSchema(), sql, mvIndicators);
        }

        clearPropertyCache();
    }

    public static void deleteProperty(String objectURI, String propertyURI, Container objContainer, Container propContainer)
    {
        OntologyObject o = getOntologyObject(objContainer, objectURI);
        if (o == null)
            return;

        PropertyDescriptor pd = getPropertyDescriptor(propertyURI, propContainer);
        if (pd == null)
            return;

        deleteProperty(o, pd);
    }

    public static void deleteProperty(OntologyObject o, PropertyDescriptor pd)
    {
        deleteProperty(o, pd, true);
    }

    public static void deleteProperty(OntologyObject o, PropertyDescriptor pd, boolean deleteCache)
    {
        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("ObjectId"), o.getObjectId());
        filter.addCondition(FieldKey.fromParts("PropertyId"), pd.getPropertyId());
        Table.delete(getTinfoObjectProperty(), filter);

        if (deleteCache)
            clearPropertyCache(o.getObjectURI());
    }

    /**
     * Delete properties owned by the objects.
     */
    public static void deleteProperties(Container objContainer, long objectId)
    {
        deleteProperties(objContainer, SQLFragment.unsafe(" = ?", objectId));
    }
    public static void deleteProperties(Container objContainer, SQLFragment objectIdClause)
    {
        SQLFragment objectUriSql = SQLFragment.unsafe("SELECT ObjectURI FROM ")
                .append(getTinfoObject(), "o")
                .unsafeAppend(" WHERE ObjectId ");
        objectUriSql.append(objectIdClause);

        List<String> objectURIs = new SqlSelector(getExpSchema(), objectUriSql).getArrayList(String.class);

        SQLFragment sqlDeleteProperties = SQLFragment.unsafe("DELETE FROM ")
                .append(getTinfoObjectProperty())
                .unsafeAppend(" WHERE ObjectId IN (SELECT ObjectId FROM ")
                .append(getTinfoObject())
                .unsafeAppend(" WHERE Container = ? AND ObjectId ")
                .add(objContainer)
                .append(objectIdClause)
                .unsafeAppend(")");

        new SqlExecutor(getExpSchema()).execute(sqlDeleteProperties);

        for (String uri : objectURIs)
        {
            clearPropertyCache(uri);
        }
    }

    /**
     * Removes the property from a single domain, and completely deletes it if there are no other references
     */
    public static void removePropertyDescriptorFromDomain(DomainProperty domainProp)
    {
        SQLFragment deletePropDomSql = SQLFragment.unsafe("DELETE FROM ").append(getTinfoPropertyDomain()).unsafeAppend(" WHERE PropertyId = ? AND DomainId = ?", domainProp.getPropertyId(), domainProp.getDomain().getTypeId());
        SqlExecutor executor = new SqlExecutor(getExpSchema());
        DbScope dbScope = getExpSchema().getScope();
        try (Transaction transaction = dbScope.ensureTransaction())
        {
            executor.execute(deletePropDomSql);
            // Check if there are any other usages
            SQLFragment otherUsagesSQL = SQLFragment.unsafe("SELECT DomainId FROM ").append(getTinfoPropertyDomain()).unsafeAppend(" WHERE PropertyId = ?", domainProp.getPropertyId());
            if (!new SqlSelector(dbScope, otherUsagesSQL).exists())
            {
                deletePropertyDescriptor(domainProp.getPropertyDescriptor());
            }
            transaction.commit();
        }
    }

    /**
     * Completely deletes the property from the database
     */
    public static void deletePropertyDescriptor(PropertyDescriptor pd)
    {
        int propId = pd.getPropertyId();

        SQLFragment deleteObjPropSql = SQLFragment.unsafe("DELETE FROM ").append(getTinfoObjectProperty()).unsafeAppend(" WHERE PropertyId = ?", propId);
        SQLFragment deletePropDomSql = SQLFragment.unsafe("DELETE FROM ").append(getTinfoPropertyDomain()).unsafeAppend(" WHERE PropertyId = ?", propId);
        SQLFragment deletePropSql = SQLFragment.unsafe("DELETE FROM ").append(getTinfoPropertyDescriptor()).unsafeAppend(" WHERE PropertyId = ?", propId);

        DbScope dbScope = getExpSchema().getScope();
        SqlExecutor executor = new SqlExecutor(getExpSchema());
        try (Transaction transaction = dbScope.ensureTransaction())
        {
            executor.execute(deleteObjPropSql);
            executor.execute(deletePropDomSql);
            executor.execute(deletePropSql);
            ProjectUriKey key = getCacheKey(pd);
            _log.debug("Removing property descriptor from cache. Key: {} descriptor: {}", key, pd);
            PROP_DESCRIPTOR_CACHE.remove(key);
            DOMAIN_PROPERTIES_CACHE.clear();
            transaction.commit();
        }
    }

    /***
     * @deprecated Use {@link #insertProperties(Container, User, String, ObjectProperty...)} so that a user can be
     * supplied.
     */
    @Deprecated
    public static void insertProperties(Container container, @Nullable String ownerObjectLsid, ObjectProperty... properties) throws ValidationException
    {
        User user = HttpView.hasCurrentView() ? HttpView.currentContext().getUser() : null;
        insertProperties(container, user, ownerObjectLsid, properties);
    }

    public static void insertProperties(Container container, User user, @Nullable String ownerObjectLsid, ObjectProperty... properties) throws ValidationException
    {
        insertProperties(container, user, ownerObjectLsid, false, properties);
    }

    public static void insertProperties(Container container, User user, @Nullable String ownerObjectLsid, boolean skipValidation, ObjectProperty... properties) throws ValidationException
    {
        insertProperties(container, user, ownerObjectLsid, skipValidation, false, properties);
    }

    public static void insertProperties(Container container, User user, @Nullable String ownerObjectLsid, boolean skipValidation, boolean insertNullValues, ObjectProperty... properties) throws ValidationException
    {
        try (Transaction transaction = getExpSchema().getScope().ensureTransaction())
        {
            Long parentId = ownerObjectLsid == null ? null : ensureObject(container, ownerObjectLsid);
            HashMap<String, PropertyDescriptor> descriptors = new HashMap<>();
            HashMap<String, Long> objects = new HashMap<>();
            List<ValidationError> errors = new ArrayList<>();

            ValidatorContext validatorCache = new ValidatorContext(container, user);

            for (ObjectProperty property : properties)
            {
                if (null == property)
                    continue;

                property.setObjectOwnerId(parentId);

                PropertyDescriptor pd = descriptors.get(property.getPropertyURI());
                if (0 == property.getPropertyId())
                {
                    if (null == pd)
                    {
                        PropertyDescriptor pdIn = new PropertyDescriptor(property.getPropertyURI(), property.getPropertyType(), property.getName(), container);
                        pdIn.setFormat(property.getFormat());
                        pd = getPropertyDescriptor(pdIn.getPropertyURI(), pdIn.getContainer());

                        if (null == pd)
                            pd = ensurePropertyDescriptor(pdIn);

                        descriptors.put(property.getPropertyURI(), pd);
                    }
                    property.setPropertyId(pd.getPropertyId());
                }
                if (0 == property.getObjectId())
                {
                    Long objectId = objects.get(property.getObjectURI());
                    if (null == objectId)
                    {
                        // I'm assuming all properties are in the same container
                        objectId = ensureObject(property.getContainer(), property.getObjectURI(), property.getObjectOwnerId());
                        objects.put(property.getObjectURI(), objectId);
                    }
                    property.setObjectId(objectId);
                }
                if (pd == null)
                {
                    pd = getPropertyDescriptor(property.getPropertyId());
                }
                if (!skipValidation)
                {
                    validateProperty(PropertyService.get().getPropertyValidators(pd), pd, property, errors, validatorCache);
                }
            }

            if (!errors.isEmpty())
                throw new ValidationException(errors);

            insertPropertiesBulk(container, List.of(properties), insertNullValues);

            transaction.commit();
        }
        catch (SQLException x)
        {
            throw new RuntimeSQLException(x);
        }
    }


    public static PropertyDescriptor getPropertyDescriptor(long propertyId)
    {
        return new TableSelector(getTinfoPropertyDescriptor()).getObject(propertyId, PropertyDescriptor.class);
    }


    public static PropertyDescriptor getPropertyDescriptor(String propertyURI, Container c)
    {
        // cache lookup by project. if not found at project level, check to see if global
        ProjectUriKey key = getCacheKey(propertyURI, c);
        PropertyDescriptor pd = PROP_DESCRIPTOR_CACHE.get(key);
        if (null != pd)
            return pd;

        key = getCacheKey(propertyURI, ContainerManager.getSharedContainer());
        return PROP_DESCRIPTOR_CACHE.get(key);
    }

    private static TableSelector getPropertyDescriptorTableSelector(
            Container c, User user,
            Set<Domain> domains,
            @Nullable String searchTerm,
            @Nullable SimpleFilter propertyFilter,
            @Nullable String sortColumn)
    {
        final FieldKey propertyIdKey = FieldKey.fromParts("propertyId");

        // To filter by domain kind, we query the exp.DomainProperty table and filter by domainId.
        // To construct a PropertyDescriptor, we will need to traverse the lookup to exp.PropertyDescriptor and select all of its columns.
        List<FieldKey> fields = new ArrayList<>();
        fields.add(FieldKey.fromParts("domainId"));
        for (ColumnInfo col : getTinfoPropertyDescriptor().getColumns())
        {
            fields.add(new FieldKey(propertyIdKey, col.getName()));
        }
        var colMap = QueryService.get().getColumns(getTinfoPropertyDomain(), fields);

        var filter = new SimpleFilter();
        if (propertyFilter != null)
        {
            filter.addAllClauses(propertyFilter);
        }

        filter.addCondition(new FieldKey(propertyIdKey, "container"), c.getId());

        if (!domains.isEmpty())
        {
            filter.addInClause(FieldKey.fromParts("domainId"), domains.stream().map(Domain::getTypeId).collect(Collectors.toSet()));
        }

        if (searchTerm != null)
        {
            // Apply Q filter to only some of the text columns
            List<ColumnInfo> searchCols = List.of(
                    colMap.get(new FieldKey(propertyIdKey, "Name")),
                    colMap.get(new FieldKey(propertyIdKey, "Label")),
                    colMap.get(new FieldKey(propertyIdKey, "Description")),
                    colMap.get(new FieldKey(propertyIdKey, "ImportAliases"))
            );

            var clause = CompareType.Q.createFilterClause(new FieldKey(null, "*"), searchTerm);
            clause.setSelectColumns(searchCols);
            filter.addCondition(clause);
        }

        // use propertyId as the default sort
        if (sortColumn == null)
            sortColumn = "propertyId";
        Sort sort = new Sort(sortColumn);

        return new TableSelector(getTinfoPropertyDomain(), colMap.values(), filter, sort);
    }

    public static Set<Domain> getDomains(
            Container c, User user,
            @Nullable Set<Integer> domainIds,
            @Nullable Set<String> domainKinds,
            @Nullable Set<String> domainNames)
    {
        Set<Domain> domains = new HashSet<>();
        if (domainIds != null && !domainIds.isEmpty())
        {
            domains.addAll(domainIds.stream().map(id -> PropertyService.get().getDomain(id)).collect(Collectors.toSet()));
        }

        Set<String> kinds = emptySet();
        Set<String> names = emptySet();
        if (domainKinds != null && !domainKinds.isEmpty())
        {
            kinds = domainKinds;
        }
        if (domainNames != null && !domainNames.isEmpty())
        {
            names = domainNames;
        }
        if (!kinds.isEmpty() || !names.isEmpty())
        {
            domains.addAll(PropertyService.get().getDomains(c, user, kinds, names, true));
        }

        return domains;
    }

    public static List<PropertyDescriptor> getPropertyDescriptors(
            Container c, User user,
            Set<Domain> domains,
            @Nullable String searchTerm,
            @Nullable SimpleFilter propertyFilter,
            @Nullable String sortColumn,
            @Nullable Integer maxRows,
            @Nullable Long offset)
    {
        final FieldKey propertyIdKey = FieldKey.fromParts("propertyId");

        TableSelector ts = getPropertyDescriptorTableSelector(c, user, domains, searchTerm,
                propertyFilter, sortColumn);

        if (maxRows != null)
            ts.setMaxRows(maxRows);
        if (offset != null)
            ts.setOffset(offset);

        // This is a little annoying.  We have to remove the "propertyId" lookup parent from
        // the map keys for the ObjectFactory to correctly construct the PropertyDescriptor.
        List<PropertyDescriptor> props = new ArrayList<>();
        try (var results = ts.getResults(true))
        {
            ObjectFactory<PropertyDescriptor> of = ObjectFactory.Registry.getFactory(PropertyDescriptor.class);
            while (results.next())
            {
                Map<FieldKey, Object> rowMap = results.getFieldKeyRowMap();
                // remove the "propertyId" part from the FieldKey
                Map<String, Object> rekey = new CaseInsensitiveHashMap<>();
                for (Map.Entry<FieldKey, Object> pair : rowMap.entrySet())
                {
                    FieldKey key = pair.getKey();
                    if (propertyIdKey.equals(key.getParent()))
                    {
                        String name = key.getName();
                        rekey.put(name, pair.getValue());
                    }
                }
                props.add(of.fromMap(rekey));
            }
        }
        catch (SQLException e)
        {
            throw new RuntimeSQLException(e);
        }
        return props;
    }

    public static long getPropertyDescriptorsRowCount(
            Container c, User user,
            Set<Domain> domains,
            @Nullable String searchTerm,
            @Nullable SimpleFilter propertyFilter)
    {

        TableSelector ts = getPropertyDescriptorTableSelector(c, user, domains, searchTerm,
                propertyFilter, null);

        return ts.getRowCount();
    }

    public static List<Domain> getDomainsForPropertyDescriptor(Container container, PropertyDescriptor pd)
    {
        return PropertyService.get().getDomains(container)
            .stream()
            .filter(d -> null != d.getPropertyByURI(pd.getPropertyURI()))
            .collect(Collectors.toList());
    }

    private static class DomainDescriptorLoader implements CacheLoader<Integer, DomainDescriptor>
    {
        @Override
        public DomainDescriptor load(@NotNull Integer key, @Nullable Object argument)
        {
            return new TableSelector(getTinfoDomainDescriptor()).getObject(key, DomainDescriptor.class);
        }
    }

    public static DomainDescriptor getDomainDescriptor(int id)
    {
        return getDomainDescriptor(id, false);
    }

    public static DomainDescriptor getDomainDescriptor(int id, boolean forUpdate)
    {
        if (forUpdate)
            return new DomainDescriptorLoader().load(id, null);

        return DOMAIN_DESC_BY_ID_CACHE.get(id);
    }

    @Nullable
    public static DomainDescriptor getDomainDescriptor(String domainURI, Container c)
    {
        return getDomainDescriptor(domainURI, c, false);
    }

    @Nullable
    public static DomainDescriptor getDomainDescriptor(String domainURI, Container c, boolean forUpdate)
    {
        if (c == null)
            return null;

        if (forUpdate)
            return getDomainDescriptorForUpdate(domainURI, c);

        // cache lookup by project. if not found at project level, check to see if global
        ProjectUriKey key = getCacheKey(domainURI, c);
        DomainDescriptor dd = DOMAIN_DESCRIPTORS_BY_URI_CACHE.get(key);
        if (null != dd)
            return dd;

        // Try in the /Shared container too
        key = getCacheKey(domainURI, ContainerManager.getSharedContainer());
        return DOMAIN_DESCRIPTORS_BY_URI_CACHE.get(key);
    }

    @Nullable
    private static DomainDescriptor getDomainDescriptorForUpdate(String domainURI, Container c)
    {
        if (c == null)
            return null;

        DomainDescriptor dd = fetchDomainDescriptorFromDB(domainURI, c);
        if (dd == null)
            dd = fetchDomainDescriptorFromDB(domainURI, ContainerManager.getSharedContainer());
        return dd;
    }

    /**
     * Get all the domains in the same project as the specified container. They may not be in use in the container directly
     */
    public static Collection<DomainDescriptor> getDomainDescriptors(Container container)
    {
        return getDomainDescriptors(container, null, false);
    }

    public static Collection<DomainDescriptor> getDomainDescriptors(Container container, User user, boolean includeProjectAndShared)
    {
        if (container == null)
            return Collections.emptyList();

        if (includeProjectAndShared && user == null)
            throw new IllegalArgumentException("Can't include data from other containers without a user to check permissions on");

        Map<String, DomainDescriptor> dds = getCachedDomainDescriptors(container, user);

        if (includeProjectAndShared)
        {
            dds = new LinkedHashMap<>(dds);
            Container project = container.getProject();
            if (project != null)
            {
                for (Map.Entry<String, DomainDescriptor> entry : getCachedDomainDescriptors(project, user).entrySet())
                {
                    dds.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }

            if (ContainerManager.getSharedContainer().hasPermission(user, ReadPermission.class))
            {
                for (Map.Entry<String, DomainDescriptor> entry : getCachedDomainDescriptors(ContainerManager.getSharedContainer(), user).entrySet())
                {
                    dds.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
        }

        return unmodifiableCollection(dds.values());
    }

    @NotNull
    private static Map<String, DomainDescriptor> getCachedDomainDescriptors(@NotNull Container c, @Nullable User user)
    {
        if (user != null && !c.hasPermission(user, ReadPermission.class))
            return Collections.emptyMap();

        return DOMAIN_DESCRIPTORS_BY_CONTAINER_CACHE.get(c);
    }

    public static ProjectUriKey getURICacheKey(DomainDescriptor dd)
    {
        return getCacheKey(dd.getDomainURI(), dd.getContainer());
    }

    public static ProjectUriKey getCacheKey(PropertyDescriptor pd)
    {
        return getCacheKey(pd.getPropertyURI(), pd.getContainer());
    }

    public static ProjectUriKey getCacheKey(String uri, Container c)
    {
        Container proj = c.getProject();
        GUID projId;

        if (null == proj)
            projId = c.getEntityId();
        else
            projId = proj.getEntityId();

        return new ProjectUriKey(uri, projId);
    }

    public record ProjectUriKey(String uri, GUID projectId) {}

    //TODO: Cache semantics. This loads the cache but does not fetch cause need to get them all together
    public static List<PropertyDescriptor> getPropertiesForType(String typeURI, Container c)
    {
        List<Pair<String, Boolean>> propertyURIs = DOMAIN_PROPERTIES_CACHE.get(getCacheKey(typeURI, c));
        if (propertyURIs != null)
        {
            List<PropertyDescriptor> result = new ArrayList<>(propertyURIs.size());
            for (Pair<String, Boolean> propertyURI : propertyURIs)
            {
                PropertyDescriptor pd = PROP_DESCRIPTOR_CACHE.get(getCacheKey(propertyURI.getKey(), c));
                if (pd == null)
                {
                    return null;
                }
                // NOTE: cached descriptors may have differing values of isRequired() as that is a per-domain setting
                // Descriptors returned from this method will have their required bit set as appropriate for this domain 

                // Clone so nobody else messes up our copy
                pd = pd.clone();
                pd.setRequired(propertyURI.getValue().booleanValue());
                result.add(pd);
            }
            return unmodifiableList(result);
        }
        return null;
    }

    public static void deleteType(String domainURI, Container c) throws DomainNotFoundException
    {
        if (null == domainURI)
            return;

        try (Transaction transaction = getExpSchema().getScope().ensureTransaction())
        {
            try
            {
                deleteObjectsOfType(domainURI, c);
                deleteDomain(domainURI, c);
            }
            catch (DomainNotFoundException x)
            {
                // throw exception but do not kill enclosing transaction
                transaction.commit();
                throw x;
            }

            transaction.commit();
        }
    }

    public static PropertyDescriptor insertOrUpdatePropertyDescriptor(PropertyDescriptor pd, DomainDescriptor dd, int sortOrder)
            throws ChangePropertyDescriptorException
    {
        validatePropertyDescriptor(pd);
        try (Transaction transaction = getExpSchema().getScope().ensureTransaction())
        {
            DomainDescriptor dexist = ensureDomainDescriptor(dd);

            if (!dexist.getContainer().equals(pd.getContainer())
                    && !pd.getProject().equals(ContainerManager.getSharedContainer()))
            {
                // domain is defined in a different container.
                //ToDO  define property in the domains container?  what security?
                throw new ChangePropertyDescriptorException("Attempt to define property for a domain definition that exists in a different folder\n" +
                        "domain folder = " + dexist.getContainer().getPath() + "\n" +
                        "property folder = " + pd.getContainer().getPath());
            }

            PropertyDescriptor pexist = ensurePropertyDescriptor(pd);
            pexist.setDatabaseDefaultValue(pd.getDatabaseDefaultValue());
            pexist.setNullable(pd.isMvEnabled() || pd.isNullable());
            pexist.setRequired(pd.isRequired());

            ensurePropertyDomain(pexist, dexist, sortOrder);

            transaction.commit();
            return pexist;
        }
    }

    static final String parameters = "propertyuri,name,description,rangeuri,concepturi,label," +
            "format,container,project,lookupcontainer,lookupschema,lookupquery,defaultvaluetype,hidden," +
            "mvenabled,importaliases,url,urltarget,shownininsertview,showninupdateview,shownindetailsview,measure,dimension,scale," +
            "sourceontology,conceptimportcolumn,conceptlabelcolumn,principalconceptcode,conceptsubtree," +
            "recommendedvariable,derivationdatascope,storagecolumnname,facetingbehaviortype,phi,redactedText," +
            "excludefromshifting,mvindicatorstoragecolumnname,defaultscale,scannable";
    static final String[] parametersArray = parameters.split(",");

    static ParameterMapStatement getInsertStmt(Connection conn, User user, TableInfo t, boolean ifNotExists)
    {
        user = null==user ? User.guest : user;
        SQLFragment sql = SQLFragment.unsafe("INSERT INTO exp.propertydescriptor\n\t\t(");
        SQLFragment values = SQLFragment.unsafe("\nSELECT\t");
        ColumnInfo c;
        SQLFragment.SqlSeparator comma = SQLFragment.sep("", ",");
        Parameter container = null;
        Parameter propertyuri = null;
        for (var p : parametersArray)
        {
            if (null == (c = t.getColumn(p)))
                continue;
            sql.append(comma.next()).appendIdentifier(p);
            values.append(comma).unsafeAppend("?");
            Parameter parameter = new Parameter(p, c.getJdbcType());
            values.add(parameter);
            if ("container".equals(p))
                container = parameter;
            else if ("propertyuri".equals(p))
                propertyuri = parameter;
        }
        sql.unsafeAppend(", createdby, created, modifiedby, modified)\n");
        values.unsafeAppend(", ").appendValue(user.getUserId()).unsafeAppend(", {fn now()}, ").appendValue(user.getUserId()).unsafeAppend(", {fn now()}");
        sql.append(values);
        if (ifNotExists)
        {
            sql.unsafeAppend("\nWHERE NOT EXISTS (SELECT propertyid FROM exp.propertydescriptor WHERE propertyuri=? AND container=?)\n");
            sql.add(propertyuri).add(container);
        }
        return new ParameterMapStatement(t.getSchema().getScope(), conn, sql, null);
    }

    public static PropertyDescriptor insertPropertyDescriptor(PropertyDescriptor pd) throws ChangePropertyDescriptorException
    {
        assert pd.getPropertyId() == 0;
        validatePropertyDescriptor(pd);
        pd = Table.insert(null, getTinfoPropertyDescriptor(), pd);
        _log.debug("Adding property descriptor to cache. Key: {} descriptor: {}", getCacheKey(pd), pd);
        PROP_DESCRIPTOR_CACHE.remove(getCacheKey(pd));
        return pd;
    }

    // For callers that write a PropertyDescriptor with a raw Table.update and so bypass the cache eviction here
    public static void clearPropertyDescriptorCache(PropertyDescriptor pd)
    {
        PROP_DESCRIPTOR_CACHE.remove(getCacheKey(pd));
    }

    //todo:  we automatically update a pd to the last  one in?
    public static PropertyDescriptor updatePropertyDescriptor(PropertyDescriptor pd)
    {
        assert pd.getPropertyId() != 0;
        pd = Table.update(null, getTinfoPropertyDescriptor(), pd, pd.getPropertyId());
        _log.debug("Updating property descriptor in cache. Key: {} descriptor: {}", getCacheKey(pd), pd);
        PROP_DESCRIPTOR_CACHE.remove(getCacheKey(pd));
        // It's possible that the propertyURI has changed, thus breaking our reference
        DOMAIN_PROPERTIES_CACHE.clear();
        // Cached property values embed descriptor metadata (name, type) from any domain
        PROPERTY_MAP_CACHE.clear();
        return pd;
    }

    /**
     * Insert or update an object property value.
     *
     * @param user The user inserting the property - currently only used for validating lookup values.
     * @param container Insert the property value into this container.
     * @param pd The property descriptor.
     * @param lsid The object on which to attach the properties.
     * @param value The value to insert.
     * @param ownerObjectLsid The "owner" object or "parent" object, which isn't necessarily same as the object.  For example, samples use the ExpSampleType as the owner object.
     * @param insertNullValues When true, a null value will be inserted if the value is null, otherwise any existing property value will be deleted if the value is null.
     * @return The inserted ObjectProperty or null
     */
    public static ObjectProperty updateObjectProperty(User user, Container container, PropertyDescriptor pd, String lsid, Object value, @Nullable String ownerObjectLsid, boolean insertNullValues) throws ValidationException
    {
        ObjectProperty oprop;
        RemapCache cache = new RemapCache();

        try (DbScope.Transaction transaction = ExperimentService.get().ensureTransaction())
        {
            OntologyManager.deleteProperty(lsid, pd.getPropertyURI(), container, pd.getContainer());

            try
            {
                oprop = new ObjectProperty(lsid, container, pd, value);
            }
            catch (ConversionException x)
            {
                // Issue 43529: Assay run property with large lookup doesn't resolve text input by value
                // Attempt to resolve lookups by display value and then try creating the ObjectProperty again
                if (pd.getLookup() != null)
                {
                    Object remappedValue = getRemappedValueForLookup(user, container, cache, pd.getLookup(), value);
                    if (remappedValue != null)
                        value = remappedValue;
                }
                oprop = new ObjectProperty(lsid, container, pd, value);
            }

            if (value != null || insertNullValues)
            {
                oprop.setPropertyId(pd.getPropertyId());
                OntologyManager.insertProperties(container, user, ownerObjectLsid, false, insertNullValues, oprop);
            }
            else
            {
                // We still need to validate blanks
                List<ValidationError> errors = new ArrayList<>();
                OntologyManager.validateProperty(PropertyService.get().getPropertyValidators(pd), pd, oprop, errors, new ValidatorContext(pd.getContainer(), user));
                if (!errors.isEmpty())
                    throw new ValidationException(errors);
            }
            transaction.commit();
        }
        return oprop;
    }

    public static Object getRemappedValueForLookup(User user, Container container, RemapCache cache, Lookup lookup, Object value)
    {
        Container lkContainer = lookup.getContainer() != null ? lookup.getContainer() : container;
        return cache.remap(SchemaKey.fromParts(lookup.getSchemaKey()), lookup.getQueryName(), user, lkContainer, ContainerFilter.Type.CurrentPlusProjectAndShared, String.valueOf(value));
    }

    public static List<PropertyUsages> findPropertyUsagesByIds(User user, Container container, List<Integer> propertyIds, int maxUsageCount)
    {
        List<PropertyUsages> ret = new ArrayList<>(propertyIds.size());
        for (int propertyId : propertyIds)
        {
            var pd = getPropertyDescriptor(propertyId);
            // Kanban #1924: Get property descriptors for the current container only
            if (pd == null || !pd.getContainer().equals(container))
                throw new IllegalArgumentException("property not found: " + propertyId);

            ret.add(findPropertyUsages(user, pd, maxUsageCount));
        }

        return ret;
    }

    public static List<PropertyUsages> findPropertyUsages(User user, Container c, List<String> propertyURIs, int maxUsageCount)
    {
        List<PropertyUsages> ret = new ArrayList<>(propertyURIs.size());
        for (String propertyURI : propertyURIs)
        {
            var pd = getPropertyDescriptor(propertyURI, c);
            if (pd == null)
                throw new IllegalArgumentException("property not found: " + propertyURI);

            ret.add(findPropertyUsages(user, pd, maxUsageCount));
        }

        return ret;
    }

    public static PropertyUsages findPropertyUsages(@NotNull User user, @NotNull PropertyDescriptor pd, int maxUsageCount)
    {
        // query exp.ObjectProperty for usages of the property
        FieldKey objectId = FieldKey.fromParts("objectId");
        FieldKey objectId_objectURI = FieldKey.fromParts("objectId", "objectURI");
        FieldKey objectId_container = FieldKey.fromParts("objectId", "container");
        List<FieldKey> fields = List.of(objectId, objectId_objectURI, objectId_container);
        var colMap = QueryService.get().getColumns(getTinfoObjectProperty(), fields);

        int usageCount;
        List<Identifiable> objects = new ArrayList<>(maxUsageCount);

        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("propertyId"), pd.getPropertyId(), CompareType.EQUAL);
        filter.addCondition(objectId_objectURI, DefaultValueService.DOMAIN_DEFAULT_VALUE_LSID_PREFIX, CompareType.DOES_NOT_CONTAIN);

        TableSelector ts = new TableSelector(getTinfoObjectProperty(), colMap.values(), filter, new Sort("objectId"));
        try (var r = ts.getResults(true))
        {
            usageCount = r.getSize();

            for (int i = 0; i < maxUsageCount && r.next(); i++)
            {
                var row = r.getFieldKeyRowMap();
                long oid = asLong(row.get(objectId));
                String objectURI = (String) row.get(objectId_objectURI);
                String container = (String) row.get(objectId_container);

                Identifiable object = LsidManager.get().getObject(objectURI);
                if (object != null)
                {
                    Container c = object.getContainer();
                    if (c != null && c.hasPermission(user, ReadPermission.class))
                        objects.add(object);
                }
                else
                {
                    Container c = ContainerManager.getForId(container);
                    if (c != null && c.hasPermission(user, ReadPermission.class))
                    {
                        OntologyObject oo = new OntologyObject();
                        oo.setContainer(c);
                        oo.setObjectId(oid);
                        oo.setObjectURI(objectURI);
                        objects.add(new IdentifiableBase(oo));
                    }
                }
            }
        }
        catch (SQLException e)
        {
            throw new RuntimeSQLException(e);
        }

        return new PropertyUsages(pd.getPropertyId(), pd.getPropertyURI(), usageCount, objects);
    }

    public static class PropertyUsages
    {
        public final int propertyId;
        public final String propertyURI;
        public final int usageCount;
        public final List<Identifiable> objects;

        public PropertyUsages(int propertyId, String propertyURI, int usageCount, List<Identifiable> objects)
        {
            this.propertyId = propertyId;
            this.propertyURI = propertyURI;
            this.usageCount = usageCount;
            this.objects = objects;
        }
    }


    public static void invalidateDomain(Domain d)
    {
        String domainURI = d.getTypeURI();
        Set<String> propertyURIs = d.getProperties().stream().map(DomainProperty::getPropertyURI).collect(Collectors.toSet());

        // Keys are per lookup project and nulls are cached, so drop this domain's entries under every project
        DOMAIN_DESCRIPTORS_BY_URI_CACHE.removeUsingFilter(key -> domainURI.equals(key.uri()));
        DOMAIN_DESC_BY_ID_CACHE.remove(d.getTypeId());
        DOMAIN_PROPERTIES_CACHE.removeUsingFilter(key -> domainURI.equals(key.uri()));
        uncachePropertyDescriptors(propertyURIs);
        DOMAIN_DESCRIPTORS_BY_CONTAINER_CACHE.remove(d.getContainer());

        // Property maps aren't cleared here: descriptor updates and deletes clear them, and added properties have no values.
        // Experiment caches aren't cleared either: protocols memoize object properties, but those are ad hoc, not domain members.
    }

    /** For callers that update exp.PropertyDescriptor rows directly; invalidateDomain() only covers the saved domain's own properties */
    public static void uncachePropertyDescriptors(Collection<String> propertyURIs)
    {
        if (!propertyURIs.isEmpty())
        {
            Set<String> uris = propertyURIs instanceof Set<String> set ? set : new HashSet<>(propertyURIs);
            PROP_DESCRIPTOR_CACHE.removeUsingFilter(key -> uris.contains(key.uri()));
        }
    }


    public static void clearCaches()
    {
        _log.debug("Clearing caches");
        ExperimentService.get().clearCaches();
        DOMAIN_DESCRIPTORS_BY_URI_CACHE.clear();
        DOMAIN_DESC_BY_ID_CACHE.clear();
        DOMAIN_PROPERTIES_CACHE.clear();
        PROP_DESCRIPTOR_CACHE.clear();
        PROPERTY_MAP_CACHE.clear();
        OBJECT_ID_CACHE.clear();
        DOMAIN_DESCRIPTORS_BY_CONTAINER_CACHE.clear();
    }

    public static void clearPropertyCache(String parentObjectURI)
    {
        PROPERTY_MAP_CACHE.removeUsingFilter(key -> Objects.equals(key.objectLSID(), parentObjectURI));
    }

    /**
     * Every exp.Object delete must call this, or a recreated URI reuses its deleted ObjectId or property map. Pass
     * deletedUnknownUris when objects outside deletedUris were also deleted (owned children, or deletes by object id).
     */
    private static void uncacheDeletedObjects(Container c, Collection<String> deletedUris, boolean deletedUnknownUris)
    {
        // Owned objects share their owner's container, so this covers deleted objects whose URIs aren't known
        uncacheDeletedObjects(deletedUris.stream().map(uri -> getPropertyMapCacheKey(c, uri)).toList(),
                deletedUnknownUris ? List.of(c.getEntityId()) : List.of());
    }

    /** @param unknownDeletedContainers containers where objects whose URIs aren't known were deleted */
    private static void uncacheDeletedObjects(Collection<PropertyMapKey> deletedKeys, Collection<GUID> unknownDeletedContainers)
    {
        // Unlike a filter, remove() marks the key even when it isn't cached, so a deleting transaction never reads
        // a pre-delete map that another thread caches later
        for (PropertyMapKey key : deletedKeys)
        {
            PROPERTY_MAP_CACHE.remove(key);
            PROPERTY_MAP_CACHE.remove(getPropertyMapCacheKey(null, key.objectLSID()));
            OBJECT_ID_CACHE.remove(key.objectLSID());
        }

        unknownDeletedContainers.forEach(containerId -> PROPERTY_MAP_CACHE.removeUsingFilter(new ContainerPropertyMapKeys(containerId)));
        if (!unknownDeletedContainers.isEmpty())
            OBJECT_ID_CACHE.clear();
    }

    /** A record rather than a lambda so a transaction's equal post-commit removal tasks dedupe */
    private record ContainerPropertyMapKeys(GUID containerId) implements Predicate<PropertyMapKey>
    {
        @Override
        public boolean test(PropertyMapKey key)
        {
            return key.containerId() == null || key.containerId().equals(containerId);
        }
    }

    public static void clearPropertyCache()
    {
        PROPERTY_MAP_CACHE.clear();
    }

    public static class ImportPropertyDescriptor
    {
        public final String domainName;
        public final String domainURI;
        public final PropertyDescriptor pd;
        public final List<? extends PropertyValidatorDef> validators;
        public final List<ConditionalFormat> formats;
        public final String defaultValue;

        private ImportPropertyDescriptor(String domainName, String domainURI, PropertyDescriptor pd, @Nullable List<? extends PropertyValidatorDef> validators, @Nullable List<ConditionalFormat> formats, String defaultValue)
        {
            this.domainName = domainName;
            this.domainURI = domainURI;
            this.pd = pd;
            this.validators = null != validators ? validators : Collections.emptyList();
            this.formats = null != formats ? formats : Collections.emptyList();
            this.defaultValue = defaultValue;
        }
    }


    public static class ImportPropertyDescriptorsList
    {
        public final ArrayList<ImportPropertyDescriptor> properties = new ArrayList<>();

        void add(String domainName, String domainURI, PropertyDescriptor pd, @Nullable List<? extends PropertyValidatorDef> validators, @Nullable List<ConditionalFormat> formats, String defaultValue)
        {
            properties.add(new ImportPropertyDescriptor(domainName, domainURI, pd, validators, formats, defaultValue));
        }
    }

    /**
     * Updates an existing domain property with an import property descriptor generated
     * by _propertyDescriptorFromRowMap below. Properties we don't set are explicitly
     * called out
     */
    public static void updateDomainPropertyFromDescriptor(DomainProperty p, PropertyDescriptor pd)
    {
        // don't setName
        p.setPropertyURI(pd.getPropertyURI());
        p.setLabel(pd.getLabel());
        p.setConceptURI(pd.getConceptURI());
        p.setRangeURI(pd.getRangeURI());
        // don't setContainer
        p.setDescription(pd.getDescription());
        p.setURL((pd.getURL() != null) ? pd.getURL().toString() : null);
        p.setURLTarget(pd.getURLTarget());
        p.setImportAliasSet(ColumnRenderPropertiesImpl.convertToSet(pd.getImportAliases()));
        p.setRequired(pd.isRequired());
        p.setHidden(pd.isHidden());
        p.setShownInInsertView(pd.isShownInInsertView());
        p.setShownInUpdateView(pd.isShownInUpdateView());
        p.setShownInDetailsView(pd.isShownInDetailsView());
        p.setShownInLookupView(pd.isShownInLookupView());
        p.setDimension(pd.isDimension());
        p.setMeasure(pd.isMeasure());
        p.setRecommendedVariable(pd.isRecommendedVariable());
        p.setDefaultScale(pd.getDefaultScale());
        p.setScale(pd.getScale());
        p.setFormat(pd.getFormat());
        p.setMvEnabled(pd.isMvEnabled());

        Lookup lookup = new Lookup();
        lookup.setQueryName(pd.getLookupQuery());
        lookup.setSchemaName(pd.getLookupSchema());
        String lookupContainerId = pd.getLookupContainer();
        if (lookupContainerId != null)
        {
            Container container = ContainerManager.getForId(lookupContainerId);
            if (container == null)
                lookup = null;
            else
                lookup.setContainer(container);
        }
        p.setLookup(lookup);
        p.setFacetingBehavior(pd.getFacetingBehaviorType());
        p.setPhi(pd.getPHI());
        p.setRedactedText(pd.getRedactedText());
        p.setExcludeFromShifting(pd.isExcludeFromShifting());
        p.setDefaultValueTypeEnum(pd.getDefaultValueTypeEnum());
        p.setScannable(pd.isScannable());
        p.setDerivationDataScope(pd.getDerivationDataScope());
    }

    @TestWhen(TestWhen.When.BVT)
    @TestTimeout(120)
    public static class TestCase extends Assert
    {
        private static void deletePropertyDescriptorIfExists(String propertyURI, Container c)
        {
            PropertyDescriptor pd = getPropertyDescriptor(propertyURI, c);
            if (pd != null)
                deletePropertyDescriptor(pd);
        }

        @Test
        public void testSchema()
        {
            assertNotNull(getExpSchema());
            assertNotNull(getTinfoPropertyDescriptor());
            assertNotNull(ExperimentService.get().getTinfoSampleType());

            assertEquals(11, getTinfoPropertyDescriptor().getColumns("PropertyId,PropertyURI,RangeURI,Name,Description,DerivationDataScope,SourceOntology,ConceptImportColumn,ConceptLabelColumn,PrincipalConceptCode,scannable").size());
            assertEquals(4, getTinfoObject().getColumns("ObjectId,ObjectURI,Container,OwnerObjectId").size());
            assertEquals(11, getTinfoObjectPropertiesView().getColumns("ObjectId,ObjectURI,Container,OwnerObjectId,Name,PropertyURI,RangeURI,TypeTag,StringValue,DateTimeValue,FloatValue").size());
            assertEquals(10, ExperimentService.get().getTinfoSampleType().getColumns("RowId,Name,LSID,MaterialLSIDPrefix,Description,Created,CreatedBy,Modified,ModifiedBy,Container").size());
        }

        @Test
        public void testBasicPropertiesObject() throws ValidationException
        {
            Container c = ContainerManager.ensureContainer("/_ontologyManagerTest", TestContext.get().getUser());
            User user = TestContext.get().getUser();
            String parentObjectLsid = new Lsid("Junit", "OntologyManager", "parent").toString();
            String childObjectLsid = new Lsid("Junit", "OntologyManager", "child").toString();

            //First delete in case test case failed before
            deleteOntologyObjects(c, parentObjectLsid);
            assertNull(getOntologyObject(c, parentObjectLsid));
            assertNull(getOntologyObject(c, childObjectLsid));
            ensureObject(c, childObjectLsid, parentObjectLsid);
            OntologyObject oParent = getOntologyObject(c, parentObjectLsid);
            assertNotNull(oParent);
            OntologyObject oChild = getOntologyObject(c, childObjectLsid);
            assertNotNull(oChild);
            assertNull(oParent.getOwnerObjectId());
            assertEquals(oChild.getContainer(), c);
            assertEquals(oParent.getContainer(), c);

            String strProp = new Lsid("Junit", "OntologyManager", "stringProp").toString();
            insertProperties(c, user, parentObjectLsid, new ObjectProperty(childObjectLsid, c, strProp, "The String"));
            PropertyDescriptor strPd = getPropertyDescriptor(strProp, c);
            assertEquals(PropertyType.STRING, strPd.getPropertyType());

            String intProp = new Lsid("Junit", "OntologyManager", "intProp").toString();
            insertProperties(c, user, parentObjectLsid, new ObjectProperty(childObjectLsid, c, intProp, 5));
            PropertyDescriptor intPd = getPropertyDescriptor(intProp, c);
            assertEquals(PropertyType.INTEGER, intPd.getPropertyType());

            String longProp = new Lsid("Junit", "OntologyManager", "longProp").toString();
            insertProperties(c, user, parentObjectLsid, new ObjectProperty(childObjectLsid, c, longProp, 6L));
            PropertyDescriptor longPd = getPropertyDescriptor(longProp, c);
            assertEquals(PropertyType.BIGINT, longPd.getPropertyType());

            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.MILLISECOND, 0);
            String dateProp = new Lsid("Junit", "OntologyManager", "dateProp").toString();
            insertProperties(c, user, parentObjectLsid, new ObjectProperty(childObjectLsid, c, dateProp, cal.getTime()));
            PropertyDescriptor datePd = getPropertyDescriptor(dateProp, c);
            assertEquals(PropertyType.DATE_TIME, datePd.getPropertyType());

            Map<String, Object> m = getProperties(c, oChild.getObjectURI());
            assertNotNull(m);
            assertEquals(4, m.size());
            assertEquals("The String", m.get(strProp));
            assertEquals(5, m.get(intProp));
            assertEquals(6L, m.get(longProp));
            assertEquals(cal.getTime(), m.get(dateProp));

            // Set property order: date, str, int.  Long property will sort to last since it isn't explicitly included.
            List<PropertyDescriptor> propertyOrder = List.of(datePd, strPd, intPd);
            updateObjectPropertyOrder(user, c, childObjectLsid, propertyOrder);

            Map<String, ObjectProperty> oProps = getPropertyObjects(c, childObjectLsid);
            var iter = oProps.entrySet().iterator();
            assertEquals(cal.getTime(), iter.next().getValue().value());
            assertEquals("The String", iter.next().getValue().value());
            assertEquals(5, iter.next().getValue().value());
            assertEquals(6L, iter.next().getValue().value());
            assertFalse(iter.hasNext());

            // Update property order: int, date, long, str
            propertyOrder = List.of(intPd, datePd, longPd, strPd);
            updateObjectPropertyOrder(user, c, childObjectLsid, propertyOrder);
            oProps = getPropertyObjects(c, childObjectLsid);
            iter = oProps.entrySet().iterator();
            assertEquals(5, iter.next().getValue().value());
            assertEquals(cal.getTime(), iter.next().getValue().value());
            assertEquals(6L, iter.next().getValue().value());
            assertEquals("The String", iter.next().getValue().value());
            assertFalse(iter.hasNext());

            deleteOntologyObjects(c, parentObjectLsid);
            assertNull(getOntologyObject(c, parentObjectLsid));
            assertNull(getOntologyObject(c, childObjectLsid));

            m = getProperties(c, oChild.getObjectURI());
            assertEquals(0, m.size());
        }

        @Test
        public void testDeleteDomainsInStorageSchemas() throws Exception
        {
            User user = TestContext.get().getUser();
            Container c = ContainerManager.ensureContainer("/_ontologyManagerTest", user);
            String missingSchema = "junit_missing_storage";
            String liveDomainUri = new Lsid("Junit", "OntologyManager", "liveDomain").toString();
            String deadDomainUri = new Lsid("Junit", "OntologyManager", "deadDomain").toString();
            String scope = "Folder-" + c.getRowId() + ".User-" + user.getUserId();
            String defaultsParentLsid = new Lsid(DefaultValueService.USER_DEFAULT_VALUE_LSID_PREFIX + "Parent", scope, "deadDomain").toString();
            String defaultsLsid = new Lsid(DefaultValueService.USER_DEFAULT_VALUE_LSID_PREFIX, scope, "deadDomain").toString();
            String liveDefaultsLsid = new Lsid(DefaultValueService.USER_DEFAULT_VALUE_LSID_PREFIX, scope, "liveDomain").toString();
            String keptPropUri = new Lsid("Junit", "OntologyManager", "keptProp").toString();
            String keptValueLsid = new Lsid("Junit", "OntologyManager", "keptValueObject").toString();

            Runnable cleanup = () -> {
                deleteDomainsInStorageSchemas(List.of(missingSchema));
                deleteOntologyObjects(c, defaultsParentLsid, liveDefaultsLsid, keptValueLsid);
                PropertyDescriptor keptPd = getPropertyDescriptor(keptPropUri, c);
                if (keptPd != null)
                    deletePropertyDescriptor(keptPd);
                if (getDomainDescriptor(liveDomainUri, c) != null)
                {
                    try
                    {
                        deleteDomain(liveDomainUri, c);
                    }
                    catch (DomainNotFoundException e)
                    {
                        throw new RuntimeException(e);
                    }
                }
            };

            cleanup.run();
            try
            {
                DomainDescriptor liveDomain = ensureDomainDescriptor(liveDomainUri, "liveDomain", c);
                DomainDescriptor deadDomain = ensureDomainDescriptor(new DomainDescriptor.Builder(deadDomainUri, c)
                    .setName("deadDomain").setStorageSchemaName(missingSchema).setStorageTableName("deadtable").build());

                PropertyDescriptor sharedPd = insertPropertyDescriptor(new PropertyDescriptor(new Lsid("Junit", "OntologyManager", "sharedProp").toString(), PropertyType.STRING, "sharedProp", c));
                PropertyDescriptor exclusivePd = insertPropertyDescriptor(new PropertyDescriptor(new Lsid("Junit", "OntologyManager", "exclusiveProp").toString(), PropertyType.STRING, "exclusiveProp", c));
                ensurePropertyDomain(sharedPd, liveDomain, 0);
                ensurePropertyDomain(sharedPd, deadDomain, 0);
                ensurePropertyDomain(exclusivePd, deadDomain, 1);

                SqlExecutor executor = new SqlExecutor(getExpSchema());
                executor.execute(new SQLFragment()
                    .unsafeAppend("INSERT INTO ").append(getExpSchema().getTable("PropertyValidator"))
                    .unsafeAppend(" (Name, TypeURI, Container, PropertyId) VALUES (?, ?, ?, ?)")
                    .addAll("junitValidator", "urn:lsid:labkey.com:PropertyValidator:length", c, exclusivePd.getPropertyId()));
                executor.execute(new SQLFragment()
                    .unsafeAppend("INSERT INTO ").append(getExpSchema().getTable("ConditionalFormat"))
                    .unsafeAppend(" (PropertyId, SortOrder, Filter, Bold, Italic, Strikethrough) VALUES (?, ?, ?, ?, ?, ?)")
                    .addAll(exclusivePd.getPropertyId(), 0, "format.column~eq=x", true, false, false));

                // A value that isn't a saved default means something else still uses the property, so it's kept
                PropertyDescriptor keptPd = insertPropertyDescriptor(new PropertyDescriptor(keptPropUri, PropertyType.STRING, "keptProp", c));
                ensurePropertyDomain(keptPd, deadDomain, 2);
                ensureObject(c, keptValueLsid);
                insertProperties(c, user, null, new ObjectProperty(keptValueLsid, c, keptPropUri, "stillUsed"));

                ensureObject(c, defaultsLsid, defaultsParentLsid);
                insertProperties(c, user, defaultsParentLsid,
                    new ObjectProperty(defaultsLsid, c, exclusivePd.getPropertyURI(), "remembered"),
                    new ObjectProperty(defaultsLsid, c, sharedPd.getPropertyURI(), "rememberedShared"));

                // The live domain's own defaults use the shared property too, and must survive
                ensureObject(c, liveDefaultsLsid);
                insertProperties(c, user, null, new ObjectProperty(liveDefaultsLsid, c, sharedPd.getPropertyURI(), "liveRemembered"));

                TableInfo listTable = getExpSchema().getTable("List");
                new SqlExecutor(getExpSchema()).execute(new SQLFragment()
                    .unsafeAppend("INSERT INTO ").append(listTable)
                    .unsafeAppend(" (EntityId, Container, ListId, Name, DomainId, KeyName, KeyType) VALUES (?, ?, ?, ?, ?, ?, ?)")
                    .addAll(GUID.makeGUID(), c, Integer.MAX_VALUE, "junitDeadList", deadDomain.getDomainId(), "Key", "Integer"));

                assertEquals(1, deleteDomainsInStorageSchemas(List.of(missingSchema.toUpperCase(Locale.ROOT))));

                assertEquals(0L, (long) new SqlSelector(getExpSchema(), new SQLFragment()
                    .unsafeAppend("SELECT COUNT(*) FROM ").append(listTable)
                    .unsafeAppend(" WHERE DomainId = ?").add(deadDomain.getDomainId())).getObject(Long.class));
                assertNull(getDomainDescriptor(deadDomain.getDomainId()));
                assertNotNull(getDomainDescriptor(liveDomain.getDomainId()));
                assertNull(getPropertyDescriptor(exclusivePd.getPropertyId()));
                assertNotNull(getPropertyDescriptor(sharedPd.getPropertyId()));
                assertNull(getOntologyObject(c, defaultsLsid));
                assertNull(getOntologyObject(c, defaultsParentLsid));
                assertEquals("liveRemembered", getProperties(c, liveDefaultsLsid).get(sharedPd.getPropertyURI()));

                for (String table : List.of("PropertyValidator", "ConditionalFormat"))
                {
                    assertEquals(table, 0L, (long) new SqlSelector(getExpSchema(), new SQLFragment()
                        .unsafeAppend("SELECT COUNT(*) FROM ").append(getExpSchema().getTable(table))
                        .unsafeAppend(" WHERE PropertyId = ?").add(exclusivePd.getPropertyId())).getObject(Long.class));
                }

                assertNotNull(getPropertyDescriptor(keptPd.getPropertyId()));
                assertEquals("stillUsed", getProperties(c, keptValueLsid).get(keptPropUri));
            }
            finally
            {
                cleanup.run();
            }
        }

        @Test
        public void testFindMissingSchemas()
        {
            Map<String, String> existing = SchemaNameCache.get().getSchemaNameMap(getExpSchema().getScope());
            Set<String> claimed = new CaseInsensitiveHashSet("junit_claimed_but_gone");

            // Matching is case-insensitive against both the database's schemas and the claimed ones
            assertEquals(List.of("junit_gone"), findMissingSchemas(List.of("exp", "EXP", "JUNIT_CLAIMED_BUT_GONE", "junit_gone"), existing, claimed));
        }

        @Test
        public void testDeleteDomainsWithMissingStorage() throws Exception
        {
            Container c = ContainerManager.ensureContainer("/_ontologyManagerTest", TestContext.get().getUser());
            String existingStorageUri = new Lsid("Junit", "OntologyManager", "existingStorage").toString();
            String missingStorageUri = new Lsid("Junit", "OntologyManager", "missingStorage").toString();

            try
            {
                DomainDescriptor existingStorage = ensureDomainDescriptor(new DomainDescriptor.Builder(existingStorageUri, c)
                    .setName("existingStorage").setStorageSchemaName("EXP").setStorageTableName("junit_table").build());
                DomainDescriptor missingStorage = ensureDomainDescriptor(new DomainDescriptor.Builder(missingStorageUri, c)
                    .setName("missingStorage").setStorageSchemaName("junit_missing_storage2").setStorageTableName("junit_table").build());

                deleteDomainsWithMissingStorage();

                assertNotNull(getDomainDescriptor(existingStorage.getDomainId()));
                assertNull(getDomainDescriptor(missingStorage.getDomainId()));
            }
            finally
            {
                for (String uri : List.of(existingStorageUri, missingStorageUri))
                {
                    if (getDomainDescriptor(uri, c) != null)
                        deleteDomain(uri, c);
                }
            }
        }

        @Test
        public void testDeleteClearsPropertyMapCacheInTransaction() throws Exception
        {
            User user = TestContext.get().getUser();
            Container c = ContainerManager.ensureContainer("/_ontologyManagerTest", user);
            String parentObjectLsid = new Lsid("Junit", "OntologyManager", "cacheParent").toString();
            String childObjectLsid = new Lsid("Junit", "OntologyManager", "cacheChild").toString();
            String strProp = new Lsid("Junit", "OntologyManager", "cacheStringProp").toString();
            DbScope scope = getExpSchema().getScope();

            deleteOntologyObjects(c, parentObjectLsid);
            try
            {
                ensureObject(c, childObjectLsid, parentObjectLsid);
                insertProperties(c, user, parentObjectLsid, new ObjectProperty(childObjectLsid, c, strProp, "Cached"));
                assertEquals(1, getPropertyObjects(c, childObjectLsid).size());

                // Deleting the owner must also drop the cached map of its child, whose URI isn't passed in
                try (Transaction ignored = scope.ensureTransaction())
                {
                    deleteOntologyObject(parentObjectLsid, c, true);
                    assertTrue(getPropertyObjects(c, childObjectLsid).isEmpty());
                }

                // Uncached at delete time, then cached by another thread that still sees the committed rows
                clearPropertyCache(childObjectLsid);
                try (Transaction tx = scope.ensureTransaction())
                {
                    deleteOntologyObject(childObjectLsid, c, false);

                    AtomicReference<Map<String, ObjectProperty>> otherThreadProps = new AtomicReference<>();
                    Thread otherThread = new Thread(() -> otherThreadProps.set(getPropertyObjects(c, childObjectLsid)));
                    otherThread.start();
                    otherThread.join();
                    assertNotNull(otherThreadProps.get());
                    assertEquals(1, otherThreadProps.get().size());

                    assertTrue(getPropertyObjects(c, childObjectLsid).isEmpty());
                    tx.commit();
                }

                assertTrue(getPropertyObjects(c, childObjectLsid).isEmpty());
            }
            finally
            {
                deleteOntologyObjects(c, parentObjectLsid);
            }
        }

        @Test
        public void testDeleteByUriSqlClearsObjectCaches() throws Exception
        {
            User user = TestContext.get().getUser();
            Container c = ContainerManager.ensureContainer("/_ontologyManagerTest", user);
            String parentObjectLsid = new Lsid("Junit", "OntologyManager", "sqlDeleteParent").toString();
            String childObjectLsid = new Lsid("Junit", "OntologyManager", "sqlDeleteChild").toString();
            String intProp = new Lsid("Junit", "OntologyManager", "sqlDeleteIntProp").toString();
            SQLFragment childUriSql = SQLFragment.unsafe("SELECT ObjectURI FROM ").append(getTinfoObject())
                .unsafeAppend(" WHERE ObjectURI = ?").add(childObjectLsid);
            DbScope scope = getExpSchema().getScope();

            deleteOntologyObjects(c, parentObjectLsid);
            try
            {
                // Insert then look up again in one transaction, so its commit leaves the ObjectId in the shared cache
                long firstId;
                try (Transaction tx = scope.ensureTransaction())
                {
                    firstId = ensureObject(c, childObjectLsid, parentObjectLsid);
                    assertEquals(firstId, ensureObject(c, childObjectLsid, parentObjectLsid));
                    insertProperties(c, user, parentObjectLsid, new ObjectProperty(childObjectLsid, c, intProp, 1));
                    tx.commit();
                }
                assertEquals(1, getProperties(c, childObjectLsid).get(intProp));

                long secondId;
                try (Transaction tx = scope.ensureTransaction())
                {
                    deleteOntologyObjects(getExpSchema(), childUriSql, c);
                    assertNull(getOntologyObject(c, childObjectLsid));
                    assertTrue(getProperties(c, childObjectLsid).isEmpty());

                    secondId = ensureObject(c, childObjectLsid, parentObjectLsid);
                    assertNotEquals(firstId, secondId);
                    insertProperties(c, user, parentObjectLsid, new ObjectProperty(childObjectLsid, c, intProp, 2));
                    tx.commit();
                }

                // Same without a transaction, where the delete must invalidate the shared caches directly
                assertEquals(secondId, ensureObject(c, childObjectLsid, parentObjectLsid));
                assertEquals(2, getProperties(c, childObjectLsid).get(intProp));
                deleteOntologyObjects(getExpSchema(), childUriSql, c);
                assertTrue(getProperties(c, childObjectLsid).isEmpty());
                long thirdId = ensureObject(c, childObjectLsid, parentObjectLsid);
                assertNotEquals(secondId, thirdId);
                insertProperties(c, user, parentObjectLsid, new ObjectProperty(childObjectLsid, c, intProp, 3));

                OntologyObject child = getOntologyObject(c, childObjectLsid);
                assertNotNull(child);
                assertEquals(thirdId, child.getObjectId());
                assertEquals(3, getProperties(c, childObjectLsid).get(intProp));
            }
            finally
            {
                deleteOntologyObjects(c, parentObjectLsid);
                deletePropertyDescriptorIfExists(intProp, c);
            }
        }

        @Test
        public void testDeleteByObjectIdSqlAcrossContainers() throws Exception
        {
            User user = TestContext.get().getUser();
            Container c1 = ContainerManager.ensureContainer("/_ontologyManagerTest", user);
            Container c2 = ContainerManager.ensureContainer("/_ontologyManagerTest/crossFolderDelete", user);
            String lsid1 = new Lsid("Junit", "OntologyManager", "crossFolder1").toString();
            String lsid2 = new Lsid("Junit", "OntologyManager", "crossFolder2").toString();
            String keptLsid = new Lsid("Junit", "OntologyManager", "crossFolderKept").toString();
            String intProp = new Lsid("Junit", "OntologyManager", "crossFolderIntProp").toString();

            try
            {
                insertProperties(c1, user, null, new ObjectProperty(lsid1, c1, intProp, 1));
                insertProperties(c2, user, null, new ObjectProperty(lsid2, c2, intProp, 2), new ObjectProperty(keptLsid, c2, intProp, 3));
                long id1 = ensureObject(c1, lsid1);
                ensureObject(c2, lsid2);
                ensureObject(c2, keptLsid);
                assertEquals(1, getProperties(c1, lsid1).get(intProp));
                assertEquals(2, getProperties(c2, lsid2).get(intProp));
                assertEquals(3, getProperties(c2, keptLsid).get(intProp));
                for (String lsid : List.of(lsid1, lsid2, keptLsid))
                    assertTrue(isObjectIdCached(lsid));
                assertTrue(isPropertyMapCached(c1, lsid1));
                assertTrue(isPropertyMapCached(c2, lsid2));
                assertTrue(isPropertyMapCached(c2, keptLsid));

                SQLFragment idSql = SQLFragment.unsafe("SELECT ObjectId FROM ").append(getTinfoObject())
                    .unsafeAppend(" WHERE ObjectURI IN (?, ?)").add(lsid1).add(lsid2);
                assertEquals(2, deleteOntologyObjectsByObjectIdSql(getExpSchema(), idSql));

                assertNull(getOntologyObject(c1, lsid1));
                assertNull(getOntologyObject(c2, lsid2));
                assertFalse(isObjectIdCached(lsid1));
                assertFalse(isObjectIdCached(lsid2));
                assertFalse(isPropertyMapCached(c1, lsid1));
                assertFalse(isPropertyMapCached(c2, lsid2));

                // Under the limit, removal is targeted, so an untouched object in a deleted object's container stays cached
                assertTrue(isObjectIdCached(keptLsid));
                assertTrue(isPropertyMapCached(c2, keptLsid));
                assertEquals(3, getProperties(c2, keptLsid).get(intProp));

                assertNotEquals(id1, ensureObject(c1, lsid1));
            }
            finally
            {
                deleteOntologyObjects(c1, lsid1);
                ContainerManager.delete(c2, user);
                deletePropertyDescriptorIfExists(intProp, c1);
            }
        }

        @Test
        public void testDeleteByObjectIdSqlOverLimitClearsContainer() throws Exception
        {
            User user = TestContext.get().getUser();
            Container c1 = ContainerManager.ensureContainer("/_ontologyManagerTest", user);
            Container c2 = ContainerManager.ensureContainer("/_ontologyManagerTest/overLimitDelete", user);
            String uriPrefix = new Lsid("Junit", "OntologyManager", "overLimit") + "-";
            String trackedLsid = uriPrefix + "tracked";
            String keptLsid = new Lsid("Junit", "OntologyManager", "overLimitKept").toString();
            String intProp = new Lsid("Junit", "OntologyManager", "overLimitIntProp").toString();
            SQLFragment bulkIdSql = SQLFragment.unsafe("SELECT ObjectId FROM ").append(getTinfoObject())
                .unsafeAppend(" WHERE Container = ? AND ObjectURI LIKE ?").add(c1.getId()).add(uriPrefix + "%");

            try
            {
                insertProperties(c1, user, null, new ObjectProperty(trackedLsid, c1, intProp, 1));
                insertProperties(c2, user, null, new ObjectProperty(keptLsid, c2, intProp, 2));
                new SqlExecutor(getExpSchema()).execute(SQLFragment.unsafe("INSERT INTO ").append(getTinfoObject())
                    .unsafeAppend(" (Container, ObjectURI) SELECT ?, ? || g FROM generate_series(1, ?) g")
                    .add(c1.getId()).add(uriPrefix).add(MAX_TARGETED_CACHE_REMOVALS));
                long trackedId = ensureObject(c1, trackedLsid);
                assertEquals(1, getProperties(c1, trackedLsid).get(intProp));
                assertEquals(2, getProperties(c2, keptLsid).get(intProp));
                assertTrue(isObjectIdCached(trackedLsid));
                assertTrue(isPropertyMapCached(c1, trackedLsid));
                assertTrue(isPropertyMapCached(c2, keptLsid));

                assertEquals(MAX_TARGETED_CACHE_REMOVALS + 1, deleteOntologyObjectsByObjectIdSql(getExpSchema(), bulkIdSql));

                assertNull(getOntologyObject(c1, trackedLsid));
                assertFalse(isObjectIdCached(trackedLsid));
                assertFalse(isPropertyMapCached(c1, trackedLsid));
                assertTrue(getProperties(c1, trackedLsid).isEmpty());

                // Past the limit, only the deleted objects' container loses its property maps
                assertTrue(isPropertyMapCached(c2, keptLsid));
                assertEquals(2, getProperties(c2, keptLsid).get(intProp));

                assertNotEquals(trackedId, ensureObject(c1, trackedLsid));
            }
            finally
            {
                deleteOntologyObjectsByObjectIdSql(getExpSchema(), bulkIdSql);
                ContainerManager.delete(c2, user);
                deletePropertyDescriptorIfExists(intProp, c1);
            }
        }

        @Test
        public void testDeleteByObjectIdSqlOverLimitAcrossContainers() throws Exception
        {
            User user = TestContext.get().getUser();
            Container c1 = ContainerManager.ensureContainer("/_ontologyManagerTest", user);
            Container c2 = ContainerManager.ensureContainer("/_ontologyManagerTest/overLimitSplit", user);
            Container c3 = ContainerManager.ensureContainer("/_ontologyManagerTest/overLimitSplitKept", user);
            String uriPrefix = new Lsid("Junit", "OntologyManager", "overLimitSplit") + "-";
            String tracked1 = uriPrefix + "tracked1";
            String tracked2 = uriPrefix + "tracked2";
            String keptLsid = new Lsid("Junit", "OntologyManager", "overLimitSplitKept").toString();
            String intProp = new Lsid("Junit", "OntologyManager", "overLimitSplitIntProp").toString();
            SQLFragment bulkIdSql = SQLFragment.unsafe("SELECT ObjectId FROM ").append(getTinfoObject())
                .unsafeAppend(" WHERE ObjectURI LIKE ?").add(uriPrefix + "%");

            try
            {
                insertProperties(c1, user, null, new ObjectProperty(tracked1, c1, intProp, 1));
                insertProperties(c2, user, null, new ObjectProperty(tracked2, c2, intProp, 2));
                insertProperties(c3, user, null, new ObjectProperty(keptLsid, c3, intProp, 3));
                // Each container stays under the limit; only the delete as a whole exceeds it
                for (Container c : List.of(c1, c2))
                {
                    new SqlExecutor(getExpSchema()).execute(SQLFragment.unsafe("INSERT INTO ").append(getTinfoObject())
                        .unsafeAppend(" (Container, ObjectURI) SELECT ?, ? || g FROM generate_series(1, ?) g")
                        .add(c.getId()).add(uriPrefix + c.getRowId() + "-").add(MAX_TARGETED_CACHE_REMOVALS / 2));
                }
                long trackedId1 = ensureObject(c1, tracked1);
                ensureObject(c2, tracked2);
                ensureObject(c3, keptLsid);
                assertEquals(1, getProperties(c1, tracked1).get(intProp));
                assertEquals(2, getProperties(c2, tracked2).get(intProp));
                assertEquals(3, getProperties(c3, keptLsid).get(intProp));
                assertTrue(isObjectIdCached(keptLsid));

                assertEquals(2 * (MAX_TARGETED_CACHE_REMOVALS / 2) + 2, deleteOntologyObjectsByObjectIdSql(getExpSchema(), bulkIdSql));

                assertFalse(isObjectIdCached(tracked1));
                assertFalse(isObjectIdCached(tracked2));
                assertFalse(isPropertyMapCached(c1, tracked1));
                assertFalse(isPropertyMapCached(c2, tracked2));
                // Past the total limit, the ObjectId cache is cleared rather than removed key by key
                assertFalse(isObjectIdCached(keptLsid));
                assertEquals(3, getProperties(c3, keptLsid).get(intProp));

                assertNotEquals(trackedId1, ensureObject(c1, tracked1));
            }
            finally
            {
                deleteOntologyObjectsByObjectIdSql(getExpSchema(), bulkIdSql);
                ContainerManager.delete(c2, user);
                ContainerManager.delete(c3, user);
                deletePropertyDescriptorIfExists(intProp, c1);
            }
        }

        private static boolean isObjectIdCached(String lsid)
        {
            return OBJECT_ID_CACHE.getKeys().anyMatch(lsid::equals);
        }

        private static boolean isPropertyMapCached(Container c, String lsid)
        {
            return PROPERTY_MAP_CACHE.getKeys().anyMatch(getPropertyMapCacheKey(c, lsid)::equals);
        }

        @Test
        public void testContainerDelete() throws ValidationException
        {
            Container c = ContainerManager.ensureContainer("/_ontologyManagerTest", TestContext.get().getUser());
            //Clean up last time's mess
            deleteAllObjects(c, TestContext.get().getUser());
            assertEquals(0L, getObjectCount(c));

            String ownerObjectLsid = new Lsid("Junit", "OntologyManager", "parent").toString();
            String childObjectLsid = new Lsid("Junit", "OntologyManager", "child").toString();

            ensureObject(c, childObjectLsid, ownerObjectLsid);
            OntologyObject oParent = getOntologyObject(c, ownerObjectLsid);
            assertNotNull(oParent);
            OntologyObject oChild = getOntologyObject(c, childObjectLsid);
            assertNotNull(oChild);

            String strProp = new Lsid("Junit", "OntologyManager", "stringProp").toString();
            insertProperties(c, ownerObjectLsid, new ObjectProperty(childObjectLsid, c, strProp, "The String"));

            String intProp = new Lsid("Junit", "OntologyManager", "intProp").toString();
            insertProperties(c, ownerObjectLsid, new ObjectProperty(childObjectLsid, c, intProp, 5));

            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.MILLISECOND, 0);
            String dateProp = new Lsid("Junit", "OntologyManager", "dateProp").toString();
            insertProperties(c, ownerObjectLsid, new ObjectProperty(childObjectLsid, c, dateProp, cal.getTime()));

            deleteAllObjects(c, TestContext.get().getUser());
            assertEquals(0L, getObjectCount(c));
            assertTrue(ContainerManager.delete(c, TestContext.get().getUser()));
        }

        private void defineCrossFolderProperties(Container fldr1a, Container fldr1b) throws SQLException
        {
            try
            {
                String fa = fldr1a.getPath();
                String fb = fldr1b.getPath();

                //object, prop descriptor in folder being moved
                String objP1Fa = new Lsid("OntologyObject", "JUnit", fa.replace('/', '.')).toString();
                ensureObject(fldr1a, objP1Fa);
                String propP1Fa = fa + "PD1";
                PropertyDescriptor pd1Fa = ensurePropertyDescriptor(propP1Fa, PropertyType.STRING, "PropertyDescriptor 1" + fa, fldr1a);
                insertProperties(fldr1a, null, new ObjectProperty(objP1Fa, fldr1a, propP1Fa, "same fldr"));

                //object in folder not moving, prop desc in folder moving
                String objP2Fb = new Lsid("OntologyObject", "JUnit", fb.replace('/', '.')).toString();
                ensureObject(fldr1b, objP2Fb);
                insertProperties(fldr1b, null, new ObjectProperty(objP2Fb, fldr1b, propP1Fa, "object in folder not moving, prop desc in folder moving"));

                //object in folder moving, prop desc in folder not moving
                String propP2Fb = fb + "PD1";
                ensurePropertyDescriptor(propP2Fb, PropertyType.STRING, "PropertyDescriptor 1" + fb, fldr1b);
                insertProperties(fldr1a, null, new ObjectProperty(objP1Fa, fldr1a, propP2Fb, "object in folder moving, prop desc in folder not moving"));

                // third prop desc in folder that is moving;  shares domain with first prop desc
                String propP1Fa3 = fa + "PD3";
                PropertyDescriptor pd1Fa3 = ensurePropertyDescriptor(propP1Fa3, PropertyType.STRING, "PropertyDescriptor 3" + fa, fldr1a);
                String domP1Fa = fa + "DD1";
                DomainDescriptor dd1 = ensureDomainDescriptor(domP1Fa, "DomDesc 1" + fa, fldr1a);
                ensurePropertyDomain(pd1Fa, dd1);
                ensurePropertyDomain(pd1Fa3, dd1);

                //second domain desc in folder that is moving
                // second prop desc in folder moving, belongs to 2nd domain
                String propP1Fa2 = fa + "PD2";
                PropertyDescriptor pd1Fa2 = ensurePropertyDescriptor(propP1Fa2, PropertyType.STRING, "PropertyDescriptor 2" + fa, fldr1a);
                String domP1Fa2 = fa + "DD2";
                DomainDescriptor dd2 = ensureDomainDescriptor(domP1Fa2, "DomDesc 2" + fa, fldr1a);
                ensurePropertyDomain(pd1Fa2, dd2);
            }
            catch (ValidationException ve)
            {
                throw new SQLException(ve.getMessage());
            }
        }

        @Test
        public void testContainerMove() throws Exception
        {
            deleteMoveTestContainers();

            Container proj1 = ContainerManager.ensureContainer("/_ontMgrTestP1", TestContext.get().getUser());
            Container proj2 = ContainerManager.ensureContainer("/_ontMgrTestP2", TestContext.get().getUser());
            doMoveTest(proj1, proj2);
            deleteMoveTestContainers();

            proj1 = ContainerManager.ensureContainer("/", TestContext.get().getUser());
            proj2 = ContainerManager.ensureContainer("/_ontMgrTestP2", TestContext.get().getUser());
            doMoveTest(proj1, proj2);
            deleteMoveTestContainers();

            proj1 = ContainerManager.ensureContainer("/_ontMgrTestP1", TestContext.get().getUser());
            proj2 = ContainerManager.ensureContainer("/", TestContext.get().getUser());
            doMoveTest(proj1, proj2);
            deleteMoveTestContainers();
        }

        private void doMoveTest(Container proj1, Container proj2) throws Exception
        {
            String p1Path = proj1.getPath() + "/";
            String p2Path = proj2.getPath() + "/";
            if (p1Path.equals("//")) p1Path = "/_ontMgrDemotePromote";
            if (p2Path.equals("//")) p2Path = "/_ontMgrDemotePromote";

            Container fldr1a = ContainerManager.ensureContainer(p1Path + "Fa", TestContext.get().getUser());
            Container fldr1b = ContainerManager.ensureContainer(p1Path + "Fb", TestContext.get().getUser());
            ContainerManager.ensureContainer(p2Path + "Fc", TestContext.get().getUser());
            Container fldr1aa = ContainerManager.ensureContainer(p1Path + "Fa/Faa", TestContext.get().getUser());
            Container fldr1aaa = ContainerManager.ensureContainer(p1Path + "Fa/Faa/Faaa", TestContext.get().getUser());

            defineCrossFolderProperties(fldr1a, fldr1b);
            //defineCrossFolderProperties(fldr1a, fldr2c);
            defineCrossFolderProperties(fldr1aa, fldr1b);
            defineCrossFolderProperties(fldr1aaa, fldr1b);

            fldr1a.getProject().getPath();
            String f = fldr1a.getPath();
            String propId = f + "PD1";
            assertNull(getPropertyDescriptor(propId, proj2));
            ContainerManager.move(fldr1a, proj2, TestContext.get().getUser());

            // if demoting a folder
            if (proj1.isRoot())
            {
                assertNotNull(getPropertyDescriptor(propId, proj2));

                propId = f + "PD2";
                assertNotNull(getPropertyDescriptor(propId, proj2));

                propId = f + "PD3";
                assertNotNull(getPropertyDescriptor(propId, proj2));

                String domId = f + "DD1";
                assertNotNull(getDomainDescriptor(domId, proj2));

                domId = f + "DD2";
                assertNotNull(getDomainDescriptor(domId, proj2));
            }
            // if promoting a folder,
            else if (proj2.isRoot())
            {
                assertNotNull(getPropertyDescriptor(propId, proj1));

                propId = f + "PD2";
                assertNull(getPropertyDescriptor(propId, proj1));

                propId = f + "PD3";
                assertNotNull(getPropertyDescriptor(propId, proj1));

                String domId = f + "DD1";
                assertNotNull(getDomainDescriptor(domId, proj1));

                domId = f + "DD2";
                assertNull(getDomainDescriptor(domId, proj1));
            }
            else
            {
                assertNotNull(getPropertyDescriptor(propId, proj1));
                assertNotNull(getPropertyDescriptor(propId, proj2));

                propId = f + "PD2";
                assertNull(getPropertyDescriptor(propId, proj1));
                assertNotNull(getPropertyDescriptor(propId, proj2));

                propId = f + "PD3";
                assertNotNull(getPropertyDescriptor(propId, proj1));
                assertNotNull(getPropertyDescriptor(propId, proj2));

                String domId = f + "DD1";
                assertNotNull(getDomainDescriptor(domId, proj1));
                assertNotNull(getDomainDescriptor(domId, proj2));

                domId = f + "DD2";
                assertNull(getDomainDescriptor(domId, proj1));
                assertNotNull(getDomainDescriptor(domId, proj2));
            }
        }

        @Test
        public void testDeleteFoldersWithSharedProps() throws SQLException
        {
            deleteMoveTestContainers();

            String projectName = "_ontMgrTestP1";
            Container proj1 = ContainerManager.ensureContainer(projectName, TestContext.get().getUser());
            String p1Path = proj1.getPath() + "/";

            Container fldr1a = ContainerManager.ensureContainer(p1Path + "Fa", TestContext.get().getUser());
            Container fldr1b = ContainerManager.ensureContainer(p1Path + "Fb", TestContext.get().getUser());
            Container fldr1aa = ContainerManager.ensureContainer(p1Path + "Fa/Faa", TestContext.get().getUser());
            Container fldr1aaa = ContainerManager.ensureContainer(p1Path + "Fa/Faa/Faaa", TestContext.get().getUser());

            defineCrossFolderProperties(fldr1a, fldr1b);
            defineCrossFolderProperties(fldr1aa, fldr1b);
            defineCrossFolderProperties(fldr1aaa, fldr1b);

            deleteProjects( projectName);
        }

        private void deleteMoveTestContainers()
        {
            // Remove all projects. Subfolders will be deleted when project is removed.
            deleteProjects(
                "/_ontMgrTestP1",
                "/_ontMgrTestP2",
                "/_ontMgrDemotePromoteFa",
                "/_ontMgrDemotePromoteFb",
                "/_ontMgrDemotePromoteFc",
                "/Fa"
            );
        }

        private void deleteProjects(String... projectNames)
        {
            for (String path : projectNames)
            {
                Container c = ContainerManager.getForPath(path);

                if (null != c)
                    ContainerManager.deleteAll(c, TestContext.get().getUser());
            }

            for (String path : projectNames)
                assertNull("Container " + path + " was not deleted", ContainerManager.getForPath(path));
        }

        @Test
        public void testTransactions() throws SQLException
        {
            try
            {
                Container c = ContainerManager.ensureContainer("/_ontologyManagerTest", TestContext.get().getUser());
                //Clean up last time's mess
                deleteAllObjects(c, TestContext.get().getUser());
                assertEquals(0L, getObjectCount(c));

                String ownerObjectLsid = new Lsid("Junit", "OntologyManager", "parent").toString();
                String childObjectLsid = new Lsid("Junit", "OntologyManager", "child").toString();

                //Create objects in a transaction & make sure they are all gone.
                OntologyObject oParent;
                OntologyObject oChild;
                String strProp;
                String intProp;

                try (Transaction ignored = getExpSchema().getScope().beginTransaction())
                {
                    ensureObject(c, childObjectLsid, ownerObjectLsid);
                    oParent = getOntologyObject(c, ownerObjectLsid);
                    assertNotNull(oParent);
                    oChild = getOntologyObject(c, childObjectLsid);
                    assertNotNull(oChild);

                    strProp = new Lsid("Junit", "OntologyManager", "stringProp").toString();
                    insertProperties(c, ownerObjectLsid, new ObjectProperty(childObjectLsid, c, strProp, "The String"));

                    intProp = new Lsid("Junit", "OntologyManager", "intProp").toString();
                    insertProperties(c, ownerObjectLsid, new ObjectProperty(childObjectLsid, c, intProp, 5));
                }

                assertEquals(0L, getObjectCount(c));
                oParent = getOntologyObject(c, ownerObjectLsid);
                assertNull(oParent);

                ensureObject(c, childObjectLsid, ownerObjectLsid);
                oParent = getOntologyObject(c, ownerObjectLsid);
                assertNotNull(oParent);
                oChild = getOntologyObject(c, childObjectLsid);
                assertNotNull(oChild);

                strProp = new Lsid("Junit", "OntologyManager", "stringProp").toString();
                insertProperties(c, ownerObjectLsid, new ObjectProperty(childObjectLsid, c, strProp, "The String"));

                //Rollback transaction for one new property
                try (Transaction ignored = getExpSchema().getScope().beginTransaction())
                {
                    intProp = new Lsid("Junit", "OntologyManager", "intProp").toString();
                    insertProperties(c, ownerObjectLsid, new ObjectProperty(childObjectLsid, c, intProp, 5));
                }

                oChild = getOntologyObject(c, childObjectLsid);
                assertNotNull(oChild);
                Map<String, Object> m = getProperties(c, childObjectLsid);
                assertNotNull(m.get(strProp));
                assertNull(m.get(intProp));

                try (Transaction transaction = getExpSchema().getScope().beginTransaction())
                {
                    intProp = new Lsid("Junit", "OntologyManager", "intProp").toString();
                    insertProperties(c, ownerObjectLsid, new ObjectProperty(childObjectLsid, c, intProp, 5));
                    transaction.commit();
                }

                m = getProperties(c, childObjectLsid);
                assertNotNull(m.get(strProp));
                assertNotNull(m.get(intProp));

                deleteAllObjects(c, TestContext.get().getUser());
                assertEquals(0L, getObjectCount(c));
                assertTrue(ContainerManager.delete(c, TestContext.get().getUser()));
            }
            catch (ValidationException ve)
            {
                throw new SQLException(ve.getMessage());
            }
        }

        @Test
        public void testDomains() throws Exception
        {
            Container c = ContainerManager.ensureContainer("/_ontologyManagerTest", TestContext.get().getUser());
            //Clean up last time's mess
            deleteAllObjects(c, TestContext.get().getUser());
            assertEquals(0L, getObjectCount(c));
            String ownerObjectLsid = new Lsid("Junit", "OntologyManager", "parent").toString();
            String childObjectLsid = new Lsid("Junit", "OntologyManager", "child").toString();
            String child2ObjectLsid = new Lsid("Junit", "OntologyManager", "child2").toString();

            ensureObject(c, childObjectLsid, ownerObjectLsid);
            OntologyObject oParent = getOntologyObject(c, ownerObjectLsid);
            assertNotNull(oParent);
            OntologyObject oChild = getOntologyObject(c, childObjectLsid);
            assertNotNull(oChild);

            String domURIa = new Lsid("Junit", "DD", "Domain1").toString();
            String strPropURI = new Lsid("Junit", "PD", "Domain1.stringProp").toString();
            String intPropURI = new Lsid("Junit", "PD", "Domain1.intProp").toString();
            String longPropURI = new Lsid("Junit", "PD", "Domain1.longProp").toString();

            DomainDescriptor dd = ensureDomainDescriptor(domURIa, "Domain1", c);
            assertNotNull(dd);

            PropertyDescriptor pdStr = new PropertyDescriptor();
            pdStr.setPropertyURI(strPropURI);
            pdStr.setRangeURI(PropertyType.STRING.getTypeUri());
            pdStr.setContainer(c);
            pdStr.setName("Domain1.stringProp");

            pdStr = ensurePropertyDescriptor(pdStr);
            assertNotNull(pdStr);

            PropertyDescriptor pdInt = ensurePropertyDescriptor(intPropURI, PropertyType.INTEGER, "Domain1.intProp", c);
            PropertyDescriptor pdLong = ensurePropertyDescriptor(longPropURI, PropertyType.BIGINT, "Domain1.longProp", c);

            ensurePropertyDomain(pdStr, dd);
            ensurePropertyDomain(pdInt, dd);
            ensurePropertyDomain(pdLong, dd);

            List<PropertyDescriptor> pds = getPropertiesForType(domURIa, c);
            assertEquals(3, pds.size());
            Map<String, PropertyDescriptor> mPds = new HashMap<>();
            for (PropertyDescriptor pd1 : pds)
                mPds.put(pd1.getPropertyURI(), pd1);

            assertTrue(mPds.containsKey(strPropURI));
            assertTrue(mPds.containsKey(intPropURI));
            assertTrue(mPds.containsKey(longPropURI));

            ObjectProperty strProp = new ObjectProperty(childObjectLsid, c, strPropURI, "String value");
            ObjectProperty intProp = new ObjectProperty(childObjectLsid, c, intPropURI, 42);
            ObjectProperty longProp = new ObjectProperty(childObjectLsid, c, longPropURI, 52L);
            insertProperties(c, ownerObjectLsid, strProp);
            insertProperties(c, ownerObjectLsid, intProp);
            insertProperties(c, ownerObjectLsid, longProp);

            Map<String, Object> m = getProperties(c, oChild.getObjectURI());
            assertNotNull(m);
            assertEquals(3, m.size());
            assertEquals("String value", m.get(strPropURI));
            assertEquals(42, m.get(intPropURI));
            assertEquals(52L, m.get(longPropURI));

            // test insertTabDelimited
            List<Map<String, Object>> rows = List.of(
                new CaseInsensitiveMapWrapper<>(Map.of(
                    "lsid", child2ObjectLsid,
                    strPropURI, "Second value",
                    intPropURI, 62,
                    longPropURI, 72L
                )
            ));
            ImportHelper helper = new ImportHelper()
            {
                @Override
                public String beforeImportObject(Map<String, Object> map)
                {
                    return (String)map.get("lsid");
                }

                @Override
                public void afterBatchInsert(int currentRow)
                { }

                @Override
                public void updateStatistics(int currentRow)
                { }
            };
            try (Transaction tx = getExpSchema().getScope().ensureTransaction())
            {
                insertTabDelimited(c, TestContext.get().getUser(), oParent.getObjectId(), helper, pds, MapDataIterator.of(rows).getDataIterator(new DataIteratorContext()), false, null);
                tx.commit();
            }

            m = getProperties(c, child2ObjectLsid);
            assertNotNull(m);
            assertEquals(3, m.size());
            assertEquals("Second value", m.get(strPropURI));
            assertEquals(62, m.get(intPropURI));
            assertEquals(72L, m.get(longPropURI));

            deleteType(domURIa, c);
            assertEquals(0L, getObjectCount(c));
            assertTrue(ContainerManager.delete(c, TestContext.get().getUser()));
        }
    }

    private static long getObjectCount(Container c)
    {
        return new TableSelector(getTinfoObject(), SimpleFilter.createContainerFilter(c), null).getRowCount();
    }

    /**
     * v.first value IN/OUT parameter
     * v.second mvIndicator OUT parameter
     */
    public static void convertValuePair(PropertyDescriptor pd, PropertyType pt, Pair<Object, String> v)
    {
        if (v.first == null)
            return;

        // Handle field-level QC
        if (v.first instanceof MvFieldWrapper mvWrapper)
        {
            v.second = mvWrapper.getMvIndicator();
            v.first = mvWrapper.getValue();
        }
        else if (pd.isMvEnabled())
        {
            // Not all callers will have wrapped an MV value if there isn't also
            // a real value
            if (MvUtil.isMvIndicator(v.first.toString(), pd.getContainer()))
            {
                v.second = v.first.toString();
                v.first = null;
            }
        }

        if (null != v.first && null != pt)
            v.first = pt.convert(v.first);
    }

    @Deprecated // Fold into ObjectProperty? Eliminate insertTabDelimited() methods, the only usage of PropertyRow.
    public static class PropertyRow
    {
        protected long objectId;
        protected int propertyId;
        protected char typeTag;
        protected Double floatValue;
        protected String stringValue;
        protected Date dateTimeValue;
        protected String mvIndicator;

        public PropertyRow()
        {
        }

        public PropertyRow(long objectId, PropertyDescriptor pd, Object value, PropertyType pt)
        {
            this.objectId = objectId;
            this.propertyId = pd.getPropertyId();
            this.typeTag = pt.getStorageType();

            Pair<Object, String> p = new Pair<>(value, null);
            convertValuePair(pd, pt, p);
            mvIndicator = p.second;

            pt.init(this, p.first);
        }

        public long getObjectId()
        {
            return objectId;
        }

        public void setObjectId(long objectId)
        {
            this.objectId = objectId;
        }

        public int getPropertyId()
        {
            return propertyId;
        }

        public void setPropertyId(int propertyId)
        {
            this.propertyId = propertyId;
        }

        public char getTypeTag()
        {
            return typeTag;
        }

        public void setTypeTag(char typeTag)
        {
            this.typeTag = typeTag;
        }

        public Double getFloatValue()
        {
            return floatValue;
        }

        public Boolean getBooleanValue()
        {
            if (floatValue == null)
            {
                return null;
            }
            return floatValue.doubleValue() == 1.0;
        }

        public void setFloatValue(Double floatValue)
        {
            this.floatValue = floatValue;
        }

        public String getStringValue()
        {
            return stringValue;
        }

        public void setStringValue(String stringValue)
        {
            this.stringValue = stringValue;
        }

        public Date getDateTimeValue()
        {
            return dateTimeValue;
        }

        public void setDateTimeValue(Date dateTimeValue)
        {
            this.dateTimeValue = dateTimeValue;
        }

        public String getMvIndicator()
        {
            return mvIndicator;
        }

        public void setMvIndicator(String mvIndicator)
        {
            this.mvIndicator = mvIndicator;
        }

        public Object getObjectValue()
        {
            return stringValue != null ? stringValue : floatValue != null ? floatValue : dateTimeValue;
        }

        @Override
        public String toString()
        {
            StringBuilder sb = new StringBuilder();
            sb.append("PropertyRow: ");

            sb.append("objectId=").append(objectId);
            sb.append(", propertyId=").append(propertyId);
            sb.append(", value=");

            if (stringValue != null)
                sb.append(stringValue);
            else if (floatValue != null)
                sb.append(floatValue);
            else if (dateTimeValue != null)
                sb.append(dateTimeValue);
            else
                sb.append("null");

            if (mvIndicator != null)
                sb.append(", mvIndicator=").append(mvIndicator);

            return sb.toString();
        }
    }

    public static DbSchema getExpSchema()
    {
        return DbSchema.get("exp", DbSchemaType.Module);
    }

    public static SqlDialect getSqlDialect()
    {
        return getExpSchema().getSqlDialect();
    }

    public static TableInfo getTinfoPropertyDomain()
    {
        return getExpSchema().getTable("PropertyDomain");
    }

    public static TableInfo getTinfoObject()
    {
        return getExpSchema().getTable("Object");
    }

    public static TableInfo getTinfoObjectProperty()
    {
        return getExpSchema().getTable("ObjectProperty");
    }

    public static TableInfo getTinfoPropertyDescriptor()
    {
        return getExpSchema().getTable("PropertyDescriptor");
    }

    public static TableInfo getTinfoDomainDescriptor()
    {
        return getExpSchema().getTable("DomainDescriptor");
    }

    public static TableInfo getTinfoObjectPropertiesView()
    {
        return getExpSchema().getTable("ObjectPropertiesView");
    }

    public static HtmlString doProjectColumnCheck(boolean bFix)
    {
        HtmlStringBuilder builder = HtmlStringBuilder.of();
        TableInfo descriptorTable = getTinfoPropertyDescriptor();
        String uriColumn = "PropertyURI";
        String idColumn = "PropertyID";
        doProjectColumnCheck(descriptorTable, uriColumn, idColumn, builder, bFix);

        descriptorTable = getTinfoDomainDescriptor();
        uriColumn = "DomainURI";
        idColumn = "DomainID";
        doProjectColumnCheck(descriptorTable, uriColumn, idColumn, builder, bFix);

        return builder.getHtmlString();
    }

    private static void doProjectColumnCheck(final TableInfo descriptorTable, final String uriColumn, final String idColumn, final HtmlStringBuilder msgBuilder, final boolean bFix)
    {
        // get all unique combos of Container, project

        SQLFragment sql = SQLFragment.unsafe("SELECT Container, Project FROM ").append(descriptorTable).unsafeAppend(" GROUP BY Container, Project");

        new SqlSelector(getExpSchema(), sql).forEach(rs -> {
            String containerId = rs.getString("Container");
            String projectId = rs.getString("Project");
            Container container = ContainerManager.getForId(containerId);
            if (null == container)
                return;  // should be handled by container check
            String newProjectId = container.getProject() == null ? container.getId() : container.getProject().getId();
            if (!projectId.equals(newProjectId))
            {
                if (bFix)
                {
                    fixProjectColumn(descriptorTable, uriColumn, idColumn, container, projectId, newProjectId);
                    msgBuilder
                        .unsafeAppend("<br/>&nbsp;&nbsp;&nbsp;")
                        .append("Fixed inconsistent project ids found for ")
                        .append(descriptorTable.toString()).append(" in folder ")
                        .append(ContainerManager.getForId(containerId).getPath());

                }
                else
                    msgBuilder
                        .unsafeAppend("<br/>&nbsp;&nbsp;&nbsp;")
                        .append("ERROR: Inconsistent project ids found for ")
                        .append(descriptorTable.toString()).append(" in folder ").append(container.getPath());
            }
        });
    }

    private static void fixProjectColumn(TableInfo descriptorTable, String uriColumn, String idColumn, Container container, String projectId, String newProjId)
    {
        final SqlExecutor executor = new SqlExecutor(getExpSchema());

        SQLFragment update = SQLFragment.unsafe("UPDATE ").append(descriptorTable).unsafeAppend(" SET Project= ? WHERE Project = ? AND Container=? AND ", newProjId, projectId, container.getId())
                .appendIdentifier(uriColumn).unsafeAppend(" NOT IN " +
                "(SELECT ").appendIdentifier(uriColumn).unsafeAppend(" FROM ").append(descriptorTable).unsafeAppend(" WHERE Project = ?)", newProjId);
        executor.execute(update);

        // now check to see if there is already an existing descriptor in the target (correct) project.
        // this can happen if a folder containing a descriptor is moved to another project
        // and the OntologyManager's containerMoved handler fails to fire for some reason. (note not in transaction)
        //  If this is the case, the descriptor is redundant and it should be deleted, after we move the objects that depend on it.

        SQLFragment sql = SQLFragment.unsafe(" SELECT ").appendDottedIdentifiers("prev", idColumn).unsafeAppend(" AS PrevIdCol, ").appendDottedIdentifiers("cur", idColumn)
                .unsafeAppend(" AS CurIdCol FROM ").append(descriptorTable).unsafeAppend(" prev ")
                .unsafeAppend(" INNER JOIN ").append(descriptorTable).unsafeAppend(" cur ON (").appendDottedIdentifiers("prev", uriColumn).unsafeAppend("=  ").appendDottedIdentifiers("cur", uriColumn).unsafeAppend(" ) ")
                .unsafeAppend(" WHERE cur.Project = ? AND prev.Project= ? AND prev.Container = ? ", newProjId, projectId, container);

        new SqlSelector(getExpSchema(), sql).forEach(rs -> {
            int prevPropId = rs.getInt(1);
            int curPropId = rs.getInt(2);
            executor.execute(SQLFragment.unsafe(" UPDATE ").append(getTinfoObjectProperty()).unsafeAppend(" SET ").appendIdentifier(idColumn)
                .unsafeAppend(" = ? WHERE ", curPropId).appendIdentifier(idColumn).unsafeAppend(" = ? ", prevPropId));
            executor.execute(SQLFragment.unsafe(" UPDATE ").append(getTinfoPropertyDomain()).unsafeAppend(" SET ").appendIdentifier(idColumn)
                .unsafeAppend(" = ? WHERE ", curPropId).appendIdentifier(idColumn).unsafeAppend(" = ? ", prevPropId));
            executor.execute(SQLFragment.unsafe(" DELETE FROM ").append(descriptorTable).unsafeAppend(" WHERE ").appendIdentifier(idColumn).unsafeAppend(" = ? ", prevPropId));
        });
    }

    public static void validatePropertyDescriptor(PropertyDescriptor pd) throws ChangePropertyDescriptorException
    {
        String name = pd.getName();
        validateValue(name, "Name", null);
        validateValue(pd.getPropertyURI(), "PropertyURI", "Please use a shorter field name. Name = " + name);
        validateValue(pd.getLabel(), "Label", null);
        validateValue(pd.getImportAliases(), "ImportAliases", null);
        validateValue(pd.getURL() != null ? pd.getURL().getSource() : null, "URL", null);
        validateValue(pd.getConceptURI(), "ConceptURI", null);
        validateValue(pd.getRangeURI(), "RangeURI", null);

        // Issue 15484: adding a column ending in 'mvIndicator' is problematic if another column w/ the same
        // root exists, or if you later enable mvIndicators on a column w/ the same root
        if (pd.getName() != null && pd.getName().toLowerCase().endsWith(MV_INDICATOR_SUFFIX))
        {
            throw new ChangePropertyDescriptorException("Field name cannot end with the suffix 'mvIndicator': " + pd.getName());
        }

        if (null != name)
        {
            for (char ch : name.toCharArray())
            {
                if (Character.isWhitespace(ch) && ' ' != ch)
                    throw new ChangePropertyDescriptorException("Field name cannot contain whitespace other than ' ' (space)");
            }
        }
    }

    private static void validateValue(String value, String columnName, String extraMessage) throws ChangePropertyDescriptorException
    {
        int maxLength = getTinfoPropertyDescriptor().getColumn(columnName).getScale();
        if (value != null && value.length() > maxLength)
        {
            throw new ChangePropertyDescriptorException(columnName + " cannot exceed " + maxLength + " characters, but was " + value.length() + " characters long. " + (extraMessage == null ? "" : extraMessage));
        }
    }

    static public boolean checkObjectExistence(String lsid)
    {
        return new TableSelector(getTinfoObject(), new SimpleFilter(FieldKey.fromParts("ObjectURI"), lsid), null).exists();
    }
}
