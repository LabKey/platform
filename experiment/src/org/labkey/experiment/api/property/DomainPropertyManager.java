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
package org.labkey.experiment.api.property;

import org.apache.commons.collections4.MultiMapUtils;
import org.apache.commons.collections4.MultiValuedMap;
import org.apache.commons.collections4.multimap.ArrayListValuedHashMap;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.labkey.api.Constants;
import org.labkey.api.cache.BlockingCache;
import org.labkey.api.cache.Cache;
import org.labkey.api.cache.CacheLoader;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.data.ConditionalFormat;
import org.labkey.api.data.Container;
import org.labkey.api.data.DatabaseCache;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.exp.ChangePropertyDescriptorException;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.PropertyDescriptor;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.PropertyValidatorDef;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.query.ValidationException;
import org.labkey.api.security.User;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.experiment.api.ExperimentServiceImpl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class DomainPropertyManager
{
    private static final DomainPropertyManager _instance = new DomainPropertyManager();
    private static final Logger LOG = LogHelper.getLogger(DomainPropertyManager.class, "Problems with property validators");

    private static class ConditionalFormatLoader implements CacheLoader<Container, List<ConditionalFormatWithPropertyId>>
    {
        @Override
        public List<ConditionalFormatWithPropertyId> load(@NotNull Container container, Object ignored)
        {
            SQLFragment sql = SQLFragment.unsafe("SELECT CF.* FROM ");
            sql.append(getExpSchema().getTable("ConditionalFormat"), "CF");
            sql.unsafeAppend(" WHERE CF.PropertyId IN ");
            sql.unsafeAppend("(SELECT PropertyId FROM ");
            sql.append(OntologyManager.getTinfoPropertyDescriptor(), "pd");
            sql.unsafeAppend(" WHERE pd.Container = ?) ORDER BY PropertyId, SortOrder");
            sql.add(container);

            return Collections.unmodifiableList(new SqlSelector(getExpSchema(), sql).getArrayList(ConditionalFormatWithPropertyId.class));
        }
    }

    private static final ConditionalFormatLoader CONDITIONAL_FORMAT_LOADER = new ConditionalFormatLoader();
    private static final BlockingCache<Container, List<ConditionalFormatWithPropertyId>> CONDITIONAL_FORMAT_CACHE = DatabaseCache.get(Container.class, getExpSchema().getScope(), Constants.getMaxContainers(), CacheManager.DAY, "Conditional formats", CONDITIONAL_FORMAT_LOADER);

    private DomainPropertyManager(){}

    public static DomainPropertyManager get()
    {
        return _instance;
    }

    private static DbSchema getExpSchema()
    {
        return ExperimentServiceImpl.getExpSchema();
    }

    static public TableInfo getTinfoValidator()
    {
        return getExpSchema().getTable("PropertyValidator");
    }

    public TableInfo getTinfoPropertyDescriptor()
    {
        return getExpSchema().getTable("PropertyDescriptor");
    }

    public TableInfo getTinfoConditionalFormat()
    {
        return getExpSchema().getTable("ConditionalFormat");
    }

    public Collection<PropertyValidatorBean> getValidators(DomainProperty property)
    {
        return getValidators(property.getContainer(), property.getPropertyId());
    }

    public Collection<PropertyValidatorBean> getValidators(PropertyDescriptor property)
    {
        return getValidators(property.getContainer(), property.getPropertyId());
    }

    public List<ConditionalFormat> getConditionalFormats(DomainPropertyImpl property)
    {
        return getConditionalFormats(property._pd);
    }

    public @NotNull List<ConditionalFormat> getConditionalFormats(PropertyDescriptor property)
    {
        List<ConditionalFormat> result = new ArrayList<>();
        if (property != null && property.getPropertyId() != 0)
        {
            List<ConditionalFormatWithPropertyId> containerConditionalFormats = getConditionalFormats(property.getContainer());
            for (ConditionalFormatWithPropertyId containerConditionalFormat : containerConditionalFormats)
            {
                if (containerConditionalFormat.getPropertyId() == property.getPropertyId())
                {
                    result.add(containerConditionalFormat);
                }
            }
        }
        return result;
    }

    public static class ConditionalFormatWithPropertyId extends ConditionalFormat
    {
        private int _propertyId;

        public int getPropertyId()
        {
            return _propertyId;
        }

        public void setPropertyId(int propertyId)
        {
            _propertyId = propertyId;
        }
    }

    public List<ConditionalFormatWithPropertyId> getConditionalFormats(Container container)
    {
        return CONDITIONAL_FORMAT_CACHE.get(container);
    }

    // Container -> PropertyId -> Collection<PropertyValidatorBean>
    private static final CacheLoader<Container, MultiValuedMap<Integer, PropertyValidatorBean>> PV_LOADER = (container, argument) -> {
        /*
         * There are a LOT more property descriptors than property validators, let's just sweep them all up, if we have a container
         * CONSIDER: Should PropertyValidators just be cached as part of the PropertyDescriptor?
         */
        SQLFragment sql = SQLFragment.unsafe("SELECT PV.* " +
                "FROM ").append(getTinfoValidator()).unsafeAppend(" PV " +
                "WHERE PV.Container=?\n", container);

        final MultiValuedMap<Integer, PropertyValidatorBean> validators = new ArrayListValuedHashMap<>();

        new SqlSelector(getExpSchema(), sql).forEach(PropertyValidatorBean.class, pv -> {
            // Warn and skip property validators have unknown type URIs. Some instances in the field failed to run
            // upgrade code that cleared out obsolete 'urn:lsid:labkey.com:PropertyValidator:length' rows.
            if (PropertyService.get().getValidatorKind(pv.getTypeURI()) == null)
            {
                LOG.warn("Invalid property validator typeUri: {}", pv.getTypeURI());
            }
            else
            {
                validators.put(pv.getPropertyId(), pv);
            }
        });

        return validators.isEmpty() ? MultiMapUtils.emptyMultiValuedMap() : MultiMapUtils.unmodifiableMultiValuedMap(validators);
    };

    private static final Cache<Container, MultiValuedMap<Integer, PropertyValidatorBean>> VALIDATOR_CACHE = DatabaseCache.get(Container.class, getExpSchema().getScope(), Constants.getMaxContainers(), CacheManager.HOUR, "Property validators", PV_LOADER);
    private static final Collection<PropertyValidatorBean> EMPTY_COLLECTION = Collections.emptyList();


    private Collection<PropertyValidatorBean> getValidators(@NotNull Container c, int propertyId)
    {
        if (propertyId == 0)
            return EMPTY_COLLECTION;

        MultiValuedMap<Integer, PropertyValidatorBean> validators = VALIDATOR_CACHE.get(c); // No validators in c -> empty MultiValuedMap
        Collection<PropertyValidatorBean> coll = validators.get(propertyId); // No validators for propertyId -> empty collection
        return Collections.unmodifiableCollection(coll);
    }

    /**
     * Remove a domain property reference to a validator and delete the validator if there are
     * no more references to it.
     */
    void removePropertyValidator(DomainProperty property, PropertyValidatorDef validator)
    {
        if (property.getPropertyId() != 0)
        {
            SQLFragment deleteValidator = new SQLFragment().unsafeAppend("DELETE FROM ")
                    .append(getTinfoValidator().getSQLName())
                    .unsafeAppend(" WHERE Container = ? AND PropertyId = ? AND RowId = ?").addAll(property.getContainer(), property.getPropertyId(), validator.getRowId());
            new SqlExecutor(getExpSchema()).execute(deleteValidator);

            VALIDATOR_CACHE.remove(property.getContainer());
        }
    }


    void savePropertyValidator(User user, DomainProperty property, PropertyValidatorDef validator) throws ChangePropertyDescriptorException
    {
        if (property.getPropertyId() != 0)
        {
            try
            {
                validator.setPropertyId(property.getPropertyId());
                validator.save(user, property.getContainer());
                VALIDATOR_CACHE.remove(validator.getContainer());
            }
            catch (ValidationException e)
            {
                throw new ChangePropertyDescriptorException(String.format("An error occurred saving the field: '%s'. %s", property.getName(), e.getMessage()));
            }
        }
    }


    public void removeValidatorsForPropertyDescriptor(@NotNull Container c, int descriptorId)
    {
        // find validators associated with this PD, and not associated with others PDs
        SQLFragment deleteValidators = SQLFragment.unsafe(
                "DELETE FROM exp.PropertyValidator WHERE Container = ? AND PropertyId = ?",
                c, descriptorId);
        new SqlExecutor(getExpSchema()).execute(deleteValidators);

        VALIDATOR_CACHE.remove(c);
    }


    public void deleteAllValidatorsAndFormats(Container c)
    {
        SqlExecutor executor = new SqlExecutor(getExpSchema());

        SQLFragment validatorSQL = new SQLFragment().unsafeAppend("DELETE FROM ").append(getTinfoValidator().getSQLName()).unsafeAppend(" WHERE Container = ?").addAll(c.getId());
        executor.execute(validatorSQL);

        SQLFragment deleteConditionalFormatsSQL = new SQLFragment().unsafeAppend("DELETE FROM ")
                .append(getTinfoConditionalFormat().getSQLName())
                .unsafeAppend(" WHERE PropertyId IN (SELECT PropertyId FROM ")
                .append(OntologyManager.getTinfoPropertyDescriptor().getSQLName())
                .unsafeAppend(" WHERE Container = ?)").addAll(c.getId());
        executor.execute(deleteConditionalFormatsSQL);

        VALIDATOR_CACHE.remove(c);
        CONDITIONAL_FORMAT_CACHE.remove(c);
    }


    /** Clears every container's entry, since callers can't name the descriptor's container; prefer the PropertyDescriptor overload */
    public void deleteConditionalFormats(int propertyId)
    {
        if (deleteConditionalFormatRows(propertyId) > 0)
            CONDITIONAL_FORMAT_CACHE.clear();
    }

    public void deleteConditionalFormats(@NotNull PropertyDescriptor pd)
    {
        if (deleteConditionalFormatRows(pd.getPropertyId()) > 0)
            CONDITIONAL_FORMAT_CACHE.remove(pd.getContainer());
    }

    private int deleteConditionalFormatRows(int propertyId)
    {
        SQLFragment sql = new SQLFragment().unsafeAppend("DELETE FROM ").append(getTinfoConditionalFormat()).unsafeAppend(" WHERE PropertyId = ?").addAll(propertyId);
        return new SqlExecutor(getExpSchema()).execute(sql);
    }

    public static void clearCaches()
    {
        VALIDATOR_CACHE.clear();
        CONDITIONAL_FORMAT_CACHE.clear();
    }

    public void saveConditionalFormats(User user, PropertyDescriptor prop, List<ConditionalFormat> formats)
    {
        if (null != prop)
        {
            // Delete them all first
            deleteConditionalFormats(prop);

            // Save the new ones
            int index = 0;
            for (ConditionalFormat format : formats)
            {
                // Table has two additional properties that aren't on the bean itself - propertyId and sortOrder
                Map<String, Object> row = new HashMap<>();
                row.put("Bold", format.isBold());
                row.put("Italic", format.isItalic());
                row.put("Strikethrough", format.isStrikethrough());
                row.put("TextColor", format.getTextColor());
                row.put("BackgroundColor", format.getBackgroundColor());
                row.put("Filter", format.getFilter());
                row.put("SortOrder", index++);
                row.put("PropertyId", prop.getPropertyId());

                Table.insert(user, getTinfoConditionalFormat(), row);
                // Blow the cache for the container
                CONDITIONAL_FORMAT_CACHE.remove(prop.getContainer());
            }
        }
    }
}