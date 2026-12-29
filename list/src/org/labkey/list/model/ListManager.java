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

package org.labkey.list.model;

import org.apache.commons.collections4.MapUtils;
import org.apache.commons.collections4.MultiValuedMap;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.labkey.api.attachments.AttachmentService;
import org.labkey.api.attachments.FileAttachmentFile;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.cache.Cache;
import org.labkey.api.cache.CacheLoader;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.collections.LabKeyCollectors;
import org.labkey.api.data.*;
import org.labkey.api.data.Selector.ForEachBlock;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.defaults.DefaultValueService;
import org.labkey.api.exceptions.OptimisticConflictException;
import org.labkey.api.exp.DomainNotFoundException;
import org.labkey.api.exp.DomainURIFactory;
import org.labkey.api.exp.ImportTypesHelper;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.OntologyManager.ImportPropertyDescriptor;
import org.labkey.api.exp.OntologyManager.ImportPropertyDescriptorsList;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.list.ListDefinition;
import org.labkey.api.exp.list.ListDefinition.BodySetting;
import org.labkey.api.exp.list.ListDefinition.IndexSetting;
import org.labkey.api.exp.list.ListItem;
import org.labkey.api.exp.list.ListService;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.gwt.client.model.GWTDomain;
import org.labkey.api.gwt.client.model.GWTPropertyDescriptor;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryChangeListener;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.SchemaKey;
import org.labkey.api.search.SearchService;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.Path;
import org.labkey.api.util.StringExpression;
import org.labkey.api.util.StringExpressionFactory.AbstractStringExpression.NullValueBehavior;
import org.labkey.api.util.StringExpressionFactory.FieldKeyStringExpression;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.NavTree;
import org.labkey.api.webdav.SimpleDocumentResource;
import org.labkey.api.webdav.WebdavResource;
import org.labkey.list.controllers.ListController;
import org.labkey.list.model.ListImporter.ValidatorImporter;
import org.labkey.list.view.ListItemAttachmentParent;
import org.springframework.jdbc.BadSqlGrammarException;

import java.io.File;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.labkey.api.util.IntegerUtils.asInteger;

public class ListManager implements SearchService.DocumentProvider
{
    private static final Logger LOG = LogHelper.getLogger(ListManager.class, "List indexing events");
    private static final String LIST_SEQUENCE_NAME = "org.labkey.list.Lists";
    private static final ListManager INSTANCE = new ListManager();

    public static final String LIST_AUDIT_EVENT = "ListAuditEvent";
    public static final String LISTID_FIELD_NAME = "listId";

    private final Cache<Container, List<ListDef>> _listDefCache = DatabaseCache.get(Container.class, CoreSchema.getInstance().getScope(), CacheManager.UNLIMITED, CacheManager.DAY, "List definitions", new ListDefCacheLoader()) ;

    private class ListDefCacheLoader implements CacheLoader<Container, List<ListDef>>
    {
        @Override
        public List<ListDef> load(@NotNull Container c, @Nullable Object argument)
        {
            return loadOwnLists(c);
        }
    }

    private List<ListDef> loadOwnLists(Container c)
    {
        SimpleFilter filter = SimpleFilter.createContainerFilter(c);
        ArrayList<ListDef> ownLists = new TableSelector(getListMetadataTable(), filter, null).getArrayList(ListDef.class);
        return ownLists.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(ownLists);
    }

    public static ListManager get()
    {
        return INSTANCE;
    }

    DbSchema getListMetadataSchema()
    {
        return ExperimentService.get().getSchema();
    }

    TableInfo getListMetadataTable()
    {
        return getListMetadataSchema().getTable("list");
    }

    public Collection<ListDef> getPicklists(Container container)
    {
        return getLists(container, true).stream().filter(ListDef::isPicklist).collect(Collectors.toList());
    }

    public Collection<ListDef> getPicklists(Container container, boolean includeProjectAndShared)
    {
        return getLists(container, includeProjectAndShared).stream().filter(ListDef::isPicklist).collect(Collectors.toList());
    }

    public Collection<ListDef> getLists(Container container)
    {
        return getLists(container, false);
    }

    public Collection<ListDef> getLists(Container container, boolean includeProjectAndShared)
    {
        return getLists(container, null, false, true, includeProjectAndShared);
    }

    public Collection<ListDef> getLists(
        @NotNull Container container,
        @Nullable User user,
        boolean checkVisibility,
        boolean includePicklists,
        boolean includeProjectAndShared
    )
    {
        Collection<ListDef> scopedLists = getAllScopedLists(container, includeProjectAndShared);
        if (!includePicklists)
            scopedLists = scopedLists.stream().filter(listDef -> !listDef.isPicklist()).collect(Collectors.toList());
        if (checkVisibility)
            return scopedLists.stream().filter(listDef -> listDef.isVisible(user)).collect(Collectors.toList());
        else
            return scopedLists;
    }

    /**
     * Returns all list definitions defined within the scope of the container. This can optionally include list
     * definitions from the container's project as well as the Shared folder. In the event of a name collision the
     * closest container's list definition will be returned (i.e. container > project > Shared).
     */
    private Collection<ListDef> getAllScopedLists(@NotNull Container container, boolean includeProjectAndShared)
    {
        List<ListDef> ownLists = _listDefCache.get(container);
        Map<String, ListDef> listDefMap = new CaseInsensitiveHashMap<>();

        if (includeProjectAndShared)
        {
            for (ListDef sharedList : _listDefCache.get(ContainerManager.getSharedContainer()))
                listDefMap.put(sharedList.getName(), sharedList);

            Container project = container.getProject();
            if (project != null)
            {
                for (ListDef projectList : _listDefCache.get(project))
                    listDefMap.put(projectList.getName(), projectList);
            }
        }

        // Workbooks can see parent lists.
        if (container.isWorkbook())
        {
            Container parent = container.getParent();
            if (parent != null)
            {
                for (ListDef parentList : _listDefCache.get(parent))
                    listDefMap.put(parentList.getName(), parentList);
            }
        }

        for (ListDef ownList : ownLists)
            listDefMap.put(ownList.getName(), ownList);

        return listDefMap.values();
    }

    /**
     * Returns every list on the server with an attachment field. Queries the database because loading each list's Domain
     * issues a query per list once a server has more domains than the domain descriptor cache holds.
     */
    public List<ListDefinition> getListsWithAttachmentFields()
    {
        Set<String> attachmentUris = PropertyType.ATTACHMENT.getRecognizedURIs();
        SqlDialect dialect = getListMetadataSchema().getSqlDialect();
        SQLFragment sql = SQLFragment.unsafe("SELECT l.* FROM ").append(getListMetadataTable(), "l")
            .unsafeAppend(" WHERE EXISTS (SELECT 1 FROM ").append(OntologyManager.getTinfoPropertyDomain(), "pdm")
            .unsafeAppend(" INNER JOIN ").append(OntologyManager.getTinfoPropertyDescriptor(), "pd")
            .unsafeAppend(" ON pd.PropertyId = pdm.PropertyId WHERE pdm.DomainId = l.DomainId AND (")
            .appendInClause(SQLFragment.unsafe("pd.RangeURI"), attachmentUris, dialect)
            .unsafeAppend(" OR ")
            .appendInClause(SQLFragment.unsafe("pd.ConceptURI"), attachmentUris, dialect)
            .unsafeAppend("))");

        return new SqlSelector(getListMetadataSchema(), sql).stream(ListDef.class)
            .<ListDefinition>map(ListDefinitionImpl::new)
            // A ConceptURI can override an attachment RangeURI, so confirm the resolved type
            .filter(list -> list.getDomain() != null && list.getDomain().getProperties().stream().anyMatch(p -> p.getPropertyType() == PropertyType.ATTACHMENT))
            .toList();
    }

