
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

package org.labkey.query;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.collections4.MultiValuedMap;
import org.apache.commons.collections4.SetValuedMap;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.xmlbeans.XmlError;
import org.apache.xmlbeans.XmlException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.assay.AssayService;
import org.labkey.api.audit.AbstractAuditHandler;
import org.labkey.api.audit.AuditHandler;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.audit.AuditTypeEvent;
import org.labkey.api.audit.DetailedAuditTypeEvent;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.collections.LabKeyCollectors;
import org.labkey.api.data.AuditConfigurable;
import org.labkey.api.data.BaseColumnInfo;
import org.labkey.api.data.ColumnHeaderType;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.ColumnRenderPropertiesImpl;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.ConvertHelper;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.DbSchemaType;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.DisplayColumn;
import org.labkey.api.data.Filter;
import org.labkey.api.data.ForeignKey;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.MethodInfo;
import org.labkey.api.data.MutableColumnInfo;
import org.labkey.api.data.PHI;
import org.labkey.api.data.Parameter;
import org.labkey.api.data.QueryLogging;
import org.labkey.api.data.RequestCancellation;
import org.labkey.api.data.Results;
import org.labkey.api.data.ResultsImpl;
import org.labkey.api.data.RuntimeSQLException;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.data.TransactionFilter;
import org.labkey.api.data.VirtualTable;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.property.DomainKind;
import org.labkey.api.exp.query.ExpTable;
import org.labkey.api.gwt.client.AuditBehaviorType;
import org.labkey.api.gwt.client.model.GWTPropertyDescriptor;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.module.ModuleResourceCache;
import org.labkey.api.module.ModuleResourceCacheHandler;
import org.labkey.api.module.ModuleResourceCaches;
import org.labkey.api.module.ResourceRootProvider;
import org.labkey.api.pipeline.PipelineJob;
import org.labkey.api.query.AliasManager;
import org.labkey.api.query.AliasedColumn;
import org.labkey.api.query.CustomView;
import org.labkey.api.query.CustomViewChangeListener;
import org.labkey.api.query.CustomViewInfo;
import org.labkey.api.query.DefaultSchema;
import org.labkey.api.query.DetailsURL;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.MetadataColumnJSON;
import org.labkey.api.query.MetadataUnavailableException;
import org.labkey.api.query.QueryAction;
import org.labkey.api.query.QueryChangeListener;
import org.labkey.api.query.QueryChangeListener.QueryPropertyChange;
import org.labkey.api.query.QueryDefinition;
import org.labkey.api.query.QueryException;
import org.labkey.api.query.QueryIconURLProvider;
import org.labkey.api.query.QueryParam;
import org.labkey.api.query.QueryParseException;
import org.labkey.api.query.QuerySchema;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.QueryView;
import org.labkey.api.query.SchemaKey;
import org.labkey.api.query.SimpleUserSchema;
import org.labkey.api.query.UserSchema;
import org.labkey.api.query.column.BuiltInColumnTypes;
import org.labkey.api.query.column.ColumnInfoTransformer;
import org.labkey.api.query.snapshot.QuerySnapshotDefinition;
import org.labkey.api.query.suggestions.FilterSuggestionProvider;
import org.labkey.api.resource.Resource;
import org.labkey.api.security.User;
import org.labkey.api.settings.AppProps;
import org.labkey.api.sql.LabKeySql;
import org.labkey.api.util.AbortedRequestException;
import org.labkey.api.util.CSRFUtil;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.ContainerContext;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.Path;
import org.labkey.api.util.ResultSetUtil;
import org.labkey.api.util.StringExpression;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.UniqueID;
import org.labkey.api.util.XmlBeansUtil;
import org.labkey.api.util.XmlValidationException;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.ViewContext;
import org.labkey.api.writer.VirtualFile;
import org.labkey.data.xml.ColumnType;
import org.labkey.data.xml.TableType;
import org.labkey.data.xml.TablesDocument;
import org.labkey.data.xml.TablesType;
import org.labkey.data.xml.externalSchema.TemplateSchemaDocument;
import org.labkey.data.xml.externalSchema.TemplateSchemaType;
import org.labkey.data.xml.queryCustomView.OperatorType;
import org.labkey.query.audit.QueryExportAuditProvider;
import org.labkey.query.audit.QueryUpdateAuditProvider;
import org.labkey.query.controllers.QueryController;
import org.labkey.query.data.SQLParameterException;
import org.labkey.query.olap.OlapSchemaDescriptor;
import org.labkey.query.olap.ServerManager;
import org.labkey.query.olap.rolap.RolapCubeDef;
import org.labkey.query.olap.rolap.RolapCubeDef.DimensionDef;
import org.labkey.query.persist.CstmView;
import org.labkey.query.persist.ExternalSchemaDef;
import org.labkey.query.persist.LinkedSchemaDef;
import org.labkey.query.persist.QueryDef;
import org.labkey.query.persist.QueryDefCache;
import org.labkey.query.persist.QueryManager;
import org.labkey.query.persist.QuerySnapshotDef;
import org.labkey.query.sql.CalculatedExpressionColumn;
import org.labkey.query.sql.Method;
import org.labkey.query.sql.QDot;
import org.labkey.query.sql.QExpr;
import org.labkey.query.sql.QField;
import org.labkey.query.sql.QIfDefined;
import org.labkey.query.sql.QInternalExpr;
import org.labkey.query.sql.QMethodCall;
import org.labkey.query.sql.QNode;
import org.labkey.query.sql.QQuery;
import org.labkey.query.sql.QRowStar;
import org.labkey.query.sql.QUnion;
import org.labkey.query.sql.Query;
import org.labkey.query.sql.QueryRelation;
import org.labkey.query.sql.QuerySelectView;
import org.labkey.query.sql.QueryTableInfo;
import org.labkey.query.sql.SqlBuilder;
import org.labkey.query.sql.SqlParser;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.mvc.Controller;

import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.lang.ref.WeakReference;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.labkey.api.dataiterator.SimpleTranslator.getContainerFileRootPath;
import static org.labkey.query.audit.QueryUpdateAuditProvider.QUERY_UPDATE_AUDIT_EVENT;


public class QueryServiceImpl implements QueryService
{
    private static final Logger LOG = LogManager.getLogger(QueryServiceImpl.class);
    private static final ResourceRootProvider QUERY_AND_ASSAY_PROVIDER = new ResourceRootProvider()
    {
        private final ResourceRootProvider ASSAY_QUERY = ResourceRootProvider.chain(ResourceRootProvider.getAssayProviders(Path.rootPath), ResourceRootProvider.QUERY);

        @Override
        public void fillResourceRoots(@NotNull Resource topRoot, @NotNull Collection<Resource> roots)
        {
            ResourceRootProvider.QUERY.fillResourceRoots(topRoot, roots);
            ASSAY_QUERY.fillResourceRoots(topRoot, roots);
        }
    };

    private static final ModuleResourceCache<MultiValuedMap<Path, ModuleQueryDef>> MODULE_QUERY_DEF_CACHE = ModuleResourceCaches.create("Module query definitions", new QueryDefResourceCacheHandler(), QUERY_AND_ASSAY_PROVIDER);
    private static final ModuleResourceCache<MultiValuedMap<Path, ModuleQueryMetadataDef>> MODULE_QUERY_METADATA_DEF_CACHE = ModuleResourceCaches.create("Module query meta data", new QueryMetaDataDefResourceCacheHandler(), QUERY_AND_ASSAY_PROVIDER);
    private static final ModuleResourceCache<MultiValuedMap<Path, ModuleCustomViewDef>> MODULE_CUSTOM_VIEW_CACHE = ModuleResourceCaches.create("Module custom view definitions", new CustomViewResourceCacheHandler(), QUERY_AND_ASSAY_PROVIDER);
    private final ConcurrentMap<Class<? extends Controller>, Pair<Module, String>> _schemaLinkActions = new ConcurrentHashMap<>();
    private QueryAnalysisService _queryAnalysisService;

    private final List<QueryIconURLProvider> _queryIconURLProviders = new CopyOnWriteArrayList<>();
    private final List<FilterSuggestionProvider> _filterSuggestionProviders = new CopyOnWriteArrayList<>();

    private final List<CompareType> COMPARE_TYPES = new CopyOnWriteArrayList<>(Arrays.asList(
            CompareType.EQUAL,
            CompareType.DATE_EQUAL,
            CompareType.NEQ,
            CompareType.DATE_NOT_EQUAL,
            CompareType.NEQ_OR_NULL,
            CompareType.GT,
            CompareType.DATE_GT,
            CompareType.LT,
            CompareType.DATE_LT,
            CompareType.GTE,
            CompareType.DATE_GTE,
            CompareType.LTE,
            CompareType.DATE_LTE,
            CompareType.STARTS_WITH,
            CompareType.DOES_NOT_START_WITH,
            CompareType.CONTAINS,
            CompareType.DOES_NOT_CONTAIN,
            CompareType.CONTAINS_ONE_OF,
            CompareType.CONTAINS_NONE_OF,
            CompareType.IN,
            CompareType.NOT_IN,
            CompareType.BETWEEN,
            CompareType.NOT_BETWEEN,
            CompareType.MEMBER_OF,
            CompareType.ISBLANK,
            CompareType.NONBLANK,
            CompareType.MV_INDICATOR,
            CompareType.NO_MV_INDICATOR,
            CompareType.ARRAY_IS_EMPTY,
            CompareType.ARRAY_IS_NOT_EMPTY,
            CompareType.ARRAY_CONTAINS_ALL,
            CompareType.ARRAY_CONTAINS_ANY,
            CompareType.ARRAY_CONTAINS_NONE,
            CompareType.ARRAY_MATCHES,
            CompareType.ARRAY_NOT_MATCHES,
            CompareType.Q,
            WHERE,
            INDESCENDANTSOF,
            INANCESTORSOF,
            NOTINDESCENDANTSOF,
            NOTINANCESTORSOF,
            COLUMN_IN,
            COLUMN_NOT_IN
    ));

    public static final CompareType WHERE = new CompareType("WHERE", "where", "WHERE", true /* dataValueRequired */, "sql", OperatorType.WHERE)
    {
        @Override
        public WhereClause createFilterClause(@NotNull FieldKey fieldKey, Object value)
        {
            return new WhereClause((String) value);
        }
    };

    public static final CompareType INDESCENDANTSOF = new CompareType("IN DESCENDANTS OF", "inexpdescendantsof", "IN_EXP_DESCENDANTS_OF", true /* dataValueRequired */, "sql", OperatorType.INEXPDESCENDANTSOF)
    {
        @Override
        public WhereClause createFilterClause(@NotNull FieldKey fieldKey, Object value)
        {
            return InLineageOfClause.create(false, fieldKey, (String) value, false);
        }
    };

    public static final CompareType INANCESTORSOF = new CompareType("IN ANCESTORS OF", "inexpancestorsof", "IN_EXP_ANCESTORS_OF", true /* dataValueRequired */, "sql", OperatorType.INEXPANCESTORSOF)
    {
        @Override
        public WhereClause createFilterClause(@NotNull FieldKey fieldKey, Object value)
        {
            return InLineageOfClause.create(true, fieldKey, (String) value, false);
        }
    };

    public static final CompareType NOTINDESCENDANTSOF = new CompareType("NOT IN DESCENDANTS OF", "notinexpdescendantsof", "NOT_IN_EXP_DESCENDANTS_OF", true /* dataValueRequired */, "sql", OperatorType.NOTINEXPDESCENDANTSOF)
    {
        @Override
        public WhereClause createFilterClause(@NotNull FieldKey fieldKey, Object value)
        {
            return InLineageOfClause.create(false, fieldKey, (String) value, true);
        }
    };

    public static final CompareType NOTINANCESTORSOF = new CompareType("NOT IN ANCESTORS OF", "notinexpancestorsof", "NOT_IN_EXP_ANCESTORS_OF", true /* dataValueRequired */, "sql", OperatorType.NOTINEXPANCESTORSOF)
    {
        @Override
        public WhereClause createFilterClause(@NotNull FieldKey fieldKey, Object value)
        {
            return InLineageOfClause.create(true, fieldKey, (String) value, true);
        }
    };

    private static SQLFragment getColumnInSql(@NotNull FieldKey fieldKey, Object value, User user, Container container, Map<FieldKey, ? extends ColumnInfo> columnMap, boolean negate)
    {
        if (user == null || container == null)
            throw new NotFoundException("Invalid context");

        ColumnInfo col = columnMap.get(fieldKey);
        assert null != col;

        final String sql = (String) value;
        UserSchema userSchema = col.getParentTable().getUserSchema();

        QueryDefinition qd = QueryService.get().createQueryDef(user, container, userSchema, GUID.makeGUID().replace("-", ""));
        //TODO qd.setContainerFilter();
        qd.setSql(sql);
        ArrayList<QueryException> qerrors = new ArrayList<>();
        TableInfo t = qd.getTable(userSchema, qerrors, true, true);
        if (t == null)
            throw new NotFoundException("Unable to find the specified table");

        SQLFragment fromSql = t.getFromSQL("_");

        return new SQLFragment()
            .unsafeAppend("(").appendIdentifier(col.getAlias())
            .unsafeAppend(")")
            .append(negate ? " NOT" : "")
            .unsafeAppend(" IN (")
            .unsafeAppend(" SELECT ")
            .append(t.getColumns().getFirst().getValueSql("_"))
            .unsafeAppend(" FROM ")
            .append(fromSql)
            .unsafeAppend(")");
    }

    /**
     * column in subselect: RowId IN (SELECT SampleId FROM assay.General.assay1.Data WHERE field1 < 5 AND field2 NOT NULL)
     * <code>
     *     Filter.create("RowId",  'SELECT SampleId FROM assay.General.assay1.Data WHERE field1 < 5 AND field2 NOT NULL', COLUMN_IN_FILTER_TYPE)
     * </code>
     */
    public static final CompareType COLUMN_IN = new CompareType("COLUMN IN", "columnin", "COLUMN_IN", true /* dataValueRequired */, "sql", null)
    {
        @Override
        public SimpleFilter.FilterClause createFilterClause(@NotNull FieldKey fieldKey, Object value, User user, Container container)
        {
            return new SimpleFilter.SQLClause(new SQLFragment(), fieldKey)
            {
                @Override
                public SQLFragment toSQLFragment(Map<FieldKey, ? extends ColumnInfo> columnMap, SqlDialect dialect)
                {
                    return getColumnInSql(fieldKey, value, user, container, columnMap, false);
                }
            };
        }
    };

    /**
     * column in subselect: rowId NOT IN (SELECT SampleId FROM assay.General.assay1.Data WHERE field1 < 5 AND field2 NOT NULL)
     * <code>
     *     Filter.create("RowId",  'SELECT SampleId FROM assay.General.assay1.Data WHERE field1 < 5 AND field2 NOT NULL', COLUMN_NOT_IN_FILTER_TYPE)
     * </code>
     */
    public static final CompareType COLUMN_NOT_IN = new CompareType("COLUMN NOT IN", "columnnotin", "COLUMN_NOT_IN", true /* dataValueRequired */, "sql", null)
    {
        @Override
        public SimpleFilter.FilterClause createFilterClause(@NotNull FieldKey fieldKey, Object value, User user, Container container)
        {
            return new SimpleFilter.SQLClause(new SQLFragment(), fieldKey)
            {
                @Override
                public SQLFragment toSQLFragment(Map<FieldKey, ? extends ColumnInfo> columnMap, SqlDialect dialect)
                {
                    return getColumnInSql(fieldKey, value, user, container, columnMap, true);
                }
            };
        }
    };

    /*
     * This is a marker for CompareClauses that can somewhat participate in Query (LabKey SQL) environment.
     *
     * At the moment this pretty much means the CompareClause might create sub-select expressions.  In the
     * future it may be that it resolves columns directly against QueryRelation instead of a TableInfo or other
     * optimizations/integrations.
     */
    public static class QueryCompareClause extends CompareType.CompareClause
    {
        protected Query query = null;

        public QueryCompareClause(FieldKey fieldKey, CompareType compareType, Object value)
        {
            super(fieldKey, compareType, value);
        }

        public void setQuery(Query query)
        {
            this.query = query;
        }
    }


    // This is defined here due to the usage of QExpr
    private static class WhereClause extends QueryCompareClause
    {
        final QExpr expr;

        WhereClause(String value)
        {
            super(new FieldKey(null, "*"), WHERE, value);
            _displayFilterText = true;

            String expression = (String) getParamVals()[0];
            List<QueryParseException> errors = new ArrayList<>();
            QExpr parseResult;
            if (isBlank(value))
                parseResult = null;
            else
                parseResult = new SqlParser(null, null).parseExpr(expression, errors);
            expr = parseResult;
            if (!errors.isEmpty())
                throw new ConversionException(errors.getFirst());
        }

        @Override
        public void appendFilterText(StringBuilder sb, SimpleFilter.ColumnNameFormatter formatter)
        {
            sb.append(getParamVals()[0]);
        }

        @Override
        public String getLabKeySQLWhereClause(Map<FieldKey, ? extends ColumnInfo> columnMap)
        {
            return (String) getParamVals()[0];
        }

        @Override
        public List<FieldKey> getFieldKeys()
        {
            if (null == expr)
                return Collections.emptyList();
            Set<FieldKey> set = new HashSet<>();
            collectKeys(expr, set);
            return new ArrayList<>(set);
        }

        protected void collectKeys(QExpr expr, Set<FieldKey> set)
        {
            if (expr instanceof QQuery || expr instanceof QUnion || expr instanceof QRowStar || expr instanceof QIfDefined)
                return;
            FieldKey key = expr.getFieldKey();
            if (key != null)
                set.add(key);

            QExpr methodName = null;
            if (expr instanceof QMethodCall)
            {
                methodName = (QExpr) expr.childList().getFirst();
                if (null == methodName.getFieldKey())
                    methodName = null;
            }

            if (!(expr instanceof QDot))
            {
                for (QNode child : expr.children())
                {
                    // skip identifier that is actually a method
                    if (child != methodName)
                        collectKeys((QExpr) child, set);
                }
            }
        }

        @Override
        public SQLFragment toSQLFragment(Map<FieldKey, ? extends ColumnInfo> columnMap, SqlDialect dialect)
        {
            if (null == query)
            {
                Optional<? extends ColumnInfo> c = columnMap.isEmpty() ? Optional.empty() : columnMap.values().stream().findAny();
                UserSchema s = c.isEmpty() ? null : c.get().getParentTable().getUserSchema();
                if (null == s)
                    throw new QueryException("unsupported filter");
                query = new Query(s);
            }
            String expression = (String) getParamVals()[0];
            if (isBlank(expression))
                return new SQLFragment("1=1");
            // reparse because we have a dialect now
            List<QueryParseException> errors = new ArrayList<>();
            QExpr expr = new SqlParser(dialect, null).parseExpr(expression, errors);
            if (null == expr || !errors.isEmpty())
                return new SQLFragment("0=1"); // UNDONE: error reporting
            QExpr bound = bind(expr, columnMap);
            SQLFragment ret = null;
            if (null != bound && query.getParseErrors().isEmpty())
                ret = bound.getSqlFragment(dialect, query);
            if (!query.getParseErrors().isEmpty() || null==ret)
            {
                if (query.getParseErrors().isEmpty())
                    query.getParseErrors().add(new QueryException("Unexpected error parsing where filter"));
                throw query.getParseErrors().getFirst();
            }
            return ret;
        }

