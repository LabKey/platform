/*
 * Copyright (c) 2009-2026 LabKey Corporation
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
package org.labkey.experiment.defaults;

import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.collections4.ListUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.defaults.DefaultValueService;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.ObjectProperty;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.OntologyObject;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainKind;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.exp.api.SampleTypeDomainKind;
import org.labkey.experiment.api.DataClassDomainKind;
import org.labkey.api.gwt.client.DefaultValueType;
import org.labkey.api.query.ValidationException;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.ValidEmail;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.util.ReentrantLockWithName;
import org.labkey.api.util.TestContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.Lock;

public class DefaultValueServiceImpl implements DefaultValueService
{
    private static final String USER_DEFAULT_VALUE_DOMAIN_PARENT = "UserDefaultValueParent";
    private static final String WILDCARD_PLACEHOLDER = "WILDCARD";
    private static final char LIKE_ESCAPE = '!';
    private static final String LIKE_ESCAPE_CLAUSE = " ESCAPE '" + LIKE_ESCAPE + "'";

    private static final Logger LOG = LogHelper.getLogger(DefaultValueServiceImpl.class, "Container- and user-scoped default values");

    private final Lock _lock = new ReentrantLockWithName(DefaultValueServiceImpl.class, "_lock");

    private static String getNamespaceSuffix(@NotNull Container container, @Nullable User user)
    {
        return getNamespaceSuffixForUserId(container, user == null ? null : String.valueOf(user.getUserId()));
    }

    private static String getNamespaceSuffixForUserId(@NotNull Container container, @Nullable String userId)
    {
        String suffix = "Folder-" + container.getRowId();
        return userId == null ? suffix : suffix + ".User-" + userId;
    }

    private String getContainerDefaultsLSID(Container container, Domain domain)
    {
        DomainKind<?> kind = domain.getDomainKind();
        if (kind != null && kind.isUserCreatedType())
            return getQualifiedContainerDefaultsLSID(container, domain);
        else // for internal domains (such as audit domains), the domain name and objectId are often not the same.
            return (new Lsid(DOMAIN_DEFAULT_VALUE_LSID_PREFIX, getNamespaceSuffix(container, null), domain.getName())).toString();

    }

    private String getQualifiedContainerDefaultsLSID(Container container, Domain domain)
    {
        Lsid domainLsid = new Lsid(domain.getTypeURI());
        return (new Lsid(qualifyByDomainKind(DOMAIN_DEFAULT_VALUE_LSID_PREFIX, domainLsid), getNamespaceSuffix(container, null), domainLsid.getObjectId())).toString();
    }

    private String getUserDefaultsParentLSID(Container container, User user, Domain domain)
    {
        return getUserDefaultsParentLSID(getNamespaceSuffix(container, user), domain);
    }

    private String getUserDefaultsParentLSID(String suffix, Domain domain)
    {
        DomainKind<?> kind = domain.getDomainKind();
        if (kind != null && kind.isUserCreatedType())
            return getQualifiedUserDefaultsParentLSID(suffix, domain);
        else // for internal domains (such as audit domains), the domain name and objectId are often not the same.
            return (new Lsid(USER_DEFAULT_VALUE_DOMAIN_PARENT, suffix, domain.getName())).toString();
    }

    private String getQualifiedUserDefaultsParentLSID(String suffix, Domain domain)
    {
        Lsid domainLsid = new Lsid(domain.getTypeURI());
        return (new Lsid(qualifyByDomainKind(USER_DEFAULT_VALUE_DOMAIN_PARENT, domainLsid), suffix, domainLsid.getObjectId())).toString();
    }

    // GitHub Issue #1569: Qualifying LSID by domain kind since multiple data types have distinct domain kinds
    // Ex: assay designs have AssayDomain-Batch, AssayDomain-Run, AssayDomain-Result
    private String qualifyByDomainKind(@NotNull String lsidPrefix, @NotNull Lsid domainLsid)
    {
        return lsidPrefix + "-" + domainLsid.getNamespacePrefix();
    }

    private String getUserDefaultsLSID(Container container, User user, Domain domain, String scope)
    {
        String suffix = getNamespaceSuffix(container, user);
        String objectId = domain.getName();
        if (scope != null)
            objectId += "." + scope;
        return (new Lsid(USER_DEFAULT_VALUE_LSID_PREFIX, suffix, objectId)).toString();
    }

    @Override
    public void setDefaultValues(Container container, Map<DomainProperty, Object> values, User user) throws ExperimentException
    {
        setDefaultValues(container, values, user, null);
    }

    @Override
    public void setDefaultValues(Container container, Map<DomainProperty, Object> values, User user, @Nullable String scope) throws ExperimentException
    {
        if (values.isEmpty())
            return;

        // DomainProperty has a hashCode() based on its propertyId. If they were added to the map before they were
        // saved to the database, they'll be in the bucket for values with hashCode() 0 (their uninserted propertyId)
        // so we won't look them up correctly. Recreate the map to rebucket them appropriately.
        values = new HashMap<>(values);

        assert getDomainCount(values) == 1 : "Default values must be saved one domain at a time.";
        Domain domain = values.keySet().iterator().next().getDomain();

        // we create a parent object for this domain; this allows us to delete all instances later, even if there are
        // multiple scopes under the parent.
        String parentLSID = getUserDefaultsParentLSID(container, user, domain);
        OntologyManager.ensureObject(container, parentLSID);
        String objectLSID = getUserDefaultsLSID(container, user, domain, scope);
        replaceObject(container, domain, objectLSID, parentLSID, values);
    }

    @Override
    public void setDefaultValues(Container container, Map<DomainProperty, Object> values) throws ExperimentException
    {
        if (values.isEmpty())
            return;

        // DomainProperty has a hashCode() based on its propertyId. If they were added to the map before they were
        // saved to the database, they'll be in the bucket for values with hashCode() 0 (their uninserted propertyId)
        // so we won't look them up correctly. Recreate the map to rebucket them appropriately.
        values = new HashMap<>(values);

        assert getDomainCount(values) == 1 : "Default values must be saved one domain at a time.";
        Domain domain = values.keySet().iterator().next().getDomain();
        // first, we validate the post:
        String objectLSID = getContainerDefaultsLSID(container, domain);
        replaceObject(container, domain, objectLSID, null, values);
    }

    private void replaceObject(Container container, Domain domain, String objectLSID, @Nullable String parentLSID, Map<DomainProperty, Object> values) throws ExperimentException
    {
        try (DbScope.Transaction t = OntologyManager.getExpSchema().getScope().ensureTransaction(_lock))
        {
            OntologyManager.deleteOntologyObject(objectLSID, container, true);
            OntologyManager.ensureObject(container, objectLSID, parentLSID);
            List<ObjectProperty> objectProperties = new ArrayList<>();

            for (DomainProperty property : domain.getProperties())
            {
                Object value = values.get(property);
                // Leave it out if it's null, which will prevent it from failing validators
                if (value != null)
                {
                    try
                    {
                        ObjectProperty prop = new ObjectProperty(objectLSID, container, property.getPropertyURI(), value,
                                property.getPropertyDescriptor().getPropertyType(), property.getName());
                        objectProperties.add(prop);
                    }
                    catch (ConversionException e)
                    {
                        LogManager.getLogger(DefaultValueServiceImpl.class).warn("Unable to convert default value '{}' for property {}, dropping it", value, property.getName());
                    }
                }
            }
            OntologyManager.insertProperties(container, objectLSID, objectProperties.toArray(new ObjectProperty[0]));
            t.commit();
        }
        catch (ValidationException e)
        {
            throw new ExperimentException(e);
        }
    }

    private Map<DomainProperty, Object> getObjectValues(Container container, Domain domain, String objectLSID)
    {
        Map<String, ObjectProperty> properties = OntologyManager.getPropertyObjects(container, objectLSID);
        Map<String, DomainProperty> propertyURIToProperty = new HashMap<>();
        for (DomainProperty dp : domain.getProperties())
            propertyURIToProperty.put(dp.getPropertyDescriptor().getPropertyURI(), dp);

        Map<DomainProperty, Object> values = new HashMap<>();
        for (Map.Entry<String, ObjectProperty> entry : properties.entrySet())
        {
            DomainProperty property = propertyURIToProperty.get(entry.getValue().getPropertyURI());
            // We won't find the domain property if it has been removed (via user edit) since we last saved default values
            if (property != null)
            {
                Object value = entry.getValue().value();
                if (value != null)
                    values.put(property, value);
            }
        }
        return values;
    }

    @Override
    public Map<DomainProperty, Object> getMergedValues(Domain domain, Map<DomainProperty, Object> userValues, Map<DomainProperty, Object> globalValues)
    {
        if (userValues == null || userValues.isEmpty())
            return globalValues != null ? globalValues : Collections.emptyMap();

        Map<DomainProperty, Object> result = new HashMap<>();
        for (DomainProperty property : domain.getProperties())
        {
            if (property.getDefaultValueTypeEnum() == DefaultValueType.LAST_ENTERED && userValues.containsKey(property))
                result.put(property, userValues.get(property));
            else
            {
                Object value = globalValues.get(property);
                if (value != null)
                    result.put(property, value);
            }
        }
        return result;
    }

    @Override
    public Map<DomainProperty, Object> getDefaultValues(Container container, Domain domain, User user, @Nullable String scope)
    {
        Map<DomainProperty, Object> userValues = null;
        Container checkContainer = container;
        // If we've already checked for default values in the domain's container, we don't need to look elsewhere,
        // since it won't be referenced from any parent containers 
        boolean checkedDomainContainer = false;
        if (user != null)
        {
            while (!checkedDomainContainer && checkContainer != null && !checkContainer.isRoot() && (userValues == null || userValues.isEmpty()))
            {
                String userDefaultLSID = getUserDefaultsLSID(checkContainer, user, domain, scope);
                userValues = getObjectValues(checkContainer, domain, userDefaultLSID);
                if (checkContainer.equals(domain.getContainer()))
                {
                    // Stop looking if we've gotten to the domain's container. Normal scoping won't have parent
                    // containers use the domain of a child container
                    checkedDomainContainer = true;
                }
                checkContainer = checkContainer.getParent();
            }
            if (!checkedDomainContainer && (userValues == null || userValues.isEmpty()))
            {
                // Also check in the domain's home container since it wasn't part of the chain to the root. It's likely
                // in the /Shared project, but we'll check wherever the domain lives
                String userDefaultLSID = getUserDefaultsLSID(domain.getContainer(), user, domain, scope);
                userValues = getObjectValues(domain.getContainer(), domain, userDefaultLSID);
            }
        }

        Map<DomainProperty, Object> globalValues = null;
        checkContainer = container;
        checkedDomainContainer = false;
        while (!checkedDomainContainer && checkContainer != null && !checkContainer.isRoot() && (globalValues == null || globalValues.isEmpty()))
        {
            String globalDefaultLSID = getContainerDefaultsLSID(checkContainer, domain);
            globalValues = getObjectValues(checkContainer, domain, globalDefaultLSID);
            if (checkContainer.equals(domain.getContainer()))
            {
                // Stop looking if we've gotten to the domain's container. Normal scoping won't have parent
                // containers use the domain of a child container
                checkedDomainContainer = true;
            }
            checkContainer = checkContainer.getParent();
        }
        if (!checkedDomainContainer && (globalValues == null || globalValues.isEmpty()))
        {
            // Also check in the domain's home container since it wasn't part of the chain to the root. It's likely
            // in the /Shared project, but we'll check wherever the domain lives
            String globalDefaultLSID = getContainerDefaultsLSID(domain.getContainer(), domain);
            globalValues = getObjectValues(domain.getContainer(), domain, globalDefaultLSID);
        }
        return getMergedValues(domain, userValues, globalValues);
    }

    @Override
    public Map<DomainProperty, Object> getDefaultValues(Container container, Domain domain, User user)
    {
        return getDefaultValues(container, domain, user, null);
    }

    @Override
    public Map<DomainProperty, Object> getDefaultValues(Container container, Domain domain)
    {
        return getDefaultValues(container, domain, null, null);
    }

    private void clearDefaultValues(Container container, String lsid)
    {
        OntologyManager.deleteOntologyObject(lsid, container, true);
    }

    @Override
    public void clearDefaultValues(Container container, Domain domain)
    {
        clearDefaultValues(container, getContainerDefaultsLSID(container, domain));
        // A domain whose kind no longer resolves (e.g., an orphaned dataset) may have stored its defaults under the qualified LSID
        if (domain.getDomainKind() == null)
            clearDefaultValues(container, getQualifiedContainerDefaultsLSID(container, domain));
        clearUserDefaultValues(container, domain);
    }

    private void clearUserDefaultValues(Container container, Domain domain)
    {
        DomainKind<?> kind = domain.getDomainKind();
        if (kind != null && !kind.allowDefaultValues())
            return;

        List<Long> parentIds = findUserDefaultsParentIds(container, domain);
        if (parentIds.isEmpty())
            return;

        // A parent's LSID carries the domain type URI's object id, which for an assay design is only its ordinal
        // within its own folder, so two designs can share one parent. Pick this domain's children out by their own
        // object id and leave a parent that still owns someone else's.
        DbSchema schema = ExperimentService.get().getSchema();
        SQLFragment sql = new SQLFragment().unsafeAppend("SELECT ObjectId, ObjectURI, OwnerObjectId FROM ")
            .append(OntologyManager.getTinfoObject().getSQLName())
            .unsafeAppend(" WHERE Container = ? AND ").add(container)
            .appendInClause("OwnerObjectId", parentIds, schema.getSqlDialect());

        List<Long> children = new ArrayList<>();
        Set<Long> parentsStillOwning = new HashSet<>();
        new SqlSelector(schema, sql).forEach(rs -> {
            if (ownedByDomain(rs.getString("ObjectURI"), domain))
                children.add(rs.getLong("ObjectId"));
            else
                parentsStillOwning.add(rs.getLong("OwnerObjectId"));
        });

        deleteObjects(container, children);
        deleteObjects(container, parentIds.stream().filter(id -> !parentsStillOwning.contains(id)).toList());
    }

    private static boolean ownedByDomain(String childUri, Domain domain)
    {
        String objectId = new Lsid(childUri).getObjectId();
        return objectId.equals(domain.getName()) || objectId.startsWith(domain.getName() + ".");
    }

    private static void deleteObjects(Container container, List<Long> objectIds)
    {
        if (!objectIds.isEmpty())
            OntologyManager.deleteOntologyObjects(container, true, objectIds.stream().mapToLong(Long::longValue).toArray());
    }

    private List<Long> findUserDefaultsParentIds(Container container, Domain domain)
    {
        Lsid domainLsid = new Lsid(domain.getTypeURI());
        String qualifiedPrefix = qualifyByDomainKind(USER_DEFAULT_VALUE_DOMAIN_PARENT, domainLsid);

        List<Integer> userIds = new ArrayList<>(UserManager.getUserIds());
        // Guest is not in core.Users, but an anonymous insert where the folder allows one still saves defaults
        userIds.add(User.guest.getUserId());

        List<String> parentLsids = new ArrayList<>();
        for (Integer userId : userIds)
        {
            String suffix = getNamespaceSuffixForUserId(container, String.valueOf(userId));
            // Always both forms: the GH #1569 upgrade re-keyed parents onto the qualified form but skipped rows it
            // couldn't resolve to one domain, and its join to exp.ObjectProperty missed children with no values
            parentLsids.add(new Lsid(qualifiedPrefix, suffix, domainLsid.getObjectId()).toString());
            parentLsids.add(new Lsid(USER_DEFAULT_VALUE_DOMAIN_PARENT, suffix, domain.getName()).toString());
        }

        DbSchema schema = ExperimentService.get().getSchema();
        List<Long> parentIds = new ArrayList<>();
        // Chunked so each lookup stays on the inline IN path, which probes UQ_Object; a temp table join wouldn't
        for (List<String> chunk : ListUtils.partition(parentLsids, SqlDialect.TEMP_TABLE_GENERATOR_MIN_SIZE - 1))
        {
            SQLFragment sql = new SQLFragment().unsafeAppend("SELECT ObjectId FROM ")
                .append(OntologyManager.getTinfoObject().getSQLName())
                .unsafeAppend(" WHERE Container = ? AND ").add(container)
                .appendInClause("ObjectURI", chunk, schema.getSqlDialect());
            parentIds.addAll(new SqlSelector(schema, sql).getArrayList(Long.class));
        }
        return parentIds;
    }

    public void clearDefaultValues(User user)
    {
        try
        {
            clearDefaultValuesForDeletedUser(user);
        }
        catch (RuntimeException e)
        {
            // UserManager.fireDeleteUser rethrows, and this scans exp.object, so a timeout here would otherwise
            // block the deletion outright. Leftover rows are recoverable by hand; a blocked delete is not.
            LOG.warn("Could not clear default values for deleted user {}; its exp.object rows remain", user.getUserId(), e);
        }
    }

    private void clearDefaultValuesForDeletedUser(User user)
    {
        // 'UserDefaultValue' also prefixes 'UserDefaultValueParent', so one pattern covers the parents and the
        // scoped children under them. The placeholder is spelled out because the Lsid constructor encodes '%'.
        String lsid = new Lsid(USER_DEFAULT_VALUE_LSID_PREFIX + WILDCARD_PLACEHOLDER,
            WILDCARD_PLACEHOLDER + ".User-" + user.getUserId(), WILDCARD_PLACEHOLDER).toString();
        String pattern = CompareType.escapeLikePattern(lsid, LIKE_ESCAPE).replace(WILDCARD_PLACEHOLDER, "%");

        DbSchema schema = ExperimentService.get().getSchema();
        SQLFragment sql = new SQLFragment().unsafeAppend("SELECT ObjectId, Container FROM ")
            .append(OntologyManager.getTinfoObject().getSQLName())
            .unsafeAppend(" WHERE ObjectURI LIKE ?").add(pattern)
            .unsafeAppend(LIKE_ESCAPE_CLAUSE);

        Map<String, List<Long>> byContainer = new HashMap<>();
        new SqlSelector(schema, sql).forEach(rs ->
            byContainer.computeIfAbsent(rs.getString("Container"), id -> new ArrayList<>()).add(rs.getLong("ObjectId")));

        for (Map.Entry<String, List<Long>> entry : byContainer.entrySet())
        {
            Container c = ContainerManager.getForId(entry.getKey());
            if (c != null)
                OntologyManager.deleteOntologyObjects(c, true, entry.getValue().stream().mapToLong(Long::longValue).toArray());
        }
    }

    @Override
    public void clearDefaultValues(Container container, Domain domain, User user)
    {
        clearDefaultValues(container, getUserDefaultsParentLSID(container, user, domain));
    }

    @Override
    public void clearDefaultValues(Container container, Domain domain, User user, String scope)
    {
        clearDefaultValues(container, getUserDefaultsLSID(container, user, domain, scope));
    }

    protected int getDomainCount(Map<DomainProperty, Object> values)
    {
        Set<Domain> domains = new HashSet<>();
        for (DomainProperty prop : values.keySet())
            domains.add(prop.getDomain());
        return domains.size();
    }

    private void getDefaultValueOverriders(Container currentContainer, Domain domain, List<Container> overriders)
    {
        for (Container child : currentContainer.getChildren())
        {
            String lsid = getContainerDefaultsLSID(child, domain);
            if (OntologyManager.checkObjectExistence(lsid))
                overriders.add(child);
            getDefaultValueOverriders(child, domain, overriders);
        }
    }

    @Override
    public List<Container> getDefaultValueOverriders(Container currentContainer, Domain domain)
    {
        List<Container> overriders = new ArrayList<>();
        getDefaultValueOverriders(currentContainer, domain, overriders);
        return overriders;
    }

    private void getDefaultValueOverridees(Container currentContainer, Domain domain, List<Container> overridees)
    {
        if (currentContainer.isRoot())
            return;
        getDefaultValueOverridees(currentContainer.getParent(), domain, overridees);
        String lsid = getContainerDefaultsLSID(currentContainer, domain);
        if (OntologyManager.checkObjectExistence(lsid))
            overridees.add(currentContainer);
    }

    @Override
    public List<Container> getDefaultValueOverridees(Container currentContainer, Domain domain)
    {
        List<Container> overridees = new ArrayList<>();
        if (!currentContainer.isRoot())
            getDefaultValueOverridees(currentContainer.getParent(), domain, overridees);
        return overridees;
    }

    @Override
    public boolean hasDefaultValues(Container container, Domain domain, boolean inherit)
    {
        Container current = container;
        while ((current == container || inherit) && !current.isRoot())
        {
            String lsid = getContainerDefaultsLSID(current, domain);
            if (OntologyManager.checkObjectExistence(lsid))
                return true;
            current = current.getParent();
        }
        return false;
    }

    @Override
    public boolean hasDefaultValues(Container container, Domain domain, User user, boolean inherit)
    {
        return hasDefaultValues(container, domain, user, null, inherit);
    }

    @Override
    public boolean hasDefaultValues(Container container, Domain domain, User user, String scope, boolean inherit)
    {
        Container current = container;
        while ((current == container || inherit) && !current.isRoot())
        {
            String lsid = getUserDefaultsLSID(container, user, domain, scope);
            if (OntologyManager.checkObjectExistence(lsid))
                return true;
            current = current.getParent();
        }
        return false;
    }

    /** GH Issue 1922: clearDefaultValues(Container, Domain) finds every user's defaults without a LIKE over exp.object. */
    public static class TestCase extends Assert
    {
        private static final String OTHER_USER_EMAIL = "defaultvalueservice_test@defaultvalueservice.test";
        private static final String SCOPE = "aScope";

        private final DefaultValueServiceImpl _service = new DefaultValueServiceImpl();

        private Container _container;
        private User _user;
        private User _otherUser;
        private boolean _createdOtherUser;
        private final List<Domain> _domains = new ArrayList<>();
        private final String _ordinalSuffix = GUID.makeHash();

        @Before
        public void setUp() throws Exception
        {
            _container = JunitUtil.getTestContainer();
            _user = TestContext.get().getUser();

            ValidEmail email = new ValidEmail(OTHER_USER_EMAIL);
            _otherUser = UserManager.getUser(email);
            if (_otherUser == null)
            {
                _otherUser = SecurityManager.addUser(email, null).getUser();
                _createdOtherUser = true;
            }
        }

        @After
        public void tearDown() throws Exception
        {
            for (Domain domain : _domains)
                domain.delete(_user);
            _domains.clear();

            if (_createdOtherUser)
                UserManager.deleteUser(_otherUser.getUserId());
        }

        @Test
        public void clearRemovesEveryUserAndScope() throws Exception
        {
            Domain domain = createDomain(vocabularyURI("Clear"), "Clear");
            saveDefaults(domain, _user, null);
            saveDefaults(domain, _user, SCOPE);
            saveDefaults(domain, _otherUser, null);
            saveDefaults(domain, _otherUser, SCOPE);
            assertDefaultsExist(domain, true);

            DefaultValueService.get().clearDefaultValues(_container, domain);

            assertDefaultsExist(domain, false);
            // The wildcard this replaced used the UserDefaultValue prefix, so it never matched the parent objects
            assertNull("User defaults parent left behind", ontologyObject(_service.getUserDefaultsParentLSID(_container, _user, domain)));
            assertNull("User defaults parent left behind", ontologyObject(_service.getUserDefaultsParentLSID(_container, _otherUser, domain)));
        }

        @Test
        public void clearLeavesOtherDomainAlone() throws Exception
        {
            Domain cleared = createDomain(vocabularyURI("Cleared"), "Cleared");
            Domain kept = createDomain(vocabularyURI("Kept"), "Kept");
            saveDefaults(cleared, _user, SCOPE);
            saveDefaults(kept, _user, SCOPE);

            DefaultValueService.get().clearDefaultValues(_container, cleared);

            assertDefaultsExist(cleared, false);
            assertNotNull("Another domain's defaults were cleared", ontologyObject(_service.getUserDefaultsLSID(_container, _user, kept, SCOPE)));
        }

        @Test
        public void clearForOneUserLeavesTheOther() throws Exception
        {
            Domain domain = createDomain(vocabularyURI("OneUser"), "OneUser");
            saveDefaults(domain, _user, SCOPE);
            saveDefaults(domain, _otherUser, SCOPE);

            DefaultValueService.get().clearDefaultValues(_container, domain, _user);

            assertNull(ontologyObject(_service.getUserDefaultsLSID(_container, _user, domain, SCOPE)));
            assertNotNull("The other user's defaults were cleared", ontologyObject(_service.getUserDefaultsLSID(_container, _otherUser, domain, SCOPE)));
        }

        @Test
        public void clearWhenDomainKindIsUnresolved() throws Exception
        {
            // A domain that has lost its kind (e.g. a dataset whose study is gone) keeps the defaults it wrote under
            // the qualified parent while the kind still resolved, so clearing has to look under both parent forms
            Domain domain = createDomain(new Lsid("JunitUnresolved", "Folder-" + _container.getRowId(), "Unresolved").toString(), "Unresolved");
            assertNull("Test needs a domain whose kind does not resolve", domain.getDomainKind());
            String qualifiedParent = _service.getQualifiedUserDefaultsParentLSID(getNamespaceSuffix(_container, _user), domain);
            String childLsid = _service.getUserDefaultsLSID(_container, _user, domain, SCOPE);
            OntologyManager.ensureObject(_container, qualifiedParent);
            OntologyManager.ensureObject(_container, childLsid, qualifiedParent);
            assertNotNull(ontologyObject(qualifiedParent));

            DefaultValueService.get().clearDefaultValues(_container, domain);

            assertNull(ontologyObject(qualifiedParent));
            assertNull(ontologyObject(childLsid));
        }

        @Test
        public void deletingAUserClearsItsDefaults() throws Exception
        {
            Domain domain = createDomain(vocabularyURI("UserDelete"), "UserDelete");
            saveDefaults(domain, _otherUser, SCOPE);
            String lsid = _service.getUserDefaultsLSID(_container, _otherUser, domain, SCOPE);
            assertNotNull(ontologyObject(lsid));

            // clearDefaultValues(Container, Domain) can only enumerate live ids, so the sweep has to happen here
            UserManager.deleteUser(_otherUser.getUserId());
            _createdOtherUser = false;

            assertNull("A deleted user's defaults outlived the user", ontologyObject(lsid));
        }

        @Test
        public void clearRemovesLegacyUnqualifiedParent() throws Exception
        {
            // GH #1569 re-keyed user-defaults parents onto the kind-qualified form but skipped rows it couldn't
            // resolve to one domain, so a user-created kind can still hold defaults under the name-based parent
            Domain domain = createDomain(vocabularyURI("Legacy"), "Legacy");
            assertTrue("Test needs a user-created kind", domain.getDomainKind().isUserCreatedType());
            String legacyParent = new Lsid(USER_DEFAULT_VALUE_DOMAIN_PARENT, getNamespaceSuffix(_container, _user), domain.getName()).toString();
            String childLsid = _service.getUserDefaultsLSID(_container, _user, domain, SCOPE);
            OntologyManager.ensureObject(_container, legacyParent);
            OntologyManager.ensureObject(_container, childLsid, legacyParent);

            DefaultValueService.get().clearDefaultValues(_container, domain);

            assertNull("Legacy unqualified parent left behind", ontologyObject(legacyParent));
            assertNull(ontologyObject(childLsid));
        }

        @Test
        public void clearLeavesAnotherDomainSharingTheParent() throws Exception
        {
            // Two assay designs that are each the Nth in their own folder share a parent, because the parent LSID
            // keeps the type URI's object id but replaces its namespace with the container and user
            Domain cleared = createDomain(sharedOrdinalURI("Folder-" + _container.getRowId()), "ClearedDesign Fields");
            Domain kept = createDomain(sharedOrdinalURI("Folder-Other"), "KeptDesign Fields");
            String parent = _service.getQualifiedUserDefaultsParentLSID(getNamespaceSuffix(_container, _user), cleared);
            assertEquals("Test needs both domains to resolve to one parent", parent,
                _service.getQualifiedUserDefaultsParentLSID(getNamespaceSuffix(_container, _user), kept));
            saveDefaults(cleared, _user, SCOPE);
            saveDefaults(kept, _user, SCOPE);

            DefaultValueService.get().clearDefaultValues(_container, cleared);

            assertNull(ontologyObject(_service.getUserDefaultsLSID(_container, _user, cleared, SCOPE)));
            assertNotNull("The other design's defaults went with the shared parent",
                ontologyObject(_service.getUserDefaultsLSID(_container, _user, kept, SCOPE)));
            assertNotNull("The shared parent is still owned by the other design", ontologyObject(parent));

            DefaultValueService.get().clearDefaultValues(_container, kept);

            assertNull(ontologyObject(_service.getUserDefaultsLSID(_container, _user, kept, SCOPE)));
            assertNull("The parent outlived its last child", ontologyObject(parent));
        }

        /** allowDefaultValues() is what makes clearUserDefaultValues skip these kinds. */
        @Test
        public void skippedKindsStillAllowNoDefaultValues()
        {
            for (String kindName : List.of(SampleTypeDomainKind.NAME, DataClassDomainKind.NAME))
            {
                DomainKind<?> kind = PropertyService.get().getDomainKindByName(kindName);
                assertNotNull(kindName, kind);
                assertFalse(kindName + " now allows default values, so clearUserDefaultValues can't skip it",
                    kind.allowDefaultValues());
            }
        }

        /** A subclass inherits allowDefaultValues(), so the flag has to be re-asserted wherever defaults are offered. */
        @Test
        public void noSkippedKindOffersDefaultValueSettings()
        {
            for (DomainKind<?> kind : PropertyService.get().getDomainKinds())
            {
                if (!kind.allowDefaultValues())
                    assertFalse(kind.getClass().getName() + " offers default value settings but is skipped by clearUserDefaultValues",
                        kind.showDefaultValueSettings());
            }
        }

        /** Same object id under a different namespace, so both domains build the same parent LSID. */
        private String sharedOrdinalURI(String folder)
        {
            return new Lsid("Vocabulary." + folder, "sharedOrdinal" + _ordinalSuffix).toString();
        }

        private String vocabularyURI(String name)
        {
            return new Lsid("Vocabulary.Folder-" + _container.getRowId(), name + GUID.makeHash()).toString();
        }

        private Domain createDomain(String domainURI, String name) throws Exception
        {
            Domain domain = PropertyService.get().createDomain(_container, domainURI, name);
            DomainProperty property = domain.addProperty();
            property.setName("aField");
            property.setRangeURI(PropertyType.STRING.getTypeUri());
            property.setPropertyURI(domainURI + "#aField");
            domain.save(_user);
            _domains.add(domain);
            return PropertyService.get().getDomain(_container, domainURI);
        }

        private void saveDefaults(Domain domain, User user, @Nullable String scope) throws Exception
        {
            DomainProperty property = domain.getProperties().get(0);
            DefaultValueService.get().setDefaultValues(_container, Map.of(property, "a value"), user, scope);
        }

        private void assertDefaultsExist(Domain domain, boolean expected)
        {
            for (User user : List.of(_user, _otherUser))
            {
                for (String scope : Arrays.asList(null, SCOPE))
                {
                    String lsid = _service.getUserDefaultsLSID(_container, user, domain, scope);
                    assertEquals(lsid, expected, null != ontologyObject(lsid));
                }
            }
        }

        private OntologyObject ontologyObject(String lsid)
        {
            return OntologyManager.getOntologyObject(_container, lsid);
        }
    }
}
