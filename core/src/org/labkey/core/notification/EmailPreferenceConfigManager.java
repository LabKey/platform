/*
 * Copyright (c) 2011-2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.labkey.core.notification;

import org.jetbrains.annotations.NotNull;
import org.junit.Test;
import org.labkey.api.data.Container;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableSelector;
import org.labkey.api.message.settings.MessageConfigService;
import org.labkey.api.message.settings.MessageConfigService.UserPreference;
import org.labkey.api.query.FieldKey;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.util.GUID;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * User: klum
 * Date: Jan 19, 2011
 * Time: 5:08:44 PM
 */
public class EmailPreferenceConfigManager
{
    private static final CoreSchema _core = CoreSchema.getInstance();
    private static final int EMAIL_PREFERENCE_DEFAULT = -1;

    public static EmailPref getUserEmailPrefRecord(Container c, User user, String type, String srcIdentifier)
    {
        if (srcIdentifier == null)
        {
            throw new IllegalArgumentException("srcIdentifier must not be null");
        }

        SimpleFilter filter = SimpleFilter.createContainerFilter(c);
        filter.addCondition(FieldKey.fromParts("UserId"), user.getUserId());
        filter.addCondition(FieldKey.fromParts("SrcIdentifier"), srcIdentifier);

        if (type != null)
            filter.addCondition(FieldKey.fromParts("Type"), type);

        //return records only for those users who have explicitly set a preference for this container.
        return new TableSelector(_core.getTableInfoEmailPrefs(), filter, null).getObject(EmailPref.class);
    }

    // Returns email preferences for all active users with read permissions to this container. A user could have multiple
    // preferences (one for each srcIdentifier). If a user hasn't expressed any preferences they'll still get one preference
    // representing the container default.
    public static Collection<EmailPref> getUserEmailPrefs(Container c, String type)
    {
        SQLFragment sql = new SQLFragment();
        List<EmailPref> prefs = new ArrayList<>();

        // This query returns one row for every site user, left joined to that user's folder preference (null if no preference has been selected, in which case the caller will fill in the default)
        sql.unsafeAppend("SELECT u.UserId, EmailOptionId, ? AS SrcIdentifier FROM ");
        sql.append(CoreSchema.getInstance().getTableInfoUsers(), "u").unsafeAppend(" LEFT JOIN ");
        sql.append(_core.getTableInfoEmailPrefs(), "prefs").unsafeAppend(" ON u.UserId = prefs.UserId ");
        sql.unsafeAppend("AND Type = ? AND Container = ? AND Container = SrcIdentifier");
        sql.add(c);
        sql.add(type);
        sql.add(c);

        sql.unsafeAppend("\nUNION\n");

        // This query returns one row for every thread preference
        sql.unsafeAppend("SELECT u.UserId, EmailOptionId, SrcIdentifier FROM ");
        sql.append(CoreSchema.getInstance().getTableInfoUsers(), "u").unsafeAppend(" INNER JOIN ");
        sql.append(_core.getTableInfoEmailPrefs(), "prefs").unsafeAppend(" ON u.UserId = prefs.UserId ");
        sql.unsafeAppend("AND Type = ? AND Container = ? AND Container <> SrcIdentifier");
        sql.add(type);
        sql.add(c);

        // Only return preferences for active users with read permissions in this folder
        for (EmailPref ep : new SqlSelector(_core.getSchema(), sql).getCollection(EmailPref.class))
        {
            User user = ep.getUser();
            if (c.hasPermission(user, ReadPermission.class) && user.isActive() && !user.isFirstLogin())
                prefs.add(ep);
        }

        return prefs;
    }

