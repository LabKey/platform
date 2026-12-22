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

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.data.SimpleFilter.FilterClause;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.query.ExprColumn;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.security.SecurityLogger;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.Permission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.roles.Role;
import org.labkey.api.settings.AppProps;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.TestContext;
import org.labkey.api.writer.ContainerUser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.apache.commons.lang3.StringUtils.isBlank;

/**
 * Represents which set of containers should be included when querying for data. In general, the code will
 * default to showing data from just the current container, but alternative ContainerFilters can resolve items
 * in the /Shared project, in parent containers, or a variety of other scoping locations.
 */
public abstract class ContainerFilter
{
    final protected Container _container;
    final protected User _user;

    protected ContainerFilter(Container container, User user)
    {
        _container = container;
        _user = user;
    }

    /**
     * Users of ContainerFilter should use getSQLFragment() or createFilterClause(), not build up their own SQL using
     * the IDs.
     *
     * @return null if no filtering should be done, otherwise the set of valid container ids
     */
    @Nullable
    public abstract Collection<GUID> getIds();

    /**
     * @return The set of container types to be included based on their parent container's id
     */
    public Set<String> getIncludedChildTypes()
    {
        return Collections.singleton(WorkbookContainerType.NAME);
    }

    public boolean useCTE()
    {
        return false;
    }

    /**
     * May return null if the ContainerFilter has no corresponding ContainerFilter.Type.
     */
    @Nullable
    public abstract Type getType();


    public String getDefaultCacheKey(Container c, User user)
    {
        return getClass().getName() + "/" + (null == c ? "-" : c.getId()) + "/" + (null == user ? "-" : user.getUserId());
    }

    // return a string such that a.getCacheKey().equals(b.getCacheKey()) => a.equals(b)
    // This is purposefully abstract, to force the implementer to consider if getDefaultCacheKey() is appropriate
    public abstract String getCacheKey();

    /** @return a cache key for a possibly-default filter, or null if the filter can't be cached */
    public static @Nullable String cacheKey(@Nullable ContainerFilter cf)
    {
        return null == cf ? "~defaultCF~" : cf.getCacheKey();
    }

    @Override
    public boolean equals(Object obj)
    {
        if (this == obj)
            return true;
        if (null==obj)
            return false;
        if (getClass() != obj.getClass())
            return false;
        ContainerFilter other = (ContainerFilter)obj;
        return Objects.equals(_user, other._user) && Objects.equals(_container,other._container);
    }

