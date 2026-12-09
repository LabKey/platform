/*
 * Copyright (c) 2011-2026 LabKey Corporation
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

package org.labkey.api.security;

import org.labkey.api.util.GUID;

import java.util.Date;
import java.util.List;

/**
 * A special kind of user, representing anonymous access. That is, users who have not authenticated with an account.
 * The "Allow guest access" setting on the Authentication Configuration page determines whether the guest user is
 * active or not. SecurityManger.getPermissions() grants no permissions to inactive users.
 */
class GuestUser extends User
{
    private static final PrincipalArray GUEST_GROUPS = new PrincipalArray(List.of(Group.groupGuests));

    GuestUser(String name, String displayName)
    {
        super(name, 0);
        _groups = GUEST_GROUPS;
        setDisplayName(displayName);
    }

    GuestUser(String name)
    {
        this(name, null);
    }

    // For serialization
    @SuppressWarnings("unused")
    protected GuestUser() { }

    @Override
    public boolean isGuest()
    {
        return true;
    }

    // Inactive users get no permissions, so turning off guest access just deactivates the guest
    @Override
    public boolean isActive()
    {
        return AuthenticationManager.isGuestAccessAllowed();
    }

    @Override
    public void refreshGroups()
    {
        // Don't clear out GuestUser's groups since they're set in its constructor
    }

    // GH Issue 1925: User.guest is shared by every request, so any change leaks to all of them. Mutate a cloneUser() copy instead.
    private void ensureMutable()
    {
        if (this == User.guest)
            throw new UnsupportedOperationException("The shared guest user is immutable");
    }

    @Override
    void setPermissionsContext(PermissionsContext permissionsContext)
    {
        ensureMutable();
        super.setPermissionsContext(permissionsContext);
    }

    @Override
    public void setName(String name)
    {
        ensureMutable();
        super.setName(name);
    }

    @Override
    public void setUserId(int userId)
    {
        ensureMutable();
        super.setUserId(userId);
    }

    @Override
    public void setPrincipalType(PrincipalType principalType)
    {
        ensureMutable();
        super.setPrincipalType(principalType);
    }

    @Override
    public void setType(String type)
    {
        ensureMutable();
        super.setType(type);
    }

    @Override
    public void setEmail(String email)
    {
        ensureMutable();
        super.setEmail(email);
    }

    @Override
    public void setFirstName(String firstName)
    {
        ensureMutable();
        super.setFirstName(firstName);
    }

    @Override
    public void setLastName(String lastName)
    {
        ensureMutable();
        super.setLastName(lastName);
    }

    @Override
    public void setCreatedBy(Integer createdBy)
    {
        ensureMutable();
        super.setCreatedBy(createdBy);
    }

    @Override
    public void setCreated(Date created)
    {
        ensureMutable();
        super.setCreated(created);
    }

    @Override
    public void setDisplayName(String displayName)
    {
        ensureMutable();
        super.setDisplayName(displayName);
    }

    @Override
    public void setLastLogin(Date lastLogin)
    {
        ensureMutable();
        super.setLastLogin(lastLogin);
    }

    @Override
    public void setLastActivity(Date lastActivity)
    {
        ensureMutable();
        super.setLastActivity(lastActivity);
    }

    @Override
    public void setActive(boolean active)
    {
        ensureMutable();
        super.setActive(active);
    }

    @Override
    public void setPhone(String phone)
    {
        ensureMutable();
        super.setPhone(phone);
    }

    @Override
    public void setMobile(String mobile)
    {
        ensureMutable();
        super.setMobile(mobile);
    }

    @Override
    public void setPager(String pager)
    {
        ensureMutable();
        super.setPager(pager);
    }

    @Override
    public void setIM(String im)
    {
        ensureMutable();
        super.setIM(im);
    }

    @Override
    public void setDescription(String description)
    {
        ensureMutable();
        super.setDescription(description);
    }

    @Override
    public void setGUID(GUID entityId)
    {
        ensureMutable();
        super.setGUID(entityId);
    }

    @Override
    public void setEntityId(String entityId)
    {
        ensureMutable();
        super.setEntityId(entityId);
    }

    @Override
    public void setSystem(boolean system)
    {
        ensureMutable();
        super.setSystem(system);
    }

    @Override
    public void setExpirationDate(Date expirationDate)
    {
        ensureMutable();
        super.setExpirationDate(expirationDate);
    }

    @Override
    public String getPermissionsRestrictions()
    {
        return "You are connected as a Guest user, which limits your permissions. Provide a valid API key to access more content.";
    }
}
