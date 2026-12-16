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

package org.labkey.api.data;

import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.collections4.MultiValuedMap;
import org.apache.commons.collections4.multimap.ArrayListValuedHashMap;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.apache.xmlbeans.XmlCursor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.collections.CaseInsensitiveMapWrapper;
import org.labkey.api.collections.CaseInsensitiveTreeSet;
import org.labkey.api.collections.DeltaTrackingMap;
import org.labkey.api.collections.NamedObjectList;
import org.labkey.api.collections.Sets;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.data.triggers.ScriptTriggerFactory;
import org.labkey.api.data.triggers.Trigger;
import org.labkey.api.data.triggers.TriggerFactory;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainKind;
import org.labkey.api.gwt.client.AuditBehaviorType;
import org.labkey.api.query.AggregateRowConfig;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.DetailsURL;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.MetadataParseWarning;
import org.labkey.api.query.QueryException;
import org.labkey.api.query.QueryForeignKey;
import org.labkey.api.query.QueryParseException;
import org.labkey.api.query.QueryParseWarning;
import org.labkey.api.query.QuerySchema;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.QueryUpdateService;
import org.labkey.api.query.QueryUrls;
import org.labkey.api.query.SchemaTreeVisitor;
import org.labkey.api.query.UserSchema;
import org.labkey.api.query.ValidationException;
import org.labkey.api.query.column.ColumnInfoTransformer;
import org.labkey.api.search.SearchService;
import org.labkey.api.security.SecurityLogger;
import org.labkey.api.security.User;
import org.labkey.api.security.UserPrincipal;
import org.labkey.api.security.permissions.Permission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.sql.LabKeySql;
import org.labkey.api.study.assay.FileLinkDisplayColumn;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.ContainerContext;
import org.labkey.api.util.MemTrackable;
import org.labkey.api.util.MemTracker;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.SimpleNamedObject;
import org.labkey.api.util.StringExpression;
import org.labkey.api.util.StringExpressionFactory;
import org.labkey.api.util.ValueUtil;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.template.PageConfig;
import org.labkey.data.xml.AuditType;
import org.labkey.data.xml.ColumnType;
import org.labkey.data.xml.FilterGroupType;
import org.labkey.data.xml.ImportTemplateType;
import org.labkey.data.xml.PositionTypeEnum;
import org.labkey.data.xml.PropertiesType;
import org.labkey.data.xml.TableCustomizerType;
import org.labkey.data.xml.TableType;
import org.labkey.data.xml.queryCustomView.FilterType;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static java.util.Collections.unmodifiableCollection;
import static org.apache.poi.util.StringUtil.isNotBlank;
import static org.labkey.api.data.AbstractFileDisplayColumn.UNAVAILABLE_FILE_SUFFIX;

abstract public class AbstractTableInfo implements TableInfo, AuditConfigurable, MemTrackable
{
    private static final Logger LOG = LogHelper.getLogger(AbstractTableInfo.class, "TableInfo construction");

    /**
     * Default lookup select list max size.
     * @see TableInfo#getSelectList(String, List, Integer, String)
     */
    private static final int MAX_SELECT_LIST = 10_000;

    /** Used as a marker to indicate that a URL (such as insert or update) has been explicitly disabled. Null values get filled in with default URLs in some cases */
    public static final ActionURL LINK_DISABLER_ACTION_URL;
    static
    {
        boolean assertsEnabled = false;
        //noinspection AssertWithSideEffects
        assert assertsEnabled = true;
        //noinspection ConstantConditions
        LINK_DISABLER_ACTION_URL = assertsEnabled ? new ActionURL("~~disabled~link~should~not~render~~", "~~error~~", null) : new ActionURL();
    }

    /** Used as a marker to indicate that a URL (such as insert or update) has been explicitly disabled. Null values get filled in with default URLs in some cases */
    public static final DetailsURL LINK_DISABLER = new DetailsURL(LINK_DISABLER_ACTION_URL);
    public enum MultiValuedFkType
    {
        junction,
        value,
    }

    private final List<QueryParseException> _warnings = new ArrayList<>();
    protected Iterable<FieldKey> _defaultVisibleColumns;
    protected DbSchema _schema;
    protected String _titleColumn;
    protected boolean _hasDefaultTitleColumn = true;
    private int _cacheSize = CacheManager.DEFAULT_CACHE_SIZE;
    private boolean _allowCalculatedColumns = true;

    protected final Map<String, ColumnInfo> _columnMap;
    /** Columns that aren't part of this table anymore, but can still be resolved for backwards compatibility */
    protected final Map<String, ColumnInfo> _resolvedColumns = new CaseInsensitiveHashMap<>();
    private Map<String, MethodInfo> _methodMap;
    private Set<FieldKey> _methodFieldKeys;
    protected String _name;
    protected String _title = null;
    protected String _description;
    protected String _importMsg;
    protected List<Pair<String, StringExpression>> _importTemplates;

    protected DetailsURL _gridURL;

    protected DetailsURL _insertURL;
    protected DetailsURL _updateURL;
    protected DetailsURL _deleteURL;
    protected DetailsURL _importURL;

    private boolean _hasInsertURLOverride;
    private boolean _hasUpdateURLOverride;
    private boolean _hasDeleteURLOverride;

    protected ButtonBarConfig _buttonBarConfig;
    protected AggregateRowConfig _aggregateRowConfig;

    private DetailsURL _detailsURL;
    protected AuditBehaviorType _auditBehaviorType = AuditBehaviorType.NONE;
    protected AuditBehaviorType _xmlAuditBehaviorType = null;
    private FieldKey _auditRowPk;

    private final Set<QueryUpdateService.InsertOption> _disallowedInsertOptions = new HashSet<>(Arrays.asList(QueryUpdateService.InsertOption.MERGE, QueryUpdateService.InsertOption.REPLACE, QueryUpdateService.InsertOption.UPSERT));

    private final Map<String, CounterDefinition> _counterDefinitionMap = new CaseInsensitiveHashMap<>();    // Really only 1 for now, but could be more in future

    /* If a subclass generates a non-trivial FROM clause in getFromSQL(), it may need to track dependencies
     * for calculated columns. Lazily built from each column's getReferencedFieldKeys() and used in
     * getFromSQL(String alias, Set<FieldKey> cols). Cleared whenever the column shape changes.
     */
    private volatile Map<FieldKey, Set<FieldKey>> _referencedColumns;

    private boolean _initialColumnsAreAdded = false;

    protected boolean initialColumnsAreAdded()
    {
        return _initialColumnsAreAdded;
    }

    // Every method that interacts directly with _columnMap should call this first
    private void ensureInitialColumnsAreAdded()
    {
        if (!_initialColumnsAreAdded)
        {
            _initialColumnsAreAdded = true;
            initializeColumns();
        }
    }

    // Initializing the column list can be expensive for certain TableInfos (e.g., PivotTableInfo). Adding all columns
    // in an override of this method (instead of the constructor) allows the TableInfo to avoid that expensive operation
    // in cases where the column list isn't needed (e.g., schema browser tree, query dependencies, linked schema
    // drop-down list, etc.).
    protected void initializeColumns()
    {
    }

    public void addWarning(QueryParseException warning)
    {
        _warnings.add(warning);
    }

    @Override
    public Collection<QueryParseException> getWarnings()
    {
        return _warnings;
    }

    @NotNull
    @Override
    public List<ColumnInfo> getPkColumns()
    {
        List<ColumnInfo> ret = new ArrayList<>();
        for (ColumnInfo column : getColumns())
        {
            if (column.isKeyField())
            {
                ret.add(column);
            }
        }
        return Collections.unmodifiableList(ret);
    }

    @Override
    public boolean hasContainerColumn()
    {
        return true;
    }

    @NotNull
    @Override
    public List<IndexDefinition> getUniqueIndices()
    {
        return List.of();
    }

    @NotNull
    @Override
    public List<IndexDefinition> getAllIndices()
    {
        return List.of();
    }

    @NotNull
    @Override
    public List<ColumnInfo> getAlternateKeyColumns()
    {
        List<ColumnInfo> pkCols = getPkColumns();
        for (IndexDefinition def : getUniqueIndices())
        {
            if (def.indexType() == IndexType.Primary)
                continue;

            return def.columns();
        }

        return pkCols;
    }

    public AbstractTableInfo(DbSchema schema, String name)
    {
        _schema = schema;
        _columnMap = constructColumnMap(); // This is just an empty map, not populating any columns yet
        setName(name);
        addTriggerFactory(new ScriptTriggerFactory());
        MemTracker.getInstance().put(this);
    }

    @NotNull
    @Override
    public AuditBehaviorType getDefaultAuditBehavior()
    {
        return _auditBehaviorType;
    }

    public void afterConstruct()
    {
        checkLocked();

        ContainerContext cc = getContainerContext();
        if (null != cc)
        {
            for (ColumnInfo c : getColumns())
            {
                StringExpression url = c.getURL();
                if (url instanceof DetailsURL && url != LINK_DISABLER)
                    ((DetailsURL)url).setContainerContext(cc, false);
            }
            if (_detailsURL != null && _detailsURL != LINK_DISABLER)
            {
                _detailsURL.setContainerContext(cc, false);
            }
            if (_updateURL != null && _updateURL != LINK_DISABLER)
            {
                _updateURL.setContainerContext(cc, false);
            }
        }

        for (var c : getMutableColumns())
            c.afterConstruct();

        if (null != getUserSchema())
        {
            QueryService qs = QueryService.get();
            for (var c : getMutableColumns())
            {
                transformColumn(c, qs.findColumnInfoTransformer(c.getConceptURI()));
            }
        }
    }