        private QExpr bind(QExpr expr, Map<FieldKey, ? extends ColumnInfo> columnMap)
        {
            if (expr instanceof QRowStar || expr instanceof QIfDefined)
            {
                query.getParseErrors().add(new QueryException("Expression is not supported in where filter"));
                return null;
            }

            /* See QuerySelect.declareFields() */
            if (expr instanceof QQuery || expr instanceof QUnion)
            {
                QueryRelation select = Query.createQueryRelation(query, expr, true);
                select.declareFields();
                return new QQuery(select);
            }

            FieldKey key = expr.getFieldKey();
            if (key != null)
            {
                ColumnInfo c = columnMap.get(key);
                if (null == c)
                {
                    query.getParseErrors().add(new QueryException("column not found: " + key));
                    return null;
                }
                return new QColumnInfo(c);
            }

            QExpr methodName = null;
            if (expr instanceof QMethodCall)
            {
                methodName = (QExpr) expr.childList().getFirst();
                if (null == methodName.getFieldKey())
                    methodName = null;
            }

            QExpr ret = (QExpr) expr.clone();
            for (QNode child : expr.children())
            {
                if (child == methodName)
                    ret.appendChild(new QField(null, ((QExpr) child).getFieldKey().getName(), child));
                else
                    ret.appendChild(bind((QExpr) child, columnMap));
            }
            if (!query.getParseErrors().isEmpty())
                return null;
            return ret;
        }
    }

    private static final FieldKey expObjectIdFieldKey = new FieldKey(null, BuiltInColumnTypes.EXPOBJECTID_CONCEPT_URI);

    /* It would be nice to put with class ChildOfMethod and class ParentOfMethod, but our build dependencies mean this goes here for now */
    private static class InLineageOfClause extends WhereClause
    {
        static InLineageOfClause create(boolean parents, FieldKey fk, String value, boolean negate)
        {
            if (null != fk.getParent() || !Strings.CI.startsWith(value, "SELECT "))
                throw new IllegalArgumentException("Bad filter syntax, value should start with 'SELECT '");
            return new InLineageOfClause(parents, value, negate);
        }

        InLineageOfClause(boolean parents, String value, boolean negate)
        {
            // I don't have a table info available.  So I can't tell a) if this is an ExpTable b) if
            // this table Supports expObject() method.  Due to a hack in QuerySeriveImpl.ensureRequiredColumns()
            // The object id column will be available if that method is supported, but I have to find it later.
            super("\"" + BuiltInColumnTypes.EXPOBJECTID_CONCEPT_URI + "\" " + (negate ? "NOT " : "") + "IN " + (parents ? "EXPANCESTORSOF" : "EXPDESCENDANTSOF") + " (" + value + ")");
        }

        @Override
        public List<FieldKey> getFieldKeys()
        {
            var list = super.getFieldKeys();
            list.add(expObjectIdFieldKey);
            return list;
        }

        @Override
        public void setSelectColumns(List<ColumnInfo> selectColumns)
        {
            super.setSelectColumns(selectColumns);
        }

        @Override
        public SQLFragment toSQLFragment(Map<FieldKey, ? extends ColumnInfo> columnMap, SqlDialect dialect)
        {
            // Unfortunately
            return super.toSQLFragment(columnMap, dialect);
        }
    }

    public static class QColumnInfo extends QInternalExpr
    {
        private final ColumnInfo _col;

        public QColumnInfo(ColumnInfo col)
        {
            _col = col;
        }

        @Override
        public ColumnInfo createColumnInfo(TableInfo table, String name, Query query)
        {
            var ret = super.createColumnInfo(table, name, query);
            _col.copyTo((ColumnRenderPropertiesImpl) ret);
            return ret;
        }

        @Override
        public void appendSql(SqlBuilder builder, Query query)
        {
            builder.appendIdentifier(_col.getAlias());
        }

        @Override
        public boolean isConstant()
        {
            return false;
        }
    }

    static public QueryServiceImpl get()
    {
        return (QueryServiceImpl) QueryService.get();
    }

    @Override
    public UserSchema getUserSchema(User user, Container container, String schemaPath)
    {
        QuerySchema schema = DefaultSchema.get(user, container, schemaPath);
        if (schema instanceof UserSchema userSchema && !userSchema.isFolder())
            return userSchema;

        return null;
    }

    @Override
    public UserSchema getUserSchema(User user, Container container, SchemaKey schemaPath)
    {
        QuerySchema schema = DefaultSchema.get(user, container, schemaPath);
        if (schema instanceof UserSchema userSchema && !userSchema.isFolder())
            return userSchema;

        return null;
    }

    @Override
    public QueryDefinition createQueryDef(User user, Container container, SchemaKey schema, String name)
    {
        return new CustomQueryDefinitionImpl(user, container, schema, name);
    }

    @Override
    public QueryDefinition createQueryDef(User user, Container container, UserSchema schema, String name)
    {
        return new CustomQueryDefinitionImpl(user, container, schema, name);
    }

    @Override
    public ActionURL urlQueryDesigner(User user, Container container, String schema)
    {
        return urlFor(user, container, QueryAction.begin, schema, null);
    }

    @Override
    public ActionURL urlFor(User user, Container container, QueryAction action, @Nullable String schema, @Nullable String query)
    {
        ActionURL ret = null;

        if (schema != null && query != null)
        {
            UserSchema userschema = QueryService.get().getUserSchema(user, container, schema);
            if (userschema != null)
            {
                QueryDefinition queryDef = QueryService.get().getQueryDef(user, container, schema, query);
                if (queryDef == null)
                    queryDef = userschema.getQueryDefForTable(query);
                if (queryDef != null)
                    ret = userschema.urlFor(action, queryDef);
            }
        }

        // old behavior for backwards compatibility
        if (ret == null)
            ret = urlDefault(container, action, schema, query);

        return ret;
    }

    @Override
    public ActionURL urlDefault(Container container, QueryAction action, @Nullable String schema, @Nullable String query)
    {
        if (action == QueryAction.schemaBrowser)
            action = QueryAction.begin;

        ActionURL ret = new ActionURL("query", action.toString(), container);
        if (schema != null)
            ret.addParameter(QueryParam.schemaName.toString(), schema);
        if (query != null)
            ret.addParameter(QueryView.DATAREGIONNAME_DEFAULT + "." + QueryParam.queryName, query);
        return ret;
    }

    @Override
    public DetailsURL urlDefault(Container container, QueryAction action, String schema, String query, Map<String, ?> params)
    {
        ActionURL url = urlDefault(container, action, schema, query);
        return new DetailsURL(url, params);
    }

    @Override
    public DetailsURL urlDefault(Container container, QueryAction action, TableInfo table)
    {
        Map<String, FieldKey> params = new LinkedHashMap<>();
        for (ColumnInfo pkCol : table.getPkColumns())
            params.put(pkCol.getColumnName(), pkCol.getFieldKey());

        return urlDefault(container, action, table.getPublicSchemaName(), table.getPublicName(), params);
    }

    @Override
    public QueryDefinition createQueryDefForTable(UserSchema schema, String tableName)
    {
        return new TableQueryDefinition(schema, tableName);
    }

    @Override
    public Map<String, QueryDefinition> getQueryDefs(User user, @NotNull Container container, String schemaName)
    {
        Map<String, QueryDefinition> ret = new LinkedHashMap<>();

        for (QueryDefinition queryDef : getAllQueryDefs(user, container, schemaName, true, false, true, false).values())
            ret.put(queryDef.getName(), queryDef);

        return ret;
    }

    /**
     * Get all custom queries in the database (no file-based module queries) in the container hierarchy.
     */
    @Override
    public List<QueryDefinition> getQueryDefs(User user, @NotNull Container container)
    {
        return new ArrayList<>(getAllQueryDefs(user, container, null, true, false, true, false).values());
    }

    /**
     * Get all custom queries and metadata xml overrides of built-in tables in the database (no file-based module queries) in the container hierarchy.
     */
    protected List<QueryDefinition> getQueryDefsAndMetadataOverrides(User user, @NotNull Container container)
    {
        return new ArrayList<>(getAllQueryDefs(user, container, null, true, false, true, true).values());
    }

    /**
     * Get all custom query definitions (sql and metadata xml) or metadata xml overrides for built-in tables.
     *
     * @param schemaName              When not null include session queries (if there is a request) and file-based module queries.
     * @param inheritable             When true, search up the container hierarchy.
     * @param includeSnapshots        When true, include snapshot queries.
     * @param includeCustomQueries    When true, include custom queries and their metadata xml.
     * @param includeMetadataOverride When true, include metadata xml overrides for built-in tables.
     */
    private Map<Entry<String, String>, QueryDefinition> getAllQueryDefs(
            User user, @NotNull Container container, @Nullable String schemaName,
            boolean inheritable, boolean includeSnapshots,
            boolean includeCustomQueries, boolean includeMetadataOverride)
    {
        Map<Entry<String, String>, QueryDefinition> ret = new LinkedHashMap<>();

        // helper function to add a queryDef to the return map if it hasn't already been added
        Consumer<QueryDef> addQueryDefToMap = (queryDef) -> {
            Entry<String, String> key = new Pair<>(queryDef.getSchema(), queryDef.getName());
            ret.computeIfAbsent(key, (_) -> new CustomQueryDefinitionImpl(user, container, queryDef));
        };

        // session queries have highest priority
        if (includeCustomQueries)
        {
            HttpServletRequest request = HttpView.currentRequest();
            if (request != null && schemaName != null)
            {
                for (QueryDefinition qdef : getAllSessionQueries(request, user, container, SchemaKey.fromString(schemaName)))
                {
                    Entry<String, String> key = new Pair<>(schemaName, qdef.getName());
                    ret.put(key, qdef);
                }
            }
        }

        // look in all the active modules in this container to see if they contain any query definitions
        if (null != schemaName)
        {
            Path path = createSchemaPath(SchemaKey.fromString(schemaName));
            if (includeCustomQueries)
            {
                for (QueryDefinition queryDef : getFileBasedQueryDefs(user, container, schemaName, path))
                {
                    Entry<String, String> key = new Pair<>(schemaName, queryDef.getName());
                    if (!ret.containsKey(key))
                        ret.put(key, queryDef);
                }
            }

            if (includeMetadataOverride)
            {
                findMetadataOverrideInModules(container, user, null, null, false, path)
                        .forEach(addQueryDefToMap);
            }
        }

        // look in the database for query definitions
        if (includeCustomQueries)
        {
            QueryManager.get().getQueryDefs(container, schemaName, false, includeSnapshots, true)
                    .forEach(addQueryDefToMap);
        }
        if (includeMetadataOverride)
        {
            QueryManager.get().getQueryDefs(container, schemaName, false, includeSnapshots, false)
                    .forEach(addQueryDefToMap);
        }

        if (!inheritable)
            return ret;

        Container containerCur = container;

        // look up the container hierarchy
        while (!containerCur.isRoot())
        {
            containerCur = containerCur.getParent();
            if (null == containerCur)
            {
                assert false : "Unexpected null parent container encountered while resolving this container path: " + container.getPath();
                break;
            }

            if (includeCustomQueries)
            {
                QueryManager.get().getQueryDefs(containerCur, schemaName, true, includeSnapshots, true)
                        .forEach(addQueryDefToMap);
            }
            if (includeMetadataOverride)
            {
                QueryManager.get().getQueryDefs(containerCur, schemaName, true, includeSnapshots, false)
                        .forEach(addQueryDefToMap);
            }
        }

        // look in the Shared project
        if (includeCustomQueries)
        {
            QueryManager.get().getQueryDefs(ContainerManager.getSharedContainer(), schemaName, true, includeSnapshots, true)
                    .forEach(addQueryDefToMap);
        }
        for (QueryDef queryDef : QueryManager.get().getQueryDefs(ContainerManager.getSharedContainer(), schemaName, true, includeSnapshots, true))
        {
            addCustomQueryDefToMap(user, container, ret, queryDef);
        }

        return ret;
    }

    // Add the QueryDef to the return map if the schemaName/queryName hasn't already be added
    private void addCustomQueryDefToMap(User user, Container c, Map<Entry<String, String>, QueryDefinition> map, QueryDef queryDef)
    {
        Entry<String, String> key = new Pair<>(queryDef.getSchema(), queryDef.getName());
        map.computeIfAbsent(key, (_) -> new CustomQueryDefinitionImpl(user, c, queryDef));
    }

    @Override
    public List<QueryDefinition> getFileBasedQueryDefs(User user, Container container, String schemaName, Path path, Module... extraModules)
    {
        Collection<Module> modules = new HashSet<>(container.getActiveModules(user));
        modules.addAll(Arrays.asList(extraModules));
        modules = ModuleLoader.getInstance().orderModules(modules);

        return MODULE_QUERY_DEF_CACHE.streamResourceMaps(modules)
                .map(mmap -> mmap.get(path))
                .flatMap(Collection::stream)
                .map(queryDef -> new ModuleCustomQueryDefinition(queryDef, SchemaKey.fromString(schemaName), user, container))
                .collect(Collectors.toList());
    }

    public void uncacheModuleResources(Module module)
    {
        MODULE_QUERY_DEF_CACHE.onModuleChanged(module);
        MODULE_QUERY_METADATA_DEF_CACHE.onModuleChanged(module);
        MODULE_CUSTOM_VIEW_CACHE.onModuleChanged(module);
    }

    private static class QueryDefResourceCacheHandler implements ModuleResourceCacheHandler<MultiValuedMap<Path, ModuleQueryDef>>
    {
        @Override
        public MultiValuedMap<Path, ModuleQueryDef> load(Stream<? extends Resource> resources, Module module)
        {
            return unmodifiable(resources
                    .filter(getFilter(ModuleQueryDef.FILE_EXTENSION))
                    .map(resource -> new ModuleQueryDef(module, resource))
                    .collect(LabKeyCollectors.toMultiValuedMap(def -> def.getPath().getParent(), def -> def)));
        }
    }

    @Override
    public QueryDefinition getQueryDef(User user, @NotNull Container container, String schema, String name)
    {
        Map<String, QueryDefinition> ret = new CaseInsensitiveHashMap<>();

        for (QueryDefinition queryDef : getAllQueryDefs(user, container, schema, true, true, true, false).values())
            ret.put(queryDef.getName(), queryDef);

        return ret.get(name);
    }

    @Override
    public @Nullable TableType getQueryDefMetadata(Container container, int rowId)
    {
        TableType ret = null;
        QueryDef def = QueryDefCache.getQueryDefById(container, rowId);

        if (null != def)
        {
            TablesDocument tables = def.getParsedMetadata().getTablesDocument(new ArrayList<>());
            if (tables != null)
            {
                ret = tables.getTables().getTableArray(0);
            }
        }

        return ret;
    }

    /**
     * Get any metadata overrides for built-in tables.
     */
    protected QueryDefinition getQueryDefMetadataOverride(User user, @NotNull Container container, String schema, String name)
    {
        Map<String, QueryDefinition> ret = new CaseInsensitiveHashMap<>();

        for (QueryDefinition queryDef : getAllQueryDefs(user, container, schema, true, true, false, true).values())
            ret.put(queryDef.getName(), queryDef);

        return ret.get(name);
    }

    private @NotNull Map<String, CustomView> getCustomViewMap(@NotNull User user, @NotNull Container container, @Nullable User owner, String schema, String query,
                                                              boolean includeInherited, boolean sharedOnly)
    {
        // Check for a custom query that matches
        Map<Entry<String, String>, QueryDefinition> queryDefs = getAllQueryDefs(user, container, schema, false, true, true, false);
        QueryDefinition qd = queryDefs.get(new Pair<>(schema, query));
        if (qd == null)
        {
            UserSchema userSchema = QueryService.get().getUserSchema(user, container, schema);
            if (userSchema != null)
            {
                // Get the built-in query from the schema
                qd = userSchema.getQueryDefForTable(query);
            }
        }

        if (qd != null)
        {
            return getCustomViewMap(user, container, owner, qd, includeInherited, sharedOnly);
        }
        return Collections.emptyMap();
    }

    protected Map<String, CustomView> getCustomViewMap(@NotNull User user, Container container, @Nullable User owner, QueryDefinition qd,
                                                       boolean inheritable, boolean sharedOnly)
    {
        Map<String, CustomView> views = new CaseInsensitiveHashMap<>();

        // module query views have lower precedence, so add them first
        for (CustomView view : qd.getSchema().getModuleCustomViews(container, qd))
        {
            // there could be more than one view of the same name from different modules
            // reorderModules() orders higher precedence modules first
            if (!views.containsKey(view.getName()))
                views.put(view.getName(), view);
        }

        // custom views in the database get highest precedence, so let them overwrite the module-defined views in the map
        for (CstmView cstmView : QueryManager.get().getAllCstmViews(container, qd.getSchema().getSchemaPath().toString(), qd.getName(), owner, inheritable, sharedOnly))
        {
            // The database custom views are in priority order so check if the view has already been added
            if (!views.containsKey(cstmView.getName()))
                views.put(cstmView.getName(), new CustomViewImpl(qd, cstmView));
                //if the module-based view has set overridable=true, we allow the DB view to override it
            else if (views.get(cstmView.getName()) instanceof ModuleCustomView && views.get(cstmView.getName()).isOverridable())
            {
                CustomViewImpl view = new CustomViewImpl(qd, cstmView);
                view.setOverridesModuleView(true);
                views.put(cstmView.getName(), view);
            }
        }

        return views;
    }