    public static void saveEmailPreference(User currentUser, Container c, User projectUser, String type, int emailPreference, String srcIdentifier)
    {
        //determine whether user has record in EmailPrefs table.
        EmailPref emailPref = getUserEmailPrefRecord(c, projectUser, type, srcIdentifier);

        // Pull the container level user preference too if it's different
        EmailPref containerEmailPref = srcIdentifier.equals(c.getId()) ? null : getUserEmailPrefRecord(c, projectUser, type, c.getId());

        //insert new if user preference record does not yet exist, and if it's a duplicate of an existing container level preference
        if (null == emailPref && emailPreference != EMAIL_PREFERENCE_DEFAULT && !matches(containerEmailPref, emailPreference))
        {
            emailPref = new EmailPref();
            emailPref.setContainer(c.getId());
            emailPref.setUserId(projectUser.getUserId());
            emailPref.setEmailOptionId(emailPreference);
            emailPref.setLastModifiedBy(currentUser.getUserId());
            emailPref.setType(type);
            emailPref.setSrcIdentifier(srcIdentifier);
            Table.insert(currentUser, _core.getTableInfoEmailPrefs(), emailPref);
        }
        else
        {
            if (emailPreference == EMAIL_PREFERENCE_DEFAULT || matches(containerEmailPref, emailPreference))
            {
                //if preference has been set back to default (either the default for the container, or the user's container
                // level preference, delete user's email pref record
                SimpleFilter filter = SimpleFilter.createContainerFilter(c);
                filter.addCondition(FieldKey.fromParts("UserId"), projectUser.getUserId());
                filter.addCondition(FieldKey.fromParts("Type"), type);
                filter.addCondition(FieldKey.fromParts("SrcIdentifier"), srcIdentifier);
                Table.delete(_core.getTableInfoEmailPrefs(), filter);
            }
            else if (!matches(containerEmailPref, emailPreference))
            {
                //otherwise update if it already exists
                emailPref.setEmailOptionId(emailPreference);
                emailPref.setLastModifiedBy(currentUser.getUserId());
                Table.update(currentUser, _core.getTableInfoEmailPrefs(), emailPref,
                        new Object[]{c.getId(), projectUser.getUserId(), type, srcIdentifier});
            }
        }
    }

    /** Check if the subscription option is the same as an existing row */
    private static boolean matches(EmailPref emailPref, int emailPreference)
    {
        if (emailPref == null)
        {
            // No preference to compare against, so no match
            return false;
        }
        // Simple check to see if the email option is the same
        return emailPref.getEmailOptionId() != null && emailPreference == emailPref.getEmailOptionId().intValue();
    }