    protected Map<String, ColumnInfo> constructColumnMap()
    {
        if (isCaseSensitive())
        {
            return new LinkedHashMap<>();
        }
        return new CaseInsensitiveMapWrapper<>(new LinkedHashMap<>());
    }

    // BUGBUG: This is suspect -- all other parts of LabKey expect column names to be case-insensitive including FieldKeys
    protected boolean isCaseSensitive()
    {
        return false;
    }

    @Override
    public DbSchema getSchema()
    {
        return _schema;
    }

    @Override
    public SqlDialect getSqlDialect()
    {
        return getSchema().getSqlDialect();
    }

    @Override
    public List<String> getPkColumnNames()
    {
        List<String> ret = new ArrayList<>();
        for (ColumnInfo col : getPkColumns())
        {
            ret.add(col.getName());
        }
        return Collections.unmodifiableList(ret);
    }

    @Override
    public ColumnInfo getVersionColumn()
    {
        return null;
    }

    @Override
    public String getVersionColumnName()
    {
        return null;
    }

    @Override
    public DatabaseTableType getTableType()
    {
        return DatabaseTableType.NOT_IN_DB;
    }

    @NotNull
    @Override
    public SQLFragment getFromSQL(String alias)
    {
        SQLFragment sqlName = getSQLName();
        if (null != sqlName)
            return new SQLFragment().append(sqlName).unsafeAppend(" ").appendIdentifier(alias);
        else
            return new SQLFragment().unsafeAppend("(").append(getFromSQL()).unsafeAppend(") ").appendIdentifier(alias);
    }

    // Clear the cached resolved/referenced columns so we regenerate them when the shape of the table changes
    private void clearColumnReferences()
    {
        _resolvedColumns.clear();
        _referencedColumns = null;
    }

    /** When a table a) overrides (String alias, Set<FieldKey> cols) b) has CalculatedColumns we need to make sure that
     * we include the dependent columns in the Set<>.
     */
    protected Set<FieldKey> expandColumns(Set<FieldKey> columns)
    {
        if (null == columns || columns.isEmpty())
            return columns;

        var referenced = getReferencedColumns();
        if (referenced.isEmpty())
            return columns;

        // We're not recursively expanding. However, if expressions can reference each other, we'll have to.
        HashSet<FieldKey> expanded = new HashSet<>();
        for (var fk : columns)
        {
            expanded.add(fk);
            Set<FieldKey> refs = referenced.get(fk);
            if (null != refs)
                expanded.addAll(refs);
        }

        return expanded;
    }

    private Map<FieldKey, Set<FieldKey>> getReferencedColumns()
    {
        if (_referencedColumns == null)
        {
            var built = new HashMap<FieldKey, Set<FieldKey>>();
            for (var col : getColumns())
            {
                var deps = col.getReferencedFieldKeys();
                if (!deps.isEmpty())
                    built.put(col.getFieldKey(), deps);
            }

            _referencedColumns = built.isEmpty() ? Map.of() : Collections.unmodifiableMap(built);
        }

        return _referencedColumns;
    }

    @Override
    public final SQLFragment getFromSQL(String alias, Set<FieldKey> cols)
    {
        return getFromSQLExpanded(alias, expandColumns(cols));
    }

    protected SQLFragment getFromSQLExpanded(String alias, Set<FieldKey> cols)
    {
        return getFromSQL(alias);
    }

    // don't have to implement if you override getFromSql(String alias)
    abstract protected SQLFragment getFromSQL();

    @Override
    public @NotNull NamedObjectList getSelectList(@Nullable String columnName, List<FilterType> filters, Integer maxRows, @Nullable String titleColumn)
    {
        ColumnInfo titleColumnInfo = null;
        if (titleColumn != null)
        {
            titleColumnInfo = getColumn(titleColumn);
        }

        // The single-PK default ignores the filters
        return getSelectList(getSelectListKeyColumn(columnName), columnName == null ? Collections.emptyList() : filters, maxRows, titleColumnInfo);
    }

    /** Select list entries for just these keys, unsorted; keys that don't convert to the key column's type are skipped */
    public @NotNull NamedObjectList getSelectList(@Nullable String columnName, @Nullable String titleColumn, @NotNull Collection<?> keys)
    {
        ColumnInfo keyColumn = getSelectListKeyColumn(columnName);
        ColumnInfo title = getSelectListTitleColumn(titleColumn != null ? getColumn(titleColumn) : null);
        if (keyColumn == null || title == null)
            return new NamedObjectList();

        Set<Object> converted = new HashSet<>();
        for (Object key : keys)
        {
            try
            {
                converted.add(keyColumn.getJdbcType().convert(key));
            }
            catch (ConversionException ignored)
            {
            }
        }
        if (converted.isEmpty())
            return new NamedObjectList();

        return selectList(keyColumn, title, new SimpleFilter(keyColumn.getFieldKey(), converted, CompareType.IN), null, MAX_SELECT_LIST);
    }

    private @Nullable ColumnInfo getSelectListKeyColumn(@Nullable String columnName)
    {
        if (columnName != null)
            return getColumn(columnName);
        List<ColumnInfo> pkColumns = getPkColumns();
        return pkColumns.size() == 1 ? pkColumns.getFirst() : null;
    }

    private @Nullable ColumnInfo getSelectListTitleColumn(@Nullable ColumnInfo titleColumnInfo)
    {
        return titleColumnInfo != null ? titleColumnInfo : getColumn(getTitleColumn());
    }

    private @NotNull NamedObjectList getSelectList(ColumnInfo firstColumn, List<FilterType> filters, Integer maxRows, ColumnInfo titleColumnInfo)
    {
        if (firstColumn == null)
            return new NamedObjectList();
        ColumnInfo titleColumn = getSelectListTitleColumn(titleColumnInfo);
        if (titleColumn == null)
            return new NamedObjectList();

        SimpleFilter filter = null;
        try
        {
            filter = SimpleFilter.fromXml(filters.toArray(new FilterType[0]));
        }
        catch (Exception e)
        {
            LOG.warn("Filtered lookup failed for column: {}", firstColumn.getName(), e);
        }
        Sort sort = new Sort();
        sort.insertSortColumn(titleColumn.getFieldKey(), titleColumn.getSortDirection());

        // If no maxRows is specified, use the default MAX_SELECT_LIST
        return selectList(firstColumn, titleColumn, filter, sort, maxRows != null ? maxRows : MAX_SELECT_LIST);
    }

    private @NotNull NamedObjectList selectList(ColumnInfo firstColumn, ColumnInfo titleColumn, @Nullable SimpleFilter filter, @Nullable Sort sort, int maxRows)
    {
        final NamedObjectList ret = new NamedObjectList();
        List<ColumnInfo> cols = firstColumn.equals(titleColumn) ? List.of(firstColumn) : List.of(firstColumn, titleColumn);
        final int titleIndex = cols.size();

        TableSelector ts = new TableSelector(this, cols, filter, sort).setMaxRows(maxRows);
        try (TableResultSet rs = ts.getResultSet(true))
        {
            if (rs.isComplete())
            {
                while (rs.next())
                {
                    ret.put(new SimpleNamedObject(rs.getString(1), rs.getString(titleIndex)));
                }
            }
            else
            {
                // too many rows to render a <select> option list
                return NamedObjectList.INCOMPLETE;
            }
        }
        catch (SQLException e)
        {
            throw new RuntimeSQLException(e);
        }

        return ret;
    }

    @Override
    public List<ColumnInfo> getUserEditableColumns()
    {
        List<ColumnInfo> ret = new ArrayList<>();
        for (ColumnInfo col : getColumns())
        {
            if (col.isUserEditable())
            {
                ret.add(col);
            }
        }
        return Collections.unmodifiableList(ret);
    }

    @Override
    public List<ColumnInfo> getColumns(String colNames)
    {
        String[] colNameArray = colNames.split(",");
        return getColumns(colNameArray);
    }

    @Override
    public List<ColumnInfo> getColumns(String... colNameArray)
    {
        List<ColumnInfo> ret = new ArrayList<>(colNameArray.length);
        for (String name : colNameArray)
        {
            ColumnInfo col = getColumn(name.trim());
            if (col != null)
                ret.add(col);
        }
        return Collections.unmodifiableList(ret);
    }

    @Override
    public boolean hasDefaultTitleColumn()
    {
        return _hasDefaultTitleColumn;
    }

    @Override
    public String getTitleColumn()
    {
        if (null == _titleColumn)
        {
            for (ColumnInfo column : getColumns())
            {
                if (column.isStringType() && !SqlDialect.isGUIDType(column.getSqlTypeName()))
                {
                    _titleColumn = column.getName();
                    break;
                }
            }
            if (null == _titleColumn && !getColumns().isEmpty())
                _titleColumn = getColumns().getFirst().getName();
        }

        return _titleColumn;
    }