    /**
     * Return all custom views for the specified container. This is an experimental optimized version of the current implementation which uses the
     * SchemaTreeWalker. We try to minimize the highly iterative nature of the STW which often times does many queries and tableinfo creations to yield
     * a very small number of custom views. Probably the most effective optimization would be to make tableinfos immutable and then begin to cache them
     * but that is a much larger chunk of work.
     */
    @NotNull
    private Collection<CustomView> getCustomViewsForContainer(@NotNull User user, Container container, @Nullable User owner, boolean inheritable, boolean sharedOnly)
    {
        // module query views have lower precedence, so add them first
        Set<String> moduleViewSchemas = new LinkedHashSet<>();

        // find out if there are any module custom views to deal with
        MODULE_CUSTOM_VIEW_CACHE.streamResourceMaps(container)
                .flatMap(mmap -> mmap.keys().stream())
                .forEach(path -> {
                    if (AssayService.ASSAY_DIR_NAME.equals(path.get(0)) || AssayService.ASSAY_DIR_NAME.equals(path.get(1)))
                    {
                        moduleViewSchemas.add(AssayService.ASSAY_DIR_NAME);
                    }
                    else if (MODULE_QUERIES_DIRECTORY.equals(path.get(0)))
                    {
                        // after the queries directory, paths should contain schema and query name information
                        if (path.size() >= 3)
                        {
                            String[] parts = new String[path.size() - 2];
                            for (int i = 0; i < path.size() - 2; i++)
                                parts[i] = path.get(i + 1);

                            SchemaKey schemaKey = SchemaKey.fromParts(parts);
                            moduleViewSchemas.add(schemaKey.toString());
                        }
                    }
                });

        Map<Path, CustomView> views = new HashMap<>();

        for (String schemaName : moduleViewSchemas)
        {
            UserSchema defaultSchema = DefaultSchema.get(user, container).getUserSchema(schemaName);
            if (defaultSchema != null)
            {
                // if there are any nested schemas, pull those in as well
                Set<UserSchema> allSchemas = new HashSet<>();
                allSchemas.add(defaultSchema);
                getNestedSchemas(defaultSchema, allSchemas);

                for (UserSchema schema : allSchemas)
                {
                    Map<String, QueryDefinition> queryDefMap = schema.getQueryDefs();
                    for (String name : schema.getTableAndQueryNames(false))
                    {
                        QueryDefinition qd = queryDefMap.get(name);
                        if (qd == null)
                            qd = schema.getQueryDefForTable(name);

                        for (CustomView view : qd.getSchema().getModuleCustomViews(container, qd))
                        {
                            Path key = new Path(schema.getSchemaPath().toString(), view.getQueryDefinition().getName(), Objects.toString(view.getName(), ""));
                            if (!views.containsKey(key))
                                views.put(key, view);
                        }
                    }
                }
            }
        }

        // custom views in the database get highest precedence, so let them overwrite the module-defined views in the map
        for (CstmView cstmView : QueryManager.get().getAllCstmViews(container, null, null, owner, inheritable, sharedOnly))
        {
            Path key = new Path(cstmView.getSchema(), cstmView.getQueryName(), Objects.toString(cstmView.getName(), ""));
            // The database custom views are in priority order so check if the view has already been added
            if (!views.containsKey(key))
            {
                views.put(key, new CustomViewImpl(getQueryDefinition(user, container, cstmView), cstmView));
            }
            else if (views.get(key) instanceof ModuleCustomView && views.get(key).isOverridable())
            {
                //if the module-based view has set overridable=true, we allow the DB view to override it
                CustomViewImpl view = new CustomViewImpl(getQueryDefinition(user, container, cstmView), cstmView);
                view.setOverridesModuleView(true);
                views.put(key, view);
            }
        }

        return views.values();
    }

    private void getNestedSchemas(UserSchema schema, Set<UserSchema> schemas)
    {
        for (QuerySchema querySchema : schema.getSchemas(false))
        {
            if (querySchema instanceof UserSchema && !((UserSchema) querySchema).isFolder())
            {
                UserSchema userSchema = schema.getUserSchema(querySchema.getName());
                if (userSchema != null)
                {
                    schemas.add(userSchema);
                    getNestedSchemas(userSchema, schemas);
                }
            }
        }
    }

    private @Nullable QueryDefinition getQueryDefinition(User user, Container container, CstmView cstmView)
    {
        return getQueryDefinition(user, container, cstmView.getSchema(), cstmView.getQueryName());
    }

    /**
     * Returns either database (or session) query definitions as well as table-based query definitions
     */
    private @Nullable QueryDefinition getQueryDefinition(User user, Container container, String schemaName, String queryName)
    {
        QueryDefinition qd = getQueryDef(user, container, schemaName, queryName);
        if (qd == null)
        {
            // look for a table based query definition
            UserSchema schema = DefaultSchema.get(user, container).getUserSchema(schemaName);
            if (schema == null)
                return null;

            Set<String> tableNames = new HashSet<>(schema.getTableAndQueryNames(true));

            if (tableNames.contains(queryName))
            {
                qd = schema.getQueryDefForTable(queryName);
            }
            else
            {
                Map<String, QueryDefinition> queryDefinitionMap = schema.getQueryDefs();
                // look for the table title name match
                for (String tableName : tableNames)
                {
                    if (!queryDefinitionMap.containsKey(tableName))
                    {
                        QueryDefinition def = schema.getQueryDefForTable(tableName);
                        if (def.getTitle().equals(queryName))
                        {
                            return def;
                        }
                    }
                }
            }
        }
        return qd;
    }

    @Override
    public CustomView getCustomView(@NotNull User user, Container container, @Nullable User owner, String schema, String query, String name)
    {
        Map<String, CustomView> views = getCustomViewMap(user, container, owner, schema, query, false, false);
        return views.get(name);
    }

    @Override
    public List<CustomView> getCustomViews(@NotNull User user, Container container, @Nullable User owner, @Nullable String schemaName, @Nullable String queryName, boolean includeInherited)
    {
        return _getCustomViews(user, container, owner, schemaName, queryName, includeInherited, false);
    }

    @Override
    public List<CustomView> getSharedCustomViews(@NotNull User user, Container container, @Nullable String schemaName, @Nullable String queryName, boolean includeInherited)
    {
        return _getCustomViews(user, container, null, schemaName, queryName, includeInherited, true);
    }

    private List<CustomView> _getCustomViews(final @NotNull User user, final Container container, final @Nullable User owner, final @Nullable String schemaName, final @Nullable String queryName,
                                             final boolean includeInherited,
                                             final boolean sharedOnly)
    {
        final Collection<CustomView> views;

        if (schemaName == null || queryName == null)
        {
            views = getCustomViewsForContainer(user, container, owner, includeInherited, sharedOnly);
        }
        else
        {
            views = getCustomViewMap(user, container, owner, schemaName, queryName, includeInherited, sharedOnly).values();
        }

        if (views.isEmpty())
            return Collections.emptyList();

        return new ArrayList<>(views);
    }

    @Deprecated
    @Override
    public List<CustomView> getDatabaseCustomViews(@NotNull User user, Container container, @Nullable User owner, @Nullable String schemaName, @Nullable String queryName, boolean includeInherited, boolean sharedOnly)
    {
        if (schemaName == null || queryName == null)
        {
            List<CustomView> result = new ArrayList<>();
            Map<String, UserSchema> schemas = new HashMap<>();
            Map<Pair<String, String>, QueryDefinition> queryDefs = new HashMap<>();

            for (CstmView cstmView : QueryManager.get().getAllCstmViews(container, schemaName, queryName, owner, includeInherited, sharedOnly))
            {
                Pair<String, String> key = new Pair<>(cstmView.getSchema(), cstmView.getQueryName());
                QueryDefinition queryDef = queryDefs.get(key);
                if (queryDef == null)
                {
                    UserSchema schema = schemas.get(schemaName);
                    if (schema == null)
                    {
                        schema = getUserSchema(user, container, cstmView.getSchema());
                        schemas.put(cstmView.getSchema(), schema);
                    }
                    if (schema != null)
                    {
                        queryDef = schema.getQueryDefForTable(cstmView.getQueryName());
                        queryDefs.put(key, queryDef);
                    }
                }

                if (queryDef != null)
                {
                    result.add(new CustomViewImpl(queryDef, cstmView));
                }
            }
            return result;
        }

        Collection<CustomView> allViews = getCustomViewMap(user, container, owner, schemaName, queryName, includeInherited, sharedOnly).values();
        return allViews.stream().filter(view -> !(view instanceof ModuleCustomView)).collect(Collectors.toList());
    }

    @Override
    public List<CustomView> getDatabaseCustomViews(@NotNull User user, @NotNull Container container, @Nullable String schemaName, @Nullable String queryName)
    {
        // GitHub Issue 1058: Sample Finder saved views in subfolder break after MVTC to TC conversion
        Collection<GUID> containerIds = container.getProductFoldersDataContainerFilter(user).getIds();

        SimpleFilter filter = new SimpleFilter();
        if (containerIds != null)
            filter.addInClause(FieldKey.fromParts("Container"), containerIds);
        else
            filter = SimpleFilter.createContainerFilter(container, "Container");

        if (schemaName != null)
            filter.addCondition(FieldKey.fromParts("Schema"), schemaName);
        if (queryName != null)
            filter.addCondition(FieldKey.fromParts("QueryName"), queryName);

        List<CstmView> cstmViews = new TableSelector(QueryManager.get().getTableInfoCustomView(), filter, null).getArrayList(CstmView.class);

        List<CustomView> result = new ArrayList<>();

        Map<Container, List<CstmView>> containerViews = new HashMap<>();
        for (CstmView cstmView : cstmViews)
        {
            Container viewContainer = cstmView.lookupContainer();
            if (viewContainer != null)
                containerViews.computeIfAbsent(viewContainer, _ -> new ArrayList<>()).add(cstmView);
        }

        for (Map.Entry<Container, List<CstmView>> containerCstmViews: containerViews.entrySet())
        {
            Map<String, UserSchema> schemas = new HashMap<>();
            Map<Pair<String, String>, QueryDefinition> queryDefs = new HashMap<>();
            Container viewContainer = containerCstmViews.getKey();
            List<CstmView> views = containerCstmViews.getValue();
            DefaultSchema defaultSchema = DefaultSchema.get(user, viewContainer);

            for (CstmView cstmView : views)
            {
                Pair<String, String> key = new Pair<>(cstmView.getSchema(), cstmView.getQueryName());
                QueryDefinition queryDef = queryDefs.get(key);
                if (queryDef == null)
                {
                    UserSchema schema = schemas.get(cstmView.getSchema());
                    if (schema == null)
                    {
                        schema = defaultSchema.getUserSchema(cstmView.getSchema());
                        schemas.put(cstmView.getSchema(), schema);
                    }
                    if (schema != null)
                    {
                        queryDef = schema.getQueryDefForTable(cstmView.getQueryName());
                        queryDefs.put(key, queryDef);
                    }
                }

                if (queryDef != null)
                {
                    result.add(new CustomViewImpl(queryDef, cstmView));
                }
            }
        }

        return result;
    }


    @Override
    public List<CustomView> getFileBasedCustomViews(Container container, QueryDefinition qd, Path path, String query, Module... extraModules)
    {
        Collection<Module> currentModules = new HashSet<>(container.getActiveModules());
        currentModules.addAll(Arrays.asList(extraModules));

        currentModules = ModuleLoader.getInstance().orderModules(currentModules);

        // TODO: Instead of caching a separate list for each module + query combination, we could cache the full list of views defined on this
        // query in ALL modules... and then filter for active at this level.

        return MODULE_CUSTOM_VIEW_CACHE.streamResourceMaps(currentModules)
                .map(mmap -> mmap.get(path))
                .flatMap(Collection::stream)
                .map(view -> new ModuleCustomView(qd, view))
                .collect(Collectors.toList());
    }

    @Override
    public String getCustomViewNameFromEntityId(Container container, String entityId)
    {
        CstmView view = QueryManager.get().getCustomView(container, entityId);
        return view != null ? view.getName() : null;
    }

    private static class CustomViewResourceCacheHandler implements ModuleResourceCacheHandler<MultiValuedMap<Path, ModuleCustomViewDef>>
    {
        @Override
        public MultiValuedMap<Path, ModuleCustomViewDef> load(Stream<? extends Resource> resources, Module module)
        {
            // Note: Can't use standard filter (getFilter(suffix)) below since we must allow ".qview.xml"
            return unmodifiable(resources
                    .filter(resource -> Strings.CI.endsWith(resource.getName(), CustomViewXmlReader.XML_FILE_EXTENSION))
                    .map(ModuleCustomViewDef::new)
                    .collect(LabKeyCollectors.toMultiValuedMap(def -> def.getPath().getParent(), def -> def)));
        }
    }

    @Override
    public void writeTables(Container c, User user, VirtualFile dir, Map<String, List<Map<String, Object>>> schemas, ColumnHeaderType header) throws IOException
    {
        TableWriter writer = new TableWriter();
        writer.write(c, user, dir, schemas, header);
    }

    @Override
    public int importCustomViews(User user, Container container, VirtualFile viewDir) throws IOException
    {
        QueryManager mgr = QueryManager.get();
        HttpServletRequest request = new MockHttpServletRequest();

        int count = 0;

        for (String viewFileName : viewDir.list())
        {
            // skip over any files that don't end with the expected extension
            if (!viewFileName.endsWith(CustomViewXmlReader.XML_FILE_EXTENSION))
                continue;

            CustomViewXmlReader reader = CustomViewXmlReader.loadDefinition(viewDir.getInputStream(viewFileName), viewDir.getRelativePath(viewFileName));

            QueryDefinition qd = QueryService.get().createQueryDef(user, container, SchemaKey.fromString(reader.getSchema()), reader.getQuery());
            String viewName = reader.getName();

            if (null == viewName)
                throw new IllegalStateException(viewFileName + ": Must specify a view name");

            // Get all shared views on this query with the same name
            List<CstmView> views = mgr.getCstmViews(container, qd.getSchemaName(), qd.getName(), viewName, null, false, true);

            // Delete them
            for (CstmView view : views)
                mgr.delete(user, view);

            // owner == null since we're exporting/importing only shared views
            CustomView cv = qd.createSharedCustomView(reader.getName());
            cv.setColumnProperties(reader.getColList());
            cv.setFilterAndSort(reader.getFilterAndSortString());
            cv.setIsHidden(reader.isHidden());
            cv.setCanInherit(reader.canInherit());
            cv.save(user, request);

            count++;
        }

        return count;
    }


    @Override
    public Map<String, Object> getCustomViewProperties(@Nullable CustomView view, @NotNull User currentUser)
    {
        return getCustomViewProperties(view, currentUser, true);
    }

    private Map<String, Object> getCustomViewProperties(@Nullable CustomView view, @NotNull User currentUser, boolean includeShadowed)
    {
        if (view == null)
            return null;

        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put("name", view.getName() == null ? "" : view.getName());
        ret.put("label", view.getLabel());
        ret.put("default", view.getName() == null);
        if (null != view.getOwner())
            ret.put("owner", view.getOwner().getDisplayName(currentUser));
        ret.put("shared", view.isShared());
        ret.put("inherit", view.canInherit());
        ret.put("session", view.isSession());
        ret.put("editable", view.isEditable());
        ret.put("deletable", view.isDeletable());
        ret.put("revertable", view.isRevertable());
        ret.put("hidden", view.isHidden());
        ret.put("saved", view.getEntityId() != null);
        // XXX: This is a query property and not a custom view property!
        ret.put("savable", !view.getQueryDefinition().isTemporary());
        // module custom views have no container
        ret.put("containerPath", view.getContainer() != null ? view.getContainer().getPath() : "");
        ret.put("containerFilter", view.getContainerFilterName());

        // Include view information about shadowed view
        if (includeShadowed && view.isSession())
        {
            User owner = view.getOwner();
            if (owner == null)
                owner = currentUser;
            CustomView shadowedView = view.getQueryDefinition().getCustomView(owner, null, view.getName());

            // Don't include shadowed custom view if it is owned by someone else.
            if (shadowedView == null || shadowedView.isShared() || shadowedView.getOwner() == owner)
                ret.put("shadowed", getCustomViewProperties(shadowedView, currentUser, false));
        }

        return ret;
    }

    @Override
    public @Nullable QuerySnapshotDefinition getSnapshotDef(Container container, String schema, String snapshotName)
    {
        QuerySnapshotDef def = QueryManager.get().getQuerySnapshotDef(container, schema, snapshotName);

        return null != def ? new QuerySnapshotDefImpl(def) : null;
    }

    @Override
    public boolean isQuerySnapshot(Container container, String schema, String name)
    {
        return getSnapshotDef(container, schema, name) != null;
    }

    @Override
    public List<QuerySnapshotDefinition> getQuerySnapshotDefs(Container container, String schemaName)
    {
        return QueryManager.get().getQuerySnapshots(container, schemaName)
                .stream()
                .map(QuerySnapshotDefImpl::new)
                .collect(Collectors.toList());
    }

    private record ContainerSchemaKey(@NotNull Container container, @NotNull SchemaKey schema) implements Serializable
    {
    }

    @Override
    public QueryDefinition saveSessionQuery(ViewContext context, Container container, String schemaName, String sql, String metadataXml)
    {
        return saveSessionQuery(context.getRequest().getSession(true), container, context.getUser(), schemaName, sql, metadataXml);
    }

    @Override
    public QueryDefinition saveSessionQuery(@NotNull HttpSession session, Container container, User user, String schemaName, String sql, String metadataXml)
    {
        if (session == null)
            throw new IllegalStateException();
        SchemaKey schemaKey = SchemaKey.fromString(schemaName);
        Map<String, SessionQuery> queries = getSessionQueryMap(session, container, schemaKey);
        String queryName = null;
        SessionQuery sq = new SessionQuery(sql, metadataXml);
        for (Entry<String, SessionQuery> query : queries.entrySet())
        {
            if (query.getValue().equals(sq))
            {
                queryName = query.getKey();
                break;
            }
        }
        if (queryName == null)
        {
            queryName = schemaName + "_temp_" + UniqueID.getServerSessionScopedUID();
            queries.put(queryName, sq);
        }
        return getSessionQuery(session, container, user, schemaKey, queryName);
    }

    @Override
    public QueryDefinition saveSessionQuery(ViewContext context, Container container, String schemaName, String sql)
    {
        return saveSessionQuery(context, container, schemaName, sql, null);
    }

    private static final String PERSISTED_TEMP_QUERIES_KEY = "LABKEY.PERSISTED_TEMP_QUERIES";

    private record SessionQuery(String sql, String metadata) implements Serializable
    {
    }

    private Map<String, SessionQuery> getSessionQueryMap(@NotNull HttpSession session, Container container, SchemaKey schemaName)
    {
        if (session == null)
            throw new IllegalStateException("No HTTP session");

        Map<ContainerSchemaKey, Map<String, SessionQuery>> containerQueries;

        // Synchronize to avoid problems with multiple concurrent HTTP requests trying to create the query map
        synchronized (PERSISTED_TEMP_QUERIES_KEY)
        {
            containerQueries = (Map<ContainerSchemaKey, Map<String, SessionQuery>>) session.getAttribute(PERSISTED_TEMP_QUERIES_KEY);
            if (containerQueries == null)
            {
                containerQueries = new ConcurrentHashMap<>();
                session.setAttribute(PERSISTED_TEMP_QUERIES_KEY, containerQueries);
            }
        }

        ContainerSchemaKey key = new ContainerSchemaKey(container, schemaName);
        Map<String, SessionQuery> queries = containerQueries.computeIfAbsent(key, _ -> new ConcurrentHashMap<>());
        return queries;
    }

    private List<QueryDefinition> getAllSessionQueries(HttpServletRequest request, User user, Container container, SchemaKey schemaName)
    {
        List<QueryDefinition> ret = new ArrayList<>();
        HttpSession session = request.getSession(true);

        if (session != null)
        {
            Map<String, SessionQuery> sessionQueries = getSessionQueryMap(session, container, schemaName);
            for (Entry<String, SessionQuery> entry : sessionQueries.entrySet())
                ret.add(createTempQueryDefinition(user, container, schemaName, entry.getKey(), entry.getValue()));
        }

        return ret;
    }

    @Override
    public QueryDefinition getSessionQuery(ViewContext context, Container container, SchemaKey schemaName, String queryName)
    {
        return getSessionQuery(context.getSession(), container, context.getUser(), schemaName, queryName);
    }