    public static Collection<EmailOption> getEmailOptions(@NotNull String type)
    {
        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("Type"), type);
        return new TableSelector(_core.getTableInfoEmailOptions(), filter, new Sort("EmailOptionId")).getCollection(EmailOption.class);
    }

    public static EmailOption getEmailOption(int optionId)
    {
        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("EmailOptionId"), optionId);
        return new TableSelector(_core.getTableInfoEmailOptions(), filter, null).getObject(EmailOption.class);
    }

    public static class EmailPref implements UserPreference
    {
        private String _container;
        private int _userId;
        private Integer _emailOptionId;
        private Integer _lastModifiedBy;
        private String _srcIdentifier;
        private String _type;

        public Integer getLastModifiedBy()
        {
            return _lastModifiedBy;
        }

        public void setLastModifiedBy(Integer lastModifiedBy)
        {
            _lastModifiedBy = lastModifiedBy;
        }

        public String getContainer()
        {
            return _container;
        }

        public void setContainer(String container)
        {
            _container = container;
        }

        @Override
        public Integer getEmailOptionId()
        {
            return _emailOptionId;
        }

        @Override
        public void setEmailOptionId(Integer emailOptionId)
        {
            _emailOptionId = emailOptionId;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public int getUserId()
        {
            return _userId;
        }

        public void setUserId(int userId)
        {
            _userId = userId;
        }

        @Override
        public User getUser()
        {
            return UserManager.getUser(_userId);
        }

        public String getType()
        {
            return _type;
        }

        public void setType(String type)
        {
            _type = type;
        }

        @Override
        public String getSrcIdentifier()
        {
            return _srcIdentifier;
        }

        public void setSrcIdentifier(String srcIdentifier)
        {
            _srcIdentifier = srcIdentifier;
        }

        @Override
        public String toString()
        {
            return getUser().getEmail() + " " + _emailOptionId + " " + _srcIdentifier;
        }
    }


    public static class EmailOption implements MessageConfigService.NotificationOption
    {
        private int _emailOptionId;
        private String _emailOption;
        private String _type;

        @Override
        public String getEmailOption()
        {
            return _emailOption;
        }

        public void setEmailOption(String emailOption)
        {
            _emailOption = emailOption;
        }

        @Override
        public int getEmailOptionId()
        {
            return _emailOptionId;
        }

        public void setEmailOptionId(int emailOptionId)
        {
            _emailOptionId = emailOptionId;
        }

        @Override
        public String getType()
        {
            return _type;
        }

        public void setType(String type)
        {
            _type = type;
        }
    }

    public static class TestCase extends AbstractContainerScopingTest
    {
        private record Row(String srcIdentifier, Integer emailOptionId) {}

        private static List<Row> rowsFor(Collection<EmailPref> prefs, User user)
        {
            return prefs.stream()
                .filter(p -> p.getUserId() == user.getUserId())
                .map(p -> new Row(p.getSrcIdentifier(), p.getEmailOptionId()))
                .sorted(Comparator.comparing(Row::srcIdentifier))
                .toList();
        }

        private User loggedIn(User user)
        {
            UserManager.updateLogin(user);
            return user;
        }

        @Test
        public void testGetUserEmailPrefs() throws Exception
        {
            // Restricted, so only the roles granted below confer ReadPermission
            Container c = createRestrictedContainer("prefs");
            Container other = getSharedContainer("other");
            EmailOption option = new TableSelector(_core.getTableInfoEmailOptions(), null, new Sort("EmailOptionId")).getArrayList(EmailOption.class).getFirst();
            String type = option.getType();
            int optionId = option.getEmailOptionId();
            String threadId = GUID.makeGUID();

            User noPref = loggedIn(createUserInRole(c, ReaderRole.class));
            User folderPref = loggedIn(createUserInRole(c, ReaderRole.class));
            User threadPref = loggedIn(createUserInRole(c, ReaderRole.class));
            User inactive = loggedIn(createUserInRole(c, ReaderRole.class));
            User noRead = loggedIn(createUserInRole(other, ReaderRole.class));
            User firstLogin = createUserInRole(c, ReaderRole.class);

            saveEmailPreference(getAdmin(), c, folderPref, type, optionId, c.getId());
            saveEmailPreference(getAdmin(), c, threadPref, type, optionId, threadId);
            for (User u : List.of(inactive, noRead, firstLogin))
                saveEmailPreference(getAdmin(), c, u, type, optionId, threadId);
            UserManager.setUserActive(getAdmin(), inactive, false);
            UserManager.clearUserList();

            Collection<EmailPref> prefs = getUserEmailPrefs(c, type);

            record Case(String label, User user, List<Row> expected) {}
            List<Row> threadRows = Stream.of(new Row(c.getId(), null), new Row(threadId, optionId)).sorted(Comparator.comparing(Row::srcIdentifier)).toList();
            for (Case tc : List.of(
                new Case("no folder pref", noPref, List.of(new Row(c.getId(), null))),
                new Case("folder pref", folderPref, List.of(new Row(c.getId(), optionId))),
                new Case("thread pref", threadPref, threadRows),
                new Case("inactive user", inactive, List.of()),
                new Case("no read permission", noRead, List.of()),
                new Case("first login", firstLogin, List.of())))
            {
                assertEquals(tc.label(), tc.expected(), rowsFor(prefs, tc.user()));
            }
        }
    }
}