    public void setTitleColumn(String titleColumn)
    {
        checkLocked();
        setTitleColumn(titleColumn, null == titleColumn);
    }

    // Passing in defaultTitleColumn helps with export & serialization
    public void setTitleColumn(String titleColumn, boolean defaultTitleColumn)
    {
        checkLocked();
        _titleColumn = titleColumn;
        _hasDefaultTitleColumn = defaultTitleColumn;
    }

    @Override
    public void setAllowCalculatedColumns(boolean allowCalculatedColumns)
    {
        _allowCalculatedColumns = allowCalculatedColumns;
    }

    /**
     * @param resolveIfNeeded false if only the already-added columns should be checked, and resolveColumn() should
     *                        not be called. Useful because some implementations may have expensive checks they
     *                        perform in resolveColumn() for backwards compatibility
     */
    @Nullable
    public ColumnInfo getColumn(@NotNull String name, boolean resolveIfNeeded)
    {
        ensureInitialColumnsAreAdded();
        ColumnInfo ret = _columnMap.get(name);
        if (ret != null)
            return ret;
        if (_resolvedColumns.containsKey(name))
            ret = _resolvedColumns.get(name);
        else
        {
            if (resolveIfNeeded)
            {
                ret = resolveColumn(name);
                // Remember both hits and misses and reuse the same ColumnInfo if requested again
                _resolvedColumns.put(name, ret);
            }
        }
        return ret;
    }

    @Override
    public ColumnInfo getColumn(@NotNull String name)
    {
        return getColumn(name, true);
    }

    /** @return null or BaseColumnInfo, will throw if column exists and is locked */
    @Nullable
    public MutableColumnInfo getMutableColumn(@NotNull String colName)
    {
        return getMutableColumn(colName, true);
    }

    /** @return a BaseColumnInfo, will throw if column doesn't exist or exists and is locked */
    @NotNull
    public MutableColumnInfo getMutableColumnOrThrow(@NotNull String colName)
    {
        MutableColumnInfo result = getMutableColumn(colName, true);
        if (result == null)
        {
            UserSchema schema = getUserSchema();
            throw new IllegalArgumentException("Could not find column '" + colName + "' in " + (schema == null ? "" : (schema.getName() + ".")) + getName() + (schema == null ? "" : (" in " + schema.getContainer().getPath())));
        }
        return result;
    }

    /** @return a BaseColumnInfo, will throw if column doesn't exist or exists and is locked */
    @NotNull
    public MutableColumnInfo getMutableColumnOrThrow(@NotNull FieldKey fieldKey)
    {
        MutableColumnInfo result = getMutableColumn(fieldKey);
        if (result == null)
        {
            UserSchema schema = getUserSchema();
            throw new IllegalArgumentException("Could not find column '" + fieldKey + "' in " + (schema == null ? "" : (schema.getName() + ".")) + getName() + (schema == null ? "" : (" in " + schema.getContainer().getPath())));
        }
        return result;
    }

    /**
     * @param resolveIfNeeded false if only the already-added columns should be checked, and resolveColumn() should
     *                        not be called. Useful because some implementations may have expensive checks they
     *                        perform in resolveColumn() for backwards compatibility
     */
    @Nullable
    public MutableColumnInfo getMutableColumn(@NotNull String colName, boolean resolveIfNeeded)
    {
        checkLocked();
        ColumnInfo col = getColumn(colName, resolveIfNeeded);
        if (null == col)
            return null;
        // all columns extend BaseColumnInfo for now
        ColumnInfo.checkIsMutable(col);
        return (MutableColumnInfo) col;
    }

    @Override
    public ColumnInfo getColumn(@NotNull FieldKey name)
    {
        if (null != name.getParent())
            return null;
        return getColumn(name.getName());
    }

    /* returns null or MutableColumnInfo, will throw if column exists and is locked */
    @Nullable
    public MutableColumnInfo getMutableColumn(@NotNull FieldKey name)
    {
        checkLocked();
        ColumnInfo col = getColumn(name);
        if (null == col)
            return null;
        // all columns extend BaseColumnInfo for now
        ColumnInfo.checkIsMutable(col);
        return (MutableColumnInfo) col;
    }


    /**
     * If a column wasn't found in the standard column list, give the table a final chance to locate it.
     * Useful for preserving backwards compatibility with saved queries when a column is renamed.
     */
    protected ColumnInfo resolveColumn(String name)
    {
        for (ColumnInfo col : getColumns())
        {
            if (null != col)        // #19358
            {
                // Keep backwards compatible with historic value
                String propName = PageConfig.makeIdFromName(col.getName());
                if (null != propName && propName.equalsIgnoreCase(name))
                    return col;
            }
        }
        return null;
    }

    @NotNull
    @Override
    public List<ColumnInfo> getColumns()
    {
        ensureInitialColumnsAreAdded();
        return List.copyOf(_columnMap.values());
    }

    @NotNull
    public List<MutableColumnInfo> getMutableColumns()
    {
        checkLocked();
        ensureInitialColumnsAreAdded();
        return _columnMap.values().stream()
            .map(c -> (MutableColumnInfo)c)
            .peek(MutableColumnInfo::checkLocked)
            .collect(Collectors.toList());
    }

    @Override
    public Set<String> getColumnNameSet()
    {
        ensureInitialColumnsAreAdded();
        // Make the set case-insensitive
        return Collections.unmodifiableSet(new CaseInsensitiveTreeSet(_columnMap.keySet()));
    }

    @Override
    public String getName()
    {
        return _name;
    }

    @Override
    public String getTitle()
    {
        return _title == null ? _name : _title;
    }

    @Override
    public String getTitleField()
    {
        return _title;
    }

    @Override
    public String getDescription()
    {
        return _description;
    }

    public void setDescription(String description)
    {
        checkLocked();
        _description = description;
    }

    public boolean removeColumn(ColumnInfo column)
    {
        checkLocked();
        ensureInitialColumnsAreAdded();

        boolean removed = _columnMap.remove(column.getName()) != null;
        if (removed)
            clearColumnReferences();

        return removed;
    }

    public MutableColumnInfo addColumn(MutableColumnInfo column)
    {
        checkLocked();
        ensureInitialColumnsAreAdded();
        if (_columnMap.containsKey(column.getName()))
        {
            String message = "Column " + column.getName() + " already exists for table " + getName() + ". Full set of existing columns: " + _columnMap.keySet();
            LOG.warn(message);
            // Treat this as non-fatal since blowing up on production servers can often lock out access to broad functionality
            assert false : message;
        }
        _columnMap.put(column.getName(), column);
        clearColumnReferences();
        assert !(column instanceof BaseColumnInfo) || ((BaseColumnInfo)column).lockName();

        return column;
    }

    /**
     * This method can be used to replace the implementation of a column during construction.
     * This is usually only done in TableInfo.afterConstruct() to modify the behavior of a column.
     * Because the ColumnInfo implementation can change in afterConstruct(), TableInfo implementations
     * should hold onto columnInfo references by FieldKey, and not by reference.
     */
    public ColumnInfo replaceColumn(ColumnInfo updated, ColumnInfo existing)
    {
        checkLocked();
        ensureInitialColumnsAreAdded();
        if (updated == existing)
            return updated;

        if (!_columnMap.containsKey(existing.getName()))
            throw new IllegalStateException("Column not found");
        if (!updated.getFieldKey().equals(existing.getFieldKey()))
            throw new IllegalStateException("Column must have the same name");

        _columnMap.put(updated.getName(), updated);
        clearColumnReferences();

        return updated;
    }

    protected ColumnInfo transformColumn(MutableColumnInfo existing, @Nullable ColumnInfoTransformer t)
    {
        checkLocked();
        existing.checkLocked();
        if (null == t)
            return existing;

        MutableColumnInfo updated = t.apply(existing);
        return replaceColumn(updated, existing);
    }

    public void addCounterDefinition(@NotNull CounterDefinition counterDef)
    {
        boolean valid = true;

        for (String columnName : counterDef.getPairedColumnNames())
        {
            ColumnInfo column = getColumn(columnName);
            if (column == null)
            {
                valid = false;
                LOG.warn("Error in counter definition '{}': paired column does not exist: {}", counterDef.getCounterName(), columnName);
            }
        }

        for (String columnName : counterDef.getAttachedColumnNames())
        {
            ColumnInfo column = getColumn(columnName);
            if (column == null)
            {
                valid = false;
                LOG.warn("Error in counter definition '{}': attached column does not exist: {}", counterDef.getCounterName(), columnName);
            }
            else if (!column.getJdbcType().isInteger())
            {
                valid = false;
                LOG.warn("Error in counter definition '{}': non-integer attached column: {}", counterDef.getCounterName(), columnName);
            }
        }

        if (valid)
            _counterDefinitionMap.put(counterDef.getCounterName(), counterDef);
    }

    public Collection<CounterDefinition> getCounterDefinitions()
    {
        return unmodifiableCollection(_counterDefinitionMap.values());
    }

    public void addMethod(String name, MethodInfo method, Set<FieldKey> fields)
    {
        checkLocked();
        if (_methodMap == null)
        {
            _methodMap = new CaseInsensitiveHashMap<>();
            _methodFieldKeys = new TreeSet<>();
        }
        _methodMap.put(name, method);
        if (null != fields)
            _methodFieldKeys.addAll(fields);
    }