    public QueryDefinition getSessionQuery(HttpSession session, Container container, User user, SchemaKey schemaName, String queryName)
    {
        SessionQuery query = getSessionQueryMap(session, container, schemaName).get(queryName);
        if (query == null)
        {
            throw new IllegalStateException("Could not find query: " + queryName);
        }
        return createTempQueryDefinition(user, container, schemaName, queryName, query);
    }

    private QueryDefinition createTempQueryDefinition(User user, Container container, SchemaKey schemaName, String queryName, @NotNull SessionQuery query)
    {
        QueryDefinition qdef = createQueryDef(user, container, schemaName, queryName);
        if (null == query || null == qdef)
            throw new IllegalStateException("Expected a QueryDefinition object.");

        qdef.setSql(query.sql);
        if (query.metadata != null)
            qdef.setMetadataXml(query.metadata);
        qdef.setIsTemporary(true);
        qdef.setIsHidden(true);
        return qdef;
    }

    @Override
    public QuerySnapshotDefinition createQuerySnapshotDef(Container container, QueryDefinition queryDef, String name)
    {
        return new QuerySnapshotDefImpl(queryDef, container, name);
    }

    @Override
    public QuerySnapshotDefinition createQuerySnapshotDef(QueryDefinition queryDef, String name)
    {
        return createQuerySnapshotDef(queryDef.getContainer(), queryDef, name);
    }

    public ColumnInfo getColumn(AliasManager manager, TableInfo table, Map<FieldKey, ColumnInfo> columnMap, FieldKey key)
    {
        if (key == null)
            return null;

        if (columnMap.containsKey(key))
            return columnMap.get(key);

        if (key.getTable() == null)
        {
            String name = key.getName();
            ColumnInfo ret = table.getColumn(name);

            // TODO does this URL/TitleColumn behavior really belong here?  Should be moved to TableInfo.afterConstruct() or something
            StringExpression titleURL = null;

            if (ret != null && key.getName().equals(table.getTitleColumn()) && ret.getEffectiveURL() == null)
            {
                List<ColumnInfo> pkColumns = table.getPkColumns();
                Set<FieldKey> pkColumnMap = new HashSet<>();
                ContainerContext cc = table.getContainerContext();
                if (cc instanceof ContainerContext.FieldKeyContext fko)
                {
                    pkColumnMap.add(fko.getFieldKey());
                }

                for (ColumnInfo column : pkColumns)
                    pkColumnMap.add(new FieldKey(null, column.getName()));

                titleURL = table.getDetailsURL(pkColumnMap, null);
            }

            if (ret == null)
                return null;

            boolean needsAlias = !table.getSqlDialect().isLegalName(ret.getName()) && !ret.isAliasSet();
            if (null != titleURL || needsAlias)
            {
                if (needsAlias)
                    ret = new QAliasedColumn(ret.getName(), manager.decideAlias(key.toString()), ret);
                else
                    ret = new QAliasedColumn(ret.getName(), ret.getAlias().getId(), ret);
                if (null != titleURL)
                    ((QAliasedColumn) ret).setURL(titleURL);
            }

            columnMap.put(key, ret);
            return ret;
        }

        ColumnInfo parent = getColumn(manager, table, columnMap, key.getParent());

        if (parent == null)
            return null;

        ColumnInfo lookup = table.getLookupColumn(parent, StringUtils.trimToNull(key.getName()));

        if (lookup == null)
            return null;

        // When determining the alias, use the field key with the canonical casing for this column name, not the one
        // that was passed in. This makes sure that we generate the exact same JOIN SQL.
        AliasedColumn ret = new QAliasedColumn(key, manager.decideAlias(lookup.getFieldKey().toString()), lookup, true);
        columnMap.put(key, ret);

        return ret;
    }

    @Override
    @NotNull
    public Map<FieldKey, ColumnInfo> getColumns(@NotNull TableInfo table, @NotNull Collection<FieldKey> fields)
    {
        return getColumns(table, fields, Collections.emptySet());
    }

    @Override
    @NotNull
    public LinkedHashMap<FieldKey, ColumnInfo> getColumns(@NotNull TableInfo table, @NotNull Collection<FieldKey> fields, @NotNull Collection<ColumnInfo> existingColumns)
    {
        assert null != (existingColumns = Collections.unmodifiableCollection(existingColumns));
        assert Table.checkAllColumns(table, existingColumns, "QueryServiceImpl.getColumns() existingColumns", false);

        AliasManager manager = new AliasManager(table, existingColumns);
        LinkedHashMap<FieldKey, ColumnInfo> ret = new LinkedHashMap<>();
        Map<FieldKey, ColumnInfo> columnMap = new HashMap<>();

        for (ColumnInfo existingColumn : existingColumns)
        {
            columnMap.put(existingColumn.getFieldKey(), existingColumn);
            ret.put(existingColumn.getFieldKey(), existingColumn);
        }

        // Consider that the fieldKey may have come from a URL field that is a column's alias
        Map<String, ColumnInfo> mapAlias = new HashMap<>();
        table.getColumns().forEach(col -> mapAlias.put(col.getAlias().getId().toLowerCase(), col));

        for (FieldKey field : fields)
        {
            if (null != field && !ret.containsKey(field))
            {
                ColumnInfo column = getColumn(manager, table, columnMap, field);
                if (column != null)
                    ret.put(field, column);
                else if (null == field.getParent())
                {
                    column = mapAlias.get(field.getName().toLowerCase());
                    if (column != null)
                        ret.put(field, column);
                }
            }
        }

        assert Table.checkAllColumns(table, ret.values(), "QueryServiceImpl.getColumns() ret", true);

        return ret;
    }

    @Override
    public List<DisplayColumn> getDisplayColumns(@NotNull TableInfo table, Collection<Entry<FieldKey, Map<CustomView.ColumnProperty, String>>> fields)
    {
        List<DisplayColumn> ret = new ArrayList<>();
        Set<FieldKey> fieldKeys = new HashSet<>();

        for (Entry<FieldKey, ?> entry : fields)
            fieldKeys.add(entry.getKey());

        Map<FieldKey, ColumnInfo> columns = getColumns(table, fieldKeys);

        for (Entry<FieldKey, Map<CustomView.ColumnProperty, String>> entry : fields)
        {
            FieldKey fieldKey = entry.getKey();
            ColumnInfo column = columns.get(fieldKey);

            if (column == null)
                continue;

            DisplayColumn displayColumn = column.getRenderer();
            String caption = entry.getValue().get(CustomViewInfo.ColumnProperty.columnTitle);

            if (caption != null)
                displayColumn.setCaption(caption);

            ret.add(displayColumn);
        }

        return ret;
    }

    @Override
    public Collection<ColumnInfo> ensureRequiredColumns(@NotNull TableInfo table, @NotNull Collection<ColumnInfo> columns,
                                                        @Nullable Filter filter, @Nullable Sort sort, @Nullable Set<FieldKey> unresolvedColumns)
    {
        return ensureRequiredColumns(table, columns, filter, sort, unresolvedColumns, new HashMap<>());
    }

    // mapping may include multiple fieldkeys pointing at same columninfo (see ColumnInfo.resolveColumn());
    public List<ColumnInfo> ensureRequiredColumns(@NotNull TableInfo table, @NotNull Collection<ColumnInfo> columns, @Nullable Filter filter,
                                                   @Nullable Sort sort, @Nullable Set<FieldKey> unresolvedColumns,
                                                   Map<FieldKey, ColumnInfo> columnMap /* IN/OUT */)
    {
        AliasManager manager = new AliasManager(table, columns);

        /* What is the difference between ret and columnMap?
         *   "ret" is the list of columns that needs to be selected, while columnMap may include some
         *   additional "intermediate" lookup columns.  For instance, if you select A, and A/B/C,
         *   then columnMap will end up with A/B.
         */
        LinkedHashMap<FieldKey, ColumnInfo> ret = new LinkedHashMap<>();
        for (ColumnInfo column : columns)
        {
            columnMap.putIfAbsent(column.getFieldKey(), column);
            ret.putIfAbsent(column.getFieldKey(), column);
        }

        // Add container column if needed
        ColumnInfo containerColumn = table.getColumn("Container");
        if (null != containerColumn && !columnMap.containsKey(containerColumn.getFieldKey()) && containerColumn.isRequired())
        {
            columnMap.put(FieldKey.fromString("Container"), containerColumn);
            ret.putIfAbsent(containerColumn.getFieldKey(), containerColumn);
        }

        // foreign keys
        // pass one - collect columns with foreign keys
        Map<FieldKey, ColumnInfo> columnsWithLookups = new TreeMap<>();
        for (ColumnInfo column : columns)
        {
            FieldKey fkOuter = column.getFieldKey();
            while (null != (fkOuter = fkOuter.getParent()))
            {
                if (columnsWithLookups.containsKey(fkOuter))
                    break;
                ColumnInfo colOuter = columnMap.get(fkOuter);
                if (null != colOuter && null != colOuter.getFk())
                    columnsWithLookups.put(fkOuter, colOuter);
            }
        }
        // pass two - get suggested columns
        for (ColumnInfo column : columnsWithLookups.values())
        {
            ForeignKey foreignKey = column.getFk();
            Set<FieldKey> set = foreignKey.getSuggestedColumns();
            if (null == set)
                continue;
            for (FieldKey fieldKey : set)
            {
                ColumnInfo col = resolveFieldKey(fieldKey, table, columnMap, unresolvedColumns, manager, null);
                if (col != null)
                    ret.putIfAbsent(col.getFieldKey(),col);
            }
        }


        if (filter != null)
        {
            // Map fields to the single-field clauses that reference them, so resolveFieldKey() can detect a clause
            // whose array-ness no longer matches its column (GitHUb Issue 946).
            Map<FieldKey, List<SimpleFilter.FilterClause>> clausesByField = new HashMap<>();
            if (filter instanceof SimpleFilter simpleFilter)
            {
                for (SimpleFilter.FilterClause clause : simpleFilter.getClauses())
                {
                    if (clause.getFieldKeys().size() == 1) // GitHub Issue 929: Clauses spanning multiple fields (e.g. the "Q" search clause, which references every searchable column) are deliberately excluded here
                        clausesByField.computeIfAbsent(clause.getFieldKeys().get(0), k -> new ArrayList<>()).add(clause);
                }
            }

            for (FieldKey fieldKey : filter.getWhereParamFieldKeys())
            {
                ColumnInfo col = resolveFieldKey(fieldKey, table, columnMap, unresolvedColumns, manager, clausesByField.get(fieldKey));
                if (col != null)
                    ret.putIfAbsent(col.getFieldKey(), col);
            }
        }

        if (sort != null)
        {
            for (Sort.SortField field : sort.getSortList())
            {
                ColumnInfo col = resolveFieldKey(field.getFieldKey(), table, columnMap, unresolvedColumns, manager, null);
                if (col != null)
                {
                    ret.putIfAbsent(col.getFieldKey(),col);
                    resolveSortColumns(col, columnMap, manager, ret, false);
                }
                //the column might be displayed, but also used as a sort.  if so, we need to ensure we include sortFieldKeys
                else if (columnMap.containsKey(field.getFieldKey()))
                {
                    resolveSortColumns(columnMap.get(field.getFieldKey()), columnMap, manager, ret, true);
                }
            }
        }

        if (unresolvedColumns != null && !unresolvedColumns.isEmpty())
        {
            LOG.debug("Unable to resolve the following columns on table {}: {}", table.getName(), unresolvedColumns);

            for (FieldKey field : unresolvedColumns)
            {
                if (filter instanceof SimpleFilter simpleFilter)
                {
                    simpleFilter.deleteConditions(field);
                }

                if (sort != null)
                    sort.deleteSortColumn(field);
            }
        }

        return new ArrayList<>(ret.values());
    }

    private void resolveSortColumns(ColumnInfo col, Map<FieldKey, ColumnInfo> columnMap, AliasManager manager,
                                                     LinkedHashMap<FieldKey,ColumnInfo> ret, boolean addSortKeysOnly)
    {
        if (col.getSortFieldKeys() != null || null != col.getMvColumnName())
        {
            List<ColumnInfo> toAdd = new ArrayList<>();
            List<FieldKey> sortFieldKeys = new ArrayList<>();
            if (null != col.getSortFieldKeys())
                sortFieldKeys.addAll(col.getSortFieldKeys());
            if (null != col.getMvColumnName())
                sortFieldKeys.add(col.getMvColumnName());

            for (FieldKey key : sortFieldKeys)
            {
                ColumnInfo sortCol = resolveFieldKey(key, col.getParentTable(), columnMap, null, manager, null);
                if (sortCol != null)
                {
                    toAdd.add(sortCol);
                }
                else
                {
                    // if we cannot find the sortCols, which could occur if we have a Query over a raw table,
                    // default to the raw value
                    toAdd.clear();
                    if (!columnMap.containsKey(col.getFieldKey()))
                        toAdd.add(col);

                    break;
                }
            }

            toAdd.forEach(c -> {
                ret.putIfAbsent(c.getFieldKey(), c);
                columnMap.putIfAbsent(c.getFieldKey(), c);
            });
        }
        else
        {
            if (!addSortKeysOnly)
            {
                ret.putIfAbsent(col.getFieldKey(),col);
                columnMap.putIfAbsent(col.getFieldKey(), col);
            }
        }
    }

    private ColumnInfo resolveFieldKey(FieldKey fieldKey, TableInfo table, Map<FieldKey, ColumnInfo> columnMap, Set<FieldKey> unresolvedColumns, AliasManager manager, @Nullable List<SimpleFilter.FilterClause> filterClauses)
    {
        if (fieldKey == null) // TODO: Can this resolve "selectionMethods/selectionMethodId$Sname"?
            return null;

        // This could be made more general, but I don't think there's a need.  To reduce testing
        // just handle expObject() for now, instead of table methods more generally.
        // Also, we could just expose "objectid" column on all of the experiment tables.
        if (fieldKey.equals(expObjectIdFieldKey) && table instanceof ExpTable<?> expTable)
        {
            ColumnInfo expObjectColumn = expTable.getExpObjectColumn();
            if (null != expObjectColumn)
            {
                ((MutableColumnInfo) expObjectColumn).setFieldKey(expObjectIdFieldKey);
                columnMap.put(expObjectIdFieldKey, expObjectColumn);
                return expObjectColumn;
            }
            if (unresolvedColumns != null)
                unresolvedColumns.add(new FieldKey(null, "expObject()"));
            return null;
        }

        ColumnInfo column = getColumn(manager, table, columnMap, fieldKey);

        if (column != null)
        {
            assert Table.checkColumn(table, column, "ensureRequiredColumns():");
            assert fieldKey.getTable() == null || columnMap.containsKey(fieldKey);

            if (filterClauses != null)
            {
                boolean isArrayColumn = column.getJdbcType() == JdbcType.ARRAY;
                for (SimpleFilter.FilterClause clause : filterClauses)
                {
                    boolean isArrayFilter = clause instanceof CompareType.ArrayClause;
                    boolean invalidArrayFilter = (isArrayFilter && !isArrayColumn) || (!isArrayFilter && isArrayColumn);
                    if (invalidArrayFilter)
                    {
                        if (unresolvedColumns != null)
                            unresolvedColumns.add(fieldKey);
                        return column; // return column, but mark as unresolvedColumns to drop filters
                    }
                }
            }

            // getColumn() might return a column with a different field key than we asked for!
            if (!column.getFieldKey().equals(fieldKey))
            {
                if (columnMap.containsKey(column.getFieldKey()))
                    columnMap.put(fieldKey, columnMap.get(column.getFieldKey()));
            }

            return column;
        }
        else
        {
            if (unresolvedColumns != null)
                unresolvedColumns.add(fieldKey);
        }

        return null;
    }

    /** A cancelled request must unwind; swallowing its exception lifts the thread's connection ban and makes the schema look missing */
    private static boolean isRequestCancelled(Exception e)
    {
        return e instanceof AbortedRequestException || RequestCancellation.getSource(Thread.currentThread()) != null;
    }

    public Map<String, UserSchema> getExternalSchemas(User user, Container c)
    {
        Map<String, UserSchema> ret = new HashMap<>();
        List<ExternalSchemaDef> defs = QueryManager.get().getExternalSchemaDefs(c);

        for (ExternalSchemaDef def : defs)
        {
            try
            {
                UserSchema schema = ExternalSchema.get(user, c, def);
                ret.put(def.getUserSchemaName(), schema);
            }
            catch (Exception e)
            {
                if (isRequestCancelled(e))
                    throw e;
                LOG.warn("Could not load schema {} from {}", def.getSourceSchemaName(), def.getDataSource(), e);
            }
        }

        return ret;
    }

    public UserSchema getExternalSchema(User user, Container c, String name)
    {
        ExternalSchemaDef def = QueryManager.get().getExternalSchemaDef(c, name);

        if (null != def)
        {
            try
            {
                return ExternalSchema.get(user, c, def);
            }
            catch (Exception e)
            {
                if (isRequestCancelled(e))
                    throw e;
                LOG.warn("Could not load schema {} from {}", def.getSourceSchemaName(), def.getDataSource(), e);
            }
        }

        return null;
    }

    public Map<String, UserSchema> getLinkedSchemas(User user, Container c)
    {
        Map<String, UserSchema> ret = new HashMap<>();
        List<LinkedSchemaDef> defs = QueryManager.get().getLinkedSchemaDefs(c);

        for (LinkedSchemaDef def : defs)
        {
            try
            {
                UserSchema schema = LinkedSchema.get(user, c, def);
                if (schema != null)
                    ret.put(def.getUserSchemaName(), schema);
            }
            catch (Exception e)
            {
                if (isRequestCancelled(e))
                    throw e;
                LOG.error("Error creating linked schema {}", def.getUserSchemaName(), e);
            }
        }

        return ret;
    }

    @Override
    public UserSchema getLinkedSchema(User user, Container c, String name)
    {
        LinkedSchemaDef def = QueryManager.get().getLinkedSchemaDef(c, name);

        if (null != def)
        {
            try
            {
                return LinkedSchema.get(user, c, def);
            }
            catch (Exception e)
            {
                if (isRequestCancelled(e))
                    throw e;
                LOG.error("Error creating linked schema {}", def.getUserSchemaName(), e);
            }
        }

        return null;
    }

    @Override
    public UserSchema createLinkedSchema(User user, Container c, String name, String sourceContainerId, String sourceSchemaName,
                                         String metadata, String tables, String template)
    {
        LinkedSchemaDef def = new LinkedSchemaDef();
        def.setContainer(c.getId());
        def.setUserSchemaName(name);
        def.setDataSource(sourceContainerId);
        def.setSourceSchemaName(sourceSchemaName);
        def.setMetaData(metadata);
        def.setTables(tables);
        def.setSchemaTemplate(template);
        LinkedSchemaDef newDef = QueryManager.get().insertLinkedSchema(user, def);
        return LinkedSchema.get(user, c, newDef);
    }

    @Override
    public void deleteLinkedSchema(User user, Container c, String name)
    {
        try
        {
            QueryManager.get().deleteLinkedSchema(c, name);
        }
        catch (Exception e)
        {
            LOG.error("Error deleting linked schema {}", name, e);
        }
    }