    /**
     * Utility method now that ListTable is ContainerFilter aware; TableInfo.getSelectName() returns now returns null
     */
    @Nullable SQLFragment getListTableName(TableInfo ti)
    {
        if (ti instanceof ListTable lti)
            return lti.getRealTable().getSQLName();
        return ti.getSQLName();  // if db is being upgraded from <= 13.1, lists are still SchemaTableInfo instances
    }

    @Nullable
    public ListDef getList(Container container, int listId)
    {
        SimpleFilter filter = new PkFilter(getListMetadataTable(), new Object[]{container, listId});
        ListDef list = new TableSelector(getListMetadataTable(), filter, null).getObject(ListDef.class);

        // Workbooks can see their parent's lists, so check that container if we didn't find the list the first time
        if (list == null && container.isWorkbook())
        {
            filter = new PkFilter(getListMetadataTable(), new Object[]{container.getParent(), listId});
            list = new TableSelector(getListMetadataTable(), filter, null).getObject(ListDef.class);
        }
        return list;
    }

    public ListDomainKindProperties getListDomainKindProperties(Container container, @Nullable Integer listId)
    {
        if (null == listId)
        {
            return new ListDomainKindProperties();
        }
        else
        {
            SimpleFilter filter = new PkFilter(getListMetadataTable(), new Object[]{container, listId});
            ListDomainKindProperties list = new TableSelector(getListMetadataTable(), filter, null).getObject(ListDomainKindProperties.class);

            // Workbooks can see their parent's lists, so check that container if we didn't find the list the first time
            if (list == null && container.isWorkbook())
            {
                filter = new PkFilter(getListMetadataTable(), new Object[]{container.getParent(), listId});
                list = new TableSelector(getListMetadataTable(), filter, null).getObject(ListDomainKindProperties.class);
            }
            return list;
        }
    }

    // Note: callers must invoke indexer (can't invoke here since we may be in a transaction)
    public ListDef insert(User user, final ListDef def, Collection<Integer> preferredListIds)
    {
        Container c = def.lookupContainer();
        if (null == c)
            throw OptimisticConflictException.create(Table.ERROR_DELETED);

        TableInfo tinfo = getListMetadataTable();
        DbSequence sequence = DbSequenceManager.get(c, LIST_SEQUENCE_NAME);
        ListDef.ListDefBuilder builder = new ListDef.ListDefBuilder(def);

        builder.setListId(-1);

        for (Integer preferredListId : preferredListIds)
        {
            SimpleFilter filter = new SimpleFilter(tinfo.getColumn("Container").getFieldKey(), c).addCondition(tinfo.getColumn("ListId"), preferredListId);

            // Need to check proactively... unfortunately, calling insert and handling the constraint violation will cancel the current transaction
            if (!new TableSelector(getListMetadataTable().getColumn("ListId"), filter, null).exists())
            {
                builder.setListId(preferredListId);
                sequence.ensureMinimum(preferredListId);  // Ensure sequence is at or above the preferred ID we just used
                break;
            }
        }

        // If none of the preferred IDs is available then use the next sequence value
        if (builder.getListId() == -1)
            builder.setListId((int)sequence.next());

        ListDef ret = Table.insert(user, tinfo, builder.build());
        _listDefCache.remove(c);
        return ret;
    }


    // Note: callers must invoke indexer (can't invoke here since we may already be in a transaction)
    ListDef update(User user, final ListDef def)
    {
        Container c = def.lookupContainer();
        if (null == c)
            throw OptimisticConflictException.create(Table.ERROR_DELETED);

        DbScope scope = getListMetadataSchema().getScope();
        ListDef ret;

        try (DbScope.Transaction transaction = scope.ensureTransaction())
        {
            ListDef old = getList(c, def.getListId());
            ret = Table.update(user, getListMetadataTable(), def, new Object[]{c, def.getListId()});
            handleIndexSettingChanges(scope, def, old, ret);

            String oldName = old.getName();
            String updatedName = ret.getName();
            queryChangeUpdate(user, c, oldName, updatedName);
            transaction.commit();
        }

        return ret;
    }

    //Note: this is sort of a dupe of above update() which returns ListDef
    ListDomainKindProperties update(User user, Container c, final ListDomainKindProperties listProps)
    {
        if (null == c)
            throw OptimisticConflictException.create(Table.ERROR_DELETED);

        DbScope scope = getListMetadataSchema().getScope();
        ListDomainKindProperties updated;

        try (DbScope.Transaction transaction = scope.ensureTransaction())
        {
            ListDomainKindProperties old = getListDomainKindProperties(c, listProps.getListId());
            updated = Table.update(user, getListMetadataTable(), listProps, new Object[]{c, listProps.getListId()});
            ListDef listDef = getList(c, listProps.getListId());
            handleIndexSettingChanges(scope, listDef, old, listProps);
            String oldName = old.getName();
            String updatedName = updated.getName();
            queryChangeUpdate(user, c, oldName, updatedName);

            transaction.commit();
        }

        return updated;
    }

    // Queue up one-time operations related to turning indexing on or off
    private void handleIndexSettingChanges(DbScope scope, ListDef listDef, ListIndexingSettings old, ListIndexingSettings updated)
    {
        boolean oldEachItemIndex = old.isEachItemIndex();
        boolean newEachItemIndex = updated.isEachItemIndex();

        String oldEachItemTitleTemplate = old.getEachItemTitleTemplate();
        String newEachItemTitleTemplate = updated.getEachItemTitleTemplate();

        int oldEachItemBodySetting = old.getEachItemBodySetting();
        int newEachItemBodySetting = updated.getEachItemBodySetting();

        String oldEachItemBodyTemplate = old.getEachItemBodyTemplate();
        String newEachItemBodyTemplate = updated.getEachItemBodyTemplate();

        boolean oldEntireListIndex = old.isEntireListIndex();
        boolean newEntireListIndex = updated.isEntireListIndex();

        boolean oldFileAttachmentIndex = old.isFileAttachmentIndex();
        boolean newFileAttachmentIndex = updated.isFileAttachmentIndex();

        String oldEntireListTitleTemplate = old.getEntireListTitleTemplate();
        String newEntireListTitleTemplate = updated.getEntireListTitleTemplate();

        int oldEntireListIndexSetting = old.getEntireListIndexSetting();
        int newEntireListIndexSetting = updated.getEntireListIndexSetting();

        int oldEntireListBodySetting = old.getEntireListBodySetting();
        int newEntireListBodySetting = updated.getEntireListBodySetting();

        String oldEntireListBodyTemplate = old.getEntireListBodyTemplate();
        String newEntireListBodyTemplate = updated.getEntireListBodyTemplate();

        scope.addCommitTask(() -> {
            ListDefinition list = ListDefinitionImpl.of(listDef);

            // Is each-item indexing turned on?
            if (newEachItemIndex)
            {
                // Turning on each-item indexing, or changing document title template, body template,
                // or body setting -> clear this list's LastIndexed column
                if
                (
                    !oldEachItemIndex ||
                    !Objects.equals(newEachItemTitleTemplate, oldEachItemTitleTemplate) ||
                    !Objects.equals(newEachItemBodyTemplate, oldEachItemBodyTemplate) ||
                    newEachItemBodySetting != oldEachItemBodySetting
                )
                {
                    clearLastIndexed(scope, ListSchema.getInstance().getSchemaName(), listDef);
                }
            }
            else
            {
                // Turning off each-item indexing -> clear item docs from the index
                if (oldEachItemIndex)
                    deleteIndexedItems(list);
            }

            // Is attachment indexing turned on?
            if (newFileAttachmentIndex)
            {
                // Turning on attachment indexing or changing title template -> clear attachment LastIndexed column
                if
                (
                    !oldFileAttachmentIndex ||
                    !Objects.equals(newEachItemTitleTemplate, oldEachItemTitleTemplate) // Attachment indexing uses the each-item title template
                )
                {
                    clearAttachmentLastIndexed(list);
                }
            }
            else
            {
                // Turning off attachment indexing -> clear attachment docs from the index
                if (oldFileAttachmentIndex)
                    deleteIndexedAttachments(list);
            }

            // Is entire-list indexing turned on?
            if (newEntireListIndex)
            {
                // Turning on entire-list indexing, or changing the title template, body template, indexing settings, or
                // body settings -> clear this list's last indexed column
                if
                (
                    !oldEntireListIndex ||
                    !Objects.equals(newEntireListTitleTemplate, oldEntireListTitleTemplate) ||
                    !Objects.equals(newEntireListBodyTemplate, oldEntireListBodyTemplate) ||
                    newEntireListIndexSetting != oldEntireListIndexSetting ||
                    newEntireListBodySetting != oldEntireListBodySetting
                )
                {
                    SQLFragment sql = SQLFragment.unsafe("UPDATE ")
                        .append(getListMetadataTable())
                        .unsafeAppend(" SET LastIndexed = NULL WHERE ListId = ? AND LastIndexed IS NOT NULL")
                        .add(list.getListId());

                    new SqlExecutor(scope).execute(sql);
                }
            }
            else
            {
                // Turning off entire-list indexing -> clear entire-list doc from the index
                if (oldEntireListIndex)
                    deleteIndexedEntireListDoc(list);
            }
        }, DbScope.CommitTaskOption.POSTCOMMIT);
    }