    @Override
    public MethodInfo getMethod(String name)
    {
        if (_methodMap == null)
            return null;
        return _methodMap.get(name);
    }

    @Override
    public Set<FieldKey> getMethodRequiredFieldKeys()
    {
        return null == _methodFieldKeys ? Set.of() : _methodFieldKeys;
    }

    public void setName(String name)
    {
        checkLocked();
        _name = name;
    }

    public void setTitle(String title)
    {
        checkLocked();
        _title = title;
    }

    @Override
    public ActionURL getGridURL(Container container)
    {
        if (_gridURL == LINK_DISABLER)
        {
            return LINK_DISABLER_ACTION_URL;
        }
        if (_gridURL != null)
        {
            return _gridURL.copy(container).getActionURL();
        }
        return null;
    }

    @Override
    public ActionURL getInsertURL(Container container)
    {
        if (_insertURL == LINK_DISABLER)
        {
            return LINK_DISABLER_ACTION_URL;
        }
        if (_insertURL != null)
        {
            return _insertURL.copy(container).getActionURL();
        }
        return null;
    }

    @Override
    public ActionURL getImportDataURL(Container container)
    {
        if (_importURL == LINK_DISABLER)
        {
            return LINK_DISABLER_ACTION_URL;
        }
        if (_importURL != null)
        {
            return _importURL.copy(container).getActionURL();
        }
        return null;
    }

    @Override
    public ActionURL getDeleteURL(Container container)
    {
        if (_deleteURL == LINK_DISABLER)
        {
            return LINK_DISABLER_ACTION_URL;
        }
        if (_deleteURL != null)
        {
            return _deleteURL.copy(container).getActionURL();
        }
        return null;
    }

    @Override
    public StringExpression getUpdateURL(@Nullable Set<FieldKey> columns, Container container)
    {
        if (_updateURL == LINK_DISABLER)
            return LINK_DISABLER;

        if (_updateURL == null)
            return null;

        ContainerContext containerContext = getContainerContext();
        if (containerContext == null)
            containerContext = container;

        // Include the ContainerContext FieldKey if it hasn't already been included.
        if (columns != null && containerContext instanceof ContainerContext.FieldKeyContext fieldKeyContext)
        {
            Set<FieldKey> s = new HashSet<>(columns);
            s.add(fieldKeyContext.getFieldKey());
            columns = s;
        }

        if (columns == null || _updateURL.validateFieldKeys(columns))
            return _updateURL.copy(containerContext);

        return null;
    }

    @Override
    public StringExpression getDetailsURL(@Nullable Set<FieldKey> columns, Container container)
    {
        if (_detailsURL == AbstractTableInfo.LINK_DISABLER)
            return LINK_DISABLER;

        if (_detailsURL == null)
            return null;

        ContainerContext containerContext = getContainerContext();
        if (containerContext == null)
            containerContext = container;

        // Include the ContainerContext FieldKey if it hasn't already been included.
        if (columns != null && containerContext instanceof ContainerContext.FieldKeyContext fieldKeyContext)
        {
            Set<FieldKey> s = new HashSet<>(columns);
            s.add(fieldKeyContext.getFieldKey());
            columns = s;
        }

        if (columns == null || _detailsURL.validateFieldKeys(columns))
            return _detailsURL.copy(containerContext);

        return null;
    }

    @Override
    public boolean hasPermission(@NotNull UserPrincipal user, @NotNull Class<? extends Permission> perm)
    {
        SecurityLogger.log("AbstractTableInfo.hasPermission " + getName(), user, null, false);
        UserSchema s = getUserSchema();
        if (perm.equals(ReadPermission.class) && null != s)
            return s.canReadSchema() && s.getContainer().hasPermission(user, perm);
        return false;
    }

    public void setDetailsURL(DetailsURL detailsURL)
    {
        _detailsURL = detailsURL;
    }

    @Override
    public boolean hasDetailsURL()
    {
        return _detailsURL != null && _detailsURL != AbstractTableInfo.LINK_DISABLER;
    }

    public void setGridURL(DetailsURL gridURL)
    {
        checkLocked();
        _gridURL = gridURL;
    }

    public void setInsertURL(DetailsURL insertURL)
    {
        checkLocked();
        _insertURL = insertURL;
    }

    public void setImportURL(DetailsURL importURL)
    {
        checkLocked();
        _importURL = importURL;
    }

    public void setDeleteURL(DetailsURL deleteURL)
    {
        checkLocked();
        _deleteURL = deleteURL;
    }

    public void setUpdateURL(DetailsURL updateURL)
    {
        checkLocked();
        _updateURL = updateURL;
    }

    @Override
    public ButtonBarConfig getButtonBarConfig()
    {
        return _buttonBarConfig;
    }

    public void setButtonBarConfig(ButtonBarConfig buttonBarConfig)
    {
        checkLocked();
        _buttonBarConfig = buttonBarConfig;
    }

    @Override
    public AggregateRowConfig getAggregateRowConfig()
    {
        return _aggregateRowConfig;
    }

    public void setAggregateRowConfig(AggregateRowConfig config)
    {
        checkLocked();
        _aggregateRowConfig = config;
    }

    @Override
    public void setDefaultVisibleColumns(@Nullable Iterable<FieldKey> list)
    {
        checkLocked();
        _defaultVisibleColumns = list;
    }

    /** @return unmodifiable list of the columns that should be shown by default for this table */
    @Override
    public List<FieldKey> getDefaultVisibleColumns()
    {
        if (_defaultVisibleColumns instanceof List)
        {
            return Collections.unmodifiableList((List<FieldKey>) _defaultVisibleColumns);
        }
        if (_defaultVisibleColumns != null)
        {
            List<FieldKey> ret = new ArrayList<>();
            for (FieldKey key : _defaultVisibleColumns)
            {
                ret.add(key);
            }
            return Collections.unmodifiableList(ret);
        }
        return Collections.unmodifiableList(QueryService.get().getDefaultVisibleColumns(getColumns()));
    }

    @Override
    public Map<FieldKey, ColumnInfo> getExtendedColumns(boolean includeHidden)
    {
        List<ColumnInfo> columns = getColumns();
        LinkedHashMap<FieldKey, ColumnInfo> ret = new LinkedHashMap<>(columns.size());
        if (includeHidden)
        {
            for (ColumnInfo col : columns)
                ret.put(col.getFieldKey(), col);
        }

        // Include any extra columns named by the default visible set
        ret.putAll(QueryService.get().getColumns(this, getDefaultVisibleColumns()));

        return Collections.unmodifiableMap(ret);
    }

    public boolean safeAddColumn(MutableColumnInfo column)
    {
        checkLocked();
        if (getColumn(column.getName(), false) != null)
            return false;
        addColumn(column);
        return true;
    }


    public static ForeignKey makeForeignKey(QuerySchema fromSchema, ContainerFilter cf, ColumnType.Fk fk)
    {
        ForeignKey ret = null;

        String displayColumnName = null;
        boolean useRawFKValue = false;
        if (fk.isSetFkDisplayColumnName())
        {
            displayColumnName = fk.getFkDisplayColumnName().getStringValue();
            useRawFKValue = fk.getFkDisplayColumnName().getUseRawValue();
        }

        Container lookupContainer;
        if (fk.getFkDbSchema() != null)
        {
            Container effectiveTargetContainer;
            if (fk.getFkFolderPath() != null)
            {
                effectiveTargetContainer = ContainerManager.getForPath(fk.getFkFolderPath());
                if (effectiveTargetContainer == null || !effectiveTargetContainer.hasPermission(fromSchema.getUser(), ReadPermission.class))
                    return null;
                lookupContainer = effectiveTargetContainer;
            }
            else
            {
                effectiveTargetContainer = fromSchema.getContainer();
                lookupContainer = null;
            }
            if (!fromSchema.getSchemaName().equals(fk.getFkDbSchema()) || !effectiveTargetContainer.equals(fromSchema.getContainer()))
            {
                if (lookupContainer == null) {
                    cf = QueryService.get().getProductContainerFilterForLookups(fromSchema.getContainer(), fromSchema.getUser(), cf);
                }

                // Let the QueryForeignKey lazily create the schema on demand
                ret = QueryForeignKey.from(fromSchema, cf)
                        .schema(fk.getFkDbSchema(), effectiveTargetContainer)
                        .container(lookupContainer)
                        .to(fk.getFkTable(), fk.getFkColumnName(), displayColumnName)
                        .raw(useRawFKValue)
                        .build();
            }
        }
        else
        {
            lookupContainer = null;
        }

        if (ret == null)
        {
            if (lookupContainer == null) {
                cf = QueryService.get().getProductContainerFilterForLookups(fromSchema.getContainer(), fromSchema.getUser(), cf);
            }

            // We can reuse the same schema object
            ret = QueryForeignKey.from(fromSchema, cf)
                    .container(lookupContainer)
                    .to(fk.getFkTable(), fk.getFkColumnName(), displayColumnName)
                    .raw(useRawFKValue)
                    .build();
        }

        if (fk.isSetFkMultiValued())
        {
            String type = fk.getFkMultiValued();
            if (MultiValuedFkType.junction.name().equals(type))
                ret = new MultiValuedForeignKey(ret, fk.getFkJunctionLookup());
            else
                LOG.warn("Error in FK configuration for schema : \"{}\". The multi value FK type : \"{}\" is not supported.", fromSchema.getSchemaName(), type);
        }

        return ret;
    }