    public TemplateSchemaType getSchemaTemplate(Container c, String templateName)
    {
        if (templateName == null)
            return null;

        for (Module module : c.getActiveModules())
        {
            Resource schemasDir = module.getModuleResource(QueryService.MODULE_SCHEMAS_PATH);
            if (schemasDir != null && schemasDir.isCollection())
            {
                for (Resource resource : schemasDir.list())
                {
                    String name = resource.getName();
                    if (name.endsWith(QueryService.SCHEMA_TEMPLATE_EXTENSION) && templateName.equalsIgnoreCase(name.substring(0, name.length() - SCHEMA_TEMPLATE_EXTENSION.length())))
                    {
                        try (InputStream is = resource.getInputStream())
                        {
                            TemplateSchemaDocument doc = TemplateSchemaDocument.Factory.parse(is);
                            XmlBeansUtil.validateXmlDocument(doc, resource.getName());
                            return doc.getTemplateSchema();
                        }
                        catch (XmlException | XmlValidationException | IOException e)
                        {
                            LOG.error("Skipping '{}' schema template file: {}", name, e.getMessage());
                        }
                    }
                }
            }
        }

        return null;
    }

    /**
     * Get list of available schema template XML files for the Container's active modules.
     * @return Map of template name -> (template name, template xml)
     */
    public Map<String, TemplateSchemaType> getSchemaTemplates(Container c)
    {
        Map<String, TemplateSchemaType> ret = new HashMap<>();
        for (Module module : c.getActiveModules())
        {
            Resource schemasDir = module.getModuleResource(QueryService.MODULE_SCHEMAS_PATH);
            if (schemasDir != null && schemasDir.isCollection())
            {
                for (Resource resource : schemasDir.list())
                {
                    String name = resource.getName();
                    if (name.endsWith(QueryService.SCHEMA_TEMPLATE_EXTENSION))
                    {
                        name = name.substring(0, name.length() - QueryService.SCHEMA_TEMPLATE_EXTENSION.length());
                        try (InputStream is = resource.getInputStream())
                        {
                            TemplateSchemaDocument doc = TemplateSchemaDocument.Factory.parse(is);
                            XmlBeansUtil.validateXmlDocument(doc, resource.getName());
                            TemplateSchemaType template = doc.getTemplateSchema();
                            ret.put(name, template);
                        }
                        catch (XmlException e)
                        {
                            LOG.error("Skipping '{}' schema template file: {}", name, XmlBeansUtil.getErrorMessage(e));
                        }
                        catch (XmlValidationException e)
                        {
                            StringBuilder sb = new StringBuilder();
                            sb.append("Skipping '").append(name).append("' schema template file:\n");
                            for (XmlError err : e.getErrorList())
                                sb.append("  ").append(XmlBeansUtil.getErrorMessage(err)).append("\n");
                            LOG.error(sb.toString());
                        }
                        catch (IOException e)
                        {
                            LOG.error("Skipping '{}' schema template file: {}", name, e.getMessage());
                        }
                    }
                }
            }
        }

        return ret;
    }

    public JSONObject schemaTemplateJson(String name, TemplateSchemaType template)
    {
        JSONObject templateJson = new JSONObject();
        templateJson.put("name", name);
        templateJson.put("sourceSchemaName", template.getSourceSchemaName());

        String[] tables = new String[0];
        if (template.isSetTables())
            tables = template.getTables().getTableNameArray();
        templateJson.put("tables", tables);
        templateJson.put("metadata", template.getMetadata());
        return templateJson;
    }

    @Override
    public UserSchema createSimpleUserSchema(String name, @Nullable String description, User user, Container container, DbSchema schema)
    {
        if (null == schema)
            throw new NotFoundException("DB Schema does not exist.");

        if (description == null)
        {
            description = schema.getDescription();
        }

        return new SimpleUserSchema(name, description, user, container, schema);
    }

    @Override
    public List<ColumnInfo> getDefaultVisibleColumnInfos(List<ColumnInfo> columns)
    {
        List<ColumnInfo> ret = new ArrayList<>(columns.size());

        for (ColumnInfo column : columns)
        {
            if (column.isHidden())
                continue;

            if (column.isUnselectable())
                continue;

            // #35181: indicator won't show up when explicitly requested from executeSql. Removing this old check solves this.
            //    if (column.isMvIndicatorColumn())
            //        continue;

            ret.add(column);
        }

        return ret;
    }

    @Override
    public List<FieldKey> getDefaultVisibleColumns(List<ColumnInfo> columns)
    {
        List<FieldKey> ret = new ArrayList<>();

        for (ColumnInfo column : getDefaultVisibleColumnInfos(columns))
        {
            ret.add(FieldKey.fromParts(column.getName()));
        }

        return ret;
    }

    @Override
    public Collection<TableType> findMetadataOverride(UserSchema schema, String tableName, boolean customQuery, boolean allModules, @NotNull Collection<QueryException> errors, Path dir)
    {
        Collection<QueryDef> queryDefs = findMetadataOverrideImpl(schema, tableName, customQuery, allModules, dir);
        if (queryDefs == null)
            return null;

        Collection<TableType> tableTypes = new ArrayList<>();
        for (QueryDef queryDef : queryDefs)
        {
            TablesDocument doc = queryDef.getParsedMetadata().getTablesDocument(errors);
            if (doc != null)
            {
                TablesType tables = doc.getTables();
                if (tables != null && tables.sizeOfTableArray() > 0)
                    tableTypes.add(tables.getTableArray(0));
            }
        }

        return tableTypes;
    }

    @Override
    public TableType parseMetadata(String metadataXML, Collection<QueryException> errors)
    {
        QueryDef def = new QueryDef();
        def.setMetaData(metadataXML);
        TablesDocument doc = def.getParsedMetadata().getTablesDocument(errors);
        if (doc != null)
        {
            TablesType tables = doc.getTables();
            if (tables != null && tables.sizeOfTableArray() > 0)
                return tables.getTableArray(0);
        }

        return null;
    }

    @Override
    public void saveCalculatedFieldsMetadata(String schemaName, String queryName, @Nullable String updatedQueryName, List<? extends GWTPropertyDescriptor> fields, boolean hasExistingFields, User user, Container container) throws MetadataUnavailableException
    {
        List<MetadataColumnJSON> calcFields = new ArrayList<>();
        for (GWTPropertyDescriptor field : fields)
            calcFields.add(new MetadataColumnJSON(field));

        if (!calcFields.isEmpty() || hasExistingFields)
            MetadataTableJSON.saveMetadata(schemaName, queryName, updatedQueryName, calcFields, false, true, user, container);
    }

    // Use a WeakHashMap to cache QueryDefs. This means that the cache entries will only be associated directly
    // with the exact same UserSchema instance, regardless of whatever UserSchema.equals() returns. This means
    // that the scope of the cache is very limited, and this is a very conservative cache.
    private final Map<ObjectIdentityCacheKey, WeakReference<Map<String, List<QueryDef>>>> _metadataCache = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Hides whatever the underlying key might do for .equals() and .hashCode() and instead relies on pointer equality
     */
        private record ObjectIdentityCacheKey(Object _object, boolean _customQuery, boolean _allModules, Path _dir)
        {
            @Override
            public boolean equals(Object o)
            {
                if (this == o) return true;
                if (o == null || getClass() != o.getClass()) return false;

                ObjectIdentityCacheKey that = (ObjectIdentityCacheKey) o;

                if (_allModules != that._allModules) return false;
                if (_customQuery != that._customQuery) return false;
                if (!Objects.equals(_dir, that._dir)) return false;
                return that._object == _object;
            }

            @Override
            public int hashCode()
            {
                int result = System.identityHashCode(_object);
                result = 31 * result + (_customQuery ? 1 : 0);
                result = 31 * result + (_allModules ? 1 : 0);
                result = 31 * result + (_dir != null ? _dir.hashCode() : 0);
                return result;
            }
        }

    /**
     * Finds metadata overrides for the given schema and table and returns them in application order.
     * For now, a maximum of two metadata xml overrides will be returned:
     *
     * 1) The first metadata "<code>queries/&lt;schemaName&gt;/&lt;tableName&gt;.qview.xml</code>" file found from the
     * set of active (or all) modules, based on reverse dependency order.
     * 2) The first metadata xml found in the database searching up the container hierarchy plus shared.
     */
    // BUGBUG: Should we look in the session queries for metadata overrides?
    @Nullable
    public List<QueryDef> findMetadataOverrideImpl(UserSchema schema, String tableName, boolean customQuery, boolean allModules, @Nullable Path dir)
    {
        ObjectIdentityCacheKey schemaCacheKey = new ObjectIdentityCacheKey(schema, customQuery, allModules, dir);
        WeakReference<Map<String, List<QueryDef>>> ref = _metadataCache.get(schemaCacheKey);
        Map<String, List<QueryDef>> queryDefs = ref == null ? null : ref.get();
        if (queryDefs == null)
        {
            queryDefs = new CaseInsensitiveHashMap<>();
            ref = new WeakReference<>(queryDefs);
            _metadataCache.put(schemaCacheKey, ref);
        }

        // Check if we've already cached the QueryDef for this specific UserSchema object
        if (queryDefs.containsKey(tableName))
        {
            return queryDefs.get(tableName);
        }

        // Collect metadata xml in application order
        List<QueryDef> defs = new ArrayList<>();

        // 1) Module query metadata
        QueryDef moduleQueryDef = findMetadataOverrideInModules(schema, tableName, allModules, dir);
        if (moduleQueryDef != null)
            defs.add(moduleQueryDef);

        // 2) User created query metadata
        QueryDef databaseQueryDef = findMetadataOverrideInDatabase(schema, tableName, customQuery);
        if (databaseQueryDef != null)
            defs.add(databaseQueryDef);

        if (defs.isEmpty())
        {
            queryDefs.put(tableName, null);
            return null;
        }
        else
        {
            List<QueryDef> ret = Collections.unmodifiableList(defs);
            queryDefs.put(tableName, ret);
            return ret;
        }
    }

    public QueryDef findMetadataOverrideInDatabase(UserSchema schema, String tableName, boolean customQuery)
    {
        String schemaName = schema.getSchemaPath().toString();
        Container container = schema.getContainer();
        QueryDef queryDef;
        do
        {
            // Look up the folder hierarchy to try to find an override
            queryDef = QueryManager.get().getQueryDef(container, schemaName, tableName, customQuery);
            if (queryDef != null && (customQuery || queryDef.getMetaData() != null))
            {
                return queryDef;
            }
            container = container.getParent();
        }
        while (null != container && !container.isRoot());

        // Try the shared container too
        queryDef = QueryManager.get().getQueryDef(ContainerManager.getSharedContainer(), schemaName, tableName, customQuery);
        if (queryDef != null && queryDef.getMetaData() != null)
        {
            return queryDef;
        }

        return null;
    }

    private Path createSchemaPath(SchemaKey schemaKey)
    {
        if (schemaKey == null)
        {
            return QueryService.MODULE_QUERIES_PATH;
        }
        List<String> subDirs = new ArrayList<>(schemaKey.size() + 1);
        subDirs.add(QueryService.MODULE_QUERIES_DIRECTORY);
        subDirs.addAll(schemaKey.getParts());
        // TODO: Schema names can contains slashes (e.g. assay names)
        // TODO: Not sure how the callers deal with this, when they map these into file-system directories.
        // TODO: We could throw IllegalArgument and let the caller handle it.
        return new Path(subDirs.toArray(new String[0]));
    }

    // Look for file-based definitions in modules
    public @Nullable QueryDef findMetadataOverrideInModules(@NotNull UserSchema schema, @NotNull String tableName, boolean allModules, @Nullable Path dir)
    {
        if (dir == null)
        {
            dir = createSchemaPath(schema.getSchemaPath());
        }

        return findMetadataOverrideInModules(schema.getContainer(), schema.getUser(), schema.getSchemaPath(), tableName, allModules, dir)
                .findFirst().orElse(null);
    }

    // Look for file-based definitions in modules
    private Stream<QueryDef> findMetadataOverrideInModules(Container c, User user, @Nullable SchemaKey schemaPath, @Nullable String tableName, boolean allModules, @Nullable Path dir)
    {
        if (dir == null && schemaPath != null)
        {
            dir = createSchemaPath(schemaPath);
        }
        Objects.requireNonNull(dir, "dir or schemaPath required");
        final Path path = dir;

        Collection<Module> modules = allModules ? ModuleLoader.getInstance().orderModules(ModuleLoader.getInstance().getModules()) : c.getActiveModules(user);

        Stream<ModuleQueryMetadataDef> metadataDefs = modules.stream()
                .flatMap(module -> MODULE_QUERY_METADATA_DEF_CACHE.getResourceMap(module).get(path).stream());

        // if tableName specified, filter to the metadata that match
        if (tableName != null)
        {
            metadataDefs = metadataDefs.filter(metadata -> tableName.equalsIgnoreCase(metadata.getName()));
        }

        return metadataDefs.map(metadata -> metadata.toQueryDef(c, schemaPath));
    }


    private static class QueryMetaDataDefResourceCacheHandler implements ModuleResourceCacheHandler<MultiValuedMap<Path, ModuleQueryMetadataDef>>
    {
        @Override
        public MultiValuedMap<Path, ModuleQueryMetadataDef> load(Stream<? extends Resource> resources, Module module)
        {
            return unmodifiable(resources
                    .filter(getFilter(ModuleQueryDef.META_FILE_EXTENSION))
                    .map(ModuleQueryMetadataDef::new)
                    .collect(LabKeyCollectors.toMultiValuedMap(def -> def.getPath().getParent(), def -> def)));
        }
    }

    @Override
    public void registerPassthroughMethod(String name, @Nullable String declaringSchemaName, JdbcType returnType, int minArguments, int maxArguments)
    {
        registerPassthroughMethod(name, declaringSchemaName, returnType, minArguments, maxArguments, QueryManager.get().getDbSchema().getSqlDialect());
    }

    @Override
    public void registerPassthroughMethod(String name, @Nullable String declaringSchemaName, JdbcType returnType, int minArguments, int maxArguments, SqlDialect dialect)
    {
        Method.addPassthroughMethod(name, declaringSchemaName, returnType, minArguments, maxArguments, dialect);
    }

    @Override
    public void registerMethod(String name, MethodInfo info, JdbcType returnType, int minArgs, int maxArgs)
    {
        Method.addMethod(name, info, returnType, minArgs, maxArgs);
    }

    @Override
    public TableInfo createTable(QuerySchema schema, String sql, @Nullable Map<String, TableInfo> tableMap, boolean strictColumnList)
    {
        Query q = new Query(schema);
        q.setStrictColumnList(strictColumnList);
        q.setTableMap(tableMap);
        q.parse(sql);

        return getSelectBuilder(q).getTableInfo();
    }

    @Override
    public void bindNamedParameters(SQLFragment frag, @Nullable Map<String, Object> in)
    {
        Map<String, Object> parameterMap = null == in ? Collections.emptyMap() :
                in instanceof CaseInsensitiveHashMap ? in :
                        new CaseInsensitiveHashMap<>(in);

        for (Pair<SQLFragment, Integer> paramWithFragment : frag.getParamsWithFragments())    // list contains params from any CTEs
        {
            SQLFragment paramFragment = paramWithFragment.getKey();
            Integer paramIndex = paramWithFragment.getValue();
            if (null == paramIndex)
                throw new IllegalStateException("Unexpected null param index.");
            Object o = paramFragment.getParamsNoCTEs().get(paramIndex);
            if (!(o instanceof ParameterDecl p))
                continue;

            String name = p.getName();
            Object value = p.getDefault();
            boolean required = p.isRequired();
            boolean provided = null != value;

            if (parameterMap.containsKey(name))
            {
                value = parameterMap.get(p.getName());
                if (value instanceof String && ((String) value).isEmpty())
                    value = null;
                provided = true;
            }

            if (required && !provided)
            {
                continue; // maybe someone else will bind it....
            }

            try
            {
                Object converted = p.getJdbcType().convert(value);
                paramFragment.set(paramIndex, new Parameter.TypedValue(converted, p.getJdbcType()));
            }
            catch (ConversionException e)
            {
                SQLParameterException paramException = new SQLParameterException(ConvertHelper.getStandardConversionErrorMessage(value, p.getName(), p.getJdbcType().getJavaClass()));
                ExceptionUtil.decorateException(paramException, ExceptionUtil.ExceptionInfo.SkipMothershipLogging, "true", true);
                throw new RuntimeSQLException(paramException);
            }
        }
    }

    // verify that named parameters have been bound
    @Override
    public void validateNamedParameters(SQLFragment frag)
    {
        for (Object o : frag.getParams())
        {
            if (o instanceof ParameterDecl p)
                throw new NamedParameterNotProvided(p.getName());
        }
    }

    @Override
    public SelectBuilder getSelectBuilder(TableInfo table)
    {
        return new SelectBuilderImpl(table);
    }

    public SelectBuilder getSelectBuilder(Query query)
    {
        return new SelectBuilderImpl(query);
    }

    @Override
    public SelectBuilder getSelectBuilder(QuerySchema schema, String sql)
    {
        return getSelectBuilder(schema, sql, false);
    }

    @Override
    public SelectBuilder getSelectBuilder(QuerySchema schema, String sql, boolean strictColumnList)
    {
        return getSelectBuilder(schema, sql, strictColumnList, null);
    }

    @Override
    public SelectBuilder getSelectBuilder(QuerySchema schema, String sql, boolean strictColumnList, @Nullable Map<String, TableInfo> tableMap)
    {
        Query q = new Query(schema);
        q.setStrictColumnList(strictColumnList);
        q.setTableMap(tableMap);
        q.parse(sql);
        return getSelectBuilder(q);
    }


    class SelectBuilderImpl implements SelectBuilder
    {
        final TableInfo table;
        final Query query;
        Collection<ColumnInfo> columns;
        Filter filter;
        Sort sort;
        int maxRows = Table.ALL_ROWS;
        long offset = Table.NO_OFFSET;
        boolean forceSort = false;
        QueryLogging queryLogging = new QueryLogging();
        boolean distinct = false;
        boolean jdbcCaching = false;

        SelectBuilderImpl(TableInfo table)
        {
            this.table = table;
            this.query = null;
        }

        SelectBuilderImpl(Query query)
        {
            this.query = query;

            if (!query.getParseErrors().isEmpty())
                throw query.getParseErrors().getFirst();

            this.table = query.getTableInfo();

            if (!query.getParseErrors().isEmpty())
                throw query.getParseErrors().getFirst();
        }

        @Override
        public SelectBuilder columns(Collection<ColumnInfo> columns)
        {
            this.columns = columns;
            return this;
        }

        @Override
        public SelectBuilder filter(Filter filter)
        {
            this.filter = filter;
            return this;
        }

        @Override
        public SelectBuilder sort(Sort sort)
        {
            this.sort = sort;
            return this;
        }

        @Override
        public SelectBuilder maxRows(int maxRows)
        {
            this.maxRows = maxRows;
            return this;
        }