    /**
     * A list's table for server-side maintenance: container teardown, cascading row deletes and search index cleanup.
     * These run as the search user or as whoever triggered a cascade, so the visibility gate that hides a private
     * picklist from everyone but its creator would otherwise turn them into silent no-ops. Never hand the result to a
     * QueryView or to a QueryUpdateService acting on the request user's behalf.
     */
    public static @Nullable TableInfo getMaintenanceTable(@Nullable Container container, @Nullable String listName, User user)
    {
        if (null == container || null == listName)
            return null;

        return ListQuerySchema.forMaintenance(user, container).getTable(listName);
    }

    private void queryChangeUpdate(User user, Container c, String oldName, String updatedName)
    {
        _listDefCache.remove(c);
        QueryChangeListener.QueryPropertyChange.handleQueryNameChange(oldName, updatedName, new SchemaKey(null, ListQuerySchema.NAME), user, c);
    }

    void deleteList(User user, @NotNull ListDefinitionImpl list, @Nullable String auditUserComment) throws DomainNotFoundException
    {
        var table = getMaintenanceTable(list.getContainer(), list.getName(), user);
        var container = list.getContainer();
        var listName = list.getName();

        // In certain cases we may create a list that is not viable (i.e., one in which a table was never created because
        // the metadata wasn't valid). Still allow deleting the list.
        try (var tx = (table != null) ? table.getSchema().getScope().ensureTransaction() : ExperimentService.get().ensureTransaction())
        {
            // remove related full-text search docs and attachments
            if (table != null && table.getUpdateService() instanceof ListQueryUpdateService qus)
                qus.deleteRelatedListData(null);
            else
                deleteIndexedList(list);

            try
            {
                Table.delete(getListMetadataTable(), new Object[]{container, list.getListId()});
            }
            catch (OptimisticConflictException x)
            {
                // ok
            }
            _listDefCache.remove(container);

            list.getDomainOrThrow().delete(user, auditUserComment);
            addAuditEvent(list, user, String.format("The list %s was deleted", listName));

            tx.commit();
        }

        QueryService.get().fireQueryDeleted(user, container, null, SchemaKey.fromParts(ListQuerySchema.NAME), Collections.singleton(listName));
    }