    public void initColumnFromXml(QuerySchema schema, BaseColumnInfo column, ColumnType xbColumn, Collection<QueryException> qpe)
    {
        column.checkLocked();
        column.loadFromXml(xbColumn, true);

        if (xbColumn.getFk() != null)
        {
            ColumnType.Fk columnFk = xbColumn.getFk();
            ForeignKey qfk = makeForeignKey(schema, getContainerFilter(), columnFk);
            if (qfk == null)
            {
                //noinspection ThrowableInstanceNeverThrown
                String msgColumnName =
                        (column.getParentTable()==null?"":(column.getParentTable().getName() + ".")) +
                        column.getName();
                qpe.add(new MetadataParseWarning("Schema " + xbColumn.getFk().getFkDbSchema() + " not found, in foreign key definition: " + msgColumnName));
                return;
            }

            try
            {
                Map<ForeignKey.FilterOperation, List<FilterType>> filterMap = parseXMLLookupFilters(columnFk.getFilters());
                qfk.setFilters(filterMap);
            }
            catch (ValidationException e)
            {
                throw new UnsupportedOperationException(e);
            }
            column.setFk(qfk);
        }
    }

    public static Map<ForeignKey.FilterOperation, List<FilterType>> parseXMLLookupFilters(ColumnType.Fk.Filters fkFilters) throws ValidationException
    {
        Map<ForeignKey.FilterOperation, List<FilterType>> filterMap = new HashMap<>();
        if (fkFilters != null)
        {
            for (FilterGroupType group : fkFilters.getFilterGroupArray())
            {
                List<FilterType> filters = new ArrayList<>(Arrays.asList(group.getFilterArray()));

                if (group.getOperation() != null)
                {
                    String[] operations = group.getOperation().split(",");
                    for (String operation : operations)
                    {
                        try
                        {
                            ForeignKey.FilterOperation filterOperation = ForeignKey.FilterOperation.valueOf(operation.trim());
                            if (filterMap.containsKey(filterOperation))
                                throw new ValidationException("Duplicate operations specified for the same FK filter: " + filterOperation);

                            filterMap.put(filterOperation, filters);
                        }
                        catch (IllegalArgumentException e)
                        {
                            throw new ValidationException(e.getMessage());
                        }
                    }
                }
                else
                {
                    if (filterMap.containsKey(ForeignKey.FilterOperation.insert))
                        throw new ValidationException("Duplicate operations specified for the same FK filter: " + ForeignKey.FilterOperation.insert);
                    filterMap.put(ForeignKey.FilterOperation.insert, filters);
                    if (filterMap.containsKey(ForeignKey.FilterOperation.update))
                        throw new ValidationException("Duplicate operations specified for the same FK filter: " + ForeignKey.FilterOperation.update);
                    filterMap.put(ForeignKey.FilterOperation.update, filters);
                }
            }
        }
        return filterMap;
    }

    public void loadFromXML(QuerySchema schema, @Nullable Collection<TableType> xmlTables, Collection<QueryException> errors)
    {
        checkLocked();

        if (xmlTables != null)
        {
            for (TableType xmlTable : xmlTables)
                loadFromXML(schema, xmlTable, errors);
        }
    }

    private void loadFromXML(QuerySchema schema, @Nullable TableType xmlTable, Collection<QueryException> errors)
    {
        loadAllButCustomizerFromXML(schema, xmlTable, errors);

        // This needs to happen AFTER all of the other XML-based config has been applied, so it should always
        // be at the end of this method
        if (xmlTable != null && xmlTable.isSetJavaCustomizer())
        {
            configureViaTableCustomizer(errors, xmlTable.getJavaCustomizer());
        }
    }

    /** Applies XML metadata for everything, except for invoking any Java TableInfo customizer */
    protected void loadAllButCustomizerFromXML(QuerySchema schema, @Nullable TableType xmlTable, Collection<QueryException> errors)
    {
        if (xmlTable == null)
            return;

        // At least one code path (UserSchema.getTable()) checks for warnings returned in the errors collection.  That seem like a lot of work to require for all callers.
        // I'll collect warnings separately here and add them directly to the TableInfo.getWarnings() collection.  The local collection just makes this easy to change.
        List<QueryParseException> warnings = new ArrayList<>();

        //See issue 18592
        if (!StringUtils.isEmpty(xmlTable.getTableName()))
        {
            if (xmlTable.getTableName().equalsIgnoreCase(getName()))
            {
                setName(xmlTable.getTableName());
            }
            else
            {
                LOG.debug("Query name in XML metadata in schema '{}' did not match expected. Was: [{}], expected: [{}] in container {}", schema.getSchemaName(), xmlTable.getTableName(), getName(), schema.getContainer().getPath());
            }
        }
        if (xmlTable.getTitleColumn() != null)
            setTitleColumn(xmlTable.getTitleColumn());
        if (xmlTable.getDescription() != null)
            setDescription(xmlTable.getDescription());
        if (xmlTable.getTableTitle() != null)
            setTitle(xmlTable.getTableTitle());

        if (xmlTable.isSetGridUrl())
            _gridURL = DetailsURL.fromXML(xmlTable.getGridUrl(), errors);

        if (xmlTable.isSetImportUrl())
            _importURL = DetailsURL.fromXML(xmlTable.getImportUrl(), errors);

        if (xmlTable.isSetInsertUrl())
        {
            _insertURL = DetailsURL.fromXML(xmlTable.getInsertUrl(), errors);
            _hasInsertURLOverride = true;
        }

        if (xmlTable.isSetUpdateUrl())
        {
            _updateURL = DetailsURL.fromXML(xmlTable.getUpdateUrl(), errors);
            _hasUpdateURLOverride = true;
        }

        if (xmlTable.isSetDeleteUrl())
        {
            _deleteURL = DetailsURL.fromXML(xmlTable.getDeleteUrl(), errors);
            _hasDeleteURLOverride = true;
        }
        
        if (xmlTable.isSetTableUrl())
            _detailsURL = DetailsURL.fromXML(xmlTable.getTableUrl(), errors);

        if (xmlTable.isSetCacheSize())
            _cacheSize = xmlTable.getCacheSize();

        if (xmlTable.getImportMessage() != null)
            setImportMessage(xmlTable.getImportMessage());

        if (xmlTable.getImportTemplates() != null)
            setImportTemplates(xmlTable.getImportTemplates().getTemplateArray());

        // Optimization - only check for wrapped columns based on the "real" set of columns, not columns that are
        // resolved by resolveColumn() for backwards compatibility
        Set<String> columnNames = getColumnNameSet();

        if (xmlTable.getColumns() != null)
        {
            List<ColumnType> wrappedColumns = new ArrayList<>();

            for (ColumnType xmlColumn : xmlTable.getColumns().getColumnArray())
            {
                // this shouldn't happen since columnName is required
                if (null == xmlColumn.getColumnName())
                    throw new ConfigurationException("Table schema has column with empty columnName attribute: ", xmlTable.getTableName());

                if (xmlColumn.isSetWrappedColumnName() && isNotBlank(xmlColumn.getWrappedColumnName()))
                {
                    wrappedColumns.add(xmlColumn);
                }
                else if (_allowCalculatedColumns && xmlColumn.isSetValueExpression() && isNotBlank(xmlColumn.getValueExpression()))
                {
                    /* SPEC decision: for now we're not doing calculated columns over query. */
                    wrappedColumns.add(xmlColumn);
                }
                else
                {
                    if (xmlColumn.getColumnName() != null && columnNames.contains(xmlColumn.getColumnName()))
                    {
                        var column = getMutableColumn(xmlColumn.getColumnName());

                        if (column != null)
                        {
                            try
                            {
                                initColumnFromXml(schema, (BaseColumnInfo)column, xmlColumn, errors);
                            }
                            catch (IllegalArgumentException e)
                            {
                                // XMLBeans throws various subclasses when values in XML are invalid, see issue 27168
                                String message = "Invalid XML metadata for column " + xmlColumn.getColumnName() + " on " + getPublicSchemaName() + "." + getName() + ", skipping the rest of its metadata";
                                LOG.warn(message, e);
                                warnings.add(new QueryParseWarning(message,null,0,0).setFieldName(xmlColumn.getColumnName()));
                            }
                        }
                    }
                }
            }

            Map<FieldKey,ColumnInfo> existingColumns = new HashMap<>();
            List<FieldKey> calculatedFieldKeys = new ArrayList<>();
            for (var col : _columnMap.values())
                existingColumns.put(col.getFieldKey(), col);

            for (ColumnType xmlColumn : wrappedColumns)
            {
                // expression column can't hide built-in column
                if (null != getMutableColumn(xmlColumn.getColumnName()))
                {
                    // Unfortunately we seem to double apply schema XML in some cases.  cf QueryDefinitionImpl.applyQueryMetadata()
                    // That means we can't warn about hiding columns, just silently ignore as before.
                    // warnings.add(new QueryParseWarning("Wrapped or calculated column '" + xmlColumn.getColumnName() + "' cannot hide an existing column.",null,0,0).setFieldName(xmlColumn.getColumnName()));
                    continue;
                }

                String sql = "";
                if (xmlColumn.isSetValueExpression() && isNotBlank(xmlColumn.getValueExpression()))
                {
                    sql = xmlColumn.getValueExpression();
                }
                else if (xmlColumn.isSetWrappedColumnName() && isNotBlank(xmlColumn.getWrappedColumnName()))
                {
                    sql = LabKeySql.quoteIdentifier(xmlColumn.getWrappedColumnName());
                }
                try
                {
                    var wrappedColumn = QueryService.get().createQueryExpressionColumn(this, FieldKey.fromParts(xmlColumn.getColumnName()), sql, xmlColumn);
                    QueryService.get().bindQueryExpressionColumn(wrappedColumn, existingColumns, true, null);
                    calculatedFieldKeys.add(wrappedColumn.getFieldKey());
                    addColumn(wrappedColumn);
                }
                catch (QueryParseException qpe)
                {
                    warnings.add(qpe.setFieldName(xmlColumn.getColumnName()));
                }
            }

            if (xmlTable.getUseColumnOrder())
                reorderColumnsByXML(xmlTable);
            else if (!calculatedFieldKeys.isEmpty())
                reorderColumnsForCalculatedFks(calculatedFieldKeys);
        }

        if (xmlTable.getButtonBarOptions() != null)
            _buttonBarConfig = new ButtonBarConfig(xmlTable.getButtonBarOptions());

        if (xmlTable.getAggregateRowOptions() != null && xmlTable.getAggregateRowOptions().getPosition() != null)
        {
            setAggregateRowConfig(xmlTable);
        }

        if (xmlTable.getAuditLogging() != null)
        {
            AuditType.Enum auditBehavior = xmlTable.getAuditLogging();
            try
            {
                AuditBehaviorType auditBehaviorType = AuditBehaviorType.valueOf(auditBehavior.toString());
                setAuditBehavior(auditBehaviorType);
            }
            catch (IllegalArgumentException ignore)
            {
                warnings.add(new QueryParseWarning("Invalid AuditLogging: " + auditBehavior,null,0,0));
            }
        }

        _warnings.addAll(warnings);
    }