        @Override
        public SelectBuilder offset(long offset)
        {
            this.offset = offset;
            return this;
        }

        @Override
        public SelectBuilder forceSort(boolean b)
        {
            this.forceSort = b;
            return this;
        }

        @Override
        public SelectBuilder queryLogging(QueryLogging queryLogging)
        {
            this.queryLogging = queryLogging;
            return this;
        }

        @Override
        public SelectBuilder distinct(boolean b)
        {
            this.distinct = b;
            return this;
        }

        @Override
        public SelectBuilder jdbcCaching(boolean jdbcCaching)
        {
            this.jdbcCaching = jdbcCaching;
            return this;
        }

        @Override
        public SQLFragment buildSqlFragment()
        {
            if (null == queryLogging)
                queryLogging = QueryLogging.emptyQueryLogging();

            if (null == columns || columns.isEmpty())
                columns = table.getColumns();

            var query = new Query(table.getUserSchema());
            var selectView = QuerySelectView.create(query, table, columns, filter, sort, maxRows, offset, forceSort, queryLogging, distinct);
            return selectView.getSql();
        }

        @Override
        public SqlSelector buildSqlSelector(@NotNull Map<String, Object> parameters)
        {
            SQLFragment sql = buildSqlFragment();
            bindNamedParameters(sql, parameters);
            validateNamedParameters(sql);
            QueryLogging queryLogging = getQueryLogging();
            return new SqlSelector(table.getSchema().getScope(), sql, queryLogging);
        }

        @Override
        public Results select(boolean labkeyCachedResultSet, @NotNull Map<String, Object> parameters)
        {
            SqlSelector selector = buildSqlSelector(parameters).setJdbcCaching(jdbcCaching);
            ResultSet rs = selector.getResultSet(labkeyCachedResultSet, labkeyCachedResultSet);

            // Keep track of whether we've successfully created the ResultSetImpl to return. If not, we should
            // close the underlying ResultSet before returning since it won't be accessible anywhere else
            boolean success = false;
            try
            {
                ResultsImpl result = new ResultsImpl(rs, columns);
                success = true;
                return result;
            }
            finally
            {
                if (!success)
                {
                    ResultSetUtil.close(rs);
                }
            }
        }

        public TableInfo getTable()
        {
            return table;
        }

        @Override
        public QueryLogging getQueryLogging()
        {
            return queryLogging;
        }

        @Override
        public TableInfo getTableInfo()
        {
            return table;
        }
    }

    @Override
    public MutableColumnInfo createQueryExpressionColumn(TableInfo table, FieldKey key, String labKeySql, ColumnType columnType)
    {
        return new CalculatedExpressionColumn(table, key, labKeySql, columnType);
    }

    @Override
    public MutableColumnInfo createQueryExpressionColumn(TableInfo table, FieldKey key, FieldKey wrapped, ColumnType columnType)
    {
        // TODO short-circuit parsing/binding in this code path
        return new CalculatedExpressionColumn(table, key, LabKeySql.quoteIdentifier(wrapped.getName()), columnType);
    }

     /** Compute and set the metadata for this column based on the source expression and the xml override */
    @Override
    public void bindQueryExpressionColumn(ColumnInfo col, Map<FieldKey,ColumnInfo> columns, boolean validateOnly, @Nullable Set<FieldKey> referencedKeys) throws QueryParseException
    {
        if (!(col instanceof CalculatedExpressionColumn calc))
            throw new IllegalStateException();
        if (validateOnly || null != referencedKeys)
            calc.validate(columns, referencedKeys);
        if (!validateOnly)
            calc.computeMetaData(columns);
    }

    public record CalculatedColumnParseResult(JdbcType jdbcType, Set<FieldKey> requiredColumns) { }

    public CalculatedColumnParseResult parseCalculatedColumn(
        Container container,
        User user,
        String expression,
        Map<FieldKey, JdbcType> columnMap,
        @Nullable List<FieldKey> phiColumns
    ) throws QueryException
    {
        var schema = DefaultSchema.get(user, container).getUserSchema("core");
        var table = new VirtualTable<>(schema.getDbSchema(), "EXPR", schema){};
        ColumnInfo calculatedCol = createQueryExpressionColumn(table, new FieldKey(null, "expr"), expression, null);
        Map<FieldKey, ColumnInfo> columns = new HashMap<>();

        for (var entry : columnMap.entrySet())
        {
            BaseColumnInfo entryCol = new BaseColumnInfo(entry.getKey(), entry.getValue());
            // bindQueryExpressionColumn has a check that restricts PHI columns from being used in expressions,
            // so we need to set the PHI level to something other than NotPHI on these fake BaseColumnInfo objects
            if (phiColumns != null && phiColumns.contains(entry.getKey()))
                entryCol.setPHI(PHI.PHI);
            columns.put(entry.getKey(), entryCol);
            table.addColumn(entryCol);
        }

        // TODO: calculating jdbcType still uses calculatedCol.getParentTable().getColumns()
        var requiredColumns = new HashSet<FieldKey>();
        bindQueryExpressionColumn(calculatedCol, columns, false, requiredColumns);
        var jdbcType = calculatedCol.getJdbcType();

        return new CalculatedColumnParseResult(jdbcType, requiredColumns);
    }

    @Override
    public void addCompareType(CompareType type)
    {
        COMPARE_TYPES.forEach(ct -> {
            if (type.name().equalsIgnoreCase(ct.name()))
                throw new IllegalArgumentException("CompareType with name '" + ct.name() + "' already registered");

            if (type.getScriptName().equalsIgnoreCase(ct.getScriptName()))
                throw new IllegalArgumentException("CompareType with script name '" + ct.getScriptName() + "' already registered");

            if (type.getPreferredUrlKey().equalsIgnoreCase(ct.getPreferredUrlKey()))
                throw new IllegalArgumentException("CompareType with URL key '" + ct.getPreferredUrlKey() + "' already registered");

            if (type.getDisplayValue().equalsIgnoreCase(ct.getDisplayValue()))
                throw new IllegalArgumentException("CompareType with display value '" + ct.getDisplayValue() + "' already registered");
        });
        COMPARE_TYPES.add(type);
    }

    @Override
    public Collection<CompareType> getCompareTypes()
    {
        return Collections.unmodifiableCollection(COMPARE_TYPES);
    }

    @Override
    public void addQueryListener(QueryChangeListener listener)
    {
        QueryManager.get().addQueryListener(listener);
    }

    @Override
    public void removeQueryListener(QueryChangeListener listener)
    {
        QueryManager.get().removeQueryListener(listener);
    }

    @Override
    public void addCustomViewListener(CustomViewChangeListener listener)
    {
        QueryManager.get().addCustomViewListener(listener);
    }

    @Override
    public void removeCustomViewListener(CustomViewChangeListener listener)
    {
        QueryManager.get().removeCustomViewListener(listener);
    }

    @Override
    public void registerSchemaLinkAction(@NotNull Class<? extends Controller> actionClass, @NotNull Module module, @NotNull String linkLabel)
    {
        synchronized (_schemaLinkActions)
        {
            if (_schemaLinkActions.containsKey(actionClass))
                throw new IllegalStateException("Schema link action : " + actionClass.getName() + " has previously been registered.");

            _schemaLinkActions.put(actionClass, new Pair<>(module, linkLabel));
        }
    }

    @Override
    public Map<ActionURL, String> getSchemaLinks(@NotNull Container c)
    {
        Set<String> activeModuleNames = c.getActiveModules().stream().map(Module::getName).collect(Collectors.toSet());

        Map<ActionURL, String> schemaLinks = new HashMap<>();
        for (Class<? extends Controller> actionClass : _schemaLinkActions.keySet())
        {
            Pair<Module, String> actionInfo = _schemaLinkActions.get(actionClass);
            if (!activeModuleNames.contains(actionInfo.first.getName()))
                continue;
            schemaLinks.put(new ActionURL(actionClass, c), actionInfo.second);
        }
        return schemaLinks;
    }

    @Override
    public void registerQueryIconURLProvider(QueryIconURLProvider queryIconProvider)
    {
        _queryIconURLProviders.add(queryIconProvider);
    }

    @Override
    @NotNull public List<QueryIconURLProvider> getQueryIconURLProviders()
    {
        ArrayList<QueryIconURLProvider> providers = new ArrayList<>(_queryIconURLProviders);
        return Collections.unmodifiableList(providers);
    }

    @Override
    public void registerFilterSuggestionProvider(FilterSuggestionProvider provider)
    {
        _filterSuggestionProviders.add(provider);
    }

    @Override
    public @NotNull List<FilterSuggestionProvider> getFilterSuggestionProviders()
    {
        return Collections.unmodifiableList(_filterSuggestionProviders);
    }

    private static class QAliasedColumn extends AliasedColumn
    {
        public QAliasedColumn(FieldKey key, String alias, ColumnInfo column, boolean forceKeepLabel)
        {
            super(column.getParentTable(), key, column, forceKeepLabel);
            setAlias(alias);
        }

        public QAliasedColumn(String name, String alias, ColumnInfo column)
        {
            super(column.getParentTable(), new FieldKey(null, name), column, true);
            setAlias(alias);
        }
    }


    private static final ThreadLocal<HashMap<Environment, Object>> environments = ThreadLocal.withInitial(HashMap::new);


    @Override
    public void setEnvironment(QueryService.Environment e, Object value)
    {
        HashMap<Environment, Object> env = environments.get();
        env.put(e, e.type.convert(value));
    }

    @Override
    public void setEnvironment(PipelineJob job)
    {
        // Set centrally to avoid needing to set in each job. See PipelineJobRunner for equivalent functionality
        // when running through Enterprise Pipeline
        QueryService.get().setEnvironment(QueryService.Environment.CONTAINER, job.getContainer());
        QueryService.get().setEnvironment(QueryService.Environment.USER, job.getUser());

        String fileRootPath = getContainerFileRootPath(job.getContainer());
        if (fileRootPath != null)
            QueryService.get().setEnvironment(QueryService.Environment.FILEROOTPATH, fileRootPath);
    }

    @Override
    public Object getEnvironment(QueryService.Environment e)
    {
        HashMap<Environment, Object> env = environments.get();
        return env.get(e);
    }

    @Override
    public Object cloneEnvironment()
    {
        HashMap<Environment, Object> env = environments.get();
        return new HashMap<>(env);
    }

    @Override
    public void copyEnvironment(Object o)
    {
        HashMap<Environment, Object> env = environments.get();
        env.clear();
        env.putAll((HashMap<Environment, Object>) o);
    }

    @Override
    public void clearEnvironment()
    {
        environments.get().clear();
    }

    @Override
    public int moveAuditEvents(Container targetContainer, Collection<?> rowPks, String schemaName, String queryName)
    {
        QueryUpdateAuditProvider provider = new QueryUpdateAuditProvider();
        return provider.moveEvents(targetContainer, rowPks, schemaName, queryName);
    }

    @Override
    public AuditHandler getDefaultAuditHandler()
    {
        return new AbstractAuditHandler()
        {
            @Override
            protected AuditTypeEvent createSummaryAuditRecord(User user, Container c, AuditConfigurable tinfo, AuditAction action, @Nullable String userComment, int rowCount, @Nullable Map<String, Object> row, List<AuditTypeEvent> sideEffectEvents)
            {
                DetailedAuditTypeEvent event = createAuditRecord(c, tinfo, String.format(action.getCommentSummary(), rowCount), row, null);
                event.setUserComment(userComment);
                return event;
            }

            @Override
            protected DetailedAuditTypeEvent createDetailedAuditRecord(User user, Container c, AuditConfigurable tinfo, AuditAction action, @Nullable String userComment, @Nullable Map<String, Object> updatedRow, Map<String, Object> existingRow, @Nullable Map<String, Object> providedValues, List<AuditTypeEvent> sideEffectEvents)
            {
                DetailedAuditTypeEvent event = createAuditRecord(c, tinfo, action.getCommentDetailed(), updatedRow, existingRow);
                event.setUserComment(userComment);
                return event;
            }

            private QueryUpdateAuditProvider.QueryUpdateAuditEvent createAuditRecord(Container c, AuditConfigurable tinfo, String comment, @Nullable Map<String, Object> row, @Nullable Map<String, Object> existingRow)
            {
                QueryUpdateAuditProvider.QueryUpdateAuditEvent event = new QueryUpdateAuditProvider.QueryUpdateAuditEvent(c, comment);

                event.setSchemaName(tinfo.getPublicSchemaName());
                event.setQueryName(tinfo.getPublicName());

                FieldKey rowPk = tinfo.getAuditRowPk();
                if (rowPk != null && (row != null || existingRow != null))
                {
                    Object pk = resolvePkValue(rowPk, row);
                    if (pk == null)
                        pk = resolvePkValue(rowPk, existingRow);

                    if (pk != null)
                        event.setRowPk(String.valueOf(pk));
                }

                return event;
            }

            private static @Nullable Object resolvePkValue(@NotNull FieldKey fieldKey, @Nullable Map<String, Object> row)
            {
                Object pk = null;
                if (row != null)
                {
                    String rowPkStr = fieldKey.toString();
                    if (row.containsKey(rowPkStr))
                        pk = row.get(rowPkStr);
                    if (pk == null && row.containsKey(fieldKey.getName()))
                        pk = row.get(fieldKey.getName());
                }

                return pk;
            }
        };
    }

    @Override
    public void addAuditEvent(QueryView queryView, String comment, @Nullable Integer dataRowCount)
    {
        QueryDefinition query = queryView.getQueryDef();
        if (query == null)
            return;

        String schemaName = query.getSchemaName();
        String queryName = query.getName();
        ActionURL sortFilter = queryView.getSettings().getSortFilterURL();
        addAuditEvent(queryView.getUser(), queryView.getContainer(), schemaName, queryName, sortFilter, comment, dataRowCount);
    }

    @Override
    public void addAuditEvent(User user, Container c, String schemaName, String queryName, ActionURL sortFilter, String comment, @Nullable Integer dataRowCount)
    {
        QueryExportAuditProvider.QueryExportAuditEvent event = new QueryExportAuditProvider.QueryExportAuditEvent(c, comment);
        event.setSchemaName(schemaName);
        event.setQueryName(queryName);
        if (dataRowCount != null)
            event.setDataRowCount(dataRowCount);

        ActionURL url = sortFilter.clone();
        url.deleteParameter(ActionURL.Param.cancelUrl);
        url.deleteParameter(ActionURL.Param.redirectUrl);
        url.deleteParameter(ActionURL.Param.returnUrl);
        url.deleteParameter(ActionURL.Param.successUrl);
        url.deleteParameter(CSRFUtil.csrfName);
        DetailsURL detailsURL = new DetailsURL(url);
        event.setDetailsUrl(detailsURL.toString());

        AuditLogService.get().addEvent(user, event);
    }

    @Override
    public List<DetailedAuditTypeEvent> getQueryUpdateAuditRecords(User user, Container container, long transactionAuditId, @Nullable ContainerFilter containerFilter)
    {
        SimpleFilter filter = new SimpleFilter();
        filter.addCondition(FieldKey.fromParts("TransactionID"), transactionAuditId);

        return AuditLogService.get().getAuditEvents(container, user, QUERY_UPDATE_AUDIT_EVENT, filter, null, containerFilter);
    }

    @Override
    public @Nullable ActionURL getAuditHistoryURL(User user, Container c, TableInfo table)
    {
        if (table.supportsAuditTracking())
        {
            AuditBehaviorType auditBehavior = table.getEffectiveAuditBehavior();

            if (auditBehavior != AuditBehaviorType.NONE)
            {
                return new ActionURL(QueryController.AuditHistoryAction.class, c).
                        addParameter(QueryParam.schemaName, table.getPublicSchemaName()).
                        addParameter(QueryParam.queryName, table.getPublicName());
            }
        }
        return null;
    }

    @Override
    public DetailsURL getAuditDetailsURL(User user, Container c, TableInfo table)
    {
        if (table.supportsAuditTracking())
        {
            AuditConfigurable auditConfigurable = (AuditConfigurable)table;
            if (auditConfigurable.getEffectiveAuditBehavior() != AuditBehaviorType.NONE)
            {
                FieldKey rowPk = auditConfigurable.getAuditRowPk();

                if (rowPk != null)
                {
                    ActionURL url = new ActionURL(QueryController.AuditDetailsAction.class, c).
                            addParameter(QueryParam.schemaName, table.getPublicSchemaName()).
                            addParameter(QueryParam.queryName, table.getName());

                    return new DetailsURL(url, Collections.singletonMap("keyValue", rowPk));
                }
            }
        }
        return null;
    }

    @Override
    public Collection<String> getQueryDependents(User user, Container container, ContainerFilter scope, SchemaKey schema, Collection<String> queries)
    {
        return QueryManager.get().getQueryDependents(user, container, scope, schema, queries);
    }

    @Override
    public void fireQueryCreated(User user, Container container, ContainerFilter scope, SchemaKey schema, Collection<String> queries)
    {
        QueryManager.get().fireQueryCreated(user, container, scope, schema, queries);
    }

    @Override
    public void fireQueryChanged(User user, Container container, ContainerFilter scope, SchemaKey schema, QueryChangeListener.QueryProperty property, Collection<QueryPropertyChange<?>> changes)
    {
        QueryManager.get().fireQueryChanged(user, container, scope, schema, property, changes);
    }

    @Override
    public void fireQueryColumnChanged(User user, Container container, @NotNull SchemaKey schemaPath, QueryChangeListener.QueryProperty property, Collection<QueryPropertyChange<?>> changes)
    {
        QueryManager.get().fireQueryChanged(user, container, null, schemaPath, property, changes);
    }

    @Override
    public void fireQueryDeleted(User user, Container container, ContainerFilter scope, SchemaKey schema, Collection<String> queries)
    {
        QueryManager.get().fireQueryDeleted(user, container, scope, schema, queries);
    }

    @Override
    public void cubeDataChanged(Container c)
    {
        ServerManager.cubeDataChanged(c);
    }

    @Override
    public String warmCube(User user, Container container, String schemaName, String configId, String cubeName)
    {
        return ServerManager.warmCube(user, container, schemaName, configId, cubeName);
    }

    @Override
    public void cubeDataChanged(Set<Container> containers)
    {
        for (Container c : containers)
            cubeDataChanged(c);
    }

    @Override
    public String warmCube(User user, Set<Container> containers, String schemaName, String configId, String cubeName)
    {
        StringBuilder result = new StringBuilder();
        for (Container c : containers)
            result.append(warmCube(user, c, schemaName, configId, cubeName)).append("\n");
        return result.toString();
    }

    @Override
    public String cubeDataChangedAndRewarmCube(User user, Set<Container> containers, String schemaName, String configId, String cubeName)
    {
        StringBuilder result = new StringBuilder();
        for (Container c : containers)
        {
            cubeDataChanged(c);
            result.append(warmCube(user, c, schemaName, configId, cubeName)).append("\n");
        }
        return result.toString();
    }

    @Override
    public List<String> getRolapConfigIds(Container c)
    {
        return ServerManager.getDescriptors(c).stream()
            .filter(d->!d.usesMondrian())
            .map(OlapSchemaDescriptor::getId)
            .collect(Collectors.toList());
    }

