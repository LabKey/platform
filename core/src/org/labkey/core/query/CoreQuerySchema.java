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
package org.labkey.core.query;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.data.BaseColumnInfo;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.Container.LockState;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerForeignKey;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.ContainerTable;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DataColumn;
import org.labkey.api.data.DisplayColumn;
import org.labkey.api.data.DisplayColumnFactory;
import org.labkey.api.data.ForeignKey;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.LookupColumn;
import org.labkey.api.data.MultiValuedForeignKey;
import org.labkey.api.data.MultiValuedLookupColumn;
import org.labkey.api.data.MutableColumnInfo;
import org.labkey.api.data.MvUtil;
import org.labkey.api.data.NullColumnInfo;
import org.labkey.api.data.RenderContext;
import org.labkey.api.data.Results;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.FilteredTable;
import org.labkey.api.query.LookupForeignKey;
import org.labkey.api.query.QueryDefinition;
import org.labkey.api.query.QueryException;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.QuerySettings;
import org.labkey.api.query.QueryView;
import org.labkey.api.query.UserSchema;
import org.labkey.api.reports.model.ViewCategoryManager;
import org.labkey.api.security.AuthenticationManager;
import org.labkey.api.security.Group;
import org.labkey.api.security.SecurityLogger;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.UserPrincipal;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.security.permissions.ApplicationAdminPermission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.permissions.SeeGroupDetailsPermission;
import org.labkey.api.security.permissions.SeeUserDetailsPermission;
import org.labkey.api.security.permissions.TroubleshooterPermission;
import org.labkey.api.security.permissions.UserManagementPermission;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.security.roles.SeeUserAndGroupDetailsRole;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.view.ViewContext;
import org.labkey.core.security.UserApiKeyQueryView;
import org.labkey.core.workbook.WorkbookQueryView;
import org.labkey.core.workbook.WorkbooksTableInfo;
import org.junit.Test;
import org.springframework.validation.BindException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class CoreQuerySchema extends UserSchema
{
    private Set<Integer> _folderUserIds;
    private final boolean _mustCheckPermissions;

    public static final String NAME = "core";
    public static final String USERS_TABLE_NAME = "Users";
    public static final String GROUPS_TABLE_NAME = "Groups";
    public static final String USERS_AND_GROUPS_TABLE_NAME = "UsersAndGroups";
    public static final String SITE_USERS_TABLE_NAME = "SiteUsers";
    public static final String PRINCIPALS_TABLE_NAME = "Principals";
    public static final String MEMBERS_TABLE_NAME = "Members";
    public static final String MODULES_TABLE_NAME = "Modules";
    public static final String CONTAINERS_TABLE_NAME = "Containers";
    public static final String WORKBOOKS_TABLE_NAME = "Workbooks";
    public static final String FILES_TABLE_NAME = "Files";
    public static final String QCSTATE_TABLE_NAME = "QCState";
    public static final String DATA_STATES_TABLE_NAME = "DataStates";
    public static final String API_KEYS_TABLE_NAME = "APIKeys";
    public static final String USER_API_KEYS_TABLE_NAME = "UserAPIKeys";
    public static final String MISSING_VALUE_INDICATOR_TABLE_NAME = "MVIndicators";
    public static final String USERS_MSG_SETTINGS_TABLE_NAME = "UsersMsgPrefs";
    public static final String SCHEMA_DESCR = "Contains data about the system users and groups.";
    public static final String VIEW_CATEGORY_TABLE_NAME = "ViewCategory";
    public static final String SHORT_URL_TABLE_NAME = "ShortURL";
    public static final String ATTACHMENTS_TABLE_NAME = "Attachments";
    public static final String REPORTS_TABLE_NAME = "Reports";

    public CoreQuerySchema(User user, Container c)
    {
        this(user, c, true);
    }

    public CoreQuerySchema(User user, Container c, boolean mustCheckPermissions)
    {
        super(NAME, SCHEMA_DESCR, user, c, CoreSchema.getInstance().getSchema());
        _mustCheckPermissions = mustCheckPermissions;
    }

    @Override
    public @NotNull QueryView createView(ViewContext context, @NotNull QuerySettings settings, BindException errors)
    {
        if (WORKBOOKS_TABLE_NAME.equalsIgnoreCase(settings.getQueryName()))
        {
            return new WorkbookQueryView(context, this);
        }
        else if (USER_API_KEYS_TABLE_NAME.equalsIgnoreCase(settings.getQueryName()))
        {
            return new UserApiKeyQueryView(context, this);
        }
        return super.createView(context, settings, errors);
    }

    @Override
    public Set<String> getTableNames()
    {
        // USER_API_KEYS_TABLE_NAME is deliberately not added here; this table is accessible via the ApiKeyViewProvider
        Set<String> names = PageFlowUtil.set(
            USERS_TABLE_NAME, SITE_USERS_TABLE_NAME, PRINCIPALS_TABLE_NAME, MODULES_TABLE_NAME, MEMBERS_TABLE_NAME,
            CONTAINERS_TABLE_NAME, WORKBOOKS_TABLE_NAME, QCSTATE_TABLE_NAME, DATA_STATES_TABLE_NAME,
            VIEW_CATEGORY_TABLE_NAME, MISSING_VALUE_INDICATOR_TABLE_NAME);

        if (getUser().isTroubleshooter())
            names.add(ATTACHMENTS_TABLE_NAME);

        if (getContainer().hasPermission(getUser(), AdminPermission.class))
            names.add(REPORTS_TABLE_NAME);

        if (getUser().hasRootPermission(UserManagementPermission.class))
            names.add(API_KEYS_TABLE_NAME);

        if (getContainer().hasPermission(getUser(), SeeGroupDetailsPermission.class))
        {
            names.add(GROUPS_TABLE_NAME);
            names.add(USERS_AND_GROUPS_TABLE_NAME);
        }

        return names;
    }


    @Override
    public TableInfo createTable(String name, ContainerFilter cf)
    {
        if (USERS_TABLE_NAME.equalsIgnoreCase(name))
            return getUsers();
        if (SITE_USERS_TABLE_NAME.equalsIgnoreCase(name))
            return getSiteUsers();
        if (PRINCIPALS_TABLE_NAME.equalsIgnoreCase(name))
            return getPrincipals();
        if (MODULES_TABLE_NAME.equalsIgnoreCase(name))
            return getModules();
        if (MEMBERS_TABLE_NAME.equalsIgnoreCase(name))
            return getMembers();
        if (GROUPS_TABLE_NAME.equalsIgnoreCase(name) && getContainer().hasPermission(getUser(), SeeGroupDetailsPermission.class))
            return getGroups();
        if (USERS_AND_GROUPS_TABLE_NAME.equalsIgnoreCase(name) && getContainer().hasPermission(getUser(), SeeGroupDetailsPermission.class))
            return getUsersAndGroupsTable();
        if (WORKBOOKS_TABLE_NAME.equalsIgnoreCase(name))
            return getWorkbooks(cf);
        if (CONTAINERS_TABLE_NAME.equalsIgnoreCase(name))
            return getContainers(cf);
        if (USERS_MSG_SETTINGS_TABLE_NAME.equalsIgnoreCase(name) && getContainer().hasPermission(getUser(), AdminPermission.class))
        {
            UsersMsgPrefTable result = new UsersMsgPrefTable(this, CoreSchema.getInstance().getSchema().getTable(USERS_TABLE_NAME));
            result.init();
            addGroupsColumn(result);
            return result;
        }
        // Files table is not visible
        if (FILES_TABLE_NAME.equalsIgnoreCase(name))
            return getFilesTable();
        if (QCSTATE_TABLE_NAME.equalsIgnoreCase(name))
           return getQCStatesTable(cf);
        if (DATA_STATES_TABLE_NAME.equalsIgnoreCase(name))
            return getDataStatesTable(cf);
        if (API_KEYS_TABLE_NAME.equalsIgnoreCase(name) && getUser().hasRootPermission(UserManagementPermission.class))
            return new ApiKeysTableInfo(this, false);
        if (USER_API_KEYS_TABLE_NAME.equalsIgnoreCase(name))
            return new ApiKeysTableInfo(this, true);
        if (VIEW_CATEGORY_TABLE_NAME.equalsIgnoreCase(name))
            return new ViewCategoryTable(ViewCategoryManager.getInstance().getTableInfoCategories(), this, cf);
        if (MISSING_VALUE_INDICATOR_TABLE_NAME.equalsIgnoreCase(name))
            return getMVIndicatorTable(cf);
        if (SHORT_URL_TABLE_NAME.equalsIgnoreCase(name) && ShortUrlTableInfo.canDisplayTable(getUser(), getContainer()))
            return new ShortUrlTableInfo(this);
        if (ATTACHMENTS_TABLE_NAME.equalsIgnoreCase(name) && getUser().isTroubleshooter())
            return new AttachmentsTable(this, cf);
        if (REPORTS_TABLE_NAME.equalsIgnoreCase(name) && getContainer().hasPermission(getUser(), AdminPermission.class))
            return new ReportsTable(this, cf);

        return null;
    }

    public static boolean canSeePostgresStateQueries(Container container, UserPrincipal user)
    {
        return container.isRoot() &&
                (container.hasPermission(user, ApplicationAdminPermission.class) || container.hasPermission(user, TroubleshooterPermission.class));
    }

    public TableInfo getWorkbooks(ContainerFilter cf)
    {
        return new WorkbooksTableInfo(this, cf);
    }

    public TableInfo getContainers(ContainerFilter cf)
    {
        return new ContainerTable(this, cf);
    }

    public TableInfo getGroups()
    {
        TableInfo principalsBase = CoreSchema.getInstance().getTableInfoPrincipals();
        // We apply a special filter for containers below, so don't filter here too
        FilteredTable<CoreQuerySchema> groups = new FilteredTable<>(principalsBase, this)
        {
            @Override
            public boolean supportsContainerFilter()
            {
                return false;
            }

            @Override
            protected void applyContainerFilter(ContainerFilter filter)
            {
                //ignore
            }
        };
        groups.setName("Groups");

        //expose UserId, Name, Container, and Type
        var col = groups.wrapColumn(principalsBase.getColumn("UserId"));
        col.setKeyField(true);
        col.setReadOnly(true);
        col.setUserEditable(false);
        col.setShownInInsertView(false);
        col.setShownInUpdateView(false);
        groups.addColumn(col);

        col = groups.wrapColumn(principalsBase.getColumn("Name"));
        col.setReadOnly(true);
        groups.addColumn(col);

        col = groups.wrapColumn(principalsBase.getColumn("Type"));
        col.setReadOnly(true);
        groups.addColumn(col);

        col = groups.wrapColumn(principalsBase.getColumn("Container"));
        groups.addColumn(col);

        List<FieldKey> defCols = new ArrayList<>();
        defCols.add(FieldKey.fromParts("Name"));
        defCols.add(FieldKey.fromParts("Type"));
        defCols.add(FieldKey.fromParts("Container"));
        groups.setDefaultVisibleColumns(defCols);

        //filter for just groups
        groups.addCondition(SQLFragment.unsafe("Type IN ('g','r')"));
        
        //filter out inactive
        groups.addCondition(SQLFragment.unsafe("Active = ?", true));

        // always include root plus current container's project
        groups.addCondition(getRootPlusProjectCondition());

        //if guest add null filter
        if (getUser().isGuest())
            addNullSetFilter(groups);

        groups.setDescription("Contains all site groups and groups defined in the current project." +
            " This table is available only to administrators plus users who have been granted the '" + SeeUserAndGroupDetailsRole.NAME + "' site role.");
        
        return groups;
    }

    public TableInfo getSiteUsers()
    {
        UsersTable users = _getUserTable();

        // only root admins (i.e. site admins and app admins) are allowed to see all site users,
        // if the user is a guest, return an empty set, else just filter to the logged in user,
        // so the user can at least see and update their account info.

        User user = getUser();
        if (!user.hasRootPermission(UserManagementPermission.class) && !user.isSearchUser())
        {
            if (!user.isGuest())
            {
                ColumnInfo userid = users.getRealTable().getColumn("userid");
                users.addInClause(userid, Collections.singletonList(user.getUserId()));
            }
            else
                addNullSetFilter(users);
        }
        users.setName(SITE_USERS_TABLE_NAME);
        users.setDescription("Contains all users who have accounts on the server regardless of whether they are members of the current project or not." +
            " The data in this table are available only to site administrators. All other users see only the row for their own account.");

        addGroupsColumn(users);
        addAvatarColumn(users);

        toggleExpirationDateColumn(users);

        return users;
    }

    private void toggleExpirationDateColumn(FilteredTable<UserSchema> users)
    {
        var expirationDateCol = users.getMutableColumn(FieldKey.fromParts("ExpirationDate"));
        if (expirationDateCol != null)
        {
            if (AuthenticationManager.canSetUserExpirationDate(getUser(), getContainer()))
            {
                List<FieldKey> visibleColumns = new ArrayList<>(users.getDefaultVisibleColumns());
                visibleColumns.add(FieldKey.fromParts("ExpirationDate"));
                users.setDefaultVisibleColumns(visibleColumns);

                expirationDateCol.setHidden(false);
                expirationDateCol.setShownInDetailsView(true);
                expirationDateCol.setUserEditable(true);
                expirationDateCol.setShownInInsertView(true);
                expirationDateCol.setShownInUpdateView(true);
            }
        }
    }

    public TableInfo getPrincipals()
    {
        TableInfo principalsBase = CoreSchema.getInstance().getTableInfoPrincipals();
        FilteredTable<CoreQuerySchema> principals = new FilteredTable<>(principalsBase, this, ContainerFilter.getUnsafeEverythingFilter());

        //we expose userid, name and type via query
        var col = principals.wrapColumn(principalsBase.getColumn("UserId"));
        col.setKeyField(true);
        col.setHidden(true);
        col.setReadOnly(true);
        col.setUserEditable(false);
        col.setShownInInsertView(false);
        col.setShownInUpdateView(false);
        principals.addColumn(col);

        col = principals.wrapColumn(principalsBase.getColumn("Name"));
        col.setReadOnly(true);
        principals.addColumn(col);

        col = principals.wrapColumn(principalsBase.getColumn("Type"));
        col.setReadOnly(true);
        principals.addColumn(col);

        col = principals.wrapColumn(principalsBase.getColumn("Container"));
        col.setReadOnly(true);
        principals.addColumn(col);

        List<FieldKey> defCols = new ArrayList<>();
        defCols.add(FieldKey.fromParts("Name"));
        defCols.add(FieldKey.fromParts("Type"));
        defCols.add(FieldKey.fromParts("Container"));
        principals.setDefaultVisibleColumns(defCols);

        principals.getMutableColumnOrThrow("Container").setFk(new ContainerForeignKey(this));

        //filter out inactive
        principals.addCondition(SQLFragment.unsafe("Active=?", true));

        //filter for container is null or container = current-container
        principals.addCondition(SQLFragment.unsafe("Container IS NULL or Container=?", getContainer().getProject()));

        //only admins may see the principals
        if (!getContainer().hasPermission(getUser(), AdminPermission.class))
            addNullSetFilter(principals);

        principals.setDescription("Contains all principals (users and groups) who are members of the current project." +
            " The data in this table are available only to users with administrator permission in the current folder. All other users see no rows.");

        return principals;
    }

    public TableInfo getMembers()
    {
        TableInfo membersBase = CoreSchema.getInstance().getTableInfoMembers();
        FilteredTable<CoreQuerySchema> members = new FilteredTable<>(membersBase, this);

        var col = members.wrapColumn(membersBase.getColumn("UserId"));
        col.setKeyField(true);
        final boolean isUserManager = getUser().hasRootPermission(UserManagementPermission.class);
        col.setFk(new LookupForeignKey("UserId", "DisplayName")
        {
            @Override
            public TableInfo getLookupTableInfo()
            {
                return isUserManager ? getSiteUsers() : getUsers();
            }
        });
        members.addColumn(col);

        col = members.wrapColumn(membersBase.getColumn("GroupId"));
        col.setKeyField(true);
        col.setFk(new LookupForeignKey("UserId", "Name")
        {
            @Override
            public TableInfo getLookupTableInfo()
            {
                return getGroups();
            }
        });
        members.addColumn(col);

        //if user isn't an admin, add a null-set filter
        if (!getContainer().hasPermission(getUser(), AdminPermission.class))
        {
            addNullSetFilter(members);
        }
        else
        {
            CoreSchema coreSchema = CoreSchema.getInstance();

            SQLFragment groupIdSql = SQLFragment.unsafe("GroupId IN (SELECT UserId FROM ").append(coreSchema.getTableInfoPrincipals()).unsafeAppend(" WHERE ");
            groupIdSql.append(getRootPlusProjectCondition());
            groupIdSql.unsafeAppend(")");

            members.addCondition(groupIdSql);
        }

        List<FieldKey> defCols = new ArrayList<>();
        defCols.add(FieldKey.fromParts("UserId"));
        defCols.add(FieldKey.fromParts("GroupId"));
        members.setDefaultVisibleColumns(defCols);

        members.setDescription("Contains rows indicating which users are in which groups in the current project. The data in this table are available only to administrators.");

        return members;
    }

    private SQLFragment getRootPlusProjectCondition()
    {
        SQLFragment sql = SQLFragment.unsafe("Container IS NULL");
        Container project = getContainer().getProject();

        // Include this condition outside the root
        if (null != project)
        {
            sql.unsafeAppend(" OR Container = ?");
            sql.add(project);
        }

        return sql;
    }

    public TableInfo getUsers()
    {
        if (getContainer().isRoot())
            return getSiteUsers();

        UsersTable users = _getUserTable();

        //if the user is a guest, add a filter to produce a null set
        if (getUser().isGuest())
        {
            addNullSetFilter(users);
        }
        else
        {
            // All users with read permissions in this folder
            if (allActiveUsersCanRead(getContainer()))
            {
                users.addCondition(new SimpleFilter(FieldKey.fromParts("Active"), true));
            }
            else
            {
                if (_folderUserIds == null)
                {
                    _folderUserIds = SecurityManager.getUsersWithPermissions(getContainer(), Set.of(ReadPermission.class)).stream()
                        .map(UserPrincipal::getUserId)
                        .collect(Collectors.toSet());
                }
                ColumnInfo userid = users.getRealTable().getColumn("userid");
                users.addInClause(userid, _folderUserIds);
            }

            addGroupsColumn(users);
            addAvatarColumn(users);
        }

        return users;
    }

    // Every active user is a member of Guests and Site Users, so either one's Read grant covers them all unless project locking forbids some
    static boolean allActiveUsersCanRead(Container c)
    {
        Container project = c.getProject();
        if (null != project && project.getLockState().isLocked())
            return false;

        return Stream.of(Group.groupGuests, Group.groupUsers)
            .map(groupId -> Objects.requireNonNull(SecurityManager.getGroup(groupId)))
            .anyMatch(group -> c.hasPermission(null, group, ReadPermission.class));
    }

    private void addGroupsColumn(UsersTable users)
    {
        MutableColumnInfo groupsCol;
        if (users.isCanSeeDetails())
        {
            groupsCol = users.wrapColumn("Groups", users.getRealTable().getColumn("userid"));
            groupsCol.setFk(new MultiValuedForeignKey(new LookupForeignKey("User")
            {
                @Override
                public TableInfo getLookupTableInfo()
                {
                    return getMembersTable();
                }
            }, "Group"){
                @Override
                protected MultiValuedLookupColumn createMultiValuedLookupColumn(ColumnInfo lookupColumn, ColumnInfo parent, ColumnInfo childKey, ColumnInfo junctionKey, ForeignKey fk)
                {
                    ((LookupColumn)lookupColumn)._joinType = LookupColumn.JoinType.inner;
                    return super.createMultiValuedLookupColumn(lookupColumn, parent, childKey, junctionKey, fk);
                }
            });
            groupsCol.setDescription("List of the user's group memberships.");
            users.addColumn(groupsCol);
        }
        else
        {
            groupsCol = users.addColumn(new NullColumnInfo(users, "Groups", JdbcType.VARCHAR));
            groupsCol.setReadOnly(true);
        }

        groupsCol.setNullable(true);
        List<FieldKey> visibleColumns = new ArrayList<>(users.getDefaultVisibleColumns());
        visibleColumns.add(groupsCol.getFieldKey());
        users.setDefaultVisibleColumns(visibleColumns);
    }

    private void addAvatarColumn(UsersTable users)
    {
        var avatarCol = users.wrapColumn(UserAvatarDisplayColumnFactory.FIELD_KEY, users.getRealTable().getColumn("userid"));
        avatarCol.setDescription("Thumbnail icon associated with this user account.");
        avatarCol.setDisplayColumnFactory(new UserAvatarDisplayColumnFactory());
        avatarCol.setInputType("file");
        avatarCol.setHidden(true);
        avatarCol.setReadOnly(false);
        avatarCol.setNullable(true);
        users.addColumn(avatarCol);
    }


    protected TableInfo getMembersTable()
    {
        TableInfo membersBase = CoreSchema.getInstance().getTableInfoMembers();
        FilteredTable<CoreQuerySchema> result = new FilteredTable<>(membersBase, this);

        var userColumn = result.wrapColumn("User", membersBase.getColumn("UserId"));
        result.addColumn(userColumn);
        userColumn.setFk(new LookupForeignKey("UserId")
        {
            @Override
            public TableInfo getLookupTableInfo()
            {
                return getUser().hasRootPermission(UserManagementPermission.class) ? getSiteUsers() : getUsers();
            }
        });

        var groupColumn = result.wrapColumn("Group", membersBase.getColumn("GroupId"));
        result.addColumn(groupColumn);
        groupColumn.setFk(new LookupForeignKey("UserId")
        {
            @Override
            public TableInfo getLookupTableInfo()
            {
                return getGroups();
            }
        });

        return result;
    }

    private UsersTable _getUserTable()
    {
        UsersTable table = new UsersTable(this, CoreSchema.getInstance().getSchema().getTable(USERS_TABLE_NAME));
        table.setMustCheckPermissions(_mustCheckPermissions);
        table.init();
        return table;
    }

    protected ModulesTableInfo getModules()
    {
        return new ModulesTableInfo(this).init();
    }

    protected TableInfo getUsersAndGroupsTable()
    {
        QueryDefinition def = QueryService.get().createQueryDef(getUser(), getContainer(), this, "UsersAndGroups");
        def.setSql(
                """
                        SELECT\s
                          Users.UserId,
                          Users.DisplayName,
                          Users.Email,
                          'u' AS Type,
                          NULL AS Container
                        FROM Users
                        
                        UNION
                        
                        SELECT\s
                          Groups.Userid,
                          Groups.Name as DisplayName,
                          NULL AS Email,
                          Groups.Type,
                          Groups.Container
                        FROM Groups""");
        def.setMetadataXml(
                """
                        <tables xmlns="http://labkey.org/data/xml">
                          <table tableName="UsersAndGroups" tableDbType="NOT_IN_DB">
                            <description>Union of the Users and Groups tables</description>
                            <pkColumnName>UserId</pkColumnName>
                            <columns>
                              <column columnName="UserId">
                                <isKeyField>true</isKeyField>
                                <dimension>true</dimension>
                                <fk>
                                  <fkDbSchema>core</fkDbSchema>
                                  <fkTable>Users</fkTable>
                                  <fkColumnName>UserId</fkColumnName>
                                </fk>
                              </column>
                              <column columnName="Container">
                                <dimension>true</dimension>
                                <fk>
                                  <fkDbSchema>core</fkDbSchema>
                                  <fkTable>Containers</fkTable>
                                  <fkColumnName>EntityId</fkColumnName>
                                </fk>
                              </column>
                            </columns>
                          </table>
                        </tables>""");
        List<QueryException> errors = new ArrayList<>();
        TableInfo t;
        t = def.getTable(this, errors, true);
        if (!errors.isEmpty())
            throw errors.getFirst();
        ((BaseColumnInfo)t.getColumn("UserId")).setDisplayColumnFactory(new DisplayColumnFactory()
        {
            @Override
            public DisplayColumn createRenderer(ColumnInfo colInfo)
            {
                return new DataColumn(colInfo, false)
                {
                    @Override
                    public String renderURL(RenderContext ctx)
                    {
                        Object type = ctx.get(FieldKey.fromParts("Type"));
                        if (!"u".equals(type))
                            return null;
                        return super.renderURL(ctx);
                    }
                };
            }
        });
        return t;
    }


    protected TableInfo getFilesTable()
    {
        return new FileListTableInfo(this);
    }

    protected TableInfo getDataStatesTable(ContainerFilter cf)
    {
        return new DataStatesTableInfo(this, cf);
    }

    protected TableInfo getMVIndicatorTable(ContainerFilter cf)
    {
        // MV indicators are often inherited from parent containers. If that's the case, swap the container filter
        // so that the table shows the ones being used in this container
        Container owningContainer = MvUtil.getIndicatorsAndLabelsWithContainer(getContainer()).first;
        if ((cf == null || cf.getType() == ContainerFilter.Type.Current) && !owningContainer.equals(getContainer()))
        {
            cf = new ContainerFilter.SimpleContainerFilter(Collections.singleton(owningContainer));
        }
        FilteredTable<CoreQuerySchema> result = new FilteredTable<>(getDbSchema().getTable(MISSING_VALUE_INDICATOR_TABLE_NAME), this, cf);
        result.setDescription("Contains a row for each missing value indicator");
        result.wrapAllColumns(true);
        return result;
    }

    public TableInfo getQCStatesTable(ContainerFilter cf)
    {
        TableInfo dataStatesTable = getDataStatesTable(cf);
        FilteredTable<?> table = new FilteredTable<>(dataStatesTable, this);
        SQLFragment sql = SQLFragment.unsafe("(stateType IS NULL)");
        table.setName(QCSTATE_TABLE_NAME);

        table.addCondition(sql);
        table.addWrapColumn(dataStatesTable.getColumn("RowId"));
        table.addWrapColumn(dataStatesTable.getColumn("Label"));
        table.addWrapColumn(dataStatesTable.getColumn("Description"));
        table.addWrapColumn(dataStatesTable.getColumn("PublicData"));
        return table;
    }

    protected void addNullSetFilter(FilteredTable<?> table)
    {
        table.addCondition(SQLFragment.unsafe("1=2"), FieldKey.fromParts("UserId"));
    }

    public boolean getMustCheckPermissions()
    {
        return _mustCheckPermissions;
    }

    @Override
    public boolean canReadSchema()
    {
        SecurityLogger.indent("CoreQuerySchema.canReadSchema()");
        try
        {
            if (!getMustCheckPermissions())
                SecurityLogger.log("getMustCheckPermissions()==false", getUser(), null, true);
            if (!getMustCheckPermissions())
                return true;
            User user = getUser();
            if (null == user)
                return false;
            if (getContainer().isRoot())
            {
                // NOTE: as usual does not override TableInfo.hasPermission()
                if (getContainer().hasOneOf(user, Set.of(SeeUserDetailsPermission.class, TroubleshooterPermission.class)))
                    return true;
            }
            return super.canReadSchema();
        }
        finally
        {
            SecurityLogger.outdent();
        }
    }

    public static boolean requiresProfileUpdate(User user)
    {
        // This gets called on every authentication, possibly including admins installing or upgrading the server. Skip
        // the check if the server is upgrading or starting up... the exp schema might not even exist.
        if (!ModuleLoader.getInstance().isStartupComplete())
            return false;

        Container c = ContainerManager.getRoot();
        Domain domain = null;
        if (null != PropertyService.get())
        {
            String domainURI = UsersDomainKind.getDomainURI("core", CoreQuerySchema.USERS_TABLE_NAME, UsersDomainKind.getDomainContainer(), user);
            domain = PropertyService.get().getDomain(UsersDomainKind.getDomainContainer(), domainURI);
        }

        if (domain != null)
        {
            try
            {
                List<String> requiredFields = domain.getProperties()
                    .stream()
                    .filter(prop -> prop.isRequired() && prop.isShownInUpdateView())
                    .map(DomainProperty::getName)
                    .toList();

                if (!requiredFields.isEmpty())
                {
                    UserSchema schema = new CoreQuerySchema(user, c, false);
                    QuerySettings settings = schema.getSettings(QueryView.DATAREGIONNAME_DEFAULT, CoreQuerySchema.USERS_TABLE_NAME);

                    settings.setBaseFilter(new SimpleFilter(FieldKey.fromParts("UserId"), user.getUserId()));

                    TableInfo table = schema.getTable(CoreQuerySchema.USERS_TABLE_NAME);

                    try (Results results = QueryService.get().getSelectBuilder(table).filter(
                            new SimpleFilter(FieldKey.fromParts("UserId"), user.getUserId())).select(true))
                    {
                        if (results.next())
                        {
                            for (String fieldName : requiredFields)
                            {
                                FieldKey fieldKey = FieldKey.fromParts(fieldName);
                                if (results.hasColumn(fieldKey))
                                {
                                    Object val = results.getObject(fieldKey);
                                    if (val == null || val.toString().trim().isEmpty())
                                        return true;
                                }
                            }
                        }
                    }
                }
            }
            catch (Exception e)
            {
                throw new RuntimeException(e);
            }
        }
        return false;
    }

    static class ViewCategoryTable extends FilteredTable<CoreQuerySchema>
    {
        public ViewCategoryTable(@NotNull TableInfo table, @NotNull CoreQuerySchema userSchema, ContainerFilter cf)
        {
            super(table, userSchema, cf);

            setDescription("Contains one row for each view category.");
            wrapAllColumns(true);

            getMutableColumnOrThrow("RowId").setHidden(true);
            var parentCol = getMutableColumnOrThrow("Parent");
            parentCol.setFk(new LookupForeignKey("RowId", "Label"){

                @Override
                public @Nullable TableInfo getLookupTableInfo()
                {
                    return ViewCategoryManager.getInstance().getTableInfoCategories();
                }
            });
        }
    }

    @Override
    public boolean allowRobotsIndex()
    {
        return false;
    }

    public static class TestCase extends AbstractContainerScopingTest
    {
        private record Case(String name, @Nullable Integer readerGroupId, LockState lockState, boolean expected) {}

        @Test
        public void testAllActiveUsersCanRead() throws Exception
        {
            User inactive = createUser();
            UserManager.setUserActive(getAdmin(), inactive, false);

            for (Case testCase : List.of(
                new Case("NoGrant", null, LockState.Unlocked, false),
                new Case("SiteUsers", Group.groupUsers, LockState.Unlocked, true),
                new Case("Guests", Group.groupGuests, LockState.Unlocked, true),
                new Case("Locked", Group.groupUsers, LockState.Inaccessible, false)))
            {
                Container project = createProject(testCase.name());
                if (null != testCase.readerGroupId())
                    grantRole(Objects.requireNonNull(SecurityManager.getGroup(testCase.readerGroupId())), project, ReaderRole.class);
                ContainerManager.updateLockState(project, testCase.lockState(), () -> {});
                project = Objects.requireNonNull(ContainerManager.getForId(project.getId()));

                assertEquals(testCase.name(), testCase.expected(), allActiveUsersCanRead(project));
                Set<Integer> readers = userIds(SecurityManager.getUsersWithPermissions(project, Set.of(ReadPermission.class)));
                TableInfo users = new CoreQuerySchema(getAdmin(), project).getUsers();
                Set<Integer> listed = new HashSet<>(new TableSelector(users.getColumn("UserId")).getArrayList(Integer.class));
                assertEquals(testCase.name(), readers, listed);
                assertFalse(testCase.name() + ": inactive user listed", listed.contains(inactive.getUserId()));
            }
        }

        private record JoinCase(Set<String> columns, boolean joinsParents) {}

        @Test
        public void testAttachmentsParentJoin()
        {
            CoreQuerySchema schema = new CoreQuerySchema(getAdmin(), ContainerManager.getRoot());
            TableInfo attachments = Objects.requireNonNull(schema.getTable(ATTACHMENTS_TABLE_NAME, new ContainerFilter.AllFolders(getAdmin())));

            for (JoinCase testCase : List.of(
                new JoinCase(Set.of(), true),
                new JoinCase(Set.of("RowId", "ParentType", "Size"), false),
                new JoinCase(Set.of("RowId", "ParentDescription"), true),
                new JoinCase(Set.of("RowId", "orphaned"), true),
                new JoinCase(Set.of("RowId", "ContainerMismatch"), true)))
            {
                Set<FieldKey> cols = testCase.columns().stream().map(FieldKey::fromParts).collect(Collectors.toSet());
                String sql = attachments.getFromSQL("t", cols).getRawSQL();
                assertEquals(testCase.toString(), testCase.joinsParents(), sql.contains("LEFT JOIN"));
            }

            // The join must neither drop nor duplicate attachments
            Set<String> withoutJoin = PageFlowUtil.set("RowId", "ParentType");
            Set<String> withJoin = PageFlowUtil.set("RowId", "ParentType", "Orphaned");
            assertEquals(new TableSelector(attachments, withJoin).getMapCollection().size(), new TableSelector(attachments, withoutJoin).getMapCollection().size());

            // A filter on a parent column must bring in the join even when that column isn't selected
            SimpleFilter notOrphaned = new SimpleFilter(FieldKey.fromParts("Orphaned"), false);
            new TableSelector(attachments, withoutJoin, notOrphaned, null).getMapCollection();
        }

        private static Set<Integer> userIds(Collection<? extends UserPrincipal> users)
        {
            return users.stream().map(UserPrincipal::getUserId).collect(Collectors.toSet());
        }
    }
}