    private void reorderColumnsByXML(TableType xmlTable)
    {
        // Reorder based on the sequence of columns in XML
        Map<String, ColumnInfo> originalColumns = constructColumnMap();
        assert initialColumnsAreAdded(); // getColumnNameSet() call above should have initialized the columns
        originalColumns.putAll(_columnMap);

        // Remove all the existing columns
        for (ColumnInfo columnInfo : originalColumns.values())
            removeColumn(columnInfo);

        for (ColumnType xmlColumn : xmlTable.getColumns().getColumnArray())
        {
            // Iterate through the ones in the XML and add them in the right order
            BaseColumnInfo column = (BaseColumnInfo)originalColumns.remove(xmlColumn.getColumnName());
            if (column != null)
                addColumn(column);
        }

        // Read the rest of the columns that weren't in the XML. It's backed by a LinkedHashMap, so they'll
        // be in the same order they were in originally
        for (ColumnInfo column : originalColumns.values())
            addColumn((BaseColumnInfo) column);
    }

    private void reorderColumnsForCalculatedFks(List<FieldKey> calculatedFieldKeys)
    {
        Map<String, ColumnInfo> originalColumns = constructColumnMap();
        assert initialColumnsAreAdded(); // getColumnNameSet() call above should have initialized the columns
        originalColumns.putAll(_columnMap);

        // Remove all the existing columns
        for (ColumnInfo columnInfo : originalColumns.values())
            removeColumn(columnInfo);

        // Issue 51136: insert calculated columns to match their index within defaultVisibleColumns (so that calc fields are closer to domain custom fields)
        if (!getDefaultVisibleColumns().isEmpty())
        {
            // find the index of the first calculated column
            int index = 0;
            for (FieldKey defaultVisibleColumn : getDefaultVisibleColumns())
            {
                if (calculatedFieldKeys.contains(defaultVisibleColumn))
                    break;
                index++;
            }
            // add all columns up until the first calculated column
            if (index > 0)
            {
                for (ColumnInfo column : originalColumns.values())
                {
                    addColumn((BaseColumnInfo) column);
                    if (column.getFieldKey().equals(getDefaultVisibleColumns().get(index - 1)))
                        break;
                }
            }
            // add the calculated columns in the order they were defined
            for (FieldKey calculatedFieldKey : calculatedFieldKeys)
            {
                ColumnInfo column = originalColumns.get(calculatedFieldKey.toString());
                if (column != null && !_columnMap.containsKey(column.getName()))
                    addColumn((BaseColumnInfo) column);
            }
        }

        // Read the rest of the columns that weren't added back yet. It's backed by a LinkedHashMap, so they'll
        // be in the same order they were in originally
        for (ColumnInfo column : originalColumns.values())
            if (!_columnMap.containsKey(column.getName()))
                addColumn((BaseColumnInfo) column);
    }

    protected void configureViaTableCustomizer(Collection<QueryException> errors, TableCustomizerType xmlCustomizer)
    {
        String className = xmlCustomizer.getClass1();
        if (className == null)
        {
            // For backwards compatibility with <13.2, check the text contents.
            try (XmlCursor cur = xmlCustomizer.newCursor())
            {
                XmlCursor.TokenType tok = cur.toFirstContentToken();
                if (tok == XmlCursor.TokenType.TEXT)
                {
                    className = cur.getTextValue();
                    LOG.warn("Query XML for {}.{} uses deprecated <javaCustomizer>className</javaCustomizer> format.  Please convert this to <javaCustomizer class=\"className\"/>.", getPublicSchemaName(), getPublicName());
                }
            }
        }

        if (className == null)
            return;

        className = className.trim();
        if (className.isEmpty())
            return;

        try
        {
            Class<?> c = Class.forName(className);
            if (!(TableCustomizer.class.isAssignableFrom(c)))
            {
                addAndLogError(errors, "Class " + c.getName() + " is not an implementation of " + TableCustomizer.class.getName() + " to configure table " + this, null);
            }
            else
            {
                Class<TableCustomizer> customizerClass = (Class<TableCustomizer>)c;

                MultiValuedMap<String, String> props = null;
                try
                {
                    if (xmlCustomizer.isSetProperties())
                    {
                        props = new ArrayListValuedHashMap<>();

                        for (PropertiesType.Property prop : xmlCustomizer.getProperties().getPropertyArray())
                        {
                            props.put(prop.getName(), prop.getStringValue());
                        }
                    }
                }
                catch (Exception e)
                {
                    addAndLogError(errors, "Unable to parse <properties> for javaCustomizer to configure table " + this, e);
                }

                try
                {
                    TableCustomizer customizer;
                    try
                    {
                        Constructor<TableCustomizer> cs = customizerClass.getConstructor(MultiValuedMap.class);
                        customizer = cs.newInstance(props == null ? new ArrayListValuedHashMap<>() : props);
                    }
                    catch (NoSuchMethodException e)
                    {
                        if (props != null)
                        {
                            addAndLogError(errors, "Table uses java customizer of class " + className + " and supplies properties in XML, but this class does not have a constructor that accepts a MultiValuedMap: " + this, e);
                        }

                        customizer = customizerClass.newInstance();
                    }

                    customizer.customize(this);
                }
                catch (InstantiationException | IllegalAccessException | InvocationTargetException e)
                {
                    addAndLogError(errors, "Unable to create instance of class '" + className + "'" + " to configure table " + this, e);
                }
            }
        }
        catch (ClassNotFoundException e)
        {
            addAndLogError(errors, "Unable to load class '" + className + "'" + " to configure table " + this, e);
        }
    }

    private static void addAndLogError(Collection<QueryException> errors, String message, @Nullable Exception e)
    {
        if (e != null)
        {
            QueryException ex;
            if (e instanceof QueryException qe)
                ex = qe;
            else if (e.getCause() instanceof QueryException qe)
                ex = qe;
            else
                ex = new QueryException(message, e);
            errors.add(ex);
            LOG.warn("{}{}", message, e.getMessage() == null ? "" : " " + e.getMessage());
        }
        else
        {
            LOG.warn(message);
        }
    }

    private void setAggregateRowConfig(TableType xmlTable)
    {
        checkLocked();
        _aggregateRowConfig = new AggregateRowConfig(false, false);

        PositionTypeEnum.Enum position = xmlTable.getAggregateRowOptions().getPosition();
        if (position.equals(PositionTypeEnum.BOTH) || position.equals(PositionTypeEnum.TOP))
        {
            _aggregateRowConfig.setAggregateRowFirst(true);
        }
        if (position.equals(PositionTypeEnum.BOTH) || position.equals(PositionTypeEnum.BOTTOM))
        {
            _aggregateRowConfig.setAggregateRowLast(true);
        }
    }

    /**
     * Returns true by default. Override if your derived class is not accessible through Query
     * @return Whether this table is public (i.e., accessible via Query)
     */
    @Override
    public boolean isPublic()
    {
        //by default, all subclasses are public (i.e., accessible through Query)
        //override to change this
        return getPublicName() != null && getPublicSchemaName() != null;
    }