    /**
     * Deletes all lists and list data in the given container.
     */
    public void deleteLists(Container c, User user, @Nullable String auditUserComment)
    {
        try
        {
            var containerId = c.getEntityId().toString();
            for (var list : ListManager.get().getLists(c, true))
            {
                var listDef = ListDefinitionImpl.of(list);

                // Delete the entire list when the list's container is deleted
                if (containerId.equals(list.getContainerId()))
                {
                    deleteList(user, listDef, auditUserComment);
                    continue;
                }

                var table = getMaintenanceTable(listDef.getContainer(), listDef.getName(), user);
                if (table == null)
                    continue;

                var qus = table.getUpdateService();
                if (qus == null)
                    continue;

                // Otherwise, truncate the rows in this list in this container
                qus.truncateRows(user, c, null, null);
            }
        }
        catch (Exception e)
        {
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    public static final SearchService.SearchCategory listCategory = new SearchService.SearchCategory("list", "Lists");

    // Index all lists in this container
    @Override
    public void enumerateDocuments(SearchService.TaskIndexingQueue queue, @Nullable Date since)
    {
        Consumer<SearchService.TaskIndexingQueue> r = (q) -> {
            // Only this container's own lists: getLists() adds a workbook's parent lists, which each workbook crawl would
            // then re-index. Uncached, so the crawl doesn't leave a cache entry for every container.
            List<ListDef> lists = loadOwnLists(q.getContainer());

            try
            {
                QueryService.get().setEnvironment(QueryService.Environment.USER, User.getSearchUser());
                QueryService.get().setEnvironment(QueryService.Environment.CONTAINER, q.getContainer());
                for (ListDef def : lists)
                {
                    ListDefinition list = new ListDefinitionImpl(def);
                    try
                    {
                        boolean reindex = since == null;
                        indexList(q, list, reindex);
                    }
                    catch (Exception ex)
                    {
                        LOG.error("Error indexing list '{}' in container '{}'.", list.getName(), q.getContainer().getPath(), ex);
                    }
                }
            }
            finally
            {
                QueryService.get().clearEnvironment();
            }
        };

        queue.addRunnable(r);
    }

    public void indexList(final ListDefinition def)
    {
        indexList(((ListDefinitionImpl) def)._def);
    }

    // Index a single list
    public void indexList(final ListDef def)
    {
        SearchService.TaskIndexingQueue queue = SearchService.get().defaultTask().getQueue(def.lookupContainer(), SearchService.PRIORITY.modified);
        Consumer<SearchService.TaskIndexingQueue> r = (q) ->
        {
            Container c = def.lookupContainer();
            if (!ContainerManager.exists(c))
            {
                LOG.info("List container has been deleted or is being deleted; not indexing list \"{}\"", def.getName());
            }
            else
            {
                //Refresh list definition -- Issue #42207 - MSSQL server returns entityId as uppercase string
                ListDefinition list = ListService.get().getList(c, def.getListId());
                if (null != list) // Could have just been deleted
                    indexList(q, list, false);
            }
        };

        Container c = def.lookupContainer();
        if (!ContainerManager.exists(c))
        {
            LOG.info("List container has been deleted or is being deleted; not indexing list \"{}\"", def.getName());
        }
        else
        {
            queue.addRunnable(r);
        }
    }

    private static boolean isIndexable(ListDefinition list)
    {
        return list.getCategory() != ListDefinition.Category.PrivatePicklist;
    }

    private void unindexSuppressedList(ListDefinition list)
    {
        deleteIndexedList(list);

        SQLFragment sql = SQLFragment.unsafe("UPDATE ")
            .append(getListMetadataTable())
            .unsafeAppend(" SET LastIndexed = NULL WHERE ListId = ? AND LastIndexed IS NOT NULL")
            .add(list.getListId());

        new SqlExecutor(getListMetadataSchema().getScope()).execute(sql);
    }

    private void indexList(SearchService.TaskIndexingQueue queue, ListDefinition list, final boolean reindex)
    {
        if (!isIndexable(list))
        {
            unindexSuppressedList(list);
            return;
        }

        Domain domain = list.getDomain();

        // List might have just been deleted
        if (null != domain)
        {
            // indexing methods turn off JDBC driver caching and use a side connection, so we must not be in a transaction
            assert !DbScope.getLabKeyScope().isTransactionActive() : "Should not be in a transaction since this code path disables JDBC driver caching";

            indexEntireList(queue, list, reindex);
            indexModifiedItems(queue, list, reindex);
            indexAttachments(queue, list, reindex);
        }
    }

    // Delete a single list item from the index after item delete
    public void deleteItemIndex(final ListDefinition list, @NotNull final String entityId)
    {
        deleteItemIndex(list, List.of(entityId));
    }

    // Delete list items from the index after item delete
    public void deleteItemIndex(final ListDefinition list, @NotNull final Collection<String> entityIds)
    {
        if (entityIds.isEmpty())
            return;

        // Transaction-aware is good practice. But it happens to be critical in the case of calling indexEntireList()
        // because it turns off JDBC caching, using a non-transacted connection (bad news if we call it mid-transaction).
        new DeleteItemIndexTask(list).register(getListMetadataSchema().getScope(), entityIds, DbScope.CommitTaskOption.POSTCOMMIT);
    }

    private record ListKey(Container container, int listId) {}

    /** Deindexes every item deleted from one list in a transaction, then reindexes the whole list once */
    private class DeleteItemIndexTask extends AccumulatingCommitTask<ListKey, String>
    {
        private final ListDefinition _list;

        DeleteItemIndexTask(ListDefinition list)
        {
            super(new ListKey(list.getContainer(), list.getListId()));
            _list = list;
        }

        @Override
        protected void process(@NotNull ListKey key, @NotNull Set<String> entityIds)
        {
            if (_list.getEachItemIndex())
            {
                SearchService.get().deleteResources(entityIds.stream().map(entityId -> getDocumentId(_list, entityId)).toList());
            }

            // Reindex the entire list document iff data is being indexed
            if (_list.getEntireListIndex() && _list.getEntireListIndexSetting().indexItemData())
            {
                SearchService.TaskIndexingQueue queue = SearchService.get().defaultTask().getQueue(_list.getContainer(), SearchService.PRIORITY.modified);
                indexEntireList(queue, _list, true);
            }
        }
    }

    private String getDocumentId(ListDefinition list)
    {
        return "list:" + ((ListDefinitionImpl)list).getEntityId();
    }

    // Use each item's EntityId since PKs are mutable. ObjectIds maybe be the better choice (they're shorter) but
    // that would require adding this column to the query definition. Consider: a private TableInfo just for indexing.
    private String getDocumentId(ListDefinition list, @Nullable String entityId)
    {
        return getDocumentId(list) + ":" + (null != entityId ? entityId : "");
    }

    private static boolean hasAttachmentColumns(@NotNull TableInfo listTable)
    {
        return listTable.getColumns().stream().anyMatch(ci -> ci.getPropertyType() == PropertyType.ATTACHMENT);
    }

    // Index all modified items in this list
    private void indexModifiedItems(@NotNull SearchService.TaskIndexingQueue queue, final ListDefinition list, final boolean reindex)
    {
        if (list.getEachItemIndex())
        {
            SQLFragment lastIndexClause = SQLFragment.unsafe(reindex ? "(1=1) OR " : ""); //Prepend TRUE if we want to force a reindexing

            // Index all items that have never been indexed OR where either the list definition or list item itself has changed since last indexed
            lastIndexClause.unsafeAppend("LastIndexed IS NULL OR LastIndexed < ? OR (Modified IS NOT NULL AND LastIndexed < Modified)", list.getModified());
            SimpleFilter filter = new SimpleFilter(new SimpleFilter.SQLClause(lastIndexClause));

            indexItems(queue, list, filter);
        }
    }

    // Reindex items specified by filter
    private void indexItems(@NotNull SearchService.TaskIndexingQueue queue, final ListDefinition list, SimpleFilter filter)
    {
        TableInfo listTable = list.getTable(User.getSearchUser());

        if (null != listTable)
        {
            FieldKeyStringExpression titleTemplate = createEachItemTitleTemplate(list, listTable);
            FieldKeyStringExpression bodyTemplate = createBodyTemplate(list, "\"each item as a separate document\" custom indexing template", list.getEachItemBodySetting(), list.getEachItemBodyTemplate(), listTable);
            List<ColumnInfo> arrayColumns = getArrayColumns(listTable);

            FieldKey keyKey = new FieldKey(null, list.getKeyName());
            FieldKey entityIdKey = new FieldKey(null, "EntityId");

            FieldKey createdKey = new FieldKey(null, "created");
            FieldKey createdByKey = new FieldKey(null, "createdBy");
            FieldKey modifiedKey = new FieldKey(null, "modified");
            FieldKey modifiedByKey = new FieldKey(null, "modifiedBy");

            // TODO: Attempting to respect tableUrl for details link... but this doesn't actually work. See #28747.
            StringExpression se = listTable.getDetailsURL(null, list.getContainer());

            new TableSelector(listTable, filter, null).setJdbcCaching(false).setForDisplay(true).forEachResults(results -> {
                Map<FieldKey, Object> map = results.getFieldKeyRowMap();
                final Object pk = map.get(keyKey);
                String entityId = (String) map.get(entityIdKey);

                String documentId = getDocumentId(list, entityId);
                Map<String, Object> props = new HashMap<>();
                props.put(SearchService.PROPERTY.categories.toString(), listCategory.toString());
                String displayTitle = titleTemplate.eval(map);
                props.put(SearchService.PROPERTY.title.toString(), displayTitle);

                Date created = null;
                if (map.get(createdKey) instanceof Date)
                    created = (Date) map.get(createdKey);

                Date modified = null;
                if (map.get(modifiedKey) instanceof Date)
                    modified = (Date) map.get(modifiedKey);

                String body = bodyTemplate.eval(flattenArrayValues(map, arrayColumns));

                ActionURL itemURL;

                try
                {
                    itemURL = new ActionURL(se.eval(map));
                }
                catch (Exception e)
                {
                    itemURL = list.urlDetails(pk);
                }

                itemURL.setExtraPath(list.getContainer().getId()); // Use ID to guard against folder moves/renames

                SimpleDocumentResource r = new SimpleDocumentResource(
                    new Path(documentId),
                    documentId,
                    list.getContainer().getEntityId(),
                    "text/plain",
                    body,
                    itemURL,
                    UserManager.getUser(asInteger( map.get(createdByKey))), created,
                    UserManager.getUser(asInteger( map.get(modifiedByKey))), modified,
                    props)
                {
                    @Override
                    public void setLastIndexed(long ms, long modified)
                    {
                        try
                        {
                            ListManager.get().setItemLastIndexed(list, pk, listTable, ms, modified);
                        }
                        catch (BadSqlGrammarException e)
                        {
                            // This may occur due to a race condition between enumeration and list deletion. Issue #48878
                            // expected P-sql                                                expected MS-sql
                            if (e.getCause().getMessage().contains("does not exist") || e.getCause().getMessage().contains("Invalid object name"))
                                LOG.debug("Attempt to set LastIndexed on list table failed", e);
                            else
                                throw e;
                        }
                    }
                };

                // Add navtrail that includes link to full list grid
                ActionURL gridURL = list.urlShowData();
                gridURL.setExtraPath(list.getContainer().getId()); // Use ID to guard against folder moves/renames
                NavTree t = new NavTree("list", gridURL);
                String nav = NavTree.toJS(Collections.singleton(t), null, false, true).toString();
                r.getMutableProperties().put(SearchService.PROPERTY.navtrail.toString(), nav);

                queue.addResource(r);
                LOG.debug("List \"{}\": Queued indexing of item with PK = {}", list, pk);
            });
        }
    }

    /**
     * Add searchable resources to Indexing task for file attachments
     * @param list containing file attachments
     */
    private void indexAttachments(@NotNull final SearchService.TaskIndexingQueue queue, ListDefinition list, boolean reindex)
    {
        TableInfo listTable = list.getTable(User.getSearchUser());
        if (listTable != null && list.getFileAttachmentIndex() && hasAttachmentColumns(listTable))
        {
            //Get common objects & properties
            AttachmentService as = AttachmentService.get();
            FieldKeyStringExpression titleTemplate = createEachItemTitleTemplate(list, listTable);

            // Breadcrumb link to list is the same for all attachments on all items
            ActionURL gridURL = list.urlShowData();
            gridURL.setExtraPath(list.getContainer().getId()); // Use ID to guard against folder moves/renames
            NavTree t = new NavTree("list", gridURL);
            String nav = NavTree.toJS(Collections.singleton(t), null, false, true).toString();

            // Enumerate all list rows in batches and re-index based on the value of reindex parameter
            // For now, enumerate all rows. In the future, pass in a PK filter for the single item change case?
            SimpleFilter filter = new SimpleFilter(new SimpleFilter.SQLClause(SQLFragment.unsafe("(1=1)")));

            // Need to pass non-null modifiedSince for incremental indexing, otherwise all attachments will be returned
            // TODO: Pass modifiedSince into this method?
            Date modifiedSince = reindex ? null : new Date();

            new TableSelector(listTable, filter, null).setJdbcCaching(false).setForDisplay(true).forEachMapBatch(10_000, batch -> {
                // RowEntityId -> List item RowMap
                Map<String, Map<String, Object>> lookupMap = batch.stream()
                    .collect(Collectors.toMap(map -> (String) map.get("EntityId"), map -> map));

                // RowEntityId -> Document names that need to be indexed
                MultiValuedMap<String, String> documentMultiMap = as.listAttachmentsForIndexing(lookupMap.keySet(), modifiedSince).stream()
                    .collect(LabKeyCollectors.toMultiValuedMap(stringStringPair -> stringStringPair.first, stringStringPair -> stringStringPair.second));

                documentMultiMap.asMap().forEach((rowEntityId, documentNames) -> {
                    Map<String, Object> map = lookupMap.get(rowEntityId);
                    String title = titleTemplate.eval(map);

                    documentNames.forEach(documentName -> {
                        // GH Issue 1972: search hits ignore the field's "Download" format; indexing an action that looks up the current format and redirects would match the grid without reindexing
                        ActionURL downloadUrl = ListController.getDownloadURL(list, rowEntityId, documentName).addParameter("inline", true);

                        //Generate searchable resource
                        String displayTitle = title + " attachment file \"" + documentName + "\"";
                        WebdavResource attachmentRes = as.getDocumentResource(
                            new Path(rowEntityId, documentName),
                            downloadUrl,
                            displayTitle,
                            new ListItemAttachmentParent(rowEntityId, list.getContainer()),
                            documentName,
                            SearchService.fileCategory
                        );

                        attachmentRes.getMutableProperties().put(SearchService.PROPERTY.navtrail.toString(), nav);
                        queue.addResource(attachmentRes);
                        LOG.debug("List \"{}\": Queued indexing of attachment \"{}\" for item with PK = {}", list, documentName, map.get(list.getKeyName()));
                    });
                });
            });
        }
    }

    private void indexEntireList(SearchService.TaskIndexingQueue queue, final ListDefinition list, boolean reindex)
    {
        if (!isIndexable(list))
            return;

        if (list.getEntireListIndex())
        {
            IndexSetting setting = list.getEntireListIndexSetting();
            String documentId = getDocumentId(list);

            // First check if metadata needs to be indexed: if the setting is enabled and the definition has changed
            boolean needToIndex = (setting.indexMetaData() && hasDefinitionChangedSinceLastIndex(list));

            // If that didn't hold true then check for entire list data indexing: if the definition has changed or any item has been modified
            if (!needToIndex && setting.indexItemData())
                needToIndex = hasDefinitionChangedSinceLastIndex(list) || hasModifiedItems(list);

            needToIndex |= reindex;

            if (needToIndex)
            {
                StringBuilder body = new StringBuilder();
                Map<String, Object> props = new HashMap<>();

                // Use standard title if template is null/whitespace
                String templateString = StringUtils.trimToNull(list.getEntireListTitleTemplate());
                String title = null == templateString ? "List " + list.getName() : templateString;

                props.put(SearchService.PROPERTY.categories.toString(), listCategory.toString());
                props.put(SearchService.PROPERTY.title.toString(), title);

                if (!StringUtils.isEmpty(list.getDescription()))
                    body.append(list.getDescription()).append("\n");

                String sep = "";

                if (setting.indexMetaData())
                {
                    String comma = "";
                    for (DomainProperty property : list.getDomain().getProperties())
                    {
                        String n = StringUtils.trimToEmpty(property.getName());
                        String l = StringUtils.trimToEmpty(property.getLabel());
                        if (n.equals(l))
                            l = "";
                        body.append(comma).append(sep).append(StringUtilsLabKey.joinNonBlank(" ", n, l));
                        comma = ",";
                        sep = "\n";
                    }
                }

                if (setting.indexItemData())
                {
                    TableInfo ti = list.getTable(User.getSearchUser());
                    int fileSizeLimit = (int) (SearchService.get().getFileSizeLimit() * .99);

                    if (ti != null)
                    {
                        body.append(sep);
                        FieldKeyStringExpression template = createBodyTemplate(list, "\"entire list as a single document\" custom indexing template", list.getEntireListBodySetting(), list.getEntireListBodyTemplate(), ti);
                        List<ColumnInfo> arrayColumns = getArrayColumns(ti);

                        // All columns, all rows, no filters, no sorts
                        new TableSelector(ti).setJdbcCaching(false).setForDisplay(true).forEachResults(new ForEachBlock<>()
                        {
                            @Override
                            public void exec(Results results) throws StopIteratingException
                            {
                                body.append(template.eval(flattenArrayValues(results.getFieldKeyRowMap(), arrayColumns))).append("\n");
                                // Issue 25366: Short circuit for very large list
                                if (body.length() > fileSizeLimit)
                                {
                                    body.setLength(fileSizeLimit); // indexer also checks size... make sure we're under the limit
                                    stopIterating();
                                }
                            }
                        });
                    }
                }

                ActionURL url = list.urlShowData();
                url.setExtraPath(list.getContainer().getId()); // Use ID to guard against folder moves/renames

                SimpleDocumentResource r = new SimpleDocumentResource(
                    new Path(documentId),
                    documentId,
                    list.getContainer().getEntityId(),
                    "text/plain",
                    body.toString(),
                    url,
                    props)
                {
                    @Override
                    public void setLastIndexed(long ms, long modified)
                    {
                        ListManager.get().setLastIndexed(list, ms);
                    }
                };

                queue.addResource(r);
                LOG.debug("List \"{}\": Queued indexing of entire list document", list);
            }
        }
    }

    void deleteIndexedList(ListDefinition list)
    {
        if (list.getEntireListIndex())
            deleteIndexedEntireListDoc(list);

        if (list.getEachItemIndex())
            deleteIndexedItems(list);

        if (list.getFileAttachmentIndex())
            deleteIndexedAttachments(list);
    }

    private void deleteIndexedAttachments(@NotNull ListDefinition list)
    {
        handleAttachmentParents(list, AttachmentService::deleteIndexedAttachments);
    }

    private void clearAttachmentLastIndexed(@NotNull ListDefinition list)
    {
        handleAttachmentParents(list, AttachmentService::clearLastIndexed);
    }

    private interface AttachmentParentHandler
    {
        void handle(AttachmentService as, List<String> parentIds);
    }

    // If the list has any attachment columns, select all parent IDs and invoke the passed in handler in batches of 10,000
    private void handleAttachmentParents(@NotNull ListDefinition list, AttachmentParentHandler handler)
    {
        // make sure container still exists (race condition on container delete)
        Container listContainer = list.getContainer();
        if (null == listContainer)
            return;
        // include private picklist for index clean up
        TableInfo listTable = getMaintenanceTable(listContainer, list.getName(), User.getSearchUser());
        if (null == listTable)
            return;

        AttachmentService as = AttachmentService.get();

        if (hasAttachmentColumns(listTable))
        {
            new TableSelector(listTable, Collections.singleton("EntityId")).setJdbcCaching(false).forEachBatch(String.class, 10_000, parentIds -> handler.handle(as, parentIds));
        }
    }

    // Un-index the entire list doc, but leave the list items alone
    private void deleteIndexedEntireListDoc(ListDefinition list)
    {
        SearchService.get().deleteResource(getDocumentId(list));
    }


    // Un-index all list items, but leave the entire list doc alone
    private void deleteIndexedItems(ListDefinition list)
    {
        SearchService.get().deleteResourcesForPrefix(getDocumentId(list, null));
    }


    private FieldKeyStringExpression createEachItemTitleTemplate(ListDefinition list, TableInfo listTable)
    {
        FieldKeyStringExpression template;
        StringBuilder error = new StringBuilder();
        String templateString = StringUtils.trimToNull(list.getEachItemTitleTemplate());

        if (null != templateString)
        {
            template = createValidStringExpression(templateString, error);

            if (null != template)
                return template;
            else
                LOG.warn(getTemplateErrorMessage(list, "\"each item as a separate document\" title template", error));
        }

        // Issue 21794: If you're devious enough to put ${ in your list name then we'll just strip it out
        String name = list.getName().replaceAll("\\$\\{", "_{");
        template = createValidStringExpression("List " + name + " - ${" + PageFlowUtil.encode(listTable.getTitleColumn()) + "}", error);

        if (null == template)
            throw new IllegalStateException(getTemplateErrorMessage(list, "auto-generated title template", error));

        return template;
    }


    private FieldKeyStringExpression createBodyTemplate(ListDefinition list, String templateType, BodySetting setting, @Nullable String customTemplate, TableInfo listTable)
    {
        FieldKeyStringExpression template;
        StringBuilder error = new StringBuilder();

        if (setting == BodySetting.Custom && !StringUtils.isBlank(customTemplate))
        {
            template = createValidStringExpression(customTemplate, error);

            if (null != template)
                return template;
            else
                LOG.warn(getTemplateErrorMessage(list, templateType, error));
        }

        StringBuilder sb = new StringBuilder();
        String sep = "";

        for (ColumnInfo column : listTable.getColumns())
        {
            if (setting.accept(column))
            {
                sb.append(sep);
                sb.append("${");
                sb.append(column.getFieldKey().encode());  // Issue 21794: Must encode
                sb.append("}");
                sep = " ";
            }
        }

        template = createValidStringExpression(sb.toString(), error);

        if (null == template)
            throw new IllegalStateException(getTemplateErrorMessage(list, "auto-generated indexing template", error));

        return template;
    }

    private static List<ColumnInfo> getArrayColumns(TableInfo table)
    {
        return table.getColumns().stream().filter(ci -> ci.getJdbcType() == JdbcType.ARRAY).toList();
    }

    // GitHub Issue 929: search list by MVTC value.
    private static Map<FieldKey, Object> flattenArrayValues(Map<FieldKey, Object> rowMap, List<ColumnInfo> arrayColumns)
    {
        if (arrayColumns.isEmpty())
            return rowMap;

        Map<FieldKey, Object> flattened = new HashMap<>(rowMap);
        for (ColumnInfo arrayColumn : arrayColumns)
        {
            FieldKey fieldKey = arrayColumn.getFieldKey();
            Object value = rowMap.get(fieldKey);
            if (value == null)
                continue;

            Object converted = arrayColumn.convert(value);
            if (converted instanceof MultiChoice.Array mca)
                flattened.put(fieldKey, mca.toString());
        }
        return flattened;
    }


    // Issue 21726: Perform some simple validation of custom indexing template
    private @Nullable FieldKeyStringExpression createValidStringExpression(String template, StringBuilder error)
    {
        // Don't URL encode and use lenient substitution (replace nulls with blank)
        FieldKeyStringExpression se = FieldKeyStringExpression.create(template, false, NullValueBehavior.ReplaceNullWithBlank);

        try
        {
            // TODO: Is there a more official way to validate a StringExpression?
            se.eval(Collections.emptyMap());
        }
        catch (IllegalArgumentException e)
        {
            error.append(e.getMessage());
            se = null;
        }

        return se;
    }


    private String getTemplateErrorMessage(ListDefinition list, String templateType, CharSequence message)
    {
        return "Invalid " + templateType + " for list \"" + list.getName() + "\" in " + list.getContainer().getPath() + ": " + message;
    }


    private boolean hasDefinitionChangedSinceLastIndex(ListDefinition list)
    {
        return list.getLastIndexed() == null || list.getModified().compareTo(list.getLastIndexed()) > 0;
    }


    // Checks for existence of list items that have been modified since the entire list was last indexed
    private boolean hasModifiedItems(ListDefinition list)
    {
        TableInfo table = list.getTable(User.getSearchUser());

        if (null != table && null != getListTableName(table))
        {
            // Using EXISTS query should be reasonably efficient.
            SQLFragment sql = SQLFragment.unsafe("SELECT 1 FROM ");
            sql.append(getListTableName(table));
            sql.unsafeAppend(" WHERE Modified > (SELECT LastIndexed FROM ").append(getListMetadataTable());
            sql.unsafeAppend(" WHERE ListId = ? AND Container = ?)");
            sql.add(list.getListId());
            sql.add(list.getContainer().getEntityId());

            return new SqlSelector(getListMetadataSchema(), sql).exists();
        }

        return false;
    }

    private void setLastIndexed(ListDefinition list, long ms)
    {
        // list table does not have an index on listid, so we should include container in the WHERE
        SQLFragment update = SQLFragment.unsafe("UPDATE ").append(getListMetadataTable())
                .unsafeAppend(" SET LastIndexed = ? WHERE Container = ? AND ListId = ?").addAll(new Timestamp(ms), list.getContainer(), list.getListId());
        new SqlExecutor(getListMetadataSchema()).execute(update);
        _listDefCache.remove(list.getContainer());
        list = ListDefinitionImpl.of(getList(list.getContainer(), list.getListId()));
        long modified = list.getModified().getTime();
        String warning = ms < modified ? ". WARNING: LastIndexed is less than Modified! " + ms + " vs. " + modified : "";
        LOG.debug("List \"{}\": Set LastIndexed for entire list document{}", list, warning);
    }


    private void setItemLastIndexed(ListDefinition list, Object pk, TableInfo ti, long ms, long modified)
    {
        // The "search user" might not have access
        if (null != ti)
        {
            // 'unwrap' ListTable to get schema table for update
            TableInfo sti = ((ListTable)ti).getSchemaTableInfo();
            ColumnInfo keyColumn = sti.getColumn(list.getKeyName());
            if (null != keyColumn)
            {
                var keySelectName = keyColumn.getSelectIdentifier();
                SQLFragment sqlf = SQLFragment.unsafe("UPDATE ").append(getListTableName(sti))
                        .unsafeAppend(" SET LastIndexed = ").appendValue(new Timestamp(ms))
                        .unsafeAppend(" WHERE ").appendIdentifier(keySelectName).unsafeAppend(" = ?").add(pk);
                new SqlExecutor(sti.getSchema()).execute(sqlf);
            }
            String warning = ms < modified ? ". WARNING: LastIndexed is less than Modified! " + ms + " vs. " + modified : "";
            LOG.debug("List \"{}\": Set LastIndexed for item with PK = {}{}", list, pk, warning);
        }
    }


    @Override
    public void indexDeleted()
    {
        TableInfo listTable = getListMetadataTable();
        DbScope scope = listTable.getSchema().getScope();

        // Clear LastIndexed column of the exp.List table, which addresses the "index the entire list as a single document" case
        clearLastIndexed(scope, new SQLFragment().append(listTable));

        String listSchemaName = ListSchema.getInstance().getSchemaName();

        // Now clear LastIndexed column of every underlying list table, which addresses the "index each list item as a separate document" case. See #28748.
        new TableSelector(getListMetadataTable()).forEach(ListDef.class, listDef -> clearLastIndexed(scope, listSchemaName, listDef));
    }

    private void clearLastIndexed(DbScope scope, String listSchemaName, ListDef listDef)
    {
        // Clear LastIndexed column only for lists that are set to index each item, Issue 47998
        if (listDef.isEachItemIndex())
        {
            ListDefinition list = new ListDefinitionImpl(listDef);
            Domain domain = list.getDomain();
            if (null != domain && null != domain.getStorageTableName())
            {
                LOG.info("List {} - {}: Set to index each item, so clearing last indexed", listDef.getContainerPath(), listDef.getName());
                clearLastIndexed(scope, new SQLFragment().appendDottedIdentifiers(listSchemaName, domain.getStorageTableName()));
            }
        }
    }

    private void clearLastIndexed(DbScope scope, SQLFragment table)
    {
        try
        {
            // Yes, that WHERE clause is intentional and makes a big performance improvement in some cases
            new SqlExecutor(scope).execute(SQLFragment.unsafe("UPDATE ").append(table).unsafeAppend(" SET LastIndexed = NULL WHERE LastIndexed IS NOT NULL"));
        }
        catch (Exception e)
        {
            // Log the exception, but allow other tables to be cleared
            ExceptionUtil.logExceptionToMothership(null, e);
        }
    }

    void addAuditEvent(ListDefinitionImpl list, User user, String comment)
    {
        if (null != user)
        {
            ListAuditProvider.ListAuditEvent event = new ListAuditProvider.ListAuditEvent(list.getContainer(), comment, list);
            AuditLogService.get().addEvent(user, event);
        }
    }

    void addAuditEvent(ListDefinitionImpl list, User user, Container c, String comment, String entityId, @Nullable String oldRecord, @Nullable String newRecord)
    {
        AuditLogService.get().addEvent(user, createAuditEvent(list, c, comment, entityId, oldRecord, newRecord));
    }

    ListAuditProvider.ListAuditEvent createAuditEvent(ListDefinitionImpl list, Container c, String comment, String entityId, @Nullable String oldRecord, @Nullable String newRecord)
    {
        ListAuditProvider.ListAuditEvent event = new ListAuditProvider.ListAuditEvent(c, comment, list);

        event.setListItemEntityId(entityId);
        if (oldRecord != null) event.setOldRecordMap(oldRecord);
        if (newRecord != null) event.setNewRecordMap(newRecord);

        return event;
    }

    String formatAuditItem(ListDefinitionImpl list, User user, Map<String, Object> props)
    {
        return getAuditItemFormatter(list, user).format(props);
    }

    AuditItemFormatter getAuditItemFormatter(ListDefinitionImpl list, User user)
    {
        return new AuditItemFormatter(list, user);
    }

    /**
     * Builds the audit record map for list rows. Resolve one instance per operation, not per row: the table, the
     * reserved property names, and the name resolution for a given key are identical for every row of a list.
     */
    static class AuditItemFormatter
    {
        private final TableInfo _table;
        private final Domain _domain;
        private final Set<String> _reserved;
        private final Map<String, String> _resolvedNames = new CaseInsensitiveHashMap<>();

        AuditItemFormatter(ListDefinitionImpl list, User user)
        {
            _table = list.getTable(user);
            _domain = list.getDomain();
            _reserved = null == _table ? Set.of() : new CaseInsensitiveHashSet(_domain.getDomainKind().getReservedPropertyNames(_domain, user));
        }

        String format(Map<String, Object> props)
        {
            if (null == _table)
                return "";

            Map<String, Object> recordChangedMap = new CaseInsensitiveHashMap<>();

            for (Map.Entry<String, Object> entry : props.entrySet())
            {
                Object value = entry.getValue();

                if (null == value)
                    continue;

                String key = resolveName(entry.getKey());

                if (null != key)
                    recordChangedMap.put(key, value);
            }

            return recordChangedMap.isEmpty() ? "" : ListAuditProvider.encodeForDataMap(recordChangedMap);
        }

        /** @return the canonical property name to audit under, or null if the key is reserved or unknown */
        private String resolveName(String baseKey)
        {
            if (_resolvedNames.containsKey(baseKey))
                return _resolvedNames.get(baseKey);

            String key = computeName(baseKey);
            _resolvedNames.put(baseKey, key);

            return key;
        }

        private String computeName(String baseKey)
        {
            if (_reserved.contains(baseKey))
                return null;

            ColumnInfo col = _table.getColumn(FieldKey.fromParts(baseKey));

            if (null != col)
                return col.getName(); // best good

            String key = null;

            // See if there is a match in the domain properties
            for (DomainProperty dp : _domain.getProperties())
            {
                if (dp.getName().equalsIgnoreCase(baseKey))
                {
                    key = dp.getName(); // middle good
                }
            }

            // Try by name
            DomainProperty dp = _domain.getPropertyByName(baseKey);
            if (null != dp)
                key = dp.getName();

            return key;
        }
    }

    boolean importListSchema(
        ListDefinition unsavedList,
        ImportTypesHelper importHelper,
        User user,
        Collection<ValidatorImporter> validatorImporters,
        List<String> errors
    ) throws Exception
    {
        if (!errors.isEmpty())
            return false;

        final Container container = unsavedList.getContainer();
        final Domain domain = unsavedList.getDomain();
        final String typeURI = domain.getTypeURI();

        DomainURIFactory factory = name -> new Pair<>(typeURI, container);

        ImportPropertyDescriptorsList pds = importHelper.getImportPropertyDescriptors(factory, errors, container);

        if (!errors.isEmpty())
            return false;

        for (ImportPropertyDescriptor ipd : pds.properties)
        {
            if (null == ipd.domainName || null == ipd.domainURI)
                errors.add("List not specified for property: " + ipd.pd.getName());
        }

        if (!errors.isEmpty())
            return false;

        for (ImportPropertyDescriptor ipd : pds.properties)
        {
            DomainProperty domainProperty = domain.addPropertyOfPropertyDescriptor(ipd.pd);
            domainProperty.setConditionalFormats(ipd.formats);
            domainProperty.setDefaultValue(ipd.defaultValue);
        }

        unsavedList.save(user);

        // Save validators later, after all the lists are imported, #40343
        validatorImporters.add(new ValidatorImporter(domain.getTypeId(), pds.properties, user));

        return true;
    }

    public static class TestCase extends Assert
    {
        private static final String PROJECT_NAME = "BiologicsManagerTest Project";
        private static final String LIST_NAME = "Unit Test list";
        private static final String FIELD_NAME = "field";
        private static final String ATTACHMENT_FIELD_NAME = "attachment";
        private static final String PARENT_LIST_ITEM = "parentItem";
        private static final String CHILD1_LIST_ITEM = "child1Item";
        private static final String CHILD2_LIST_ITEM = "child2Item";
        private static final String KEY_FIELD_NAME = "Unit test list key";
        private static Integer PARENT_LI_KEY;

        private static ListDefinitionImpl list;
        private static DomainProperty dp;
        private static User u;
        private static Container c;

        @BeforeClass
        public static void setup() throws Exception
        {
            u = TestContext.get().getUser();

            deleteTestContainer();

            c = ContainerManager.ensureContainer(PROJECT_NAME, u);
            list = (ListDefinitionImpl)ListService.get().createList(c, LIST_NAME, ListDefinition.KeyType.AutoIncrementInteger);
            list.setKeyName(KEY_FIELD_NAME);

            dp = list.getDomain().addProperty();
            dp.setName(FIELD_NAME);
            dp.setType(PropertyService.get().getType(c, PropertyType.STRING.getXmlName()));
            dp.setPropertyURI(ListDomainKind.createPropertyURI(list.getName(), FIELD_NAME, c, list.getKeyType()).toString());

            var attachmentDp = list.getDomain().addProperty();
            attachmentDp.setName(ATTACHMENT_FIELD_NAME);
            attachmentDp.setType(PropertyService.get().getType(c, PropertyType.ATTACHMENT.getXmlName()));
            attachmentDp.setPropertyURI(ListDomainKind.createPropertyURI(list.getName(), ATTACHMENT_FIELD_NAME, c, list.getKeyType()).toString());
            list.save(u);

            PARENT_LI_KEY = addListItem(c, list, PARENT_LIST_ITEM, null);
        }

        private static int addListItem(Container scopedContainer, ListDefinition scopedList, String value, @Nullable File attachment) throws Exception
        {
            var row = new CaseInsensitiveHashMap<>();
            row.put(FIELD_NAME, value);
            if (attachment != null)
                row.put(ATTACHMENT_FIELD_NAME, new FileAttachmentFile(attachment));

            var errors = new BatchValidationException();
            var result = scopedList.getTable(u).getUpdateService().insertRows(u, scopedContainer, List.of(row), errors, null, null);
            if (errors.hasErrors())
                throw errors.getLastRowError();

            return MapUtils.getIntValue(result.getFirst(), KEY_FIELD_NAME);
        }

        @AfterClass
        public static void cleanup()
        {
            list = null;
            dp = null;
            c = null;
            u = null;

            deleteTestContainer();
        }

        private static void deleteTestContainer()
        {
            var project = ContainerManager.getForPath(PROJECT_NAME);

            if (project != null)
                ContainerManager.deleteAll(project, TestContext.get().getUser());
        }

        @Test
        public void testListServiceInOwnFolder()
        {
            Map<String, ListDefinition> lists = ListService.get().getLists(c);
            assertTrue("Test List not found in own container", lists.containsKey(LIST_NAME));
            ListItem li = lists.get(LIST_NAME).getListItem(PARENT_LI_KEY, u, c);
            assertEquals("Item not found in own container", PARENT_LIST_ITEM, li.getProperty(dp));
        }

        @Test
        public void testListServiceInWorkbook() throws Exception
        {
            Container workbook1 = createWorkbook("Unit Test Workbook 1");
            Container workbook2 = createWorkbook("Unit Test Workbook 2");
            Map<String, ListDefinition> lists = ListService.get().getLists(workbook1);
            assertTrue("Test List not found in workbook", lists.containsKey(LIST_NAME));

            ListDefinition childList1 = ListService.get().getLists(workbook1).get(LIST_NAME);
            ListDefinition childList2 = ListService.get().getLists(workbook2).get(LIST_NAME);

            assertEquals("Lists available to each child container are not the same", childList1.toString(), childList2.toString());
            int childKey1 = addListItem(workbook1, childList1, CHILD1_LIST_ITEM, null);
            int childKey2 = addListItem(workbook2, childList2, CHILD2_LIST_ITEM, null);

            assertNull("Parent item should not be visible in child container", childList1.getListItem(PARENT_LI_KEY, u, workbook1));
            assertNull("Sibling child item should not be visible in another child container", childList1.getListItem(childKey2, u, workbook1));
            assertEquals("Parent container should be able to see child container item", CHILD1_LIST_ITEM, childList1.getListItem(childKey1, u, c).getProperty(dp));
            assertEquals("Child container should be able to see its own list item", CHILD1_LIST_ITEM, childList1.getListItem(childKey1, u, workbook1).getProperty(dp));
        }

        /**
         * GitHub Issue #1013: Rows added to a list in a subfolder must be cleaned up when that subfolder
         * is deleted. Previously, those rows were left orphaned in the database.
         */
        @Test
        public void testSubfolderDeletionCleansUpListData() throws Exception
        {
            Container subfolder1 = createSubfolder("subfolder1");
            Container subfolder2 = createSubfolder("subfolder2");

            File attachment1 = FileUtil.createTempFile("subfolder1", ".txt");
            attachment1.deleteOnExit();
            File attachment2 = FileUtil.createTempFile("subfolder2", ".txt");
            attachment2.deleteOnExit();

            int key1 = addListItem(subfolder1, list, "subfolder1Item", attachment1);
            int key2 = addListItem(subfolder2, list, "subfolder2Item", attachment2);

            // Precondition: parent can see both subfolder items (setUp inserts key 1; subfolders get keys 2 and 3)
            assertNotNull("Subfolder1 item should be visible from subfolder1 before deletion", list.getListItem(key1, u, subfolder1));
            assertNotNull("Subfolder2 item should be visible from subfolder2 before deletion", list.getListItem(key2, u, subfolder2));

            TableInfo table = list.getTable(u, c, ContainerFilter.getUnsafeEverythingFilter());
            assertNotNull("Expected list table to resolve", table);

            // Preverify rows in the database
            long rowCount = new TableSelector(table, Set.of("Container")).getRowCount();
            assertEquals("Expected only two rows (parent, subfolder1, subfolder2)", 3, rowCount);

            // Delete subfolder1 — should delete its list rows and attachments,
            // not touch subfolder2 or the parent or the list definition
            ListService.get().deleteLists(subfolder1, u, null);

            // Verify row is deleted from underlying table
            rowCount = new TableSelector(table, Set.of("Container")).getRowCount();
            assertEquals("Expected only two rows (parent, subfolder2)", 2, rowCount);

            // Items belonging to other containers should be unaffected
            assertNotNull("Parent item should survive subfolder1 deletion", list.getListItem(PARENT_LI_KEY, u, c));
            assertNotNull("Subfolder2 item should survive subfolder1 deletion", list.getListItem(key2, u, subfolder2));
        }

        private Container createSubfolder(String folderName)
        {
            return ContainerManager.createContainer(c, folderName, u);
        }

        private Container createWorkbook(String title)
        {
            return ContainerManager.createContainer(c, null, title, null, WorkbookContainerType.NAME, u);
        }

        @Test
        public void testCreateDomainSavesDefaultValues()
        {
            GWTPropertyDescriptor key = new GWTPropertyDescriptor(KEY_FIELD_NAME, PropertyType.INTEGER.getTypeUri());
            GWTPropertyDescriptor color = new GWTPropertyDescriptor("Color", PropertyType.STRING.getTypeUri());
            color.setDefaultValue("Blue");

            GWTDomain<GWTPropertyDescriptor> gwtDomain = new GWTDomain<>();
            gwtDomain.setName("Defaults list");
            gwtDomain.setFields(List.of(key, color));

            ListDomainKindProperties properties = new ListDomainKindProperties();
            properties.setKeyName(KEY_FIELD_NAME);
            properties.setKeyType(ListDefinition.KeyType.Integer.name());

            ListDomainKind kind = (ListDomainKind) PropertyService.get().getDomainKindByName(IntegerListDomainKind.NAMESPACE_PREFIX);
            Domain domain = kind.createDomain(gwtDomain, properties, c, u, null, false);

            assertEquals("Blue", DefaultValueService.get().getDefaultValues(c, domain).get(domain.getPropertyByName("Color")));
        }
    }
}