    @Override
    public Collection<QueryService.Hierarchy> getOlapHierarchies(String configId, Container c, String cubeName, String dimension)
    {
        OlapSchemaDescriptor descriptor = ServerManager.getDescriptor(c, configId);
        List<QueryService.Hierarchy> ret = new ArrayList<>();

        if (null == descriptor)
        {
            LOG.warn("OLAP schema descriptor not found: {}", configId);
        }
        else
        {
            RolapCubeDef rolap = descriptor.getRolapCubeDefinitionByName(cubeName);

            if (null == rolap)
                throw new IllegalArgumentException("Unable to find cube definition for cubeName: " + cubeName);

            DimensionDef def = rolap.getDimension(dimension);

            if (null == def)
                throw new IllegalArgumentException("Unable to find dimension " + dimension);

            ret.addAll(def.getHierarchies());
        }

        return ret;
    }

    @Override
    public TableInfo analyzeQuery(
            UserSchema userSchema, String queryName,
        SetValuedMap<DependencyObject,DependencyObject> dependencyGraph,
        @NotNull List<QueryException> errors, @NotNull List<QueryParseException> warnings)
    {
        SchemaKey schemaKey = userSchema.getSchemaPath();
        Object qort = userSchema._getTableOrQuery(queryName, null, true, false, false, errors);
        TableInfo t = (qort instanceof TableInfo) ? (TableInfo)qort : null;
        QueryDefinitionImpl qdef = (qort instanceof QueryDefinitionImpl) ? (QueryDefinitionImpl)qort : null;

        if (null == t && null == qdef)
        {
            if (errors.isEmpty())
                throw new QueryException("Query not found: " + userSchema.getName() + "." + queryName);
            return null;
        }

        DependencyObject from;
        if (null != t)
        {
            from = new DependencyObject(DependencyType.Table, userSchema.getContainer(), schemaKey, t.getName(), null);
        }
        else
        {
            from = new DependencyObject(DependencyType.Table, userSchema.getContainer(), schemaKey, qdef.getName(), null);

            try
            {
                Query query = qdef.getQuery(userSchema, errors, null, true);

                warnings.addAll(query.getParseWarnings());
                errors.addAll(query.getParseErrors());
                dependencyGraph.putAll(query.getDependencies());

                t = query.getTableInfo();
            }
            catch (Exception x)
            {
                throw new QueryException("Could not analyze query " + userSchema.getName() + "." + queryName, x);
            }
        }

        return _analyzeTableInfo(from, t, dependencyGraph);
    }

    private TableInfo _analyzeTableInfo(DependencyObject from, TableInfo source, SetValuedMap<DependencyObject,DependencyObject> dependencyGraph)
    {
        if (null == source)
            return null;
        for (ColumnInfo ci : source.getColumns())
        {
            ForeignKey fk = ci.getFk();
            if (null == fk || !fk.isShowAsPublicDependency())
                continue;
            // I think this can be expensive!
            TableInfo target = fk.getLookupTableInfo();
            if (null == target)
                continue;
            if (!_includeLookupDependency(target))
                continue;
            var type = target instanceof QueryTableInfo ? DependencyType.Query : DependencyType.Table;
            Container c = fk.getLookupContainer();
            if (null == c)
                c = from.container;
            String name = fk.getLookupTableName();
            if (null != target.getName())
                name = target.getName();
            if (null == name)
                continue;
            SchemaKey schemaKey = fk.getLookupSchemaKey();
            if (null != target.getUserSchema())
                schemaKey = target.getUserSchema().getSchemaPath();
            if (null == schemaKey)
                schemaKey = from.schemaKey;
            DependencyObject to = new DependencyObject(type, c, schemaKey, name, null);
            dependencyGraph.put(from, to);
        }
        return source;
    }

    final static SchemaKey coreSchemaKey = SchemaKey.fromParts("core");

    private boolean _includeLookupDependency(TableInfo to)
    {
        // ignore core schema
        if (to.getUserSchema() == null)
            return false;
        if (coreSchemaKey.equals(to.getUserSchema().getSchemaPath()))
            return false;

        if (to instanceof QueryTableInfo)
            return true;

         DomainKind<?> dk = to.getDomainKind();
         if (dk != null && dk.isUserCreatedType())
             return true;

        return false;
    }

    @Override
    public void registerQueryAnalysisProvider(QueryAnalysisService provider)
    {
        _queryAnalysisService = provider;
    }

    @Override
    public QueryAnalysisService getQueryAnalysisService()
    {
        return _queryAnalysisService;
    }

    /* registry of ColumnInfoTransformer use to build common columns */
    Map<String, ColumnInfoTransformer> columnTransformerMap = Collections.synchronizedMap(new CaseInsensitiveHashMap<>());

    @Override
    public void registerColumnInfoTransformer(@NotNull String uri, @NotNull ColumnInfoTransformer t)
    {
        if (null != columnTransformerMap.put(uri, t))
            throw new ConfigurationException("More than one ColumnTransformer registered for " + uri);
    }

    @Override
    public ColumnInfoTransformer findColumnInfoTransformer(String conceptURI)
    {
        return columnTransformerMap.get(conceptURI);
    }

    @Override
    public @Nullable ContainerFilter getProductContainerFilterForLookups(Container container, User user, ContainerFilter defaultContainerFilter)
    {
        if (isProductFoldersAllFolderScopeEnabled())
        {
            ContainerFilter lookupCf = getContainerFilterForLookups(container, user);
            if (lookupCf != null)
                return lookupCf;
        }
        return defaultContainerFilter;
    }

    @Override
    @Nullable
    public ContainerFilter getContainerFilterForLookups(Container container, User user)
    {
        // Issue 45740: When inserting into a product project ensure the correct ContainerFilter scope
        ContainerFilter.Type type = getContainerFilterTypeForLookups(container);

        if (type == null)
            return null;

        return type.create(container, user);
    }

    @Override
    @Nullable
    public ContainerFilter getContainerFilterForFolder(Container container, User user)
    {
        // Check to see if product folders support is enabled.
        if (container == null || !container.isProductFoldersEnabled())
            return null;

        if (isProductFoldersDataListingScopedToProject())
        {
            // When requesting data from a top-level folder context the ContainerFilter filters
            // "down" the folder hierarchy for data.
            if (container.isProject())
            {
                if (isProductFoldersAllFolderScopeEnabled())
                    return ContainerFilter.Type.AllInProjectPlusShared.create(container, user);
                return ContainerFilter.Type.CurrentAndSubfoldersPlusShared.create(container, user);
            }

            // When listing data in a folder scope return data scoped to the current
            // folder when the experimental feature is enabled.
            return ContainerFilter.Type.Current.create(container, user);
        }

        // When requesting data from a top-level folder context the ContainerFilter filters
        // "down" the folder hierarchy for data.
        if (container.isProject())
            return ContainerFilter.Type.CurrentAndSubfoldersPlusShared.create(container, user);

        // When requesting data from a sub-folder context the ContainerFilter filters
        // "up" the folder hierarchy for data.
        return ContainerFilter.Type.CurrentPlusProjectAndShared.create(container, user);
    }

    @Override
    @Nullable
    public ContainerFilter.Type getContainerFilterTypeForLookups(Container container)
    {
        if (container != null && container.isProductFoldersEnabled())
        {
            if (isProductFoldersAllFolderScopeEnabled())
                return ContainerFilter.Type.AllInProjectPlusShared;

            return ContainerFilter.Type.CurrentPlusProjectAndShared;
        }

        return null;
    }

    @Override
    public boolean isProductFoldersAllFolderScopeEnabled()
    {
        return AppProps.getInstance().isOptionalFeatureEnabled(EXPERIMENTAL_PRODUCT_ALL_FOLDER_LOOKUPS);
    }

    @Override
    public boolean isProductFoldersDataListingScopedToProject()
    {
        return AppProps.getInstance().isOptionalFeatureEnabled(EXPERIMENTAL_PRODUCT_PROJECT_DATA_LISTING_SCOPED);
    }