    @Override
    public String getPublicName()
    {
        return getName();
    }

    /** @return a SchemaKey encoded name for this schema. */
    @Override
    public String getPublicSchemaName()
    {
        // Prefer the UserSchema's name.  Assume the DbSchema name doesn't need encoding
        UserSchema schema = getUserSchema();
        return schema != null ? schema.getSchemaName() : getSchema().getName();
    }

    @Override
    public boolean needsContainerClauseAdded()
    {
        return true;
    }

    @Nullable
    @Override
    public ContainerFilter getContainerFilter()
    {
        return null;
    }

    @Override
    public boolean isMetadataOverrideable()
    {
        return true;
    }

    @Override
    public void overlayMetadata(String tableName, UserSchema schema, Collection<QueryException> errors)
    {
        checkLocked();
        if (isMetadataOverrideable())
        {
            Collection<TableType> metadata = QueryService.get().findMetadataOverride(schema, tableName, false, false, errors, null);
            overlayMetadata(metadata, schema, errors);
        }
    }

    @Override
    public void overlayMetadata(Collection<TableType> metadata, UserSchema schema, Collection<QueryException> errors)
    {
        checkLocked();
        if (isMetadataOverrideable())
        {
            loadFromXML(schema, metadata, errors);
        }
    }

    @Override
    public @Nullable DatabaseIdentifier getMetaDataIdentifier()
    {
        return null;
    }

    @Override
    public ColumnInfo getLookupColumn(ColumnInfo parent, String name)
    {
        ForeignKey fk = parent.getFk();
        if (fk == null)
            return null;
        return fk.createLookupColumn(parent, name);
    }

    @Override
    public int getCacheSize()
    {
        return _cacheSize;
    }

    @Nullable
    @Override
    public Domain getDomain()
    {
        return null;
    }

    @Nullable
    @Override
    public Domain getDomain(boolean forUpdate)
    {
        return getDomain();
    }

    @Nullable
    @Override
    public DomainKind<?> getDomainKind()
    {
        Domain domain = getDomain();
        if (domain != null)
            return domain.getDomainKind();
        return null;
    }

    @Nullable
    @Override
    public QueryUpdateService getUpdateService()
    {
        // UNDONE: consider allowing all query tables to be updated via update service
        //if (getTableType() == TableInfo.TABLE_TYPE_TABLE)
        //    return new DefaultQueryUpdateService(this);
        return null;
    }

    @Override @NotNull
    public Collection<QueryService.ParameterDecl> getNamedParameters()
    {
        return Collections.emptyList();
    }

    @Override
    public ContainerContext getContainerContext()
    {
        FieldKey fieldKey = getContainerFieldKey();
        if (fieldKey != null)
            return new ContainerContext.FieldKeyContext(fieldKey);

        return null;
    }

    /**
     * Return the FieldKey of the Container column for this table.
     * If the value is non-null then getContainerContext() will
     * return a FieldKeyContext using the container FieldKey.
     *
     * @return FieldKey of the Container column.
     */
    @Nullable
    @Override
    public FieldKey getContainerFieldKey()
    {
        ColumnInfo col = getColumn("container");
        if (col == null)
            col = getColumn("folder");

        if (col != null && col.getJdbcType() == JdbcType.GUID)
            return col.getFieldKey();

        return null;
    }

    private final Map<Class<? extends TriggerFactory>, TriggerFactory> _triggerFactories = new LinkedHashMap<>();

    public final void addTriggerFactory(TriggerFactory factory)
    {
        checkLocked();
        _triggerFactories.put(factory.getClass(), factory);
    }

    @Override
    public final boolean hasTriggers(@Nullable Container c)
    {
        return !getTriggers(c).isEmpty();
    }

    @Override
    public final boolean canStreamTriggers(Container c)
    {
        for (Trigger script : getTriggers(c))
        {
            if (script.canStream())
                return false;
        }

        return true;
    }

    @Override
    public @Nullable Set<String> getTriggerManagedColumns(@Nullable Container c, QueryUpdateService.InsertOption insertOption)
    {
        var triggers = getTriggers(c);
        if (triggers.isEmpty())
            return null;

        var columns = new CaseInsensitiveHashSet();
        for (var trigger : triggers)
        {
            // Trigger is disabled, do not modify the column set
            if (!trigger.isManagedColumnsEnabled())
                continue;

            var managedColumns = trigger.getManagedColumns();
            if (managedColumns == null)
                continue;

            if (insertOption.updateOnly)
                columns.addAll(managedColumns.update());
            else
                columns.addAll(managedColumns.insert());

            // A routed MERGE batch mixes insert and update rows
            if (insertOption.mergeRows && trigger.isMergeRoutedByExistingRecord())
                columns.addAll(managedColumns.update());
        }

        return columns.isEmpty() ? null : columns;
    }

    /** True when a MERGE into this table fires update hooks for rows that already exist. */
    public boolean isMergeRoutedByExistingRecord(@Nullable Container c)
    {
        return getTriggers(c).stream().anyMatch(Trigger::isMergeRoutedByExistingRecord);
    }

    private Collection<Trigger> _triggers = null;
    private Boolean _isTriggerManagedColumnsEnabled = null;

    @NotNull
    public final Collection<Trigger> getTriggers(@Nullable Container c)
    {
        if (_triggers == null)
        {
            _triggers = loadTriggers(c);
        }
        return _triggers;
    }

    private boolean isTriggerManagedColumnsEnabled()
    {
        if (_isTriggerManagedColumnsEnabled == null)
            _isTriggerManagedColumnsEnabled = QueryService.get().isTriggerManagedColumnsEnabled();
        return _isTriggerManagedColumnsEnabled;
    }

    @NotNull
    private final Collection<Trigger> loadTriggers(@Nullable Container c)
    {
        if (_triggerFactories.isEmpty())
            return Collections.emptyList();

        List<Trigger> scripts = new ArrayList<>(_triggerFactories.size());
        for (TriggerFactory factory : _triggerFactories.values())
        {
            scripts.addAll(factory.createTrigger(c, this, null));
        }

        if (LOG.isDebugEnabled() && !scripts.isEmpty())
        {
            LOG.debug("Trigger scripts for '{}', '{}': {}", getPublicSchemaName(), getName(), scripts.stream().map(Trigger::getName).collect(Collectors.joining(", ")));
        }

        return scripts;
    }

    @Override
    public final void resetTriggers(Container c)
    {
        _triggers = null;
    }

    @Override
    public final void fireBatchTrigger(Container c, User user, TriggerType type, @Nullable QueryUpdateService.InsertOption insertOption, boolean before, BatchValidationException batchErrors, Map<String, Object> extraContext)
            throws BatchValidationException
    {
        assert batchErrors != null;

        Collection<Trigger> triggers = getTriggers(c);

        for (Trigger script : triggers)
        {
            script.batchTrigger(this, c, user, type, before, batchErrors, extraContext);
            if (batchErrors.hasErrors())
                break;
        }

        if (batchErrors.hasErrors())
            throw batchErrors;
    }

    @Override
    public void fireRowTrigger(
        Container c,
        User user,
        TriggerType type,
        @Nullable QueryUpdateService.InsertOption insertOption,
        boolean before,
        int rowNumber,
        @Nullable Map<String, Object> newRow,
        @Nullable Map<String, Object> oldRow,
        Map<String, Object> extraContext,
        @Nullable Map<String, Object> existingRecord
    ) throws ValidationException
    {
        ValidationException errors = new ValidationException();
        errors.setSchemaName(getPublicSchemaName());
        errors.setQueryName(getName());
        errors.setRow(newRow);
        errors.setRowNumber(rowNumber);

        Collection<Trigger> triggers = getTriggers(c);
        Map<String, Object> storedRow = existingRecord == null || existingRecord.isEmpty() ? null : new CaseInsensitiveHashMap<>(existingRecord);

        // Wrap the row once before the loop
        DeltaTrackingMap<Object> trackedRow = null;
        Map<String, Object> newRowTracked = newRow;
        boolean manageColumns = before && insertOption != null && isTriggerManagedColumnsEnabled();

        if (newRow != null && manageColumns)
        {
            trackedRow = DeltaTrackingMap.wrap(newRow);
            newRowTracked = trackedRow;
        }

        for (Trigger script : triggers)
        {
            if (trackedRow != null)
                trackedRow.resetTracking();

            script.rowTrigger(this, c, user, type, insertOption, before, rowNumber, newRowTracked, oldRow, errors, extraContext, existingRecord);
            if (errors.hasErrors())
                break;

            // trackedRow should only be null when not manageColumns
            if (trackedRow != null && script.isManagedColumnsEnabled())
            {
                var managed = script.getManagedColumns();
                var managedCols = managed != null ? managed.getColumns(script.getRowEvent(type, insertOption, existingRecord)) : null;

                // Verify the trigger did not add or remove columns that are not managed
                if (trackedRow.hasStructuralChanges())
                {
                    var added = Sets.newCaseInsensitiveHashSet(trackedRow.getAddedKeys());
                    var removed = Sets.newCaseInsensitiveHashSet(trackedRow.getRemovedKeys());

                    if (managedCols != null)
                    {
                        added.removeAll(managedCols);
                        removed.removeAll(managedCols);
                        if (managed.ignored() != null)
                        {
                            added.removeAll(managed.ignored());
                            removed.removeAll(managed.ignored());
                        }
                    }

                    // Copying a stored value into the row, e.g. oldRow into a MERGE row, changes nothing the write would lose
                    if (storedRow != null)
                    {
                        DeltaTrackingMap<Object> row = trackedRow;
                        added.removeIf(col -> storedRow.containsKey(col) && ValueUtil.valuesEqual(storedRow.get(col), row.get(col)));
                    }

                    if (!added.isEmpty() || !removed.isEmpty())
                    {
                        var diffs = new ArrayList<String>();

                        if (!added.isEmpty())
                            diffs.add("add: " + added.stream().map(col -> "'" + col + "'").collect(Collectors.joining(", ")));
                        if (!removed.isEmpty())
                            diffs.add("remove: " + removed.stream().map(col -> "'" + col + "'").collect(Collectors.joining(", ")));

                        String message = "Trigger '" + script.getName() + "' attempted to " + String.join(", ", diffs) + ". Declare managed columns to include them in the column set.";
                        errors.addGlobalError(message);
                        break;
                    }
                }

                if (errors.hasErrors())
                    break;

                // Verify the trigger handles all managed columns
                if (managedCols != null)
                {
                    for (var col : managedCols)
                    {
                        if (!newRowTracked.containsKey(col))
                        {
                            // Not using errors.addFieldError() here as the managed column may not be visible
                            String message = "Trigger '" + script.getName() + "' declared the managed column '" + col + "' but did not set a value for it. Set null to clear or provide a value.";
                            errors.addGlobalError(message);
                            break;
                        }
                    }
                }
            }

            if (errors.hasErrors())
                break;
        }

        if (errors.hasErrors())
            throw errors;
    }

