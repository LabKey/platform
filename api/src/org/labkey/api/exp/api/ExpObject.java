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

package org.labkey.api.exp.api;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.data.Container;
import org.labkey.api.exp.ExperimentRunType;
import org.labkey.api.exp.Identifiable;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.ObjectProperty;
import org.labkey.api.exp.PropertyDescriptor;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.QueryRowReference;
import org.labkey.api.query.ValidationException;
import org.labkey.api.security.User;
import org.labkey.api.view.ActionURL;

import java.util.Date;
import java.util.Map;
import java.util.function.Function;

/** Base interface for various experiment data model objects */
public interface ExpObject extends Identifiable, Comparable<ExpObject>
{
    String DEFAULT_CPAS_TYPE = "Object";

    /** Prevent edits to this object. Subsequent calls to setters will throw an IllegalStateException */
    ExpObject lock();

    long getRowId();
    /** Get the exp.object objectId */
    @Nullable Long getObjectId();
    void setLSID(String lsid);
    void setLSID(Lsid lsid);
    void setName(String name);
    @Override
    @Nullable
    ActionURL detailsURL();
    @Override
    Container getContainer();
    void setContainer(Container container);

    /** Will perform type conversion if needed */
    void setProperty(User user, PropertyDescriptor pd, Object value) throws ValidationException;
    void setProperty(User user, PropertyDescriptor pd, Object value, boolean insertNullValue) throws ValidationException;
    Object getProperty(PropertyDescriptor pd);
    Object getProperty(DomainProperty prop);

    /** Stored in ontology manager */
    // TODO - Merge this with getComments() (backed by hard columns) on various subclasses
    String getComment();
    /** Stored in ontology manager */
    void setComment(User user, String comment) throws ValidationException;
    /** @param index only a suggestion as not all implementations handle indexing - primarily used to suppress duplicate indexing with a false value */
    default void setComment(User user, String comment, boolean index) throws ValidationException
    {
        setComment(user, comment);
    }
    
    User getCreatedBy();
    Integer getCreatedById();
    Date getCreated();
    User getModifiedBy();
    Integer getModifiedById();
    Date getModified();

    void save(User user) throws BatchValidationException;
    void delete(User user);
    default void delete(User user, @Nullable String auditUserComment)
    {
        delete(user);
    }

    /**
     * @return Map from PropertyURI to ObjectProperty
     */
    Map<String, ObjectProperty> getObjectProperties();

    default Map<String, ObjectProperty> getObjectProperties(@Nullable User user)
    {
        return getObjectProperties();
    }

    @Override
    @Nullable
    default ExpObject getExpObject()
    {
        return this;
    }

    /** @param runTypeLookup resolves a protocol's run type, which is expensive enough that bulk callers should cache it */
    default @Nullable QueryRowReference getQueryRowReference(@Nullable User user, @NotNull Function<ExpProtocol, ExperimentRunType> runTypeLookup)
    {
        return getQueryRowReference(user);
    }

    default String getExpType()
    {
        return DEFAULT_CPAS_TYPE;
    }
}