    @Override
    public boolean isTriggerManagedColumnsEnabled()
    {
        return !AppProps.getInstance().isOptionalFeatureEnabled(DEPRECATED_DISABLE_MANAGED_TRIGGER_COLUMNS);
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testSelect() throws SQLException
        {
            QueryService qs = QueryService.get();
            assertNotNull(qs);
            TableInfo roleAssignments = DbSchema.get("core", DbSchemaType.Module).getTable("roleassignments");
            assertNotNull(roleAssignments);

            {
				List<ColumnInfo> l = Arrays.asList(
					roleAssignments.getColumn("resourceid"),
					roleAssignments.getColumn("userid"),
					roleAssignments.getColumn("role"));

                try (ResultSet rs = qs.getSelectBuilder(roleAssignments).columns(l).select())
                {
                    assertEquals(3, rs.getMetaData().getColumnCount());
                }
            }

	        {
				List<ColumnInfo> l = Arrays.asList(
                        roleAssignments.getColumn("resourceid"),
                        roleAssignments.getColumn("userid"),
                        roleAssignments.getColumn("role"));
		        Sort sort = new Sort("+userid");

                try (ResultSet rs = qs.getSelectBuilder(roleAssignments).columns(l).sort(sort).select())
                {
                    assertEquals(3, rs.getMetaData().getColumnCount());
                }
	        }

	        {
				List<ColumnInfo> l = Arrays.asList(
                        roleAssignments.getColumn("resourceid"),
                        roleAssignments.getColumn("userid"),
                        roleAssignments.getColumn("role"));
                Filter f = new SimpleFilter(FieldKey.fromParts("userid"), -3);

                try (ResultSet rs = qs.getSelectBuilder(roleAssignments).columns(l).filter(f).select())
                {
                    assertEquals(3, rs.getMetaData().getColumnCount());
                }
	        }

	        {
		        Map<FieldKey,ColumnInfo> map = qs.getColumns(roleAssignments, Arrays.asList(
				        new FieldKey(null, "resourceid"),
				        new FieldKey(null, "userid"),
				        new FieldKey(null, "role"),
				        new FieldKey(new FieldKey(null, "userid"), "name")));
		        Sort sort = new Sort("+userid");
                Filter f = new SimpleFilter(FieldKey.fromParts("userid"), -3);

                try (ResultSet rs = qs.getSelectBuilder(roleAssignments)
                        .columns(map.values())
                        .filter(f)
                        .sort(sort).select())
                {
                    assertEquals(4, rs.getMetaData().getColumnCount());
                }
	        }
        }

        @Test
        public void testInClauseInnerJoin()
        {
            QueryService qs = QueryService.get();
            TableInfo users = DbSchema.get("core", DbSchemaType.Module).getTable("users");
            assertNotNull(users);
            List<ColumnInfo> cols = List.of(users.getColumn("userid"), users.getColumn("displayname"));

            List<Integer> ids = new ArrayList<>();
            for (int i = 1; i <= SqlDialect.TEMP_TABLE_GENERATOR_MIN_SIZE + 1; i++)
                ids.add(i);
            FieldKey pk = FieldKey.fromParts("userid");
            Supplier<SimpleFilter> pkInFilter = () -> new SimpleFilter().addClause(new SimpleFilter.InClause(pk, ids));

            // sorted + paged on a temp-table-backed PK IN: drive from the value set
            String joinSql = qs.getSelectBuilder(users).columns(cols).filter(pkInFilter.get()).sort(new Sort("-userid")).maxRows(10).buildSqlFragment().getSQL();
            assertTrue("Expected a driving INNER JOIN to the temp table, got:\n" + joinSql, joinSql.contains("INNER JOIN") && joinSql.contains("_drive_"));
            assertFalse("Driving join should replace the PK IN (SELECT ...) semi-join:\n" + joinSql, joinSql.contains("IN (SELECT Id FROM"));

            // unpaged: nothing for the planner to short-circuit, so leave the semi-join alone
            String unpagedSql = qs.getSelectBuilder(users).columns(cols).filter(pkInFilter.get()).sort(new Sort("-userid")).buildSqlFragment().getSQL();
            assertFalse("Unpaged query should not produce a driving join:\n" + unpagedSql, unpagedSql.contains("_drive_"));
            assertTrue("Unpaged query should keep the IN (SELECT ...) semi-join:\n" + unpagedSql, unpagedSql.contains("IN (SELECT Id FROM"));

            // paged with no sort of its own: getSelectSQL() supplies a default sort, so the planner still sees ORDER BY + LIMIT
            String unsortedSql = qs.getSelectBuilder(users).columns(cols).filter(pkInFilter.get()).maxRows(10).buildSqlFragment().getSQL();
            assertTrue("A paged query picks up a default sort, so it should drive from the value set:\n" + unsortedSql, unsortedSql.contains("_drive_"));

            // below the temp-table threshold there is no temp table to drive from
            SimpleFilter smallFilter = new SimpleFilter().addClause(new SimpleFilter.InClause(pk, ids.subList(0, 10)));
            String smallSql = qs.getSelectBuilder(users).columns(cols).filter(smallFilter).sort(new Sort("-userid")).maxRows(10).buildSqlFragment().getSQL();
            assertFalse("A value set below the temp table threshold should not produce a driving join:\n" + smallSql, smallSql.contains("_drive_"));

            // NOT IN cannot become a join
            SimpleFilter negatedFilter = new SimpleFilter().addClause(new SimpleFilter.InClause(pk, ids, false, true));
            String negatedSql = qs.getSelectBuilder(users).columns(cols).filter(negatedFilter).sort(new Sort("-userid")).maxRows(10).buildSqlFragment().getSQL();
            assertFalse("Negated IN should not produce a driving join:\n" + negatedSql, negatedSql.contains("_drive_"));

            // non-PK column
            SimpleFilter nonPkFilter = new SimpleFilter().addClause(new SimpleFilter.InClause(FieldKey.fromParts("displayname"), ids));
            String nonPkSql = qs.getSelectBuilder(users).columns(cols).filter(nonPkFilter).sort(new Sort("-userid")).maxRows(10).buildSqlFragment().getSQL();
            assertFalse("Non-PK IN should not produce a driving join:\n" + nonPkSql, nonPkSql.contains("_drive_"));
        }

        @Test
        public void testSortTrimmedAfterPk()
        {
            TableInfo principals = CoreSchema.getInstance().getTableInfoPrincipals();
            assertEquals(List.of("userid"), principals.getPkColumnNames().stream().map(String::toLowerCase).toList());

            assertEquals("order by userid asc", orderBy(principals, "UserId,Name,-Type"));
            assertEquals("order by name asc, userid desc", orderBy(principals, "Name,-UserId,Type"));
            assertEquals("order by name asc, type asc, userid asc", orderBy(principals, "Name,Type"));

            Sort sort = new Sort("UserId,Name");
            orderBy(principals, sort);
            assertEquals("Caller's sort was modified", 2, sort.getSortList().size());

            // A view's PK is declared in schema XML, not enforced by the database
            TableInfo users = CoreSchema.getInstance().getTableInfoUsers();
            assertEquals(List.of("userid"), users.getPkColumnNames().stream().map(String::toLowerCase).toList());
            assertEquals("order by userid asc, email asc", orderBy(users, "UserId,Email"));
        }

        private String orderBy(TableInfo table, String sort)
        {
            return orderBy(table, new Sort(sort));
        }

        private String orderBy(TableInfo table, Sort sort)
        {
            String sql = QueryService.get().getSelectBuilder(table).sort(sort).maxRows(10).buildSqlFragment().getRawSQL();
            String orderBy = sql.substring(sql.indexOf("ORDER BY"), sql.indexOf("LIMIT")).trim();
            return orderBy.replaceAll("\\s+", " ").replace("\"", "").toLowerCase();
        }

        @Test
        public void testParameters() throws SQLException
        {
/*            PARAMETERS(X INTEGER DEFAULT 5)
            SELECT *
                    FROM Table R
            WHERE R.X = X

            Supported data types for parameters are: BIGINT, BIT, CHAR, DECIMAL, DOUBLE, FLOAT, INTEGER, LONGVARCHAR, NUMERIC, REAL, SMALLINT, TIMESTAMP, TINYINT, VARCHAR
*/
            String sql = "PARAMETERS (" +
                    " bint BIGINT DEFAULT NULL," +
                    " bit BIT DEFAULT NULL," +
                    " char CHAR DEFAULT NULL," +
                    " dec DECIMAL DEFAULT NULL," +
                    " d DOUBLE DEFAULT NULL, " +
                    " f FLOAT DEFAULT NULL," +
                    " i INTEGER DEFAULT NULL," +
                    " text LONGVARCHAR DEFAULT NULL," +
                    " num NUMERIC DEFAULT NULL," +
                    " real REAL DEFAULT NULL," +
                    " sint SMALLINT DEFAULT NULL," +
                    " ts TIMESTAMP DEFAULT NULL," +
                    " ti TINYINT DEFAULT NULL," +
                    " s VARCHAR DEFAULT NULL)\n" +
                    "SELECT bint, bit, char, dec, d, i, text, num, real, sint, ts, ti, s FROM core.Users WHERE 0=1";
            QueryDef qd = new QueryDef();
            qd.setSchema("core");
            qd.setName("junit" + GUID.makeHash());
            qd.setContainer(JunitUtil.getTestContainer().getId());
            qd.setSql(sql);
            QueryDefinition qdef = new CustomQueryDefinitionImpl(TestContext.get().getUser(),JunitUtil.getTestContainer(),qd);
            List<QueryException> errors = new ArrayList<>();
            TableInfo t = qdef.getTable(errors, false);
            assertTrue(errors.isEmpty());
            assertEquals(JdbcType.BIGINT, t.getColumn("bint").getJdbcType());
            assertEquals(JdbcType.BOOLEAN, t.getColumn("bit").getJdbcType());
            assertEquals(JdbcType.CHAR, t.getColumn("char").getJdbcType());
            assertEquals(JdbcType.DECIMAL, t.getColumn("dec").getJdbcType());
            assertEquals(JdbcType.DOUBLE, t.getColumn("d").getJdbcType());
            assertEquals(JdbcType.INTEGER, t.getColumn("i").getJdbcType());
            assertEquals(JdbcType.LONGVARCHAR, t.getColumn("text").getJdbcType());
            assertEquals(JdbcType.DECIMAL, t.getColumn("num").getJdbcType());
            assertEquals(JdbcType.REAL, t.getColumn("real").getJdbcType());
            assertEquals(JdbcType.SMALLINT, t.getColumn("sint").getJdbcType());
            assertEquals(JdbcType.TIMESTAMP, t.getColumn("ts").getJdbcType());
            assertEquals(JdbcType.TINYINT, t.getColumn("ti").getJdbcType());
            assertEquals(JdbcType.VARCHAR, t.getColumn("s").getJdbcType());

            try (Results results = new TableSelector(t).getResults())
            {
                assertEquals(JdbcType.BIGINT, results.findColumnInfo(new FieldKey(null, "bint")).getJdbcType());
                assertEquals(JdbcType.BOOLEAN, results.findColumnInfo(new FieldKey(null, "bit")).getJdbcType());
                assertEquals(JdbcType.CHAR, results.findColumnInfo(new FieldKey(null, "char")).getJdbcType());
                assertEquals(JdbcType.DECIMAL, results.findColumnInfo(new FieldKey(null, "dec")).getJdbcType());
                assertEquals(JdbcType.DOUBLE, results.findColumnInfo(new FieldKey(null, "d")).getJdbcType());
                assertEquals(JdbcType.INTEGER, results.findColumnInfo(new FieldKey(null, "i")).getJdbcType());
                assertEquals(JdbcType.LONGVARCHAR, results.findColumnInfo(new FieldKey(null, "text")).getJdbcType());
                assertEquals(JdbcType.DECIMAL, results.findColumnInfo(new FieldKey(null, "num")).getJdbcType());
                assertEquals(JdbcType.REAL, results.findColumnInfo(new FieldKey(null, "real")).getJdbcType());
                assertEquals(JdbcType.SMALLINT, results.findColumnInfo(new FieldKey(null, "sint")).getJdbcType());
                assertEquals(JdbcType.TIMESTAMP, results.findColumnInfo(new FieldKey(null, "ts")).getJdbcType());
                assertEquals(JdbcType.TINYINT, results.findColumnInfo(new FieldKey(null, "ti")).getJdbcType());
                assertEquals(JdbcType.VARCHAR, results.findColumnInfo(new FieldKey(null, "s")).getJdbcType());

                ResultSetMetaData rsmd = results.getMetaData();
                assertEquals(JdbcType.BIGINT.sqlType, rsmd.getColumnType(results.findColumn("bint")));
                assertTrue(Types.BIT==rsmd.getColumnType(results.findColumn("bit")) || Types.BOOLEAN==rsmd.getColumnType(results.findColumn("bit")));
                assertTrue(Types.CHAR==rsmd.getColumnType(results.findColumn("char")) || Types.NCHAR==rsmd.getColumnType(results.findColumn("char")));
                assertTrue(Types.DECIMAL==rsmd.getColumnType(results.findColumn("dec"))||Types.NUMERIC==rsmd.getColumnType(results.findColumn("dec")));
                assertEquals(JdbcType.DOUBLE.sqlType, rsmd.getColumnType(results.findColumn("d")));
                assertEquals(JdbcType.INTEGER.sqlType, rsmd.getColumnType(results.findColumn("i")));
                int columntype = rsmd.getColumnType(results.findColumn("text"));
                assertTrue(Types.LONGVARCHAR == columntype || Types.CLOB == columntype || Types.VARCHAR == columntype || Types.LONGNVARCHAR == columntype);
                assertTrue(Types.DECIMAL==rsmd.getColumnType(results.findColumn("num"))||Types.NUMERIC==rsmd.getColumnType(results.findColumn("num")));
                assertEquals(JdbcType.REAL.sqlType, rsmd.getColumnType(results.findColumn("real")));
                assertEquals(JdbcType.SMALLINT.sqlType, rsmd.getColumnType(results.findColumn("sint")));
                assertEquals(JdbcType.TIMESTAMP.sqlType, rsmd.getColumnType(results.findColumn("ts")));
                assertEquals(t.getSqlDialect().isPostgreSQL() ? JdbcType.SMALLINT.sqlType : JdbcType.TINYINT.sqlType, rsmd.getColumnType(results.findColumn("ti")));
                assertTrue(JdbcType.VARCHAR.sqlType==rsmd.getColumnType(results.findColumn("s")) || Types.NVARCHAR==rsmd.getColumnType(results.findColumn("s")));
            }
        }

        @Test
        public void testModuleResources()
        {
            // Loads all custom views, queries, and query metadata overrides from all modules. This is a simple test of
            // the caching process that also ensures resources are valid.

            int moduleCustomViewCount = MODULE_CUSTOM_VIEW_CACHE.streamAllResourceMaps()
                .mapToInt(MultiValuedMap::size)
                .sum();

            LOG.info("{} custom views defined in all modules", moduleCustomViewCount);

            int moduleQueryCount = MODULE_QUERY_DEF_CACHE.streamAllResourceMaps()
                .mapToInt(MultiValuedMap::size)
                .sum();

            LOG.info("{} module queries defined in all modules", moduleQueryCount);

            int moduleQueryMetadataCount = MODULE_QUERY_METADATA_DEF_CACHE.streamAllResourceMaps()
                .mapToInt(MultiValuedMap::size)
                .sum();

            LOG.info("{} module query metadata overrides defined in all modules", moduleQueryMetadataCount);

            // Make sure the cache retrieves the expected number of custom views, queries, and metadata overrides from the simpletest module, if present

            Module simpleTest = ModuleLoader.getInstance().getModule("simpletest");

            if (null != simpleTest)
            {
                assertEquals("Custom views from the simpletest module", 10, MODULE_CUSTOM_VIEW_CACHE.getResourceMap(simpleTest).size());
                assertEquals("Queries from the simpletest module", 5, MODULE_QUERY_DEF_CACHE.getResourceMap(simpleTest).size());
                assertEquals("Query metadata overrides from the simpletest module", 3, MODULE_QUERY_METADATA_DEF_CACHE.getResourceMap(simpleTest).size());
            }
        }

        @Test
        public void testWhereClauseWithUnion()
        {
            TestContext ctx = TestContext.get();
            UserSchema schema = QueryService.get().getUserSchema(ctx.getUser(), ContainerManager.getRoot(), "core");
            TableInfo containersTableInfo = schema.getTable("containers");
            WhereClause clause = new WhereClause("(SELECT RowId FROM containers WHERE RowId IN (1) UNION SELECT RowId FROM containers WHERE RowId IN (2))");
            SQLFragment sql = clause.toSQLFragment(containersTableInfo.getExtendedColumns(false), schema.getDbSchema().getSqlDialect());
            assertTrue(sql.toString().contains("UNION"));

            try
            {
                new WhereClause("(Invalid1 UNION SELECT RowId FROM containers WHERE RowId IN (2))");
            }
            catch (Exception e)
            {
                assertTrue(e.getMessage().contains("Syntax error near 'UNION'"));
            }
        }

        @Test
        public void testParseCalculatedColumn() throws QueryException
        {
            QueryServiceImpl qs = QueryServiceImpl.get();
            Container c = JunitUtil.getTestContainer();
            User user = TestContext.get().getUser();

            FieldKey rowId = new FieldKey(null, "RowId");
            FieldKey sortOrder = new FieldKey(null, "SortOrder");
            FieldKey name = new FieldKey(null, "Name");
            FieldKey title = new FieldKey(null, "Title");

            // Integer arithmetic over existing core.Containers columns
            {
                Map<FieldKey, JdbcType> columnMap = new HashMap<>();
                columnMap.put(rowId, JdbcType.INTEGER);
                columnMap.put(sortOrder, JdbcType.INTEGER);

                CalculatedColumnParseResult result = qs.parseCalculatedColumn(c, user, "RowId + SortOrder", columnMap, null);
                assertEquals(JdbcType.INTEGER, result.jdbcType());
                assertEquals(Set.of(rowId, sortOrder), result.requiredColumns());
            }

            // String concatenation; only references a subset of supplied columns
            {
                Map<FieldKey, JdbcType> columnMap = new HashMap<>();
                columnMap.put(name, JdbcType.VARCHAR);
                columnMap.put(title, JdbcType.VARCHAR);
                columnMap.put(rowId, JdbcType.INTEGER);

                CalculatedColumnParseResult result = qs.parseCalculatedColumn(c, user, "Name || '_' || Title", columnMap, null);
                assertEquals(JdbcType.VARCHAR, result.jdbcType());
                assertEquals(Set.of(name, title), result.requiredColumns());
            }

            // Client-supplied columns that don't exist yet on the domain are honored — the parser
            // trusts the supplied columnMap rather than the live schema.
            {
                FieldKey newColA = new FieldKey(null, "NewColA");
                FieldKey newColB = new FieldKey(null, "NewColB");
                Map<FieldKey, JdbcType> columnMap = new HashMap<>();
                columnMap.put(newColA, JdbcType.DOUBLE);
                columnMap.put(newColB, JdbcType.DOUBLE);

                CalculatedColumnParseResult result = qs.parseCalculatedColumn(c, user, "NewColA * NewColB", columnMap, null);
                assertEquals(JdbcType.DOUBLE, result.jdbcType());
                assertEquals(Set.of(newColA, newColB), result.requiredColumns());
            }

            // Referencing a column that the client did not supply is an error
            {
                Map<FieldKey, JdbcType> columnMap = new HashMap<>();
                columnMap.put(rowId, JdbcType.INTEGER);

                try
                {
                    qs.parseCalculatedColumn(c, user, "RowId + Missing", columnMap, null);
                    fail("Expected QueryException for reference to unknown column");
                }
                catch (QueryException _)
                {
                }
            }

            // Syntactically invalid expressions throw QueryException
            {
                Map<FieldKey, JdbcType> columnMap = new HashMap<>();
                columnMap.put(rowId, JdbcType.INTEGER);

                try
                {
                    qs.parseCalculatedColumn(c, user, "RowId +", columnMap, null);
                    fail("Expected QueryException for syntactically invalid expression");
                }
                catch (QueryException _)
                {
                }
            }

            // PHI-flagged columns cannot be referenced from calculated column expressions
            {
                Map<FieldKey, JdbcType> columnMap = new HashMap<>();
                columnMap.put(rowId, JdbcType.INTEGER);
                columnMap.put(sortOrder, JdbcType.INTEGER);

                try
                {
                    qs.parseCalculatedColumn(c, user, "RowId + SortOrder", columnMap, List.of(sortOrder));
                    fail("Expected QueryException when expression references a PHI column");
                }
                catch (QueryException _)
                {
                }
            }
        }

        @Test
        public void testRightAndIsnumeric() throws SQLException
        {
            // Portable LabKey-SQL functions: right() dispatches via the JDBC {fn right} escape; isnumeric() yields 1/0
            // -- ISNUMERIC(x) on SQL Server, a regex-based CASE on PostgreSQL.
            String sql =
                "SELECT " +
                "  right('hello', 2) AS r1, " +
                "  right('xy', 5) AS r2, " +
                "  isnumeric('5') AS n1, " +
                "  isnumeric('-3.14') AS n2, " +
                "  isnumeric('abc') AS n3, " +
                "  isnumeric(NULL) AS n4, " +
                "  CASE WHEN isnumeric('5') = 1 THEN 1 ELSE 0 END AS n5, " +
                "  CASE WHEN isnumeric('abc') = 1 THEN 1 ELSE 0 END AS n6 " +
                "FROM core.Containers";

            QueryDef qd = new QueryDef();
            qd.setSchema("core");
            qd.setName("junit" + GUID.makeHash());
            qd.setContainer(JunitUtil.getTestContainer().getId());
            qd.setSql(sql);
            QueryDefinition qdef = new CustomQueryDefinitionImpl(TestContext.get().getUser(), JunitUtil.getTestContainer(), qd);
            List<QueryException> errors = new ArrayList<>();
            TableInfo t = qdef.getTable(errors, false);
            String dialect = t == null ? "?" : t.getSqlDialect().getProductName();
            assertTrue("Query parse errors on " + dialect + ": " + errors, errors.isEmpty());

            try (Results results = new TableSelector(t).getResults())
            {
                assertTrue("Expected at least one row from core.Containers", results.next());
                assertEquals("right('hello', 2) on " + dialect, "lo", results.getString("r1"));
                assertEquals("right('xy', 5) on " + dialect, "xy", results.getString("r2"));
                assertEquals("isnumeric('5') on " + dialect, 1, results.getInt("n1"));
                assertEquals("isnumeric('-3.14') on " + dialect, 1, results.getInt("n2"));
                assertEquals("isnumeric('abc') on " + dialect, 0, results.getInt("n3"));
                assertEquals("isnumeric(NULL) on " + dialect, 0, results.getInt("n4"));
                assertEquals("isnumeric('5') = 1 on " + dialect, 1, results.getInt("n5"));
                assertEquals("isnumeric('abc') = 1 on " + dialect, 0, results.getInt("n6"));
            }
        }

        // 2026 (Jan 1 = Thursday) makes the two rules agree except on Sundays; 2027 (Jan 1 = Friday) puts them one
        // apart every day and starts in the prior ISO year. A mid-year sample in a Mon-Thu year passes either way.
        private static final String[] WEEK_DATES = {
            "2026-01-01",   // Thursday
            "2026-01-03",   // Saturday
            "2026-01-04",   // Sunday
            "2027-01-01",   // Friday
            "2027-07-15"    // Thursday
        };

        @Test
        public void testWeekUs() throws SQLException
        {
            // Weeks start Sunday and week 1 holds Jan 1, matching SQL Server's DATEPART(week, x) under DATEFIRST 7.
            assertWeeks("weekus", 1, 1, 2, 1, 29);
        }

        @Test
        public void testWeekIso() throws SQLException
        {
            // ISO 8601: weeks start Monday and week 1 holds the year's first Thursday, so 2027-01-01 lands in 2026's week 53.
            assertWeeks("weekiso", 1, 1, 1, 53, 28);
        }

        private void assertWeeks(String method, int... expected) throws SQLException
        {
            StringBuilder sql = new StringBuilder("SELECT ");
            for (int i = 0; i < WEEK_DATES.length; i++)
                sql.append(i > 0 ? ", " : "").append(method)
                   .append("(CAST('").append(WEEK_DATES[i]).append(" 00:00:00' AS TIMESTAMP)) AS w").append(i + 1);
            sql.append(" FROM core.Containers");

            QueryDef qd = new QueryDef();
            qd.setSchema("core");
            qd.setName("junit" + GUID.makeHash());
            qd.setContainer(JunitUtil.getTestContainer().getId());
            qd.setSql(sql.toString());
            QueryDefinition qdef = new CustomQueryDefinitionImpl(TestContext.get().getUser(), JunitUtil.getTestContainer(), qd);
            List<QueryException> errors = new ArrayList<>();
            TableInfo t = qdef.getTable(errors, false);
            String dialect = t == null ? "?" : t.getSqlDialect().getProductName();
            assertTrue("Query parse errors on " + dialect + ": " + errors, errors.isEmpty());

            try (Results results = new TableSelector(t).getResults())
            {
                assertTrue("Expected at least one row from core.Containers", results.next());
                for (int i = 0; i < expected.length; i++)
                    assertEquals(method + "(" + WEEK_DATES[i] + ") on " + dialect, expected[i], results.getInt("w" + (i + 1)));
            }
        }

        // GH Issue 1736
        @Test
        public void testRenameWithConcurrentCacheReload() throws Exception
        {
            DbScope scope = QueryManager.get().getDbSchema().getScope();
            Container c = JunitUtil.getTestContainer();
            User user = TestContext.get().getUser();
            String oldName = "Users";
            String newName = "junit" + GUID.makeHash();

            QueryDef def = new QueryDef();
            def.setSchema("core");
            def.setName(oldName);
            def.setContainer(c.getId());
            def.setMetaData("<tables xmlns=\"http://labkey.org/data/xml\"><table tableName=\"" + oldName + "\" tableDbType=\"NOT_IN_DB\"><columns>" +
                    "<column columnName=\"junitCalc\"><conceptURI>http://www.labkey.org/exp/xml#calculated</conceptURI><valueExpression>1</valueExpression></column>" +
                    "</columns></table></tables>");
            int queryDefId = QueryManager.get().insert(user, def).getQueryDefId();

            GWTPropertyDescriptor calcField = new GWTPropertyDescriptor("junitCalc", PropertyType.INTEGER.getTypeUri());
            calcField.setValueExpression("1");
            // reloads the cache from committed data, as search indexing can while the rename is uncommitted
            Runnable concurrentReload = () -> QueryManager.get().getQueryDef(c, "core", oldName, false);

            try
            {
                try (DbScope.Transaction tx = scope.ensureTransaction())
                {
                    QueryManager.get().renameQuery(user, c, "core", oldName, newName);
                    runOnOtherThread(concurrentReload);
                    assertNull("Expected the cache to hold the pre-rename row", QueryManager.get().getQueryDef(c, "core", newName, false));

                    QueryService.get().saveCalculatedFieldsMetadata("core", oldName, newName, List.of(calcField), true, user, c);
                    runOnOtherThread(concurrentReload);
                    tx.commit();
                }

                QueryDef saved = new TableSelector(QueryManager.get().getTableInfoQueryDef()).getObject(queryDefId, QueryDef.class);
                assertEquals(newName, saved.getName());
                assertTrue(saved.getMetaData(), saved.getMetaData().contains("tableName=\"" + newName + "\""));
                assertTrue(saved.getMetaData(), saved.getMetaData().contains("junitCalc"));

                assertNotNull("Cache should reload after commit", QueryManager.get().getQueryDef(c, "core", newName, false));
                assertNull(QueryManager.get().getQueryDef(c, "core", oldName, false));
            }
            finally
            {
                QueryDef toDelete = new TableSelector(QueryManager.get().getTableInfoQueryDef()).getObject(queryDefId, QueryDef.class);
                if (toDelete != null)
                    QueryManager.get().delete(toDelete);
            }
        }

        /** A request cancelled while loading a linked schema unwinds instead of logging an error and reporting no schema */
        @Test
        public void testLinkedSchemaRequestCancelled() throws Exception
        {
            Container c = JunitUtil.getTestContainer();
            User user = TestContext.get().getUser();
            QueryServiceImpl service = QueryServiceImpl.get();
            String name = "junit" + GUID.makeHash();

            try
            {
                service.createLinkedSchema(user, c, name, c.getId(), CoreSchema.getInstance().getSchemaName(), null, null, null);
                List<Supplier<Object>> loaders = List.of(() -> service.getLinkedSchema(user, c, name), () -> service.getLinkedSchemas(user, c).get(name));

                for (Supplier<Object> loader : loaders)
                {
                    assertNotNull("Linked schema should load", loader.get());
                    RequestCancellation.TestCase.runOnRequestThread(() -> {
                        String tabId = GUID.makeGUID();
                        String sessionId = GUID.makeGUID();
                        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/test");
                        request.setUserPrincipal(user);
                        request.setRequestedSessionId(sessionId);
                        request.addHeader(RequestCancellation.TAB_ID_HEADER, tabId);
                        request.addHeader(RequestCancellation.REQUEST_ID_HEADER, GUID.makeGUID());

                        RequestCancellation.TestCase.doRequest(request, null, () -> {
                            // Loading the schema now needs a DB connection, which the cancel bans
                            QueryDefCache.uncache(c);
                            TransactionFilter.cancelRequests(user.getUserId(), sessionId, tabId, null, RequestCancellation.Source.WS_CLOSE);
                            // Leave only the ban, so an interrupted wait can't fail first
                            assertTrue("Request wasn't cancelled", Thread.interrupted());
                            assertThrows(AbortedRequestException.class, loader::get);
                        });
                    });
                }
            }
            finally
            {
                service.deleteLinkedSchema(user, c, name);
            }
        }

        private void runOnOtherThread(Runnable r) throws InterruptedException
        {
            Thread t = new Thread(r);
            t.start();
            t.join(TimeUnit.SECONDS.toMillis(30));
            assertFalse("Reader thread did not finish", t.isAlive());
        }
    }
}