    public void checkLocked()
    {
        if (_locked)
            throw new IllegalStateException("TableInfo is locked: " + getName());
    }

    boolean _locked;

    @Override
    public void setLocked(boolean b)
    {
        if (_locked && !b)
            throw new IllegalStateException("Can't unlock table: " + getName());
        _locked = b;
        // set columns in the column list as locked, lookup columns created later are not locked
        for (ColumnInfo c : getColumns())
            if (c instanceof MutableColumnInfo)
                ((MutableColumnInfo)c).setLocked(b);
    }

    @Override
    public boolean isLocked()
    {
        return _locked;
    }

    @Override
    public boolean supportsAuditTracking()
    {
        return true;
    }

    @Override
    public void setAuditBehavior(AuditBehaviorType type)
    {
        checkLocked();
        _auditBehaviorType = type;
        _xmlAuditBehaviorType = type;
    }

    @Override
    public AuditBehaviorType getXmlAuditBehaviorType()
    {
        return _xmlAuditBehaviorType;
    }

    @Override
    public FieldKey getAuditRowPk()
    {
        if (_auditRowPk == null)
        {
            List<String> pks = getPkColumnNames();
            if (pks.size() == 1)
                _auditRowPk = FieldKey.fromParts(pks.getFirst());
            else if (getColumn(FieldKey.fromParts("EntityId")) != null)
                _auditRowPk = FieldKey.fromParts("EntityId");
            else if (getColumn(FieldKey.fromParts("RowId")) != null)
                _auditRowPk = FieldKey.fromParts("RowId");
        }
        return _auditRowPk;
    }

    @Override
    public boolean supportsContainerFilter()
    {
        return this instanceof ContainerFilterable;
    }

    @Override
    public boolean hasUnionTable()
    {
        return false;
    }

    @Override
    public String getImportMessage()
    {
        return _importMsg;
    }

    public void setImportMessage(String msg)
    {
        checkLocked();
        _importMsg = msg;
    }

    public static final String DOWNLOAD_TEMPLATE_LABEL = "Download Template";

    @Override
    public List<Pair<String, String>> getImportTemplates(ViewContext ctx)
    {
        List<Pair<String, String>> templates = new ArrayList<>();
        //NOTE: should this create a RenderContext from viewContext instead?
        //RenderContext rc = new RenderContext(ctx);
        Map<String, Container> renderCtx = Collections.singletonMap("container", ctx.getContainer());

        if (_importTemplates != null)
        {
            for (Pair<String, StringExpression> pair : _importTemplates)
            {
                if (pair.second instanceof DetailsURL detailsURL)
                    templates.add(Pair.of(pair.first, detailsURL.copy(ctx.getContainer()).getActionURL().toString()));
                else if (pair.second instanceof StringExpressionFactory.URLStringExpression expr)
                    templates.add(Pair.of(pair.first, expr.eval(renderCtx)));
            }
        }

        if (templates.isEmpty())
        {
            ActionURL url = Objects.requireNonNull(PageFlowUtil.urlProvider(QueryUrls.class)).urlCreateExcelTemplate(ctx.getContainer(), getPublicSchemaName(), getName());
            url.addParameter("headerType", ColumnHeaderType.ImportField.name());
            templates.add(Pair.of(DOWNLOAD_TEMPLATE_LABEL, url.toString()));
        }

        return templates;
    }

    @Override
    public List<Pair<String, String>> getValidatedImportTemplates(ViewContext ctx)
    {
        List<Pair<String, String>> templates = new ArrayList<>();
        List<Pair<String, String>> allTemplates = getImportTemplates(ctx);
        for (Pair<String, String> template : allTemplates)
        {
            if (template.second.toLowerCase().contains("exportexceltemplate"))
                templates.add(template);
            else
            {
                boolean fileExist = FileLinkDisplayColumn.filePathExist(template.second, ctx.getContainer(), ctx.getUser());
                templates.add(new Pair<>(template.first, template.second + (fileExist ? "" : UNAVAILABLE_FILE_SUFFIX)));
            }
        }
        return templates;
    }

    @Override
    public List<Pair<String, StringExpression>> getRawImportTemplates()
    {
        return _importTemplates;
    }

    public void setImportTemplates(ImportTemplateType[] templates)
    {
        checkLocked();
        List<Pair<String, StringExpression>> list = new ArrayList<>();
        for (ImportTemplateType t : templates)
        {
            StringExpression url = StringExpressionFactory.createURL(t.getUrl());
            list.add(Pair.of(t.getLabel() == null ? "Download Template" : t.getLabel(), url));
        }


        _importTemplates = list;
    }

    @Override
    public <R, P> R accept(SchemaTreeVisitor<R, P> visitor, SchemaTreeVisitor.Path path, P param)
    {
        return visitor.visitTable(this, path, param);
    }

    @Override
    public String toMemTrackerString()
    {
        return getClass().getName() + ": " + getSchema().getName() + "." + getName();
    }

    @Override
    public Set<ColumnInfo> getAllInvolvedColumns(Collection<ColumnInfo> selectColumns)
    {
        return new HashSet<>(selectColumns);
    }

    @Override
    public boolean hasInsertURLOverride()
    {
        return _hasInsertURLOverride;
    }

    @Override
    public boolean hasUpdateURLOverride()
    {
        return _hasUpdateURLOverride;
    }

    @Override
    public boolean hasDeleteURLOverride()
    {
        return _hasDeleteURLOverride;
    }

    public void addDisallowedInsertOption(QueryUpdateService.InsertOption option)
    {
        _disallowedInsertOptions.add(option);
    }

    public boolean setAllowedInsertOption(QueryUpdateService.InsertOption option)
    {
        return _disallowedInsertOptions.remove(option);
    }

    @Override
    public boolean supportsInsertOption(QueryUpdateService.InsertOption option)
    {
        return !_disallowedInsertOptions.contains(option);
    }

    private Map<FieldKey, SearchService.PROPERTY> searchIndexColumns = null;

    public void indexColumn(FieldKey column, SearchService.PROPERTY property)
    {
        if (searchIndexColumns == null)
            searchIndexColumns = new HashMap<>();
        searchIndexColumns.put(column, property);
    }

    public SearchService.PROPERTY getSearchIndexColumn(FieldKey column)
    {
        if (searchIndexColumns == null)
            return null;
        return searchIndexColumns.get(column);
    }

    @Override
    public boolean allowRobotsIndex()
    {
        return getUserSchema().allowRobotsIndex();
    }

    @NotNull
    private final Map<Enum, Object> _customTableConfigs = new HashMap<>();

    public void putCustomTableConfig(Enum key, Object value)
    {
        _customTableConfigs.put(key, value);
    }

    @NotNull
    public Map<Enum, Object> getCustomTableConfigs()
    {
        return _customTableConfigs;
    }

    @Nullable
    public Object getCustomTableConfig(Enum key)
    {
        return getCustomTableConfigs().get(key);
    }

    public boolean getCustomTableConfigBoolean(Enum key)
    {
        return Boolean.TRUE == getCustomTableConfig(key);
    }

    public static class TestCase extends Assert{
        @Test
        public void testEnum()
        {
            Assert.assertEquals(IndexType.Primary, IndexType.getForXmlIndexType(org.labkey.data.xml.IndexType.Type.PRIMARY));
            Assert.assertNotEquals(IndexType.Unique, IndexType.getForXmlIndexType(org.labkey.data.xml.IndexType.Type.PRIMARY));
        }
    }
}
