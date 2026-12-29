/*
 * Copyright (c) 2013-2026 LabKey Corporation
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
package org.labkey.api.specimen.model;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.cache.Cache;
import org.labkey.api.cache.CacheLoader;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.PropertyStorageSpec;
import org.labkey.api.data.RuntimeSQLException;
import org.labkey.api.data.TableInfo;
import org.labkey.api.exp.ChangePropertyDescriptorException;
import org.labkey.api.exp.DomainNotFoundException;
import org.labkey.api.exp.api.StorageProvisioner;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.security.User;
import org.labkey.api.study.SpecimenTablesTemplate;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.TestContext;

import java.util.Arrays;
import java.util.List;

public class SpecimenTablesProvider
{
    public static final String SCHEMA_NAME = "specimentables";

    public static final String SPECIMEN_TABLE_NAME = "Specimen";
    public static final String VIAL_TABLE_NAME = "Vial";
    public static final String SPECIMEN_EVENT_TABLE_NAME = "SpecimenEvent";
    public static final String SIMPLE_SPECIMEN_TABLE_NAME = "SimpleSpecimen";
    public static final String SPECIMEN_DETAIL_TABLE_NAME = "SpecimenDetail";
    public static final String LOCATION_TABLE_NAME = "Site";
    public static final String PRIMARY_TYPE_TABLE_NAME = "SpecimenPrimaryType";
    public static final String DERIVATIVE_TYPE_TABLE_NAME = "SpecimenDerivative";
    public static final String ADDITIVE_TYPE_TABLE_NAME = "SpecimenAdditive";
    public static final String SPECIMEN_COMMENTS_TABLE_NAME = "SpecimenComment";
    public static final String SPECIMEN_VIAL_COUNT_TABLE_NAME = "SpecimenVialCount";
    public static final String SPECIMEN_REQUEST_TABLE_NAME = "SpecimenRequest";
    public static final String SPECIMEN_REQUEST_STATUSES_TABLE_NAME = "SpecimenRequestStatus";
    public static final String VIAL_REQUEST_TABLE_NAME = "VialRequest";
    public static final String SPECIMEN_SUMMARY_TABLE_NAME = "SpecimenSummary";
    public static final String LOCATION_SPECIMEN_LIST_TABLE_NAME = "LocationSpecimenList";
    public static final String SPECIMEN_WRAP_TABLE_NAME = "SpecimenWrap";

    private static final Cache<String, Integer> DOMAIN_CREATION_CACHE = CacheManager.getBlockingCache(String.class, 1000, CacheManager.HOUR, "Specimen domain creation", null);

    private final Container _container;
    private final User _user;
    private final SpecimenTablesTemplate _template;
    private final AbstractSpecimenDomainKind _specimenDomainKind = new SpecimenDomainKind();
    private final AbstractSpecimenDomainKind _vialDomainKind;
    private final AbstractSpecimenDomainKind _specimenEventDomainKind;
    private final AbstractSpecimenDomainKind _locationDomainKind = new LocationDomainKind();
    private final AbstractSpecimenDomainKind _primaryTypeDomainKind = new PrimaryTypeDomainKind();
    private final AbstractSpecimenDomainKind _derivativeTypeDomainKind = new DerivativeTypeDomainKind();
    private final AbstractSpecimenDomainKind _additiveTypeDomainKind = new AdditiveTypeDomainKind();

    public SpecimenTablesProvider(Container container, @Nullable User user, @Nullable SpecimenTablesTemplate template)
    {
        _container = container;
        _user = user;
        _template = template;

        // Vial depends on Specimen
        String specimenDomainURI = getDomainKind(SPECIMEN_TABLE_NAME).generateDomainURI(SCHEMA_NAME, SPECIMEN_TABLE_NAME, _container, _user);
        _vialDomainKind = new VialDomainKind(specimenDomainURI);

        // SpecimenEvent depends on Vial
        String vialDomainURI = getDomainKind(VIAL_TABLE_NAME).generateDomainURI(SCHEMA_NAME, VIAL_TABLE_NAME, _container, _user);
        _specimenEventDomainKind =  new SpecimenEventDomainKind(vialDomainURI);
    }

    @Nullable
    public final Domain getDomain(String tableName, boolean create, boolean forUpdate)
    {
        // if the domain doesn't exist and we're asked to create, create it
        AbstractSpecimenDomainKind domainKind = getDomainKind(tableName);
        String domainURI = domainKind.generateDomainURI(SCHEMA_NAME, tableName, _container, _user);

        Domain ret = PropertyService.get().getDomain(_container, domainURI, forUpdate);
        if (null == ret && create)
        {
            // Multiple threads attempting to create the domain and provisioned table may result in a constraint
            // violation or a deadlock. We can't retry on PostgreSQL (SQLException kills the transaction), so use a
            // blocking cache to designate one thread as the creator and force all others to wait.
            CacheLoader<String, Integer> creator = (_, _) -> getOrCreateDomainId(domainURI, domainKind);

            // Fetch fresh: save() doesn't populate provisioned schema and table names, and the cache holds only the id
            ret = PropertyService.get().getDomain(DOMAIN_CREATION_CACHE.get(domainURI, null, creator), forUpdate);
            if (null == ret)
            {
                // The cached id outlives a domain deleted within the hour, so evict it and create again
                DOMAIN_CREATION_CACHE.remove(domainURI);
                ret = PropertyService.get().getDomain(DOMAIN_CREATION_CACHE.get(domainURI, null, creator), forUpdate);
            }
            assert null != ret; // We just created this domain!
        }
        return ret;
    }

    private int getOrCreateDomainId(String domainURI, AbstractSpecimenDomainKind domainKind)
    {
        // Two threads that find the same stale id each evict it, so the second can run after the first has created the domain
        Domain existing = PropertyService.get().getDomain(_container, domainURI);
        if (null != existing)
            return existing.getTypeId();

        try (var ignore = SpringActionController.ignoreSqlUpdates())
        {
            Domain domain = PropertyService.get().createDomain(_container, domainURI, domainKind.getKindName());

            // Add properties for all required fields
            for (PropertyStorageSpec propSpec : domainKind.getBaseProperties(domain))
            {
                DomainProperty prop = domain.addProperty(propSpec);
                prop.setRequired(true);
            }

            // Add optional fields to table
            for (PropertyStorageSpec propSpec : domainKind.getPropertySpecsFromTemplate(_template))
            {
                domain.addProperty(propSpec);
            }

            domain.setPropertyForeignKeys(domainKind.getPropertyForeignKeys(_container, this));
            domain.save(_user);
            return domain.getTypeId();
        }
        catch (ChangePropertyDescriptorException e)
        {
            throw new RuntimeException(e);
        }
        catch (RuntimeSQLException e)
        {
            throw new RuntimeException("Cannot create domain for table. Another process may be creating it or may have deleted it. Please try your action again.", e);
        }
    }

    @NotNull
    public TableInfo createTableInfo(String tableName)
    {
        Domain domain = getDomain(tableName, true, false);
        if (null == domain)
            throw new IllegalStateException("Unable to create domain for table '" + tableName + "'");
        return createTableInfo(domain);
    }

    @Nullable
    public TableInfo getTableInfoIfExists(String tableName)
    {
        Domain domain = getDomain(tableName, false, false);
        if (null != domain)
            return createTableInfo(domain);
        return null;
    }

    public void deleteTables()
    {
        List<String> tableNames = Arrays.asList(SPECIMEN_EVENT_TABLE_NAME, VIAL_TABLE_NAME, SPECIMEN_TABLE_NAME, LOCATION_TABLE_NAME,
                                                PRIMARY_TYPE_TABLE_NAME, DERIVATIVE_TYPE_TABLE_NAME, ADDITIVE_TYPE_TABLE_NAME);
        for (String tableName : tableNames)
        {
            try
            {
                Domain domain = getDomain(tableName, false, false);
                if (null != domain)
                {
                    domain.delete(_user);
                    DOMAIN_CREATION_CACHE.remove(domain.getTypeURI());
                }
            }
            catch (DomainNotFoundException | RuntimeSQLException e)
            {
                // ignore
            }
        }
    }

    private AbstractSpecimenDomainKind getDomainKind(String tableName)
    {
        if (SPECIMEN_TABLE_NAME.equalsIgnoreCase(tableName))
            return _specimenDomainKind;

        if (VIAL_TABLE_NAME.equalsIgnoreCase(tableName))
            return _vialDomainKind;

        if (SPECIMEN_EVENT_TABLE_NAME.equalsIgnoreCase(tableName))
            return _specimenEventDomainKind;

        if (LOCATION_TABLE_NAME.equalsIgnoreCase(tableName))
            return _locationDomainKind;

        if (PRIMARY_TYPE_TABLE_NAME.equalsIgnoreCase(tableName))
            return _primaryTypeDomainKind;

        if (DERIVATIVE_TYPE_TABLE_NAME.equalsIgnoreCase(tableName))
            return _derivativeTypeDomainKind;

        if (ADDITIVE_TYPE_TABLE_NAME.equalsIgnoreCase(tableName))
            return _additiveTypeDomainKind;

        throw new IllegalStateException("Unknown domain kind: " + tableName);
    }

    @NotNull
    private TableInfo createTableInfo(@NotNull Domain domain)
    {
        return StorageProvisioner.createTableInfo(domain);
    }

    public static class TestCase extends Assert
    {
        private static final String FOLDER_NAME = "specimenTablesProviderTest";

        private static Container _folder;
        private static SpecimenTablesProvider _provider;

        @BeforeClass
        public static void setUpClass()
        {
            tearDownClass();
            _folder = ContainerManager.ensureContainer(JunitUtil.getTestContainer().getPath() + "/" + FOLDER_NAME, TestContext.get().getUser());
            _provider = new SpecimenTablesProvider(_folder, TestContext.get().getUser(), null);
        }

        @AfterClass
        public static void tearDownClass()
        {
            Container folder = ContainerManager.getForPath(JunitUtil.getTestContainer().getPath() + "/" + FOLDER_NAME);
            if (null != folder)
            {
                new SpecimenTablesProvider(folder, TestContext.get().getUser(), null).deleteTables();
                ContainerManager.deleteAll(folder, TestContext.get().getUser());
            }
            _folder = null;
            _provider = null;
        }

        @Before
        public void setUp()
        {
            _provider.deleteTables();
        }

        @Test
        public void staleCachedIdRecreatesDomain() throws DomainNotFoundException
        {
            Domain created = _provider.getDomain(LOCATION_TABLE_NAME, true, false);
            assertNotNull(created);
            assertEquals(Integer.valueOf(created.getTypeId()), DOMAIN_CREATION_CACHE.get(created.getTypeURI(), null, (_, _) -> { throw new AssertionError("Creation didn't cache the domain id"); }));

            created.delete(TestContext.get().getUser());

            Domain recreated = _provider.getDomain(LOCATION_TABLE_NAME, true, false);
            assertNotNull(recreated);
            assertNotEquals(created.getTypeId(), recreated.getTypeId());
            assertNotNull(recreated.getStorageTableName());
        }

        @Test
        public void creatorReturnsDomainCreatedByAnotherThread()
        {
            Domain created = _provider.getDomain(LOCATION_TABLE_NAME, true, false);
            assertNotNull(created);
            assertEquals(created.getTypeId(), _provider.getOrCreateDomainId(created.getTypeURI(), _provider.getDomainKind(LOCATION_TABLE_NAME)));
        }
    }
}