    /* return null if not matched, if passed directly to getTable() this means use schema default */
    @Nullable
    public static ContainerFilter.Type getType(@Nullable String name)
    {
        try
        {
            return isBlank(name) ? null : Type.valueOf(name);
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    /**
     * If we can't find the name, we default to CURRENT
     */
    @NotNull
    public static ContainerFilter getContainerFilterByName(@Nullable String name, Container container, @NotNull User user)
    {
        Type type = getType(name);
        if (null == type)
            type = Type.Current;
        return type.create(container, user);
    }

    /**
     * The standard ContainerFilter SQL includes data from workbooks if the parent is already in the list via a join.
     * Therefore, we can filter out any workbooks from the list so that we don't need to pass as many Ids in the SQL.
     * This is important for servers that have lots and lots of workbooks, like the O'Connor server which has more than
     * 10,000.
     */
    protected Collection<Container> removeDuplicatedContainers(Collection<Container> containers)
    {
        Set<Container> result = new HashSet<>(containers.size());
        for (Container c : containers)
        {
            if (!c.isDuplicatedInContainerFilter())
            {
                result.add(c);
            }
        }
        return result;
    }

    /** Create a FilterClause that restricts based on the containers that meet the filter */
    public FilterClause createFilterClause(DbSchema schema, FieldKey containerFilterColumn)
    {
        return new ContainerClause(schema, containerFilterColumn, this);
    }

    /** Create a FilterClause that restricts based on the containers that meet the filter and user that meets the permission*/
    public FilterClause createFilterClause(DbSchema schema, FieldKey containerFilterColumn, Class<? extends Permission> permission)
    {
        return new ContainerClause(schema, containerFilterColumn, this, permission);
    }

    // A lookup key would otherwise silently resolve to the outer table's column of the same name
    private static String containerColumnName(FieldKey containerColumnFieldKey)
    {
        if (containerColumnFieldKey.getParent() != null)
            throw new IllegalStateException("Container column must be a single-part FieldKey: " + containerColumnFieldKey);
        return containerColumnFieldKey.getName();
    }

    /** Create an expression for a WHERE clause */
    public SQLFragment getSQLFragment(DbSchema schema, FieldKey containerColumnFieldKey, Map<FieldKey, ? extends ColumnInfo> columnMap)
    {
        ColumnInfo columnInfo = columnMap.get(containerColumnFieldKey);
        SQLFragment sql;
        if (columnInfo != null)
        {
            // NOTE: we really should know the tableAlias here, but we don't, so caller has to guarantee that the columninfo is unambiguous
            SQLFragment value = columnInfo.getValueSql(ExprColumn.STR_TABLE_ALIAS);
            sql = new SQLFragment();
            sql.setSqlUnsafe(value.getSQL().replace(ExprColumn.STR_TABLE_ALIAS+".", ""));
            sql.addAll(value.getParams());
        }
        else
        {
            sql = new SQLFragment().appendIdentifier(containerColumnName(containerColumnFieldKey));
        }
        return getSQLFragment(schema, sql);
    }

    /** Create an expression for a WHERE clause */
    public SQLFragment getSQLFragment(DbSchema schema, SQLFragment containerColumnSQL)
    {
        return getSQLFragment(schema, containerColumnSQL, true);
    }

    /**
     * Create an expression for a WHERE clause
     * Generally parameters are preferred, but can cause perf problems in certain cases
     * @param allowNulls - if looking at ALL rows, whether to allow nulls in the Container column
     */
    public SQLFragment getSQLFragment(DbSchema schema, SQLFragment containerColumnSQL, boolean allowNulls)
    {
        SecurityLogger.indent("ContainerFilter");
        Collection<GUID> ids = getIds();
        SecurityLogger.outdent();
        return getSQLFragment(schema, _container, containerColumnSQL, ids, allowNulls, getIncludedChildTypes());
    }

    // instances of ContainerFilterWithUser will call this getSQLFragment after GetIds with a specific permission to check against the user
    protected SQLFragment getSQLFragment(DbSchema schema, Container container, SQLFragment containerColumnSQL, @Nullable Collection<GUID> ids, boolean allowNulls, Set<String> includedTypes)
    {
        SQLFragment f = _getSQLFragment(schema, container, containerColumnSQL, ids, allowNulls, includedTypes);
        if (_log.isTraceEnabled())
        {
            SQLFragment comment = new SQLFragment(f);
            comment.appendComment(toString(), schema.getSqlDialect());
            f = comment;
        }
        return f;
    }

    protected SQLFragment _getSQLFragment(DbSchema schema, Container container, SQLFragment containerColumnSQL, @Nullable Collection<GUID> ids, boolean allowNulls, @NotNull Set<String> includedChildTypes)
    {
        if (ids == null)
        {
            if (allowNulls)
            {
                return SQLFragment.unsafe("1 = 1");
            }
            else
            {
                SQLFragment result = new SQLFragment(containerColumnSQL);
                result.unsafeAppend(" IS NOT NULL");
                return result;
            }
        }

        if (ids.isEmpty())
        {
            return SQLFragment.unsafe("1 = 0");
        }

        // Issue 39891: Biologics: slow page loads for sample/assay and assay/results
        // When including child containers by type, check if any of the containers
        // have children that match the types. If there are no children that match
        // the set of included types, we can simplify the query to a simple IN clause
        // instead of joining to core.Containers and filtering by container type.
        final Set<String> finalIncludedChildTypes = includedChildTypes;
        List<Container> containers = ids.stream()
                .map(ContainerManager::getForId)
                .filter(Objects::nonNull)
                .toList();
        boolean hasNoSpecialChildren = includedChildTypes.isEmpty() ||
                containers.stream().noneMatch(c -> c.hasChildrenOfAnyType(finalIncludedChildTypes));

        if (hasNoSpecialChildren)
        {
            if (containers.isEmpty())
            {
                return SQLFragment.unsafe("1 = 0");
            }
            else
            {
                // For optimization, turn off join to core.containers to filter by container type
                includedChildTypes = Collections.emptySet();
            }
        }

        SQLFragment list = new SQLFragment();
        SQLFragment.SqlSeparator comma = SQLFragment.sep("", ", ");
        boolean verbose = AppProps.getInstance().isDevMode() && ids.size() <= 3;
        for (GUID containerId : ids)
        {
            list.append(comma.next());
            list.unsafeAppend("(");
            if (verbose)
            {
                Container c = ContainerManager.getForId(containerId);
                if (null != c)
                    list.appendValue(c);
                else
                    list.appendValue(containerId);
            }
            else
            {
                list.appendValue(containerId);
            }
            list.unsafeAppend(")");
        }

        SQLFragment select = new SQLFragment();

        if (!includedChildTypes.isEmpty())
        {
            select.unsafeAppend("SELECT c.EntityId FROM ");
            select.append(CoreSchema.getInstance().getTableInfoContainers(), "c");
            // Need to add cast to make Postgres happy
            select.unsafeAppend(" INNER JOIN (SELECT CAST(Id AS ");
            select.append(schema.getSqlDialect().getGuidTypeAsSql());
            select.unsafeAppend(") AS Id FROM (VALUES ");
            select.append(list);
            select.unsafeAppend(") as _containerids_ (Id) ");
            // Filter based on the container's ID, or the container is a child of the ID and of type workbook
            select.unsafeAppend(") x ON c.EntityId = x.Id OR (c.Parent = x.Id AND c.Type ");
            schema.getSqlDialect().appendInClauseSql(select, includedChildTypes);
            select.unsafeAppend(")");
        }
        else if (ids.size() < 10 || !useCTE())
        {
            SQLFragment result = new SQLFragment(containerColumnSQL);
            result.unsafeAppend(" IN (").append(list).unsafeAppend(")");
            return result;
        }
        else
        {
            select.unsafeAppend ("SELECT EntityId FROM (VALUES ");
            select.append(list);
            select.unsafeAppend(") AS _containerids_ (EntityId)");
        }

        if (useCTE())
        {
            SQLFragment result = new SQLFragment(containerColumnSQL);
            String shortName = null != this.getType() ? this.getType().name() : this.getClass().getSimpleName();
            String cteKey = this.getClass().getName()+":"+ container.getId();
            SQLFragment token = result.addCommonTableExpressionRef(schema.getSqlDialect(), cteKey, "cte" + shortName + System.identityHashCode(this), select);
            result.unsafeAppend(" IN (SELECT EntityId");
            result.unsafeAppend(" FROM ").append(token);
            result.unsafeAppend(")");
            return result;
        }
        else
        {
            SQLFragment result = new SQLFragment(containerColumnSQL);
            result.unsafeAppend(" IN (");
            result.append(select);
            result.unsafeAppend(")");
            return result;
        }
    }

    public interface Factory
    {
        ContainerFilter create(Container c, User u);
    }

    public enum Type implements Factory
    {
        Current("Current folder")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new ContainerFilterWithPermission(c, user);
                    }
                },
        CurrentAndFirstChildren("Current folder and first children that are not workbooks")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new CurrentAndFirstChildren(c, user);
                    }
                },
        CurrentAndSubfolders("Current folder and subfolders")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new CurrentAndSubfolders(c, user);
                    }
                },
        CurrentAndSubfoldersPlusShared("Current folder, subfolders, and Shared project")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new CurrentAndSubfoldersPlusShared(c, user);
                    }
                },
        CurrentAndSiblings("Current folder and siblings")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new CurrentAndSiblings(c, user);
                    }
                },
        CurrentOrParentAndWorkbooks("Current folder and/or parent if the current folder is a workbook, plus all workbooks in this series")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new CurrentOrParentAndWorkbooks(c, user);
                    }
                },
        CurrentPlusProject("Current folder and project")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new CurrentPlusProject(c, user);
                    }
                },
        CurrentAndParents("Current folder and parent folders")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new CurrentAndParents(c, user);
                    }
                },
        Project("Project folder")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new Project(c, user);
                    }
                },
        CurrentPlusProjectAndShared("Current folder, project, and Shared project")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new CurrentPlusProjectAndShared(c, user);
                    }
                },
        AssayLocation("Current folder, project, and Shared project")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new AssayLocation(c, user);
                    }
                },
        WorkbookAndParent("Current workbook and parent")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new WorkbookAndParent(c, user);
                    }
                },
        StudyAndSourceStudy("Current study and its source/parent study")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new StudyAndSourceStudy(c, user, false);
                    }
                },
        AllFolders("All folders")
                {
                    @Override
                    public ContainerFilter create(Container c, User user)
                    {
                        return new AllFolders(user);
                    }
                },
        AllInProject("All folders in current project")
                {
                    @Override
                    public ContainerFilter create(Container container, User user)
                    {
                        return new AllInProject(container, user);
                    }
                },
        AllInProjectPlusShared("Current project, Shared project, and all folders in the current project")
                {
                    @Override
                    public ContainerFilter create(Container container, User user)
                    {
                        return new AllInProjectPlusShared(container, user);
                    }
                };


        private final String _description;

        Type(String description)
        {
            _description = description;
        }

        @Override
        public String toString()
        {
            return _description;
        }

        @Override
        public abstract ContainerFilter create(Container container, User user);

        public ContainerFilter create(ContainerUser cu)
        {
            return create(cu.getContainer(), cu.getUser());
        }
    }

    public static ContainerFilter current(Container c, User user)
    {
        return Type.Current.create(c, user);
    }

    public static ContainerFilter current(ContainerUser cu)
    {
        return Type.Current.create(cu);
    }

    private static ContainerFilter _everythingUnsafe = null;

    /** Use this with extreme caution - this doesn't check permissions! */
    public static synchronized ContainerFilter getUnsafeEverythingFilter()
    {
        if (_everythingUnsafe == null)
        {
            _everythingUnsafe = new InternalNoContainerFilter();
        }
        return _everythingUnsafe;
    }

    public static class ContainerFilterWithPermission extends ContainerFilter
    {
        public ContainerFilterWithPermission(Container c, User user)
        {
            super(c, user);
            Objects.requireNonNull(c);
            Objects.requireNonNull(user);
        }

        @Override
        public String getCacheKey()
        {
            return getDefaultCacheKey(_container, _user);
        }

        public final SQLFragment getSQLFragment(DbSchema schema, FieldKey containerColumnFieldKey, Class<? extends Permission> permission, @NotNull Set<Role> contextualRoles)
        {
            return getSQLFragment(schema, new SQLFragment().appendIdentifier(containerColumnName(containerColumnFieldKey)), permission, contextualRoles, true);
        }

        public SQLFragment getSQLFragment(DbSchema schema, SQLFragment containerColumnSQL, Class<? extends Permission> permission, @NotNull Set<Role> contextualRoles, boolean allowNulls)
        {
            SecurityLogger.indent("ContainerFilter");
            Collection<GUID> ids;
            if (permission == ReadPermission.class && contextualRoles.isEmpty())
                ids = getIds();
            else
                ids = generateIds(_container, permission, contextualRoles);
            SecurityLogger.outdent();
            return getSQLFragment(schema, _container, containerColumnSQL, ids, allowNulls, getIncludedChildTypes());
        }

        /** return null means return all rows (1=1), empty collection means return no rows (1=0) */
        @Nullable
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> permission, @NotNull Set<Role> contextualRoles)
        {
            Set<GUID> result = new HashSet<>();
            if (currentContainer.hasPermission(_user, permission, contextualRoles))
            {
                result.add(currentContainer.getEntityId());
            }
            return result;
        }

        Collection<GUID> _cached = null;

        // If a permission is not explicitly passed, then use ReadPermission by default.  Otherwise, subclasses
        // of ContainerFilterWithUser should override generateIds method above that takes a permission.
        @Override
        public final Collection<GUID> getIds()
        {
            if (null == _cached)
                _cached = generateIds(_container, ReadPermission.class, Set.of());
            return _cached;
        }

        @Override
        public Type getType()
        {
            return Type.Current;
        }
    }

    public static class SimpleContainerFilter extends ContainerFilter
    {
        private final Collection<GUID> _ids;

        public SimpleContainerFilter(Collection<Container> containers)
        {
            super(null, null);
            _ids = toIds(containers);
        }

        @Override
        public String getCacheKey()
        {
            // container is ignored
            return getClass().getName() + "/" + StringUtils.join(_ids, ";");
        }

        @Override
        public Collection<GUID> getIds()
        {
            return _ids;
        }

        @Override
        public Type getType()
        {
            return null;
        }
    }

    public static class SimpleContainerFilterWithUser extends ContainerFilterWithPermission
    {
        private final Collection<GUID> _ids;

        public SimpleContainerFilterWithUser(User user, Container c)
        {
            this(user, Collections.singleton(c));
        }

        public SimpleContainerFilterWithUser(User user, Collection<Container> containers)
        {
            super(ContainerManager.getRoot() /* Ignored, but we want non-null */, user);
            _ids = toIds(containers);
        }

        @Override
        public String getCacheKey()
        {
            // container is ignored
            return getClass().getName() + "/" + _user.getUserId() + "/" + StringUtils.join(_ids, ";");
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> permission, @NotNull Set<Role> contextualRoles)
        {
            Set<GUID> result;
            result = _ids.stream()
                .map(ContainerManager::getForId)
                .filter(Objects::nonNull)
                .filter(c -> c.hasPermission(_user, permission, contextualRoles))
                .map(Container::getEntityId)
                .collect(Collectors.toSet());
            return result;
        }

        @Override
        public Type getType()
        {
            return null;
        }
    }

    public static class CurrentPlusExtras extends ContainerFilterWithPermission
    {
        private final Collection<Container> _extraContainers;

        public CurrentPlusExtras(Container current, User user, Container... extraContainers)
        {
            this(current, user, Arrays.asList(extraContainers));
        }
        public CurrentPlusExtras(Container current, User user, Collection<Container> extraContainers)
        {
            super(current, user);

            // Note: don't force upstream code to consider this
            _extraContainers = new ArrayList<>(extraContainers);
            _extraContainers.removeIf(c -> c.getContainerType().isDuplicatedInContainerFilter());
        }

        @Override
        public String getCacheKey()
        {
            StringBuilder sb = new StringBuilder(super.getCacheKey());
            _extraContainers.stream().map(Container::getRowId).forEach(id -> sb.append(id).append("/"));
            return sb.toString();
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            assert _container.equals(currentContainer);

            Set<Container> containers = new HashSet<>();
            if (currentContainer.hasPermission(_user, perm, contextualRoles))
                containers.add(currentContainer);
            for (Container extraContainer : _extraContainers)
            {
                if (extraContainer.hasPermission(_user, perm, contextualRoles))
                {
                    containers.add(extraContainer);
                }
            }
            return toIds(containers);
        }

        @Override
        public Type getType()
        {
            return null;
        }
    }

    public static class CurrentAndFirstChildren extends ContainerFilterWithPermission
    {
        CurrentAndFirstChildren(Container c, User user)
        {
            super(c, user);
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            assert _container.equals(currentContainer);

            Set<Container> containers = new HashSet<>();
            for(Container c : ContainerManager.getChildren(currentContainer, _user, perm, contextualRoles))
            {
                if (c.isInFolderNav() && c.hasPermission(_user, perm, contextualRoles))
                {
                    containers.add(c);
                }
            }
            if (currentContainer.hasPermission(_user, perm, contextualRoles))
                containers.add(currentContainer);
            return toIds(containers);
        }

        @Override
        public Type getType()
        {
            return Type.CurrentAndFirstChildren;
        }
    }

    public static class CurrentAndSubfolders extends ContainerFilterWithPermission
    {
        CurrentAndSubfolders(Container c, User user)
        {
            super(c, user);
        }

        @Override
        public SQLFragment getSQLFragment(DbSchema schema, SQLFragment containerColumnSQL, Class<? extends Permission> permission, @NotNull Set<Role> contextualRoles, boolean allowNulls)
        {
            if (_user.hasRootAdminPermission() && _container.isRoot())
                return SQLFragment.unsafe("1 = 1");
            return super.getSQLFragment(schema, containerColumnSQL, permission, contextualRoles, allowNulls);
        }

        @Override
        public @NotNull Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            assert _container.equals(currentContainer);

            List<Container> containers = new ArrayList<>(removeDuplicatedContainers(ContainerManager.getAllChildren(currentContainer, _user, perm, contextualRoles)));
            if (currentContainer.hasPermission(_user, perm, contextualRoles))
                containers.add(currentContainer);
            return toIds(containers);
        }

        @Override
        public Type getType()
        {
            return Type.CurrentAndSubfolders;
        }
    }


    public static class CurrentPlusProject extends ContainerFilterWithPermission
    {
        CurrentPlusProject(Container c, User user)
        {
            super(c, user);
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            Set<Container> containers = getContainers(currentContainer, perm, contextualRoles);
            return toIds(containers);
        }

        private @NotNull Set<Container> getContainers(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            assert _container.equals(currentContainer);

            Set<Container> containers = new HashSet<>();
            if (currentContainer.hasPermission(_user, perm, contextualRoles))
                containers.add(currentContainer);
            Container project = currentContainer.getProject();
            if (project != null && project.hasPermission(_user, perm, contextualRoles))
            {
                containers.add(project);
            }
            return containers;
        }

        @Override
        public Type getType()
        {
            return Type.CurrentPlusProject;
        }
    }

    public static class CurrentAndParents extends ContainerFilterWithPermission
    {
        public CurrentAndParents(Container c, User user)
        {
            super(c, user);
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            assert _container.equals(currentContainer);

            Set<Container> containers = new HashSet<>();
            do
            {
                if (currentContainer.hasPermission(_user, perm, contextualRoles))
                {
                    containers.add(currentContainer);
                }
                currentContainer = currentContainer.getParent();
            }
            while (currentContainer != null && !currentContainer.isRoot());
            return toIds(containers);
        }

        @Override
        public Type getType()
        {
            return Type.CurrentAndParents;
        }
    }

    public static class AssayLocation extends ContainerFilterWithPermission
    {
        public AssayLocation(Container c, User user)
        {
            super(c, user);
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            assert _container.equals(currentContainer);

            Set<Container> containers = currentContainer.getContainersFor(ContainerType.DataType.protocol);
            return containers.stream()
                    .filter(container -> container.hasPermission(_user, perm, contextualRoles))
                    .map(Container::getEntityId)
                    .collect(Collectors.toList());
        }

        @Override
        public Type getType()
        {
            return Type.AssayLocation;
        }
    }

    public static class WorkbookAndParent extends ContainerFilterWithPermission
    {
        public WorkbookAndParent(Container c, User user)
        {
            super(c, user);
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            assert _container.equals(currentContainer);

            Set<GUID> result = new HashSet<>();
            if (currentContainer.hasPermission(_user, perm, contextualRoles))
            {
                result.add(currentContainer.getEntityId());
            }
            if (currentContainer.isWorkbook() && currentContainer.getParent().hasPermission(_user, perm, contextualRoles))
            {
                result.add(currentContainer.getParent().getEntityId());
            }
            return result;
        }

        @Override
        public Type getType()
        {
            return Type.WorkbookAndParent;
        }
    }

    public static class CurrentOrParentAndChildrenOfType extends ContainerFilterWithPermission
    {
        Set<String> _includedChildTypes;

        public CurrentOrParentAndChildrenOfType(Container c, User user, Set<String> includedChildTypes)
        {
            super(c, user);
            _includedChildTypes = includedChildTypes;
        }

        @Override
        public Set<String> getIncludedChildTypes()
        {
            return _includedChildTypes;
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            assert _container.equals(currentContainer);

            Set<GUID> result = new HashSet<>();

            if (_includedChildTypes.contains(currentContainer.getType()))
            {
                if (currentContainer.getParent().hasPermission(_user, perm, contextualRoles))
                    result.add(currentContainer.getParent().getEntityId());
            }
            else
            {
                if (currentContainer.hasPermission(_user, perm, contextualRoles))
                    result.add(currentContainer.getEntityId());
            }

            return result;
        }

        @Override
        public Type getType()
        {
            return null;
        }
    }

    public static class CurrentOrParentAndWorkbooks extends CurrentOrParentAndChildrenOfType
    {
        public CurrentOrParentAndWorkbooks(Container c, User user)
        {
            super(c, user, Collections.singleton(WorkbookContainerType.NAME));
        }

        @Override
        public Type getType()
        {
            return Type.CurrentOrParentAndWorkbooks;
        }
    }

    public static class CurrentAndSiblings extends ContainerFilterWithPermission
    {
        CurrentAndSiblings(Container c, User user)
        {
            super(c, user);
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            assert _container.equals(currentContainer);

            Set<GUID> result = new HashSet<>();

            if (currentContainer.isRoot() && currentContainer.hasPermission(_user, perm, contextualRoles))
                result.add(currentContainer.getEntityId());  //if not root, we will add the current container below

            Container parent = currentContainer.getParent();
            if(parent != null)
            {
                for(Container c : parent.getChildren())
                {
                    if (c.hasPermission(_user, perm, contextualRoles))
                    {
                        result.add(c.getEntityId());
                    }
                }
            }

            return result;
        }

        @Override
        public Type getType()
        {
            return Type.CurrentAndSiblings;
        }
    }

    public static class StudyAndSourceStudy extends ContainerFilterWithPermission
    {
        private final boolean _skipPermissionChecks;

        public StudyAndSourceStudy(Container c, User user, boolean skipPermissionChecks)
        {
            super(c, user);
            _skipPermissionChecks = skipPermissionChecks;
        }

        @Override
        public String getCacheKey()
        {
            return super.getCacheKey() + _skipPermissionChecks;
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            assert _container.equals(currentContainer);

            Set<GUID> result = new HashSet<>();
            if (_skipPermissionChecks || currentContainer.hasPermission(_user, perm, contextualRoles))
            {
                result.add(currentContainer.getEntityId());
            }

            return result;
        }

        @Override
        public Type getType()
        {
            return Type.StudyAndSourceStudy;
        }
    }

    public static class Project extends ContainerFilterWithPermission
    {
        public Project(Container c, User user)
        {
            super(c.isRoot() ? c : c.getProject(), user);
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> permission, @NotNull Set<Role> contextualRoles)
        {
            Container project = currentContainer.getProject();
            if (null == project || !project.hasPermission(_user, permission, contextualRoles))
                return Collections.emptyList();
            return Collections.singleton(project.getEntityId());
        }

        @Override
        public Type getType()
        {
            return Type.Project;
        }
    }


    public static class CurrentPlusProjectAndShared extends ContainerFilterWithPermission
    {
        public CurrentPlusProjectAndShared(Container c, User user)
        {
            super(c, user);
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            Set<Container> containers = new CurrentPlusProject(_container, _user).getContainers(currentContainer, perm, contextualRoles);
            Container shared = ContainerManager.getSharedContainer();
            if (shared.hasPermission(_user, perm, contextualRoles))
            {
                containers.add(shared);
            }
            return toIds(containers);
        }

        @Override
        public Type getType()
        {
            return Type.CurrentPlusProjectAndShared;
        }
    }


    public static class CurrentAndSubfoldersPlusShared extends CurrentAndSubfolders
    {
        public CurrentAndSubfoldersPlusShared(Container c, User user)
        {
            super(c, user);
        }

        @Override
        public @NotNull Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            var containers = super.generateIds(currentContainer, perm, contextualRoles);
            var shared = ContainerManager.getSharedContainer();

            if (shared.hasPermission(_user, perm, contextualRoles))
                containers.add(shared.getEntityId());

            return containers;
        }

        @Override
        public Type getType()
        {
            return Type.CurrentAndSubfoldersPlusShared;
        }
    }


    public static class AllInProject extends ContainerFilterWithPermission
    {
        public AllInProject(Container c, User user)
        {
            super(c, user);
        }

        @Override
        public @Nullable Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            assert _container.equals(currentContainer);

            Container project = currentContainer.isProject() ? currentContainer : currentContainer.getProject();
            if (project == null)
            {
                // Don't allow anything
                return Collections.emptySet();
            }
            Set<Container> containers = new HashSet<>(removeDuplicatedContainers(ContainerManager.getAllChildren(project, _user, perm, contextualRoles)));
            if (project.hasPermission(_user, perm, contextualRoles))
                containers.add(project);
            return toIds(containers);
        }

        @Override
        public Type getType()
        {
            return Type.AllInProject;
        }
    }

    public static class AllInProjectPlusShared extends AllInProject
    {
        public AllInProjectPlusShared(Container c, User user)
        {
            super(c, user);
        }

        @Override
        public @NotNull Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            Collection<GUID> containers = super.generateIds(currentContainer, perm, contextualRoles);
            var shared = ContainerManager.getSharedContainer();

            if (shared.hasPermission(_user, perm, contextualRoles))
                containers.add(shared.getEntityId());

            return containers;
        }

        @Override
        public Type getType()
        {
            return Type.AllInProjectPlusShared;
        }
    }

    public static class AllFolders extends ContainerFilterWithPermission
    {
        public AllFolders(User user)
        {
            super(ContainerManager.getRoot(), user);
        }

        @Override
        public Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> perm, @NotNull Set<Role> contextualRoles)
        {
            if (_user.hasRootAdminPermission())
            {
                // Don't bother filtering, the user can see everything
                return null;
            }
            List<Container> containers = ContainerManager.getAllChildren(ContainerManager.getRoot(), _user, perm, contextualRoles);
            Set<GUID> ids = containers.stream()
                .filter(c -> !c.isDuplicatedInContainerFilter())
                .map(Container::getEntityId)
                .collect(Collectors.toSet());
            if (ContainerManager.getRoot().hasPermission(_user, perm, contextualRoles))
            {
                ids.add(ContainerManager.getRoot().getEntityId());
            }
            return ids;
        }

        @Override
        public Type getType()
        {
            return Type.AllFolders;
        }
    }

    /**
     * This container filter type is uniquely specified for the scenario of importing data cross-folder.
     * - When importing in a project, the scope of the data is the project, and all subfolders plus shared.
     * - When importing into a subfolder, the scope of the data is the subfolder, and the project plus shared.
     * - However, when resolving the scope of a lookup within that data during an import, we retain the behavior from
     *  {@link QueryService#getContainerFilterForLookups}.
     * See Issue 52504, Issue 53803
     */
    public static class ProductFolderImport extends ContainerFilterWithPermission
    {
        ContainerFilterWithPermission _cf;

        public ProductFolderImport(Container c, User user)
        {
            super(c, user);

            if (c.isProject())
                _cf = new AllInProjectPlusShared(c, user);
            else
                _cf = new CurrentPlusProjectAndShared(c, user);
        }

        @Override
        public @Nullable Collection<GUID> generateIds(Container currentContainer, Class<? extends Permission> permission, @NotNull Set<Role> contextualRoles)
        {
            return _cf.generateIds(currentContainer, permission, contextualRoles);
        }

        public @NotNull ContainerFilter getContainerFilterForLookups(Container container, User user)
        {
            var cf = QueryService.get().getContainerFilterForLookups(container, user);
            return cf == null ? this : cf;
        }

        @Override
        public Type getType()
        {
            return null;
        }
    }

    public static class InternalNoContainerFilter extends ContainerFilter
    {
        public InternalNoContainerFilter()
        {
            super(null, null);
        }

        @Override
        public String getCacheKey()
        {
            return "EVERYTHING";
        }

        @Override
        public SQLFragment getSQLFragment(DbSchema schema, FieldKey containerColumnFieldKey, Map<FieldKey, ? extends ColumnInfo> columnMap)
        {
            return SQLFragment.unsafe("1=1");
        }

        @Override
        public SQLFragment getSQLFragment(DbSchema schema, SQLFragment containerColumnSQL)
        {
            return SQLFragment.unsafe("1=1");
        }

        @Override
        public SQLFragment getSQLFragment(DbSchema schema, SQLFragment containerColumnSQL, boolean allowNulls)
        {
            return SQLFragment.unsafe("1=1");
        }

        @Override
        public @Nullable Collection<GUID> getIds()
        {
            return null;
        }

        @Override
        public Type getType()
        {
            return null;
        }
    }


    public static @NotNull Set<GUID> toIds(Collection<Container> containers)
    {
        return containers.stream()
            .map(Container::getEntityId)
            .collect(Collectors.toSet());
    }

    public static class ContainerClause extends FilterClause
    {
        private final DbSchema _schema;
        private final FieldKey _fieldKey;
        private final ContainerFilter _filter;
        private final Class<? extends Permission> _permission;

        public ContainerClause(DbSchema schema, FieldKey fieldKey, ContainerFilter filter)
        {
            this(schema, fieldKey, filter, null);
        }

        public ContainerClause(DbSchema schema, FieldKey fieldKey, ContainerFilter filter, @Nullable Class<? extends Permission> permission)
        {
            _schema = schema;
            _fieldKey = fieldKey;
            _filter = filter;
            _permission = permission != null ? permission : ReadPermission.class;
        }

        @Override
        public List<FieldKey> getFieldKeys()
        {
            return Collections.singletonList(_fieldKey);
        }

        @Override
        public LabKeySQLFragment getLabKeySQLWhereClause(Map<FieldKey, ? extends ColumnInfo> columnMap)
        {
            throw new UnsupportedOperationException();
        }

        @Override
        public SQLFragment toSQLFragment(Map<FieldKey, ? extends ColumnInfo> columnMap, SqlDialect dialect)
        {
            if (_filter instanceof ContainerFilterWithPermission filter)
            {
                return filter.getSQLFragment(_schema, _fieldKey, _permission, Set.of());
            }
            return _filter.getSQLFragment(_schema, _fieldKey, columnMap);
        }
    }


    static final Logger _log = LogManager.getLogger(ContainerFilter.class);

    // helper so that ContainerFilter logging can be traced using one logger class
    public static void logSetContainerFilter(ContainerFilter cf, String... parts)
    {
        if (!_log.isDebugEnabled())
            return;
        _log.debug("setContainerFilter( {}, {} )", StringUtils.join(parts, " "), cf);
    }


    public static class TestCase extends Assert
    {
        @Test
        public void testCacheKey()
        {
            Container home = ContainerManager.getHomeContainer();
            Container shared = ContainerManager.getSharedContainer();
            Container test = JunitUtil.getTestContainer();
            User user = TestContext.get().getUser();

            assertNotEquals(home, test);

            assertEquals(current(home, user).getCacheKey(), current(home, user).getCacheKey());
            assertNotEquals(current(home, user).getCacheKey(), current(test, user).getCacheKey());

            assertEquals(getUnsafeEverythingFilter().getCacheKey(), new InternalNoContainerFilter().getCacheKey());

            assertEquals(new CurrentPlusExtras(home, user, shared).getCacheKey(), new CurrentPlusExtras(home, user, shared).getCacheKey());
            assertNotEquals(new CurrentPlusExtras(home, user, shared).getCacheKey(), new CurrentPlusExtras(test, user, shared).getCacheKey());
            assertNotEquals(new CurrentPlusExtras(home, user, shared).getCacheKey(), new CurrentPlusExtras(home, user, test).getCacheKey());
            assertNotEquals(new CurrentPlusExtras(home, user, shared).getCacheKey(), new CurrentPlusExtras(shared, user, home).getCacheKey());

            for (var type : Type.values())
            {
                assertEquals(type.name(), type.create(home, user).getCacheKey(), type.create(home, user).getCacheKey());
                if (type == Type.AllFolders)
                    assertEquals(type.name(), type.create(home, user).getCacheKey(), type.create(shared, user).getCacheKey());
                else
                    assertNotEquals(type.name(), type.create(home, user).getCacheKey(), type.create(shared, user).getCacheKey());
            }

            for (var outer : Type.values())
            {
                String outerKey = outer.create(home, user).getCacheKey();
                for (var inner : Type.values())
                {
                    if (outer == inner)
                        continue;
                    assertNotEquals(outerKey, inner.create(home, user).getCacheKey());
                }
            }
        }
    }
}
